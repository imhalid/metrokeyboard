"""Minimal dependency-free ONNX protobuf reader (only what tools/convert_context.py needs).

Parses ModelProto -> GraphProto (nodes, initializers, inputs, outputs) straight from the protobuf wire format, so the
converter runs with a stock Python 3 (no onnx / numpy packages).
"""

from __future__ import annotations

import struct
from dataclasses import dataclass, field

# TensorProto.DataType
FLOAT, UINT8, INT8, UINT16, INT16, INT32, INT64, STRING, BOOL, FLOAT16, DOUBLE = 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11
_DTYPE_FMT = {FLOAT: "f", UINT8: "B", INT8: "b", INT32: "i", INT64: "q", DOUBLE: "d", BOOL: "?"}
_DTYPE_NAME = {FLOAT: "float32", UINT8: "uint8", INT8: "int8", INT32: "int32", INT64: "int64", DOUBLE: "float64", BOOL: "bool"}


def _varint(buf: bytes, pos: int) -> tuple[int, int]:
    result = 0
    shift = 0
    while True:
        b = buf[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if b < 0x80:
            return result, pos
        shift += 7


def _fields(buf: bytes):
    """Yields (field_number, wire_type, value) where value is int for varint/fixed and bytes for length-delimited."""
    pos = 0
    n = len(buf)
    while pos < n:
        key, pos = _varint(buf, pos)
        fnum, wt = key >> 3, key & 7
        if wt == 0:
            v, pos = _varint(buf, pos)
        elif wt == 1:
            v = buf[pos:pos + 8]
            pos += 8
        elif wt == 2:
            ln, pos = _varint(buf, pos)
            v = buf[pos:pos + ln]
            pos += ln
        elif wt == 5:
            v = buf[pos:pos + 4]
            pos += 4
        else:
            raise ValueError(f"unsupported wire type {wt}")
        yield fnum, wt, v


def _signed64(v: int) -> int:
    return v - (1 << 64) if v >= 1 << 63 else v


def _packed_varints(v) -> list[int]:
    if isinstance(v, int):
        return [_signed64(v)]
    out = []
    pos = 0
    while pos < len(v):
        x, pos = _varint(v, pos)
        out.append(_signed64(x))
    return out


@dataclass
class Tensor:
    name: str = ""
    dims: list[int] = field(default_factory=list)
    data_type: int = 0
    raw: bytes = b""

    @property
    def dtype(self) -> str:
        return _DTYPE_NAME.get(self.data_type, str(self.data_type))

    def size(self) -> int:
        n = 1
        for d in self.dims:
            n *= d
        return n

    def values(self) -> list:
        fmt = _DTYPE_FMT[self.data_type]
        return list(struct.unpack("<" + fmt * self.size(), self.raw))


def _tensor(buf: bytes) -> Tensor:
    t = Tensor()
    floats: list[float] = []
    int32s: list[int] = []
    int64s: list[int] = []
    doubles: list[float] = []
    for f, wt, v in _fields(buf):
        if f == 1:
            t.dims.extend(_packed_varints(v))
        elif f == 2:
            t.data_type = v
        elif f == 4:
            floats.extend(struct.unpack("<f", v) if wt == 5 else struct.unpack("<" + "f" * (len(v) // 4), v))
        elif f == 5:
            int32s.extend(_packed_varints(v))
        elif f == 7:
            int64s.extend(_packed_varints(v))
        elif f == 8:
            t.name = v.decode()
        elif f == 9:
            t.raw = bytes(v)
        elif f == 10:
            doubles.extend(struct.unpack("<d", v) if wt == 1 else struct.unpack("<" + "d" * (len(v) // 8), v))
        elif f == 14 and v == 1:
            raise ValueError(f"external data not supported ({t.name})")
    if not t.raw:
        if floats:
            t.raw = struct.pack("<" + "f" * len(floats), *floats)
        elif doubles:
            t.raw = struct.pack("<" + "d" * len(doubles), *doubles)
        elif int64s:
            t.raw = struct.pack("<" + "q" * len(int64s), *int64s)
        elif int32s:
            # int32_data also carries int8/uint8/bool/int16 values.
            fmt = _DTYPE_FMT.get(t.data_type, "i")
            t.raw = struct.pack("<" + fmt * len(int32s), *int32s)
    return t


@dataclass
class Attribute:
    name: str = ""
    f: float | None = None
    i: int | None = None
    s: bytes | None = None
    t: Tensor | None = None
    floats: list[float] = field(default_factory=list)
    ints: list[int] = field(default_factory=list)

    @property
    def value(self):
        if self.t is not None:
            return self.t
        if self.ints:
            return self.ints
        if self.floats:
            return self.floats
        if self.s is not None:
            return self.s
        if self.f is not None:
            return self.f
        return self.i


def _attribute(buf: bytes) -> Attribute:
    a = Attribute()
    for f, wt, v in _fields(buf):
        if f == 1:
            a.name = v.decode()
        elif f == 2:
            a.f = struct.unpack("<f", v)[0]
        elif f == 3:
            a.i = _signed64(v)
        elif f == 4:
            a.s = bytes(v)
        elif f == 5:
            a.t = _tensor(v)
        elif f == 7:
            a.floats.extend(struct.unpack("<f", v) if wt == 5 else struct.unpack("<" + "f" * (len(v) // 4), v))
        elif f == 8:
            a.ints.extend(_packed_varints(v))
    return a


@dataclass
class Node:
    op_type: str = ""
    name: str = ""
    domain: str = ""
    inputs: list[str] = field(default_factory=list)
    outputs: list[str] = field(default_factory=list)
    attrs: dict[str, Attribute] = field(default_factory=dict)

    def attr(self, name: str, default=None):
        a = self.attrs.get(name)
        return default if a is None else a.value


def _node(buf: bytes) -> Node:
    n = Node()
    for f, _, v in _fields(buf):
        if f == 1:
            n.inputs.append(v.decode())
        elif f == 2:
            n.outputs.append(v.decode())
        elif f == 3:
            n.name = v.decode()
        elif f == 4:
            n.op_type = v.decode()
        elif f == 7:
            n.domain = v.decode()
        elif f == 5:
            a = _attribute(v)
            n.attrs[a.name] = a
    return n


def _value_info_name(buf: bytes) -> str:
    for f, _, v in _fields(buf):
        if f == 1:
            return v.decode()
    return ""


@dataclass
class Graph:
    nodes: list[Node] = field(default_factory=list)
    initializers: dict[str, Tensor] = field(default_factory=dict)
    inputs: list[str] = field(default_factory=list)
    outputs: list[str] = field(default_factory=list)


@dataclass
class Model:
    ir_version: int = 0
    opsets: dict[str, int] = field(default_factory=dict)
    producer: str = ""
    graph: Graph = field(default_factory=Graph)


def _graph(buf: bytes) -> Graph:
    g = Graph()
    for f, _, v in _fields(buf):
        if f == 1:
            g.nodes.append(_node(v))
        elif f == 5:
            t = _tensor(v)
            g.initializers[t.name] = t
        elif f == 11:
            g.inputs.append(_value_info_name(v))
        elif f == 12:
            g.outputs.append(_value_info_name(v))
    return g


def load_model(data: bytes) -> Model:
    m = Model()
    for f, _, v in _fields(data):
        if f == 1:
            m.ir_version = v
        elif f == 2:
            m.producer = v.decode()
        elif f == 7:
            m.graph = _graph(v)
        elif f == 8:
            domain = ""
            version = 0
            for f2, _, v2 in _fields(v):
                if f2 == 1:
                    domain = v2.decode()
                elif f2 == 2:
                    version = v2
            m.opsets[domain] = version
    return m
