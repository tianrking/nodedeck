package eu.w0x7ce.nodedeck.mcap

import eu.w0x7ce.nodedeck.core.bus.NodeEnvelope
import eu.w0x7ce.nodedeck.core.bus.ProtocolAdapter
import eu.w0x7ce.nodedeck.core.model.EpisodeMetaMsg
import eu.w0x7ce.nodedeck.core.model.TopicCatalog
import eu.w0x7ce.nodedeck.core.time.TimeSyncClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Live recording telemetry exposed by [McapRecorderAdapter].
 */
data class RecordingStatus(
    val isRecording: Boolean = false,
    val activeFile: File? = null,
    val messageCount: Long = 0L,
    val bytesWritten: Long = 0L,
    val durationMs: Long = 0L,
    val activeEpisodeId: String? = null,
)

@Serializable
data class TopicRecordingSummary(
    val topic: String,
    val schema_name: String,
    val encoding: String,
    val message_count: Long,
    val first_timestamp_ns: Long,
    val last_timestamp_ns: Long,
    val approx_hz: Double,
)

/**
 * LeRobot-friendly JSON sidecar manifest written alongside a recorded `.mcap` episode.
 */
@Serializable
data class EpisodeSidecarManifest(
    val schema_version: String = "1.0",
    val format: String = "mcap-v0",
    val episode_id: String,
    val mcap_file: String,
    val task_description: String = "",
    val operator: String = "default",
    val success_flag: Boolean? = null,
    val started_at_ns: Long,
    val stopped_at_ns: Long,
    val duration_ms: Long,
    val wall_clock_offset_ns: Long,
    val timestamp_source: String,
    val mount_orientation: String,
    val message_count: Long,
    val bytes_written: Long,
    val chunk_count: Int,
    val topics: List<TopicRecordingSummary>,
    val metadata: Map<String, String> = emptyMap(),
)

/**
 * [ProtocolAdapter] that streams [NodeEnvelope] messages from `NodeBus` into MCAP v0 files.
 *
 * Features:
 * - Auto-registers MCAP schemas and channels from [TopicCatalog] on first message per topic.
 * - Writes `nodedeck.info` metadata (`wall_clock_offset_ns`, `timestamp_source`, `mount_orientation`).
 * - Periodically flushes chunks for crash resilience.
 * - Writes a LeRobot-friendly `episode_meta.json` sidecar manifest alongside `.mcap` on stop.
 */
class McapRecorderAdapter(
    private val outputDir: File,
    private val clock: TimeSyncClock = TimeSyncClock(),
    private val timestampSource: String = "CLOCK_BOOTTIME",
    private val mountOrientation: String = "portrait",
    private val chunkTargetBytes: Int = McapWriter.DEFAULT_CHUNK_TARGET_BYTES,
    private val flushIntervalMs: Long = 2_000L,
    private val json: Json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    },
) : ProtocolAdapter {

    companion object {
        /**
         * Returns the canonical sidecar manifest path alongside [mcapFile]
         * (e.g. `ep_001.mcap` -> `ep_001.episode_meta.json`).
         */
        fun sidecarFileFor(mcapFile: File): File =
            File(mcapFile.parentFile, "${mcapFile.nameWithoutExtension}.episode_meta.json")
    }

    private class TopicAccumulator(
        val topic: String,
        val schemaName: String,
        val encoding: String,
    ) {
        var count: Long = 0L
        var firstTimeNs: Long = Long.MAX_VALUE
        var lastTimeNs: Long = Long.MIN_VALUE

        fun record(timeNs: Long) {
            count++
            if (timeNs < firstTimeNs) firstTimeNs = timeNs
            if (timeNs > lastTimeNs) lastTimeNs = timeNs
        }

        fun toSummary(): TopicRecordingSummary {
            val first = if (count > 0L) firstTimeNs else 0L
            val last = if (count > 0L) lastTimeNs else 0L
            val dtSec = (last - first) / 1_000_000_000.0
            val hz = if (count > 1L && dtSec > 0.0) (count - 1L) / dtSec else 0.0
            return TopicRecordingSummary(
                topic = topic,
                schema_name = schemaName,
                encoding = encoding,
                message_count = count,
                first_timestamp_ns = first,
                last_timestamp_ns = last,
                approx_hz = hz,
            )
        }
    }

    private class ActiveSession(
        val file: File,
        val writer: McapWriter,
        val startBoottimeNs: Long,
        var lastFlushWallMs: Long,
        val timestampSource: String,
        val mountOrientation: String,
        val metadata: MutableMap<String, String>,
        var episodeId: String,
        var taskDescription: String,
        var operator: String,
        var successFlag: Boolean?,
    ) {
        val topicToChannelId = HashMap<String, Int>()
        val topicStats = LinkedHashMap<String, TopicAccumulator>()
    }

    override val name: String = "MCAP Recorder"

    private val _isRunning = MutableStateFlow(false)
    override val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _status = MutableStateFlow(RecordingStatus())
    val status: StateFlow<RecordingStatus> = _status.asStateFlow()

    private val sessionLock = Any()
    private var activeSession: ActiveSession? = null

    @Volatile
    var lastSidecarFile: File? = null
        private set

    override fun start() {
        _isRunning.value = true
    }

    override fun stop() {
        stopRecording()
        _isRunning.value = false
    }

    /**
     * Begins a new MCAP v0 recording session inside [outputDir].
     * If a previous recording is active, it is cleanly stopped first.
     */
    fun startRecording(
        fileName: String,
        metadata: Map<String, String> = emptyMap(),
        episodeId: String? = null,
        taskDescription: String = "",
        operator: String = "default",
    ): File = synchronized(sessionLock) {
        if (activeSession != null) {
            stopRecordingLocked(successFlag = null, writeSidecar = true, sidecarFile = null)
        }

        if (!outputDir.exists()) {
            outputDir.mkdirs()
        }

        val normalizedName = if (fileName.endsWith(".mcap", ignoreCase = true)) {
            fileName
        } else {
            "$fileName.mcap"
        }
        val targetFile = File(outputDir, normalizedName)
        targetFile.parentFile?.let { parent ->
            if (!parent.exists()) parent.mkdirs()
        }

        val resolvedEpisodeId = episodeId
            ?: metadata["episode_id"]
            ?: targetFile.nameWithoutExtension
        val resolvedTask = taskDescription.ifBlank { metadata["task_description"].orEmpty() }
        val resolvedOperator = if (operator != "default") {
            operator
        } else {
            metadata["operator"] ?: "default"
        }
        val resolvedTsSource = metadata["timestamp_source"] ?: timestampSource
        val resolvedMount = metadata["mount_orientation"] ?: mountOrientation

        val bufferedOut = BufferedOutputStream(FileOutputStream(targetFile), 64 * 1024)
        val writer = McapWriter(
            output = bufferedOut,
            profile = "",
            library = McapWriter.DEFAULT_LIBRARY,
            chunkTargetBytes = chunkTargetBytes,
            useChunks = true,
            closeStreamOnFinish = true,
        )
        writer.start()

        val infoExtra = LinkedHashMap<String, String>()
        infoExtra["episode_id"] = resolvedEpisodeId
        if (resolvedTask.isNotBlank()) infoExtra["task_description"] = resolvedTask
        infoExtra["operator"] = resolvedOperator
        for ((k, v) in metadata) {
            if (k !in infoExtra) {
                infoExtra[k] = v
            }
        }
        writer.addNodeDeckInfo(
            wallClockOffsetNs = clock.wallClockOffsetNs,
            timestampSource = resolvedTsSource,
            mountOrientation = resolvedMount,
            extra = infoExtra,
        )

        val nowBootNs = clock.nowBoottimeNs()
        val session = ActiveSession(
            file = targetFile,
            writer = writer,
            startBoottimeNs = nowBootNs,
            lastFlushWallMs = System.currentTimeMillis(),
            timestampSource = resolvedTsSource,
            mountOrientation = resolvedMount,
            metadata = LinkedHashMap(metadata),
            episodeId = resolvedEpisodeId,
            taskDescription = resolvedTask,
            operator = resolvedOperator,
            successFlag = null,
        )
        activeSession = session
        _isRunning.value = true
        _status.value = RecordingStatus(
            isRecording = true,
            activeFile = targetFile,
            messageCount = 0L,
            bytesWritten = writer.bytesWritten,
            durationMs = 0L,
            activeEpisodeId = resolvedEpisodeId,
        )
        targetFile
    }

    /**
     * Stops the current recording, finalizes the MCAP v0 file (DataEnd + Summary + Footer + CRCs),
     * and optionally writes a LeRobot-friendly `episode_meta.json` sidecar manifest alongside it.
     *
     * @return the finalized `.mcap` [File], or `null` if no recording was active.
     */
    fun stopRecording(
        successFlag: Boolean? = null,
        writeSidecar: Boolean = true,
        sidecarFile: File? = null,
    ): File? = synchronized(sessionLock) {
        stopRecordingLocked(successFlag, writeSidecar, sidecarFile)
    }

    /**
     * Aborts the active recording and deletes the in-progress `.mcap` file.
     *
     * @return `true` if an active recording was discarded, `false` if none was active.
     */
    fun discardRecording(): Boolean = synchronized(sessionLock) {
        val session = activeSession ?: return@synchronized false
        activeSession = null
        try {
            session.writer.close()
        } catch (_: Throwable) {
            // Best-effort cleanup when discarding
        }
        if (session.file.exists()) {
            session.file.delete()
        }
        val sidecar = sidecarFileFor(session.file)
        if (sidecar.exists()) {
            sidecar.delete()
        }
        _status.value = RecordingStatus()
        true
    }

    /**
     * Manually flushes the active chunk to disk without ending the recording.
     */
    fun flush() = synchronized(sessionLock) {
        val session = activeSession ?: return@synchronized
        session.writer.flushChunk()
        session.lastFlushWallMs = System.currentTimeMillis()
        updateStatusLocked(session)
    }

    override suspend fun onEnvelope(envelope: NodeEnvelope) {
        synchronized(sessionLock) {
            val session = activeSession ?: return
            val channelId = session.topicToChannelId.getOrPut(envelope.topic) {
                registerTopicChannelLocked(session, envelope)
            }

            session.writer.addMessage(
                channelId = channelId,
                logTimeNs = envelope.logTimeNs,
                publishTimeNs = envelope.publishTimeNs,
                data = envelope.payload,
            )

            session.topicStats[envelope.topic]?.record(envelope.logTimeNs)

            if (envelope.topic == TopicCatalog.EPISODE_META) {
                captureEpisodeMetaLocked(session, envelope)
            }

            if (flushIntervalMs > 0L) {
                val nowMs = System.currentTimeMillis()
                if (nowMs - session.lastFlushWallMs >= flushIntervalMs) {
                    session.writer.flushChunk()
                    session.lastFlushWallMs = nowMs
                }
            }

            updateStatusLocked(session)
        }
    }

    private fun registerTopicChannelLocked(session: ActiveSession, envelope: NodeEnvelope): Int {
        val catalogSpec = TopicCatalog.specFor(envelope.topic)
        val schemaName = envelope.schemaName.ifBlank { catalogSpec.schemaName }
        val encoding = envelope.encoding.ifBlank { catalogSpec.encoding }
        val schemaJson = if (schemaName == catalogSpec.schemaName) {
            catalogSpec.schemaJson
        } else {
            TopicCatalog.SCHEMA_GENERIC_OBJECT
        }

        val schemaId = session.writer.registerSchema(
            name = schemaName,
            encoding = catalogSpec.schemaEncoding,
            data = schemaJson.toByteArray(Charsets.UTF_8),
        )
        val channelId = session.writer.registerChannel(
            schemaId = schemaId,
            topic = envelope.topic,
            messageEncoding = encoding,
            metadata = mapOf("nodedeck.schema" to schemaName),
        )
        session.topicStats.putIfAbsent(
            envelope.topic,
            TopicAccumulator(
                topic = envelope.topic,
                schemaName = schemaName,
                encoding = encoding,
            ),
        )
        return channelId
    }

    private fun captureEpisodeMetaLocked(session: ActiveSession, envelope: NodeEnvelope) {
        val msg: EpisodeMetaMsg? = when (val decoded = envelope.decoded) {
            is EpisodeMetaMsg -> decoded
            else -> runCatching {
                json.decodeFromString(EpisodeMetaMsg.serializer(), envelope.payload.decodeToString())
            }.getOrNull()
        }
        if (msg != null) {
            if (msg.episode_id.isNotBlank()) {
                session.episodeId = msg.episode_id
            }
            if (msg.task_description.isNotBlank()) {
                session.taskDescription = msg.task_description
            }
            if (msg.operator.isNotBlank()) {
                session.operator = msg.operator
            }
            if (msg.success_flag != null) {
                session.successFlag = msg.success_flag
            }
        }
    }

    private fun stopRecordingLocked(
        successFlag: Boolean?,
        writeSidecar: Boolean,
        sidecarFile: File?,
    ): File? {
        val session = activeSession ?: return null
        activeSession = null

        val stopBoottimeNs = clock.nowBoottimeNs()
        val durationMs = ((stopBoottimeNs - session.startBoottimeNs).coerceAtLeast(0L)) / 1_000_000L

        session.writer.finish()

        val finalSuccess = successFlag ?: session.successFlag
        if (writeSidecar) {
            val targetSidecar = sidecarFile ?: sidecarFileFor(session.file)
            val manifest = EpisodeSidecarManifest(
                episode_id = session.episodeId,
                mcap_file = session.file.name,
                task_description = session.taskDescription,
                operator = session.operator,
                success_flag = finalSuccess,
                started_at_ns = session.startBoottimeNs,
                stopped_at_ns = stopBoottimeNs,
                duration_ms = durationMs,
                wall_clock_offset_ns = clock.wallClockOffsetNs,
                timestamp_source = session.timestampSource,
                mount_orientation = session.mountOrientation,
                message_count = session.writer.messageCount,
                bytes_written = session.writer.bytesWritten,
                chunk_count = session.writer.chunkCount,
                topics = session.topicStats.values.map { it.toSummary() },
                metadata = session.metadata,
            )
            targetSidecar.writeText(json.encodeToString(manifest), Charsets.UTF_8)
            lastSidecarFile = targetSidecar
        } else {
            lastSidecarFile = null
        }

        _status.value = RecordingStatus(
            isRecording = false,
            activeFile = null,
            messageCount = session.writer.messageCount,
            bytesWritten = session.writer.bytesWritten,
            durationMs = durationMs,
            activeEpisodeId = null,
        )
        return session.file
    }

    private fun updateStatusLocked(session: ActiveSession) {
        val durationMs = ((clock.nowBoottimeNs() - session.startBoottimeNs).coerceAtLeast(0L)) / 1_000_000L
        _status.value = RecordingStatus(
            isRecording = true,
            activeFile = session.file,
            messageCount = session.writer.messageCount,
            bytesWritten = session.writer.bytesWritten,
            durationMs = durationMs,
            activeEpisodeId = session.episodeId,
        )
    }
}
