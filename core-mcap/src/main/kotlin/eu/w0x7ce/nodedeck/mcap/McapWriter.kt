package eu.w0x7ce.nodedeck.mcap

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.OutputStream
import java.util.TreeMap
import java.util.zip.CRC32

/**
 * MCAP v0 record opcodes and format constants per https://mcap.dev/spec.
 */
object McapSpec {
    /** 8-byte leading and trailing MCAP v0 magic bytes: 0x89 'M' 'C' 'A' 'P' '0' '\r' '\n'. */
    val MAGIC: ByteArray = byteArrayOf(
        0x89.toByte(),
        'M'.code.toByte(),
        'C'.code.toByte(),
        'A'.code.toByte(),
        'P'.code.toByte(),
        '0'.code.toByte(),
        '\r'.code.toByte(),
        '\n'.code.toByte(),
    )

    const val OP_HEADER: Int = 0x01
    const val OP_FOOTER: Int = 0x02
    const val OP_SCHEMA: Int = 0x03
    const val OP_CHANNEL: Int = 0x04
    const val OP_MESSAGE: Int = 0x05
    const val OP_CHUNK: Int = 0x06
    const val OP_MESSAGE_INDEX: Int = 0x07
    const val OP_CHUNK_INDEX: Int = 0x08
    const val OP_ATTACHMENT: Int = 0x09
    const val OP_ATTACHMENT_INDEX: Int = 0x0A
    const val OP_STATISTICS: Int = 0x0B
    const val OP_METADATA: Int = 0x0C
    const val OP_METADATA_INDEX: Int = 0x0D
    const val OP_SUMMARY_OFFSET: Int = 0x0E
    const val OP_DATA_END: Int = 0x0F

    const val FOOTER_CONTENT_LENGTH: Long = 20L
    const val FOOTER_RECORD_SIZE: Long = 1L + 8L + FOOTER_CONTENT_LENGTH
    const val SUMMARY_OFFSET_CONTENT_LENGTH: Long = 17L
    const val DATA_END_CONTENT_LENGTH: Long = 4L

    const val METADATA_NODEDECK_INFO: String = "nodedeck.info"
}

/**
 * Pure-Kotlin, zero-JNI, spec-compliant MCAP v0 streaming binary writer.
 *
 * Writes little-endian MCAP v0 files with:
 * - Leading & trailing Magic bytes
 * - Header, Schema, Channel, Message, Chunk (uncompressed `""`), MessageIndex,
 *   ChunkIndex, Metadata, MetadataIndex, Statistics, SummaryOffset, DataEnd, Footer
 * - IEEE CRC-32 checksums for Chunk `uncompressed_crc`, DataEnd `data_section_crc`,
 *   and Footer `summary_crc`
 * - Streaming chunk flush support (`flushChunk()`) for crash resilience
 */
class McapWriter(
    private val output: OutputStream,
    private val profile: String = "",
    private val library: String = DEFAULT_LIBRARY,
    private val chunkTargetBytes: Int = DEFAULT_CHUNK_TARGET_BYTES,
    private val useChunks: Boolean = true,
    private val closeStreamOnFinish: Boolean = true,
) : Closeable {

    companion object {
        const val DEFAULT_CHUNK_TARGET_BYTES: Int = 256 * 1024
        const val DEFAULT_LIBRARY: String = "NodeDeck-core-mcap/1.0"
    }

    private data class SchemaDef(
        val id: Int,
        val name: String,
        val encoding: String,
        val data: ByteArray,
    )

    private data class ChannelDef(
        val id: Int,
        val schemaId: Int,
        val topic: String,
        val messageEncoding: String,
        val metadata: Map<String, String>,
    )

    private data class MessageIndexEntry(
        val timestampNs: Long,
        val offsetInChunk: Long,
    )

    private data class ChunkIndexEntry(
        val messageStartTime: Long,
        val messageEndTime: Long,
        val chunkStartOffset: Long,
        val chunkLength: Long,
        val messageIndexOffsets: Map<Int, Long>,
        val messageIndexLength: Long,
        val compression: String,
        val compressedSize: Long,
        val uncompressedSize: Long,
    )

    private data class MetadataIndexEntry(
        val offset: Long,
        val length: Long,
        val name: String,
    )

    private data class SummaryOffsetEntry(
        val groupOpcode: Int,
        val groupStart: Long,
        val groupLength: Long,
    )

    private enum class CrcMode {
        DATA,
        SUMMARY,
        NONE,
    }

    private class CrcCountingStream(private val delegate: OutputStream) {
        var position: Long = 0L
            private set

        var crcMode: CrcMode = CrcMode.DATA

        private val dataCrc = CRC32()
        private val summaryCrc = CRC32()

        fun write(bytes: ByteArray, off: Int = 0, len: Int = bytes.size) {
            if (len == 0) return
            delegate.write(bytes, off, len)
            position += len.toLong()
            when (crcMode) {
                CrcMode.DATA -> dataCrc.update(bytes, off, len)
                CrcMode.SUMMARY -> summaryCrc.update(bytes, off, len)
                CrcMode.NONE -> Unit
            }
        }

        fun writeByte(value: Int) {
            val b = byteArrayOf(value.toByte())
            write(b, 0, 1)
        }

        fun dataCrcValue(): Long = dataCrc.value

        fun summaryCrcValue(): Long = summaryCrc.value

        fun flush() = delegate.flush()

        fun close() = delegate.close()
    }

    private class LeBuffer(initialCapacity: Int = 256) : ByteArrayOutputStream(initialCapacity) {
        fun writeU8(value: Int) {
            write(value and 0xFF)
        }

        fun writeU16(value: Int) {
            require(value in 0..0xFFFF) { "uint16 out of range: $value" }
            write(value and 0xFF)
            write((value ushr 8) and 0xFF)
        }

        fun writeU32(value: Long) {
            require(value in 0L..0xFFFF_FFFFL) { "uint32 out of range: $value" }
            write((value and 0xFFL).toInt())
            write(((value ushr 8) and 0xFFL).toInt())
            write(((value ushr 16) and 0xFFL).toInt())
            write(((value ushr 24) and 0xFFL).toInt())
        }

        fun writeU64(value: Long) {
            write((value and 0xFFL).toInt())
            write(((value ushr 8) and 0xFFL).toInt())
            write(((value ushr 16) and 0xFFL).toInt())
            write(((value ushr 24) and 0xFFL).toInt())
            write(((value ushr 32) and 0xFFL).toInt())
            write(((value ushr 40) and 0xFFL).toInt())
            write(((value ushr 48) and 0xFFL).toInt())
            write(((value ushr 56) and 0xFFL).toInt())
        }

        fun writeString(value: String) {
            val utf8 = value.toByteArray(Charsets.UTF_8)
            writeU32(utf8.size.toLong())
            write(utf8, 0, utf8.size)
        }

        fun writePrefixedBytes(value: ByteArray) {
            writeU32(value.size.toLong())
            write(value, 0, value.size)
        }

        fun writeStringMap(map: Map<String, String>) {
            val inner = LeBuffer(64)
            for ((k, v) in map) {
                inner.writeString(k)
                inner.writeString(v)
            }
            val bytes = inner.toByteArray()
            writeU32(bytes.size.toLong())
            write(bytes, 0, bytes.size)
        }

        fun writeRecord(opcode: Int, content: ByteArray) {
            writeU8(opcode)
            writeU64(content.size.toLong())
            write(content, 0, content.size)
        }
    }

    private val lock = Any()
    private val stream = CrcCountingStream(output)

    private var started: Boolean = false
    private var finished: Boolean = false
    private var closed: Boolean = false

    private var nextSchemaId: Int = 1
    private var nextChannelId: Int = 1

    private val schemasById = TreeMap<Int, SchemaDef>()
    private val channelsById = TreeMap<Int, ChannelDef>()
    private val channelMessageCounts = TreeMap<Int, Long>()
    private val channelSequences = HashMap<Int, Long>()

    private val chunkIndices = ArrayList<ChunkIndexEntry>()
    private val metadataIndices = ArrayList<MetadataIndexEntry>()

    private var totalMessageCount: Long = 0L
    private var globalMinLogTime: Long = Long.MAX_VALUE
    private var globalMaxLogTime: Long = Long.MIN_VALUE

    // Active chunk buffer state
    private val chunkBuffer = LeBuffer(if (useChunks) chunkTargetBytes.coerceAtLeast(1024) else 64)
    private val chunkMessageIndexMap = TreeMap<Int, MutableList<MessageIndexEntry>>()
    private var chunkMessageCount: Int = 0
    private var chunkMinLogTime: Long = Long.MAX_VALUE
    private var chunkMaxLogTime: Long = Long.MIN_VALUE

    val bytesWritten: Long
        get() = synchronized(lock) { stream.position + chunkBuffer.size().toLong() }

    val messageCount: Long
        get() = synchronized(lock) { totalMessageCount }

    val chunkCount: Int
        get() = synchronized(lock) { chunkIndices.size }

    val schemaCount: Int
        get() = synchronized(lock) { schemasById.size }

    val channelCount: Int
        get() = synchronized(lock) { channelsById.size }

    val metadataCount: Int
        get() = synchronized(lock) { metadataIndices.size }

    val isFinished: Boolean
        get() = synchronized(lock) { finished }

    /**
     * Writes the leading 8-byte Magic and the Header record (0x01).
     * Idempotent: calling `start()` more than once is a no-op.
     */
    fun start() = synchronized(lock) {
        check(!finished) { "McapWriter is already finished" }
        if (started) return@synchronized
        started = true
        stream.crcMode = CrcMode.DATA
        stream.write(McapSpec.MAGIC)
        val headerContent = LeBuffer(64).apply {
            writeString(profile)
            writeString(library)
        }.toByteArray()
        writeRecordToStream(McapSpec.OP_HEADER, headerContent)
    }

    /**
     * Registers a Schema record (0x03) and returns its uint16 ID (>= 1).
     * Identical `(name, encoding, data)` definitions are deduplicated and return the existing ID.
     */
    fun registerSchema(name: String, encoding: String, data: ByteArray): Int = synchronized(lock) {
        ensureOpenAndStarted()
        for (existing in schemasById.values) {
            if (existing.name == name && existing.encoding == encoding && existing.data.contentEquals(data)) {
                return@synchronized existing.id
            }
        }
        check(nextSchemaId <= 0xFFFF) { "Maximum MCAP schema ID (65535) exceeded" }
        val id = nextSchemaId++
        val def = SchemaDef(id = id, name = name, encoding = encoding, data = data.copyOf())
        schemasById[id] = def

        val content = encodeSchemaContent(def)
        writeDataRecord(McapSpec.OP_SCHEMA, content)
        id
    }

    /**
     * Registers a Channel record (0x04) and returns its uint16 ID.
     * Identical `(topic, schemaId, messageEncoding, metadata)` registrations return the existing ID.
     */
    fun registerChannel(
        schemaId: Int,
        topic: String,
        messageEncoding: String,
        metadata: Map<String, String> = emptyMap(),
    ): Int = synchronized(lock) {
        ensureOpenAndStarted()
        require(schemaId == 0 || schemasById.containsKey(schemaId)) {
            "Unknown schemaId=$schemaId; register schema first or pass 0"
        }
        for (existing in channelsById.values) {
            if (
                existing.topic == topic &&
                existing.schemaId == schemaId &&
                existing.messageEncoding == messageEncoding &&
                existing.metadata == metadata
            ) {
                return@synchronized existing.id
            }
        }
        check(nextChannelId <= 0xFFFF) { "Maximum MCAP channel ID (65535) exceeded" }
        val id = nextChannelId++
        val def = ChannelDef(
            id = id,
            schemaId = schemaId,
            topic = topic,
            messageEncoding = messageEncoding,
            metadata = LinkedHashMap(metadata),
        )
        channelsById[id] = def

        val content = encodeChannelContent(def)
        writeDataRecord(McapSpec.OP_CHANNEL, content)
        id
    }

    /**
     * Appends a Message record (0x05) on the given registered channel.
     * Automatically flushes the active chunk once `chunkTargetBytes` is reached.
     */
    fun addMessage(
        channelId: Int,
        logTimeNs: Long,
        publishTimeNs: Long = logTimeNs,
        data: ByteArray,
        sequence: Int? = null,
    ) = synchronized(lock) {
        ensureOpenAndStarted()
        require(channelsById.containsKey(channelId)) {
            "Unknown channelId=$channelId; register channel before adding messages"
        }
        val effectiveSeq: Long = if (sequence != null) {
            sequence.toLong() and 0xFFFF_FFFFL
        } else {
            val next = (channelSequences[channelId] ?: 0L) + 1L
            channelSequences[channelId] = next
            next and 0xFFFF_FFFFL
        }

        val content = LeBuffer(22 + data.size).apply {
            writeU16(channelId)
            writeU32(effectiveSeq)
            writeU64(logTimeNs)
            writeU64(publishTimeNs)
            write(data, 0, data.size)
        }.toByteArray()

        if (useChunks) {
            val offsetInChunk = chunkBuffer.size().toLong()
            chunkBuffer.writeRecord(McapSpec.OP_MESSAGE, content)
            chunkMessageIndexMap
                .getOrPut(channelId) { ArrayList() }
                .add(MessageIndexEntry(timestampNs = logTimeNs, offsetInChunk = offsetInChunk))
            chunkMessageCount++
            if (logTimeNs < chunkMinLogTime) chunkMinLogTime = logTimeNs
            if (logTimeNs > chunkMaxLogTime) chunkMaxLogTime = logTimeNs
        } else {
            writeRecordToStream(McapSpec.OP_MESSAGE, content)
        }

        totalMessageCount++
        channelMessageCounts[channelId] = (channelMessageCounts[channelId] ?: 0L) + 1L
        if (logTimeNs < globalMinLogTime) globalMinLogTime = logTimeNs
        if (logTimeNs > globalMaxLogTime) globalMaxLogTime = logTimeNs

        if (useChunks && chunkTargetBytes > 0 && chunkBuffer.size() >= chunkTargetBytes && chunkMessageCount > 0) {
            flushChunkLocked()
        }
    }

    /**
     * Writes a Metadata record (0x0C) directly into the Data section and records a MetadataIndex
     * entry for the Summary section.
     */
    fun addMetadata(name: String, metadata: Map<String, String>) = synchronized(lock) {
        ensureOpenAndStarted()
        val content = LeBuffer(128).apply {
            writeString(name)
            writeStringMap(metadata)
        }.toByteArray()
        val startOffset = stream.position
        writeRecordToStream(McapSpec.OP_METADATA, content)
        val recordLength = stream.position - startOffset
        metadataIndices.add(
            MetadataIndexEntry(
                offset = startOffset,
                length = recordLength,
                name = name,
            ),
        )
    }

    /**
     * Writes the canonical `nodedeck.info` Metadata record with time-sync and mounting metadata.
     */
    fun addNodeDeckInfo(
        wallClockOffsetNs: Long,
        timestampSource: String,
        mountOrientation: String,
        extra: Map<String, String> = emptyMap(),
    ) {
        val map = LinkedHashMap<String, String>()
        map["wall_clock_offset_ns"] = wallClockOffsetNs.toString()
        map["timestamp_source"] = timestampSource
        map["mount_orientation"] = mountOrientation
        for ((k, v) in extra) {
            if (k !in map) {
                map[k] = v
            }
        }
        addMetadata(McapSpec.METADATA_NODEDECK_INFO, map)
    }

    /**
     * Flushes any buffered records as a Chunk + MessageIndex block and flushes the underlying
     * OutputStream to disk for crash resilience.
     */
    fun flushChunk() = synchronized(lock) {
        if (finished || !started) return@synchronized
        flushChunkLocked()
    }

    /**
     * Finalizes the MCAP v0 file:
     * 1. Flushes any remaining chunk data
     * 2. Writes DataEnd (0x0F) with IEEE CRC-32 over `[0, dataEndOffset)`
     * 3. Writes Summary section: Schema, Channel, ChunkIndex, MetadataIndex, Statistics
     * 4. Writes Summary Offset section: SummaryOffset (0x0E) for each summary group
     * 5. Writes Footer (0x02) with IEEE CRC-32 over `[summaryStart, footerOffset + 25)`
     * 6. Writes trailing 8-byte Magic and flushes (and optionally closes) the output stream
     */
    fun finish() = synchronized(lock) {
        if (finished) return@synchronized
        ensureOpenAndStarted()

        // 1. Flush any pending chunk records
        if (useChunks) {
            flushChunkLocked()
        }

        // 2. DataEnd (0x0F) - CRC covers all bytes from file offset 0 up to DataEnd
        val dataSectionCrc = stream.dataCrcValue()
        stream.crcMode = CrcMode.NONE
        val dataEndContent = LeBuffer(4).apply {
            writeU32(dataSectionCrc)
        }.toByteArray()
        writeRecordToStream(McapSpec.OP_DATA_END, dataEndContent)

        // 3. Summary section (CRC starts at summaryStart)
        val summaryStart = stream.position
        stream.crcMode = CrcMode.SUMMARY
        val summaryOffsets = ArrayList<SummaryOffsetEntry>()

        // Group: Schema (0x03)
        if (schemasById.isNotEmpty()) {
            val groupStart = stream.position
            for (schema in schemasById.values) {
                writeRecordToStream(McapSpec.OP_SCHEMA, encodeSchemaContent(schema))
            }
            summaryOffsets.add(
                SummaryOffsetEntry(
                    groupOpcode = McapSpec.OP_SCHEMA,
                    groupStart = groupStart,
                    groupLength = stream.position - groupStart,
                ),
            )
        }

        // Group: Channel (0x04)
        if (channelsById.isNotEmpty()) {
            val groupStart = stream.position
            for (channel in channelsById.values) {
                writeRecordToStream(McapSpec.OP_CHANNEL, encodeChannelContent(channel))
            }
            summaryOffsets.add(
                SummaryOffsetEntry(
                    groupOpcode = McapSpec.OP_CHANNEL,
                    groupStart = groupStart,
                    groupLength = stream.position - groupStart,
                ),
            )
        }

        // Group: ChunkIndex (0x08)
        if (chunkIndices.isNotEmpty()) {
            val groupStart = stream.position
            for (ci in chunkIndices) {
                writeRecordToStream(McapSpec.OP_CHUNK_INDEX, encodeChunkIndexContent(ci))
            }
            summaryOffsets.add(
                SummaryOffsetEntry(
                    groupOpcode = McapSpec.OP_CHUNK_INDEX,
                    groupStart = groupStart,
                    groupLength = stream.position - groupStart,
                ),
            )
        }

        // Group: MetadataIndex (0x0D)
        if (metadataIndices.isNotEmpty()) {
            val groupStart = stream.position
            for (mi in metadataIndices) {
                writeRecordToStream(McapSpec.OP_METADATA_INDEX, encodeMetadataIndexContent(mi))
            }
            summaryOffsets.add(
                SummaryOffsetEntry(
                    groupOpcode = McapSpec.OP_METADATA_INDEX,
                    groupStart = groupStart,
                    groupLength = stream.position - groupStart,
                ),
            )
        }

        // Group: Statistics (0x0B)
        run {
            val groupStart = stream.position
            writeRecordToStream(McapSpec.OP_STATISTICS, encodeStatisticsContent())
            summaryOffsets.add(
                SummaryOffsetEntry(
                    groupOpcode = McapSpec.OP_STATISTICS,
                    groupStart = groupStart,
                    groupLength = stream.position - groupStart,
                ),
            )
        }

        // 4. Summary Offset section
        val summaryOffsetStart = stream.position
        for (so in summaryOffsets) {
            val soContent = LeBuffer(17).apply {
                writeU8(so.groupOpcode)
                writeU64(so.groupStart)
                writeU64(so.groupLength)
            }.toByteArray()
            writeRecordToStream(McapSpec.OP_SUMMARY_OFFSET, soContent)
        }

        // 5. Footer (0x02): opcode + content_length(20) + summary_start + summary_offset_start
        //    are included in summary_crc; summary_crc itself is NOT included.
        val footerPrefix = LeBuffer(25).apply {
            writeU8(McapSpec.OP_FOOTER)
            writeU64(McapSpec.FOOTER_CONTENT_LENGTH)
            writeU64(summaryStart)
            writeU64(summaryOffsetStart)
        }.toByteArray()
        stream.write(footerPrefix)

        val summaryCrc = stream.summaryCrcValue()
        stream.crcMode = CrcMode.NONE
        val crcBytes = LeBuffer(4).apply {
            writeU32(summaryCrc)
        }.toByteArray()
        stream.write(crcBytes)

        // 6. Trailing 8-byte Magic
        stream.write(McapSpec.MAGIC)
        stream.flush()

        finished = true
        if (closeStreamOnFinish && !closed) {
            closed = true
            stream.close()
        }
    }

    override fun close() = synchronized(lock) {
        if (!finished) {
            finish()
        }
        if (closeStreamOnFinish && !closed) {
            closed = true
            stream.close()
        }
    }

    private fun ensureOpenAndStarted() {
        check(!finished) { "Cannot write to McapWriter after finish()" }
        if (!started) {
            start()
        }
    }

    private fun writeDataRecord(opcode: Int, content: ByteArray) {
        if (useChunks) {
            chunkBuffer.writeRecord(opcode, content)
        } else {
            writeRecordToStream(opcode, content)
        }
    }

    private fun writeRecordToStream(opcode: Int, content: ByteArray) {
        val header = LeBuffer(9).apply {
            writeU8(opcode)
            writeU64(content.size.toLong())
        }.toByteArray()
        stream.write(header)
        stream.write(content)
    }

    private fun flushChunkLocked() {
        if (!useChunks) {
            stream.flush()
            return
        }
        if (chunkMessageCount == 0) {
            if (chunkBuffer.size() > 0) {
                // Only Schema/Channel records were buffered without messages; emit directly in Data section.
                stream.write(chunkBuffer.toByteArray())
                chunkBuffer.reset()
            }
            stream.flush()
            return
        }

        val uncompressed = chunkBuffer.toByteArray()
        val uncompressedSize = uncompressed.size.toLong()
        val uncompressedCrc = CRC32().apply { update(uncompressed) }.value
        val compression = ""

        // Emit Chunk (0x06)
        val chunkStartOffset = stream.position
        val chunkContent = LeBuffer(28 + 4 + 8 + uncompressed.size).apply {
            writeU64(chunkMinLogTime)
            writeU64(chunkMaxLogTime)
            writeU64(uncompressedSize)
            writeU32(uncompressedCrc)
            writeString(compression)
            writeU64(uncompressedSize)
            write(uncompressed, 0, uncompressed.size)
        }.toByteArray()
        writeRecordToStream(McapSpec.OP_CHUNK, chunkContent)
        val chunkLength = stream.position - chunkStartOffset

        // Emit MessageIndex (0x07) per channel in ascending channel ID order
        val messageIndexStartOffset = stream.position
        val messageIndexOffsets = LinkedHashMap<Int, Long>()
        for ((channelId, entries) in chunkMessageIndexMap) {
            entries.sortWith(compareBy<MessageIndexEntry>({ it.timestampNs }, { it.offsetInChunk }))
            val indexRecordOffset = stream.position
            messageIndexOffsets[channelId] = indexRecordOffset
            val msgIdxContent = LeBuffer(6 + entries.size * 16).apply {
                writeU16(channelId)
                writeU32(entries.size.toLong() * 16L)
                for (entry in entries) {
                    writeU64(entry.timestampNs)
                    writeU64(entry.offsetInChunk)
                }
            }.toByteArray()
            writeRecordToStream(McapSpec.OP_MESSAGE_INDEX, msgIdxContent)
        }
        val messageIndexLength = stream.position - messageIndexStartOffset

        chunkIndices.add(
            ChunkIndexEntry(
                messageStartTime = chunkMinLogTime,
                messageEndTime = chunkMaxLogTime,
                chunkStartOffset = chunkStartOffset,
                chunkLength = chunkLength,
                messageIndexOffsets = messageIndexOffsets,
                messageIndexLength = messageIndexLength,
                compression = compression,
                compressedSize = uncompressedSize,
                uncompressedSize = uncompressedSize,
            ),
        )

        // Reset active chunk buffer
        chunkBuffer.reset()
        chunkMessageIndexMap.clear()
        chunkMessageCount = 0
        chunkMinLogTime = Long.MAX_VALUE
        chunkMaxLogTime = Long.MIN_VALUE

        stream.flush()
    }

    private fun encodeSchemaContent(schema: SchemaDef): ByteArray = LeBuffer(32 + schema.data.size).apply {
        writeU16(schema.id)
        writeString(schema.name)
        writeString(schema.encoding)
        writePrefixedBytes(schema.data)
    }.toByteArray()

    private fun encodeChannelContent(channel: ChannelDef): ByteArray = LeBuffer(64).apply {
        writeU16(channel.id)
        writeU16(channel.schemaId)
        writeString(channel.topic)
        writeString(channel.messageEncoding)
        writeStringMap(channel.metadata)
    }.toByteArray()

    private fun encodeChunkIndexContent(ci: ChunkIndexEntry): ByteArray = LeBuffer(96 + ci.messageIndexOffsets.size * 10).apply {
        writeU64(ci.messageStartTime)
        writeU64(ci.messageEndTime)
        writeU64(ci.chunkStartOffset)
        writeU64(ci.chunkLength)
        writeU32(ci.messageIndexOffsets.size.toLong() * 10L)
        for ((channelId, offset) in ci.messageIndexOffsets) {
            writeU16(channelId)
            writeU64(offset)
        }
        writeU64(ci.messageIndexLength)
        writeString(ci.compression)
        writeU64(ci.compressedSize)
        writeU64(ci.uncompressedSize)
    }.toByteArray()

    private fun encodeMetadataIndexContent(mi: MetadataIndexEntry): ByteArray = LeBuffer(32 + mi.name.length).apply {
        writeU64(mi.offset)
        writeU64(mi.length)
        writeString(mi.name)
    }.toByteArray()

    private fun encodeStatisticsContent(): ByteArray = LeBuffer(64 + channelMessageCounts.size * 10).apply {
        val startTime = if (totalMessageCount > 0L) globalMinLogTime else 0L
        val endTime = if (totalMessageCount > 0L) globalMaxLogTime else 0L
        writeU64(totalMessageCount)
        writeU16(schemasById.size)
        writeU32(channelsById.size.toLong())
        writeU32(0L) // attachment_count
        writeU32(metadataIndices.size.toLong())
        writeU32(chunkIndices.size.toLong())
        writeU64(startTime)
        writeU64(endTime)
        writeU32(channelMessageCounts.size.toLong() * 10L)
        for ((channelId, count) in channelMessageCounts) {
            writeU16(channelId)
            writeU64(count)
        }
    }.toByteArray()
}
