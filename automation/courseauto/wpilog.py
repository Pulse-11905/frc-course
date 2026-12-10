"""A minimal WPILOG reader (and a tiny writer, for tests and fixtures), pure Python.

Follows WPILib's "Data Log File Format Specification, Version 1.0" (wpiutil/doc/datalog.adoc):
8+ byte header (``WPILOG``, u16 version, u32 extra-header length + string), then records:
1 header-length bitfield byte, variable-length entry id / payload size / timestamp (µs),
payload. Entry id 0 = control records (Start=0, Finish=1, Set Metadata=2). Little endian.
"""

from __future__ import annotations

import struct
from dataclasses import dataclass, field
from typing import Any, Iterator

MAGIC = b"WPILOG"
CONTROL_START, CONTROL_FINISH, CONTROL_SET_METADATA = 0, 1, 2


class WpilogError(ValueError):
    pass


@dataclass
class Entry:
    id: int
    name: str
    type: str
    metadata: str


@dataclass
class Record:
    entry: int
    timestamp: int        # microseconds
    payload: bytes


@dataclass
class WpiLog:
    version: int
    extra_header: str
    entries: dict[str, Entry] = field(default_factory=dict)          # by name (last start wins)
    data: dict[str, list[tuple[int, Any]]] = field(default_factory=dict)  # name -> [(t_us, value)]

    def values(self, name: str) -> list[tuple[int, Any]]:
        return self.data.get(name, [])

    def last(self, name: str, default: Any = None) -> Any:
        v = self.data.get(name)
        return v[-1][1] if v else default

    def find(self, suffix: str) -> list[str]:
        """Entry names that equal ``suffix`` or end with ``/`` + suffix (AdvantageKit prefixes vary)."""
        s = suffix.lstrip("/")
        return [n for n in self.entries if n.lstrip("/") == s or n.endswith("/" + s)]


def _uint(b: bytes) -> int:
    return int.from_bytes(b, "little", signed=False)


def iter_records(buf: bytes) -> Iterator[Record]:
    if len(buf) < 12 or buf[:6] != MAGIC:
        raise WpilogError("not a WPILOG file")
    version = struct.unpack_from("<H", buf, 6)[0]
    if version >> 8 != 1:
        raise WpilogError(f"unsupported WPILOG version {version:#06x}")
    extra_len = struct.unpack_from("<I", buf, 8)[0]
    pos = 12 + extra_len
    n = len(buf)
    while pos < n:
        bits = buf[pos]
        id_len = (bits & 0x3) + 1
        size_len = ((bits >> 2) & 0x3) + 1
        ts_len = ((bits >> 4) & 0x7) + 1
        hdr = 1 + id_len + size_len + ts_len
        if pos + hdr > n:
            break  # truncated tail (a log cut off mid-write): stop cleanly
        p = pos + 1
        eid = _uint(buf[p:p + id_len]); p += id_len
        size = _uint(buf[p:p + size_len]); p += size_len
        ts = _uint(buf[p:p + ts_len]); p += ts_len
        if p + size > n:
            break
        yield Record(eid, ts, buf[p:p + size])
        pos = p + size


def decode_value(type_: str, payload: bytes) -> Any:
    try:
        if type_ == "boolean":
            return payload[:1] != b"\x00"
        if type_ == "int64":
            return struct.unpack("<q", payload[:8])[0]
        if type_ == "float":
            return struct.unpack("<f", payload[:4])[0]
        if type_ == "double":
            return struct.unpack("<d", payload[:8])[0]
        if type_ in ("string", "json"):
            return payload.decode("utf-8", "replace")
        if type_ == "boolean[]":
            return [b != 0 for b in payload]
        if type_ == "int64[]":
            return list(struct.unpack(f"<{len(payload) // 8}q", payload[: len(payload) // 8 * 8]))
        if type_ == "float[]":
            return list(struct.unpack(f"<{len(payload) // 4}f", payload[: len(payload) // 4 * 4]))
        if type_ == "double[]":
            return list(struct.unpack(f"<{len(payload) // 8}d", payload[: len(payload) // 8 * 8]))
        if type_ == "string[]":
            count = struct.unpack_from("<I", payload, 0)[0]
            p, out = 4, []
            for _ in range(count):
                ln = struct.unpack_from("<I", payload, p)[0]
                p += 4
                out.append(payload[p:p + ln].decode("utf-8", "replace"))
                p += ln
            return out
    except struct.error:
        return None
    return payload  # raw and unknown types


def read_bytes(buf: bytes, names: set[str] | None = None) -> WpiLog:
    """Parse a whole log. ``names``: only keep values for these entry names (others are skipped)."""
    version = struct.unpack_from("<H", buf, 6)[0] if len(buf) >= 8 else 0
    extra_len = struct.unpack_from("<I", buf, 8)[0] if len(buf) >= 12 else 0
    log = WpiLog(version, buf[12:12 + extra_len].decode("utf-8", "replace"))
    active: dict[int, Entry] = {}
    for rec in iter_records(buf):
        if rec.entry == 0:
            pl = rec.payload
            if not pl:
                continue
            kind = pl[0]
            if kind == CONTROL_START and len(pl) >= 17:
                eid = struct.unpack_from("<I", pl, 1)[0]
                p = 5
                nl = struct.unpack_from("<I", pl, p)[0]; p += 4
                name = pl[p:p + nl].decode("utf-8", "replace"); p += nl
                tl = struct.unpack_from("<I", pl, p)[0]; p += 4
                typ = pl[p:p + tl].decode("utf-8", "replace"); p += tl
                ml = struct.unpack_from("<I", pl, p)[0]; p += 4
                meta = pl[p:p + ml].decode("utf-8", "replace")
                e = Entry(eid, name, typ, meta)
                active[eid] = e
                log.entries[name] = e
            elif kind == CONTROL_FINISH and len(pl) >= 5:
                active.pop(struct.unpack_from("<I", pl, 1)[0], None)
            elif kind == CONTROL_SET_METADATA and len(pl) >= 9:
                eid = struct.unpack_from("<I", pl, 1)[0]
                ml = struct.unpack_from("<I", pl, 5)[0]
                if eid in active:
                    active[eid].metadata = pl[9:9 + ml].decode("utf-8", "replace")
            continue
        e = active.get(rec.entry)
        if e is None or (names is not None and e.name not in names):
            continue
        log.data.setdefault(e.name, []).append((rec.timestamp, decode_value(e.type, rec.payload)))
    return log


def read(path: str, names: set[str] | None = None) -> WpiLog:
    with open(path, "rb") as f:
        return read_bytes(f.read(), names)


# ------------------------------------------------------------------ writer (tests, fixtures)

def _minimal(v: int, max_len: int) -> bytes:
    for ln in range(1, max_len + 1):
        if v < (1 << (8 * ln)):
            return v.to_bytes(ln, "little")
    raise WpilogError("value too large")


def _record(eid: int, ts: int, payload: bytes) -> bytes:
    i, s, t = _minimal(eid, 4), _minimal(len(payload), 4), _minimal(ts, 8)
    bits = (len(i) - 1) | ((len(s) - 1) << 2) | ((len(t) - 1) << 4)
    return bytes([bits]) + i + s + t + payload


def encode_value(type_: str, v: Any) -> bytes:
    if type_ == "boolean":
        return b"\x01" if v else b"\x00"
    if type_ == "int64":
        return struct.pack("<q", v)
    if type_ == "float":
        return struct.pack("<f", v)
    if type_ == "double":
        return struct.pack("<d", v)
    if type_ in ("string", "json"):
        return v.encode("utf-8")
    if type_ == "double[]":
        return struct.pack(f"<{len(v)}d", *v)
    if type_ == "int64[]":
        return struct.pack(f"<{len(v)}q", *v)
    if type_ == "boolean[]":
        return bytes(1 if x else 0 for x in v)
    if type_ == "string[]":
        out = struct.pack("<I", len(v))
        for s in v:
            b = s.encode("utf-8")
            out += struct.pack("<I", len(b)) + b
        return out
    return bytes(v)


class Writer:
    def __init__(self, extra_header: str = ""):
        eh = extra_header.encode("utf-8")
        self.buf = bytearray(MAGIC + struct.pack("<HI", 0x0100, len(eh)) + eh)
        self.ids: dict[str, tuple[int, str]] = {}

    def start(self, name: str, type_: str, metadata: str = "", ts: int = 0) -> int:
        eid = len(self.ids) + 1
        self.ids[name] = (eid, type_)
        n, t, m = name.encode(), type_.encode(), metadata.encode()
        pl = (bytes([CONTROL_START]) + struct.pack("<I", eid) + struct.pack("<I", len(n)) + n
              + struct.pack("<I", len(t)) + t + struct.pack("<I", len(m)) + m)
        self.buf += _record(0, ts, pl)
        return eid

    def append(self, name: str, value: Any, ts: int) -> None:
        eid, typ = self.ids[name]
        self.buf += _record(eid, ts, encode_value(typ, value))

    def finish(self, name: str, ts: int = 0) -> None:
        eid, _ = self.ids[name]
        self.buf += _record(0, ts, bytes([CONTROL_FINISH]) + struct.pack("<I", eid))

    def bytes(self) -> bytes:
        return bytes(self.buf)
