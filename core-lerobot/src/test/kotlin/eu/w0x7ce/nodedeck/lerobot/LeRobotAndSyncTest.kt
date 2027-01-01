package eu.w0x7ce.nodedeck.lerobot

import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Vec3
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
import kotlin.math.abs

class LeRobotAndSyncTest {
    @Test
    fun `parquet writer and lerobot v2_1 exporter generate valid parquet and zip bundle`() {
        val tempDir = createTempDir(prefix = "nodedeck_lerobot_test")
        try {
            val fakeMp4 = File(tempDir, "source.mp4").apply { writeBytes(byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())) }
            val rows = (0 until 5).map { idx ->
                LeRobotFrameRow(
                    timestampSec = idx / 30.0,
                    frameIndex = idx.toLong(),
                    episodeIndex = 0L,
                    taskIndex = 0L,
                    observationState = listOf(idx * 0.1, -idx * 0.05),
                    action = listOf(0.5, 0.1),
                    imuAccel = Vec3(0.0, 0.0, 9.81),
                    imuGyro = Vec3(0.01, 0.0, -0.02),
                    posePos = Vec3(idx * 0.02, 0.0, 0.0),
                    poseQuat = Quaternion.IDENTITY,
                )
            }

            val bundle = LeRobotDatasetExporter.exportEpisode(
                exportRoot = tempDir,
                episodeId = "ep_0001",
                taskDescription = "pick up red block",
                rows = rows,
                cameraRole = CameraSyncRole.CAM_MAIN,
                fps = 30,
                videoMp4Source = fakeMp4,
                peerClockOffsetNs = 12_345_000L,
            )

            assertTrue(bundle.parquetFile.exists())
            val pqBytes = bundle.parquetFile.readBytes()
            assertEquals("PAR1", String(pqBytes.copyOfRange(0, 4)))
            assertEquals("PAR1", String(pqBytes.copyOfRange(pqBytes.size - 4, pqBytes.size)))
            val footerLen = ByteBuffer.wrap(pqBytes, pqBytes.size - 8, 4).order(ByteOrder.LITTLE_ENDIAN).int
            assertTrue("Footer length must be > 0", footerLen > 0)
            assertTrue(pqBytes.size > 12 + footerLen)

            assertTrue(bundle.infoFile.readText().contains("\"codebase_version\": \"v2.1\""))
            assertTrue(bundle.videoFile != null && bundle.videoFile!!.exists())

            ZipFile(bundle.zipFile).use { zip ->
                val names = zip.entries().toList().map { it.name }.toSet()
                assertTrue(names.contains("data/chunk-000/episode_000000.parquet"))
                assertTrue(names.contains("videos/chunk-000/observation.images.cam_main/episode_000000.mp4"))
                assertTrue(names.contains("meta/info.json"))
                assertTrue(names.contains("meta/episodes.jsonl"))
                assertTrue(names.contains("meta/tasks.jsonl"))
            }

            // Cross-verify Parquet bytes with independent Python stdlib verifier
            val verifier = File("../tools/parquet_verify.py")
            if (verifier.exists()) {
                val proc = ProcessBuilder("python3", verifier.absolutePath, bundle.parquetFile.absolutePath)
                    .redirectErrorStream(true)
                    .start()
                val out = proc.inputStream.bufferedReader().readText()
                val exit = proc.waitFor()
                assertEquals("parquet_verify.py failed:\n$out", 0, exit)
                assertTrue(out.contains("\"num_rows\": 5"))
                assertTrue(out.contains("\"frame_index\""))
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `multi-node sync coordinator estimates 4-timestamp clock offset and delivers start_stop commands`() = runBlocking {
        val syntheticOffsetNs = 25_000_000L // Node B clock is +25ms ahead of Node A
        val nodeA = MultiNodeSyncCoordinator(
            nodeId = "phone-main",
            role = CameraSyncRole.CAM_MAIN,
            listenPort = 0,
            boottimeNsProvider = { System.nanoTime() },
        )
        val nodeB = MultiNodeSyncCoordinator(
            nodeId = "phone-wrist",
            role = CameraSyncRole.CAM_WRIST,
            listenPort = 0,
            boottimeNsProvider = { System.nanoTime() + syntheticOffsetNs },
        )

        try {
            nodeA.start(enableBroadcastBeacon = false)
            nodeB.start(enableBroadcastBeacon = false)

            // Warm up JSON serializer & UDP socket on localhost, then measure steady-state NTP offset
            nodeA.addAndPingPeer("127.0.0.1", nodeB.boundPort)
            delay(80L)
            nodeA.addAndPingPeer("127.0.0.1", nodeB.boundPort)
            delay(80L)

            val peer = withTimeout(2_000L) {
                var found: SyncPeerInfo? = null
                while (found == null) {
                    found = nodeA.peers.value.firstOrNull { it.nodeId == "phone-wrist" }
                    if (found == null) delay(15L)
                }
                found
            }

            val measuredOffsetMs = peer.clockOffsetNs / 1_000_000.0
            assertTrue(
                "Expected clock offset near +25ms (±8ms) but got ${measuredOffsetMs}ms (rtt=${peer.rttMs}ms)",
                abs(measuredOffsetMs - 25.0) < 8.0,
            )

            val receivedStart = launch {
                // placeholder overridden below
            }
            receivedStart.cancel()

            var gotStart: SyncRemoteCommand? = null
            val subJob = launch {
                gotStart = nodeB.remoteCommands.first { it.type == SyncCommandType.START_EPISODE }
            }
            delay(30L)
            nodeA.broadcastStartEpisode("ep_sync_01", "bimanual pour")
            withTimeout(2_000L) { subJob.join() }

            assertEquals("ep_sync_01", gotStart?.episodeId)
            assertEquals("bimanual pour", gotStart?.taskDescription)
            assertEquals("phone-main", gotStart?.senderNodeId)
        } finally {
            nodeA.stop()
            nodeB.stop()
        }
    }
}
