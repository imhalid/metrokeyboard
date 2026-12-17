#!/usr/bin/env python3
"""Converts tinyfix-tr's context.onnx (ContextScorerV3, py/context_arch.py) into a flat `context.tfx` for the
pure-Kotlin runner (com.metrokeyboard.engine.tinyfix.context.KotlinContextRunner), and the subword vocabulary
(src/context-vocab.ts) into `ctx_vocab.txt`. Stock Python 3 only (tools/onnx_proto.py parses the protobuf).

usage: tools/convert_context.py --onnx context.onnx --vocab <tinyfix-tr>/src/context-vocab.ts --out app/src/main/assets/tinyfix

The converter does not interpret the graph generically: it walks the exported graph, checks that it is the
ContextScorerV3 layout the Kotlin runner implements (fails loudly otherwise) and stores every weight under a
semantic name. Calibration (prior_bias, regime_inv_temp, inv_temperature) is recovered by evaluating the
constant-folded calibration subgraph on probe feature vectors.

context.tfx format (all little-endian):
  magic   "TFXC"            4 bytes
  u32     version           = 1
  u32     tensor count
  u32     data offset       (from file start; data blob is 16-byte aligned)
  entries, tensor count times:
    u8    name length, name (ASCII)
    u8    dtype             1 = float32, 2 = uint8, 3 = int8
    u8    ndim, u32 dims[ndim]
    u32   offset            (from data offset; 16-byte aligned)
    u32   byte length
  data blob

Tensors (MatMulInteger weights keep ONNX's B[K, N] row-major layout with per-tensor uint8 zero point):
  tok.q i8 [8192, 96], tok.scale f32 [8192]           per-row int8 token embedding (QuantizedEmbedding)
  seg f32 [4, 192], pos f32 [64, 192]
  <L>.w u8 [K, N], <L>.ws f32 [1] weight scale, <L>.wz u8 [1] weight zero point, <L>.b f32 [N] bias (absent for tok_proj)
     L = tok_proj, b{0..4}.qkv, b{0..4}.proj, b{0..4}.fc1, b{0..4}.fc2, attn_score, ctx_proj, ctx_head0, ctx_head3,
         feat_proj, feat_skip, head0, head3
  b{i}.ln1.w/.b, b{i}.ln2.w/.b, norm.w/.b f32 [192]
  calib.prior_bias f32 [6], calib.regime_inv_temp f32 [7], calib.inv_temperature f32 [1]
  meta.ln_eps f32 [1], meta.attn_scale f32 [1], meta.mask f32 [1] (-1e4 key mask), meta.pool_mask f32 [1] (1e4)

ctx_vocab.txt: one token per line, line i = subword id i (8192 lines, UTF-8).
"""

from __future__ import annotations

import argparse
import json
import os
import re
import struct
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import onnx_proto as P  # noqa: E402

F32, U8, I8 = 1, 2, 3
ONNX_TO_TFX = {P.FLOAT: F32, P.UINT8: U8, P.INT8: I8}


class Converter:
    def __init__(self, model: P.Model):
        self.g = model.graph
        self.init = self.g.initializers
        self.consts: dict[str, P.Tensor] = {}
        self.producer: dict[str, P.Node] = {}
        self.consumers: dict[str, list[P.Node]] = {}
        for n in self.g.nodes:
            if n.op_type == "Constant":
                self.consts[n.outputs[0]] = n.attr("value")
            for o in n.outputs:
                self.producer[o] = n
            for i in n.inputs:
                self.consumers.setdefault(i, []).append(n)
        self.out: dict[str, tuple[int, list[int], bytes]] = {}

    # -------------------------------------------------------------- helpers
    def scalar(self, name: str) -> float:
        t = self.init.get(name) or self.consts.get(name)
        if t is None:
            node = self.producer.get(name)
            if node is not None and node.op_type == "Identity":
                return self.scalar(node.inputs[0])
            raise KeyError(name)
        v = t.values()
        assert len(v) == 1, (name, t.dims)
        return v[0]

    def only_consumer(self, name: str, op: str) -> P.Node:
        cs = [c for c in self.consumers.get(name, []) if c.op_type == op]
        assert len(cs) == 1, (name, op, [c.op_type for c in self.consumers.get(name, [])])
        return cs[0]

    def put(self, name: str, t: P.Tensor, dims: list[int] | None = None):
        assert name not in self.out, name
        self.out[name] = (ONNX_TO_TFX[t.data_type], dims if dims is not None else list(t.dims), t.raw)

    def put_f32(self, name: str, values: list[float]):
        self.out[name] = (F32, [len(values)], struct.pack("<" + "f" * len(values), *values))

    # -------------------------------------------------------------- layers
    def matmul_layers(self) -> dict[str, dict]:
        """Each MatMulInteger with its weight, scales and bias (MatMulInteger -> Cast -> Mul -> [Add bias])."""
        layers = {}
        for n in self.g.nodes:
            if n.op_type != "MatMulInteger":
                continue
            a, w, az, wz = n.inputs
            dql = self.producer[a]
            assert dql.op_type == "DynamicQuantizeLinear" and dql.outputs[2] == az, n.outputs
            cast = self.only_consumer(n.outputs[0], "Cast")
            mul = self.only_consumer(cast.outputs[0], "Mul")
            scale_mul = self.producer[[i for i in mul.inputs if i != cast.outputs[0]][0]]
            assert scale_mul.op_type == "Mul" and dql.outputs[1] in scale_mul.inputs
            w_scale = [i for i in scale_mul.inputs if i != dql.outputs[1]][0]
            adds = [c for c in self.consumers.get(mul.outputs[0], []) if c.op_type == "Add"]
            bias = None
            for add in adds:
                other = [i for i in add.inputs if i != mul.outputs[0]][0]
                if other in self.init and other.endswith(".bias"):
                    bias = other
            path = n.outputs[0]
            layers[path] = dict(node=n, w=w, ws=w_scale, wz=wz, bias=bias, src=dql.inputs[0], out=(mul.outputs[0] if bias is None else None))
        return layers

    def convert(self):
        layers = self.matmul_layers()
        by_bias = {v["bias"]: v for v in layers.values() if v["bias"]}

        def layer(name: str, bias: str | None, path_hint: str | None = None):
            if bias is not None:
                v = by_bias[bias]
            else:
                matches = [v for k, v in layers.items() if path_hint in k]
                assert len(matches) == 1, (path_hint, len(matches))
                v = matches[0]
            wt = self.init[v["w"]]
            assert wt.data_type == P.UINT8 and len(wt.dims) == 2, (name, wt.dtype, wt.dims)
            self.put(name + ".w", wt)
            self.put_f32(name + ".ws", [self.scalar(v["ws"])])
            self.out[name + ".wz"] = (U8, [1], self.init[v["wz"]].raw)
            if bias is not None:
                bt = self.init[bias]
                assert bt.dims == [wt.dims[1]], (bias, bt.dims, wt.dims)
                self.put(name + ".b", bt)
            return wt.dims

        assert self.g.inputs[:3] == ["subwords", "sub_segments", "features"] and self.g.outputs == ["scores"], (self.g.inputs, self.g.outputs)
        tok_q = self.init["backbone.tok.q"]
        assert tok_q.data_type == P.INT8 and tok_q.dims == [8192, 96]
        self.put("tok.q", tok_q)
        self.put("tok.scale", self.init["backbone.tok.scale"], [8192])
        self.put("seg", self.init["backbone.seg.weight"])
        self.put("pos", self.init["backbone.pos.weight"])
        assert layer("tok_proj", None, "/backbone/tok_proj/") == [96, 192]
        n_blocks = 0
        while f"backbone.blocks.{n_blocks}.qkv.bias" in self.init:
            i = n_blocks
            for ln in ("ln1", "ln2"):
                self.put(f"b{i}.{ln}.w", self.init[f"backbone.blocks.{i}.{ln}.weight"])
                self.put(f"b{i}.{ln}.b", self.init[f"backbone.blocks.{i}.{ln}.bias"])
            assert layer(f"b{i}.qkv", f"backbone.blocks.{i}.qkv.bias") == [192, 576]
            assert layer(f"b{i}.proj", f"backbone.blocks.{i}.proj.bias") == [192, 192]
            assert layer(f"b{i}.fc1", f"backbone.blocks.{i}.fc1.bias") == [192, 512]
            assert layer(f"b{i}.fc2", f"backbone.blocks.{i}.fc2.bias") == [512, 192]
            n_blocks += 1
        assert n_blocks == 5, n_blocks
        self.put("norm.w", self.init["backbone.norm.weight"])
        self.put("norm.b", self.init["backbone.norm.bias"])
        assert layer("attn_score", "attn_score.bias") == [192, 1]
        assert layer("ctx_proj", "ctx_proj.0.bias") == [960, 192]
        assert layer("ctx_head0", "ctx_head.0.bias") == [192, 96]
        assert layer("ctx_head3", "ctx_head.3.bias") == [96, 1]
        assert layer("feat_proj", "feat_proj.0.bias") == [26, 64]
        assert layer("feat_skip", "feat_skip.bias") == [26, 1]
        assert layer("head0", "head.0.bias") == [256, 96]
        assert layer("head3", "head.3.bias") == [96, 1]
        assert len(layers) == 9 + 4 * n_blocks, len(layers)

        # Structural constants the runner hard-codes: check them.
        ops = {}
        for n in self.g.nodes:
            ops.setdefault(n.op_type, []).append(n)
        eps = {round(n.attr("epsilon"), 12) for n in ops["LayerNormalization"]}
        assert len(eps) == 1 and all(n.attr("axis", -1) == -1 for n in ops["LayerNormalization"]), eps
        self.put_f32("meta.ln_eps", [ops["LayerNormalization"][0].attr("epsilon")])
        assert len(ops["LayerNormalization"]) == 2 * n_blocks + 1
        # GELU: x * (erf(x / sqrt2) + 1) * 0.5
        for erf in ops["Erf"]:
            div = self.producer[erf.inputs[0]]
            assert div.op_type == "Div" and abs(self.scalar(div.inputs[1]) - 1.4142135381698608) < 1e-7
            add = self.only_consumer(erf.outputs[0], "Add")
            assert self.scalar([i for i in add.inputs if i != erf.outputs[0]][0]) == 1.0
            mul = self.only_consumer(add.outputs[0], "Mul")
            half = self.only_consumer(mul.outputs[0], "Mul")
            assert self.scalar([i for i in half.inputs if i != mul.outputs[0]][0]) == 0.5
        assert len(ops["Erf"]) == n_blocks + 4
        scales = set()
        for sm in ops["Softmax"]:
            assert sm.attr("axis", -1) == -1
            add = self.producer[sm.inputs[0]]
            if add.op_type == "Add":
                mul = self.producer[add.inputs[0]]
                assert mul.op_type == "Mul" and self.producer[mul.inputs[0]].op_type == "MatMul"
                scales.add(self.scalar(mul.inputs[1]))
        assert len(scales) == 1, scales
        self.put_f32("meta.attn_scale", [scales.pop()])
        masks = {self.scalar(i) for n in ops["Mul"] for i in n.inputs if (i in self.consts) and self.consts[i].data_type == P.FLOAT
                 and self.consts[i].size() == 1 and abs(self.consts[i].values()[0]) >= 1000}
        assert masks == {-10000.0, 10000.0}, masks
        self.put_f32("meta.mask", [-10000.0])
        self.put_f32("meta.pool_mask", [10000.0])
        assert len(ops["DynamicQuantizeLinear"]) == 28 and len(ops["MatMulInteger"]) == 29
        assert all(self.init[v["wz"]].data_type == P.UINT8 for v in layers.values())

        self.calibration()

    # -------------------------------------------------------------- calibration
    def eval_row(self, name: str, feats: list[float], memo: dict) -> float:
        """Evaluates a scalar-per-row float subgraph node over one feature vector (Gather axis=1 on features)."""
        if name in memo:
            return memo[name]
        if name in self.init or name in self.consts:
            v = self.scalar(name)
        else:
            n = self.producer[name]
            op = n.op_type
            if op == "Gather":
                assert n.inputs[0] == "features" and n.attr("axis") == 1
                v = feats[int(self.scalar(n.inputs[1]))]
            elif op == "Identity":
                v = self.eval_row(n.inputs[0], feats, memo)
            elif op in ("Mul", "Add", "Sub"):
                a = self.eval_row(n.inputs[0], feats, memo)
                b = self.eval_row(n.inputs[1], feats, memo)
                v = struct.unpack("<f", struct.pack("<f", a * b if op == "Mul" else a + b if op == "Add" else a - b))[0]
            elif op == "Clip":
                v = self.eval_row(n.inputs[0], feats, memo)
                if len(n.inputs) > 1 and n.inputs[1]:
                    v = max(v, self.scalar(n.inputs[1]))
                if len(n.inputs) > 2 and n.inputs[2]:
                    v = min(v, self.scalar(n.inputs[2]))
            else:
                raise ValueError(f"calibration subgraph: unexpected {op} for {name}")
        memo[name] = v
        return v

    def calibration(self):
        out = self.producer["scores"]
        assert out.op_type == "Mul"
        inv_t_name = [i for i in out.inputs if i in self.init][0]
        mul28 = self.producer[[i for i in out.inputs if i != inv_t_name][0]]
        sub5 = self.producer[mul28.inputs[0]]
        scale_name = mul28.inputs[1]
        assert sub5.op_type == "Sub"
        bias_name = sub5.inputs[1]
        add1 = self.producer[sub5.inputs[0]]
        assert add1.op_type == "Add"

        def probe(idx: dict[int, float]) -> tuple[float, float]:
            f = [0.0] * 26
            for k, v in idx.items():
                f[k] = v
            return self.eval_row(bias_name, f, {}), self.eval_row(scale_name, f, {})

        # Feature slots: 3 is_space, 4 has_marks, 5 ascii, 6 marks, 7 de_da, 8 ki, 9 mi, 18 typo, 19 is_proper.
        pb = [
            probe({6: 1, 4: 1})[0],          # marks (marked context) with marks
            probe({7: 1, 3: 1})[0],          # de_da split
            probe({8: 1, 3: 1})[0],          # ki split
            probe({9: 1, 3: 1})[0],          # mi split
            probe({18: 1})[0],               # typo
            probe({19: 1})[0],               # name, proper candidate
        ]
        rt = [
            probe({6: 1, 5: 1})[1],          # marks, ascii context
            probe({6: 1})[1],                # marks, marked context
            probe({7: 1})[1], probe({8: 1})[1], probe({9: 1})[1], probe({18: 1})[1],
            probe({})[1],                    # name
        ]
        # The structure must be exactly the py/context_arch.py one: check a few mixed probes against the formula.
        def formula(f: dict[int, float]) -> tuple[float, float]:
            g = lambda k: f.get(k, 0.0)  # noqa: E731
            mm = g(6) * (1 - g(5))
            name = max(0.0, 1 - (g(6) + g(7) + g(8) + g(9) + g(18)))
            b = pb[0] * mm * g(4) + pb[1] * g(7) * g(3) + pb[2] * g(8) * g(3) + pb[3] * g(9) * g(3) + pb[4] * g(18) + pb[5] * name * g(19)
            s = rt[0] * g(6) * g(5) + rt[1] * mm + rt[2] * g(7) + rt[3] * g(8) + rt[4] * g(9) + rt[5] * g(18) + rt[6] * name
            return b, s
        for f in ({}, {3: 1}, {7: 1}, {6: 1, 5: 1, 4: 1, 3: 1}, {19: 1, 3: 1}, {9: 1, 3: 1, 4: 1, 5: 1}, {18: 1, 19: 1, 3: 1}):
            got, want = probe(f), formula(f)
            assert abs(got[0] - want[0]) < 1e-6 and abs(got[1] - want[1]) < 1e-6, (f, got, want)
        self.put_f32("calib.prior_bias", pb)
        self.put_f32("calib.regime_inv_temp", rt)
        self.put_f32("calib.inv_temperature", [self.scalar(inv_t_name)])
        print(f"calibration: prior_bias={[round(x, 6) for x in pb]} regime_inv_temp={[round(x, 6) for x in rt]} "
              f"inv_temperature={self.scalar(inv_t_name):.8f}")

    # -------------------------------------------------------------- output
    def write(self, path: str):
        names = list(self.out.keys())
        header = bytearray(b"TFXC")
        entries = bytearray()
        offset = 0
        blobs = []
        for name in names:
            dtype, dims, raw = self.out[name]
            esize = 4 if dtype == F32 else 1
            count = 1
            for d in dims:
                count *= d
            assert len(raw) == count * esize, (name, dims, len(raw))
            pad = (-offset) % 16
            blobs.append(b"\0" * pad)
            offset += pad
            nb = name.encode("ascii")
            entries += struct.pack("<B", len(nb)) + nb + struct.pack("<BB", dtype, len(dims))
            entries += struct.pack("<" + "I" * len(dims), *dims) + struct.pack("<II", offset, len(raw))
            blobs.append(raw)
            offset += len(raw)
        data_offset = 16 + len(entries)
        data_offset += (-data_offset) % 16
        header += struct.pack("<III", 1, len(names), data_offset)
        body = bytes(header + entries)
        body += b"\0" * (data_offset - len(body))
        with open(path, "wb") as f:
            f.write(body)
            for b in blobs:
                f.write(b)
        return data_offset + offset


def read_vocab(path: str) -> list[str]:
    src = open(path, encoding="utf-8").read()
    m = re.search(r'CONTEXT_VOCAB_TEXT\s*=\s*("(?:[^"\\]|\\.)*")', src, re.S)
    if not m:
        raise ValueError("CONTEXT_VOCAB_TEXT string literal not found in " + path)
    return json.loads(m.group(1)).split("\n")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--onnx", required=True)
    ap.add_argument("--vocab", required=True, help="tinyfix-tr src/context-vocab.ts")
    ap.add_argument("--out", required=True, help="output directory (context.tfx, ctx_vocab.txt)")
    args = ap.parse_args()
    model = P.load_model(open(args.onnx, "rb").read())
    assert model.opsets.get("", 0) == 17, model.opsets
    conv = Converter(model)
    conv.convert()
    os.makedirs(args.out, exist_ok=True)
    size = conv.write(os.path.join(args.out, "context.tfx"))
    vocab = read_vocab(args.vocab)
    assert len(vocab) == 8192 and vocab[:7] == ["<pad>", "<unk>", "<cls>", "<mask>", "<cap>", "<allcap>", "<num>"], len(vocab)
    assert len(set(vocab)) == len(vocab), "duplicate vocab tokens"
    with open(os.path.join(args.out, "ctx_vocab.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(vocab))
    print(f"context.tfx: {len(conv.out)} tensors, {size} bytes; ctx_vocab.txt: {len(vocab)} tokens")


if __name__ == "__main__":
    main()
