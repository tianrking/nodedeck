#!/usr/bin/env python3
"""
NodeDeck Companion Bridge & Live Inspector (ROS 2 / Zenoh / Foxglove / MAVLink)

Supports three operating modes matching NodeDeck (eu.w0x7ce.nodedeck):
  1. --mode foxglove --url ws://<phone-ip>:8765
     Connects via Foxglove WebSocket v1 (`foxglove.websocket.v1`), subscribes to
     advertised NodeDeck channels, and republishes into ROS 2 (when `rclpy` is
     available), forwards to Zenoh (optional), or prints clean JSON/stats standalone.

  2. --mode zenoh-tcp --listen 0.0.0.0:7448
     Accepts NodeDeck's compact framed Zenoh LAN TCP stream (`ZN` magic), forwards
     into Eclipse Zenoh (when `eclipse-zenoh` is installed) and/or ROS 2, and
     inspects live topics & rates.

  3. --mode mavlink --listen 0.0.0.0:14550
     Listens on UDP for MAVLink v2 (and v1) packets from NodeDeck and decodes
     HEARTBEAT (0), ATTITUDE (30), VISION_POSITION_ESTIMATE (102), and
     HIGHRES_IMU (105) with zero mandatory third-party dependencies.
"""

from __future__ import annotations

import argparse
import asyncio
import base64
import json
import math
import signal
import socket
import struct
import sys
import time
from collections import defaultdict
from dataclasses import dataclass, field
from typing import Any, Dict, List, Optional, Tuple

# ---------------------------------------------------------------------------
# Optional ecosystem integrations (graceful degradation when absent)
# ---------------------------------------------------------------------------

try:
    import websockets  # type: ignore
except ImportError:
    websockets = None

try:
    import zenoh  # type: ignore
except ImportError:
    zenoh = None

try:
    import rclpy  # type: ignore
    from rclpy.node import Node as RclpyNode  # type: ignore
    from std_msgs.msg import String as RosString  # type: ignore
    from sensor_msgs.msg import (  # type: ignore
        CompressedImage as RosCompressedImage,
        Imu as RosImu,
        NavSatFix as RosNavSatFix,
    )
    from geometry_msgs.msg import (  # type: ignore
        PoseStamped as RosPoseStamped,
        TransformStamped as RosTransformStamped,
    )
    from nav_msgs.msg import Odometry as RosOdometry  # type: ignore
    from tf2_msgs.msg import TFMessage as RosTFMessage  # type: ignore

    HAS_ROS2 = True
except ImportError:
    HAS_ROS2 = False


# ---------------------------------------------------------------------------
# Shared Telemetry & Rate Counter
# ---------------------------------------------------------------------------

@dataclass
class TopicCounter:
    count: int = 0
    bytes_total: int = 0
    window_count: int = 0
    window_bytes: int = 0
    last_preview: str = ""


class StatsTracker:
    def __init__(self, interval_s: float = 2.0) -> None:
        self.interval_s = max(0.5, interval_s)
        self.topics: Dict[str, TopicCounter] = defaultdict(TopicCounter)
        self._last_flush = time.monotonic()

    def record(self, topic: str, size_bytes: int, preview: str = "") -> None:
        c = self.topics[topic]
        c.count += 1
        c.bytes_total += size_bytes
        c.window_count += 1
        c.window_bytes += size_bytes
        if preview:
            c.last_preview = preview

    def maybe_report(self) -> None:
        now = time.monotonic()
        dt = now - self._last_flush
        if dt < self.interval_s:
            return
        self._last_flush = now
        if not self.topics:
            return
        lines = [f"[stats {dt:.1f}s]"]
        for topic in sorted(self.topics):
            c = self.topics[topic]
            hz = c.window_count / dt
            kbps = (c.window_bytes / dt) / 1024.0
            preview = f" | {c.last_preview}" if c.last_preview else ""
            lines.append(
                f"  {topic:<28s} {hz:6.1f} Hz | {kbps:7.1f} KB/s | total={c.count}{preview}"
            )
            c.window_count = 0
            c.window_bytes = 0
        print("\n".join(lines), flush=True)


# ---------------------------------------------------------------------------
# Optional ROS 2 Publisher Bridge
# ---------------------------------------------------------------------------

class Ros2Republisher:
    """Publishes decoded NodeDeck JSON messages to standard ROS 2 topics when rclpy is installed."""

    def __init__(self, node_name: str = "nodedeck_bridge") -> None:
        self.enabled = False
        self._node: Any = None
        self._pubs: Dict[str, Tuple[str, Any]] = {}
        if not HAS_ROS2:
            return
        try:
            if not rclpy.ok():
                rclpy.init(args=None)
            self._node = RclpyNode(node_name)
            self.enabled = True
            print(f"[ros2] rclpy active: publishing as node '{node_name}'", flush=True)
        except Exception as exc:
            print(f"[ros2] failed to initialize rclpy ({exc}); falling back to standalone mode", flush=True)

    @staticmethod
    def _fill_stamp(ros_stamp: Any, payload: Dict[str, Any]) -> None:
        ts = payload.get("timestamp") or {}
        if isinstance(ts, dict) and "sec" in ts:
            ros_stamp.sec = int(ts.get("sec", 0))
            ros_stamp.nanosec = int(ts.get("nsec", 0))
        else:
            now_ns = time.time_ns()
            ros_stamp.sec = int(now_ns // 1_000_000_000)
            ros_stamp.nanosec = int(now_ns % 1_000_000_000)

    def _get_pub(self, topic: str) -> Tuple[str, Any]:
        if topic in self._pubs:
            return self._pubs[topic]
        ros_topic = topic if topic.startswith("/") else f"/{topic}"
        if ros_topic == "/camera/rgb/compressed":
            entry = ("compressed_image", self._node.create_publisher(RosCompressedImage, ros_topic, 10))
        elif ros_topic in ("/imu/data", "/imu/data_raw"):
            entry = ("imu", self._node.create_publisher(RosImu, ros_topic, 20))
        elif ros_topic == "/arcore/pose":
            entry = ("pose", self._node.create_publisher(RosPoseStamped, ros_topic, 10))
        elif ros_topic in ("/arcore/odom", "/wheel_odom"):
            entry = ("odom", self._node.create_publisher(RosOdometry, ros_topic, 10))
        elif ros_topic == "/gnss/fix":
            entry = ("gnss", self._node.create_publisher(RosNavSatFix, ros_topic, 10))
        elif ros_topic in ("/tf", "/tf_static"):
            entry = ("tf", self._node.create_publisher(RosTFMessage, ros_topic, 20))
        else:
            entry = ("json", self._node.create_publisher(RosString, f"/nodedeck/json{ros_topic}", 10))
        self._pubs[topic] = entry
        return entry

    def publish_json(self, topic: str, payload: Dict[str, Any], raw_text: str) -> None:
        if not self.enabled:
            return
        kind, pub = self._get_pub(topic)
        try:
            if kind == "compressed_image":
                msg = RosCompressedImage()
                self._fill_stamp(msg.header.stamp, payload)
                msg.header.frame_id = str(payload.get("frame_id", "camera_optical"))
                msg.format = str(payload.get("format", "jpeg"))
                b64 = payload.get("data", "")
                msg.data = base64.b64decode(b64) if isinstance(b64, str) else b""
                pub.publish(msg)
            elif kind == "imu":
                msg = RosImu()
                self._fill_stamp(msg.header.stamp, payload)
                msg.header.frame_id = str(payload.get("frame_id", "imu_link"))
                ori = payload.get("orientation")
                if isinstance(ori, dict):
                    msg.orientation.x = float(ori.get("x", 0.0))
                    msg.orientation.y = float(ori.get("y", 0.0))
                    msg.orientation.z = float(ori.get("z", 0.0))
                    msg.orientation.w = float(ori.get("w", 1.0))
                gyro = payload.get("gyro") or payload.get("angular_velocity") or {}
                if isinstance(gyro, dict):
                    msg.angular_velocity.x = float(gyro.get("x", 0.0))
                    msg.angular_velocity.y = float(gyro.get("y", 0.0))
                    msg.angular_velocity.z = float(gyro.get("z", 0.0))
                acc = payload.get("accel") or payload.get("linear_accel") or {}
                if isinstance(acc, dict):
                    msg.linear_acceleration.x = float(acc.get("x", 0.0))
                    msg.linear_acceleration.y = float(acc.get("y", 0.0))
                    msg.linear_acceleration.z = float(acc.get("z", 0.0))
                pub.publish(msg)
            elif kind == "pose":
                msg = RosPoseStamped()
                self._fill_stamp(msg.header.stamp, payload)
                msg.header.frame_id = str(payload.get("frame_id", "odom"))
                pose = payload.get("pose") or {}
                pos = pose.get("position") or {}
                ori = pose.get("orientation") or {}
                msg.pose.position.x = float(pos.get("x", 0.0))
                msg.pose.position.y = float(pos.get("y", 0.0))
                msg.pose.position.z = float(pos.get("z", 0.0))
                msg.pose.orientation.x = float(ori.get("x", 0.0))
                msg.pose.orientation.y = float(ori.get("y", 0.0))
                msg.pose.orientation.z = float(ori.get("z", 0.0))
                msg.pose.orientation.w = float(ori.get("w", 1.0))
                pub.publish(msg)
            elif kind == "odom":
                msg = RosOdometry()
                self._fill_stamp(msg.header.stamp, payload)
                msg.header.frame_id = str(payload.get("frame_id", "odom"))
                msg.child_frame_id = str(payload.get("child_frame_id", "base_link"))
                pose = payload.get("pose") or {}
                pos = pose.get("position") or {}
                ori = pose.get("orientation") or {}
                msg.pose.pose.position.x = float(pos.get("x", 0.0))
                msg.pose.pose.position.y = float(pos.get("y", 0.0))
                msg.pose.pose.position.z = float(pos.get("z", 0.0))
                msg.pose.pose.orientation.x = float(ori.get("x", 0.0))
                msg.pose.pose.orientation.y = float(ori.get("y", 0.0))
                msg.pose.pose.orientation.z = float(ori.get("z", 0.0))
                msg.pose.pose.orientation.w = float(ori.get("w", 1.0))
                lv = payload.get("linear_velocity") or {}
                av = payload.get("angular_velocity") or {}
                msg.twist.twist.linear.x = float(lv.get("x", 0.0))
                msg.twist.twist.linear.y = float(lv.get("y", 0.0))
                msg.twist.twist.linear.z = float(lv.get("z", 0.0))
                msg.twist.twist.angular.x = float(av.get("x", 0.0))
                msg.twist.twist.angular.y = float(av.get("y", 0.0))
                msg.twist.twist.angular.z = float(av.get("z", 0.0))
                pub.publish(msg)
            elif kind == "gnss":
                msg = RosNavSatFix()
                self._fill_stamp(msg.header.stamp, payload)
                msg.header.frame_id = str(payload.get("frame_id", "gnss_link"))
                msg.latitude = float(payload.get("latitude", 0.0))
                msg.longitude = float(payload.get("longitude", 0.0))
                msg.altitude = float(payload.get("altitude", 0.0))
                pub.publish(msg)
            elif kind == "tf":
                msg = RosTFMessage()
                for tr in payload.get("transforms") or []:
                    t = RosTransformStamped()
                    self._fill_stamp(t.header.stamp, tr)
                    t.header.frame_id = str(tr.get("parent_frame_id", "odom"))
                    t.child_frame_id = str(tr.get("child_frame_id", "base_link"))
                    vec = tr.get("translation") or {}
                    rot = tr.get("rotation") or {}
                    t.transform.translation.x = float(vec.get("x", 0.0))
                    t.transform.translation.y = float(vec.get("y", 0.0))
                    t.transform.translation.z = float(vec.get("z", 0.0))
                    t.transform.rotation.x = float(rot.get("x", 0.0))
                    t.transform.rotation.y = float(rot.get("y", 0.0))
                    t.transform.rotation.z = float(rot.get("z", 0.0))
                    t.transform.rotation.w = float(rot.get("w", 1.0))
                    msg.transforms.append(t)
                pub.publish(msg)
            else:
                msg = RosString()
                msg.data = raw_text
                pub.publish(msg)
            rclpy.spin_once(self._node, timeout_sec=0.0)
        except Exception as exc:
            print(f"[ros2] publish error on {topic}: {exc}", flush=True)

    def close(self) -> None:
        if self.enabled and self._node is not None:
            try:
                self._node.destroy_node()
                if rclpy.ok():
                    rclpy.shutdown()
            except Exception:
                pass
            self.enabled = False


# ---------------------------------------------------------------------------
# Optional Eclipse Zenoh Publisher Bridge
# ---------------------------------------------------------------------------

class ZenohForwarder:
    """Forwards key/payload messages into Eclipse Zenoh when `eclipse-zenoh` is installed."""

    def __init__(self, enabled: bool, prefix: str = "nodedeck", connect: Optional[str] = None) -> None:
        self.enabled = False
        self.prefix = prefix.strip("/")
        self._session: Any = None
        if not enabled:
            return
        if zenoh is None:
            print("[zenoh] 'eclipse-zenoh' not installed; running in inspect-only mode", flush=True)
            return
        try:
            cfg = zenoh.Config()
            if connect:
                cfg.insert_json5("connect/endpoints", json.dumps([connect]))
            self._session = zenoh.open(cfg)
            self.enabled = True
            print(f"[zenoh] session open (prefix='{self.prefix}')", flush=True)
        except Exception as exc:
            print(f"[zenoh] failed to open session ({exc}); inspect-only mode", flush=True)

    def put(self, key: str, payload: bytes) -> None:
        if not self.enabled or self._session is None:
            return
        clean = key.lstrip("/")
        full_key = clean if (not self.prefix or clean.startswith(f"{self.prefix}/")) else f"{self.prefix}/{clean}"
        try:
            self._session.put(full_key, payload)
        except Exception as exc:
            print(f"[zenoh] put error on '{full_key}': {exc}", flush=True)

    def close(self) -> None:
        if self._session is not None:
            try:
                self._session.close()
            except Exception:
                pass
            self._session = None
            self.enabled = False


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------

def summarize_json(topic: str, obj: Any) -> str:
    if not isinstance(obj, dict):
        return str(obj)[:80]
    if topic == "/camera/rgb/compressed":
        return f"fmt={obj.get('format')} {obj.get('width', '?')}x{obj.get('height', '?')} b64={len(str(obj.get('data', '')))}B"
    if topic in ("/arcore/pose", "/arcore/odom", "/wheel_odom"):
        pos = (obj.get("pose") or {}).get("position") or {}
        return f"pos=({pos.get('x', 0):.2f},{pos.get('y', 0):.2f},{pos.get('z', 0):.2f})"
    if topic == "/imu/data_raw":
        acc = obj.get("accel") or {}
        gyro = obj.get("gyro") or {}
        return f"acc=({acc.get('x', 0):.2f},{acc.get('y', 0):.2f},{acc.get('z', 0):.2f}) gyro=({gyro.get('x', 0):.2f},{gyro.get('y', 0):.2f},{gyro.get('z', 0):.2f})"
    if topic == "/robot/telemetry":
        return f"vbat={obj.get('battery_voltage', 0):.2f}V estop={obj.get('estop_active')}"
    if topic == "/device/status":
        return f"bat={obj.get('battery_pct')}% temp={obj.get('battery_temp_c')}C wifi={obj.get('wifi_rssi_dbm')}dBm"
    compact = json.dumps(obj, separators=(",", ":"))
    return compact[:96] + ("..." if len(compact) > 96 else "")


def write_jsonl_record(jsonl_file: Any, topic: str, timestamp_ns: int, payload_obj: Any) -> None:
    if jsonl_file is None:
        return
    rec = {"ts_ns": timestamp_ns, "topic": topic, "data": payload_obj}
    jsonl_file.write(json.dumps(rec, separators=(",", ":")) + "\n")
    jsonl_file.flush()


# ---------------------------------------------------------------------------
# Mode 1: Foxglove WebSocket v1 Client
# ---------------------------------------------------------------------------

FOXGLOVE_OP_MESSAGE_DATA = 0x01


async def run_foxglove_mode(args: argparse.Namespace, stop_event: asyncio.Event) -> None:
    if websockets is None:
        sys.exit(
            "[error] Mode 'foxglove' requires the 'websockets' package.\n"
            "Install it with: pip install -r requirements.txt"
        )

    topic_filter = set(t.strip() for t in args.topics.split(",") if t.strip()) if args.topics else None
    stats = StatsTracker(args.stats_interval)
    ros2 = Ros2Republisher() if not args.no_ros2 else None
    z_fwd = ZenohForwarder(enabled=args.zenoh_forward, prefix=args.zenoh_prefix, connect=args.zenoh_connect)
    jsonl_fp = open(args.jsonl_out, "a", encoding="utf-8") if args.jsonl_out else None

    try:
        while not stop_event.is_set():
            try:
                print(f"[foxglove] connecting to {args.url} (subprotocol=foxglove.websocket.v1)...", flush=True)
                async with websockets.connect(
                    args.url,
                    subprotocols=["foxglove.websocket.v1"],
                    max_size=16 * 1024 * 1024,
                    ping_interval=10,
                    ping_timeout=10,
                ) as ws:
                    print(f"[foxglove] connected: {args.url}", flush=True)
                    channels: Dict[int, Dict[str, Any]] = {}
                    sub_to_channel: Dict[int, int] = {}
                    next_sub_id = 1

                    while not stop_event.is_set():
                        try:
                            raw = await asyncio.wait_for(ws.recv(), timeout=0.5)
                        except asyncio.TimeoutError:
                            stats.maybe_report()
                            continue

                        if isinstance(raw, str):
                            msg = json.loads(raw)
                            op = msg.get("op")
                            if op == "serverInfo":
                                print(
                                    f"[foxglove] server='{msg.get('name')}' caps={msg.get('capabilities', [])}",
                                    flush=True,
                                )
                            elif op == "advertise":
                                subs_to_send = []
                                for ch in msg.get("channels", []):
                                    cid = int(ch["id"])
                                    topic = str(ch["topic"])
                                    channels[cid] = ch
                                    if topic_filter is not None and topic not in topic_filter:
                                        continue
                                    sid = next_sub_id
                                    next_sub_id += 1
                                    sub_to_channel[sid] = cid
                                    subs_to_send.append({"id": sid, "channelId": cid})
                                    print(
                                        f"[foxglove] +sub id={sid} ch={cid} topic={topic} schema={ch.get('schemaName')}",
                                        flush=True,
                                    )
                                if subs_to_send:
                                    await ws.send(json.dumps({"op": "subscribe", "subscriptions": subs_to_send}))
                            elif op == "unadvertise":
                                for cid in msg.get("channelIds", []):
                                    channels.pop(int(cid), None)
                            elif op == "status":
                                print(f"[foxglove] status level={msg.get('level')} msg={msg.get('message')}", flush=True)
                        elif isinstance(raw, (bytes, bytearray)):
                            if len(raw) < 13:
                                continue
                            opcode = raw[0]
                            if opcode != FOXGLOVE_OP_MESSAGE_DATA:
                                continue
                            sub_id, ts_ns = struct.unpack_from("<IQ", raw, 1)
                            payload_bytes = bytes(raw[13:])
                            cid = sub_to_channel.get(sub_id)
                            ch = channels.get(cid, {}) if cid is not None else {}
                            topic = str(ch.get("topic", f"/unknown/sub_{sub_id}"))

                            preview = ""
                            decoded: Any = None
                            try:
                                text = payload_bytes.decode("utf-8")
                                decoded = json.loads(text)
                                preview = summarize_json(topic, decoded)
                                if ros2 and ros2.enabled and isinstance(decoded, dict):
                                    ros2.publish_json(topic, decoded, text)
                                write_jsonl_record(jsonl_fp, topic, ts_ns, decoded)
                            except Exception:
                                preview = f"<{len(payload_bytes)}B binary>"

                            if z_fwd.enabled:
                                z_fwd.put(topic, payload_bytes)

                            stats.record(topic, len(payload_bytes), preview)
                            if args.verbose:
                                print(f"[foxglove] {topic} ts={ts_ns} {preview}", flush=True)
                            stats.maybe_report()
            except asyncio.CancelledError:
                break
            except Exception as exc:
                if stop_event.is_set():
                    break
                print(f"[foxglove] disconnected ({exc}); retrying in 2s...", flush=True)
                try:
                    await asyncio.wait_for(stop_event.wait(), timeout=2.0)
                except asyncio.TimeoutError:
                    pass
    finally:
        if jsonl_fp:
            jsonl_fp.close()
        z_fwd.close()
        if ros2:
            ros2.close()


# ---------------------------------------------------------------------------
# Mode 2: Zenoh Compact LAN TCP Stream (`ZN` magic)
# ---------------------------------------------------------------------------
#
# Supported compact NodeDeck `ZN` frame layouts (big-endian lengths):
#   Layout A (v1 versioned):
#     [0..1]   magic       = b"ZN"
#     [2]      version     = 0x01
#     [3..4]   key_len     = uint16 BE
#     [5..8]   payload_len = uint32 BE
#     [9..]    key (UTF-8) + payload (raw bytes / JSON)
#
#   Layout B (compact unversioned):
#     [0..1]   magic       = b"ZN"
#     [2..3]   key_len     = uint16 BE
#     [4..7]   payload_len = uint32 BE
#     [8..]    key (UTF-8) + payload (raw bytes / JSON)
#
#   Layout C (v2 timestamped):
#     [0..1]   magic       = b"ZN"
#     [2]      version     = 0x02
#     [3..10]  ts_ns       = uint64 BE
#     [11..12] key_len     = uint16 BE
#     [13..16] payload_len = uint32 BE
#     [17..]   key (UTF-8) + payload (raw bytes / JSON)

MAX_ZN_KEY_LEN = 1024
MAX_ZN_PAYLOAD_LEN = 16 * 1024 * 1024


async def read_zn_frame(reader: asyncio.StreamReader) -> Optional[Tuple[str, bytes, int]]:
    """Reads one `ZN`-framed packet from a TCP stream. Returns (key, payload, ts_ns) or None on EOF."""
    # Resync to b"ZN" magic
    while True:
        try:
            b0 = await reader.readexactly(1)
        except asyncio.IncompleteReadError:
            return None
        if b0 != b"Z":
            continue
        try:
            b1 = await reader.readexactly(1)
        except asyncio.IncompleteReadError:
            return None
        if b1 == b"N":
            break

    # Peek next 6 bytes (covers Layout B header completely and Layout A/C prefix)
    try:
        hdr6 = await reader.readexactly(6)
    except asyncio.IncompleteReadError:
        return None

    ts_ns = time.time_ns()
    first = hdr6[0]

    if first == 0x01:
        # Layout A: version(1) + key_len(2) + payload_len(4) => need 1 more byte
        try:
            extra = await reader.readexactly(1)
        except asyncio.IncompleteReadError:
            return None
        hdr7 = hdr6 + extra
        key_len, payload_len = struct.unpack(">HI", hdr7[1:7])
    elif first == 0x02:
        # Layout C: version(1) + ts_ns(8) + key_len(2) + payload_len(4) => need 9 more bytes
        try:
            extra = await reader.readexactly(9)
        except asyncio.IncompleteReadError:
            return None
        hdr15 = hdr6 + extra
        ts_ns, key_len, payload_len = struct.unpack(">QHI", hdr15[1:15])
    else:
        # Layout B: key_len(2) + payload_len(4)
        key_len, payload_len = struct.unpack(">HI", hdr6)

    if key_len == 0 or key_len > MAX_ZN_KEY_LEN or payload_len > MAX_ZN_PAYLOAD_LEN:
        raise ValueError(f"invalid ZN header lengths: key_len={key_len}, payload_len={payload_len}")

    try:
        key_bytes = await reader.readexactly(key_len)
        payload = await reader.readexactly(payload_len)
    except asyncio.IncompleteReadError:
        return None

    key = key_bytes.decode("utf-8", errors="replace")
    return key, payload, ts_ns


async def run_zenoh_tcp_mode(args: argparse.Namespace, stop_event: asyncio.Event) -> None:
    host, port = parse_host_port(args.listen, default_port=7448)
    stats = StatsTracker(args.stats_interval)
    ros2 = Ros2Republisher() if not args.no_ros2 else None
    z_fwd = ZenohForwarder(enabled=True, prefix=args.zenoh_prefix, connect=args.zenoh_connect)
    jsonl_fp = open(args.jsonl_out, "a", encoding="utf-8") if args.jsonl_out else None

    async def handle_client(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        peer = writer.get_extra_info("peername")
        print(f"[zenoh-tcp] client connected: {peer}", flush=True)
        try:
            while not stop_event.is_set():
                frame = await read_zn_frame(reader)
                if frame is None:
                    break
                key, payload, ts_ns = frame
                z_fwd.put(key, payload)

                preview = ""
                try:
                    text = payload.decode("utf-8")
                    obj = json.loads(text)
                    topic_norm = key if key.startswith("/") else f"/{key}"
                    preview = summarize_json(topic_norm, obj)
                    if ros2 and ros2.enabled and isinstance(obj, dict):
                        ros2.publish_json(topic_norm, obj, text)
                    write_jsonl_record(jsonl_fp, key, ts_ns, obj)
                except Exception:
                    preview = f"<{len(payload)}B binary>"

                stats.record(key, len(payload), preview)
                if args.verbose:
                    print(f"[zenoh-tcp] {key} ({len(payload)}B) {preview}", flush=True)
                stats.maybe_report()
        except Exception as exc:
            print(f"[zenoh-tcp] client {peer} error: {exc}", flush=True)
        finally:
            writer.close()
            try:
                await writer.wait_closed()
            except Exception:
                pass
            print(f"[zenoh-tcp] client disconnected: {peer}", flush=True)

    server = await asyncio.start_server(handle_client, host=host, port=port)
    print(f"[zenoh-tcp] listening on {host}:{port} (expecting 'ZN' framed stream)...", flush=True)

    try:
        while not stop_event.is_set():
            try:
                await asyncio.wait_for(stop_event.wait(), timeout=0.5)
            except asyncio.TimeoutError:
                stats.maybe_report()
    finally:
        server.close()
        await server.wait_closed()
        if jsonl_fp:
            jsonl_fp.close()
        z_fwd.close()
        if ros2:
            ros2.close()


# ---------------------------------------------------------------------------
# Mode 3: MAVLink v2 (and v1) UDP Live Inspector
# ---------------------------------------------------------------------------

MAVLINK_V2_STX = 0xFD
MAVLINK_V1_STX = 0xFE

# Standard MAVLink CRC_EXTRA bytes for core NodeDeck messages
MAVLINK_CRC_EXTRA: Dict[int, int] = {
    0: 50,     # HEARTBEAT
    30: 39,    # ATTITUDE
    102: 158,  # VISION_POSITION_ESTIMATE
    105: 93,   # HIGHRES_IMU
}

MAVLINK_MSG_NAMES: Dict[int, str] = {
    0: "HEARTBEAT",
    30: "ATTITUDE",
    102: "VISION_POSITION_ESTIMATE",
    105: "HIGHRES_IMU",
}


def mavlink_x25_crc(data: bytes, crc_extra: Optional[int] = None) -> int:
    crc = 0xFFFF
    for b in data:
        tmp = b ^ (crc & 0xFF)
        tmp ^= (tmp << 4) & 0xFF
        crc = ((crc >> 8) ^ (tmp << 8) ^ (tmp << 3) ^ (tmp >> 4)) & 0xFFFF
    if crc_extra is not None:
        tmp = crc_extra ^ (crc & 0xFF)
        tmp ^= (tmp << 4) & 0xFF
        crc = ((crc >> 8) ^ (tmp << 8) ^ (tmp << 3) ^ (tmp >> 4)) & 0xFFFF
    return crc


def pad_mavlink_payload(payload: bytes, expected_len: int) -> bytes:
    """MAVLink v2 strips trailing zero bytes; zero-pad back to fixed wire struct size."""
    if len(payload) >= expected_len:
        return payload[:expected_len]
    return payload + b"\x00" * (expected_len - len(payload))


def decode_mavlink_payload(msg_id: int, payload: bytes) -> Tuple[str, Dict[str, Any], str]:
    name = MAVLINK_MSG_NAMES.get(msg_id, f"MSG_{msg_id}")
    if msg_id == 0:
        # HEARTBEAT: custom_mode(I), type(B), autopilot(B), base_mode(B), system_status(B), mavlink_version(B)
        p = pad_mavlink_payload(payload, 9)
        custom_mode, mtype, autopilot, base_mode, sys_status, mav_ver = struct.unpack("<IBBBBB", p)
        data = {
            "custom_mode": custom_mode,
            "type": mtype,
            "autopilot": autopilot,
            "base_mode": base_mode,
            "system_status": sys_status,
            "mavlink_version": mav_ver,
        }
        summary = f"type={mtype} autopilot={autopilot} base_mode=0x{base_mode:02X} status={sys_status} v{mav_ver}"
        return name, data, summary

    if msg_id == 30:
        # ATTITUDE: time_boot_ms(I), roll(f), pitch(f), yaw(f), rollspeed(f), pitchspeed(f), yawspeed(f)
        p = pad_mavlink_payload(payload, 28)
        t_ms, roll, pitch, yaw, rspd, pspd, yspd = struct.unpack("<Iffffff", p)
        data = {
            "time_boot_ms": t_ms,
            "roll_rad": roll,
            "pitch_rad": pitch,
            "yaw_rad": yaw,
            "rollspeed": rspd,
            "pitchspeed": pspd,
            "yawspeed": yspd,
        }
        summary = (
            f"t={t_ms}ms rpy=({math.degrees(roll):+.1f},{math.degrees(pitch):+.1f},{math.degrees(yaw):+.1f})deg"
        )
        return name, data, summary

    if msg_id == 102:
        # VISION_POSITION_ESTIMATE: usec(Q), x(f), y(f), z(f), roll(f), pitch(f), yaw(f)
        p = pad_mavlink_payload(payload, 32)
        usec, x, y, z, roll, pitch, yaw = struct.unpack("<Qffffff", p)
        data = {
            "usec": usec,
            "x": x,
            "y": y,
            "z": z,
            "roll": roll,
            "pitch": pitch,
            "yaw": yaw,
        }
        summary = (
            f"pos=({x:+.3f},{y:+.3f},{z:+.3f})m "
            f"rpy=({math.degrees(roll):+.1f},{math.degrees(pitch):+.1f},{math.degrees(yaw):+.1f})deg"
        )
        return name, data, summary

    if msg_id == 105:
        # HIGHRES_IMU: time_usec(Q), 13 floats, fields_updated(H) = 62 bytes
        p = pad_mavlink_payload(payload, 62)
        vals = struct.unpack("<QfffffffffffffH", p)
        t_us = vals[0]
        xacc, yacc, zacc = vals[1], vals[2], vals[3]
        xgyro, ygyro, zgyro = vals[4], vals[5], vals[6]
        xmag, ymag, zmag = vals[7], vals[8], vals[9]
        abs_p, diff_p, p_alt, temp = vals[10], vals[11], vals[12], vals[13]
        fields_updated = vals[14]
        data = {
            "time_usec": t_us,
            "acc": [xacc, yacc, zacc],
            "gyro": [xgyro, ygyro, zgyro],
            "mag": [xmag, ymag, zmag],
            "abs_pressure": abs_p,
            "diff_pressure": diff_p,
            "pressure_alt": p_alt,
            "temperature": temp,
            "fields_updated": fields_updated,
        }
        summary = (
            f"acc=({xacc:+.2f},{yacc:+.2f},{zacc:+.2f}) "
            f"gyro=({xgyro:+.2f},{ygyro:+.2f},{zgyro:+.2f}) mask=0x{fields_updated:04X}"
        )
        return name, data, summary

    return name, {"raw_hex": payload.hex()}, f"len={len(payload)}B hex={payload[:16].hex()}"


@dataclass
class MavlinkFrame:
    version: int
    seq: int
    sys_id: int
    comp_id: int
    msg_id: int
    payload: bytes
    crc_ok: Optional[bool]


def parse_mavlink_datagram(buf: bytes) -> List[MavlinkFrame]:
    frames: List[MavlinkFrame] = []
    i = 0
    n = len(buf)
    while i < n:
        stx = buf[i]
        if stx == MAVLINK_V2_STX and i + 12 <= n:
            plen = buf[i + 1]
            incompat = buf[i + 2]
            seq = buf[i + 4]
            sys_id = buf[i + 5]
            comp_id = buf[i + 6]
            msg_id = buf[i + 7] | (buf[i + 8] << 8) | (buf[i + 9] << 16)
            sig_len = 13 if (incompat & 0x01) else 0
            total_len = 10 + plen + 2 + sig_len
            if i + total_len > n:
                break
            payload = buf[i + 10 : i + 10 + plen]
            rx_crc = struct.unpack_from("<H", buf, i + 10 + plen)[0]
            crc_extra = MAVLINK_CRC_EXTRA.get(msg_id)
            crc_ok: Optional[bool] = None
            if crc_extra is not None:
                calc = mavlink_x25_crc(buf[i + 1 : i + 10 + plen], crc_extra)
                crc_ok = (calc == rx_crc)
            frames.append(MavlinkFrame(2, seq, sys_id, comp_id, msg_id, payload, crc_ok))
            i += total_len
        elif stx == MAVLINK_V1_STX and i + 8 <= n:
            plen = buf[i + 1]
            seq = buf[i + 2]
            sys_id = buf[i + 3]
            comp_id = buf[i + 4]
            msg_id = buf[i + 5]
            total_len = 6 + plen + 2
            if i + total_len > n:
                break
            payload = buf[i + 6 : i + 6 + plen]
            rx_crc = struct.unpack_from("<H", buf, i + 6 + plen)[0]
            crc_extra = MAVLINK_CRC_EXTRA.get(msg_id)
            crc_ok = None
            if crc_extra is not None:
                calc = mavlink_x25_crc(buf[i + 1 : i + 6 + plen], crc_extra)
                crc_ok = (calc == rx_crc)
            frames.append(MavlinkFrame(1, seq, sys_id, comp_id, msg_id, payload, crc_ok))
            i += total_len
        else:
            i += 1
    return frames


async def run_mavlink_mode(args: argparse.Namespace, stop_event: asyncio.Event) -> None:
    host, port = parse_host_port(args.listen, default_port=14550)
    stats = StatsTracker(args.stats_interval)
    jsonl_fp = open(args.jsonl_out, "a", encoding="utf-8") if args.jsonl_out else None

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind((host, port))
    sock.setblocking(False)
    print(f"[mavlink] listening on UDP {host}:{port} (MAVLink v2/v1)...", flush=True)

    loop = asyncio.get_running_loop()
    try:
        while not stop_event.is_set():
            try:
                data, addr = await asyncio.wait_for(loop.sock_recvfrom(sock, 4096), timeout=0.5)
            except asyncio.TimeoutError:
                stats.maybe_report()
                continue

            frames = parse_mavlink_datagram(data)
            for f in frames:
                name, decoded, summary = decode_mavlink_payload(f.msg_id, f.payload)
                crc_tag = "" if f.crc_ok is None else (" [CRC OK]" if f.crc_ok else " [CRC ERR]")
                topic_key = f"mavlink/{name}"
                stats.record(topic_key, len(f.payload), summary + crc_tag)
                write_jsonl_record(
                    jsonl_fp,
                    topic_key,
                    time.time_ns(),
                    {
                        "src": f"{addr[0]}:{addr[1]}",
                        "v": f.version,
                        "sys": f.sys_id,
                        "comp": f.comp_id,
                        "seq": f.seq,
                        "id": f.msg_id,
                        "crc_ok": f.crc_ok,
                        "fields": decoded,
                    },
                )
                if args.verbose or f.msg_id in (0, 30, 102, 105):
                    print(
                        f"[mavlink v{f.version}] {addr[0]}:{addr[1]} "
                        f"sys={f.sys_id}:{f.comp_id} seq={f.seq:3d} {name:<24s} {summary}{crc_tag}",
                        flush=True,
                    )
            stats.maybe_report()
    finally:
        sock.close()
        if jsonl_fp:
            jsonl_fp.close()


# ---------------------------------------------------------------------------
# CLI Entrypoint
# ---------------------------------------------------------------------------

def parse_host_port(spec: str, default_port: int) -> Tuple[str, int]:
    if ":" not in spec:
        return spec, default_port
    host, port_str = spec.rsplit(":", 1)
    return (host or "0.0.0.0"), int(port_str)


def build_arg_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(
        description="NodeDeck ROS 2 / Zenoh / Foxglove / MAVLink companion bridge & live inspector."
    )
    p.add_argument(
        "--mode",
        required=True,
        choices=["foxglove", "zenoh-tcp", "mavlink"],
        help="Bridge transport mode.",
    )
    p.add_argument(
        "--url",
        default="ws://192.168.1.100:8765",
        help="Foxglove WebSocket URL (used in --mode foxglove).",
    )
    p.add_argument(
        "--listen",
        default=None,
        help="Bind host:port for zenoh-tcp (default 0.0.0.0:7448) or mavlink (default 0.0.0.0:14550).",
    )
    p.add_argument(
        "--topics",
        default="",
        help="Optional comma-separated topic allowlist for Foxglove mode (e.g. /imu/data,/arcore/pose).",
    )
    p.add_argument(
        "--no-ros2",
        action="store_true",
        help="Disable rclpy ROS 2 republishing even if ROS 2 is installed.",
    )
    p.add_argument(
        "--zenoh-forward",
        action="store_true",
        help="In foxglove mode, also forward incoming messages into Eclipse Zenoh.",
    )
    p.add_argument(
        "--zenoh-prefix",
        default="nodedeck",
        help="Key expression prefix when publishing into Eclipse Zenoh (default: nodedeck).",
    )
    p.add_argument(
        "--zenoh-connect",
        default=None,
        help="Optional Zenoh router endpoint (e.g. tcp/127.0.0.1:7447).",
    )
    p.add_argument(
        "--jsonl-out",
        default=None,
        help="Optional file path to append decoded messages as JSON-Lines.",
    )
    p.add_argument(
        "--stats-interval",
        type=float,
        default=2.0,
        help="Seconds between periodic topic rate summaries (default: 2.0).",
    )
    p.add_argument(
        "-v",
        "--verbose",
        action="store_true",
        help="Print every incoming message in addition to periodic rate stats.",
    )
    return p


async def main_async(args: argparse.Namespace) -> None:
    if args.listen is None:
        args.listen = "0.0.0.0:7448" if args.mode == "zenoh-tcp" else "0.0.0.0:14550"

    stop_event = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (signal.SIGINT, signal.SIGTERM):
        try:
            loop.add_signal_handler(sig, stop_event.set)
        except NotImplementedError:
            pass

    if args.mode == "foxglove":
        await run_foxglove_mode(args, stop_event)
    elif args.mode == "zenoh-tcp":
        await run_zenoh_tcp_mode(args, stop_event)
    elif args.mode == "mavlink":
        await run_mavlink_mode(args, stop_event)


def main() -> None:
    args = build_arg_parser().parse_args()
    try:
        asyncio.run(main_async(args))
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
