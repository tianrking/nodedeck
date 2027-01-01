#!/usr/bin/env python3
"""Independent MCAP v0 binary specification validator (Python 3 stdlib only).

Parses an .mcap file end-to-end and verifies:
- Leading & trailing 8-byte Magic bytes (0x89 'M' 'C' 'A' 'P' '0' '\\r' '\\n')
- Header (0x01), Data section records, DataEnd (0x0F), Summary section,
  Summary Offset section (0x0E), and Footer (0x02)
- IEEE CRC-32 checksums for Chunk uncompressed_crc, DataEnd data_section_crc,
  and Footer summary_crc
- Chunk message time bounds and MessageIndex (0x07) offsets into uncompressed chunk data
- ChunkIndex (0x08), MetadataIndex (0x0D), Statistics (0x0B), and SummaryOffset (0x0E) consistency

Exits 0 if valid, non-zero on any spec violation, printing a JSON summary to stdout.
"""

import argparse
import json
import os
import struct
import sys
import zlib
from typing import Any, Dict, List, Optional, Tuple

MAGIC = b"\x89MCAP0\r\n"

OP_HEADER = 0x01
OP_FOOTER = 0x02
OP_SCHEMA = 0x03
OP_CHANNEL = 0x04
OP_MESSAGE = 0x05
OP_CHUNK = 0x06
OP_MESSAGE_INDEX = 0x07
OP_CHUNK_INDEX = 0x08
OP_ATTACHMENT = 0x09
OP_ATTACHMENT_INDEX = 0x0A
OP_STATISTICS = 0x0B
OP_METADATA = 0x0C
OP_METADATA_INDEX = 0x0D
OP_SUMMARY_OFFSET = 0x0E
OP_DATA_END = 0x0F

FOOTER_CONTENT_LENGTH = 20
FOOTER_RECORD_SIZE = 1 + 8 + FOOTER_CONTENT_LENGTH  # 29 bytes


class ParseError(Exception):
    pass


class BufferReader:
    def __init__(self, data: bytes, offset: int = 0, end: Optional[int] = None) -> None:
        self.data = data
        self.pos = offset
        self.end = len(data) if end is None else end

    @property
    def remaining(self) -> int:
        return self.end - self.pos

    def read_bytes(self, n: int) -> bytes:
        if n < 0 or self.pos + n > self.end:
            raise ParseError(
                f"Unexpected EOF at offset {self.pos}: needed {n} bytes, remaining {self.remaining}"
            )
        out = self.data[self.pos : self.pos + n]
        self.pos += n
        return out

    def read_u8(self) -> int:
        return struct.unpack("<B", self.read_bytes(1))[0]

    def read_u16(self) -> int:
        return struct.unpack("<H", self.read_bytes(2))[0]

    def read_u32(self) -> int:
        return struct.unpack("<I", self.read_bytes(4))[0]

    def read_u64(self) -> int:
        return struct.unpack("<Q", self.read_bytes(8))[0]

    def read_string(self) -> str:
        n = self.read_u32()
        raw = self.read_bytes(n)
        try:
            return raw.decode("utf-8")
        except UnicodeDecodeError as exc:
            raise ParseError(f"Invalid UTF-8 string at offset {self.pos - n}: {exc}") from exc

    def read_prefixed_bytes(self) -> bytes:
        n = self.read_u32()
        return self.read_bytes(n)

    def read_string_map(self) -> Dict[str, str]:
        byte_len = self.read_u32()
        sub = BufferReader(self.read_bytes(byte_len))
        out: Dict[str, str] = {}
        while sub.remaining > 0:
            k = sub.read_string()
            v = sub.read_string()
            out[k] = v
        return out

    def read_record(self) -> Tuple[int, int, bytes, int]:
        """Returns (opcode, record_start_offset, content_bytes, record_total_length)."""
        start = self.pos
        opcode = self.read_u8()
        content_len = self.read_u64()
        content = self.read_bytes(content_len)
        return opcode, start, content, self.pos - start


def parse_header(content: bytes) -> Dict[str, str]:
    r = BufferReader(content)
    profile = r.read_string()
    library = r.read_string()
    if r.remaining != 0:
        raise ParseError(f"Header record has {r.remaining} trailing bytes")
    return {"profile": profile, "library": library}


def parse_schema(content: bytes) -> Dict[str, Any]:
    r = BufferReader(content)
    schema_id = r.read_u16()
    name = r.read_string()
    encoding = r.read_string()
    data = r.read_prefixed_bytes()
    if r.remaining != 0:
        raise ParseError(f"Schema record has {r.remaining} trailing bytes")
    return {
        "id": schema_id,
        "name": name,
        "encoding": encoding,
        "data_length": len(data),
    }


def parse_channel(content: bytes) -> Dict[str, Any]:
    r = BufferReader(content)
    channel_id = r.read_u16()
    schema_id = r.read_u16()
    topic = r.read_string()
    message_encoding = r.read_string()
    metadata = r.read_string_map()
    if r.remaining != 0:
        raise ParseError(f"Channel record has {r.remaining} trailing bytes")
    return {
        "id": channel_id,
        "schema_id": schema_id,
        "topic": topic,
        "message_encoding": message_encoding,
        "metadata": metadata,
    }


def parse_message(content: bytes) -> Dict[str, Any]:
    if len(content) < 22:
        raise ParseError(f"Message content too short: {len(content)} < 22")
    channel_id, sequence, log_time, publish_time = struct.unpack_from("<HIQQ", content, 0)
    return {
        "channel_id": channel_id,
        "sequence": sequence,
        "log_time": log_time,
        "publish_time": publish_time,
        "data_length": len(content) - 22,
    }


def parse_message_index(content: bytes) -> Dict[str, Any]:
    r = BufferReader(content)
    channel_id = r.read_u16()
    byte_len = r.read_u32()
    if byte_len % 16 != 0:
        raise ParseError(f"MessageIndex records byte length {byte_len} is not a multiple of 16")
    raw_entries = r.read_bytes(byte_len)
    if r.remaining != 0:
        raise ParseError(f"MessageIndex record has {r.remaining} trailing bytes")
    entries: List[Tuple[int, int]] = []
    for i in range(0, byte_len, 16):
        ts, off = struct.unpack_from("<QQ", raw_entries, i)
        entries.append((ts, off))
    return {"channel_id": channel_id, "records": entries}


def parse_chunk(content: bytes) -> Dict[str, Any]:
    r = BufferReader(content)
    message_start_time = r.read_u64()
    message_end_time = r.read_u64()
    uncompressed_size = r.read_u64()
    uncompressed_crc = r.read_u32()
    compression = r.read_string()
    records_len = r.read_u64()
    records = r.read_bytes(records_len)
    if r.remaining != 0:
        raise ParseError(f"Chunk record has {r.remaining} trailing bytes")
    return {
        "message_start_time": message_start_time,
        "message_end_time": message_end_time,
        "uncompressed_size": uncompressed_size,
        "uncompressed_crc": uncompressed_crc,
        "compression": compression,
        "compressed_size": records_len,
        "records": records,
    }


def parse_chunk_index(content: bytes) -> Dict[str, Any]:
    r = BufferReader(content)
    message_start_time = r.read_u64()
    message_end_time = r.read_u64()
    chunk_start_offset = r.read_u64()
    chunk_length = r.read_u64()
    offsets_byte_len = r.read_u32()
    if offsets_byte_len % 10 != 0:
        raise ParseError(
            f"ChunkIndex message_index_offsets byte length {offsets_byte_len} is not a multiple of 10"
        )
    raw_offsets = r.read_bytes(offsets_byte_len)
    message_index_offsets: Dict[int, int] = {}
    for i in range(0, offsets_byte_len, 10):
        ch_id, off = struct.unpack_from("<HQ", raw_offsets, i)
        message_index_offsets[ch_id] = off
    message_index_length = r.read_u64()
    compression = r.read_string()
    compressed_size = r.read_u64()
    uncompressed_size = r.read_u64()
    if r.remaining != 0:
        raise ParseError(f"ChunkIndex record has {r.remaining} trailing bytes")
    return {
        "message_start_time": message_start_time,
        "message_end_time": message_end_time,
        "chunk_start_offset": chunk_start_offset,
        "chunk_length": chunk_length,
        "message_index_offsets": message_index_offsets,
        "message_index_length": message_index_length,
        "compression": compression,
        "compressed_size": compressed_size,
        "uncompressed_size": uncompressed_size,
    }


def parse_statistics(content: bytes) -> Dict[str, Any]:
    r = BufferReader(content)
    message_count = r.read_u64()
    schema_count = r.read_u16()
    channel_count = r.read_u32()
    attachment_count = r.read_u32()
    metadata_count = r.read_u32()
    chunk_count = r.read_u32()
    message_start_time = r.read_u64()
    message_end_time = r.read_u64()
    counts_byte_len = r.read_u32()
    if counts_byte_len % 10 != 0:
        raise ParseError(
            f"Statistics channel_message_counts byte length {counts_byte_len} is not a multiple of 10"
        )
    raw_counts = r.read_bytes(counts_byte_len)
    channel_message_counts: Dict[int, int] = {}
    for i in range(0, counts_byte_len, 10):
        ch_id, cnt = struct.unpack_from("<HQ", raw_counts, i)
        channel_message_counts[ch_id] = cnt
    if r.remaining != 0:
        raise ParseError(f"Statistics record has {r.remaining} trailing bytes")
    return {
        "message_count": message_count,
        "schema_count": schema_count,
        "channel_count": channel_count,
        "attachment_count": attachment_count,
        "metadata_count": metadata_count,
        "chunk_count": chunk_count,
        "message_start_time": message_start_time,
        "message_end_time": message_end_time,
        "channel_message_counts": channel_message_counts,
    }


def parse_metadata(content: bytes) -> Dict[str, Any]:
    r = BufferReader(content)
    name = r.read_string()
    metadata = r.read_string_map()
    if r.remaining != 0:
        raise ParseError(f"Metadata record has {r.remaining} trailing bytes")
    return {"name": name, "metadata": metadata}


def parse_metadata_index(content: bytes) -> Dict[str, Any]:
    r = BufferReader(content)
    offset = r.read_u64()
    length = r.read_u64()
    name = r.read_string()
    if r.remaining != 0:
        raise ParseError(f"MetadataIndex record has {r.remaining} trailing bytes")
    return {"offset": offset, "length": length, "name": name}


def parse_summary_offset(content: bytes) -> Dict[str, Any]:
    if len(content) != 17:
        raise ParseError(f"SummaryOffset content length must be 17, got {len(content)}")
    group_opcode, group_start, group_length = struct.unpack("<BQQ", content)
    return {
        "group_opcode": group_opcode,
        "group_start": group_start,
        "group_length": group_length,
    }


def parse_attachment(content: bytes) -> Dict[str, Any]:
    r = BufferReader(content)
    log_time = r.read_u64()
    create_time = r.read_u64()
    name = r.read_string()
    media_type = r.read_string()
    data_len = r.read_u64()
    _ = r.read_bytes(data_len)
    crc = r.read_u32()
    if r.remaining != 0:
        raise ParseError(f"Attachment record has {r.remaining} trailing bytes")
    return {
        "log_time": log_time,
        "create_time": create_time,
        "name": name,
        "media_type": media_type,
        "data_length": data_len,
        "crc": crc,
    }


def verify_mcap(path: str) -> Dict[str, Any]:
    errors: List[str] = []
    report: Dict[str, Any] = {
        "valid": False,
        "file": path,
        "file_size": 0,
        "header": None,
        "footer": None,
        "crcs": {
            "chunk_crcs_checked": 0,
            "data_section_crc": None,
            "summary_crc": None,
        },
        "statistics": None,
        "computed_counts": {},
        "schemas": [],
        "channels": [],
        "chunks": [],
        "metadata": [],
        "summary_offsets": [],
        "errors": errors,
    }

    if not os.path.isfile(path):
        errors.append(f"File not found: {path}")
        return report

    with open(path, "rb") as f:
        data = f.read()

    file_size = len(data)
    report["file_size"] = file_size

    min_size = len(MAGIC) + FOOTER_RECORD_SIZE + len(MAGIC)
    if file_size < min_size:
        errors.append(f"File too small ({file_size} bytes < minimum {min_size} bytes)")
        return report

    # 1. Leading & trailing magic
    if data[: len(MAGIC)] != MAGIC:
        errors.append(f"Invalid leading magic: {data[: len(MAGIC)]!r}")
    if data[-len(MAGIC) :] != MAGIC:
        errors.append(f"Invalid trailing magic: {data[-len(MAGIC) :]!r}")

    # 2. Footer at file_size - 8 - 29
    footer_offset = file_size - len(MAGIC) - FOOTER_RECORD_SIZE
    footer_op = data[footer_offset]
    footer_len = struct.unpack_from("<Q", data, footer_offset + 1)[0]
    if footer_op != OP_FOOTER:
        errors.append(
            f"Expected Footer opcode 0x02 at offset {footer_offset}, got 0x{footer_op:02x}"
        )
        return report
    if footer_len != FOOTER_CONTENT_LENGTH:
        errors.append(
            f"Expected Footer content length {FOOTER_CONTENT_LENGTH}, got {footer_len}"
        )
        return report

    summary_start, summary_offset_start, summary_crc = struct.unpack_from(
        "<QQI", data, footer_offset + 9
    )
    report["footer"] = {
        "offset": footer_offset,
        "summary_start": summary_start,
        "summary_offset_start": summary_offset_start,
        "summary_crc": summary_crc,
    }

    # Validate summary_crc
    if summary_crc != 0:
        if summary_start != 0:
            crc_start = summary_start
        elif summary_offset_start != 0:
            crc_start = summary_offset_start
        else:
            crc_start = footer_offset
        if crc_start > footer_offset:
            errors.append(
                f"Invalid summary CRC start offset {crc_start} > footer_offset {footer_offset}"
            )
        else:
            expected_summary_crc = zlib.crc32(data[crc_start : footer_offset + 25]) & 0xFFFFFFFF
            ok = expected_summary_crc == summary_crc
            report["crcs"]["summary_crc"] = {
                "stored": summary_crc,
                "computed": expected_summary_crc,
                "valid": ok,
            }
            if not ok:
                errors.append(
                    f"Summary CRC mismatch: stored=0x{summary_crc:08x}, computed=0x{expected_summary_crc:08x}"
                )
    else:
        report["crcs"]["summary_crc"] = {"stored": 0, "computed": None, "valid": True}

    # 3. Parse Data Section sequentially
    schemas: Dict[int, Dict[str, Any]] = {}
    channels: Dict[int, Dict[str, Any]] = {}
    channel_message_counts: Dict[int, int] = {}
    total_messages = 0
    min_log_time: Optional[int] = None
    max_log_time: Optional[int] = None
    attachment_count = 0

    chunks_by_offset: Dict[int, Dict[str, Any]] = {}
    chunk_msg_indexes: Dict[int, Dict[int, Tuple[int, int]]] = {}  # chunk_off -> {ch_id: (idx_off, idx_len)}
    metadata_records: Dict[int, Dict[str, Any]] = {}  # offset -> {length, name, metadata}

    last_chunk_offset: Optional[int] = None
    last_chunk_messages: Dict[int, Tuple[int, int]] = {}  # offset_in_chunk -> (ch_id, log_time)

    reader = BufferReader(data, offset=len(MAGIC), end=footer_offset)
    try:
        # First record MUST be Header
        op, rec_off, content, _ = reader.read_record()
        if op != OP_HEADER:
            errors.append(f"First record must be Header (0x01), got 0x{op:02x} at offset {rec_off}")
        else:
            report["header"] = parse_header(content)

        data_end_found = False
        data_end_finish_offset = reader.pos

        while reader.remaining > 0:
            op, rec_off, content, rec_len = reader.read_record()

            if op == OP_DATA_END:
                if len(content) != 4:
                    errors.append(f"DataEnd content length must be 4, got {len(content)}")
                else:
                    stored_data_crc = struct.unpack("<I", content)[0]
                    if stored_data_crc != 0:
                        computed_data_crc = zlib.crc32(data[0:rec_off]) & 0xFFFFFFFF
                        ok = computed_data_crc == stored_data_crc
                        report["crcs"]["data_section_crc"] = {
                            "stored": stored_data_crc,
                            "computed": computed_data_crc,
                            "valid": ok,
                        }
                        if not ok:
                            errors.append(
                                f"DataEnd CRC mismatch: stored=0x{stored_data_crc:08x}, "
                                f"computed=0x{computed_data_crc:08x}"
                            )
                    else:
                        report["crcs"]["data_section_crc"] = {
                            "stored": 0,
                            "computed": None,
                            "valid": True,
                        }
                data_end_found = True
                data_end_finish_offset = reader.pos
                break

            if op == OP_SCHEMA:
                sc = parse_schema(content)
                if sc["id"] == 0:
                    errors.append(f"Schema ID 0 is reserved (at offset {rec_off})")
                schemas[sc["id"]] = sc
                last_chunk_offset = None

            elif op == OP_CHANNEL:
                ch = parse_channel(content)
                if ch["schema_id"] != 0 and ch["schema_id"] not in schemas:
                    errors.append(
                        f"Channel {ch['id']} references unknown schema_id={ch['schema_id']} at offset {rec_off}"
                    )
                channels[ch["id"]] = ch
                last_chunk_offset = None

            elif op == OP_MESSAGE:
                msg = parse_message(content)
                ch_id = msg["channel_id"]
                if ch_id not in channels:
                    errors.append(f"Message references unknown channel_id={ch_id} at offset {rec_off}")
                total_messages += 1
                channel_message_counts[ch_id] = channel_message_counts.get(ch_id, 0) + 1
                lt = msg["log_time"]
                min_log_time = lt if min_log_time is None else min(min_log_time, lt)
                max_log_time = lt if max_log_time is None else max(max_log_time, lt)
                last_chunk_offset = None

            elif op == OP_CHUNK:
                ck = parse_chunk(content)
                if ck["compression"] != "":
                    errors.append(
                        f"Unsupported compression '{ck['compression']}' in chunk at offset {rec_off}"
                    )
                    last_chunk_offset = None
                    continue

                raw_records = ck["records"]
                if len(raw_records) != ck["uncompressed_size"]:
                    errors.append(
                        f"Chunk at offset {rec_off}: uncompressed_size={ck['uncompressed_size']} "
                        f"!= actual {len(raw_records)}"
                    )

                if ck["uncompressed_crc"] != 0:
                    computed_crc = zlib.crc32(raw_records) & 0xFFFFFFFF
                    report["crcs"]["chunk_crcs_checked"] += 1
                    if computed_crc != ck["uncompressed_crc"]:
                        errors.append(
                            f"Chunk at offset {rec_off} CRC mismatch: "
                            f"stored=0x{ck['uncompressed_crc']:08x}, computed=0x{computed_crc:08x}"
                        )

                # Parse nested records inside the chunk
                chunk_reader = BufferReader(raw_records)
                chunk_min_lt: Optional[int] = None
                chunk_max_lt: Optional[int] = None
                chunk_msg_count = 0
                chunk_msg_map: Dict[int, Tuple[int, int]] = {}

                while chunk_reader.remaining > 0:
                    sub_op, sub_off, sub_content, _ = chunk_reader.read_record()
                    if sub_op == OP_SCHEMA:
                        sc = parse_schema(sub_content)
                        if sc["id"] == 0:
                            errors.append(f"Chunk schema ID 0 is reserved (chunk offset {rec_off})")
                        schemas[sc["id"]] = sc
                    elif sub_op == OP_CHANNEL:
                        ch = parse_channel(sub_content)
                        if ch["schema_id"] != 0 and ch["schema_id"] not in schemas:
                            errors.append(
                                f"Chunk channel {ch['id']} references unknown schema_id={ch['schema_id']}"
                            )
                        channels[ch["id"]] = ch
                    elif sub_op == OP_MESSAGE:
                        msg = parse_message(sub_content)
                        ch_id = msg["channel_id"]
                        if ch_id not in channels:
                            errors.append(
                                f"Chunk message references unknown channel_id={ch_id} "
                                f"(chunk offset {rec_off}, inner offset {sub_off})"
                            )
                        lt = msg["log_time"]
                        chunk_msg_count += 1
                        total_messages += 1
                        channel_message_counts[ch_id] = channel_message_counts.get(ch_id, 0) + 1
                        chunk_min_lt = lt if chunk_min_lt is None else min(chunk_min_lt, lt)
                        chunk_max_lt = lt if chunk_max_lt is None else max(chunk_max_lt, lt)
                        min_log_time = lt if min_log_time is None else min(min_log_time, lt)
                        max_log_time = lt if max_log_time is None else max(max_log_time, lt)
                        chunk_msg_map[sub_off] = (ch_id, lt)
                    else:
                        errors.append(
                            f"Unexpected opcode 0x{sub_op:02x} inside Chunk at offset {rec_off}"
                        )

                expected_start = chunk_min_lt if chunk_min_lt is not None else 0
                expected_end = chunk_max_lt if chunk_max_lt is not None else 0
                if ck["message_start_time"] != expected_start or ck["message_end_time"] != expected_end:
                    errors.append(
                        f"Chunk at offset {rec_off} time bounds mismatch: "
                        f"header=({ck['message_start_time']}, {ck['message_end_time']}), "
                        f"actual=({expected_start}, {expected_end})"
                    )

                chunks_by_offset[rec_off] = {
                    "offset": rec_off,
                    "length": rec_len,
                    "message_start_time": ck["message_start_time"],
                    "message_end_time": ck["message_end_time"],
                    "uncompressed_size": ck["uncompressed_size"],
                    "compressed_size": ck["compressed_size"],
                    "uncompressed_crc": ck["uncompressed_crc"],
                    "compression": ck["compression"],
                    "message_count": chunk_msg_count,
                }
                chunk_msg_indexes[rec_off] = {}
                last_chunk_offset = rec_off
                last_chunk_messages = chunk_msg_map

            elif op == OP_MESSAGE_INDEX:
                mi = parse_message_index(content)
                ch_id = mi["channel_id"]
                if last_chunk_offset is None:
                    errors.append(f"MessageIndex at offset {rec_off} does not follow a Chunk")
                else:
                    chunk_msg_indexes[last_chunk_offset][ch_id] = (rec_off, rec_len)
                    for ts, inner_off in mi["records"]:
                        entry = last_chunk_messages.get(inner_off)
                        if entry is None:
                            errors.append(
                                f"MessageIndex at offset {rec_off} points to non-message inner offset {inner_off}"
                            )
                        elif entry != (ch_id, ts):
                            errors.append(
                                f"MessageIndex at offset {rec_off} mismatch at inner offset {inner_off}: "
                                f"index=({ch_id}, {ts}) vs chunk={entry}"
                            )

            elif op == OP_METADATA:
                md = parse_metadata(content)
                metadata_records[rec_off] = {
                    "offset": rec_off,
                    "length": rec_len,
                    "name": md["name"],
                    "metadata": md["metadata"],
                }
                last_chunk_offset = None

            elif op == OP_ATTACHMENT:
                _ = parse_attachment(content)
                attachment_count += 1
                last_chunk_offset = None

            else:
                errors.append(f"Unexpected opcode 0x{op:02x} in Data section at offset {rec_off}")

        if not data_end_found:
            errors.append("Missing DataEnd (0x0F) record before Footer")

        # 4. Validate Summary Section
        summary_chunk_indices: List[Dict[str, Any]] = []
        summary_metadata_indices: List[Dict[str, Any]] = []
        summary_statistics: Optional[Dict[str, Any]] = None

        if summary_start != 0:
            if data_end_found and summary_start != data_end_finish_offset:
                errors.append(
                    f"summary_start ({summary_start}) != byte immediately after DataEnd ({data_end_finish_offset})"
                )
            summary_end = summary_offset_start if summary_offset_start != 0 else footer_offset
            if summary_start > summary_end or summary_end > footer_offset:
                errors.append(
                    f"Invalid summary bounds: summary_start={summary_start}, "
                    f"summary_offset_start={summary_offset_start}, footer_offset={footer_offset}"
                )
            else:
                s_reader = BufferReader(data, offset=summary_start, end=summary_end)
                while s_reader.remaining > 0:
                    op, rec_off, content, _ = s_reader.read_record()
                    if op == OP_SCHEMA:
                        sc = parse_schema(content)
                        schemas.setdefault(sc["id"], sc)
                    elif op == OP_CHANNEL:
                        ch = parse_channel(content)
                        channels.setdefault(ch["id"], ch)
                    elif op == OP_CHUNK_INDEX:
                        summary_chunk_indices.append(parse_chunk_index(content))
                    elif op == OP_METADATA_INDEX:
                        summary_metadata_indices.append(parse_metadata_index(content))
                    elif op == OP_STATISTICS:
                        if summary_statistics is not None:
                            errors.append(f"Duplicate Statistics record at offset {rec_off}")
                        summary_statistics = parse_statistics(content)
                    elif op == OP_ATTACHMENT_INDEX:
                        pass
                    else:
                        errors.append(
                            f"Unexpected opcode 0x{op:02x} in Summary section at offset {rec_off}"
                        )

        # Cross-check ChunkIndex records
        if summary_chunk_indices:
            if len(summary_chunk_indices) != len(chunks_by_offset):
                errors.append(
                    f"ChunkIndex count ({len(summary_chunk_indices)}) != Chunk count ({len(chunks_by_offset)})"
                )
            for ci in summary_chunk_indices:
                ck = chunks_by_offset.get(ci["chunk_start_offset"])
                if ck is None:
                    errors.append(
                        f"ChunkIndex references nonexistent chunk_start_offset={ci['chunk_start_offset']}"
                    )
                    continue
                if ci["chunk_length"] != ck["length"]:
                    errors.append(
                        f"ChunkIndex length mismatch for chunk {ci['chunk_start_offset']}: "
                        f"{ci['chunk_length']} != {ck['length']}"
                    )
                if (
                    ci["message_start_time"] != ck["message_start_time"]
                    or ci["message_end_time"] != ck["message_end_time"]
                ):
                    errors.append(
                        f"ChunkIndex time mismatch for chunk {ci['chunk_start_offset']}"
                    )
                if (
                    ci["compressed_size"] != ck["compressed_size"]
                    or ci["uncompressed_size"] != ck["uncompressed_size"]
                    or ci["compression"] != ck["compression"]
                ):
                    errors.append(
                        f"ChunkIndex size/compression mismatch for chunk {ci['chunk_start_offset']}"
                    )
                actual_mi = chunk_msg_indexes.get(ci["chunk_start_offset"], {})
                expected_offsets = {ch_id: off for ch_id, (off, _) in actual_mi.items()}
                expected_mi_len = sum(length for _, length in actual_mi.values())
                if ci["message_index_offsets"] != expected_offsets:
                    errors.append(
                        f"ChunkIndex message_index_offsets mismatch for chunk {ci['chunk_start_offset']}: "
                        f"{ci['message_index_offsets']} != {expected_offsets}"
                    )
                if ci["message_index_length"] != expected_mi_len:
                    errors.append(
                        f"ChunkIndex message_index_length mismatch for chunk {ci['chunk_start_offset']}: "
                        f"{ci['message_index_length']} != {expected_mi_len}"
                    )

        # Cross-check MetadataIndex records
        for mi in summary_metadata_indices:
            md = metadata_records.get(mi["offset"])
            if md is None:
                errors.append(f"MetadataIndex references nonexistent offset={mi['offset']}")
            else:
                if md["length"] != mi["length"] or md["name"] != mi["name"]:
                    errors.append(
                        f"MetadataIndex mismatch at offset {mi['offset']}: {mi} vs {md}"
                    )

        # Cross-check Statistics
        expected_start_time = min_log_time if min_log_time is not None else 0
        expected_end_time = max_log_time if max_log_time is not None else 0
        report["computed_counts"] = {
            "message_count": total_messages,
            "schema_count": len(schemas),
            "channel_count": len(channels),
            "attachment_count": attachment_count,
            "metadata_count": len(metadata_records),
            "chunk_count": len(chunks_by_offset),
            "message_start_time": expected_start_time,
            "message_end_time": expected_end_time,
            "channel_message_counts": {str(k): v for k, v in sorted(channel_message_counts.items())},
        }
        if summary_statistics is not None:
            report["statistics"] = {
                **summary_statistics,
                "channel_message_counts": {
                    str(k): v for k, v in sorted(summary_statistics["channel_message_counts"].items())
                },
            }
            checks = [
                ("message_count", summary_statistics["message_count"], total_messages),
                ("schema_count", summary_statistics["schema_count"], len(schemas)),
                ("channel_count", summary_statistics["channel_count"], len(channels)),
                ("attachment_count", summary_statistics["attachment_count"], attachment_count),
                ("metadata_count", summary_statistics["metadata_count"], len(metadata_records)),
                ("chunk_count", summary_statistics["chunk_count"], len(chunks_by_offset)),
                ("message_start_time", summary_statistics["message_start_time"], expected_start_time),
                ("message_end_time", summary_statistics["message_end_time"], expected_end_time),
            ]
            for field_name, stored_val, actual_val in checks:
                if stored_val != actual_val:
                    errors.append(
                        f"Statistics.{field_name} mismatch: stored={stored_val}, actual={actual_val}"
                    )
            if summary_statistics["channel_message_counts"] != channel_message_counts:
                errors.append(
                    f"Statistics.channel_message_counts mismatch: "
                    f"stored={summary_statistics['channel_message_counts']}, actual={channel_message_counts}"
                )

        # 5. Validate Summary Offset Section
        summary_offsets: List[Dict[str, Any]] = []
        if summary_offset_start != 0:
            if summary_offset_start > footer_offset:
                errors.append(
                    f"summary_offset_start ({summary_offset_start}) > footer_offset ({footer_offset})"
                )
            else:
                so_reader = BufferReader(data, offset=summary_offset_start, end=footer_offset)
                while so_reader.remaining > 0:
                    op, rec_off, content, _ = so_reader.read_record()
                    if op != OP_SUMMARY_OFFSET:
                        errors.append(
                            f"Expected SummaryOffset (0x0E) at offset {rec_off}, got 0x{op:02x}"
                        )
                        continue
                    so = parse_summary_offset(content)
                    summary_offsets.append(so)
                    g_start = so["group_start"]
                    g_end = g_start + so["group_length"]
                    if g_start < summary_start or g_end > summary_offset_start:
                        errors.append(
                            f"SummaryOffset group 0x{so['group_opcode']:02x} range [{g_start}, {g_end}) "
                            f"outside summary [{summary_start}, {summary_offset_start})"
                        )
                    else:
                        g_reader = BufferReader(data, offset=g_start, end=g_end)
                        while g_reader.remaining > 0:
                            g_op, g_off, _, _ = g_reader.read_record()
                            if g_op != so["group_opcode"]:
                                errors.append(
                                    f"SummaryOffset group 0x{so['group_opcode']:02x} contains "
                                    f"mismatched opcode 0x{g_op:02x} at offset {g_off}"
                                )

        report["schemas"] = [schemas[k] for k in sorted(schemas)]
        report["channels"] = [channels[k] for k in sorted(channels)]
        report["chunks"] = [chunks_by_offset[k] for k in sorted(chunks_by_offset)]
        report["metadata"] = [metadata_records[k] for k in sorted(metadata_records)]
        report["summary_offsets"] = summary_offsets

    except ParseError as exc:
        errors.append(str(exc))

    report["valid"] = len(errors) == 0
    return report


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="Validate an MCAP v0 file against the binary spec.")
    parser.add_argument("mcap_file", help="Path to the .mcap file to validate")
    parser.add_argument("--compact", action="store_true", help="Print compact single-line JSON")
    args = parser.parse_args(argv)

    result = verify_mcap(args.mcap_file)
    if args.compact:
        print(json.dumps(result, separators=(",", ":")))
    else:
        print(json.dumps(result, indent=2))
    return 0 if result["valid"] else 1


if __name__ == "__main__":
    sys.exit(main())
