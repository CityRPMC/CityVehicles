#!/usr/bin/env python3
"""
Generates 10 GPU-animated VIP FX wraps (inspired by the Forza/GTA animated-garage concept):
- 10 smooth 12-frame 16x192 animated PNG sprite strips with `interpolate: true` (.png.mcmeta)
  stored ONCE in `assets/cityvehicles/textures/fx/<fx>.png` (zero texture bloat, 60 FPS client-side!).
- For every tintable vehicle (`15` custom cv_* + `23` civilian ar_* = 38 vehicles), reads its `body_tint.json`
  and emits lightweight `body_fx_<fx>.json` models + `items/<id>/body_fx_<fx>.json` item defs where ONLY
  paintable faces (those marked with `tintindex: 0`) use `#fx` — leaving wheels, rims, glass, headlights,
  taillights, grille, and interior 100% untouched.
"""

from __future__ import annotations

import json
import math
import struct
import zlib

FX_IDS = (
    "magma",
    "inferno",
    "frost",
    "gold",
    "sunset",
    "checkmate",
    "aurora",
    "sakura",
    "neon",
    "toxic",
    "kitty",
)

FRAME_SIZE = 16
FRAME_COUNT = 12


def _encode_png(w: int, h: int, pixels: bytearray) -> bytes:
    def chunk(ctype: bytes, payload: bytes) -> bytes:
        crc = zlib.crc32(ctype + payload) & 0xFFFFFFFF
        return struct.pack(">I", len(payload)) + ctype + payload + struct.pack(">I", crc)

    raw = bytearray()
    stride = w * 4
    for y in range(h):
        raw.append(0)
        raw.extend(pixels[y * stride : (y + 1) * stride])
    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + chunk(b"IEND", b"")


def _lerp(a: float, b: float, t: float) -> float:
    return a + (b - a) * t


def _clamp_u8(v: float) -> int:
    return max(0, min(255, int(round(v))))


def _mix(c1: tuple[int, int, int], c2: tuple[int, int, int], t: float) -> tuple[int, int, int]:
    t = max(0.0, min(1.0, t))
    return (
        _clamp_u8(_lerp(c1[0], c2[0], t)),
        _clamp_u8(_lerp(c1[1], c2[1], t)),
        _clamp_u8(_lerp(c1[2], c2[2], t)),
    )


def _fx_pixel(fx: str, x: int, y: int, f: int) -> tuple[int, int, int]:
    u = x / FRAME_SIZE
    v = y / FRAME_SIZE
    t = f / FRAME_COUNT
    tau = math.pi * 2.0

    if fx == "magma":
        n = 0.5 + 0.28 * math.sin((u * 2.0 + t) * tau + math.sin(v * tau * 2.0)) + 0.22 * math.cos((v * 2.0 - t) * tau + u * tau)
        if n > 0.72:
            return _mix((255, 118, 18), (255, 240, 110), (n - 0.72) / 0.28)
        if n > 0.45:
            return _mix((120, 22, 16), (255, 96, 12), (n - 0.45) / 0.27)
        return _mix((28, 10, 14), (105, 18, 14), n / 0.45)

    if fx == "inferno":
        wave = 0.5 + 0.35 * math.sin((u * 3.0 + v * 1.0 - t * 2.0) * tau) + 0.2 * math.sin((v * 2.0 + t) * tau)
        heat = max(0.0, min(1.0, (1.0 - v * 0.55) * 0.65 + wave * 0.45))
        if heat > 0.72:
            return _mix((255, 180, 35), (255, 250, 180), (heat - 0.72) / 0.28)
        if heat > 0.38:
            return _mix((200, 32, 18), (255, 145, 20), (heat - 0.38) / 0.34)
        return _mix((48, 8, 10), (190, 26, 16), heat / 0.38)

    if fx == "frost":
        s = 0.5 + 0.3 * math.sin((u + v + t) * tau) + 0.2 * math.cos((u * 2.0 - v * 2.0 - t) * tau)
        if s > 0.76:
            return _mix((135, 218, 255), (242, 252, 255), (s - 0.76) / 0.24)
        return _mix((42, 126, 205), (145, 224, 255), s / 0.76)

    if fx == "gold":
        shimmer = abs(math.sin((u + v * 0.6 - t) * math.pi))
        band = shimmer ** 3.0
        return _mix((188, 128, 18), (255, 240, 128), band)

    if fx == "sunset":
        p = (v * 0.85 + 0.15 * math.sin((u + t) * tau)) % 1.0
        if p < 0.33:
            return _mix((255, 102, 148), (255, 198, 74), p / 0.33)
        if p < 0.66:
            return _mix((255, 198, 74), (168, 62, 198), (p - 0.33) / 0.33)
        return _mix((168, 62, 198), (255, 102, 148), (p - 0.66) / 0.34)

    if fx == "checkmate":
        cx = int(math.floor((u * 4.0 + t * 4.0))) & 1
        cy = int(math.floor((v * 4.0))) & 1
        if (cx ^ cy) == 0:
            return (242, 244, 248)
        return (24, 26, 34)

    if fx == "aurora":
        w1 = 0.5 + 0.5 * math.sin((u * 1.5 + t) * tau + math.sin(v * tau) * 0.8)
        w2 = 0.5 + 0.5 * math.cos((v * 1.5 - t) * tau + u * tau)
        base = _mix((18, 220, 168), (68, 122, 255), w1)
        return _mix(base, (186, 86, 255), w2 * 0.55)

    if fx == "sakura":
        petal = 0.5 + 0.5 * math.sin((u * 2.0 - v * 2.0 + t) * tau)
        spark = 1.0 if ((x + f * 2) % 7 == 0 and (y + f) % 5 == 0) else 0.0
        base = _mix((232, 118, 164), (255, 206, 226), petal)
        return _mix(base, (255, 248, 252), spark * 0.7)

    if fx == "neon":
        grid = 1.0 if (x % 4 == 0 or y % 4 == 0) else 0.0
        pulse = 0.5 + 0.5 * math.sin((u + v + t) * tau)
        line = _mix((0, 238, 255), (255, 42, 208), pulse)
        return _mix((14, 16, 32), line, 0.25 + 0.75 * grid)

    if fx == "kitty":
        # Pastel bubblegum pink base with drifting pearl-white polka dots, cherry-red pixel bows & sparkles!
        sx = (x + f) % 16
        sy = (y + (f // 2)) % 16
        # Soft diagonal pastel pink shimmer
        wave = 0.5 + 0.5 * math.sin((u + v + t) * tau)
        base = _mix((255, 120, 186), (255, 178, 218), wave)
        # Crisp cherry-red mini-bow repeating pattern
        bx, by = (sx % 8), (sy % 8)
        if (by == 2 and bx in (1, 2, 4, 5)) or (by == 3 and bx in (1, 2, 3, 4, 5)) or (by == 4 and bx in (2, 4)):
            return (255, 86, 130) if (bx == 3 and by == 3) else (232, 28, 79)
        # Drifting pearl-white polka dots
        if (sx in (0, 1) and sy in (6, 7)) or (sx in (8, 9) and sy in (14, 15)):
            return (255, 248, 252)
        # Twinkling star sparkle
        if (x + f * 3) % 11 == 0 and (y + f * 2) % 9 == 0:
            return (255, 252, 224)
        return base

    # toxic
    b = 0.5 + 0.35 * math.sin((u * 2.0 + t) * tau) + 0.25 * math.cos((v * 3.0 - t * 2.0) * tau)
    return _mix((18, 52, 20), (146, 255, 42), max(0.0, min(1.0, b)))


def make_fx_strip_png(fx: str) -> bytes:
    h = FRAME_SIZE * FRAME_COUNT
    buf = bytearray(FRAME_SIZE * h * 4)
    for f in range(FRAME_COUNT):
        y_off = f * FRAME_SIZE
        for y in range(FRAME_SIZE):
            row = (y_off + y) * FRAME_SIZE * 4
            for x in range(FRAME_SIZE):
                r, g, b = _fx_pixel(fx, x, y, f)
                i = row + x * 4
                buf[i] = r
                buf[i + 1] = g
                buf[i + 2] = b
                buf[i + 3] = 255
    return _encode_png(FRAME_SIZE, h, buf)


def append_vip_fx(zip_entries: dict[str, bytes]) -> tuple[int, int]:
    """Adds 10 animated FX texture strips and emits body_fx_<fx> models for every tintable vehicle."""
    mcmeta_bytes = json.dumps({"animation": {"frametime": 2, "interpolate": True}}, separators=(",", ":")).encode("utf-8")
    for fx in FX_IDS:
        zip_entries[f"assets/cityvehicles/textures/item/fx/{fx}.png"] = make_fx_strip_png(fx)
        zip_entries[f"assets/cityvehicles/textures/item/fx/{fx}.png.mcmeta"] = mcmeta_bytes

    # Find every tintable vehicle body_tint.json across cityvehicles and arkham_rides
    tint_models = sorted(
        path for path in list(zip_entries.keys())
        if path.endswith("/body_tint.json") and "/models/item/" in path
    )

    emitted = 0
    for tint_model_path in tint_models:
        # e.g. assets/cityvehicles/models/item/cv_supercar/body_tint.json
        parts = tint_model_path.split("/")
        ns = parts[1]
        mid = parts[4]
        base_model = json.loads(zip_entries[tint_model_path])

        # Emit ONE shared geometry parent (body_fx_base.json) per vehicle instead of duplicating 10x!
        fx_base_model = json.loads(json.dumps(base_model))
        for elem in fx_base_model.get("elements", []):
            elem.pop("name", None)
            for fobj in elem.get("faces", {}).values():
                if "tintindex" in fobj:
                    del fobj["tintindex"]
                    fobj["texture"] = "#fx"
                    fobj["uv"] = [0.0, 0.0, 16.0, 16.0]
        fx_base_path = f"assets/{ns}/models/item/{mid}/body_fx_base.json"
        zip_entries[fx_base_path] = json.dumps(fx_base_model, separators=(",", ":")).encode("utf-8")

        for fx in FX_IDS:
            fx_model = {
                "parent": f"{ns}:item/{mid}/body_fx_base",
                "textures": {"fx": f"cityvehicles:item/fx/{fx}"},
            }
            fx_model_path = f"assets/{ns}/models/item/{mid}/body_fx_{fx}.json"
            fx_item_path = f"assets/{ns}/items/{mid}/body_fx_{fx}.json"
            zip_entries[fx_model_path] = json.dumps(fx_model, separators=(",", ":")).encode("utf-8")
            zip_entries[fx_item_path] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/body_fx_{fx}"}},
                separators=(",", ":"),
            ).encode("utf-8")
            emitted += 1

    return len(tint_models), emitted
