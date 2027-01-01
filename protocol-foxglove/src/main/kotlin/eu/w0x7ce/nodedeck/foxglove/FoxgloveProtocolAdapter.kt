package eu.w0x7ce.nodedeck.foxglove

import eu.w0x7ce.nodedeck.core.bus.NodeBus
import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import eu.w0x7ce.nodedeck.core.bus.ProtocolAdapter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.InetSocketAddress

/**
 * [ProtocolAdapter] wrapping [FoxgloveWsServer] for live visualization and bidirectional teleop
 * in Foxglove Studio / Lichtblick.
 */
class FoxgloveProtocolAdapter(
    private val nodeBus: NodeBus,
    private val configuredPort: Int = FoxgloveWsServer.DEFAULT_PORT,
    private val serverName: String = "NodeDeck",
    private val bindHost: String? = null,
    private val onClientMessage: ((topic: String, schemaName: String, encoding: String, payload: ByteArray) -> Unit)? = null,
) : ProtocolAdapter {

    override val name: String = "FoxgloveWS"

    private val lock = Any()
    @Volatile
    private var server: FoxgloveWsServer? = null

    private val _isRunning = MutableStateFlow(false)
    override val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _clientCount = MutableStateFlow(0)
    val clientCount: StateFlow<Int> = _clientCount.asStateFlow()

    /**
     * Effective listening port (returns the dynamically assigned port when configured with `0`).
     */
    val port: Int
        get() {
            val active = server
            if (active != null) {
                val bound = active.port
                if (bound > 0) return bound
            }
            return configuredPort
        }

    fun wsUrl(ip: String): String = "ws://$ip:$port"

    fun advertisedChannels(): List<FoxgloveChannel> = server?.advertisedChannels().orEmpty()

    override fun start() {
        synchronized(lock) {
            if (server != null) return
            val created = createServer()
            server = created
            created.start()
        }
    }

    /**
     * Starts the underlying [FoxgloveWsServer] and waits until its socket is bound.
     */
    fun startAndAwait(timeoutMs: Long = 5_000L): Int {
        val active = synchronized(lock) {
            server ?: createServer().also {
                server = it
                it.start()
            }
        }
        if (!active.awaitStarted(timeoutMs)) {
            throw IllegalStateException("FoxgloveProtocolAdapter failed to start within ${timeoutMs}ms")
        }
        return active.port
    }

    override fun stop() {
        val active = synchronized(lock) {
            val current = server
            server = null
            current
        }
        if (active != null) {
            runCatching { active.stop(1_000) }
        }
        _clientCount.value = 0
        _isRunning.value = false
    }

    override suspend fun onEnvelope(envelope: NodeEnvelope) {
        server?.publish(envelope)
    }

    private fun createServer(): FoxgloveWsServer {
        val address = if (bindHost.isNullOrBlank()) {
            InetSocketAddress(configuredPort)
        } else {
            InetSocketAddress(bindHost, configuredPort)
        }
        return FoxgloveWsServer(
            nodeBus = nodeBus,
            port = configuredPort,
            serverName = serverName,
            bindAddress = address,
            onClientMessage = onClientMessage,
            onClientCountChanged = { count -> _clientCount.value = count },
            onRunningChanged = { running -> _isRunning.value = running },
        )
    }
}
