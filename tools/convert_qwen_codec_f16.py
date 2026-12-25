#!/usr/bin/env python3
r"""Selectively convert the Qwen3-TTS 12 Hz codec GGUF from F32 to F16.

Why selective instead of converting every tensor:
- The qwentts loader reads encoder RVQ weights/codebooks and DAC snake
  alpha/beta directly as host F32 buffers (`gf_get_data` + sizeof(float));
  converting those tensors to F16 would corrupt host reads.
- Bias / norm / LayerScale tensors are consumed by ggml_add/ggml_mul alongside
  F32 activations and must stay F32.
- MatMul weights, conv kernels loaded through `gf_load_conv` (the runtime
  already narrows those to F16 on load), transposed-conv kernels loaded through
  `qwen_load_ctw`, and F32-activation 1x1 projection weights are safe to store
  as F16. This keeps the graph's activation dtype F32 while halving the largest
  weight tensors in the offline pack.

The metadata block is copied byte-for-byte. Tensor order, shapes and names are
preserved; offsets and alignment are rebuilt. The input F32 GGUF is untouched.

Usage:
    set PYTHONPATH=.cache\quant_tools
    python tools/convert_qwen_codec_f16.py \
        --input .cache/qwen3/qwen-tokenizer-12hz-F32.gguf \
        --output .cache/qwen3/qwen-tokenizer-12hz-F16.gguf
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import struct
from dataclasses import dataclass
from pathlib import Path

import numpy as np

GGUF_MAGIC = b"GGUF"
GGML_TYPE_F32 = 0
GGML_TYPE_F16 = 1

# (category name, regex) -- matched in order; first match wins.
F16_PATTERNS: list[tuple[str, re.Pattern[str]]] = [
    ("tok_enc.conv", re.compile(r"^tok_enc\.(conv\.\d+|res\.\d+\.blk\.[13]|downsample)\.weight$")),
    ("tok_enc.transformer", re.compile(r"^tok_enc\.blk\.\d+\.(attn_q|attn_k|attn_v|attn_output|ffn_up|ffn_down)\.weight$")),
    ("tok_dec.conv", re.compile(r"^tok_dec\.dec\.\d+\.(conv|res\.\d+\.conv[12])\.weight$|^tok_dec\.pre_conv\.weight$|^tok_dec\.upsample\.\d+\.dwconv\.weight$")),
    ("tok_dec.transconv", re.compile(r"^tok_dec\.dec\.\d+\.conv_t\.weight$|^tok_dec\.upsample\.\d+\.conv\.weight$")),
    ("tok_dec.transformer", re.compile(r"^tok_dec\.pre_tfm\.(input_proj|output_proj)\.weight$|^tok_dec\.pre_tfm\.blk\.\d+\.(attn_q|attn_k|attn_v|attn_output|ffn_gate|ffn_up|ffn_down)\.weight$")),
    ("tok_dec.convnext", re.compile(r"^tok_dec\.upsample\.\d+\.pwconv[12]\.weight$")),
    ("tok_dec.out_proj", re.compile(r"^tok_dec\.vq_(first|rest)\.output_proj\.weight$")),
]


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(4 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def f16_category(name: str) -> str | None:
    for cat, pattern in F16_PATTERNS:
        if pattern.match(name):
            return cat
    return None


@dataclass
class TensorInfo:
    name: str
    dims: list[int]
    ggml_type: int
    offset: int
    numel: int
    category: str | None = None


def _read_string(buf: memoryview | bytes, pos: int) -> tuple[str, int]:
    (n,) = struct.unpack_from("<Q", buf, pos)
    pos += 8
    s = bytes(buf[pos : pos + n]).decode("utf-8")
    return s, pos + n


def _skip_value(buf: memoryview | bytes, pos: int, vtype: int) -> int:
    fixed = {0: 1, 1: 1, 2: 2, 3: 2, 4: 4, 5: 4, 6: 4, 7: 1, 10: 8, 11: 8, 12: 8}
    if vtype in fixed:
        return pos + fixed[vtype]
    if vtype == 8:
        _, pos = _read_string(buf, pos)
        return pos
    if vtype == 9:
        (etype,) = struct.unpack_from("<I", buf, pos)
        pos += 4
        (count,) = struct.unpack_from("<Q", buf, pos)
        pos += 8
        for _ in range(count):
            pos = _skip_value(buf, pos, etype)
        return pos
    raise ValueError(f"unknown GGUF metadata value type {vtype}")


def parse_gguf(path: Path) -> tuple[bytes, int, int, bytes, list[TensorInfo], int, int]:
    """Return (version, kv_count, metadata_raw, tensors, data_offset, alignment)."""
    data = path.read_bytes()
    mv = memoryview(data)
    if bytes(mv[:4]) != GGUF_MAGIC:
        raise ValueError(f"{path}: not a GGUF file")
    version, tensor_count, kv_count = struct.unpack_from("<IQQ", mv, 4)
    pos = 24
    alignment = 32
    general_alignment_seen = False
    for _ in range(kv_count):
        key, pos = _read_string(mv, pos)
        (vtype,) = struct.unpack_from("<I", mv, pos)
        pos += 4
        if key == "general.alignment" and vtype == 4:
            (alignment,) = struct.unpack_from("<I", mv, pos)
            general_alignment_seen = True
        pos = _skip_value(mv, pos, vtype)
    meta_raw = bytes(mv[24:pos])
    tensors: list[TensorInfo] = []
    for _ in range(tensor_count):
        name, pos = _read_string(mv, pos)
        (n_dims,) = struct.unpack_from("<I", mv, pos)
        pos += 4
        dims = list(struct.unpack_from(f"<{n_dims}Q", mv, pos)) if n_dims else []
        pos += 8 * n_dims
        ggml_type, offset = struct.unpack_from("<IQ", mv, pos)
        pos += 12
        numel = int(np.prod(dims)) if dims else 1
        tensors.append(TensorInfo(name=name, dims=dims, ggml_type=ggml_type, offset=offset, numel=numel, category=f16_category(name)))
    # Tensor infos end at pos; data starts at alignment-padded offset.
    data_offset = (pos + alignment - 1) // alignment * alignment
    if data_offset > len(mv):
        raise ValueError(f"{path}: data_offset {data_offset} beyond file size {len(mv)}")
    if not general_alignment_seen and alignment != 32:
        raise ValueError("unexpected alignment")
    return version, kv_count, meta_raw, tensors, data_offset, alignment


def _write_string(out: bytearray, s: str) -> None:
    b = s.encode("utf-8")
    out += struct.pack("<Q", len(b))
    out += b


def convert(input_path: Path, output_path: Path) -> dict:
    version, kv_count, meta_raw, tensors, data_offset, alignment = parse_gguf(input_path)
    src = input_path.read_bytes()
    out = bytearray()
    out += GGUF_MAGIC
    out += struct.pack("<IQQ", version, len(tensors), kv_count)
    meta_start = len(out)
    out += meta_raw
    assert len(out) == 24 + len(meta_raw)

    # Assign new data offsets in tensor-info order.
    data_chunks: list[tuple[TensorInfo, bytes, np.ndarray | None]] = []
    cur_offset = 0
    categories: dict[str, dict[str, float | int]] = {}
    for t in tensors:
        elem_size = 4 if t.ggml_type == GGML_TYPE_F32 else 2
        src_off = data_offset + t.offset
        src_len = t.numel * elem_size
        if src_off + src_len > len(src):
            raise ValueError(f"tensor {t.name} out of bounds")
        raw = src[src_off : src_off + src_len]
        arr = None
        if t.category is not None:
            if t.ggml_type != GGML_TYPE_F32:
                raise ValueError(f"{t.name}: expected F32 source, got type {t.ggml_type}")
            arr = np.frombuffer(raw, dtype="<f4")
            if not np.isfinite(arr).all():
                raise ValueError(f"{t.name}: non-finite values in source")
            max_abs = float(np.abs(arr).max()) if arr.size else 0.0
            if max_abs > 65504.0:
                raise ValueError(f"{t.name}: max abs {max_abs} overflows F16")
            f16 = arr.astype("<f2")
            if not np.isfinite(f16).all():
                raise ValueError(f"{t.name}: F16 conversion produced non-finite values")
            payload = f16.tobytes()
            new_type = GGML_TYPE_F16
            st = categories.setdefault(t.category, {"tensors": 0, "src_mib": 0.0, "dst_mib": 0.0, "max_abs": 0.0})
            st["tensors"] += 1
            st["src_mib"] += src_len / 1048576
            st["dst_mib"] += len(payload) / 1048576
            st["max_abs"] = max(st["max_abs"], max_abs)
        else:
            payload = raw
            new_type = t.ggml_type
        aligned_off = (cur_offset + alignment - 1) // alignment * alignment
        cur_offset = aligned_off + len(payload)
        t.offset = aligned_off
        t.ggml_type = new_type
        data_chunks.append((t, payload, arr))

    for t, _, _ in data_chunks:
        _write_string(out, t.name)
        out += struct.pack("<I", len(t.dims))
        for d in t.dims:
            out += struct.pack("<Q", d)
        out += struct.pack("<IQ", t.ggml_type, t.offset)

    new_data_offset = (len(out) + alignment - 1) // alignment * alignment
    out += b"\x00" * (new_data_offset - len(out))
    for t, payload, _ in data_chunks:
        target = new_data_offset + t.offset
        if len(out) < target:
            out += b"\x00" * (target - len(out))
        if len(out) != target:
            raise AssertionError(f"bad tensor placement for {t.name}")
        out += payload
    total_pad = (len(out) + alignment - 1) // alignment * alignment - len(out)
    out += b"\x00" * total_pad

    output_path.parent.mkdir(parents=True, exist_ok=True)
    tmp = output_path.with_suffix(output_path.suffix + ".tmp")
    tmp.write_bytes(out)
    tmp.replace(output_path)

    report = {
        "input": str(input_path),
        "input_bytes": input_path.stat().st_size,
        "input_sha256": sha256(input_path),
        "output": str(output_path),
        "output_bytes": output_path.stat().st_size,
        "output_sha256": sha256(output_path),
        "tensor_count": len(tensors),
        "f16_tensor_count": sum(1 for t in tensors if t.ggml_type == GGML_TYPE_F16),
        "data_offset": new_data_offset,
        "alignment": alignment,
        "categories": categories,
    }
    return report


def verify(input_path: Path, output_path: Path) -> None:
    iv, ikv, imeta, its, ido, ialign = parse_gguf(input_path)
    ov, okv, ometa, ots, odo, oalign = parse_gguf(output_path)
    if (iv, ikv, imeta, ialign) != (ov, okv, ometa, oalign):
        raise AssertionError("header/metadata/alignment mismatch")
    if len(its) != len(ots):
        raise AssertionError("tensor count mismatch")
    if len(output_path.read_bytes()) < odo:
        raise AssertionError("output truncated before data")
    src = input_path.read_bytes()
    dst = output_path.read_bytes()
    f16_count = 0
    f32_kept = 0
    worst_rel = 0.0
    for a, b in zip(its, ots):
        if a.name != b.name or a.dims != b.dims:
            raise AssertionError(f"tensor meta mismatch: {a.name} vs {b.name}")
        if b.category is not None:
            if b.ggml_type != GGML_TYPE_F16:
                raise AssertionError(f"{b.name}: expected F16 in output")
            f16_count += 1
            raw_src = src[ido + a.offset : ido + a.offset + a.numel * 4]
            raw_dst = dst[odo + b.offset : odo + b.offset + b.numel * 2]
            x = np.frombuffer(raw_src, dtype="<f4")
            y = np.frombuffer(raw_dst, dtype="<f2").astype(np.float32)
            diff = np.abs(x - y)
            denom = np.maximum(np.abs(x), 1e-6)
            rel = float((diff / denom).max()) if diff.size else 0.0
            worst_rel = max(worst_rel, rel)
            if not np.allclose(x, y, rtol=1e-3, atol=1e-3):
                raise AssertionError(f"{b.name}: F16 round-trip error too large (max abs {diff.max()})")
        else:
            if b.ggml_type != GGML_TYPE_F32:
                raise AssertionError(f"{b.name}: expected F32 passthrough, got type {b.ggml_type}")
            f32_kept += 1
            raw_src = src[ido + a.offset : ido + a.offset + a.numel * 4]
            raw_dst = dst[odo + b.offset : odo + b.offset + b.numel * 4]
            if raw_src != raw_dst:
                raise AssertionError(f"{b.name}: F32 tensor bytes changed")
        if (odo + b.offset) % oalign != 0:
            raise AssertionError(f"{b.name}: unaligned offset {b.offset}")
        if odo + b.offset + (b.numel * (2 if b.ggml_type == GGML_TYPE_F16 else 4)) > len(dst):
            raise AssertionError(f"{b.name}: data beyond EOF")
    print(f"verify OK: tensors={len(its)} f16={f16_count} f32={f32_kept} worst_rel={worst_rel:.3e} data_offset={odo}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--input", default=".cache/qwen3/qwen-tokenizer-12hz-F32.gguf", type=Path)
    parser.add_argument("--output", default=".cache/qwen3/qwen-tokenizer-12hz-F16.gguf", type=Path)
    parser.add_argument("--verify", action="store_true", help="verify output against source after writing")
    parser.add_argument("--report", type=Path, default=None, help="optional JSON report path")
    args = parser.parse_args()

    src = args.input.resolve()
    dst = args.output.resolve()
    report = convert(src, dst)
    print(json.dumps(report, ensure_ascii=False, indent=2))
    if args.verify:
        verify(src, dst)
    if args.report:
        args.report.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()