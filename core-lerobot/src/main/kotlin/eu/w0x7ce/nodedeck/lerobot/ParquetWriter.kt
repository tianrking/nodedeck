package eu.w0x7ce.nodedeck.lerobot

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class ParquetColumnType(val thriftTypeId: Int, val isUtf8String: Boolean = false) {
    INT64(2),
    FLOAT(4),
    DOUBLE(5),
    STRING(6, isUtf8String = true),
    BYTE_ARRAY(6, isUtf8String = false),
}

sealed class ParquetColumn(val name: String, val type: ParquetColumnType) {
    class LongCol(name: String, val values: List<Long>) : ParquetColumn(name, ParquetColumnType.INT64)
    class FloatCol(name: String, val values: List<Float>) : ParquetColumn(name, ParquetColumnType.FLOAT)
    class DoubleCol(name: String, val values: List<Double>) : ParquetColumn(name, ParquetColumnType.DOUBLE)
    class StringCol(name: String, val values: List<String>) : ParquetColumn(name, ParquetColumnType.STRING)

    val size: Int
        get() = when (this) {
            is LongCol -> values.size
            is FloatCol -> values.size
            is DoubleCol -> values.size
            is StringCol -> values.size
        }
}

/**
 * Pure-Kotlin, zero-dependency Apache Parquet binary writer (UNCOMPRESSED, PLAIN DATA_PAGE v1)
 * using exact Thrift Compact Protocol (`TCompactProtocol`) metadata encoding.
 * Compatible with Apache Arrow / PyArrow, DuckDB, Polars, and Hugging Face LeRobot datasets.
 */
object ParquetWriter {
    private val MAGIC = byteArrayOf('P'.code.toByte(), 'A'.code.toByte(), 'R'.code.toByte(), '1'.code.toByte())
    private const val CREATED_BY = "NodeDeck ParquetWriter 1.0"

    fun write(
        outputFile: File,
        columns: List<ParquetColumn>,
        keyValueMetadata: Map<String, String> = emptyMap(),
    ): File {
        require(columns.isNotEmpty()) { "At least one column is required" }
        val numRows = columns.first().size
        require(columns.all { it.size == numRows }) { "All columns must have the same row count ($numRows)" }

        outputFile.parentFile?.mkdirs()
        val out = ByteArrayOutputStream(4096)
        out.write(MAGIC)

        data class WrittenChunk(
            val column: ParquetColumn,
            val dataPageOffset: Long,
            val totalSize: Long,
        )

        val chunks = ArrayList<WrittenChunk>(columns.size)
        var totalGroupBytes = 0L

        for (col in columns) {
            val pagePayload = encodePlainPagePayload(col)
            val pageHeader = encodePageHeader(
                numValues = numRows,
                uncompressedSize = pagePayload.size,
                compressedSize = pagePayload.size,
            )
            val offset = out.size().toLong()
            out.write(pageHeader)
            out.write(pagePayload)
            val chunkSize = (pageHeader.size + pagePayload.size).toLong()
            totalGroupBytes += chunkSize
            chunks.add(WrittenChunk(col, offset, chunkSize))
        }

        val footerBytes = encodeFileMetaData(
            columns = columns,
            chunks = chunks.map { Triple(it.column, it.dataPageOffset, it.totalSize) },
            numRows = numRows.toLong(),
            totalGroupBytes = totalGroupBytes,
            keyValueMetadata = keyValueMetadata,
        )
        out.write(footerBytes)
        out.write(int32LE(footerBytes.size))
        out.write(MAGIC)

        FileOutputStream(outputFile).use { fos ->
            fos.write(out.toByteArray())
            fos.flush()
        }
        return outputFile
    }

    private fun encodePlainPagePayload(col: ParquetColumn): ByteArray {
        val baos = ByteArrayOutputStream()
        when (col) {
            is ParquetColumn.LongCol -> {
                val bb = ByteBuffer.allocate(col.values.size * 8).order(ByteOrder.LITTLE_ENDIAN)
                for (v in col.values) bb.putLong(v)
                baos.write(bb.array())
            }
            is ParquetColumn.FloatCol -> {
                val bb = ByteBuffer.allocate(col.values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                for (v in col.values) bb.putFloat(v)
                baos.write(bb.array())
            }
            is ParquetColumn.DoubleCol -> {
                val bb = ByteBuffer.allocate(col.values.size * 8).order(ByteOrder.LITTLE_ENDIAN)
                for (v in col.values) bb.putDouble(v)
                baos.write(bb.array())
            }
            is ParquetColumn.StringCol -> {
                for (s in col.values) {
                    val bytes = s.encodeToByteArray()
                    baos.write(int32LE(bytes.size))
                    baos.write(bytes)
                }
            }
        }
        return baos.toByteArray()
    }

    private fun encodePageHeader(numValues: Int, uncompressedSize: Int, compressedSize: Int): ByteArray {
        val t = CompactWriter()
        t.beginStruct()
        t.writeI32(1, 0) // PageType.DATA_PAGE = 0
        t.writeI32(2, uncompressedSize)
        t.writeI32(3, compressedSize)
        // field 5: DataPageHeader struct
        t.writeFieldHeader(5, CompactWriter.TYPE_STRUCT)
        t.beginStruct()
        t.writeI32(1, numValues)
        t.writeI32(2, 0) // Encoding.PLAIN = 0
        t.writeI32(3, 3) // definition_level_encoding = RLE (3)
        t.writeI32(4, 3) // repetition_level_encoding = RLE (3)
        t.endStruct()
        t.endStruct()
        return t.toByteArray()
    }

    private fun encodeFileMetaData(
        columns: List<ParquetColumn>,
        chunks: List<Triple<ParquetColumn, Long, Long>>,
        numRows: Long,
        totalGroupBytes: Long,
        keyValueMetadata: Map<String, String>,
    ): ByteArray {
        val t = CompactWriter()
        t.beginStruct()
        t.writeI32(1, 1) // version = 1

        // field 2: schema list<SchemaElement>
        t.writeListHeader(2, CompactWriter.TYPE_STRUCT, 1 + columns.size)
        // Root schema element
        t.beginStruct()
        t.writeString(4, "schema")
        t.writeI32(5, columns.size)
        t.endStruct()
        // Leaf column elements (all REQUIRED)
        for (col in columns) {
            t.beginStruct()
            t.writeI32(1, col.type.thriftTypeId)
            t.writeI32(3, 0) // FieldRepetitionType.REQUIRED = 0
            t.writeString(4, col.name)
            if (col.type.isUtf8String) {
                t.writeI32(6, 0) // ConvertedType.UTF8 = 0
            }
            t.endStruct()
        }

        // field 3: num_rows
        t.writeI64(3, numRows)

        // field 4: row_groups list<RowGroup> (1 row group)
        t.writeListHeader(4, CompactWriter.TYPE_STRUCT, 1)
        t.beginStruct()
        t.writeListHeader(1, CompactWriter.TYPE_STRUCT, chunks.size)
        for ((col, offset, totalSize) in chunks) {
            t.beginStruct()
            t.writeI64(2, offset) // ColumnChunk.file_offset
            // field 3: ColumnMetaData
            t.writeFieldHeader(3, CompactWriter.TYPE_STRUCT)
            t.beginStruct()
            t.writeI32(1, col.type.thriftTypeId)
            t.writeListHeader(2, CompactWriter.TYPE_I32, 1)
            t.writeRawI32(0) // Encoding.PLAIN
            t.writeListHeader(3, CompactWriter.TYPE_BINARY, 1)
            t.writeRawString(col.name)
            t.writeI32(4, 0) // CompressionCodec.UNCOMPRESSED
            t.writeI64(5, numRows)
            t.writeI64(6, totalSize)
            t.writeI64(7, totalSize)
            t.writeI64(9, offset) // data_page_offset
            t.endStruct()
            t.endStruct()
        }
        t.writeI64(2, totalGroupBytes)
        t.writeI64(3, numRows)
        t.endStruct()

        // field 5: key_value_metadata
        if (keyValueMetadata.isNotEmpty()) {
            t.writeListHeader(5, CompactWriter.TYPE_STRUCT, keyValueMetadata.size)
            for ((k, v) in keyValueMetadata) {
                t.beginStruct()
                t.writeString(1, k)
                t.writeString(2, v)
                t.endStruct()
            }
        }

        // field 6: created_by
        t.writeString(6, CREATED_BY)
        t.endStruct()
        return t.toByteArray()
    }

    private fun int32LE(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte(),
    )

    /** Minimal Apache Thrift Compact Protocol (`TCompactProtocol`) encoder. */
    private class CompactWriter {
        companion object {
            const val TYPE_I32 = 5
            const val TYPE_I64 = 6
            const val TYPE_BINARY = 8
            const val TYPE_LIST = 9
            const val TYPE_STRUCT = 12
        }

        private val out = ByteArrayOutputStream(512)
        private val fieldStack = ArrayDeque<Int>()
        private var lastFieldId = 0

        fun beginStruct() {
            fieldStack.addLast(lastFieldId)
            lastFieldId = 0
        }

        fun endStruct() {
            out.write(0) // T_STOP
            lastFieldId = fieldStack.removeLast()
        }

        fun writeFieldHeader(fieldId: Int, compactType: Int) {
            val delta = fieldId - lastFieldId
            if (delta in 1..15) {
                out.write((delta shl 4) or (compactType and 0x0F))
            } else {
                out.write(compactType and 0x0F)
                writeZigZagI32(fieldId)
            }
            lastFieldId = fieldId
        }

        fun writeI32(fieldId: Int, value: Int) {
            writeFieldHeader(fieldId, TYPE_I32)
            writeZigZagI32(value)
        }

        fun writeI64(fieldId: Int, value: Long) {
            writeFieldHeader(fieldId, TYPE_I64)
            writeZigZagI64(value)
        }

        fun writeString(fieldId: Int, value: String) {
            writeFieldHeader(fieldId, TYPE_BINARY)
            writeRawString(value)
        }

        fun writeListHeader(fieldId: Int, elemType: Int, size: Int) {
            writeFieldHeader(fieldId, TYPE_LIST)
            if (size < 15) {
                out.write((size shl 4) or (elemType and 0x0F))
            } else {
                out.write(0xF0 or (elemType and 0x0F))
                writeVarint(size.toLong())
            }
        }

        fun writeRawI32(value: Int) = writeZigZagI32(value)

        fun writeRawString(value: String) {
            val bytes = value.encodeToByteArray()
            writeVarint(bytes.size.toLong())
            out.write(bytes)
        }

        private fun writeZigZagI32(n: Int) {
            val zz = (n shl 1) xor (n shr 31)
            writeVarint(zz.toLong() and 0xFFFFFFFFL)
        }

        private fun writeZigZagI64(n: Long) {
            val zz = (n shl 1) xor (n shr 63)
            writeVarint(zz)
        }

        private fun writeVarint(v: Long) {
            var x = v
            while (true) {
                if ((x and 0x7FL.inv()) == 0L) {
                    out.write(x.toInt())
                    return
                } else {
                    out.write(((x and 0x7FL) or 0x80L).toInt())
                    x = x ushr 7
                }
            }
        }

        fun toByteArray(): ByteArray = out.toByteArray()
    }
}
