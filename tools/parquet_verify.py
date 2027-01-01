#!/usr/bin/env python3
"""
Pure Python 3 stdlib Apache Parquet verifier for NodeDeck LeRobot v2.1 exports.
Validates PAR1 magic, footer length, Thrift TCompactProtocol FileMetaData, Schema,
RowGroup offsets, PageHeader, and decodes UNCOMPRESSED PLAIN data pages back into rows.
"""
import argparse
import json
import struct
import sys


class CompactReader:
    def __init__(self, data: bytes, pos: int = 0):
        self.data = data
        self.pos = pos
        self._last_field_stack = []
        self._last_field = 0

    def read_byte(self) -> int:
        b = self.data[self.pos]
        self.pos += 1
        return b

    def read_varint(self) -> int:
        result = 0
        shift = 0
        while True:
            b = self.read_byte()
            result |= (b & 0x7F) << shift
            if not (b & 0x80):
                return result
            shift += 7

    def read_zigzag_i32(self) -> int:
        n = self.read_varint()
        return (n >> 1) ^ -(n & 1)

    def read_zigzag_i64(self) -> int:
        n = self.read_varint()
        return (n >> 1) ^ -(n & 1)

    def read_binary(self) -> bytes:
        ln = self.read_varint()
        b = self.data[self.pos : self.pos + ln]
        self.pos += ln
        return b

    def begin_struct(self):
        self._last_field_stack.append(self._last_field)
        self._last_field = 0

    def end_struct(self):
        self._last_field = self._last_field_stack.pop()

    def read_field_header(self):
        b = self.read_byte()
        if b == 0:
            return None, 0
        t = b & 0x0F
        delta = (b >> 4) & 0x0F
        if delta == 0:
            fid = self.read_zigzag_i32()
        else:
            fid = self._last_field + delta
        self._last_field = fid
        return fid, t

    def read_list_header(self):
        b = self.read_byte()
        size = (b >> 4) & 0x0F
        elem_type = b & 0x0F
        if size == 15:
            size = self.read_varint()
        return size, elem_type


def read_schema_element(r: CompactReader) -> dict:
    r.begin_struct()
    elem = {}
    while True:
        fid, t = r.read_field_header()
        if fid is None:
            break
        if fid == 1:
            elem["type"] = r.read_zigzag_i32()
        elif fid == 2:
            elem["type_length"] = r.read_zigzag_i32()
        elif fid == 3:
            elem["repetition_type"] = r.read_zigzag_i32()
        elif fid == 4:
            elem["name"] = r.read_binary().decode("utf-8")
        elif fid == 5:
            elem["num_children"] = r.read_zigzag_i32()
        elif fid == 6:
            elem["converted_type"] = r.read_zigzag_i32()
        else:
            raise ValueError(f"Unexpected SchemaElement field {fid} type {t}")
    r.end_struct()
    return elem


def read_column_metadata(r: CompactReader) -> dict:
    r.begin_struct()
    meta = {}
    while True:
        fid, t = r.read_field_header()
        if fid is None:
            break
        if fid == 1:
            meta["type"] = r.read_zigzag_i32()
        elif fid == 2:
            sz, _ = r.read_list_header()
            meta["encodings"] = [r.read_zigzag_i32() for _ in range(sz)]
        elif fid == 3:
            sz, _ = r.read_list_header()
            meta["path_in_schema"] = [r.read_binary().decode("utf-8") for _ in range(sz)]
        elif fid == 4:
            meta["codec"] = r.read_zigzag_i32()
        elif fid == 5:
            meta["num_values"] = r.read_zigzag_i64()
        elif fid == 6:
            meta["total_uncompressed_size"] = r.read_zigzag_i64()
        elif fid == 7:
            meta["total_compressed_size"] = r.read_zigzag_i64()
        elif fid == 9:
            meta["data_page_offset"] = r.read_zigzag_i64()
        else:
            raise ValueError(f"Unexpected ColumnMetaData field {fid} type {t}")
    r.end_struct()
    return meta


def read_page_header(r: CompactReader) -> dict:
    r.begin_struct()
    ph = {}
    while True:
        fid, _ = r.read_field_header()
        if fid is None:
            break
        if fid == 1:
            ph["type"] = r.read_zigzag_i32()
        elif fid == 2:
            ph["uncompressed_page_size"] = r.read_zigzag_i32()
        elif fid == 3:
            ph["compressed_page_size"] = r.read_zigzag_i32()
        elif fid == 5:
            r.begin_struct()
            dph = {}
            while True:
                dfid, _ = r.read_field_header()
                if dfid is None:
                    break
                if dfid == 1:
                    dph["num_values"] = r.read_zigzag_i32()
                elif dfid in (2, 3, 4):
                    dph[f"f{dfid}"] = r.read_zigzag_i32()
            r.end_struct()
            ph["data_page_header"] = dph
    r.end_struct()
    return ph


def verify_parquet(path: str) -> dict:
    with open(path, "rb") as f:
        data = f.read()

    if len(data) < 12:
        raise ValueError("File too small to be valid Parquet")
    if data[:4] != b"PAR1":
        raise ValueError("Missing leading PAR1 magic")
    if data[-4:] != b"PAR1":
        raise ValueError("Missing trailing PAR1 magic")

    footer_len = struct.unpack("<I", data[-8:-4])[0]
    footer_start = len(data) - 8 - footer_len
    if footer_start < 4:
        raise ValueError("Invalid footer length")

    r = CompactReader(data, footer_start)
    r.begin_struct()
    meta = {"schema": [], "row_groups": [], "key_value_metadata": {}}
    while True:
        fid, t = r.read_field_header()
        if fid is None:
            break
        if fid == 1:
            meta["version"] = r.read_zigzag_i32()
        elif fid == 2:
            sz, _ = r.read_list_header()
            meta["schema"] = [read_schema_element(r) for _ in range(sz)]
        elif fid == 3:
            meta["num_rows"] = r.read_zigzag_i64()
        elif fid == 4:
            rg_sz, _ = r.read_list_header()
            for _ in range(rg_sz):
                r.begin_struct()
                rg = {"columns": []}
                while True:
                    rfid, _ = r.read_field_header()
                    if rfid is None:
                        break
                    if rfid == 1:
                        csz, _ = r.read_list_header()
                        for _ in range(csz):
                            r.begin_struct()
                            col = {}
                            while True:
                                cfid, _ = r.read_field_header()
                                if cfid is None:
                                    break
                                if cfid == 2:
                                    col["file_offset"] = r.read_zigzag_i64()
                                elif cfid == 3:
                                    col["meta_data"] = read_column_metadata(r)
                            r.end_struct()
                            rg["columns"].append(col)
                    elif rfid == 2:
                        rg["total_byte_size"] = r.read_zigzag_i64()
                    elif rfid == 3:
                        rg["num_rows"] = r.read_zigzag_i64()
                r.end_struct()
                meta["row_groups"].append(rg)
        elif fid == 5:
            kv_sz, _ = r.read_list_header()
            for _ in range(kv_sz):
                r.begin_struct()
                k = v = ""
                while True:
                    kfid, _ = r.read_field_header()
                    if kfid is None:
                        break
                    if kfid == 1:
                        k = r.read_binary().decode("utf-8")
                    elif kfid == 2:
                        v = r.read_binary().decode("utf-8")
                r.end_struct()
                meta["key_value_metadata"][k] = v
        elif fid == 6:
            meta["created_by"] = r.read_binary().decode("utf-8")
        else:
            raise ValueError(f"Unexpected FileMetaData field {fid} type {t}")
    r.end_struct()

    if r.pos != len(data) - 8:
        raise ValueError(f"Footer end mismatch: parsed to {r.pos}, expected {len(data) - 8}")

    decoded_preview = {}
    for rg in meta["row_groups"]:
        for col in rg["columns"]:
            cm = col["meta_data"]
            off = cm["data_page_offset"]
            pr = CompactReader(data, off)
            ph = read_page_header(pr)
            payload = data[pr.pos : pr.pos + ph["compressed_page_size"]]
            if len(payload) != ph["compressed_page_size"]:
                raise ValueError(f"Truncated page for {cm['path_in_schema']}")
            nvals = ph["data_page_header"]["num_values"]
            ctype = cm["type"]
            col_name = cm["path_in_schema"][0]
            if ctype == 2:  # INT64
                vals = list(struct.unpack(f"<{nvals}q", payload))
            elif ctype == 4:  # FLOAT
                vals = list(struct.unpack(f"<{nvals}f", payload))
            elif ctype == 5:  # DOUBLE
                vals = list(struct.unpack(f"<{nvals}d", payload))
            elif ctype == 6:  # BYTE_ARRAY / UTF8
                vals = []
                p = 0
                for _ in range(nvals):
                    ln = struct.unpack("<I", payload[p : p + 4])[0]
                    p += 4
                    vals.append(payload[p : p + ln].decode("utf-8"))
                    p += ln
            else:
                raise ValueError(f"Unsupported column type {ctype}")
            decoded_preview[col_name] = vals[:3]

    return {
        "valid": True,
        "version": meta.get("version"),
        "created_by": meta.get("created_by"),
        "num_rows": meta.get("num_rows"),
        "columns": [e["name"] for e in meta["schema"][1:]],
        "key_value_metadata": meta["key_value_metadata"],
        "preview_first_3": decoded_preview,
    }


def main():
    parser = argparse.ArgumentParser(description="Verify NodeDeck Apache Parquet files.")
    parser.add_argument("path", help="Path to .parquet file")
    args = parser.parse_args()
    try:
        summary = verify_parquet(args.path)
        print(json.dumps(summary, indent=2))
        sys.exit(0)
    except Exception as exc:
        print(json.dumps({"valid": False, "error": str(exc)}, indent=2), file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
