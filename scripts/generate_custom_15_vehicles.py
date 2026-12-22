#!/usr/bin/env python3
"""
Generates 15 brand-new multi-part vehicles matching the exact `cityvehicles` voxel/Blockbench art style:
- scale = 2.0, ItemDisplayTransform.NONE, model space centered at (8, 8, 8), -Z = front, +Z = rear
- 128x128 pixel-shaded PNG atlas with semi-transparent glass reflection streaks, bevels, seams, rims, lights
- Factory-painted body.json + RGB-tintable body_tint.json (tintindex: 0 ONLY on paintable body faces)
- 6-element octagonal spinning wheels (matching cv_patrol/wheel_fl.json)
- Tilted -22.5 deg steering wheel (matching cv_patrol/steering.json)
- Custom amber warning lightbar for tow & garbage trucks, spinning propeller for speedboat
- Dual 16x16 GUI + 32x32 3D key item models (minecraft:select)
"""

from __future__ import annotations

import json
import math
import struct
import zlib
from pathlib import Path
from typing import Callable

# ---------------------------------------------------------------------------
# Minimal PNG writer (RGBA, pure stdlib)
# ---------------------------------------------------------------------------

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


def _clamp(v: float) -> int:
    return max(0, min(255, int(round(v))))


def _shade(rgb: tuple[int, int, int], factor: float) -> tuple[int, int, int, int]:
    return (_clamp(rgb[0] * factor), _clamp(rgb[1] * factor), _clamp(rgb[2] * factor), 255)


def _fill_rect(buf: bytearray, size: int, x0: int, y0: int, x1: int, y1: int, rgba: tuple[int, int, int, int]) -> None:
    r, g, b, a = rgba
    for y in range(max(0, y0), min(size, y1)):
        row = y * size * 4
        for x in range(max(0, x0), min(size, x1)):
            i = row + x * 4
            buf[i] = r
            buf[i + 1] = g
            buf[i + 2] = b
            buf[i + 3] = a


# ---------------------------------------------------------------------------
# 128x128 Atlas Tile Layout (UV coordinates in 0..16 space, each tile = 2x2 UV = 16x16 px)
# ---------------------------------------------------------------------------
UV = {
    "paint":      [0.0, 0.0, 2.0, 2.0],   # Primary body panel (tintable!)
    "paint_dark": [2.0, 0.0, 4.0, 2.0],   # Shaded lower body / crease (tintable!)
    "paint_top":  [4.0, 0.0, 6.0, 2.0],   # Roof / hood with highlight (tintable!)
    "trim":       [6.0, 0.0, 8.0, 2.0],   # Dark charcoal bumper/sill/arch
    "glass":      [8.0, 0.0, 10.0, 2.0],  # Semi-transparent tinted windshield
    "tire":       [10.0, 0.0, 12.0, 2.0], # Deep rubber tread
    "rim":        [12.0, 0.0, 14.0, 2.0], # Alloy 5-spoke rim
    "chrome":     [14.0, 0.0, 16.0, 2.0], # Metallic chrome grille / exhaust
    "headlight":  [0.0, 2.0, 2.0, 4.0],   # Warm white headlight
    "taillight":  [2.0, 2.0, 4.0, 4.0],   # Crimson brake/tail light
    "amber":      [4.0, 2.0, 6.0, 4.0],   # Amber indicator / warning beacon
    "interior":   [6.0, 2.0, 8.0, 4.0],   # Dark leather seats & dashboard
    "secondary":  [8.0, 2.0, 10.0, 4.0],  # Accent stripe / cargo box / deck
    "bed":        [10.0, 2.0, 12.0, 4.0], # Corrugated bed / teak / steel
    "grille":     [12.0, 2.0, 14.0, 4.0], # Horizontal radiator grille slats
    "steer":      [14.0, 2.0, 16.0, 4.0], # Steering wheel ring tile
}
PAINT_TILES = {"paint", "paint_dark", "paint_top"}


def make_128_atlas(
    primary: tuple[int, int, int],
    secondary: tuple[int, int, int],
    bed_rgb: tuple[int, int, int] = (72, 76, 82),
    tint_neutral: bool = False,
) -> bytes:
    """Builds a pixel-shaded 128x128 atlas matching the Arkham/City aesthetic."""
    s = 128
    buf = bytearray(s * s * 4)

    # Neutral luminance base for tintable body_tint variant so minecraft:dye multiplies accurately
    p_base = (228, 228, 228) if tint_neutral else primary

    # (0,0) paint: subtle top highlight & bottom seam
    _fill_rect(buf, s, 0, 0, 16, 16, _shade(p_base, 1.0))
    _fill_rect(buf, s, 0, 0, 16, 2, _shade(p_base, 1.12))
    _fill_rect(buf, s, 0, 14, 16, 16, _shade(p_base, 0.88))
    _fill_rect(buf, s, 0, 0, 1, 16, _shade(p_base, 0.90))
    _fill_rect(buf, s, 15, 0, 16, 16, _shade(p_base, 0.90))

    # (16,0) paint_dark
    _fill_rect(buf, s, 16, 0, 32, 16, _shade(p_base, 0.82))
    _fill_rect(buf, s, 16, 13, 32, 16, _shade(p_base, 0.72))

    # (32,0) paint_top: glossy hood/roof center highlight
    _fill_rect(buf, s, 32, 0, 48, 16, _shade(p_base, 1.04))
    _fill_rect(buf, s, 35, 3, 45, 13, _shade(p_base, 1.12))
    _fill_rect(buf, s, 32, 0, 48, 1, _shade(p_base, 0.92))
    _fill_rect(buf, s, 32, 15, 48, 16, _shade(p_base, 0.92))

    # (48,0) trim: matte charcoal plastic/rubber
    _fill_rect(buf, s, 48, 0, 64, 16, (38, 41, 46, 255))
    _fill_rect(buf, s, 48, 0, 64, 2, (52, 56, 62, 255))
    _fill_rect(buf, s, 48, 14, 64, 16, (28, 30, 34, 255))

    # (64,0) glass: semi-transparent tinted glass with diagonal glare streak (great in F1 & F5!)
    _fill_rect(buf, s, 64, 0, 80, 16, (48, 74, 102, 128))
    for i in range(16):
        _fill_rect(buf, s, 64 + i, max(0, 14 - i), min(80, 67 + i), max(0, 16 - i), (185, 220, 245, 155))
        _fill_rect(buf, s, 64 + i, max(0, 9 - i), min(80, 65 + i), max(0, 11 - i), (150, 195, 230, 130))
    _fill_rect(buf, s, 64, 0, 80, 1, (26, 36, 48, 220))
    _fill_rect(buf, s, 64, 15, 80, 16, (26, 36, 48, 220))

    # (80,0) tire: dark tread ribs
    _fill_rect(buf, s, 80, 0, 96, 16, (26, 27, 30, 255))
    for y in range(0, 16, 4):
        _fill_rect(buf, s, 80, y, 96, y + 1, (44, 46, 50, 255))

    # (96,0) rim: tire sidewall + metallic 5-spoke alloy rim
    _fill_rect(buf, s, 96, 0, 112, 16, (28, 29, 32, 255))
    _fill_rect(buf, s, 99, 3, 109, 13, (175, 182, 192, 255))
    _fill_rect(buf, s, 100, 4, 108, 12, (62, 66, 74, 255))
    # Cross spokes + hub
    _fill_rect(buf, s, 103, 3, 105, 13, (205, 212, 222, 255))
    _fill_rect(buf, s, 99, 7, 109, 9, (205, 212, 222, 255))
    _fill_rect(buf, s, 102, 6, 106, 10, (140, 148, 158, 255))

    # (112,0) chrome
    _fill_rect(buf, s, 112, 0, 128, 16, (196, 204, 214, 255))
    _fill_rect(buf, s, 112, 2, 128, 6, (238, 242, 248, 255))
    _fill_rect(buf, s, 112, 12, 128, 16, (132, 140, 152, 255))

    # (0,16) headlight
    _fill_rect(buf, s, 0, 16, 16, 32, (255, 246, 204, 255))
    _fill_rect(buf, s, 2, 18, 14, 30, (255, 255, 242, 255))

    # (16,16) taillight
    _fill_rect(buf, s, 16, 16, 32, 32, (190, 22, 26, 255))
    _fill_rect(buf, s, 18, 19, 30, 29, (245, 58, 48, 255))

    # (32,16) amber
    _fill_rect(buf, s, 32, 16, 48, 32, (245, 165, 24, 255))
    _fill_rect(buf, s, 35, 19, 45, 29, (255, 214, 82, 255))

    # (48,16) interior: dark stitched leather
    _fill_rect(buf, s, 48, 16, 64, 32, (46, 42, 44, 255))
    _fill_rect(buf, s, 48, 22, 64, 24, (64, 58, 60, 255))

    # (64,16) secondary accent / cargo box / deck
    _fill_rect(buf, s, 64, 16, 80, 32, _shade(secondary, 1.0))
    _fill_rect(buf, s, 64, 16, 80, 2, _shade(secondary, 1.12))
    _fill_rect(buf, s, 64, 30, 80, 32, _shade(secondary, 0.85))
    _fill_rect(buf, s, 64, 16, 65, 32, _shade(secondary, 0.88))

    # (80,16) bed / corrugated steel / teak planks
    _fill_rect(buf, s, 80, 16, 96, 32, _shade(bed_rgb, 1.0))
    for x in range(80, 96, 4):
        _fill_rect(buf, s, x, 16, x + 1, 32, _shade(bed_rgb, 0.78))
        _fill_rect(buf, s, x + 2, 16, x + 3, 32, _shade(bed_rgb, 1.12))

    # (96,16) radiator grille slats
    _fill_rect(buf, s, 96, 16, 112, 32, (20, 22, 26, 255))
    for y in range(18, 32, 4):
        _fill_rect(buf, s, 97, y, 111, y + 2, (110, 118, 128, 255))

    # (112,16) steering wheel ring with transparent center
    for y in range(16, 32):
        for x in range(112, 128):
            dx = (x - 119.5) / 6.5
            dy = (y - 23.5) / 6.5
            dist = math.sqrt(dx * dx + dy * dy)
            is_spoke = (abs(dy) < 0.22 and dist < 0.9) or (dy > 0 and abs(dx) < 0.22 and dist < 0.9)
            if 0.68 <= dist <= 1.0 or dist <= 0.24 or is_spoke:
                i = (y * s + x) * 4
                c = 42 if dist > 0.68 else 115
                buf[i] = c
                buf[i + 1] = c + 2
                buf[i + 2] = c + 6
                buf[i + 3] = 255

    return _encode_png(s, s, buf)


def make_key_textures(primary: tuple[int, int, int]) -> tuple[bytes, bytes]:
    """Creates matching 16x16 GUI pixel key and 32x32 3D key textures."""
    def draw_key(sz: int) -> bytes:
        buf = bytearray(sz * sz * 4)
        sc = sz / 16.0
        def r(x0, y0, x1, y1, rgba):
            _fill_rect(buf, sz, int(x0 * sc), int(y0 * sc), int(x1 * sc), int(y1 * sc), rgba)
        # Key fob head colored with vehicle primary
        r(2, 5, 8, 11, _shade(primary, 0.85))
        r(3, 6, 7, 10, _shade(primary, 1.10))
        r(4, 7, 5, 9, (22, 24, 28, 255)) # keyring hole
        r(6, 7, 7, 8, (225, 232, 240, 255)) # button highlight
        # Metallic shaft + teeth
        r(8, 7, 14, 9, (186, 194, 204, 255))
        r(8, 7, 14, 8, (228, 234, 242, 255))
        r(11, 9, 12, 11, (162, 170, 182, 255))
        r(13, 9, 14, 12, (162, 170, 182, 255))
        return _encode_png(sz, sz, buf)
    return draw_key(16), draw_key(32)


# ---------------------------------------------------------------------------
# Cube / Part Builders
# ---------------------------------------------------------------------------

def _clamp_mc(v: float) -> float:
    return round(max(-15.95, min(31.95, v)), 3)


def box(
    x0: float, y0: float, z0: float,
    x1: float, y1: float, z1: float,
    tile: str = "paint",
    tint: bool = False,
    face_tiles: dict[str, str] | None = None,
    rot: dict | None = None,
) -> dict:
    """Creates a clean Minecraft model element strictly clamped to [-15.95, 31.95]."""
    faces = {}
    for face in ("north", "south", "east", "west", "up", "down"):
        t = (face_tiles or {}).get(face, tile)
        fobj: dict = {"texture": "#0", "uv": UV[t]}
        if tint and t in PAINT_TILES:
            fobj["tintindex"] = 0
        faces[face] = fobj
    elem: dict = {
        "from": [_clamp_mc(x0), _clamp_mc(y0), _clamp_mc(z0)],
        "to": [_clamp_mc(x1), _clamp_mc(y1), _clamp_mc(z1)],
        "faces": faces,
    }
    if rot:
        elem["rotation"] = rot
    return elem


def make_wheel_json(tex_ref: str, radius: float = 3.5, width: float = 3.0) -> dict:
    """Exact 6-element octagonal wheel matching cv_patrol/wheel_fl.json."""
    hw = width / 2.0
    t_off = radius * 0.4142  # tan(22.5 deg) for regular octagon
    face_map = {"north": "tire", "south": "tire", "up": "tire", "down": "tire", "east": "rim", "west": "rim"}
    elems = [
        box(8 - hw, 8 - radius, 8 - t_off, 8 + hw, 8 + radius, 8 + t_off, face_tiles=face_map),
        box(8 - hw, 8 - t_off, 8 - radius, 8 + hw, 8 + t_off, 8 + radius, face_tiles=face_map),
        box(8 - hw, 8 - radius, 8 - t_off, 8 + hw, 8 + radius, 8 + t_off, face_tiles=face_map,
            rot={"angle": 45, "axis": "x", "origin": [8.0, 8.0, 8.0], "rescale": False}),
        box(8 - hw, 8 - t_off, 8 - radius, 8 + hw, 8 + t_off, 8 + radius, face_tiles=face_map,
            rot={"angle": 45, "axis": "x", "origin": [8.0, 8.0, 8.0], "rescale": False}),
        # Slightly raised tire tread hubcap accent
        box(8 - hw - 0.15, 8 - radius * 0.52, 8 - radius * 0.52, 8 + hw + 0.15, 8 + radius * 0.52, 8 + radius * 0.52,
            tile="rim"),
        box(8 - hw - 0.2, 8 - radius * 0.22, 8 - radius * 0.22, 8 + hw + 0.2, 8 + radius * 0.22, 8 + radius * 0.22,
            tile="chrome"),
    ]
    return {"textures": {"0": tex_ref, "particle": tex_ref}, "elements": elems}


def make_steering_json(tex_ref: str) -> dict:
    return {
        "textures": {"0": tex_ref, "particle": tex_ref},
        "elements": [{
            "from": [5.75, 5.75, 8.0],
            "to": [10.25, 10.25, 8.0],
            "rotation": {"angle": -22.5, "axis": "x", "origin": [8.0, 8.0, 8.0], "rescale": False},
            "faces": {
                "north": {"texture": "#0", "uv": UV["steer"]},
                "south": {"texture": "#0", "uv": UV["steer"]},
            },
        }],
    }


def make_propeller_json(tex_ref: str) -> dict:
    return {
        "textures": {"0": tex_ref, "particle": tex_ref},
        "elements": [
            box(7.3, 4.6, 7.75, 8.7, 11.4, 8.25, tile="chrome"),
            box(4.6, 7.3, 7.75, 11.4, 8.7, 8.25, tile="chrome"),
            box(7.2, 7.2, 7.2, 8.8, 8.8, 8.8, tile="trim"),
        ],
    }


def make_beacon_json(tex_ref: str) -> dict:
    return {
        "textures": {"0": tex_ref, "particle": tex_ref},
        "elements": [
            box(3.0, 7.4, 7.0, 13.0, 8.2, 9.0, tile="trim"),
            box(3.4, 8.2, 7.2, 7.2, 9.3, 8.8, tile="amber"),
            box(8.8, 8.2, 7.2, 12.6, 9.3, 8.8, tile="amber"),
        ],
    }


def make_key_models(ns: str, mid: str) -> tuple[dict, dict, dict]:
    item_json = {
        "model": {
            "type": "minecraft:select",
            "property": "minecraft:display_context",
            "cases": [{"when": "gui", "model": {"type": "minecraft:model", "model": f"{ns}:item/pixel/{mid}_key"}}],
            "fallback": {"type": "minecraft:model", "model": f"{ns}:item/{mid}_key"},
        }
    }
    gui_model = {"parent": "minecraft:item/generated", "textures": {"layer0": f"{ns}:item/pixel/{mid}_key"}}
    world_model = {"parent": "minecraft:item/generated", "textures": {"layer0": f"{ns}:item/{mid}_key"}}
    return item_json, gui_model, world_model


# ---------------------------------------------------------------------------
# Common Car Chassis Helpers (clean Arkham/City proportions)
# ---------------------------------------------------------------------------

def add_lights_and_mirrors(elems: list[dict], hw: float, nose_z: float, tail_z: float, body_y: float, belt_y: float, tint: bool, front_windshield_z: float, headlight_h: float = 1.6) -> None:
    # Front bumper, grille, headlights
    elems.append(box(8 - hw - 0.3, body_y - 0.5, nose_z - 0.9, 8 + hw + 0.3, body_y + 1.4, nose_z + 0.5, tile="trim"))
    elems.append(box(8 - hw * 0.45, body_y + 0.6, nose_z - 0.35, 8 + hw * 0.45, body_y + 2.8, nose_z + 0.3, tile="grille"))
    elems.append(box(8 - hw + 0.4, body_y + 1.8, nose_z - 0.4, 8 - hw + 2.8, body_y + 1.8 + headlight_h, nose_z + 0.3, tile="headlight"))
    elems.append(box(8 + hw - 2.8, body_y + 1.8, nose_z - 0.4, 8 + hw - 0.4, body_y + 1.8 + headlight_h, nose_z + 0.3, tile="headlight"))
    # Rear bumper, taillights, exhausts
    elems.append(box(8 - hw - 0.3, body_y - 0.5, tail_z - 0.5, 8 + hw + 0.3, body_y + 1.4, tail_z + 0.9, tile="trim"))
    elems.append(box(8 - hw + 0.4, body_y + 2.0, tail_z - 0.2, 8 - hw + 3.0, body_y + 3.4, tail_z + 0.4, tile="taillight"))
    elems.append(box(8 + hw - 3.0, body_y + 2.0, tail_z - 0.2, 8 + hw - 0.4, body_y + 3.4, tail_z + 0.4, tile="taillight"))
    elems.append(box(8 - hw + 1.2, body_y - 0.4, tail_z + 0.2, 8 - hw + 2.4, body_y + 0.6, tail_z + 1.3, tile="chrome"))
    elems.append(box(8 + hw - 2.4, body_y - 0.4, tail_z + 0.2, 8 + hw - 1.2, body_y + 0.6, tail_z + 1.3, tile="chrome"))
    # Side mirrors
    elems.append(box(8 - hw - 1.5, belt_y + 0.3, front_windshield_z + 0.5, 8 - hw + 0.1, belt_y + 1.5, front_windshield_z + 1.7, tile="paint_dark", tint=tint))
    elems.append(box(8 + hw - 0.1, belt_y + 0.3, front_windshield_z + 0.5, 8 + hw + 1.5, belt_y + 1.5, front_windshield_z + 1.7, tile="paint_dark", tint=tint))


def build_standard_car_body(
    hw: float, nose_z: float, tail_z: float, floor_y: float, belt_y: float, roof_y: float,
    cab_front_z: float, cab_rear_z: float, tint: bool,
    extra_fn: Callable[[list[dict], bool], None] | None = None,
    open_roof: bool = False,
) -> list[dict]:
    """Sculpted Arkham/City multi-part car body with sloped windshield, interior seats, pillars, & trim."""
    elems: list[dict] = []
    # Undercarriage / side sills
    elems.append(box(8 - hw, floor_y - 0.4, nose_z + 0.4, 8 + hw, floor_y + 1.0, tail_z - 0.4, tile="trim"))
    # Hood section
    elems.append(box(8 - hw, floor_y + 0.6, nose_z, 8 + hw, belt_y, cab_front_z, tile="paint", tint=tint,
                     face_tiles={"up": "paint_top"}))
    # Rear deck / trunk section
    elems.append(box(8 - hw, floor_y + 0.6, cab_rear_z, 8 + hw, belt_y + 0.3, tail_z, tile="paint", tint=tint,
                     face_tiles={"up": "paint_top"}))
    # Lower side doors
    elems.append(box(8 - hw, floor_y + 0.6, cab_front_z, 8 - hw + 1.0, belt_y, cab_rear_z, tile="paint", tint=tint))
    elems.append(box(8 + hw - 1.0, floor_y + 0.6, cab_front_z, 8 + hw, belt_y, cab_rear_z, tile="paint", tint=tint))
    # Fender lip flares
    for z_pos in (nose_z + 5.5, tail_z - 5.5):
        elems.append(box(8 - hw - 0.45, floor_y + 1.4, z_pos - 3.6, 8 - hw + 0.1, belt_y - 0.3, z_pos + 3.6, tile="paint_dark", tint=tint))
        elems.append(box(8 + hw - 0.1, floor_y + 1.4, z_pos - 3.6, 8 + hw + 0.45, belt_y - 0.3, z_pos + 3.6, tile="paint_dark", tint=tint))
    # Interior dashboard + seats
    elems.append(box(8 - hw + 1.0, floor_y + 1.0, cab_front_z - 0.4, 8 + hw - 1.0, belt_y - 0.1, cab_front_z + 2.4, tile="interior"))
    elems.append(box(8 - hw + 1.4, floor_y + 1.0, cab_front_z + 4.8, 8 - 0.8, belt_y + 0.8, cab_front_z + 6.4, tile="interior"))
    elems.append(box(8 + 0.8, floor_y + 1.0, cab_front_z + 4.8, 8 + hw - 1.4, belt_y + 0.8, cab_front_z + 6.4, tile="interior"))
    # Windshield (transparent tinted glass!)
    elems.append(box(8 - hw + 0.6, belt_y - 0.2, cab_front_z + 0.8, 8 + hw - 0.6, roof_y - 0.2, cab_front_z + 1.5, tile="glass"))
    # A-pillars & C-pillars
    elems.append(box(8 - hw + 0.1, belt_y, cab_front_z + 0.2, 8 - hw + 0.9, roof_y, cab_front_z + 1.5, tile="paint_dark", tint=tint))
    elems.append(box(8 + hw - 0.9, belt_y, cab_front_z + 0.2, 8 + hw - 0.1, roof_y, cab_front_z + 1.5, tile="paint_dark", tint=tint))
    if not open_roof:
        # Rear glass + C-pillars + roof panel
        elems.append(box(8 - hw + 0.6, belt_y, cab_rear_z - 1.4, 8 + hw - 0.6, roof_y - 0.2, cab_rear_z - 0.6, tile="glass"))
        elems.append(box(8 - hw + 0.1, belt_y, cab_rear_z - 1.6, 8 - hw + 1.1, roof_y, cab_rear_z - 0.2, tile="paint_dark", tint=tint))
        elems.append(box(8 + hw - 1.1, belt_y, cab_rear_z - 1.6, 8 + hw - 0.1, roof_y, cab_rear_z - 0.2, tile="paint_dark", tint=tint))
        # Side windows (transparent glass)
        elems.append(box(8 - hw + 0.35, belt_y, cab_front_z + 1.5, 8 - hw + 0.65, roof_y - 0.4, cab_rear_z - 1.6, tile="glass"))
        elems.append(box(8 + hw - 0.65, belt_y, cab_front_z + 1.5, 8 + hw - 0.35, roof_y - 0.4, cab_rear_z - 1.6, tile="glass"))
        # Roof
        elems.append(box(8 - hw + 0.2, roof_y - 0.6, cab_front_z + 0.5, 8 + hw - 0.2, roof_y + 0.4, cab_rear_z - 0.4, tile="paint_top", tint=tint))

    add_lights_and_mirrors(elems, hw, nose_z, tail_z, floor_y + 1.0, belt_y, tint, cab_front_z)
    if extra_fn:
        extra_fn(elems, tint)
    return elems


# ---------------------------------------------------------------------------
# 15 Distinct Vehicle Blueprints
# ---------------------------------------------------------------------------

def _supercar_extra(e: list[dict], tint: bool) -> None:
    # Low carbon splitter, side intakes, rear diffuser, tall GT wing
    e.append(box(1.2, 8.8, -11.4, 14.8, 9.5, -9.2, tile="trim"))
    e.append(box(1.6, 10.6, 6.0, 2.5, 13.6, 12.0, tile="trim"))
    e.append(box(13.5, 10.6, 6.0, 14.4, 13.6, 12.0, tile="trim"))
    e.append(box(4.0, 14.0, 20.5, 5.0, 17.8, 22.0, tile="trim"))
    e.append(box(11.0, 14.0, 20.5, 12.0, 17.8, 22.0, tile="trim"))
    e.append(box(1.4, 17.6, 19.6, 14.6, 18.4, 23.0, tile="secondary"))
    e.append(box(3.5, 14.4, 11.2, 12.5, 15.0, 18.8, tile="grille"))


def _muscle_extra(e: list[dict], tint: bool) -> None:
    # Raised hood blower scoop + twin racing stripes + ducktail spoiler
    e.append(box(5.8, 15.6, -7.8, 10.2, 17.6, -2.0, tile="chrome"))
    e.append(box(6.2, 16.0, -8.3, 9.8, 17.2, -7.5, tile="grille"))
    e.append(box(6.2, 15.7, -10.8, 7.6, 15.9, -1.0, tile="secondary"))
    e.append(box(8.4, 15.7, -10.8, 9.8, 15.9, -1.0, tile="secondary"))
    e.append(box(1.8, 16.0, 23.0, 14.2, 17.6, 24.6, tile="trim"))


def _coupe_extra(e: list[dict], tint: bool) -> None:
    # JDM front lip, hood vents, mid-height rear wing
    e.append(box(1.5, 8.9, -11.0, 14.5, 9.6, -9.2, tile="secondary"))
    e.append(box(4.0, 15.4, -6.5, 6.2, 15.8, -3.5, tile="grille"))
    e.append(box(9.8, 15.4, -6.5, 12.0, 15.8, -3.5, tile="grille"))
    e.append(box(3.8, 15.2, 21.0, 4.8, 18.2, 22.4, tile="paint_dark", tint=tint))
    e.append(box(11.2, 15.2, 21.0, 12.2, 18.2, 22.4, tile="paint_dark", tint=tint))
    e.append(box(1.8, 18.0, 20.4, 14.2, 18.8, 23.0, tile="paint_top", tint=tint))


def _suv_extra(e: list[dict], tint: bool) -> None:
    # Roof rack rails + rear-mounted spare tire + skid plates
    e.append(box(2.2, 26.2, 1.0, 3.0, 27.1, 20.5, tile="chrome"))
    e.append(box(13.0, 26.2, 1.0, 13.8, 27.1, 20.5, tile="chrome"))
    e.append(box(2.2, 26.6, 5.0, 13.8, 27.0, 5.8, tile="trim"))
    e.append(box(2.2, 26.6, 16.0, 13.8, 27.0, 16.8, tile="trim"))
    e.append(box(5.0, 13.0, 23.5, 11.0, 19.0, 25.4, tile="tire"))
    e.append(box(6.2, 14.2, 25.2, 9.8, 17.8, 25.8, tile="rim"))


def _pickup_body(tint: bool) -> list[dict]:
    e = build_standard_car_body(6.6, -10.5, 25.5, 9.8, 17.0, 25.0, -1.5, 9.5, tint)
    # Hollow open cargo bed with corrugated floor & raised side walls + tailgate
    e = [el for el in e if not (el["from"][2] == 9.5 and el["to"][2] == 25.5 and el["to"][1] > 16.0)]
    e.append(box(1.6, 11.2, 9.5, 14.4, 12.2, 25.5, tile="bed"))
    e.append(box(1.4, 11.2, 9.5, 2.6, 17.4, 25.5, tile="paint", tint=tint))
    e.append(box(13.4, 11.2, 9.5, 14.6, 17.4, 25.5, tile="paint", tint=tint))
    e.append(box(1.4, 11.2, 24.4, 14.6, 17.4, 25.6, tile="paint_dark", tint=tint))
    # Bed rollbar
    e.append(box(2.4, 17.4, 9.8, 3.3, 24.4, 10.7, tile="chrome"))
    e.append(box(12.7, 17.4, 9.8, 13.6, 24.4, 10.7, tile="chrome"))
    e.append(box(2.4, 23.6, 9.8, 13.6, 24.5, 10.7, tile="chrome"))
    return e


def _van_body(tint: bool) -> list[dict]:
    e = build_standard_car_body(6.5, -10.5, 25.0, 9.5, 16.5, 26.8, -4.5, 24.6, tint)
    # Solid high-roof cargo panels on sides behind driver
    e.append(box(1.5, 16.4, 3.0, 2.4, 26.4, 24.6, tile="paint", tint=tint))
    e.append(box(13.6, 16.4, 3.0, 14.5, 26.4, 24.6, tile="paint", tint=tint))
    e.append(box(1.5, 16.4, 23.8, 14.5, 26.6, 25.0, tile="paint_dark", tint=tint))
    e.append(box(2.0, 18.2, 4.0, 2.5, 21.0, 23.0, tile="secondary"))
    e.append(box(13.5, 18.2, 4.0, 14.0, 21.0, 23.0, tile="secondary"))
    return e


def _tow_truck_body(tint: bool) -> list[dict]:
    e = build_standard_car_body(6.6, -10.5, 27.5, 10.0, 17.4, 25.6, -1.5, 7.5, tint)
    # Replace rear deck with flatbed recovery deck + winch + boom crane
    e = [el for el in e if not (el["from"][2] == 7.5 and el["to"][2] == 27.5 and el["to"][1] > 16.0)]
    e.append(box(1.2, 11.4, 7.5, 14.8, 12.6, 28.0, tile="bed"))
    e.append(box(1.0, 12.6, 7.5, 1.8, 14.2, 28.0, tile="secondary"))
    e.append(box(14.2, 12.6, 7.5, 15.0, 14.2, 28.0, tile="secondary"))
    e.append(box(2.0, 12.6, 7.6, 14.0, 22.8, 8.8, tile="trim"))
    e.append(box(6.4, 13.0, 9.0, 9.6, 16.5, 11.6, tile="chrome")) # winch drum
    e.append(box(7.2, 14.0, 10.0, 8.8, 16.0, 24.5, tile="secondary",
                 rot={"angle": 18, "axis": "x", "origin": [8.0, 14.5, 10.5], "rescale": False}))
    return e


def _box_truck_body(tint: bool) -> list[dict]:
    e = build_standard_car_body(6.6, -12.0, 28.0, 10.2, 17.6, 25.4, -8.5, 2.0, tint)
    # Large commercial white/secondary cargo box
    e = [el for el in e if not (el["from"][2] == 2.0 and el["to"][2] == 28.0 and el["to"][1] > 16.0)]
    e.append(box(0.4, 12.0, 2.2, 15.6, 30.8, 28.8, tile="secondary"))
    e.append(box(0.4, 12.0, 2.2, 15.6, 13.2, 28.8, tile="trim"))
    e.append(box(0.4, 29.8, 2.2, 15.6, 31.2, 28.8, tile="chrome"))
    e.append(box(1.4, 13.5, 28.5, 14.6, 28.8, 29.1, tile="bed")) # roll-up door
    return e


def _limo_body(tint: bool) -> list[dict]:
    # Stretched 6-seat luxury limousine
    e = build_standard_car_body(6.3, -15.5, 31.0, 9.2, 15.8, 23.0, -7.5, 22.0, tint)
    # Center B-pillar divider + privacy glass tint band
    e.append(box(1.7, 15.6, 4.0, 2.6, 22.8, 5.4, tile="paint_dark", tint=tint))
    e.append(box(13.4, 15.6, 4.0, 14.3, 22.8, 5.4, tile="paint_dark", tint=tint))
    e.append(box(2.2, 10.2, 12.0, 6.6, 15.0, 13.6, tile="interior"))
    e.append(box(9.4, 10.2, 12.0, 13.8, 15.0, 13.6, tile="interior"))
    e.append(box(1.5, 10.4, -15.4, 14.5, 10.9, 30.8, tile="chrome")) # chrome side belt trim
    return e


def _sportbike_body(tint: bool) -> list[dict]:
    e: list[dict] = []
    # Main engine cradle & sleek aero fairing
    e.append(box(6.0, 10.0, -4.5, 10.0, 15.6, 11.5, tile="trim"))
    e.append(box(5.6, 13.0, -8.5, 10.4, 18.8, -1.5, tile="paint", tint=tint, face_tiles={"up": "paint_top"}))
    e.append(box(5.8, 15.6, -1.5, 10.2, 19.2, 5.5, tile="paint_top", tint=tint)) # fuel tank
    e.append(box(6.4, 18.8, -9.2, 9.6, 22.0, -4.8, tile="glass")) # windscreen
    e.append(box(6.4, 15.2, 5.5, 9.6, 16.8, 14.5, tile="interior")) # stepped saddle
    e.append(box(6.0, 15.6, 13.5, 10.0, 18.2, 19.2, tile="paint", tint=tint)) # tail cowl
    e.append(box(6.5, 15.2, -9.0, 9.5, 17.0, -8.2, tile="headlight"))
    e.append(box(6.6, 16.6, 18.8, 9.4, 18.0, 19.6, tile="taillight"))
    e.append(box(10.0, 10.5, 6.0, 11.2, 12.2, 16.5, tile="chrome")) # exhaust can
    e.append(box(4.8, 10.5, 6.0, 6.0, 12.2, 16.5, tile="chrome"))
    # Front forks
    e.append(box(6.2, 7.0, -10.5, 7.0, 18.0, -9.4, tile="chrome"))
    e.append(box(9.0, 7.0, -10.5, 9.8, 18.0, -9.4, tile="chrome"))
    return e


def _garbage_truck_body(tint: bool) -> list[dict]:
    e = build_standard_car_body(6.8, -11.5, 29.0, 10.2, 18.0, 26.8, -8.0, 2.0, tint)
    # Massive rear compactor body + tapered hopper + safety stripes
    e = [el for el in e if not (el["from"][2] == 2.0 and el["to"][2] == 29.0 and el["to"][1] > 16.0)]
    e.append(box(0.6, 12.2, 2.2, 15.4, 30.0, 23.0, tile="paint", tint=tint, face_tiles={"up": "paint_top"}))
    e.append(box(0.6, 12.2, 2.2, 15.4, 14.0, 23.0, tile="secondary"))
    e.append(box(0.8, 11.8, 23.0, 15.2, 26.8, 30.2, tile="trim")) # compactor hopper
    e.append(box(1.4, 14.0, 29.6, 14.6, 22.8, 30.6, tile="amber")) # hazard chevron bar
    e.append(box(1.6, 13.0, 23.5, 14.4, 14.2, 31.0, tile="chrome")) # rear grab bar
    return e


def _dump_truck_body(tint: bool) -> list[dict]:
    e = build_standard_car_body(6.8, -11.5, 28.0, 10.4, 18.2, 26.6, -8.0, 2.5, tint)
    # Heavy open dump bed with reinforced vertical ribs & cab shield
    e = [el for el in e if not (el["from"][2] == 2.5 and el["to"][2] == 28.0 and el["to"][1] > 16.0)]
    e.append(box(0.6, 12.4, 3.0, 15.4, 13.8, 29.2, tile="bed"))
    e.append(box(0.6, 13.8, 3.0, 2.0, 25.0, 29.2, tile="paint", tint=tint))
    e.append(box(14.0, 13.8, 3.0, 15.4, 25.0, 29.2, tile="paint", tint=tint))
    e.append(box(0.6, 13.8, 3.0, 15.4, 25.0, 4.4, tile="paint_dark", tint=tint))
    e.append(box(0.6, 24.4, -1.0, 15.4, 25.6, 4.4, tile="trim")) # cab protector visor
    e.append(box(0.6, 13.8, 27.8, 15.4, 24.6, 29.4, tile="secondary")) # tailgate
    for z_rib in (7.5, 13.5, 19.5, 25.0):
        e.append(box(0.1, 13.8, z_rib, 0.7, 24.8, z_rib + 1.2, tile="trim"))
        e.append(box(15.3, 13.8, z_rib, 15.9, 24.8, z_rib + 1.2, tile="trim"))
    return e


def _speedboat_body(tint: bool) -> list[dict]:
    e: list[dict] = []
    # Sleek tapered V-hull + teak cockpit floor + wrap windshield + dual outboard trim
    e.append(box(2.0, 6.5, -6.0, 14.0, 12.4, 24.0, tile="paint", tint=tint, face_tiles={"down": "trim"}))
    e.append(box(3.2, 7.2, -13.0, 12.8, 12.2, -6.0, tile="paint", tint=tint, face_tiles={"up": "paint_top"}))
    e.append(box(5.0, 8.2, -16.8, 11.0, 12.0, -13.0, tile="paint_top", tint=tint))
    e.append(box(3.0, 10.6, -2.0, 13.0, 11.6, 21.0, tile="bed")) # teak cockpit deck
    e.append(box(2.0, 12.2, -5.0, 14.0, 13.0, -1.5, tile="paint_top", tint=tint))
    e.append(box(2.6, 12.4, -2.5, 13.4, 17.0, -1.5, tile="glass")) # wrap windshield
    e.append(box(2.0, 12.2, -2.0, 3.0, 15.2, 22.0, tile="secondary")) # port gunwale
    e.append(box(13.0, 12.2, -2.0, 14.0, 15.2, 22.0, tile="secondary")) # starboard gunwale
    e.append(box(2.6, 11.6, 16.5, 13.4, 14.8, 22.2, tile="interior")) # rear lounge bench
    e.append(box(3.2, 11.6, 3.5, 6.8, 14.8, 5.5, tile="interior")) # helm seat
    e.append(box(9.2, 11.6, 3.5, 12.8, 14.8, 5.5, tile="interior")) # passenger seat
    e.append(box(5.8, 10.0, 23.8, 10.2, 15.2, 26.8, tile="trim")) # stern engine housing
    e.append(box(3.0, 12.8, 22.5, 5.5, 13.6, 24.0, tile="taillight"))
    e.append(box(10.5, 12.8, 22.5, 13.0, 13.6, 24.0, tile="taillight"))
    return e


# Master registry of the 15 brand-new vehicles
CUSTOM_15 = [
    {
        "id": "cv_supercar", "name": "Apex GT Supercar", "cat": "car", "price": 185000.0,
        "speed": 160.0, "accel": 94.0, "tank": 65.0, "usage": 3.4, "trunk": 9,
        "primary": (210, 36, 42), "secondary": (28, 32, 38), "bed": (40, 42, 48),
        "hb": (4.4, 1.85, 2.25), "wheel_r": 3.2, "wheel_w": 3.2,
        "wheels": {"wheel_fl": (-15.0, 6.4, -14.0), "wheel_fr": (15.0, 6.4, -14.0), "wheel_rl": (-15.5, 6.4, 24.0), "wheel_rr": (15.5, 6.4, 24.0)},
        "steering": (-5.0, 17.5, -2.0), "seats": [(-5.0, 12.0, 4.0), (5.0, 12.0, 4.0)],
        "body": lambda t: build_standard_car_body(6.6, -10.5, 24.5, 9.2, 14.6, 20.6, -2.0, 13.5, t, _supercar_extra),
    },
    {
        "id": "cv_muscle", "name": "V8 Muscle Fastback", "cat": "car", "price": 62000.0,
        "speed": 136.0, "accel": 86.0, "tank": 72.0, "usage": 3.6, "trunk": 18,
        "primary": (225, 118, 22), "secondary": (24, 26, 30), "bed": (44, 46, 52),
        "hb": (4.5, 2.0, 2.25), "wheel_r": 3.4, "wheel_w": 3.0,
        "wheels": {"wheel_fl": (-15.0, 6.8, -14.0), "wheel_fr": (15.0, 6.8, -14.0), "wheel_rl": (-15.2, 6.8, 24.0), "wheel_rr": (15.2, 6.8, 24.0)},
        "steering": (-5.2, 18.0, -3.5), "seats": [(-5.2, 12.5, 4.0), (5.2, 12.5, 4.0)],
        "body": lambda t: build_standard_car_body(6.4, -11.0, 24.5, 9.2, 15.6, 22.6, -1.5, 14.0, t, _muscle_extra),
    },
    {
        "id": "cv_sport_coupe", "name": "Turbo Drift Coupe", "cat": "car", "price": 78000.0,
        "speed": 142.0, "accel": 88.0, "tank": 64.0, "usage": 2.9, "trunk": 18,
        "primary": (34, 132, 226), "secondary": (32, 36, 44), "bed": (48, 50, 56),
        "hb": (4.4, 1.95, 2.2), "wheel_r": 3.3, "wheel_w": 2.9,
        "wheels": {"wheel_fl": (-14.8, 6.6, -13.5), "wheel_fr": (14.8, 6.6, -13.5), "wheel_rl": (-14.8, 6.6, 23.5), "wheel_rr": (14.8, 6.6, 23.5)},
        "steering": (-5.2, 18.0, -3.0), "seats": [(-5.2, 12.5, 4.0), (5.2, 12.5, 4.0)],
        "body": lambda t: build_standard_car_body(6.3, -10.5, 24.0, 9.2, 15.2, 22.2, -1.5, 13.5, t, _coupe_extra),
    },
    {
        "id": "cv_sedan", "name": "City Touring Sedan", "cat": "car", "price": 24000.0,
        "speed": 104.0, "accel": 68.0, "tank": 60.0, "usage": 2.0, "trunk": 27,
        "primary": (162, 174, 186), "secondary": (52, 58, 66), "bed": (54, 58, 64),
        "hb": (4.5, 2.1, 2.15), "wheel_r": 3.2, "wheel_w": 2.7,
        "wheels": {"wheel_fl": (-14.4, 6.4, -14.0), "wheel_fr": (14.4, 6.4, -14.0), "wheel_rl": (-14.4, 6.4, 24.0), "wheel_rr": (14.4, 6.4, 24.0)},
        "steering": (-5.0, 18.5, -5.0), "seats": [(-5.0, 12.5, 2.5), (5.0, 12.5, 2.5), (-5.0, 12.5, 15.0), (5.0, 12.5, 15.0)],
        "body": lambda t: build_standard_car_body(6.2, -10.5, 24.5, 9.4, 15.6, 23.6, -2.5, 16.5, t),
    },
    {
        "id": "cv_hatchback", "name": "Compact Hatchback", "cat": "car", "price": 14000.0,
        "speed": 92.0, "accel": 72.0, "tank": 48.0, "usage": 1.6, "trunk": 18,
        "primary": (78, 178, 92), "secondary": (46, 52, 56), "bed": (52, 54, 58),
        "hb": (3.9, 2.15, 2.05), "wheel_r": 3.0, "wheel_w": 2.6,
        "wheels": {"wheel_fl": (-13.6, 6.0, -11.5), "wheel_fr": (13.6, 6.0, -11.5), "wheel_rl": (-13.6, 6.0, 18.5), "wheel_rr": (13.6, 6.0, 18.5)},
        "steering": (-4.8, 18.5, -4.5), "seats": [(-4.8, 12.5, 2.5), (4.8, 12.5, 2.5), (-4.8, 12.5, 12.5), (4.8, 12.5, 12.5)],
        "body": lambda t: build_standard_car_body(5.9, -8.5, 20.0, 9.4, 15.6, 24.0, -2.0, 18.5, t),
    },
    {
        "id": "cv_luxury_suv", "name": "Executive Luxury SUV", "cat": "car", "price": 74000.0,
        "speed": 114.0, "accel": 68.0, "tank": 85.0, "usage": 3.0, "trunk": 36,
        "primary": (44, 50, 62), "secondary": (150, 158, 170), "bed": (52, 56, 62),
        "hb": (4.7, 2.45, 2.35), "wheel_r": 3.8, "wheel_w": 3.1,
        "wheels": {"wheel_fl": (-15.8, 7.6, -13.5), "wheel_fr": (15.8, 7.6, -13.5), "wheel_rl": (-15.8, 7.6, 24.5), "wheel_rr": (15.8, 7.6, 24.5)},
        "steering": (-5.5, 20.5, -4.5), "seats": [(-5.5, 14.5, 2.5), (5.5, 14.5, 2.5), (-5.5, 14.5, 16.0), (5.5, 14.5, 16.0)],
        "body": lambda t: build_standard_car_body(6.6, -10.5, 24.0, 10.0, 17.6, 26.2, -1.5, 22.8, t, _suv_extra),
    },
    {
        "id": "cv_pickup", "name": "Utility Pickup Truck", "cat": "car", "price": 32000.0,
        "speed": 106.0, "accel": 66.0, "tank": 82.0, "usage": 2.9, "trunk": 45,
        "primary": (184, 52, 46), "secondary": (46, 48, 52), "bed": (66, 70, 76),
        "hb": (4.7, 2.35, 2.35), "wheel_r": 3.7, "wheel_w": 3.0,
        "wheels": {"wheel_fl": (-15.6, 7.4, -14.0), "wheel_fr": (15.6, 7.4, -14.0), "wheel_rl": (-15.6, 7.4, 24.5), "wheel_rr": (15.6, 7.4, 24.5)},
        "steering": (-5.4, 20.0, -5.0), "seats": [(-5.4, 14.0, 2.5), (5.4, 14.0, 2.5)],
        "body": _pickup_body,
    },
    {
        "id": "cv_delivery_van", "name": "Cargo Delivery Van", "cat": "car", "price": 29000.0,
        "speed": 96.0, "accel": 58.0, "tank": 78.0, "usage": 2.7, "trunk": 54,
        "primary": (232, 234, 238), "secondary": (58, 122, 198), "bed": (92, 96, 102),
        "hb": (4.6, 2.55, 2.3), "wheel_r": 3.5, "wheel_w": 2.9,
        "wheels": {"wheel_fl": (-15.2, 7.0, -14.0), "wheel_fr": (15.2, 7.0, -14.0), "wheel_rl": (-15.2, 7.0, 24.0), "wheel_rr": (15.2, 7.0, 24.0)},
        "steering": (-5.5, 19.5, -10.5), "seats": [(-5.5, 14.0, -2.5), (5.5, 14.0, -2.5)],
        "body": _van_body,
    },
    {
        "id": "cv_tow_truck", "name": "Flatbed Tow Truck", "cat": "car", "price": 56000.0,
        "speed": 94.0, "accel": 56.0, "tank": 95.0, "usage": 3.2, "trunk": 36,
        "primary": (236, 178, 28), "secondary": (46, 50, 56), "bed": (88, 92, 98),
        "hb": (5.0, 2.55, 2.45), "wheel_r": 3.8, "wheel_w": 3.2, "beacon": (0.0, 26.2, -1.0),
        "wheels": {"wheel_fl": (-15.8, 7.6, -14.5), "wheel_fr": (15.8, 7.6, -14.5), "wheel_rl": (-15.8, 7.6, 27.5), "wheel_rr": (15.8, 7.6, 27.5)},
        "steering": (-5.5, 20.5, -5.0), "seats": [(-5.5, 14.5, 2.5), (5.5, 14.5, 2.5)],
        "body": _tow_truck_body,
    },
    {
        "id": "cv_box_truck", "name": "Commercial Box Truck", "cat": "car", "price": 64000.0,
        "speed": 84.0, "accel": 48.0, "tank": 115.0, "usage": 3.6, "trunk": 54,
        "primary": (62, 118, 176), "secondary": (232, 234, 238), "bed": (132, 136, 142),
        "hb": (5.3, 3.0, 2.6), "wheel_r": 3.8, "wheel_w": 3.2,
        "wheels": {"wheel_fl": (-15.8, 7.6, -17.5), "wheel_fr": (15.8, 7.6, -17.5), "wheel_rl": (-15.8, 7.6, 29.0), "wheel_rr": (15.8, 7.6, 29.0)},
        "steering": (-5.5, 20.5, -16.5), "seats": [(-5.5, 14.5, -9.0), (5.5, 14.5, -9.0)],
        "body": _box_truck_body,
    },
    {
        "id": "cv_limousine", "name": "Stretch VIP Limousine", "cat": "car", "price": 125000.0,
        "speed": 108.0, "accel": 60.0, "tank": 85.0, "usage": 3.3, "trunk": 27,
        "primary": (26, 28, 34), "secondary": (200, 206, 214), "bed": (48, 50, 56),
        "hb": (5.8, 2.05, 2.2), "wheel_r": 3.2, "wheel_w": 2.8,
        "wheels": {"wheel_fl": (-14.8, 6.4, -22.5), "wheel_fr": (14.8, 6.4, -22.5), "wheel_rl": (-14.8, 6.4, 34.0), "wheel_rr": (14.8, 6.4, 34.0)},
        "steering": (-5.0, 18.0, -14.5),
        "seats": [(-5.0, 12.5, -6.5), (5.0, 12.5, -6.5), (-5.0, 12.5, 12.0), (5.0, 12.5, 12.0), (-5.0, 12.5, 26.0), (5.0, 12.5, 26.0)],
        "body": _limo_body,
    },
    {
        "id": "cv_sportbike", "name": "Apex Street Sportbike", "cat": "bike", "price": 34000.0,
        "speed": 148.0, "accel": 96.0, "tank": 26.0, "usage": 2.1, "trunk": 9,
        "primary": (228, 46, 52), "secondary": (32, 34, 40), "bed": (48, 50, 54),
        "hb": (2.9, 1.85, 1.15), "wheel_r": 3.2, "wheel_w": 2.1,
        "wheels": {"wheel_f": (0.0, 6.4, -18.0), "wheel_r": (0.0, 6.4, 18.5)},
        "steering": (0.0, 22.0, -12.0), "seats": [(0.0, 17.0, 4.0), (0.0, 17.5, 16.0)],
        "body": _sportbike_body,
    },
    {
        "id": "cv_garbage_truck", "name": "City Garbage Compactor", "cat": "car", "price": 72000.0,
        "speed": 78.0, "accel": 44.0, "tank": 125.0, "usage": 3.8, "trunk": 54,
        "primary": (54, 134, 72), "secondary": (212, 164, 34), "bed": (64, 70, 72),
        "hb": (5.4, 2.95, 2.6), "wheel_r": 3.8, "wheel_w": 3.2, "beacon": (0.0, 27.6, -5.0),
        "wheels": {"wheel_fl": (-15.8, 7.6, -17.0), "wheel_fr": (15.8, 7.6, -17.0), "wheel_ml": (-15.8, 7.6, 17.5), "wheel_mr": (15.8, 7.6, 17.5), "wheel_rl": (-15.8, 7.6, 31.5), "wheel_rr": (15.8, 7.6, 31.5)},
        "steering": (-5.5, 21.0, -16.0), "seats": [(-5.5, 15.0, -8.5), (5.5, 15.0, -8.5)],
        "body": _garbage_truck_body,
    },
    {
        "id": "cv_dump_truck", "name": "Heavy 6x6 Dump Truck", "cat": "car", "price": 78000.0,
        "speed": 76.0, "accel": 42.0, "tank": 135.0, "usage": 4.0, "trunk": 54,
        "primary": (222, 146, 26), "secondary": (54, 58, 64), "bed": (84, 88, 92),
        "hb": (5.3, 2.85, 2.6), "wheel_r": 4.0, "wheel_w": 3.3,
        "wheels": {"wheel_fl": (-15.8, 8.0, -17.0), "wheel_fr": (15.8, 8.0, -17.0), "wheel_ml": (-15.8, 8.0, 17.5), "wheel_mr": (15.8, 8.0, 17.5), "wheel_rl": (-15.8, 8.0, 31.5), "wheel_rr": (15.8, 8.0, 31.5)},
        "steering": (-5.5, 21.0, -16.0), "seats": [(-5.5, 15.0, -8.5), (5.5, 15.0, -8.5)],
        "body": _dump_truck_body,
    },
    {
        "id": "cv_speedboat", "name": "VIP Offshore Speedboat", "cat": "boat", "price": 68000.0,
        "speed": 88.0, "accel": 76.0, "tank": 95.0, "usage": 2.6, "trunk": 27,
        "primary": (238, 240, 244), "secondary": (28, 96, 172), "bed": (156, 114, 72),
        "hb": (5.4, 1.9, 2.3), "wheels": {}, "propeller": (0.0, 5.2, 41.0),
        "steering": (-5.5, 17.0, 2.0), "seats": [(-5.5, 13.5, 9.0), (5.5, 13.5, 9.0), (-5.5, 13.5, 26.0), (5.5, 13.5, 26.0)],
        "body": _speedboat_body,
    },
]


def _compute_eye_safe_seat_y(raw_sy_px: float, hb_h_blocks: float) -> float:
    """Places sitting eye height (seatY + 1.22) cleanly in the windshield sightline (68%-72% of roof height)."""
    base_y = raw_sy_px / 16.0 - 0.10
    target_min = hb_h_blocks * 0.68 - 1.22
    target_max = hb_h_blocks * 0.76 - 1.22
    return round(max(0.28, min(max(target_min, target_max), max(base_y, target_min))), 3)


def append_custom_15(zip_entries: dict[str, bytes], fleet_hjson_dir: Path) -> list[str]:
    """Generates all 15 custom Arkham/City-style vehicles into zip_entries + fleet_hjson_dir."""
    generated: list[str] = []
    ns = "cityvehicles"

    for spec in CUSTOM_15:
        mid = spec["id"]
        tex_ref = f"{ns}:item/{mid}"
        tint_tex_ref = f"{ns}:item/{mid}_tint"

        # 1. Textures (factory + neutral luminance tint + 16x16 & 32x32 keys)
        zip_entries[f"assets/{ns}/textures/item/{mid}.png"] = make_128_atlas(
            spec["primary"], spec["secondary"], spec["bed"], tint_neutral=False)
        zip_entries[f"assets/{ns}/textures/item/{mid}_tint.png"] = make_128_atlas(
            spec["primary"], spec["secondary"], spec["bed"], tint_neutral=True)
        key16, key32 = make_key_textures(spec["primary"])
        zip_entries[f"assets/{ns}/textures/item/pixel/{mid}_key.png"] = key16
        zip_entries[f"assets/{ns}/textures/item/{mid}_key.png"] = key32

        # 2. Body models (factory + tintable)
        body_factory = {"textures": {"0": tex_ref, "particle": tex_ref}, "elements": spec["body"](False)}
        body_tint = {"textures": {"0": tint_tex_ref, "particle": tint_tex_ref}, "elements": spec["body"](True)}
        zip_entries[f"assets/{ns}/models/item/{mid}/body.json"] = json.dumps(body_factory, separators=(",", ":")).encode("utf-8")
        zip_entries[f"assets/{ns}/models/item/{mid}/body_tint.json"] = json.dumps(body_tint, separators=(",", ":")).encode("utf-8")
        zip_entries[f"assets/{ns}/items/{mid}/body.json"] = json.dumps(
            {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/body"}}, separators=(",", ":")).encode("utf-8")
        zip_entries[f"assets/{ns}/items/{mid}/body_tint.json"] = json.dumps({
            "model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/body_tint",
                      "tints": [{"type": "minecraft:dye", "default": -1}]}
        }, separators=(",", ":")).encode("utf-8")

        # 3. Keys
        k_item, k_gui, k_world = make_key_models(ns, mid)
        zip_entries[f"assets/{ns}/items/{mid}_key.json"] = json.dumps(k_item, separators=(",", ":")).encode("utf-8")
        zip_entries[f"assets/{ns}/models/item/pixel/{mid}_key.json"] = json.dumps(k_gui, separators=(",", ":")).encode("utf-8")
        zip_entries[f"assets/{ns}/models/item/{mid}_key.json"] = json.dumps(k_world, separators=(",", ":")).encode("utf-8")

        # 4. Parts list (scale = 2.0, rotationOffset = 0.0 matching original Arkham/City DisplaySkin)
        parts_lines = [
            f'      {{ id: "body", role: PAINTABLE_BODY, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/body", '
            f'tintableItemModel: "{ns}:{mid}/body_tint", xoffset: 0.0, yoffset: 0.0, zoffset: 0.0, '
            f'rotationOffset: 0.0, scale: 2.0, nativeTransform: true, paintable: true }}'
        ]

        # Wheels
        for wname, (wx, wy, wz) in spec["wheels"].items():
            wjson = make_wheel_json(tex_ref, spec["wheel_r"], spec["wheel_w"])
            zip_entries[f"assets/{ns}/models/item/{mid}/{wname}.json"] = json.dumps(wjson, separators=(",", ":")).encode("utf-8")
            zip_entries[f"assets/{ns}/items/{mid}/{wname}.json"] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/{wname}"}}, separators=(",", ":")).encode("utf-8")
            wrole = "FRONT_WHEEL" if wname.startswith("wheel_f") else "REAR_WHEEL"
            parts_lines.append(
                f'      {{ id: "{wname}", role: {wrole}, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/{wname}", '
                f'xoffset: {round(-wx / 16.0, 4)}, yoffset: {round(wy / 16.0, 4)}, zoffset: {round(-wz / 16.0, 4)}, '
                f'rotationOffset: 0.0, scale: 2.0, nativeTransform: true, paintable: false }}'
            )

        # Steering wheel
        stx, sty, stz = spec["steering"]
        zip_entries[f"assets/{ns}/models/item/{mid}/steering.json"] = json.dumps(make_steering_json(tex_ref), separators=(",", ":")).encode("utf-8")
        zip_entries[f"assets/{ns}/items/{mid}/steering.json"] = json.dumps(
            {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/steering"}}, separators=(",", ":")).encode("utf-8")
        parts_lines.append(
            f'      {{ id: "steering", role: STEERING_WHEEL, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/steering", '
            f'xoffset: {round(-stx / 16.0, 4)}, yoffset: {round(sty / 16.0, 4)}, zoffset: {round(-stz / 16.0, 4)}, '
            f'rotationOffset: 0.0, scale: 2.0, nativeTransform: true, paintable: false }}'
        )

        # Optional boat propeller
        if "propeller" in spec:
            px, py, pz = spec["propeller"]
            zip_entries[f"assets/{ns}/models/item/{mid}/propeller.json"] = json.dumps(make_propeller_json(tex_ref), separators=(",", ":")).encode("utf-8")
            zip_entries[f"assets/{ns}/items/{mid}/propeller.json"] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/propeller"}}, separators=(",", ":")).encode("utf-8")
            parts_lines.append(
                f'      {{ id: "propeller", role: PROPELLER, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/propeller", '
                f'xoffset: {round(-px / 16.0, 4)}, yoffset: {round(py / 16.0, 4)}, zoffset: {round(-pz / 16.0, 4)}, '
                f'rotationOffset: 0.0, scale: 2.0, nativeTransform: true, paintable: false }}'
            )

        # Optional amber warning beacon
        if "beacon" in spec:
            bx, by, bz = spec["beacon"]
            zip_entries[f"assets/{ns}/models/item/{mid}/beacon.json"] = json.dumps(make_beacon_json(tex_ref), separators=(",", ":")).encode("utf-8")
            zip_entries[f"assets/{ns}/items/{mid}/beacon.json"] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/beacon"}}, separators=(",", ":")).encode("utf-8")
            parts_lines.append(
                f'      {{ id: "beacon", role: SIREN_LIGHT, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/beacon", '
                f'xoffset: {round(-bx / 16.0, 4)}, yoffset: {round(by / 16.0, 4)}, zoffset: {round(-bz / 16.0, 4)}, '
                f'rotationOffset: 0.0, scale: 2.0, nativeTransform: true, paintable: false }}'
            )

        # 5. Seats with elevated F1 windshield sightlines
        hb_l, hb_h, hb_w = spec["hb"]
        seat_lines = []
        for idx, (sx, sy, sz) in enumerate(spec["seats"]):
            is_driver = "true" if idx == 0 else "false"
            seat_y = _compute_eye_safe_seat_y(sy, hb_h)
            seat_lines.append(
                f'    {{ type: seat, steer: {is_driver}, xoffset: {round(-sz / 16.0, 3)}, yoffset: {seat_y}, zoffset: {round(-sx / 16.0, 3)} }}'
            )

        fuel_type = "DIESEL" if spec["id"] in ("cv_tow_truck", "cv_box_truck", "cv_garbage_truck", "cv_dump_truck", "cv_delivery_van") else "GASOLINE"
        hjson_text = (
            "{\n"
            f'  id: "{mid}"\n'
            f'  displayName: "{spec["name"]}"\n'
            f'  typeId: "{spec["cat"]}"\n'
            f'  iconItemModel: "{ns}:{mid}/body"\n'
            f'  price: {spec["price"]}\n'
            f'  trunkSize: {spec["trunk"]}\n'
            f'  maxSpeed: {{ base: {spec["speed"]}, max: {round(spec["speed"] * 1.25, 1)}, step: 5.0, upgradeCost: 1500.0 }}\n'
            f'  acceleration: {{ base: {spec["accel"]}, max: {round(min(100.0, spec["accel"] + 25.0), 1)}, step: 5.0, upgradeCost: 1250.0 }}\n'
            f'  fuelTank: {{ base: {spec["tank"]}, max: {round(spec["tank"] * 1.4, 1)}, step: 5.0, upgradeCost: 1000.0 }}\n'
            '  turningRadius: { base: 9.0, max: 14.0, step: 1.0, upgradeCost: 900.0 }\n'
            f'  fuel: {{ usage: {spec["usage"]}, typeId: "{fuel_type}" }}\n'
            f'  hitbox: {{ length: {hb_l}, width: {hb_w}, height: {hb_h} }}\n'
            '  permissions: { sitWithoutRidePermission: true }\n'
            '  parts: [\n'
            + "\n".join(seat_lines) + "\n"
            '  ]\n'
            '  rig: {\n'
            '    nativeTransform: true\n'
            '    scale: 2.0\n'
            '    parts: [\n'
            + "\n".join(parts_lines) + "\n"
            '    ]\n'
            '  }\n'
            '}\n'
        )
        (fleet_hjson_dir / f"{mid}.hjson").write_text(hjson_text, encoding="utf-8")
        generated.append(f"vehicles/fleet/{mid}.hjson")

    return generated
