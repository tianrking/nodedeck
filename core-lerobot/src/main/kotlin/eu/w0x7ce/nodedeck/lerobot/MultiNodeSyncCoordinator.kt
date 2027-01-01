package eu.w0x7ce.nodedeck.lerobot

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable
enum class CameraSyncRole(val key: String, val label: String) {
    CAM_MAIN("cam_main", "主视角 (Main)"),
    CAM_WRIST("cam_wrist", "腕部视角 (Wrist)"),
    CAM_OVERHEAD("cam_overhead", "顶视视角 (Overhead)"),
}

@Serializable
enum class SyncCommandType {
    START_EPISODE,
    STOP_EPISODE,
    DISCARD_EPISODE,
}

@Serializable
data class SyncPeerInfo(
    val nodeId: String,
    val role: CameraSyncRole,
    val host: String,
    val port: Int,
    val clockOffsetNs: Long = 0L,
    val rttMs: Double = 0.0,
    val lastSeenMs: Long = 0L,
)

@Serializable
data class SyncRemoteCommand(
    val type: SyncCommandType,
    val episodeId: String,
    val taskDescription: String = "",
    val success: Boolean = true,
    val scheduledStartBoottimeNs: Long = 0L,
    val senderNodeId: String = "",
)

@Serializable
private data class SyncPacket(
    val kind: String, // "BEACON", "TIME_REQ", "TIME_RESP", "SYNC_CMD"
    val nodeId: String,
    val role: CameraSyncRole = CameraSyncRole.CAM_MAIN,
    val listenPort: Int = 8767,
    val t1: Long = 0L,
    val t2: Long = 0L,
    val t3: Long = 0L,
    val cmd: SyncRemoteCommand? = null,
)

/**
 * Multi-phone LAN discovery, NTP 4-timestamp clock offset synchronization,
 * and synchronized multi-view episode recording coordinator over UDP (default port `8767`).
 */
class MultiNodeSyncCoordinator(
    val nodeId: String = "node-${UUID.randomUUID().toString().take(6)}",
    @Volatile var role: CameraSyncRole = CameraSyncRole.CAM_MAIN,
    private val listenPort: Int = DEFAULT_PORT,
    private val boottimeNsProvider: () -> Long = { System.nanoTime() },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    companion object {
        const val DEFAULT_PORT = 8767
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val peerMap = ConcurrentHashMap<String, SyncPeerInfo>()

    private val _peers = MutableStateFlow<List<SyncPeerInfo>>(emptyList())
    val peers: StateFlow<List<SyncPeerInfo>> = _peers.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _remoteCommands = MutableSharedFlow<SyncRemoteCommand>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val remoteCommands: SharedFlow<SyncRemoteCommand> = _remoteCommands.asSharedFlow()

    @Volatile private var socket: DatagramSocket? = null
    @Volatile var boundPort: Int = listenPort
        private set

    private var rxJob: Job? = null
    private var beaconJob: Job? = null

    fun start(enableBroadcastBeacon: Boolean = true) {
        if (_isRunning.value) return
        val sock = DatagramSocket(null).apply {
            reuseAddress = true
            broadcast = true
            bind(InetSocketAddress(listenPort))
        }
        socket = sock
        boundPort = sock.localPort
        _isRunning.value = true

        rxJob = scope.launch {
            val buf = ByteArray(4096)
            while (isActive && !sock.isClosed) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val text = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                    val msg = runCatching { json.decodeFromString<SyncPacket>(text) }.getOrNull() ?: continue
                    if (msg.nodeId == nodeId) continue
                    val senderHost = pkt.address.hostAddress ?: continue
                    handlePacket(msg, senderHost, pkt.port)
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    // Ignore malformed UDP packets
                }
            }
        }

        if (enableBroadcastBeacon) {
            beaconJob = scope.launch {
                while (isActive && !sock.isClosed) {
                    val beacon = SyncPacket(kind = "BEACON", nodeId = nodeId, role = role, listenPort = boundPort)
                    sendPacket(beacon, "255.255.255.255", DEFAULT_PORT)
                    pruneStalePeers()
                    delay(2_000L)
                }
            }
        }
    }

    fun stop() {
        _isRunning.value = false
        beaconJob?.cancel(); beaconJob = null
        rxJob?.cancel(); rxJob = null
        runCatching { socket?.close() }
        socket = null
    }

    fun pingPeer(host: String, port: Int = DEFAULT_PORT) {
        val t1 = boottimeNsProvider()
        val req = SyncPacket(kind = "TIME_REQ", nodeId = nodeId, role = role, listenPort = boundPort, t1 = t1)
        sendPacket(req, host, port)
    }

    fun broadcastStartEpisode(episodeId: String, taskDescription: String, delayMs: Long = 150L) {
        val scheduled = boottimeNsProvider() + delayMs * 1_000_000L
        sendCommandToAllPeers(
            SyncRemoteCommand(
                type = SyncCommandType.START_EPISODE,
                episodeId = episodeId,
                taskDescription = taskDescription,
                scheduledStartBoottimeNs = scheduled,
                senderNodeId = nodeId,
            ),
        )
    }

    fun broadcastStopEpisode(episodeId: String, success: Boolean = true) {
        sendCommandToAllPeers(
            SyncRemoteCommand(
                type = SyncCommandType.STOP_EPISODE,
                episodeId = episodeId,
                success = success,
                senderNodeId = nodeId,
            ),
        )
    }

    fun broadcastDiscardEpisode(episodeId: String) {
        sendCommandToAllPeers(
            SyncRemoteCommand(
                type = SyncCommandType.DISCARD_EPISODE,
                episodeId = episodeId,
                senderNodeId = nodeId,
            ),
        )
    }

    /** Manually registers a peer (handy on Wi-Fi networks that drop UDP broadcast) and pings it immediately. */
    fun addAndPingPeer(host: String, port: Int = DEFAULT_PORT) {
        pingPeer(host, port)
    }

    private fun handlePacket(msg: SyncPacket, senderHost: String, senderPort: Int) {
        val nowMs = System.currentTimeMillis()
        when (msg.kind) {
            "BEACON" -> {
                val existing = peerMap[msg.nodeId]
                peerMap[msg.nodeId] = SyncPeerInfo(
                    nodeId = msg.nodeId,
                    role = msg.role,
                    host = senderHost,
                    port = msg.listenPort,
                    clockOffsetNs = existing?.clockOffsetNs ?: 0L,
                    rttMs = existing?.rttMs ?: 0.0,
                    lastSeenMs = nowMs,
                )
                publishPeers()
                pingPeer(senderHost, msg.listenPort)
            }
            "TIME_REQ" -> {
                val t2 = boottimeNsProvider()
                val t3 = boottimeNsProvider()
                val resp = SyncPacket(
                    kind = "TIME_RESP",
                    nodeId = nodeId,
                    role = role,
                    listenPort = boundPort,
                    t1 = msg.t1,
                    t2 = t2,
                    t3 = t3,
                )
                sendPacket(resp, senderHost, msg.listenPort.takeIf { it > 0 } ?: senderPort)
            }
            "TIME_RESP" -> {
                val t4 = boottimeNsProvider()
                val offsetNs = ((msg.t2 - msg.t1) + (msg.t3 - t4)) / 2L
                val rttNs = ((t4 - msg.t1) - (msg.t3 - msg.t2)).coerceAtLeast(0L)
                peerMap[msg.nodeId] = SyncPeerInfo(
                    nodeId = msg.nodeId,
                    role = msg.role,
                    host = senderHost,
                    port = msg.listenPort,
                    clockOffsetNs = offsetNs,
                    rttMs = rttNs / 1_000_000.0,
                    lastSeenMs = nowMs,
                )
                publishPeers()
            }
            "SYNC_CMD" -> {
                msg.cmd?.let { _remoteCommands.tryEmit(it) }
            }
        }
    }

    private fun sendCommandToAllPeers(cmd: SyncRemoteCommand) {
        val packet = SyncPacket(kind = "SYNC_CMD", nodeId = nodeId, role = role, listenPort = boundPort, cmd = cmd)
        for (peer in peerMap.values) {
            sendPacket(packet, peer.host, peer.port)
        }
    }

    private fun sendPacket(packet: SyncPacket, host: String, port: Int) {
        val sock = socket ?: return
        if (sock.isClosed) return
        val bytes = json.encodeToString(packet).encodeToByteArray()
        scope.launch {
            runCatching {
                val addr = InetAddress.getByName(host)
                sock.send(DatagramPacket(bytes, bytes.size, addr, port))
            }
        }
    }

    private fun pruneStalePeers() {
        val cutoff = System.currentTimeMillis() - 12_000L
        var changed = false
        val it = peerMap.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.lastSeenMs < cutoff) {
                it.remove()
                changed = true
            }
        }
        if (changed) publishPeers()
    }

    private fun publishPeers() {
        _peers.value = peerMap.values.sortedBy { it.nodeId }
    }
}
