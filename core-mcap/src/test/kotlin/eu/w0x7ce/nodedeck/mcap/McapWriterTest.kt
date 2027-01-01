package eu.w0x7ce.nodedeck.mcap

import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import eu.w0x7ce.nodedeck.core.math.Quaternion
import eu.w0x7ce.nodedeck.core.math.Vec3
import eu.w0x7ce.nodedeck.core.model.CompressedImageMsg
import eu.w0x7ce.nodedeck.core.model.EpisodeMetaMsg
import eu.w0x7ce.nodedeck.core.model.EpisodeStatus
import eu.w0x7ce.nodedeck.core.model.Pose3D
import eu.w0x7ce.nodedeck.core.model.PoseInFrameMsg
import eu.w0x7ce.nodedeck.core.model.ImuRawMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.CRC32
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class McapWriterTest {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private class LeReader(
        private val bytes: ByteArray,
        var pos: Int = 0,
        private val end: Int = bytes.size,
    ) {
        val remaining: Int get() = end - pos

        fun readBytes(n: Int): ByteArray {
            require(n >= 0 && pos + n <= end) { "EOF reading $n bytes at $pos (end=$end)" }
            val out = bytes.copyOfRange(pos, pos + n)
            pos += n
            return out
        }

        fun readU8(): Int = readBytes(1)[0].toInt() and 0xFF

        fun readU16(): Int {
            val b = readBytes(2)
            return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
        }

        fun readU32(): Long {
            val b = readBytes(4)
            return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFF_FFFFL
        }

        fun readU64(): Long {
            val b = readBytes(8)
            return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).long
        }

        fun readString(): String {
            val len = readU32().toInt()
            return readBytes(len).toString(Charsets.UTF_8)
        }

        fun readStringMap(): Map<String, String> {
            val byteLen = readU32().toInt()
            val sub = LeReader(readBytes(byteLen))
            val map = LinkedHashMap<String, String>()
            while (sub.remaining > 0) {
                val k = sub.readString()
                val v = sub.readString()
                map[k] = v
            }
            return map
        }

        data class RawRecord(val opcode: Int, val offset: Int, val content: ByteArray, val totalLength: Int)

        fun readRecord(): RawRecord {
            val start = pos
            val op = readU8()
            val len = readU64().toInt()
            val content = readBytes(len)
            return RawRecord(op, start, content, pos - start)
        }
    }

    private fun crc32(bytes: ByteArray, off: Int = 0, len: Int = bytes.size): Long =
        CRC32().apply { update(bytes, off, len) }.value

    private data class VerifiedMcapSummary(
        val profile: String,
        val library: String,
        val chunkCount: Int,
        val totalMessages: Long,
        val schemaCount: Int,
        val channelCount: Int,
        val metadataCount: Int,
        val messageStartTime: Long,
        val messageEndTime: Long,
        val channelCounts: Map<Int, Long>,
        val metadataByName: Map<String, Map<String, String>>,
        val summaryStart: Long,
        val summaryOffsetStart: Long,
    )

    private fun verifyMcapBytes(bytes: ByteArray): VerifiedMcapSummary {
        assertTrue(bytes.size >= 8 + 29 + 8, "MCAP file smaller than minimum valid size")

        // 1. Leading and trailing Magic
        assertContentEquals(McapSpec.MAGIC, bytes.copyOfRange(0, 8), "Leading magic mismatch")
        assertContentEquals(
            McapSpec.MAGIC,
            bytes.copyOfRange(bytes.size - 8, bytes.size),
            "Trailing magic mismatch",
        )

        // 2. Footer at file_size - 8 - 29
        val footerOffset = bytes.size - 8 - 29
        val footerReader = LeReader(bytes, footerOffset, bytes.size - 8)
        val footerRec = footerReader.readRecord()
        assertEquals(McapSpec.OP_FOOTER, footerRec.opcode, "Footer opcode must be 0x02")
        assertEquals(20, footerRec.content.size, "Footer content length must be 20")

        val fr = LeReader(footerRec.content)
        val summaryStart = fr.readU64()
        val summaryOffsetStart = fr.readU64()
        val summaryCrc = fr.readU32()
        assertTrue(summaryStart > 0L, "Expected non-zero summary_start")
        assertTrue(summaryOffsetStart > summaryStart, "Expected summary_offset_start > summary_start")
        assertTrue(summaryCrc != 0L, "Expected non-zero summary_crc")

        // Verify summary_crc covers [summaryStart, footerOffset + 25)
        val computedSummaryCrc = crc32(bytes, summaryStart.toInt(), (footerOffset + 25) - summaryStart.toInt())
        assertEquals(computedSummaryCrc, summaryCrc, "Footer summary_crc mismatch")

        // 3. Parse Data Section sequentially
        val r = LeReader(bytes, 8, footerOffset)
        val headerRec = r.readRecord()
        assertEquals(McapSpec.OP_HEADER, headerRec.opcode, "First record must be Header (0x01)")
        val hr = LeReader(headerRec.content)
        val profile = hr.readString()
        val library = hr.readString()

        var chunkCount = 0
        var totalMessages = 0L
        val actualChannelCounts = HashMap<Int, Long>()
        val schemaIds = HashSet<Int>()
        val channelIds = HashSet<Int>()
        val metadataByName = LinkedHashMap<String, Map<String, String>>()
        val chunkLengthsByOffset = HashMap<Long, Long>()
        var lastChunkInnerMsgs = emptyMap<Long, Pair<Int, Long>>()
        var dataEndFound = false

        while (r.remaining > 0) {
            val rec = r.readRecord()
            when (rec.opcode) {
                McapSpec.OP_DATA_END -> {
                    assertEquals(4, rec.content.size, "DataEnd content must be 4 bytes")
                    val storedDataCrc = LeReader(rec.content).readU32()
                    val computedDataCrc = crc32(bytes, 0, rec.offset)
                    assertEquals(computedDataCrc, storedDataCrc, "DataEnd data_section_crc mismatch")
                    assertEquals(summaryStart, r.pos.toLong(), "Summary must start immediately after DataEnd")
                    dataEndFound = true
                    break
                }

                McapSpec.OP_SCHEMA -> {
                    val sr = LeReader(rec.content)
                    val id = sr.readU16()
                    assertTrue(id > 0, "Schema ID must be > 0")
                    schemaIds.add(id)
                }

                McapSpec.OP_CHANNEL -> {
                    val cr = LeReader(rec.content)
                    val id = cr.readU16()
                    channelIds.add(id)
                }

                McapSpec.OP_METADATA -> {
                    val mr = LeReader(rec.content)
                    val name = mr.readString()
                    val map = mr.readStringMap()
                    metadataByName[name] = map
                }

                McapSpec.OP_CHUNK -> {
                    chunkCount++
                    chunkLengthsByOffset[rec.offset.toLong()] = rec.totalLength.toLong()
                    val cr = LeReader(rec.content)
                    val msgStart = cr.readU64()
                    val msgEnd = cr.readU64()
                    val uncompressedSize = cr.readU64()
                    val uncompressedCrc = cr.readU32()
                    val compression = cr.readString()
                    val recordsLen = cr.readU64()
                    val rawRecords = cr.readBytes(recordsLen.toInt())

                    assertEquals("", compression, "Expected uncompressed chunk")
                    assertEquals(uncompressedSize, recordsLen, "Uncompressed size mismatch")
                    assertEquals(crc32(rawRecords), uncompressedCrc, "Chunk uncompressed_crc mismatch")

                    val inner = LeReader(rawRecords)
                    val innerMsgMap = HashMap<Long, Pair<Int, Long>>()
                    var minT = Long.MAX_VALUE
                    var maxT = Long.MIN_VALUE
                    while (inner.remaining > 0) {
                        val sub = inner.readRecord()
                        when (sub.opcode) {
                            McapSpec.OP_SCHEMA -> schemaIds.add(LeReader(sub.content).readU16())
                            McapSpec.OP_CHANNEL -> channelIds.add(LeReader(sub.content).readU16())
                            McapSpec.OP_MESSAGE -> {
                                val mr = LeReader(sub.content)
                                val chId = mr.readU16()
                                mr.readU32() // sequence
                                val logTime = mr.readU64()
                                mr.readU64() // publishTime
                                totalMessages++
                                actualChannelCounts[chId] = (actualChannelCounts[chId] ?: 0L) + 1L
                                if (logTime < minT) minT = logTime
                                if (logTime > maxT) maxT = logTime
                                innerMsgMap[sub.offset.toLong()] = chId to logTime
                            }
                            else -> error("Unexpected opcode inside chunk: ${sub.opcode}")
                        }
                    }
                    assertEquals(minT, msgStart, "Chunk message_start_time mismatch")
                    assertEquals(maxT, msgEnd, "Chunk message_end_time mismatch")
                    lastChunkInnerMsgs = innerMsgMap
                }

                McapSpec.OP_MESSAGE_INDEX -> {
                    val mir = LeReader(rec.content)
                    val chId = mir.readU16()
                    val byteLen = mir.readU32().toInt()
                    assertEquals(0, byteLen % 16)
                    repeat(byteLen / 16) {
                        val ts = mir.readU64()
                        val off = mir.readU64()
                        assertEquals(
                            chId to ts,
                            lastChunkInnerMsgs[off],
                            "MessageIndex entry does not match inner chunk message at offset $off",
                        )
                    }
                }

                else -> error("Unexpected opcode in Data section: ${rec.opcode}")
            }
        }
        assertTrue(dataEndFound, "DataEnd (0x0F) record missing")

        // 4. Parse Summary Section and check Statistics & ChunkIndex
        val sr = LeReader(bytes, summaryStart.toInt(), summaryOffsetStart.toInt())
        var statsMsgCount = -1L
        var statsSchemaCount = -1
        var statsChannelCount = -1
        var statsMetadataCount = -1
        var statsChunkCount = -1
        var statsStartTime = -1L
        var statsEndTime = -1L
        val statsChannelCounts = HashMap<Int, Long>()
        var chunkIndexCount = 0

        while (sr.remaining > 0) {
            val rec = sr.readRecord()
            when (rec.opcode) {
                McapSpec.OP_CHUNK_INDEX -> {
                    chunkIndexCount++
                    val cir = LeReader(rec.content)
                    cir.readU64() // start
                    cir.readU64() // end
                    val ckOffset = cir.readU64()
                    val ckLength = cir.readU64()
                    assertEquals(chunkLengthsByOffset[ckOffset], ckLength, "ChunkIndex chunk_length mismatch")
                }

                McapSpec.OP_STATISTICS -> {
                    val st = LeReader(rec.content)
                    statsMsgCount = st.readU64()
                    statsSchemaCount = st.readU16()
                    statsChannelCount = st.readU32().toInt()
                    assertEquals(0L, st.readU32(), "Expected attachment_count == 0")
                    statsMetadataCount = st.readU32().toInt()
                    statsChunkCount = st.readU32().toInt()
                    statsStartTime = st.readU64()
                    statsEndTime = st.readU64()
                    val mapBytes = st.readU32().toInt()
                    assertEquals(0, mapBytes % 10)
                    repeat(mapBytes / 10) {
                        val chId = st.readU16()
                        val cnt = st.readU64()
                        statsChannelCounts[chId] = cnt
                    }
                }
            }
        }

        assertEquals(chunkCount, chunkIndexCount, "ChunkIndex count must match Chunk count")
        assertEquals(totalMessages, statsMsgCount, "Statistics.message_count mismatch")
        assertEquals(schemaIds.size, statsSchemaCount, "Statistics.schema_count mismatch")
        assertEquals(channelIds.size, statsChannelCount, "Statistics.channel_count mismatch")
        assertEquals(metadataByName.size, statsMetadataCount, "Statistics.metadata_count mismatch")
        assertEquals(chunkCount, statsChunkCount, "Statistics.chunk_count mismatch")
        assertEquals(actualChannelCounts, statsChannelCounts, "Statistics.channel_message_counts mismatch")

        // 5. Verify SummaryOffset section
        val sor = LeReader(bytes, summaryOffsetStart.toInt(), footerOffset)
        var summaryOffsetCount = 0
        while (sor.remaining > 0) {
            val rec = sor.readRecord()
            assertEquals(McapSpec.OP_SUMMARY_OFFSET, rec.opcode)
            assertEquals(17, rec.content.size)
            val s = LeReader(rec.content)
            val groupOp = s.readU8()
            val gStart = s.readU64().toInt()
            val gLen = s.readU64().toInt()
            assertTrue(gStart >= summaryStart && gStart + gLen <= summaryOffsetStart)
            val gr = LeReader(bytes, gStart, gStart + gLen)
            assertTrue(gr.remaining > 0)
            while (gr.remaining > 0) {
                assertEquals(groupOp, gr.readRecord().opcode)
            }
            summaryOffsetCount++
        }
        assertTrue(summaryOffsetCount >= 1, "Expected at least Statistics SummaryOffset record")

        return VerifiedMcapSummary(
            profile = profile,
            library = library,
            chunkCount = chunkCount,
            totalMessages = totalMessages,
            schemaCount = schemaIds.size,
            channelCount = channelIds.size,
            metadataCount = metadataByName.size,
            messageStartTime = statsStartTime,
            messageEndTime = statsEndTime,
            channelCounts = statsChannelCounts,
            metadataByName = metadataByName,
            summaryStart = summaryStart,
            summaryOffsetStart = summaryOffsetStart,
        )
    }

    @Test
    fun testMultiTopicMultiChunkMcapWriter() {
        val baos = ByteArrayOutputStream()
        val writer = McapWriter(
            output = baos,
            profile = "",
            library = "NodeDeck-Test/1.0",
            chunkTargetBytes = 1024, // Force multiple chunks
            useChunks = true,
        )

        writer.start()
        writer.addNodeDeckInfo(
            wallClockOffsetNs = 1_700_000_000_000_000_000L,
            timestampSource = "REALTIME_BOOTTIME",
            mountOrientation = "landscape_left",
            extra = mapOf("device_model" to "Pixel 9 Pro"),
        )

        val imuSpec = TopicCatalog.specFor(TopicCatalog.IMU_RAW)
        val poseSpec = TopicCatalog.specFor(TopicCatalog.ARCORE_POSE)
        val imgSpec = TopicCatalog.specFor(TopicCatalog.CAMERA_RGB_COMPRESSED)

        val imuSchemaId = writer.registerSchema(imuSpec.schemaName, imuSpec.schemaEncoding, imuSpec.schemaJson.toByteArray())
        val poseSchemaId = writer.registerSchema(poseSpec.schemaName, poseSpec.schemaEncoding, poseSpec.schemaJson.toByteArray())
        val imgSchemaId = writer.registerSchema(imgSpec.schemaName, imgSpec.schemaEncoding, imgSpec.schemaJson.toByteArray())

        // Schema deduplication check
        assertEquals(
            imuSchemaId,
            writer.registerSchema(imuSpec.schemaName, imuSpec.schemaEncoding, imuSpec.schemaJson.toByteArray()),
        )

        val imuCh = writer.registerChannel(imuSchemaId, imuSpec.topic, imuSpec.encoding)
        val poseCh = writer.registerChannel(poseSchemaId, poseSpec.topic, poseSpec.encoding)
        val imgCh = writer.registerChannel(imgSchemaId, imgSpec.topic, imgSpec.encoding)

        val baseTimeNs = 10_000_000_000L
        for (i in 0 until 40) {
            val tNs = baseTimeNs + i * 10_000_000L
            val imuPayload = """{"timestamp":{"sec":${tNs / 1_000_000_000L},"nsec":${tNs % 1_000_000_000L}},"accel":{"x":0.1,"y":0.2,"z":9.81},"gyro":{"x":0.0,"y":0.0,"z":0.01},"seq":$i}"""
            writer.addMessage(imuCh, logTimeNs = tNs, publishTimeNs = tNs - 1000L, data = imuPayload.toByteArray())

            if (i % 2 == 0) {
                val posePayload = """{"timestamp":{"sec":${tNs / 1_000_000_000L},"nsec":${tNs % 1_000_000_000L}},"frame_id":"odom","pose":{"position":{"x":${i * 0.05},"y":0.0,"z":0.0},"orientation":{"x":0,"y":0,"z":0,"w":1}}}"""
                writer.addMessage(poseCh, logTimeNs = tNs + 1_000_000L, data = posePayload.toByteArray())
            }
            if (i % 5 == 0) {
                val imgPayload = """{"timestamp":{"sec":${tNs / 1_000_000_000L},"nsec":${tNs % 1_000_000_000L}},"frame_id":"camera_optical","format":"jpeg","data":"${"A".repeat(256)}"}"""
                writer.addMessage(imgCh, logTimeNs = tNs + 2_000_000L, data = imgPayload.toByteArray())
            }
            if (i == 17) {
                // Explicit crash-resilience flush mid-stream
                writer.flushChunk()
            }
        }

        writer.finish()
        assertTrue(writer.isFinished)

        val summary = verifyMcapBytes(baos.toByteArray())
        assertEquals("", summary.profile)
        assertEquals("NodeDeck-Test/1.0", summary.library)
        assertTrue(summary.chunkCount >= 4, "Expected multiple chunks, got ${summary.chunkCount}")
        assertEquals(40L + 20L + 8L, summary.totalMessages)
        assertEquals(3, summary.schemaCount)
        assertEquals(3, summary.channelCount)
        assertEquals(1, summary.metadataCount)
        assertEquals(baseTimeNs, summary.messageStartTime)
        assertEquals(baseTimeNs + 39 * 10_000_000L, summary.messageEndTime)
        assertEquals(mapOf(imuCh to 40L, poseCh to 20L, imgCh to 8L), summary.channelCounts)

        val info = assertNotNull(summary.metadataByName[McapSpec.METADATA_NODEDECK_INFO])
        assertEquals("1700000000000000000", info["wall_clock_offset_ns"])
        assertEquals("REALTIME_BOOTTIME", info["timestamp_source"])
        assertEquals("landscape_left", info["mount_orientation"])
        assertEquals("Pixel 9 Pro", info["device_model"])
    }

    @Test
    fun testEmptyMcapRecordingIsValid() {
        val baos = ByteArrayOutputStream()
        McapWriter(output = baos).use { writer ->
            writer.start()
            writer.finish()
        }

        val summary = verifyMcapBytes(baos.toByteArray())
        assertEquals(0, summary.chunkCount)
        assertEquals(0L, summary.totalMessages)
        assertEquals(0L, summary.messageStartTime)
        assertEquals(0L, summary.messageEndTime)
    }

    @Test
    fun testMcapRecorderAdapterLifecycleAndSidecar() = runTest {
        val tmpDir = Files.createTempDirectory("nodedeck-mcap-test-").toFile()
        try {
            var fakeBootNs = 1_000_000_000L
            val clock = TimeSyncClock(
                boottimeNsProvider = { fakeBootNs },
                monotonicNsProvider = { fakeBootNs },
                wallClockMsProvider = { 1_700_000_000_000L },
            )
            val adapter = McapRecorderAdapter(
                outputDir = tmpDir,
                clock = clock,
                timestampSource = "REALTIME_BOOTTIME",
                mountOrientation = "portrait",
                chunkTargetBytes = 1024,
                flushIntervalMs = 0L,
            )

            assertFalse(adapter.status.value.isRecording)
            assertNull(adapter.stopRecording())

            val mcapFile = adapter.startRecording(
                fileName = "ep_001",
                metadata = mapOf("robot_id" to "rover-alpha"),
                episodeId = "ep_001",
                taskDescription = "Pick and place red cube",
                operator = "alice",
            )
            assertTrue(adapter.status.value.isRecording)
            assertTrue(adapter.isRunning.value)
            assertEquals(mcapFile, adapter.status.value.activeFile)
            assertEquals("ep_001", adapter.status.value.activeEpisodeId)

            // Emit EpisodeMeta START
            val epStart = EpisodeMetaMsg(
                timestamp = TimeSyncClock.toFoxgloveTime(fakeBootNs),
                episode_id = "ep_001",
                status = EpisodeStatus.START,
                task_description = "Pick and place red cube",
                operator = "alice",
            )
            adapter.onEnvelope(
                NodeEnvelope(
                    topic = TopicCatalog.EPISODE_META,
                    schemaName = TopicCatalog.specFor(TopicCatalog.EPISODE_META).schemaName,
                    encoding = "json",
                    publishTimeNs = fakeBootNs,
                    logTimeNs = fakeBootNs,
                    payload = json.encodeToString(EpisodeMetaMsg.serializer(), epStart).toByteArray(),
                    decoded = epStart,
                ),
            )

            // Emit multi-topic sensor envelopes
            for (i in 0 until 25) {
                fakeBootNs += 20_000_000L // +20ms (50Hz)
                val imu = ImuRawMsg(
                    timestamp = TimeSyncClock.toFoxgloveTime(fakeBootNs),
                    accel = Vec3(0.0, 0.0, 9.81),
                    gyro = Vec3(0.01, -0.02, 0.03),
                )
                adapter.onEnvelope(
                    NodeEnvelope(
                        topic = TopicCatalog.IMU_RAW,
                        schemaName = TopicCatalog.specFor(TopicCatalog.IMU_RAW).schemaName,
                        encoding = "json",
                        publishTimeNs = fakeBootNs,
                        logTimeNs = fakeBootNs,
                        payload = json.encodeToString(ImuRawMsg.serializer(), imu).toByteArray(),
                        decoded = imu,
                    ),
                )

                if (i % 5 == 0) {
                    val pose = PoseInFrameMsg(
                        timestamp = TimeSyncClock.toFoxgloveTime(fakeBootNs),
                        frame_id = "odom",
                        pose = Pose3D(position = Vec3(i * 0.1, 0.0, 0.0), orientation = Quaternion.IDENTITY),
                    )
                    adapter.onEnvelope(
                        NodeEnvelope(
                            topic = TopicCatalog.ARCORE_POSE,
                            schemaName = TopicCatalog.specFor(TopicCatalog.ARCORE_POSE).schemaName,
                            encoding = "json",
                            publishTimeNs = fakeBootNs,
                            logTimeNs = fakeBootNs,
                            payload = json.encodeToString(PoseInFrameMsg.serializer(), pose).toByteArray(),
                            decoded = pose,
                        ),
                    )

                    val img = CompressedImageMsg(
                        timestamp = TimeSyncClock.toFoxgloveTime(fakeBootNs),
                        data = "ZmFrZWpwZWc=".repeat(16),
                        format = "jpeg",
                        width = 640,
                        height = 480,
                    )
                    adapter.onEnvelope(
                        NodeEnvelope(
                            topic = TopicCatalog.CAMERA_RGB_COMPRESSED,
                            schemaName = TopicCatalog.specFor(TopicCatalog.CAMERA_RGB_COMPRESSED).schemaName,
                            encoding = "json",
                            publishTimeNs = fakeBootNs,
                            logTimeNs = fakeBootNs,
                            payload = json.encodeToString(CompressedImageMsg.serializer(), img).toByteArray(),
                            decoded = img,
                        ),
                    )
                }
            }

            val midStatus = adapter.status.value
            assertTrue(midStatus.isRecording)
            assertEquals(1L + 25L + 5L + 5L, midStatus.messageCount)
            assertTrue(midStatus.bytesWritten > 0L)
            assertEquals(500L, midStatus.durationMs)

            val finishedFile = assertNotNull(adapter.stopRecording(successFlag = true))
            assertEquals(mcapFile, finishedFile)
            assertTrue(finishedFile.exists())
            assertFalse(adapter.status.value.isRecording)
            assertNull(adapter.status.value.activeFile)

            // Verify MCAP binary integrity
            val verified = verifyMcapBytes(finishedFile.readBytes())
            assertEquals(36L, verified.totalMessages)
            assertEquals(4, verified.channelCount)
            assertTrue(verified.chunkCount >= 2)
            val nodedeckInfo = assertNotNull(verified.metadataByName[McapSpec.METADATA_NODEDECK_INFO])
            assertEquals("rover-alpha", nodedeckInfo["robot_id"])
            assertEquals("ep_001", nodedeckInfo["episode_id"])

            // Verify LeRobot-friendly sidecar episode_meta.json
            val sidecarFile = assertNotNull(adapter.lastSidecarFile)
            assertEquals(McapRecorderAdapter.sidecarFileFor(finishedFile), sidecarFile)
            assertTrue(sidecarFile.exists())
            val manifest = json.decodeFromString(EpisodeSidecarManifest.serializer(), sidecarFile.readText())
            assertEquals("ep_001", manifest.episode_id)
            assertEquals("ep_001.mcap", manifest.mcap_file)
            assertEquals("Pick and place red cube", manifest.task_description)
            assertEquals("alice", manifest.operator)
            assertEquals(true, manifest.success_flag)
            assertEquals(36L, manifest.message_count)
            assertEquals(4, manifest.topics.size)
            assertEquals("rover-alpha", manifest.metadata["robot_id"])
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun testMcapRecorderAdapterDiscardDeletesFile() = runTest {
        val tmpDir = Files.createTempDirectory("nodedeck-mcap-discard-").toFile()
        try {
            val adapter = McapRecorderAdapter(outputDir = tmpDir, flushIntervalMs = 0L)
            val file = adapter.startRecording("ep_discard")
            assertTrue(file.exists())

            adapter.onEnvelope(
                NodeEnvelope(
                    topic = TopicCatalog.IMU_RAW,
                    schemaName = "nodedeck.ImuRaw",
                    encoding = "json",
                    publishTimeNs = 100L,
                    logTimeNs = 100L,
                    payload = """{"test":1}""".toByteArray(),
                ),
            )

            assertTrue(adapter.discardRecording())
            assertFalse(file.exists(), "Discarded .mcap file must be deleted")
            assertFalse(adapter.status.value.isRecording)
            assertEquals(0L, adapter.status.value.messageCount)
            assertFalse(adapter.discardRecording(), "Second discard should return false")
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
