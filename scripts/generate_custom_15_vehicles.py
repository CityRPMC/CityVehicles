#!/usr/bin/env python3
"""
Generates 15 high-craft, artistic multi-part vehicles modeled after iconic real-world cars,
matching the exact sculpted Arkham/City `cityvehicles` aesthetic:
- scale = 2.0, ItemDisplayTransform.NONE, model space centered at (8, 8, 8), -Z = front, +Z = rear, Y=8 = ground
- Custom 128x128 pixel-art atlas per vehicle: sculpted multi-tone paint shading, crisp panel seams,
  dedicated 64x16 front & rear fascias, hood graphics, custom alloy rims + brake calipers, framed
  transparent glass with diagonal specular streaks, quilted leather interiors, gauges, teak/steel beds
- True arbitrary-angle sloped hoods, raked windshields, sweeping fastbacks, tapered tumblehome cabins,
  real open 3D wheel-well cavities with 5-piece octagonal fender arches & inner liners
- 100% compatible with factory paint, RGB dye (body_tint.json), AND all 10 animated VIP FX wraps
- Every element strictly clamped within [-15.95, 31.95] and every seat eye-line cleared for F1 driving
"""

from __future__ import annotations

import json
import math
import struct
import zlib
from pathlib import Path
from typing import Callable

# ---------------------------------------------------------------------------
# Pure-stdlib PNG encoder & pixel-art drawing primitives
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


def _cu8(v: float) -> int:
    return max(0, min(255, int(round(v))))


def _shade(rgb: tuple[int, int, int], f: float, a: int = 255) -> tuple[int, int, int, int]:
    return (_cu8(rgb[0] * f), _cu8(rgb[1] * f), _cu8(rgb[2] * f), a)


def _mix(c1: tuple[int, int, int], c2: tuple[int, int, int], t: float, a: int = 255) -> tuple[int, int, int, int]:
    t = max(0.0, min(1.0, t))
    return (
        _cu8(c1[0] + (c2[0] - c1[0]) * t),
        _cu8(c1[1] + (c2[1] - c1[1]) * t),
        _cu8(c1[2] + (c2[2] - c1[2]) * t),
        a,
    )


def _px(buf: bytearray, s: int, x: int, y: int, rgba: tuple[int, int, int, int]) -> None:
    if 0 <= x < s and 0 <= y < s:
        i = (y * s + x) * 4
        buf[i], buf[i + 1], buf[i + 2], buf[i + 3] = rgba


def _rect(buf: bytearray, s: int, x0: int, y0: int, x1: int, y1: int, rgba: tuple[int, int, int, int]) -> None:
    r, g, b, a = rgba
    for y in range(max(0, y0), min(s, y1)):
        row = y * s * 4
        for x in range(max(0, x0), min(s, x1)):
            i = row + x * 4
            buf[i], buf[i + 1], buf[i + 2], buf[i + 3] = r, g, b, a


def _bevel_rect(buf: bytearray, s: int, x0: int, y0: int, x1: int, y1: int, base: tuple[int, int, int]) -> None:
    # Subtle vertical sheen gradient + top highlight + lower crease + side seam
    h = max(1, y1 - y0)
    for y in range(y0, y1):
        t = (y - y0) / max(1, h - 1)
        f = 1.12 - 0.24 * t
        _rect(buf, s, x0, y, x1, y + 1, _shade(base, f))
    _rect(buf, s, x0, y0, x1, y0 + 1, _shade(base, 1.22))
    _rect(buf, s, x0, y1 - 1, x1, y1, _shade(base, 0.72))
    _rect(buf, s, x0, y0, x0 + 1, y1, _shade(base, 0.84))
    _rect(buf, s, x1 - 1, y0, x1, y1, _shade(base, 0.84))


def _circle(buf: bytearray, s: int, cx: float, cy: float, r: float, rgba: tuple[int, int, int, int]) -> None:
    r2 = r * r
    for y in range(int(math.floor(cy - r)), int(math.ceil(cy + r)) + 1):
        for x in range(int(math.floor(cx - r)), int(math.ceil(cx + r)) + 1):
            dx = x + 0.5 - cx
            dy = y + 0.5 - cy
            if dx * dx + dy * dy <= r2:
                _px(buf, s, x, y, rgba)


def _line(buf: bytearray, s: int, x0: int, y0: int, x1: int, y1: int, rgba: tuple[int, int, int, int], w: int = 1) -> None:
    steps = max(abs(x1 - x0), abs(y1 - y0), 1)
    for i in range(steps + 1):
        t = i / steps
        x = int(round(x0 + (x1 - x0) * t))
        y = int(round(y0 + (y1 - y0) * t))
        _rect(buf, s, x, y, x + w, y + w, rgba)


# ---------------------------------------------------------------------------
# 128x128 Custom Atlas UV Map (0..16 space; 1 UV unit = 8 px)
# ---------------------------------------------------------------------------

UV = {
    # Row 0: Paintable body panels (tintindex: 0 in body_tint.json)
    "paint":        [0.0,  0.0,  2.0,  2.0],
    "paint_door":   [2.0,  0.0,  4.0,  2.0],
    "paint_top":    [4.0,  0.0,  6.0,  2.0],
    "paint_hood":   [6.0,  0.0,  8.0,  2.0],
    "paint_dark":   [8.0,  0.0,  10.0, 2.0],
    "paint_pillar": [10.0, 0.0,  12.0, 2.0],
    "paint_haunch": [12.0, 0.0,  14.0, 2.0],
    # Non-tinted secondary accent
    "secondary":    [14.0, 0.0,  16.0, 2.0],

    # Row 1: Materials, glass, tires, wheels
    "trim":         [0.0,  2.0,  2.0,  4.0],
    "carbon":       [2.0,  2.0,  4.0,  4.0],
    "chrome":       [4.0,  2.0,  6.0,  4.0],
    "glass":        [6.0,  2.0,  8.0,  4.0],
    "glass_dark":   [8.0,  2.0,  10.0, 4.0],
    "tire":         [10.0, 2.0,  12.0, 4.0],
    "rim":          [12.0, 2.0,  14.0, 4.0],
    "wheel_well":   [14.0, 2.0,  16.0, 4.0],

    # Row 2: Lighting, grilles, vents, license plate
    "headlight_l":  [0.0,  4.0,  2.0,  6.0],
    "headlight_r":  [2.0,  4.0,  4.0,  6.0],
    "taillight_l":  [4.0,  4.0,  6.0,  6.0],
    "taillight_r":  [6.0,  4.0,  8.0,  6.0],
    "grille":       [8.0,  4.0,  10.0, 6.0],
    "amber":        [10.0, 4.0,  12.0, 6.0],
    "plate":        [12.0, 4.0,  14.0, 6.0],
    "louver":       [14.0, 4.0,  16.0, 6.0],

    # Row 3: Interior, beds, teak, hazard, steering, gold, exhaust
    "interior":     [0.0,  6.0,  2.0,  8.0],
    "dash":         [2.0,  6.0,  4.0,  8.0],
    "bed":          [4.0,  6.0,  6.0,  8.0],
    "teak":         [6.0,  6.0,  8.0,  8.0],
    "hazard":       [8.0,  6.0,  10.0, 8.0],
    "steer":        [10.0, 6.0,  12.0, 8.0],
    "gold":         [12.0, 6.0,  14.0, 8.0],
    "exhaust":      [14.0, 6.0,  16.0, 8.0],

    # Row 4: Full-width dedicated front & rear fascias (64x16 px each!)
    "front_fascia": [0.0,  8.0,  8.0,  10.0],
    "rear_fascia":  [8.0,  8.0,  16.0, 10.0],

    # Row 5: Full-length cargo/side livery & hood graphic (64x16 px each!)
    "cargo_side":   [0.0,  10.0, 8.0,  12.0],
    "hood_graphic": [8.0,  10.0, 16.0, 12.0],

    # Row 6: Side door/handle detail strips & secondary body (64x16 px)
    "door_side_l":  [0.0,  12.0, 8.0,  14.0],
    "door_side_r":  [8.0,  12.0, 16.0, 14.0],

    # Row 7: Dedicated tinted door/side panel (clean neutral luminance)
    "roof_detail":  [0.0,  14.0, 8.0,  16.0],
    "side_accent":  [8.0,  14.0, 16.0, 16.0],
}

PAINT_TILES = {"paint", "paint_door", "paint_top", "paint_hood", "paint_dark", "paint_pillar", "paint_haunch"}


# ---------------------------------------------------------------------------
# Atlas Painter (custom per-vehicle style, lights, grille, rims, fascia)
# ---------------------------------------------------------------------------

def make_128_atlas(spec: dict, tint_neutral: bool = False) -> bytes:
    s = 128
    buf = bytearray(s * s * 4)

    primary = spec["primary"]
    secondary = spec["secondary"]
    interior_rgb = spec.get("interior", (48, 44, 46))
    bed_rgb = spec.get("bed", (68, 72, 78))
    caliper_rgb = spec.get("caliper", (215, 42, 36))
    rim_style = spec.get("rim_style", "5spoke")
    grille_style = spec.get("grille_style", "slat")
    vid = spec["id"]

    p_base = (228, 228, 228) if tint_neutral else primary

    # ---- Row 0: Paintable Panels ----
    # (0,0) paint: smooth vertical studio gradient + subtle edge bevel
    _bevel_rect(buf, s, 0, 0, 16, 16, p_base)
    # (16,0) paint_door: rich door panel with vertical shoulder crease, lower rocker shadow & seam
    for y in range(16):
        t = y / 15.0
        if t < 0.28:
            f = 1.14 - 0.14 * (t / 0.28)
        elif t < 0.34:
            f = 1.24  # crisp sunlit beltline crease!
        elif t < 0.72:
            f = 1.00 - 0.12 * ((t - 0.34) / 0.38)
        else:
            f = 0.78 - 0.10 * ((t - 0.72) / 0.28)
        _rect(buf, s, 16, y, 32, y + 1, _shade(p_base, f))
    _rect(buf, s, 16, 0, 17, 16, _shade(p_base, 0.68))
    _rect(buf, s, 31, 0, 32, 16, _shade(p_base, 0.68))
    _rect(buf, s, 16, 15, 32, 16, _shade(p_base, 0.58))

    # (32,0) paint_top: glossy roof/trunk with subtle dual specular bands
    _bevel_rect(buf, s, 32, 0, 48, 16, _shade(p_base, 1.04))
    _rect(buf, s, 34, 2, 46, 14, _shade(p_base, 1.12))
    _rect(buf, s, 36, 3, 44, 13, _shade(p_base, 1.17))

    # (48,0) paint_hood: longitudinal hood power-dome highlights
    _rect(buf, s, 48, 0, 64, 16, _shade(p_base, 1.02))
    _rect(buf, s, 51, 1, 61, 15, _shade(p_base, 1.10))
    _rect(buf, s, 50, 1, 51, 15, _shade(p_base, 0.85))
    _rect(buf, s, 61, 1, 62, 15, _shade(p_base, 0.85))
    _rect(buf, s, 48, 0, 64, 1, _shade(p_base, 0.78))
    _rect(buf, s, 48, 15, 64, 16, _shade(p_base, 0.78))

    # (64,0) paint_dark: shaded fenders & lower trim panels
    _bevel_rect(buf, s, 64, 0, 80, 16, _shade(p_base, 0.78))

    # (80,0) paint_pillar: crisp tinted pillar tone
    _bevel_rect(buf, s, 80, 0, 96, 16, _shade(p_base, 0.90))

    # (96,0) paint_haunch: sporty rear quarter highlight
    for y in range(16):
        f = 1.18 - 0.34 * (y / 15.0)
        _rect(buf, s, 96, y, 112, y + 1, _shade(p_base, f))
    _rect(buf, s, 96, 15, 112, 16, _shade(p_base, 0.68))

    # (112,0) secondary accent (untinted)
    _bevel_rect(buf, s, 112, 0, 128, 16, secondary)

    # ---- Row 1: Materials, Glass, Tires, Rims ----
    # (0,16) trim: matte dark charcoal bumper/splitter plastic
    _rect(buf, s, 0, 16, 16, 32, (34, 37, 42, 255))
    _rect(buf, s, 0, 16, 16, 18, (54, 58, 66, 255))
    _rect(buf, s, 0, 30, 16, 32, (20, 22, 26, 255))
    for x in range(1, 15, 3):
        _px(buf, s, x, 22, (42, 46, 52, 255))

    # (16,16) carbon: diagonal carbon-fiber weave
    for y in range(16, 32):
        for x in range(16, 32):
            pat = (x + y) % 4
            c = 38 if pat < 2 else (52 if pat == 2 else 28)
            _px(buf, s, x, y, (c, c + 2, c + 5, 255))
    _rect(buf, s, 16, 16, 32, 17, (72, 76, 84, 255))

    # (32,16) chrome: rich horizon chrome reflection
    chrome_ramp = [
        (210, 224, 240), (242, 248, 255), (252, 254, 255), (222, 232, 244),
        (165, 178, 194), (102, 114, 130), (88, 96, 108),   (148, 156, 166),
        (198, 202, 208), (224, 226, 230), (178, 182, 188), (138, 144, 152),
        (108, 114, 122), (124, 130, 138), (144, 150, 158), (94, 100, 108),
    ]
    for i, rgb in enumerate(chrome_ramp):
        _rect(buf, s, 32, 16 + i, 48, 17 + i, (*rgb, 255))

    # (48,16) glass: transparent tinted glass with crisp bezel & specular glare
    _rect(buf, s, 48, 16, 64, 32, (46, 76, 106, 112))
    for i in range(16):
        _rect(buf, s, 48 + i, max(16, 30 - i), min(64, 51 + i), max(16, 32 - i), (205, 232, 252, 160))
        _rect(buf, s, 48 + i, max(16, 24 - i), min(64, 50 + i), max(16, 25 - i), (168, 212, 242, 130))
    _rect(buf, s, 48, 16, 64, 17, (24, 30, 38, 235))
    _rect(buf, s, 48, 31, 64, 32, (24, 30, 38, 235))
    _rect(buf, s, 48, 16, 49, 32, (24, 30, 38, 220))
    _rect(buf, s, 63, 16, 64, 32, (24, 30, 38, 220))

    # (64,16) glass_dark: luxury privacy tint glass
    _rect(buf, s, 64, 16, 80, 32, (20, 28, 40, 185))
    for i in range(16):
        _rect(buf, s, 64 + i, max(16, 29 - i), min(80, 67 + i), max(16, 31 - i), (138, 175, 208, 165))
    _rect(buf, s, 64, 16, 80, 17, (16, 18, 24, 245))
    _rect(buf, s, 64, 31, 80, 32, (16, 18, 24, 245))

    # (80,16) tire: chunky realistic tread blocks
    _rect(buf, s, 80, 16, 96, 32, (24, 25, 28, 255))
    for y in range(16, 32, 4):
        _rect(buf, s, 80, y, 87, y + 2, (42, 44, 49, 255))
        _rect(buf, s, 89, (y + 2) if y + 2 < 32 else 16, 96, min(32, y + 4), (42, 44, 49, 255))
        _rect(buf, s, 87, 16, 89, 32, (16, 17, 20, 255))  # center rain groove

    # (96,16) rim: detailed custom tire sidewall + alloy wheel + brake rotor & caliper!
    _rect(buf, s, 96, 16, 112, 32, (26, 27, 30, 255))
    cx, cy = 104.0, 24.0
    _circle(buf, s, cx, cy, 7.6, (34, 36, 40, 255))  # sidewall
    _circle(buf, s, cx, cy, 6.6, (18, 20, 24, 255))  # outer tire bead
    # Rim metal color per style
    if rim_style == "gold":
        rim_hi, rim_mid, rim_lo = (248, 210, 92, 255), (212, 168, 52, 255), (132, 98, 28, 255)
    elif rim_style == "black":
        rim_hi, rim_mid, rim_lo = (128, 134, 144, 255), (78, 84, 94, 255), (40, 44, 52, 255)
    elif rim_style == "chrome":
        rim_hi, rim_mid, rim_lo = (248, 250, 254, 255), (208, 216, 226, 255), (132, 140, 152, 255)
    else:
        rim_hi, rim_mid, rim_lo = (238, 242, 248, 255), (192, 200, 212, 255), (120, 128, 140, 255)
    _circle(buf, s, cx, cy, 6.1, rim_lo)
    _circle(buf, s, cx, cy, 5.5, rim_mid)
    _circle(buf, s, cx, cy, 4.9, (46, 50, 58, 255))  # dark wheel barrel
    # Brake rotor + colored caliper
    _circle(buf, s, cx, cy, 3.6, (124, 130, 140, 255))
    _rect(buf, s, 105, 22, 108, 26, (*caliper_rgb, 255))
    # Spokes by style
    if vid == "cv_cybertruck":
        # Signature gunmetal angular 7-spoke Cybertruck aero wheel cover (crisp contrast against dark tire)
        _circle(buf, s, cx, cy, 6.4, (28, 30, 34, 255))
        _circle(buf, s, cx, cy, 5.6, (68, 74, 82, 255))
        for deg in range(0, 360, 51):
            rad = math.radians(deg)
            _line(buf, s, int(round(cx)), int(round(cy)), int(round(cx + math.cos(rad) * 5.7)), int(round(cy + math.sin(rad) * 5.7)), (20, 22, 26, 255), 2)
            _line(buf, s, int(round(cx)), int(round(cy)), int(round(cx + math.cos(rad + 0.22) * 5.2)), int(round(cy + math.sin(rad + 0.22) * 5.2)), (118, 126, 138, 255), 1)
        # Angular heptagonal matte-black center cap
        _circle(buf, s, cx, cy, 2.2, (24, 26, 30, 255))
        _circle(buf, s, cx, cy, 1.3, (96, 104, 116, 255))
    elif rim_style == "yspoke" or rim_style == "gold":
        for deg in (0, 60, 120, 180, 240, 300):
            rad = math.radians(deg)
            _line(buf, s, int(cx), int(cy), int(cx + math.cos(rad) * 5.0), int(cy + math.sin(rad) * 5.0), rim_hi, 1)
    elif rim_style == "beadlock":
        _circle(buf, s, cx, cy, 5.5, rim_hi)
        _circle(buf, s, cx, cy, 4.6, (40, 44, 50, 255))
        for deg in range(0, 360, 45):
            rad = math.radians(deg)
            _px(buf, s, int(cx + math.cos(rad) * 5.2), int(cy + math.sin(rad) * 5.2), (238, 242, 248, 255))
            if deg % 90 == 0:
                _line(buf, s, int(cx), int(cy), int(cx + math.cos(rad) * 4.8), int(cy + math.sin(rad) * 4.8), rim_mid, 1)
    elif rim_style == "commercial":
        _circle(buf, s, cx, cy, 5.4, rim_mid)
        for deg in range(0, 360, 60):
            rad = math.radians(deg)
            _px(buf, s, int(cx + math.cos(rad) * 3.5), int(cy + math.sin(rad) * 3.5), (26, 28, 32, 255))
    else:  # 5spoke / chrome / black
        for deg in (0, 72, 144, 216, 288):
            rad = math.radians(deg)
            _line(buf, s, int(round(cx)), int(round(cy)), int(round(cx + math.cos(rad) * 5.1)), int(round(cy + math.sin(rad) * 5.1)), rim_hi, 1)
    if vid != "cv_cybertruck":
        _circle(buf, s, cx, cy, 1.5, rim_lo)
        _px(buf, s, 103, 23, (*caliper_rgb, 255))

    # (112,16) wheel_well: deep AO inner liner shadow
    for y in range(16, 32):
        c = _cu8(14 + (y - 16) * 0.8)
        _rect(buf, s, 112, y, 128, y + 1, (c, c + 1, c + 2, 255))

    # ---- Row 2: Lights, Grilles, Amber, Plate, Louver ----
    # (0,32) headlight_l & (16,32) headlight_r
    for side_x, flip in ((0, False), (16, True)):
        _rect(buf, s, side_x, 32, side_x + 16, 48, (26, 30, 38, 255))
        _rect(buf, s, side_x + 1, 34, side_x + 15, 46, (68, 78, 92, 255))
        _rect(buf, s, side_x + 2, 35, side_x + 14, 45, (238, 246, 255, 255))
        _rect(buf, s, side_x + 3, 37, side_x + 13, 43, (255, 255, 248, 255))
        # Bright LED DRL brow
        _rect(buf, s, side_x + 1, 34, side_x + 15, 36, (255, 255, 255, 255))
        # Amber side marker corner
        amb_x = side_x + (1 if flip else 12)
        _rect(buf, s, amb_x, 38, amb_x + 3, 45, (248, 168, 26, 255))

    # (32,32) taillight_l & (48,32) taillight_r
    for side_x, flip in ((32, False), (48, True)):
        _rect(buf, s, side_x, 32, side_x + 16, 48, (42, 12, 14, 255))
        _rect(buf, s, side_x + 1, 34, side_x + 15, 46, (196, 22, 26, 255))
        _rect(buf, s, side_x + 2, 36, side_x + 14, 42, (255, 62, 52, 255))
        _rect(buf, s, side_x + 3, 37, side_x + 13, 39, (255, 138, 118, 255))
        # White reverse light inset
        rev_x = side_x + (10 if flip else 2)
        _rect(buf, s, rev_x, 42, rev_x + 4, 45, (232, 236, 242, 255))
        # Amber blinker corner
        amb_x = side_x + (2 if flip else 10)
        _rect(buf, s, amb_x, 42, amb_x + 4, 45, (248, 162, 24, 255))

    # (64,32) grille
    _rect(buf, s, 64, 32, 80, 48, (18, 20, 24, 255))
    if grille_style == "honeycomb":
        for y in range(33, 47, 2):
            for x in range(65, 79, 2):
                if ((x + y) // 2) % 2 == 0:
                    _px(buf, s, x, y, (68, 74, 84, 255))
    elif grille_style == "vertical_chrome":
        for x in range(66, 79, 2):
            _rect(buf, s, x, 33, x + 1, 47, (218, 224, 234, 255))
        _rect(buf, s, 64, 32, 80, 34, (238, 242, 248, 255))
        _rect(buf, s, 64, 46, 80, 48, (186, 194, 206, 255))
    else:  # horizontal slats
        for y in range(34, 46, 3):
            _rect(buf, s, 65, y, 79, y + 1, (164, 174, 186, 255))
            _rect(buf, s, 65, y + 1, 79, y + 2, (82, 88, 98, 255))

    # (80,32) amber warning / DRL
    _rect(buf, s, 80, 32, 96, 48, (226, 134, 16, 255))
    _rect(buf, s, 82, 34, 94, 46, (255, 198, 48, 255))
    _rect(buf, s, 84, 36, 92, 42, (255, 242, 160, 255))

    # (96,32) license plate
    _rect(buf, s, 96, 32, 112, 48, (30, 34, 40, 255))
    _rect(buf, s, 97, 34, 111, 46, (234, 238, 244, 255))
    _rect(buf, s, 97, 34, 111, 36, (44, 88, 168, 255))  # top color bar
    for px_x in (99, 101, 103, 105, 107, 109):
        _rect(buf, s, px_x, 39, px_x + 1, 43, (34, 38, 48, 255))

    # (112,32) louver / intake slats
    _rect(buf, s, 112, 32, 128, 48, (22, 24, 28, 255))
    for y in range(34, 48, 3):
        _rect(buf, s, 113, y, 127, y + 1, (72, 78, 86, 255))

    # ---- Row 3: Interior, Dash, Bed, Teak, Hazard, Steer, Gold, Exhaust ----
    # (0,48) interior stitched leather
    _rect(buf, s, 0, 48, 16, 64, _shade(interior_rgb, 1.0))
    for y in range(50, 64, 4):
        _rect(buf, s, 1, y, 15, y + 1, _shade(interior_rgb, 0.78))
        _rect(buf, s, 1, y + 1, 15, y + 2, _shade(interior_rgb, 1.12))
    _rect(buf, s, 0, 48, 2, 64, _shade(interior_rgb, 0.82))
    _rect(buf, s, 14, 48, 16, 64, _shade(interior_rgb, 0.82))

    # (16,48) dash with glowing gauges + center screen
    _rect(buf, s, 16, 48, 32, 64, (32, 34, 38, 255))
    _rect(buf, s, 16, 48, 32, 50, (54, 58, 64, 255))
    # Speedo/tach cluster
    _circle(buf, s, 20.5, 55.5, 2.2, (16, 20, 26, 255))
    _px(buf, s, 20, 55, (110, 224, 255, 255))
    _px(buf, s, 21, 55, (255, 92, 68, 255))
    # Infotainment screen
    _rect(buf, s, 25, 53, 30, 58, (18, 26, 36, 255))
    _rect(buf, s, 26, 54, 29, 57, (56, 158, 228, 255))

    # (32,48) bed corrugated steel / diamond plate
    _rect(buf, s, 32, 48, 48, 64, _shade(bed_rgb, 1.0))
    for x in range(32, 48, 4):
        _rect(buf, s, x, 48, x + 1, 64, _shade(bed_rgb, 0.72))
        _rect(buf, s, x + 2, 48, x + 3, 64, _shade(bed_rgb, 1.18))

    # (48,48) teak varnished mahogany boat deck with white caulking lines
    _rect(buf, s, 48, 48, 64, 64, (148, 86, 42, 255))
    for x in range(48, 64, 4):
        tone = 1.06 if (x // 4) % 2 == 0 else 0.92
        _rect(buf, s, x, 48, x + 3, 64, _shade((156, 92, 44), tone))
        _rect(buf, s, x + 3, 48, x + 4, 64, (238, 228, 208, 255))  # crisp caulking line!

    # (64,48) hazard chevron stripes (safety yellow/red)
    h1 = (242, 186, 24, 255)
    h2 = (204, 42, 28, 255) if vid == "cv_garbage_truck" else (28, 30, 34, 255)
    for y in range(48, 64):
        for x in range(64, 80):
            dx = abs((x - 72))
            stripe = ((dx + (y - 48)) // 3) & 1
            _px(buf, s, x, y, h1 if stripe == 0 else h2)

    # (80,48) steer wheel ring with transparent cutouts
    for y in range(48, 64):
        for x in range(80, 96):
            dx = (x - 87.5) / 6.5
            dy = (y - 55.5) / 6.5
            d = math.sqrt(dx * dx + dy * dy)
            spoke = (abs(dy) < 0.20 and d < 0.92) or (dy > 0 and abs(dx) < 0.20 and d < 0.92)
            if 0.68 <= d <= 1.0 or d <= 0.28 or spoke:
                if d > 0.68 and dy < -0.78 and abs(dx) < 0.22:
                    rgba = (224, 46, 38, 255)  # sport red 12-o'clock marker!
                elif d > 0.68:
                    rgba = (42, 44, 48, 255)
                else:
                    rgba = (164, 172, 184, 255)
                _px(buf, s, x, y, rgba)

    # (96,48) gold anodized (forks / calipers / badges)
    for i in range(16):
        t = abs((i - 5.0) / 10.0)
        _rect(buf, s, 96, 48 + i, 112, 49 + i, _mix((250, 212, 86), (146, 102, 22), t))

    # (112,48) exhaust tip (chrome ring + dark hollow bore)
    _rect(buf, s, 112, 48, 128, 64, (196, 204, 214, 255))
    _circle(buf, s, 120.0, 56.0, 6.0, (242, 246, 252, 255))
    _circle(buf, s, 120.0, 56.0, 4.4, (16, 18, 22, 255))
    _circle(buf, s, 120.0, 57.0, 2.8, (32, 30, 32, 255))

    # ---- Row 4: Dedicated 64x16 Front & Rear Fascias ----
    _paint_front_fascia(buf, s, 0, 64, vid, p_base, secondary, grille_style)
    _paint_rear_fascia(buf, s, 64, 64, vid, p_base, secondary)

    # ---- Row 5: Dedicated 64x16 Cargo Side & Hood Graphic ----
    _paint_cargo_side(buf, s, 0, 80, vid, p_base, secondary, bed_rgb)
    _paint_hood_graphic(buf, s, 64, 80, vid, p_base, secondary)

    # ---- Row 6: Dedicated 64x16 Door Side Details ----
    _paint_door_side(buf, s, 0, 96, vid, p_base, secondary, False)
    _paint_door_side(buf, s, 64, 96, vid, p_base, secondary, True)

    # ---- Row 7: Roof Detail & Side Accent ----
    _bevel_rect(buf, s, 0, 112, 64, 128, _shade(p_base, 1.06))
    if vid in ("cv_supercar", "cv_sedan", "cv_luxury_suv", "cv_limousine", "cv_sport_coupe"):
        # Panoramic glass sunroof accent
        _rect(buf, s, 14, 114, 50, 124, (24, 34, 48, 255))
        _line(buf, s, 18, 122, 32, 115, (112, 152, 188, 255), 2)
    _rect(buf, s, 64, 112, 128, 128, _shade(secondary, 1.0))
    _rect(buf, s, 64, 114, 128, 116, _shade(secondary, 1.2))
    _rect(buf, s, 64, 125, 128, 127, _shade(secondary, 0.72))

    return _encode_png(s, s, buf)


def make_256_smooth_atlas(spec: dict, tint_neutral: bool = False) -> bytes:
    """High-res 256x256 seamless borderless atlas (32x32 tiles, 128x32 fascias) for smooth v2 vehicles."""
    s = 256
    buf = bytearray(s * s * 4)

    primary = spec["primary"]
    secondary = spec["secondary"]
    interior_rgb = spec.get("interior", (42, 44, 48))
    caliper_rgb = spec.get("caliper", (244, 196, 18))
    vid = spec["id"]
    p_base = (228, 228, 228) if tint_neutral else primary

    def smooth_grad(x0: int, y0: int, x1: int, y1: int, rgb: tuple[int, int, int], f_top: float, f_bot: float) -> None:
        h = max(1, y1 - y0)
        for y in range(y0, y1):
            t = (y - y0) / max(1, h - 1)
            f = f_top + (f_bot - f_top) * t
            _rect(buf, s, x0, y, x1, y + 1, _shade(rgb, f))

    # ---- Row 0 (y=0..32): SEAMLESS BORDERLESS paint tiles (no dark 1px outlines!) ----
    # paint (0,0)
    smooth_grad(0, 0, 32, 32, p_base, 1.07, 0.90)
    # paint_door (32,0): smooth clearcoat reflection with subtle mid-door highlight band
    for y in range(32):
        t = y / 31.0
        if t < 0.30:
            f = 1.12 - 0.12 * (t / 0.30)
        elif t < 0.42:
            f = 1.16 - 0.10 * ((t - 0.30) / 0.12)
        else:
            f = 1.02 - 0.16 * ((t - 0.42) / 0.58)
        _rect(buf, s, 32, y, 64, y + 1, _shade(p_base, f))
    # paint_top (64,0): glossy sunlit roof/hood clearcoat
    smooth_grad(64, 0, 96, 32, p_base, 1.12, 1.00)
    # paint_hood (96,0): clean continuous clearcoat sheen
    smooth_grad(96, 0, 128, 32, p_base, 1.08, 0.96)
    # paint_dark (128,0): shaded lower aero/recessed paint
    smooth_grad(128, 0, 160, 32, p_base, 0.88, 0.72)
    # paint_pillar (160,0): sleek pillar tone
    smooth_grad(160, 0, 192, 32, p_base, 1.04, 0.88)
    # paint_haunch (192,0): sculpted rear shoulder clearcoat
    smooth_grad(192, 0, 224, 32, p_base, 1.14, 0.86)
    # secondary (224,0): untinted trim accent
    smooth_grad(224, 0, 256, 32, secondary, 1.08, 0.84)

    # ---- Row 1 (y=32..64): High-res 32x32 materials, glass, tire & alloy rims ----
    # trim (0,32): smooth matte satin-black plastic
    smooth_grad(0, 32, 32, 64, (36, 39, 44), 1.12, 0.74)
    # carbon (32,32): crisp fine diagonal carbon-fiber weave
    for y in range(32, 64):
        for x in range(32, 64):
            pat = (x + y) % 6
            c = 42 if pat < 2 else (56 if pat == 2 else (30 if pat == 4 else 24))
            _px(buf, s, x, y, (c, c + 2, c + 5, 255))
    # chrome (64,32): smooth horizon reflection
    for y in range(32, 64):
        t = (y - 32) / 31.0
        if t < 0.35:
            rgba = _mix((218, 228, 240), (252, 254, 255), t / 0.35)
        elif t < 0.52:
            rgba = _mix((252, 254, 255), (96, 108, 122), (t - 0.35) / 0.17)
        else:
            rgba = _mix((110, 120, 134), (198, 206, 218), (t - 0.52) / 0.48)
        _rect(buf, s, 64, y, 96, y + 1, rgba)
    # glass (96,32): sleek tinted laminated glass with smooth diagonal sky glare
    _rect(buf, s, 96, 32, 128, 64, (34, 56, 82, 118))
    for y in range(32, 64):
        for x in range(96, 128):
            d = (x - 96) + (y - 32)
            if 18 <= d <= 23:
                _px(buf, s, x, y, (215, 236, 254, 152))
            elif 28 <= d <= 30:
                _px(buf, s, x, y, (186, 218, 246, 125))
    _rect(buf, s, 96, 32, 128, 34, (18, 22, 28, 240))
    _rect(buf, s, 96, 62, 128, 64, (18, 22, 28, 240))
    _rect(buf, s, 96, 32, 98, 64, (18, 22, 28, 230))
    _rect(buf, s, 126, 32, 128, 64, (18, 22, 28, 230))
    # glass_dark (128,32): deep privacy glass (Cybertruck armored tint)
    _rect(buf, s, 128, 32, 160, 64, (18, 24, 34, 198))
    for y in range(32, 64):
        for x in range(128, 160):
            d = (x - 128) + (y - 32)
            if 16 <= d <= 22:
                _px(buf, s, x, y, (148, 184, 218, 168))
            elif 29 <= d <= 31:
                _px(buf, s, x, y, (112, 146, 182, 130))
    _rect(buf, s, 128, 32, 160, 34, (14, 16, 22, 245))
    _rect(buf, s, 128, 62, 160, 64, (14, 16, 22, 245))
    # tire (160,32): fine radial tread blocks with rain grooves
    _rect(buf, s, 160, 32, 192, 64, (22, 23, 26, 255))
    for y in range(32, 64, 4):
        _rect(buf, s, 161, y, 173, y + 2, (36, 38, 42, 255))
        _rect(buf, s, 179, (y + 2) if y + 2 < 64 else 32, 191, min(64, y + 4), (36, 38, 42, 255))
    _rect(buf, s, 173, 32, 175, 64, (14, 15, 18, 255))
    _rect(buf, s, 177, 32, 179, 64, (14, 15, 18, 255))
    # rim (192,32): ultra-crisp 32x32 alloy wheel!
    _rect(buf, s, 192, 32, 224, 64, (22, 23, 26, 255))
    cx, cy = 208.0, 48.0
    _circle(buf, s, cx, cy, 15.2, (30, 32, 36, 255))
    _circle(buf, s, cx, cy, 13.6, (18, 20, 24, 255))
    if vid == "cv_cybertruck":
        # Crisp gunmetal angular 7-spoke Cybertruck aero cover
        _circle(buf, s, cx, cy, 12.6, (28, 30, 34, 255))
        _circle(buf, s, cx, cy, 11.4, (74, 80, 90, 255))
        for deg in range(0, 360, 51):
            rad = math.radians(deg)
            x1 = int(round(cx + math.cos(rad) * 11.5))
            y1 = int(round(cy + math.sin(rad) * 11.5))
            _line(buf, s, int(cx), int(cy), x1, y1, (20, 22, 26, 255), 3)
            x2 = int(round(cx + math.cos(rad + 0.24) * 10.6))
            y2 = int(round(cy + math.sin(rad + 0.24) * 10.6))
            _line(buf, s, int(cx), int(cy), x2, y2, (132, 140, 152, 255), 1)
        _circle(buf, s, cx, cy, 4.4, (24, 26, 30, 255))
        _circle(buf, s, cx, cy, 2.8, (104, 112, 124, 255))
        _circle(buf, s, cx, cy, 1.3, (46, 50, 58, 255))
    else:
        # Forged gloss-black / machined-silver split Y-spoke + drilled rotor + bright caliper
        _circle(buf, s, cx, cy, 12.5, (148, 156, 168, 255))
        _circle(buf, s, cx, cy, 11.4, (32, 36, 42, 255))
        # Perforated brake rotor + yellow Brembo caliper
        _circle(buf, s, cx, cy, 8.2, (132, 138, 148, 255))
        _circle(buf, s, cx, cy, 7.2, (162, 168, 178, 255))
        _rect(buf, s, 211, 43, 216, 53, (*caliper_rgb, 255))
        _rect(buf, s, 212, 44, 215, 52, _shade(caliper_rgb, 1.15))
        # 5 crisp forged Y-spokes (10 split arms)
        for deg in (0, 72, 144, 216, 288):
            for spread in (-0.20, 0.20):
                rad = math.radians(deg) + spread
                _line(buf, s, int(round(cx + math.cos(math.radians(deg)) * 2.5)),
                      int(round(cy + math.sin(math.radians(deg)) * 2.5)),
                      int(round(cx + math.cos(rad) * 11.4)),
                      int(round(cy + math.sin(rad) * 11.4)), (226, 232, 240, 255), 1)
        _circle(buf, s, cx, cy, 2.8, (28, 30, 36, 255))
        _circle(buf, s, cx, cy, 1.6, (*caliper_rgb, 255))
    # wheel_well (224,32): deep AO inner shadow
    smooth_grad(224, 32, 256, 64, (14, 15, 18), 0.78, 1.25)

    # ---- Row 2 (y=64..96): Louver, Grille, Amber, Plate, Lights ----
    # louver (224,64): crisp matte cooling slats
    _rect(buf, s, 224, 64, 256, 96, (18, 20, 24, 255))
    for y in range(66, 96, 5):
        _rect(buf, s, 225, y, 255, y + 2, (58, 62, 70, 255))
        _rect(buf, s, 225, y, 255, y + 1, (84, 90, 100, 255))
    # grille (128,64): fine honeycomb
    _rect(buf, s, 128, 64, 160, 96, (16, 18, 22, 255))
    for y in range(66, 94, 4):
        for x in range(130, 158, 4):
            _px(buf, s, x, y, (68, 74, 84, 255))
            _px(buf, s, x + 2, y + 2, (68, 74, 84, 255))
    # amber (160,64)
    _rect(buf, s, 160, 64, 192, 96, (238, 152, 20, 255))
    _rect(buf, s, 164, 68, 188, 92, (255, 208, 62, 255))
    # plate (192,64)
    _rect(buf, s, 192, 64, 224, 96, (28, 30, 36, 255))
    _rect(buf, s, 194, 68, 222, 92, (236, 240, 246, 255))
    _rect(buf, s, 194, 68, 222, 72, (38, 82, 162, 255))
    # headlight/taillight fallbacks (0..128, 64..96) + vibrant siren blue lens (32..64, 64..96)
    _rect(buf, s, 0, 64, 32, 96, (242, 248, 255, 255))
    _rect(buf, s, 32, 64, 64, 96, (24, 108, 255, 255))
    _rect(buf, s, 36, 68, 60, 92, (82, 178, 255, 255))
    _rect(buf, s, 40, 72, 56, 84, (205, 240, 255, 255))
    _rect(buf, s, 64, 64, 128, 96, (232, 34, 34, 255))

    # ---- Row 3 (y=96..128): Bespoke Interior, Dash, Steer, Exhaust ----
    if vid == "cv_lamborghini":
        # Dark Alcantara with subtle hexagonal/diamond stitching + yellow contrast accent stripe
        smooth_grad(0, 96, 32, 128, (30, 31, 36), 1.12, 0.85)
        for y in range(98, 126, 6):
            for x in range(2, 30, 6):
                _px(buf, s, x, y, (48, 50, 58, 255))
                _px(buf, s, x + 3, y + 3, (48, 50, 58, 255))
                _px(buf, s, x + 1, y + 1, (22, 23, 28, 255))
        _rect(buf, s, 14, 96, 18, 128, (238, 192, 26, 255))  # signature Giallo Orion center stripe!
        _rect(buf, s, 13, 96, 14, 128, (18, 19, 22, 255))
        _rect(buf, s, 18, 96, 19, 128, (18, 19, 22, 255))

        # Carbon-fiber instrument binnacle, bright yellow/cyan digital TFT cluster, vents & red start-flap
        _rect(buf, s, 32, 96, 64, 128, (22, 24, 28, 255))
        for y in range(96, 128):
            for x in range(32, 64):
                if (x + y) % 4 == 0:
                    _px(buf, s, x, y, (32, 34, 40, 255))
        # Yellow/cyan digital TFT tachometer & gear indicator
        _rect(buf, s, 35, 102, 49, 114, (12, 16, 22, 255))
        _rect(buf, s, 36, 104, 47, 106, (248, 202, 32, 255))
        _rect(buf, s, 36, 107, 43, 109, (92, 218, 255, 255))
        _rect(buf, s, 45, 107, 48, 112, (255, 240, 120, 255))
        # Angular cockpit air vents + red fighter-jet start-button flap accent
        _rect(buf, s, 52, 102, 61, 106, (14, 16, 18, 255))
        _rect(buf, s, 53, 103, 60, 105, (48, 52, 60, 255))
        _rect(buf, s, 51, 112, 56, 118, (222, 36, 32, 255))
        _rect(buf, s, 52, 113, 55, 117, (255, 76, 62, 255))
        _rect(buf, s, 34, 119, 62, 122, (46, 50, 58, 255))

        # Flat-bottom sport steering wheel with bright yellow 12-o'clock marker & carbon center hub
        for y in range(96, 128):
            for x in range(160, 192):
                dx = (x - 175.5) / 13.0
                dy = (y - 111.5) / 13.0
                d = math.sqrt(dx * dx + dy * dy)
                flat_bot = dy <= 0.72
                rim = flat_bot and ((0.74 <= d <= 1.0) or (0.64 <= dy <= 0.72 and abs(dx) <= 0.68))
                spoke = (abs(dy - 0.05) < 0.16 and d < 0.88) or (dy > 0.05 and dy <= 0.68 and abs(dx) < 0.18)
                hub = d <= 0.30
                if rim or spoke or hub:
                    if rim and dy < -0.78 and abs(dx) < 0.18:
                        rgba = (248, 202, 24, 255)  # yellow 12-o'clock marker!
                    elif hub and d <= 0.12:
                        rgba = (244, 198, 38, 255)  # gold bull crest dot
                    elif rim:
                        rgba = (32, 34, 38, 255)
                    elif hub:
                        rgba = (42, 46, 54, 255)
                    else:
                        rgba = (128, 134, 144, 255)
                    _px(buf, s, x, y, rgba)
    else:
        # cv_cybertruck — perforated slate-charcoal vegan leather with clean horizontal seams
        smooth_grad(0, 96, 32, 128, (42, 46, 52), 1.10, 0.86)
        for y in range(99, 126, 6):
            _rect(buf, s, 1, y, 31, y + 1, (26, 28, 32, 255))
            _rect(buf, s, 1, y + 1, 31, y + 2, (58, 64, 72, 255))
        for y in range(100, 124, 3):
            for x in range(4, 28, 4):
                _px(buf, s, x, y, (30, 33, 38, 255))

        # Minimalist dark charcoal dash + crisp light-silver architectural shelf + glowing 18.5" UI graphic
        _rect(buf, s, 32, 96, 64, 128, (24, 26, 30, 255))
        _rect(buf, s, 32, 96, 64, 100, (44, 48, 54, 255))
        _rect(buf, s, 32, 118, 64, 123, (176, 184, 194, 255))  # light-silver architectural shelf
        _rect(buf, s, 32, 116, 64, 117, (226, 240, 255, 255))  # crisp ambient white light strip!
        # Glowing cyan/white landscape touchscreen UI
        _rect(buf, s, 36, 102, 60, 116, (14, 18, 26, 255))
        _rect(buf, s, 37, 103, 59, 115, (28, 46, 68, 255))
        _rect(buf, s, 39, 105, 46, 113, (196, 214, 232, 255))  # vehicle status card
        _rect(buf, s, 48, 105, 57, 110, (72, 188, 248, 255))  # map panel
        _rect(buf, s, 48, 111, 57, 113, (236, 246, 255, 255))  # media/climate bar

        # Iconic rectangular/squircle Cybertruck steering yoke (flat top & bottom, twin horizontal scroll spokes)
        for y in range(96, 128):
            for x in range(160, 192):
                dx = (x - 175.5) / 13.5
                dy = (y - 111.5) / 10.5
                in_outer = abs(dx) <= 0.94 and abs(dy) <= 0.78 and (abs(dx) + abs(dy) <= 1.54)
                in_inner = abs(dx) <= 0.70 and abs(dy) <= 0.50 and (abs(dx) + abs(dy) <= 1.08)
                rim = in_outer and not in_inner
                spoke = (abs(dy - 0.04) <= 0.16 and abs(dx) <= 0.88) or (dy >= 0.04 and dy <= 0.72 and abs(dx) <= 0.22)
                hub = abs(dx) <= 0.30 and abs(dy) <= 0.28
                if rim or spoke or hub:
                    if abs(dy - 0.04) <= 0.07 and 0.42 <= abs(dx) <= 0.62:
                        rgba = (168, 176, 188, 255)  # scroll wheels
                    elif rim:
                        rgba = (32, 34, 38, 255)
                    else:
                        rgba = (52, 56, 64, 255)
                    _px(buf, s, x, y, rgba)
    # exhaust (224,96)
    _rect(buf, s, 224, 96, 256, 128, (30, 32, 36, 255))
    _circle(buf, s, 240.0, 112.0, 11.5, (216, 224, 234, 255))
    _circle(buf, s, 240.0, 112.0, 8.8, (14, 16, 20, 255))
    _circle(buf, s, 240.0, 114.0, 5.4, (28, 26, 28, 255))

    # ---- Row 4 (y=128..160): Dedicated 128x32 Front & Rear Fascias ----
    dark = (14, 16, 20, 255)
    hi = (255, 255, 252, 255)
    drl = (236, 246, 255, 255)
    red_lo = (142, 16, 22, 255)
    red_hi = (255, 42, 38, 255)
    red_glow = (255, 118, 96, 255)
    plate_bg = (236, 240, 246, 255)

    if vid == "cv_lamborghini":
        # FRONT FASCIA (0..128, 128..160)
        smooth_grad(0, 128, 128, 160, p_base, 1.08, 0.90)
        _rect(buf, s, 2, 142, 46, 158, dark)
        _rect(buf, s, 82, 142, 126, 158, dark)
        _rect(buf, s, 48, 146, 80, 158, dark)
        # Diagonal aero vanes inside carbon intakes
        _line(buf, s, 6, 156, 38, 144, (58, 64, 74, 255), 2)
        _line(buf, s, 122, 156, 90, 144, (58, 64, 74, 255), 2)
        _rect(buf, s, 0, 156, 128, 160, (24, 26, 32, 255))
        # Razor-sharp Y-shaped LED DRL headlights with cyan halo
        for lx, rx, inward in ((4, 38, 1), (90, 124, -1)):
            _rect(buf, s, lx, 130, rx, 140, (16, 20, 26, 255))
            if inward > 0:
                _line(buf, s, lx + 4, 135, rx - 8, 135, drl, 2)
                _line(buf, s, rx - 9, 135, rx - 2, 131, hi, 2)
                _line(buf, s, rx - 9, 135, rx - 2, 139, hi, 2)
                _rect(buf, s, lx + 6, 133, lx + 16, 137, (206, 232, 255, 255))
            else:
                _line(buf, s, lx + 8, 135, rx - 4, 135, drl, 2)
                _line(buf, s, lx + 9, 135, lx + 2, 131, hi, 2)
                _line(buf, s, lx + 9, 135, lx + 2, 139, hi, 2)
                _rect(buf, s, rx - 16, 133, rx - 6, 137, (206, 232, 255, 255))
        # Gold shield crest
        _rect(buf, s, 60, 132, 68, 140, (20, 18, 16, 255))
        _rect(buf, s, 62, 134, 66, 138, (246, 202, 46, 255))

        # REAR FASCIA (128..256, 128..160)
        _rect(buf, s, 128, 128, 256, 148, (16, 18, 22, 255))
        for y in range(130, 147, 4):
            for x in range(132, 252, 4):
                _px(buf, s, x, y, (48, 52, 62, 255))
                _px(buf, s, x + 2, y + 2, (48, 52, 62, 255))
        # Twin triple-Y glowing crimson LED taillights
        for tx_base in (134, 214):
            for off in (0, 12, 24):
                cx_t = tx_base + off + 5
                _line(buf, s, cx_t - 4, 132, cx_t, 136, red_hi, 2)
                _line(buf, s, cx_t + 4, 132, cx_t, 136, red_hi, 2)
                _line(buf, s, cx_t, 136, cx_t, 143, red_glow, 2)
        _rect(buf, s, 180, 140, 204, 148, plate_bg)
        # 6-strake carbon diffuser
        _rect(buf, s, 128, 148, 256, 160, (20, 22, 26, 255))
        for fx in (144, 162, 180, 204, 222, 240):
            _rect(buf, s, fx, 148, fx + 3, 160, (66, 72, 82, 255))

        # HOOD GRAPHIC (128..256, 160..192): clean subtle sculpted twin V-creases (zero ugly black bricks!)
        smooth_grad(128, 160, 256, 192, p_base, 1.09, 0.98)
        _line(buf, s, 154, 190, 180, 162, _shade(p_base, 0.78), 2)
        _line(buf, s, 230, 190, 204, 162, _shade(p_base, 0.78), 2)
        _line(buf, s, 157, 190, 183, 162, _shade(p_base, 1.18), 2)
        _line(buf, s, 227, 190, 201, 162, _shade(p_base, 1.18), 2)
        _rect(buf, s, 188, 163, 196, 169, (22, 20, 18, 255))
        _rect(buf, s, 190, 165, 194, 167, (246, 202, 46, 255))

        # DOOR SIDE L/R (0..128 & 128..256, 192..224): smooth clearcoat + razor scissor crease + deep aero scoop
        for side_x, mirror in ((0, False), (128, True)):
            for y in range(32):
                t = y / 31.0
                f = 1.12 - 0.08 * t if t < 0.36 else (1.18 if t < 0.44 else 0.96 - 0.16 * (t - 0.44))
                _rect(buf, s, side_x, 192 + y, side_x + 128, 193 + y, _shade(p_base, f))
            _rect(buf, s, side_x, 218, side_x + 128, 224, (22, 24, 28, 255))
            sx0, sx1 = (side_x + 92, side_x + 62) if mirror else (side_x + 36, side_x + 66)
            _line(buf, s, sx0, 195, sx1, 216, _shade(p_base, 0.68), 1)
            ix0, ix1 = (side_x + 12, side_x + 44) if mirror else (side_x + 84, side_x + 116)
            _rect(buf, s, ix0, 198, ix1, 216, (16, 18, 22, 255))
            _line(buf, s, ix0 + 4, 214, ix1 - 4, 200, (56, 62, 72, 255), 2)
    elif vid == "cv_cybertruck":
        # cv_cybertruck — cold-rolled brushed stainless micro-grain + razor-thin glowing LED bars!
        def brushed_panel(px0: int, py0: int, w: int, h: int, f_base: float = 1.0) -> None:
            for y in range(h):
                yt = y / max(1, h - 1)
                sheen = f_base * (1.06 - 0.14 * yt)
                for x in range(w):
                    grain = sheen + 0.025 * (((x * 11 + y * 5) % 9) / 8.0 - 0.5)
                    _px(buf, s, px0 + x, py0 + y, _shade(p_base, grain))

        # FRONT FASCIA (0..128, 128..160)
        brushed_panel(0, 128, 128, 20, 1.04)
        _rect(buf, s, 0, 132, 128, 134, (192, 222, 255, 255))
        _rect(buf, s, 0, 134, 128, 138, (255, 255, 255, 255))
        _rect(buf, s, 0, 138, 128, 140, (168, 200, 232, 255))
        _rect(buf, s, 0, 148, 128, 160, (22, 24, 28, 255))
        _rect(buf, s, 8, 150, 22, 154, (238, 246, 255, 255))
        _rect(buf, s, 106, 150, 120, 154, (238, 246, 255, 255))
        _rect(buf, s, 36, 154, 92, 160, (44, 48, 54, 255))
        _rect(buf, s, 40, 156, 88, 158, (72, 78, 86, 255))

        # REAR FASCIA (128..256, 128..160)
        brushed_panel(128, 128, 128, 21, 1.02)
        _rect(buf, s, 128, 132, 256, 134, red_lo)
        _rect(buf, s, 128, 134, 256, 138, red_hi)
        _rect(buf, s, 128, 138, 256, 140, red_glow)
        _rect(buf, s, 128, 149, 256, 160, (22, 24, 28, 255))
        _rect(buf, s, 182, 152, 202, 158, plate_bg)

        # HOOD GRAPHIC (128..256, 160..192)
        brushed_panel(128, 160, 128, 32, 1.06)

        # DOOR SIDE L/R (0..128 & 128..256, 192..224)
        for side_x, mirror in ((0, False), (128, True)):
            brushed_panel(side_x, 192, 128, 24, 1.04)
            for sx in (34, 72, 102):
                dx = (127 - sx) if mirror else sx
                _rect(buf, s, side_x + dx, 192, side_x + dx + 1, 216, _shade(p_base, 0.62))
            _rect(buf, s, side_x, 216, side_x + 128, 224, (22, 24, 28, 255))
    elif vid in ("cv_police", "cv_ambulance", "cv_fire_truck", "cv_taxi", "cv_city_bus"):
        # Native crisp 256x256 CityRP service vehicle liveries, fascias & markings!
        bed_rgb = spec.get("bed", (76, 82, 92))
        smooth_grad(0, 128, 128, 160, p_base, 1.06, 0.88)
        smooth_grad(128, 128, 256, 160, p_base, 1.05, 0.86)
        smooth_grad(128, 160, 256, 192, p_base, 1.08, 0.94)
        # Shared crisp material tiles on Row 3 for beds/teak/hazard/gold
        smooth_grad(64, 96, 96, 128, bed_rgb, 1.08, 0.82)
        for x in range(64, 96, 6):
            _rect(buf, s, x, 96, x + 2, 128, _shade(bed_rgb, 0.78))
        for y in range(96, 128):
            for x in range(128, 160):
                stripe = ((abs(x - 144) + (y - 96)) // 6) & 1
                _px(buf, s, x, y, (244, 188, 26, 255) if stripe == 0 else (202, 38, 28, 255))
        smooth_grad(192, 96, 224, 128, (238, 192, 46), 1.15, 0.78)
        # Front fascia common LED headlights & bumper
        _rect(buf, s, 32, 132, 96, 148, (18, 20, 24, 255))
        for by in range(134, 148, 4):
            _rect(buf, s, 34, by, 94, by + 2, (198, 206, 218, 255))
        for lx, rx in ((4, 28), (100, 124)):
            _rect(buf, s, lx, 134, rx, 146, (20, 24, 30, 255))
            _rect(buf, s, lx + 2, 136, rx - 2, 142, hi)
            _rect(buf, s, lx + 2, 142, rx - 2, 145, (250, 174, 24, 255))
        _rect(buf, s, 0, 150, 128, 160, (24, 26, 30, 255))
        # Rear fascia common taillights & plate
        for lx, rx in ((132, 158), (226, 252)):
            _rect(buf, s, lx, 132, rx, 146, (30, 12, 14, 255))
            _rect(buf, s, lx + 2, 134, rx - 2, 142, red_hi)
            _rect(buf, s, lx + 2, 142, rx - 2, 145, (242, 246, 252, 255))
        _rect(buf, s, 180, 140, 204, 148, plate_bg)
        _rect(buf, s, 128, 150, 256, 160, (24, 26, 30, 255))
        if vid == "cv_police":
            # Gold shield crest + red/blue wig-wag grille strobes
            _rect(buf, s, 40, 134, 48, 140, (255, 42, 42, 255))
            _rect(buf, s, 80, 134, 88, 140, (38, 124, 255, 255))
            # White patrol door panels with subtle gold badge & lower black rocker
            for side_x in (0, 128):
                smooth_grad(side_x, 192, side_x + 128, 224, (242, 245, 248), 1.04, 0.92)
                _rect(buf, s, side_x, 218, side_x + 128, 224, (20, 22, 26, 255))
                _rect(buf, s, side_x + 56, 200, side_x + 70, 212, (232, 186, 40, 255))
                _rect(buf, s, side_x + 59, 203, side_x + 67, 209, (22, 48, 108, 255))
        elif vid == "cv_ambulance":
            # Crisp crimson rescue stripe + bold white/red medical cross on box sides & rear chevron
            smooth_grad(0, 160, 128, 192, (244, 246, 248), 1.04, 0.92)
            _rect(buf, s, 0, 174, 128, 182, (214, 34, 34, 255))
            _rect(buf, s, 56, 162, 72, 188, (214, 34, 34, 255))
            _rect(buf, s, 48, 169, 80, 181, (214, 34, 34, 255))
            _rect(buf, s, 59, 165, 69, 185, (255, 255, 255, 255))
            _rect(buf, s, 52, 172, 76, 178, (255, 255, 255, 255))
            for y in range(128, 154):
                for x in range(132, 252):
                    st = ((abs(x - 192) + (y - 128)) // 8) & 1
                    _px(buf, s, x, y, (244, 192, 28, 255) if st == 0 else (210, 34, 32, 255))
            for side_x in (0, 128):
                smooth_grad(side_x, 192, side_x + 128, 224, (244, 246, 248), 1.04, 0.92)
                _rect(buf, s, side_x, 206, side_x + 128, 214, (214, 34, 34, 255))
        elif vid == "cv_fire_truck":
            # Crimson pumper body + brushed silver pump control panel with gauge dials + rear safety chevron
            smooth_grad(0, 160, 128, 192, (198, 28, 28), 1.06, 0.86)
            _rect(buf, s, 0, 174, 128, 180, (248, 206, 46, 255))
            _rect(buf, s, 14, 162, 54, 190, (176, 184, 194, 255))
            for gx in (22, 34, 46):
                _circle(buf, s, gx, 170, 3.5, (24, 28, 34, 255))
                _circle(buf, s, gx, 170, 2.0, (238, 246, 255, 255))
            for y in range(128, 154):
                for x in range(132, 252):
                    st = ((abs(x - 192) + (y - 128)) // 8) & 1
                    _px(buf, s, x, y, (244, 192, 28, 255) if st == 0 else (202, 34, 28, 255))
            for side_x in (0, 128):
                smooth_grad(side_x, 192, side_x + 128, 224, (198, 28, 28), 1.06, 0.88)
                _rect(buf, s, side_x, 210, side_x + 128, 215, (248, 206, 46, 255))
                _rect(buf, s, side_x, 218, side_x + 128, 224, (28, 30, 34, 255))
        elif vid == "cv_taxi":
            # Classic NYC taxi yellow with crisp black/white checker stripe on door panels!
            for side_x in (0, 128):
                smooth_grad(side_x, 192, side_x + 128, 224, p_base, 1.06, 0.88)
                for x in range(0, 128, 6):
                    _rect(buf, s, side_x + x, 204, side_x + x + 6, 208, (22, 24, 28, 255) if (x // 6) % 2 == 0 else (246, 248, 250, 255))
                    _rect(buf, s, side_x + x, 208, side_x + x + 6, 212, (246, 248, 250, 255) if (x // 6) % 2 == 0 else (22, 24, 28, 255))
                _rect(buf, s, side_x, 218, side_x + 128, 224, (24, 26, 30, 255))
        elif vid == "cv_city_bus":
            # Modern white/blue transit livery + glowing amber LED route header strip!
            smooth_grad(0, 160, 128, 192, (242, 245, 248), 1.04, 0.90)
            _rect(buf, s, 0, 178, 128, 188, (32, 108, 198, 255))
            _rect(buf, s, 0, 174, 128, 178, (244, 186, 28, 255))
            for side_x in (0, 128):
                smooth_grad(side_x, 192, side_x + 128, 224, (242, 245, 248), 1.04, 0.90)
                _rect(buf, s, side_x, 208, side_x + 128, 218, (32, 108, 198, 255))
                _rect(buf, s, side_x, 218, side_x + 128, 224, (28, 30, 34, 255))
            # Amber destination header band on roof_detail tile (0..128, 224..256)
            _rect(buf, s, 0, 224, 128, 256, (18, 20, 24, 255))
            for dx in range(14, 114, 8):
                _rect(buf, s, dx, 232, dx + 5, 248, (255, 190, 36, 255))
    else:
        # Classic 15 vehicles: copy signature Row 4-7 fascias/liveries at 2x crisp pixel resolution
        # AND paint matching Row 3 bed/teak/hazard/gold tiles at 32x32!
        png128 = make_128_atlas(spec, tint_neutral=tint_neutral)
        # Parse raw IDAT from our freshly encoded 128x128 RGBA PNG (filter byte 0 on every scanline)
        pos = 8
        idat = bytearray()
        while pos < len(png128):
            ln = struct.unpack(">I", png128[pos:pos + 4])[0]
            ct = png128[pos + 4:pos + 8]
            if ct == b"IDAT":
                idat.extend(png128[pos + 8:pos + 8 + ln])
            pos += 12 + ln
        raw128 = zlib.decompress(bytes(idat))
        stride128 = 1 + 128 * 4
        # Copy Row 3 cols 2,3,4,6 (bed/teak/hazard/gold) & Row 4-7 (y=64..128) at 2x upscale
        for y in range(48, 128):
            src_row = y * stride128 + 1
            x_start = 32 if y < 64 else 0
            for x in range(x_start, 128):
                if y < 64 and not (32 <= x < 80 or 96 <= x < 112):
                    continue
                si = src_row + x * 4
                rgba = (raw128[si], raw128[si + 1], raw128[si + 2], raw128[si + 3])
                _rect(buf, s, x * 2, y * 2, x * 2 + 2, y * 2 + 2, rgba)

    return _encode_png(s, s, buf)


def _paint_front_fascia(buf, s, x0, y0, vid, p_base, sec, grille_style):
    # Base painted bumper/fascia
    _bevel_rect(buf, s, x0, y0, x0 + 64, y0 + 16, p_base)
    dark = (18, 20, 24, 255)
    chrome = (224, 232, 242, 255)
    hi = (255, 252, 240, 255)
    drl = (242, 248, 255, 255)
    amb = (250, 168, 24, 255)
    plate_bg = (232, 236, 242, 255)

    if vid == "cv_lamborghini":
        # Aventador SVJ: massive hexagonal carbon side intakes + signature white Y-shaped LED DRLs + gold bull shield
        _rect(buf, s, x0 + 1, y0 + 7, x0 + 23, y0 + 15, (14, 16, 20, 255))
        _rect(buf, s, x0 + 41, y0 + 7, x0 + 63, y0 + 15, (14, 16, 20, 255))
        _rect(buf, s, x0 + 24, y0 + 10, x0 + 40, y0 + 15, (14, 16, 20, 255))
        # Diagonal carbon air splitters inside intakes
        _line(buf, s, x0 + 4, y0 + 14, x0 + 18, y0 + 8, (54, 58, 66, 255), 1)
        _line(buf, s, x0 + 60, y0 + 14, x0 + 46, y0 + 8, (54, 58, 66, 255), 1)
        # Carbon front splitter lip
        _rect(buf, s, x0, y0 + 14, x0 + 64, y0 + 16, (28, 30, 36, 255))
        # Sharp dark headlight housings with iconic Y-shaped LED DRLs
        for lx, rx, inward in ((x0 + 2, x0 + 19, 1), (x0 + 45, x0 + 62, -1)):
            _rect(buf, s, lx, y0 + 1, rx, y0 + 6, (18, 22, 28, 255))
            if inward > 0:
                _line(buf, s, lx + 2, y0 + 3, rx - 3, y0 + 3, drl, 1)
                _line(buf, s, rx - 4, y0 + 3, rx - 1, y0 + 1, hi, 1)
                _line(buf, s, rx - 4, y0 + 3, rx - 1, y0 + 5, hi, 1)
                _rect(buf, s, lx + 3, y0 + 2, lx + 8, y0 + 4, (226, 240, 255, 255))
            else:
                _line(buf, s, lx + 3, y0 + 3, rx - 2, y0 + 3, drl, 1)
                _line(buf, s, lx + 4, y0 + 3, lx + 1, y0 + 1, hi, 1)
                _line(buf, s, lx + 4, y0 + 3, lx + 1, y0 + 5, hi, 1)
                _rect(buf, s, rx - 8, y0 + 2, rx - 3, y0 + 4, (226, 240, 255, 255))
        # Central gold shield emblem
        _rect(buf, s, x0 + 30, y0 + 2, x0 + 34, y0 + 6, (22, 20, 18, 255))
        _rect(buf, s, x0 + 31, y0 + 3, x0 + 33, y0 + 5, (242, 198, 42, 255))
    elif vid == "cv_cybertruck":
        # Brushed stainless nose + razor-thin FULL-WIDTH white LED light bar + matte-black bumper
        for x in range(x0, x0 + 64):
            f = 1.0 + 0.03 * math.sin(x * 0.7)
            _rect(buf, s, x, y0, x + 1, y0 + 10, _shade(p_base, f))
        # Razor-thin continuous bright white DRL bar edge-to-edge!
        _rect(buf, s, x0, y0 + 2, x0 + 64, y0 + 3, (195, 224, 255, 255))
        _rect(buf, s, x0, y0 + 3, x0 + 64, y0 + 5, (255, 255, 255, 255))
        _rect(buf, s, x0, y0 + 5, x0 + 64, y0 + 6, (165, 198, 228, 255))
        # Heavy angular matte-black lower bumper + recessed fog pods + skid plate
        _rect(buf, s, x0, y0 + 10, x0 + 64, y0 + 16, (24, 26, 30, 255))
        _rect(buf, s, x0 + 4, y0 + 11, x0 + 11, y0 + 13, (238, 246, 255, 255))
        _rect(buf, s, x0 + 53, y0 + 11, x0 + 60, y0 + 13, (238, 246, 255, 255))
        _rect(buf, s, x0 + 18, y0 + 13, x0 + 46, y0 + 16, (44, 48, 54, 255))
        _rect(buf, s, x0 + 20, y0 + 14, x0 + 44, y0 + 15, (72, 78, 86, 255))
    elif vid == "cv_supercar":
        # Huracan / Ferrari aggressive triple intakes + sharp angular LED headlights
        _rect(buf, s, x0 + 2, y0 + 8, x0 + 22, y0 + 15, dark)
        _rect(buf, s, x0 + 42, y0 + 8, x0 + 62, y0 + 15, dark)
        _rect(buf, s, x0 + 23, y0 + 9, x0 + 41, y0 + 15, dark)
        _rect(buf, s, x0 + 1, y0 + 14, x0 + 63, y0 + 16, (34, 38, 44, 255))  # carbon splitter
        # Sharp Y-style headlights
        for lx, rx in ((x0 + 3, x0 + 17), (x0 + 47, x0 + 61)):
            _rect(buf, s, lx, y0 + 2, rx, y0 + 6, (26, 30, 38, 255))
            _rect(buf, s, lx + 1, y0 + 3, rx - 1, y0 + 5, hi)
            _rect(buf, s, lx + 1, y0 + 2, rx - 1, y0 + 3, drl)
        # Badge shield center
        _rect(buf, s, x0 + 30, y0 + 3, x0 + 34, y0 + 7, (238, 194, 42, 255))
    elif vid == "cv_muscle":
        # 1969 Charger full-width recessed grille + quad round headlights + chrome bumper line!
        _rect(buf, s, x0 + 2, y0 + 2, x0 + 62, y0 + 11, dark)
        for y in range(y0 + 3, y0 + 10, 2):
            _rect(buf, s, x0 + 16, y, x0 + 48, y + 1, (72, 76, 84, 255))
        _rect(buf, s, x0 + 1, y0 + 1, x0 + 63, y0 + 2, chrome)
        _rect(buf, s, x0 + 1, y0 + 11, x0 + 63, y0 + 13, chrome)
        # Quad round headlights
        for cx in (x0 + 6, x0 + 12, x0 + 52, x0 + 58):
            _circle(buf, s, cx, y0 + 6.5, 2.6, (242, 232, 188, 255))
            _circle(buf, s, cx, y0 + 6.5, 1.6, hi)
        _rect(buf, s, x0 + 30, y0 + 5, x0 + 34, y0 + 8, (226, 44, 38, 255))  # R/T badge
    elif vid == "cv_sport_coupe":
        # Skyline R34 GT-R wide intercooler + twin-slat upper grille + rectangular aggressive lights
        _rect(buf, s, x0 + 16, y0 + 8, x0 + 48, y0 + 15, dark)
        for y in range(y0 + 9, y0 + 15, 2):
            _rect(buf, s, x0 + 18, y, x0 + 46, y + 1, (192, 202, 214, 255))  # shiny intercooler!
        _rect(buf, s, x0 + 18, y0 + 3, x0 + 46, y0 + 7, dark)
        _rect(buf, s, x0 + 30, y0 + 4, x0 + 34, y0 + 6, (228, 38, 42, 255))  # GT-R red badge
        _rect(buf, s, x0 + 3, y0 + 9, x0 + 13, y0 + 14, dark)  # side brake duct
        _rect(buf, s, x0 + 51, y0 + 9, x0 + 61, y0 + 14, dark)
        for lx, rx in ((x0 + 2, x0 + 17), (x0 + 47, x0 + 62)):
            _rect(buf, s, lx, y0 + 3, rx, y0 + 7, (28, 34, 44, 255))
            _rect(buf, s, lx + 2, y0 + 4, rx - 2, y0 + 6, hi)
        _rect(buf, s, x0 + 2, y0 + 4, x0 + 4, y0 + 6, amb)
        _rect(buf, s, x0 + 60, y0 + 4, x0 + 62, y0 + 6, amb)
    elif vid == "cv_sedan":
        # BMW M3 E46 twin kidney grilles + angel-eye halo headlights!
        for gx in (x0 + 22, x0 + 33):
            _rect(buf, s, gx, y0 + 2, gx + 9, y0 + 8, chrome)
            _rect(buf, s, gx + 1, y0 + 3, gx + 8, y0 + 7, dark)
            for bx in range(gx + 2, gx + 8, 2):
                _rect(buf, s, bx, y0 + 3, bx + 1, y0 + 7, (76, 82, 92, 255))
        _rect(buf, s, x0 + 14, y0 + 10, x0 + 50, y0 + 15, dark)
        _rect(buf, s, x0 + 2, y0 + 11, x0 + 11, y0 + 14, dark)
        _rect(buf, s, x0 + 53, y0 + 11, x0 + 62, y0 + 14, dark)
        for cx in (x0 + 7, x0 + 13, x0 + 51, x0 + 57):
            _circle(buf, s, cx, y0 + 5.0, 2.5, (42, 48, 56, 255))
            _circle(buf, s, cx, y0 + 5.0, 1.9, (226, 240, 255, 255))
            _circle(buf, s, cx, y0 + 5.0, 1.1, (195, 224, 255, 255))
        _rect(buf, s, x0 + 2, y0 + 3, x0 + 4, y0 + 6, amb)
        _rect(buf, s, x0 + 60, y0 + 3, x0 + 62, y0 + 6, amb)
        _rect(buf, s, x0 + 27, y0 + 10, x0 + 37, y0 + 14, plate_bg)
    elif vid == "cv_hatchback":
        # VW Golf GTI honeycomb lower grille + signature RED stripe across upper grille!
        _rect(buf, s, x0 + 12, y0 + 2, x0 + 52, y0 + 6, dark)
        _rect(buf, s, x0 + 3, y0 + 5, x0 + 61, y0 + 6, (224, 34, 38, 255))  # GTI red stripe!
        _rect(buf, s, x0 + 6, y0 + 9, x0 + 58, y0 + 15, dark)
        for y in range(y0 + 10, y0 + 15, 2):
            for x in range(x0 + 8, x0 + 56, 3):
                _px(buf, s, x, y, (68, 72, 80, 255))
        _circle(buf, s, x0 + 32, y0 + 4.0, 2.4, chrome)
        _circle(buf, s, x0 + 32, y0 + 4.0, 1.5, dark)
        for lx, rx in ((x0 + 2, x0 + 15), (x0 + 49, x0 + 62)):
            _rect(buf, s, lx, y0 + 2, rx, y0 + 5, hi)
        _rect(buf, s, x0 + 27, y0 + 9, x0 + 37, y0 + 13, plate_bg)
    elif vid == "cv_luxury_suv":
        # Mercedes-AMG G63 bold chrome grille + square-bezel round LED halo headlights!
        _rect(buf, s, x0 + 18, y0 + 2, x0 + 46, y0 + 10, dark)
        for bx in range(x0 + 20, x0 + 45, 3):
            _rect(buf, s, bx, y0 + 2, bx + 1, y0 + 10, chrome)  # Panamericana vertical slats!
        _circle(buf, s, x0 + 32, y0 + 6.0, 3.2, chrome)
        _circle(buf, s, x0 + 32, y0 + 6.0, 2.1, dark)
        _rect(buf, s, x0 + 31, y0 + 4, x0 + 33, y0 + 8, chrome)
        for cx in (x0 + 9, x0 + 55):
            _rect(buf, s, cx - 5, y0 + 2, cx + 5, y0 + 10, (24, 26, 30, 255))
            _circle(buf, s, cx, y0 + 6.0, 3.3, drl)
            _circle(buf, s, cx, y0 + 6.0, 2.3, (186, 212, 240, 255))
            _circle(buf, s, cx, y0 + 6.0, 1.4, hi)
        _rect(buf, s, x0 + 6, y0 + 11, x0 + 58, y0 + 15, dark)
        _rect(buf, s, x0 + 18, y0 + 12, x0 + 46, y0 + 15, (148, 156, 166, 255))  # skid plate
    elif vid == "cv_pickup":
        # Ford F-150 Raptor aggressive blackout grille with 3 signature AMBER marker LEDs!
        _rect(buf, s, x0 + 14, y0 + 2, x0 + 50, y0 + 10, dark)
        _rect(buf, s, x0 + 16, y0 + 5, x0 + 48, y0 + 7, (88, 92, 98, 255))
        for ax in (x0 + 23, x0 + 31, x0 + 39):
            _rect(buf, s, ax, y0 + 2, ax + 2, y0 + 4, amb)  # Raptor 3 amber LEDs!
        for lx, rx in ((x0 + 2, x0 + 13), (x0 + 51, x0 + 62)):
            _rect(buf, s, lx, y0 + 2, rx, y0 + 10, dark)
            _rect(buf, s, lx + 1, y0 + 3, rx - 1, y0 + 9, amb)  # C-clamp amber DRL
            _rect(buf, s, lx + 3, y0 + 4, rx - 3, y0 + 8, hi)
        _rect(buf, s, x0 + 12, y0 + 12, x0 + 52, y0 + 16, (132, 138, 146, 255))  # bash plate
    elif vid in ("cv_dump_truck", "cv_box_truck", "cv_garbage_truck", "cv_tow_truck"):
        # Commercial chrome/heavy-duty radiator grille + work headlights
        _rect(buf, s, x0 + 16, y0 + 2, x0 + 48, y0 + 11, dark)
        if vid == "cv_dump_truck":
            for bx in range(x0 + 18, x0 + 47, 3):
                _rect(buf, s, bx, y0 + 2, bx + 2, y0 + 11, chrome)
            _rect(buf, s, x0 + 15, y0 + 1, x0 + 49, y0 + 3, chrome)
        else:
            for by in range(y0 + 3, y0 + 11, 2):
                _rect(buf, s, x0 + 17, by, x0 + 47, by + 1, chrome)
        for lx, rx in ((x0 + 2, x0 + 13), (x0 + 51, x0 + 62)):
            _rect(buf, s, lx, y0 + 4, rx, y0 + 10, dark)
            _rect(buf, s, lx + 1, y0 + 5, rx - 1, y0 + 9, hi)
            _rect(buf, s, lx + 1, y0 + 9, rx - 1, y0 + 10, amb)
        _rect(buf, s, x0 + 1, y0 + 12, x0 + 63, y0 + 16, (62, 66, 72, 255))
        _rect(buf, s, x0 + 26, y0 + 12, x0 + 38, y0 + 15, plate_bg)
    else:
        # Limousine / Delivery Van clean luxury chrome grille + crisp LED lights
        _rect(buf, s, x0 + 18, y0 + 2, x0 + 46, y0 + 10, dark)
        if vid == "cv_limousine":
            for bx in range(x0 + 19, x0 + 46, 2):
                _rect(buf, s, bx, y0 + 2, bx + 1, y0 + 10, chrome)
            _rect(buf, s, x0 + 17, y0 + 1, x0 + 47, y0 + 2, chrome)
        else:
            for by in range(y0 + 4, y0 + 10, 2):
                _rect(buf, s, x0 + 19, by, x0 + 45, by + 1, chrome)
        for lx, rx in ((x0 + 2, x0 + 16), (x0 + 48, x0 + 62)):
            _rect(buf, s, lx, y0 + 3, rx, y0 + 8, dark)
            _rect(buf, s, lx + 1, y0 + 4, rx - 1, y0 + 7, hi)
            _rect(buf, s, lx + 1, y0 + 3, rx - 1, y0 + 4, drl)
        _rect(buf, s, x0 + 2, y0 + 11, x0 + 62, y0 + 15, dark)
        _rect(buf, s, x0 + 27, y0 + 11, x0 + 37, y0 + 14, plate_bg)


def _paint_rear_fascia(buf, s, x0, y0, vid, p_base, sec):
    _bevel_rect(buf, s, x0, y0, x0 + 64, y0 + 16, p_base)
    dark = (20, 22, 26, 255)
    red_lo = (146, 16, 22, 255)
    red_hi = (252, 46, 40, 255)
    red_glow = (255, 118, 98, 255)
    white = (238, 242, 248, 255)
    amb = (248, 162, 24, 255)
    plate_bg = (234, 238, 244, 255)

    # Plate recess common to cars
    _rect(buf, s, x0 + 24, y0 + 6, x0 + 40, y0 + 12, _shade(p_base, 0.72))
    _rect(buf, s, x0 + 26, y0 + 7, x0 + 38, y0 + 11, plate_bg)
    _rect(buf, s, x0 + 26, y0 + 7, x0 + 38, y0 + 8, (42, 86, 164, 255))
    for px_x in (28, 30, 32, 34, 36):
        _px(buf, s, x0 + px_x, y0 + 9, (34, 38, 46, 255))

    if vid == "cv_lamborghini":
        # Full-width black honeycomb rear mesh + twin triple-Y crimson LED taillights + 6-strake carbon diffuser
        _rect(buf, s, x0, y0, x0 + 64, y0 + 10, (16, 18, 22, 255))
        for y in range(y0 + 1, y0 + 9, 2):
            for x in range(x0 + 2, x0 + 62, 2):
                if ((x + y) // 2) % 2 == 0:
                    _px(buf, s, x, y, (46, 50, 58, 255))
        # Twin triple-Y crimson LED taillights
        for tx_base in (x0 + 3, x0 + 43):
            for off in (0, 6, 12):
                cx = tx_base + off + 2
                _line(buf, s, cx - 2, y0 + 2, cx, y0 + 4, red_hi, 1)
                _line(buf, s, cx + 2, y0 + 2, cx, y0 + 4, red_hi, 1)
                _line(buf, s, cx, y0 + 4, cx, y0 + 7, red_glow, 1)
        # Re-stamp compact center license plate inside recess
        _rect(buf, s, x0 + 26, y0 + 6, x0 + 38, y0 + 10, plate_bg)
        # 6-strake aggressive carbon diffuser
        _rect(buf, s, x0, y0 + 10, x0 + 64, y0 + 16, (22, 24, 28, 255))
        for fx in (x0 + 8, x0 + 17, x0 + 26, x0 + 38, x0 + 47, x0 + 56):
            _rect(buf, s, fx, y0 + 10, fx + 2, y0 + 16, (62, 68, 78, 255))
    elif vid == "cv_cybertruck":
        # Brushed stainless tailgate + razor-thin FULL-WIDTH crimson LED light bar + matte-black step bumper
        for x in range(x0, x0 + 64):
            f = 1.0 + 0.03 * math.sin(x * 0.65)
            _rect(buf, s, x, y0, x + 1, y0 + 11, _shade(p_base, f))
        # Continuous razor-thin glowing crimson tail bar edge-to-edge!
        _rect(buf, s, x0, y0 + 2, x0 + 64, y0 + 3, red_lo)
        _rect(buf, s, x0, y0 + 3, x0 + 64, y0 + 5, red_hi)
        _rect(buf, s, x0, y0 + 5, x0 + 64, y0 + 6, red_glow)
        # Matte-black rear step bumper + subtle plate
        _rect(buf, s, x0, y0 + 11, x0 + 64, y0 + 16, (24, 26, 30, 255))
        _rect(buf, s, x0 + 27, y0 + 12, x0 + 37, y0 + 15, plate_bg)
        _rect(buf, s, x0 + 14, y0 + 14, x0 + 50, y0 + 16, (44, 48, 54, 255))
    elif vid == "cv_sport_coupe":
        # Iconic Skyline R34 GT-R QUAD ROUND taillights!
        for cx in (x0 + 7, x0 + 15, x0 + 49, x0 + 57):
            _circle(buf, s, cx, y0 + 5.5, 3.2, dark)
            _circle(buf, s, cx, y0 + 5.5, 2.7, red_hi)
            _circle(buf, s, cx, y0 + 5.5, 1.5, red_glow)
        _rect(buf, s, x0 + 20, y0 + 13, x0 + 44, y0 + 16, dark)
    elif vid == "cv_muscle":
        # Iconic 1969 Charger full-width recessed red taillight bar!
        _rect(buf, s, x0 + 2, y0 + 2, x0 + 62, y0 + 7, dark)
        _rect(buf, s, x0 + 3, y0 + 3, x0 + 61, y0 + 6, red_hi)
        _rect(buf, s, x0 + 22, y0 + 3, x0 + 42, y0 + 6, red_lo)
        for bx in (x0 + 10, x0 + 18, x0 + 46, x0 + 54):
            _rect(buf, s, bx, y0 + 2, bx + 1, y0 + 7, dark)  # signature vertical dividers
        _rect(buf, s, x0 + 1, y0 + 11, x0 + 63, y0 + 14, (220, 228, 238, 255))  # chrome bumper
    elif vid == "cv_supercar":
        # Twin blade LED tailbar + aggressive lower rear diffuser fins!
        _rect(buf, s, x0 + 2, y0 + 2, x0 + 62, y0 + 6, dark)
        _rect(buf, s, x0 + 3, y0 + 3, x0 + 20, y0 + 5, red_hi)
        _rect(buf, s, x0 + 44, y0 + 3, x0 + 61, y0 + 5, red_hi)
        _rect(buf, s, x0 + 22, y0 + 3, x0 + 42, y0 + 5, (42, 46, 52, 255))  # vent grille
        _rect(buf, s, x0 + 6, y0 + 11, x0 + 58, y0 + 16, dark)
        for fx in range(x0 + 14, x0 + 52, 8):
            _rect(buf, s, fx, y0 + 11, fx + 1, y0 + 16, (68, 74, 84, 255))  # diffuser strakes
    elif vid == "cv_delivery_van":
        # Split rear barn doors seam + vertical tall tail lamps + black handles
        _rect(buf, s, x0 + 31, y0, x0 + 33, y0 + 16, dark)
        _rect(buf, s, x0 + 26, y0 + 8, x0 + 29, y0 + 11, dark)
        for lx, rx in ((x0 + 2, x0 + 7), (x0 + 57, x0 + 62)):
            _rect(buf, s, lx, y0 + 2, rx, y0 + 13, red_hi)
            _rect(buf, s, lx + 1, y0 + 8, rx - 1, y0 + 10, white)
    elif vid == "cv_garbage_truck":
        # Full high-vis safety chevron rear tailgate!
        for y in range(y0, y0 + 14):
            for x in range(x0 + 2, x0 + 62):
                dx = abs(x - (x0 + 32))
                stripe = ((dx + (y - y0)) // 4) & 1
                _px(buf, s, x, y, (244, 188, 26, 255) if stripe == 0 else (202, 38, 28, 255))
        _rect(buf, s, x0 + 3, y0 + 12, x0 + 12, y0 + 15, red_hi)
        _rect(buf, s, x0 + 52, y0 + 12, x0 + 61, y0 + 15, red_hi)
    else:
        # Clean wide horizontal sculpted LED taillights
        for lx, rx in ((x0 + 2, x0 + 18), (x0 + 46, x0 + 62)):
            _rect(buf, s, lx, y0 + 2, rx, y0 + 7, dark)
            _rect(buf, s, lx + 1, y0 + 3, rx - 1, y0 + 5, red_hi)
            _rect(buf, s, lx + 1, y0 + 5, rx - 1, y0 + 6, red_glow)
            _rect(buf, s, lx + 2, y0 + 6, lx + 6, y0 + 7, white)
            _rect(buf, s, rx - 6, y0 + 6, rx - 2, y0 + 7, amb)
        _rect(buf, s, x0 + 2, y0 + 13, x0 + 62, y0 + 16, dark)


def _paint_cargo_side(buf, s, x0, y0, vid, p_base, sec, bed_rgb):
    if vid == "cv_box_truck":
        # Crisp white ribbed commercial aluminum box + blue logistics stripe!
        _bevel_rect(buf, s, x0, y0, x0 + 64, y0 + 16, sec)
        for x in range(x0 + 4, x0 + 62, 6):
            _rect(buf, s, x, y0 + 1, x + 1, y0 + 15, _shade(sec, 0.88))
        _rect(buf, s, x0, y0 + 9, x0 + 64, y0 + 12, (46, 108, 188, 255))
        _rect(buf, s, x0, y0 + 14, x0 + 64, y0 + 16, (52, 56, 62, 255))
    elif vid == "cv_delivery_van":
        _bevel_rect(buf, s, x0, y0, x0 + 64, y0 + 16, p_base)
        # Signature courier/express swoosh stripe
        _rect(buf, s, x0, y0 + 10, x0 + 64, y0 + 13, (*sec, 255))
        _rect(buf, s, x0, y0 + 9, x0 + 64, y0 + 10, _shade(sec, 1.25))
        _rect(buf, s, x0 + 16, y0 + 1, x0 + 17, y0 + 15, _shade(p_base, 0.72))  # sliding door seam
        _rect(buf, s, x0 + 18, y0 + 7, x0 + 22, y0 + 8, (28, 30, 34, 255))  # handle
    elif vid == "cv_garbage_truck":
        _bevel_rect(buf, s, x0, y0, x0 + 64, y0 + 16, p_base)
        for x in range(x0 + 8, x0 + 58, 10):
            _rect(buf, s, x, y0 + 2, x + 2, y0 + 14, _shade(p_base, 0.76))
            _rect(buf, s, x + 2, y0 + 2, x + 3, y0 + 14, _shade(p_base, 1.15))
        _rect(buf, s, x0, y0 + 12, x0 + 64, y0 + 15, (*sec, 255))  # safety stripe
    else:
        _bevel_rect(buf, s, x0, y0, x0 + 64, y0 + 16, bed_rgb)
        for x in range(x0 + 4, x0 + 62, 6):
            _rect(buf, s, x, y0 + 1, x + 2, y0 + 15, _shade(bed_rgb, 0.80))


def _paint_hood_graphic(buf, s, x0, y0, vid, p_base, sec):
    _bevel_rect(buf, s, x0, y0, x0 + 64, y0 + 16, _shade(p_base, 1.04))
    if vid == "cv_lamborghini":
        # Sharp twin V-crease sculpted lines + twin carbon hood ducts + gold nose badge
        _line(buf, s, x0 + 12, y0 + 15, x0 + 26, y0 + 1, _shade(p_base, 0.72), 2)
        _line(buf, s, x0 + 52, y0 + 15, x0 + 38, y0 + 1, _shade(p_base, 0.72), 2)
        _line(buf, s, x0 + 14, y0 + 15, x0 + 28, y0 + 1, _shade(p_base, 1.24), 1)
        _line(buf, s, x0 + 50, y0 + 15, x0 + 36, y0 + 1, _shade(p_base, 1.24), 1)
        # Twin carbon hood ducts
        _rect(buf, s, x0 + 18, y0 + 6, x0 + 26, y0 + 11, (20, 22, 26, 255))
        _rect(buf, s, x0 + 38, y0 + 6, x0 + 46, y0 + 11, (20, 22, 26, 255))
        # Gold nose badge
        _rect(buf, s, x0 + 30, y0 + 1, x0 + 34, y0 + 4, (242, 198, 42, 255))
    elif vid == "cv_cybertruck":
        # Subtle brushed stainless-steel longitudinal grain + crisp angular chamfer highlights (zero cartoon stripes)
        for y in range(16):
            for x in range(64):
                grain = 0.96 + 0.06 * (((x * 7 + y * 23) % 11) / 10.0)
                if y < 2 or y > 13:
                    grain += 0.05
                _px(buf, s, x0 + x, y0 + y, _shade(p_base, grain))
        _line(buf, s, x0 + 2, y0 + 1, x0 + 61, y0 + 1, _shade(p_base, 1.18), 1)
        _line(buf, s, x0 + 2, y0 + 14, x0 + 61, y0 + 14, _shade(p_base, 0.84), 1)
    elif vid == "cv_muscle":
        # Twin classic matte-black racing stripes!
        _rect(buf, s, x0 + 22, y0, x0 + 30, y0 + 16, (22, 24, 28, 255))
        _rect(buf, s, x0 + 34, y0, x0 + 42, y0 + 16, (22, 24, 28, 255))
    elif vid == "cv_supercar":
        # Sculpted V-vents + dark center stripe
        _rect(buf, s, x0 + 28, y0, x0 + 36, y0 + 16, (28, 30, 36, 255))
        _rect(buf, s, x0 + 14, y0 + 5, x0 + 22, y0 + 11, (22, 24, 28, 255))
        _rect(buf, s, x0 + 42, y0 + 5, x0 + 50, y0 + 11, (22, 24, 28, 255))
    elif vid == "cv_sport_coupe":
        # R34 NACA hood vent & cooling louvers
        _rect(buf, s, x0 + 18, y0 + 4, x0 + 26, y0 + 9, (22, 26, 32, 255))
        _rect(buf, s, x0 + 38, y0 + 4, x0 + 46, y0 + 9, (22, 26, 32, 255))
    elif vid == "cv_pickup":
        # Aggressive Raptor hood extractor vent
        _rect(buf, s, x0 + 22, y0 + 3, x0 + 42, y0 + 12, (26, 28, 32, 255))
        for y in range(y0 + 4, y0 + 12, 2):
            _rect(buf, s, x0 + 24, y, x0 + 40, y + 1, (54, 58, 66, 255))
    else:
        # Subtle power-dome creases
        _rect(buf, s, x0 + 18, y0 + 2, x0 + 20, y0 + 14, _shade(p_base, 0.84))
        _rect(buf, s, x0 + 44, y0 + 2, x0 + 46, y0 + 14, _shade(p_base, 0.84))


def _paint_door_side(buf, s, x0, y0, vid, p_base, sec, mirror: bool):
    if vid == "cv_cybertruck":
        # Handle-less flat brushed stainless-steel panels + laser-sharp vertical door seam + thick matte-black rocker
        for y in range(16):
            for x in range(64):
                grain = 0.95 + 0.06 * (((x * 13 + y * 3) % 9) / 8.0)
                if y <= 1:
                    grain += 0.12
                elif y >= 11:
                    grain -= 0.08
                _px(buf, s, x0 + x, y0 + y, _shade(p_base, grain))
        # Crisp laser-sharp vertical door seams (no door handles!)
        for sx in (16, 36, 52):
            dx = (63 - sx) if mirror else sx
            _rect(buf, s, x0 + dx, y0, x0 + dx + 1, y0 + 12, _shade(p_base, 0.56))
        # Thick matte-black lower rocker cladding
        _rect(buf, s, x0, y0 + 12, x0 + 64, y0 + 16, (24, 26, 30, 255))
        return
    if vid == "cv_lamborghini":
        # Angular scissor-door crease + deep dark rear aero intake scoop + carbon rocker skirt
        for y in range(16):
            t = y / 15.0
            f = 1.16 - 0.14 * t if t < 0.35 else (1.28 if t < 0.42 else 0.92 - 0.18 * (t - 0.42))
            _rect(buf, s, x0, y0 + y, x0 + 64, y0 + y + 1, _shade(p_base, f))
        # Carbon rocker skirt
        _rect(buf, s, x0, y0 + 13, x0 + 64, y0 + 16, (22, 24, 28, 255))
        # Sharp diagonal scissor-door crease
        sx0, sx1 = (46, 30) if mirror else (18, 34)
        _line(buf, s, x0 + sx0, y0 + 2, x0 + sx1, y0 + 12, _shade(p_base, 0.62), 1)
        # Deep dark rear aero intake scoop
        ix0, ix1 = (6, 22) if mirror else (42, 58)
        _rect(buf, s, x0 + ix0, y0 + 3, x0 + ix1, y0 + 12, (16, 18, 22, 255))
        _line(buf, s, x0 + ix0 + 2, y0 + 11, x0 + ix1 - 2, y0 + 4, (58, 64, 74, 255), 1)
        return
    # Shaded full-length door panel with crisp beltline highlight, seam, door handle & rocker trim
    for y in range(16):
        t = y / 15.0
        if t < 0.22:
            f = 1.15 - 0.10 * (t / 0.22)
        elif t < 0.28:
            f = 1.24
        elif t < 0.72:
            f = 0.99 - 0.16 * ((t - 0.28) / 0.44)
        else:
            f = 0.76 - 0.08 * ((t - 0.72) / 0.28)
        _rect(buf, s, x0, y0 + y, x0 + 64, y0 + y + 1, _shade(p_base, f))
    # Lower side skirt accent line
    _rect(buf, s, x0, y0 + 14, x0 + 64, y0 + 16, (28, 30, 34, 255))
    # Door seam lines
    for sx in (18, 46):
        dx = (63 - sx) if mirror else sx
        _rect(buf, s, x0 + dx, y0 + 1, x0 + dx + 1, y0 + 14, _shade(p_base, 0.65))
    # Handles
    hx = (63 - 38) if mirror else 38
    _rect(buf, s, x0 + hx, y0 + 4, x0 + hx + 5, y0 + 5, (32, 34, 40, 255))
    _rect(buf, s, x0 + hx, y0 + 3, x0 + hx + 5, y0 + 4, (206, 212, 222, 255))
    # Optional sport/livery stripe
    if vid in ("cv_supercar", "cv_muscle", "cv_sport_coupe", "cv_hatchback"):
        _rect(buf, s, x0, y0 + 11, x0 + 64, y0 + 13, (*sec, 255))
    elif vid == "cv_limousine":
        _rect(buf, s, x0, y0 + 4, x0 + 64, y0 + 5, (218, 224, 232, 255))  # pinstripe chrome!
        _rect(buf, s, x0, y0 + 12, x0 + 64, y0 + 13, (218, 224, 232, 255))


def make_key_textures(primary: tuple[int, int, int]) -> tuple[bytes, bytes]:
    def draw_key(sz: int) -> bytes:
        buf = bytearray(sz * sz * 4)
        sc = sz / 16.0
        def r(x0, y0, x1, y1, rgba):
            _rect(buf, sz, int(x0 * sc), int(y0 * sc), int(x1 * sc), int(y1 * sc), rgba)
        # Sleek modern smart key fob!
        r(2, 4, 8, 12, (26, 28, 34, 255))
        r(3, 5, 7, 11, _shade(primary, 1.05))
        r(3, 5, 7, 6, _shade(primary, 1.25))
        r(4, 6, 6, 7, (232, 238, 246, 255))  # lock button
        r(4, 9, 6, 10, (220, 56, 48, 255))   # panic dot
        # Chrome shaft + teeth
        r(8, 7, 14, 9, (196, 204, 214, 255))
        r(8, 7, 14, 8, (242, 246, 252, 255))
        r(11, 9, 12, 11, (162, 170, 182, 255))
        r(13, 9, 14, 12, (162, 170, 182, 255))
        return _encode_png(sz, sz, buf)
    return draw_key(16), draw_key(32)


# ---------------------------------------------------------------------------
# Strict Model Geometry Helpers (clamped to [-15.95, 31.95])
# ---------------------------------------------------------------------------

def _cl(v: float) -> float:
    return round(max(-15.95, min(31.95, v)), 3)


def box(
    x0: float, y0: float, z0: float,
    x1: float, y1: float, z1: float,
    tile: str = "paint",
    tint: bool = False,
    face_tiles: dict[str, str] | None = None,
    rot: dict | None = None,
    face_uv: dict[str, list[float]] | None = None,
    skip_faces: set[str] | None = None,
) -> dict:
    # Ensure proper ordering
    ax0, ax1 = min(x0, x1), max(x0, x1)
    ay0, ay1 = min(y0, y1), max(y0, y1)
    az0, az1 = min(z0, z1), max(z0, z1)
    faces = {}
    for face in ("north", "south", "east", "west", "up", "down"):
        if skip_faces and face in skip_faces:
            continue
        t = (face_tiles or {}).get(face, tile)
        uv = (face_uv or {}).get(face, UV[t])
        fobj: dict = {"texture": "#0", "uv": uv}
        if tint and t in PAINT_TILES:
            fobj["tintindex"] = 0
        faces[face] = fobj
    elem: dict = {
        "from": [_cl(ax0), _cl(ay0), _cl(az0)],
        "to": [_cl(ax1), _cl(ay1), _cl(az1)],
        "faces": faces,
    }
    if rot:
        elem["rotation"] = {
            "angle": round(float(rot["angle"]), 3),
            "axis": rot["axis"],
            "origin": [_cl(rot["origin"][0]), _cl(rot["origin"][1]), _cl(rot["origin"][2])],
            "rescale": False,
        }
    return elem


def plane(
    x0: float, y0: float, z0: float,
    x1: float, y1: float, z1: float,
    tile: str = "paint",
    faces: tuple[str, ...] = ("north", "south"),
    tint: bool = False,
    rot: dict | None = None,
) -> dict:
    """True zero-thickness 2D plane (only 1-2 faces instead of 6!) for windows, liners, handles & trim."""
    all_faces = {"north", "south", "east", "west", "up", "down"}
    skip = all_faces - set(faces)
    return box(x0, y0, z0, x1, y1, z1, tile=tile, tint=tint, rot=rot, skip_faces=skip)


def resolve_z_fighting(elems: list[dict], eps: float = 0.015, step: float = 0.028) -> int:
    """
    Eliminates coplanar overlapping faces among unrotated elements by nudging the smaller
    element's conflicting face outward by `step` (clamped strictly to [-15.95, 31.95]).
    Returns total number of adjustments made.
    """
    adjustments = 0
    unrot = [e for e in elems if "rotation" not in e]

    def vol(e: dict) -> float:
        f, t = e["from"], e["to"]
        return max(0.001, t[0] - f[0]) * max(0.001, t[1] - f[1]) * max(0.001, t[2] - f[2])

    for _pass in range(16):
        changed = False
        for i in range(len(unrot)):
            e1 = unrot[i]
            f1, t1 = e1["from"], e1["to"]
            for j in range(i + 1, len(unrot)):
                e2 = unrot[j]
                f2, t2 = e2["from"], e2["to"]
                for ax in range(3):
                    o1, o2 = (ax + 1) % 3, (ax + 2) % 3
                    ov1 = min(t1[o1], t2[o1]) - max(f1[o1], f2[o1])
                    ov2 = min(t1[o2], t2[o2]) - max(f1[o2], f2[o2])
                    if ov1 <= 0.02 or ov2 <= 0.02:
                        continue
                    small = e2 if vol(e2) <= vol(e1) else e1
                    sf, st = small["from"], small["to"]
                    if abs(f1[ax] - f2[ax]) < eps:
                        # Nudge smaller element's min face outward (negative) if room, else positive
                        if sf[ax] - step >= -15.95:
                            sf[ax] = _cl(sf[ax] - step)
                        else:
                            sf[ax] = _cl(sf[ax] + step)
                        adjustments += 1
                        changed = True
                    elif abs(t1[ax] - t2[ax]) < eps:
                        if st[ax] + step <= 31.95:
                            st[ax] = _cl(st[ax] + step)
                        else:
                            st[ax] = _cl(st[ax] - step)
                        adjustments += 1
                        changed = True
        if not changed:
            break
    return adjustments


def add_smooth_arch(
    elems: list[dict],
    sgn: int,
    hw: float,
    wz: float,
    wy: float,
    r: float,
    tile: str = "paint",
    tint: bool = False,
    width: float = 1.25,
    thick: float = 0.72,
    flare_out: float = 0.25,
) -> None:
    """Thin flush 5-segment curved wheel arch + 2D wheel-well liner (zero chunky box bricks!)."""
    ox = 8.0 + sgn * (hw + flare_out)
    ix = 8.0 + sgn * (hw - width)
    x0, x1 = min(ox, ix), max(ox, ix)
    arch_r = r + 0.55
    seg_len = arch_r * 0.44
    for deg in (-38.0, -19.0, 0.0, 19.0, 38.0):
        rad = math.radians(deg)
        cy = wy + math.cos(rad) * arch_r
        cz = wz + math.sin(rad) * arch_r
        elems.append(_norm_x_rot_box(x0, x1, cy, cz, thick, seg_len, deg, tile, tint))
    # 2D zero-thickness wheel-well inner shadow liner
    lx = 8.0 + sgn * (hw - width - 0.15)
    elems.append(plane(lx, wy - r * 0.15, wz - arch_r, lx, wy + arch_r * 0.92, wz + arch_r,
                       tile="wheel_well", faces=("west", "east")))


def add_mirror_pair(elems: list[dict], hw: float, y: float, z: float, tile: str = "paint_dark", tint: bool = False, w: float = 2.1, h: float = 1.25, d: float = 1.1) -> None:
    """Realistic side mirrors on thin stalks."""
    for sgn in (-1, 1):
        base_x = 8.0 + sgn * hw
        # Stalk
        stalk_x0 = base_x if sgn > 0 else base_x - 0.8
        stalk_x1 = base_x + 0.8 if sgn > 0 else base_x
        elems.append(box(stalk_x0, y - 0.35, z + 0.2, stalk_x1, y + 0.25, z + 0.9, tile="trim"))
        # Mirror housing
        mx0 = base_x + 0.55 if sgn > 0 else base_x - 0.55 - w
        mx1 = base_x + 0.55 + w if sgn > 0 else base_x - 0.55
        elems.append(box(mx0, y, z, mx1, y + h, z + d, tile=tile, tint=tint, face_tiles={"south": "glass_dark"}))


def add_wheel_arch(
    elems: list[dict],
    hw: float,
    cz: float,
    r: float,
    tint: bool,
    arch_tile: str = "paint_dark",
    flare_out: float = 0.85,
    flare_in: float = 0.45,
) -> None:
    """Smooth flush 5-segment curved wheel arch + 2D wheel-well liners (zero chunky box bricks!)."""
    cy = 8.0 + r
    clamped_flare = min(flare_out, 0.36)
    for sgn in (-1, 1):
        add_smooth_arch(elems, sgn, hw, cz, cy, r - 0.12, tile=arch_tile, tint=tint,
                        width=max(1.2, flare_in + 0.85), thick=0.68, flare_out=clamped_flare)


def add_side_body_with_arches(
    elems: list[dict],
    hw: float,
    nose_z: float,
    tail_z: float,
    floor_y: float,
    belt_y: float,
    wheel_zs: list[float],
    wheel_r: float,
    tint: bool,
    arch_tile: str = "paint_dark",
    flare_out: float = 0.82,
    door_tile: str = "paint_door",
) -> None:
    """
    Constructs sculpted full-length side body panels WITH real open 3D wheel-well cavities!
    Zero alpha hacks needed, so factory paint, RGB dye, AND all 10 animated VIP FX wraps work 100%.
    """
    wz_sorted = sorted(wheel_zs)
    arch_half = wheel_r + 0.82
    arch_top = 8.0 + wheel_r * 2.0 + 0.48

    # Inner recessed core chassis running between wheel wells (kept LOW so it NEVER pokes through sloped hoods or open beds!)
    core_hw = hw - 2.6
    core_top = min(belt_y - 3.6, floor_y + 3.0)
    elems.append(box(8 - core_hw, floor_y, nose_z + 0.8, 8 + core_hw, core_top, tail_z - 0.8, tile="trim"))
    # Undercarriage floor pan
    elems.append(box(8 - hw + 0.5, floor_y - 0.35, nose_z + 1.0, 8 + hw - 0.5, floor_y + 0.65, tail_z - 1.0, tile="trim"))

    # Upper continuous beltline shoulder strip above all wheel wells
    top_strip_y0 = max(arch_top, belt_y - 1.9)
    for sgn in (-1, 1):
        sx0 = 8.0 + sgn * hw
        sx1 = 8.0 + sgn * (hw - 2.6)
        # Solid upper body side from nose to tail (never clips wheels!)
        elems.append(box(sx0, top_strip_y0, nose_z, sx1, belt_y, tail_z, tile="paint", tint=tint,
                         face_tiles={"up": "paint_top"}))
        # Subtle lower door/bumper solid spans BEFORE, BETWEEN, and AFTER each wheel well
        spans: list[tuple[float, float]] = []
        cursor = nose_z
        for wz in wz_sorted:
            w_start = max(nose_z, wz - arch_half)
            w_end = min(tail_z, wz + arch_half)
            if w_start - cursor > 0.3:
                spans.append((cursor, w_start))
            cursor = max(cursor, w_end)
        if tail_z - cursor > 0.3:
            spans.append((cursor, tail_z))

        for i, (za, zb) in enumerate(spans):
            # Door spans (middle) get rich door_side graphic for factory OR paint_door for tint!
            is_door = (0 < i < len(spans) - 1) or (len(spans) == 2 and i == 1)
            tile_use = door_tile if is_door else "paint"
            face_uv = None
            if not tint and is_door and door_tile == "paint_door" and (zb - za) > 8.0:
                tile_use = "door_side_l" if sgn < 0 else "door_side_r"
            elems.append(box(sx0, floor_y + 0.2, za, sx1, top_strip_y0 + 0.05, zb,
                             tile=tile_use, tint=tint and tile_use in PAINT_TILES, face_uv=face_uv))
            # Side rocker skirt lip on middle door spans
            if is_door:
                sk_x0 = 8.0 + sgn * (hw + 0.28)
                sk_x1 = 8.0 + sgn * (hw - 0.5)
                elems.append(box(sk_x0, floor_y - 0.25, za - 0.2, sk_x1, floor_y + 1.05, zb + 0.2, tile="trim"))

    # Add sculpted 5-piece octagonal arches at every axle!
    for wz in wz_sorted:
        add_wheel_arch(elems, hw, wz, wheel_r, tint, arch_tile=arch_tile, flare_out=flare_out)


def _norm_x_rot_box(
    x0: float, x1: float,
    cy: float, cz: float,
    y_size: float, z_size: float,
    angle: float,
    tile: str,
    tint: bool,
    face_tiles: dict[str, str] | None = None,
) -> dict:
    """
    Wraps X-axis rotation strictly into Minecraft's universal [-45.0, +45.0] limit
    by swapping Y/Z dimensions and remapping face tiles by ±90 deg — producing the
    exact same 3D geometry and world-facing textures with 100% valid JSON rotations.
    """
    while angle > 180.0:
        angle -= 360.0
    while angle <= -180.0:
        angle += 360.0

    cx = (x0 + x1) * 0.5
    ft = dict(face_tiles) if face_tiles else {}
    while angle > 45.0:
        angle -= 90.0
        y_size, z_size = z_size, y_size
        old_ft = {f: ft.get(f, tile) for f in ("north", "south", "east", "west", "up", "down")}
        ft = {
            "north": old_ft["up"],
            "south": old_ft["down"],
            "up": old_ft["south"],
            "down": old_ft["north"],
            "east": old_ft["east"],
            "west": old_ft["west"],
        }
    while angle < -45.0:
        angle += 90.0
        y_size, z_size = z_size, y_size
        old_ft = {f: ft.get(f, tile) for f in ("north", "south", "east", "west", "up", "down")}
        ft = {
            "south": old_ft["up"],
            "north": old_ft["down"],
            "up": old_ft["north"],
            "down": old_ft["south"],
            "east": old_ft["east"],
            "west": old_ft["west"],
        }

    return box(
        x0, cy - y_size * 0.5, cz - z_size * 0.5,
        x1, cy + y_size * 0.5, cz + z_size * 0.5,
        tile=tile, tint=tint, face_tiles=ft if ft else None,
        rot={"axis": "x", "angle": angle, "origin": [cx, cy, cz]},
    )


def add_angled_panel(
    elems: list[dict],
    x0: float, x1: float,
    y_front: float, z_front: float,
    y_rear: float, z_rear: float,
    thickness: float = 0.85,
    tile: str = "paint_hood",
    tint: bool = False,
    up_tile: str | None = None,
) -> None:
    """Places a clean sloped panel spanning exactly from (y_front, z_front) to (y_rear, z_rear)."""
    dy = y_rear - y_front
    dz = z_rear - z_front
    length = math.sqrt(dy * dy + dz * dz)
    if length < 0.05:
        return
    # Vector (0, 0, dz) rotated around X by +a -> (0, -dz*sin(a), dz*cos(a)).
    angle = math.degrees(math.atan2(-dy, dz))
    cy = (y_front + y_rear) * 0.5
    cz = (z_front + z_rear) * 0.5
    ft = {"up": up_tile} if up_tile else None
    elems.append(_norm_x_rot_box(x0, x1, cy, cz, thickness, length, angle, tile, tint, ft))


def add_pillar_strut(
    elems: list[dict],
    x0: float, x1: float,
    y_bot: float, z_bot: float,
    y_top: float, z_top: float,
    depth: float = 1.0,
    tile: str = "paint_pillar",
    tint: bool = False,
) -> None:
    """Angled A/B/C-pillar connecting (y_bot, z_bot) to (y_top, z_top) with exact math."""
    dy = y_top - y_bot
    dz = z_top - z_bot
    length = math.sqrt(dy * dy + dz * dz)
    if length < 0.05:
        return
    # Vector (0, dy, 0) rotated around X by +a -> (0, dy*cos(a), dy*sin(a)).
    angle = math.degrees(math.atan2(dz, dy))
    cy = (y_bot + y_top) * 0.5
    cz = (z_bot + z_top) * 0.5
    elems.append(_norm_x_rot_box(x0, x1, cy, cz, length, depth, angle, tile, tint))


def add_lamborghini_interior(elems: list[dict], hw: float, floor_y: float, belt_y: float) -> None:
    """Bespoke Aventador SVJ cockpit: carbon dash, gauge hood, paddle shifters, waterfall console, red start flap & bucket seats."""
    in_hw = max(2.2, hw - 2.45)
    # Sculpted cockpit dashboard with carbon TFT dash face
    elems.append(box(8 - in_hw, floor_y + 1.1, 0.7, 8 + in_hw, belt_y - 0.55, 3.0,
                     tile="carbon", face_tiles={"south": "dash"}))
    # Raised driver instrument binnacle hood (left side = driver at X~4.8)
    elems.append(box(3.1, belt_y - 0.65, 1.0, 6.5, belt_y + 0.05, 3.1, tile="carbon"))
    # Steering column stalk + twin metallic/carbon paddle shifters
    elems.append(box(4.45, floor_y + 4.4, 2.35, 5.15, floor_y + 5.1, 3.55, tile="trim"))
    elems.append(box(3.55, floor_y + 4.45, 2.95, 3.9, floor_y + 5.45, 3.15, tile="chrome"))
    elems.append(box(5.7, floor_y + 4.45, 2.95, 6.05, floor_y + 5.45, 3.15, tile="chrome"))
    # Angled fighter-jet carbon waterfall center console + red start-button flip cover + gear selector
    add_angled_panel(elems, 6.95, 9.05, floor_y + 3.85, 2.8, floor_y + 1.85, 5.6, thickness=0.65, tile="carbon")
    elems.append(box(6.95, floor_y + 0.65, 5.0, 9.05, floor_y + 2.35, 10.6, tile="carbon"))
    elems.append(box(7.68, floor_y + 2.35, 5.5, 8.32, floor_y + 2.65, 6.15, tile="taillight_l"))  # red start flap!
    elems.append(box(7.72, floor_y + 2.35, 6.8, 8.28, floor_y + 2.95, 7.65, tile="chrome"))        # selector toggle
    # Sculpted racing bucket seats (cushions, side bolsters, reclined backrest, integrated headrests)
    row_z = 6.8
    for sgn in (-1, 1):
        sx0 = 8.0 + sgn * 1.15
        sx1 = 8.0 + sgn * min(in_hw - 0.3, 5.25)
        bx0, bx1 = min(sx0, sx1), max(sx0, sx1)
        mid_x = (bx0 + bx1) * 0.5
        elems.append(box(bx0 + 0.2, floor_y + 0.75, row_z - 3.3, bx1 - 0.2, floor_y + 1.9, row_z + 1.5, tile="interior"))
        elems.append(box(bx0 - 0.12, floor_y + 0.85, row_z - 3.1, bx0 + 0.45, floor_y + 2.45, row_z + 1.35, tile="carbon"))
        elems.append(box(bx1 - 0.45, floor_y + 0.85, row_z - 3.1, bx1 + 0.12, floor_y + 2.45, row_z + 1.35, tile="carbon"))
        elems.append(box(bx0 + 0.1, floor_y + 1.8, row_z + 0.35, bx1 - 0.1, belt_y + 1.05, row_z + 1.95,
                         tile="interior", rot={"axis": "x", "angle": -12, "origin": [mid_x, floor_y + 1.8, row_z + 1.15]}))
        elems.append(box(mid_x - 1.15, belt_y + 0.95, row_z + 0.95, mid_x + 1.15, belt_y + 2.35, row_z + 2.15, tile="interior"))
    # Flush inner door trim cards with carbon armrests + rear carbon cockpit firewall
    for sgn in (-1, 1):
        dx = 8.0 + sgn * (hw - 2.35)
        ax0, ax1 = min(dx, dx - sgn * 0.55), max(dx, dx - sgn * 0.55)
        elems.append(box(ax0, floor_y + 2.4, 2.6, ax1, floor_y + 3.05, 8.6, tile="carbon"))
    elems.append(box(8 - in_hw, floor_y + 0.75, 11.1, 8 + in_hw, belt_y + 1.6, 11.65, tile="carbon"))


def add_cybertruck_interior(elems: list[dict], hw: float, floor_y: float, belt_y: float) -> None:
    """Bespoke Cybertruck cockpit: architectural 2-tier dash, floating 18.5" screen, cantilevered console & 5-seat cabin."""
    in_hw = max(2.2, hw - 2.45)
    # Wide two-tier architectural dashboard (dark upper pad + light-silver lower trim shelf)
    elems.append(box(8 - in_hw, floor_y + 3.1, -2.0, 8 + in_hw, belt_y - 0.75, 0.25,
                     tile="trim", face_tiles={"south": "trim"}))
    elems.append(box(8 - in_hw, floor_y + 2.15, -1.9, 8 + in_hw, floor_y + 3.1, 0.55,
                     tile="chrome", face_tiles={"south": "chrome"}))
    # Steering column stalk
    elems.append(box(4.45, floor_y + 5.1, -0.5, 5.15, floor_y + 5.75, 0.9, tile="trim"))
    # Floating 18.5" landscape touchscreen tilted slightly on a slim center stem
    elems.append(box(7.65, floor_y + 2.8, 0.05, 8.35, floor_y + 3.8, 0.65, tile="trim"))
    elems.append(box(6.05, floor_y + 3.55, 0.45, 9.95, floor_y + 5.65, 0.78,
                     tile="trim", face_tiles={"south": "dash"},
                     rot={"axis": "x", "angle": -8, "origin": [8.0, floor_y + 4.6, 0.62]}))
    # Cantilevered center console with wireless phone charging tray + padded armrest
    elems.append(box(6.75, floor_y + 0.85, 0.25, 9.25, floor_y + 2.55, 5.6, tile="trim"))
    elems.append(box(6.95, floor_y + 2.55, 0.75, 9.05, floor_y + 2.82, 2.75, tile="carbon"))  # charging pad
    elems.append(box(6.8, floor_y + 2.55, 2.85, 9.2, floor_y + 3.25, 5.55, tile="interior"))  # armrest
    # Two front sculpted minimalist bucket seats (row_z = 3.0)
    for sgn in (-1, 1):
        sx0 = 8.0 + sgn * 1.35
        sx1 = 8.0 + sgn * min(in_hw - 0.25, 5.45)
        bx0, bx1 = min(sx0, sx1), max(sx0, sx1)
        mid_x = (bx0 + bx1) * 0.5
        elems.append(box(bx0 + 0.1, floor_y + 0.9, -0.35, bx1 - 0.1, floor_y + 2.25, 4.4, tile="interior"))
        elems.append(box(bx0, floor_y + 2.15, 3.25, bx1, belt_y + 1.05, 4.75,
                         tile="interior", rot={"axis": "x", "angle": -9, "origin": [mid_x, floor_y + 2.15, 4.0]}))
        elems.append(box(mid_x - 1.15, belt_y + 0.95, 3.75, mid_x + 1.15, belt_y + 2.4, 4.95, tile="interior"))
    # Full-width sculpted rear bench (row_z = 10.5) with angled backrest & twin headrests
    elems.append(box(8 - in_hw + 0.35, floor_y + 0.95, 7.6, 8 + in_hw - 0.35, floor_y + 2.3, 12.1, tile="interior"))
    elems.append(box(8 - in_hw + 0.35, floor_y + 2.15, 10.9, 8 + in_hw - 0.35, belt_y + 0.85, 12.4,
                     tile="interior", rot={"axis": "x", "angle": -8, "origin": [8.0, floor_y + 2.15, 11.65]}))
    for hx in (4.5, 11.5):
        elems.append(box(hx - 1.15, belt_y + 0.75, 11.35, hx + 1.15, belt_y + 2.05, 12.5, tile="interior"))
    # Flush inner door trim cards
    for sgn in (-1, 1):
        dx = 8.0 + sgn * (hw - 2.35)
        ax0, ax1 = min(dx, dx - sgn * 0.5), max(dx, dx - sgn * 0.5)
        elems.append(box(ax0, floor_y + 2.75, 0.2, ax1, floor_y + 3.45, 11.4, tile="trim"))


def add_seats_and_dash(elems: list[dict], hw: float, dash_z: float, seat_zs: list[float], floor_y: float, belt_y: float) -> None:
    """Realistic sculpted interior: dashboard, steering stalk, center console armrest, bolstered bucket seats & door armrests."""
    in_hw = max(2.2, hw - 2.65)
    # Dashboard (tucked cleanly below sloped hood/windshield!)
    elems.append(box(8 - in_hw, floor_y + 1.0, dash_z - 0.6, 8 + in_hw, belt_y - 0.55, dash_z + 1.8,
                     tile="trim", face_tiles={"south": "dash"}))
    # Raised driver instrument cluster hood + steering column stalk
    if in_hw > 3.2:
        elems.append(box(3.3, belt_y - 0.6, dash_z - 0.3, 6.4, belt_y + 0.05, dash_z + 1.65, tile="trim"))
        elems.append(box(4.55, belt_y - 1.55, dash_z + 1.35, 5.1, belt_y - 0.9, dash_z + 2.35, tile="carbon"))
    # Center console tunnel + padded armrest
    if len(seat_zs) > 0 and in_hw > 3.5:
        elems.append(box(7.05, floor_y + 0.6, dash_z + 1.2, 8.95, belt_y - 2.2, max(seat_zs) + 2.2, tile="trim"))
        elems.append(box(7.0, belt_y - 2.25, dash_z + 3.2, 9.0, belt_y - 1.75, min(seat_zs[0] + 2.2, max(seat_zs) + 1.8), tile="interior"))
    # Sculpted bucket seats with side bolsters (2 per row)
    for row_z in seat_zs:
        for sgn in (-1, 1):
            sx0 = 8.0 + sgn * 1.15
            sx1 = 8.0 + sgn * min(in_hw - 0.25, 5.4)
            bx0, bx1 = min(sx0, sx1), max(sx0, sx1)
            mid_x = (bx0 + bx1) * 0.5
            elems.append(box(bx0 + 0.15, floor_y + 0.8, row_z - 3.4, bx1 - 0.15, floor_y + 2.15, row_z + 1.8, tile="interior"))
            elems.append(box(bx0 - 0.05, floor_y + 0.9, row_z - 3.2, bx0 + 0.45, floor_y + 2.55, row_z + 1.5, tile="trim"))
            elems.append(box(bx1 - 0.45, floor_y + 0.9, row_z - 3.2, bx1 + 0.05, floor_y + 2.55, row_z + 1.5, tile="trim"))
            elems.append(box(bx0, floor_y + 2.1, row_z + 0.5, bx1, belt_y + 1.2, row_z + 2.2,
                             tile="interior", rot={"axis": "x", "angle": -10, "origin": [mid_x, floor_y + 2.1, row_z + 1.3]}))
            elems.append(box(mid_x - 1.3, belt_y + 1.1, row_z + 1.1, mid_x + 1.3, belt_y + 2.8, row_z + 2.4, tile="interior"))
    # Inner door armrests
    if len(seat_zs) > 0 and in_hw > 3.5:
        for sgn in (-1, 1):
            dx = 8.0 + sgn * (hw - 2.35)
            ax0, ax1 = min(dx, dx - sgn * 0.48), max(dx, dx - sgn * 0.48)
            elems.append(box(ax0, floor_y + 2.5, dash_z + 1.8, ax1, floor_y + 3.1, max(seat_zs) + 1.2, tile="trim"))


def add_standard_wheel_json(tex_ref: str, radius: float, width: float) -> dict:
    """Solid 6-element octagonal wheel: zero Z-fighting, zero hollow sidewall gaps, crisp deep-dish alloy rim."""
    hw = width / 2.0
    t_off = radius * 0.4142
    rim_r = radius * 0.78
    elems = [
        # Four staggered solid rubber octagon segments (small X inset prevents Z-fighting while keeping solid sidewalls)
        box(8 - hw, 8 - radius, 8 - t_off, 8 + hw, 8 + radius, 8 + t_off, tile="tire"),
        box(8 - hw + 0.04, 8 - t_off, 8 - radius, 8 + hw - 0.04, 8 + t_off, 8 + radius, tile="tire"),
        box(8 - hw + 0.08, 8 - radius, 8 - t_off, 8 + hw - 0.08, 8 + radius, 8 + t_off,
            tile="tire", rot={"angle": 45, "axis": "x", "origin": [8.0, 8.0, 8.0]}),
        box(8 - hw + 0.12, 8 - t_off, 8 - radius, 8 + hw - 0.12, 8 + t_off, 8 + radius,
            tile="tire", rot={"angle": 45, "axis": "x", "origin": [8.0, 8.0, 8.0]}),
        # True square alloy rim disk (never stretched oval!) proud of the rubber sidewall
        box(8 - hw - 0.06, 8 - rim_r, 8 - rim_r, 8 + hw + 0.06, 8 + rim_r, 8 + rim_r,
            face_tiles={"east": "rim", "west": "rim", "north": "trim", "south": "trim", "up": "trim", "down": "trim"}),
        # Crisp center lock / axle cap
        box(8 - hw - 0.18, 8 - radius * 0.18, 8 - radius * 0.18, 8 + hw + 0.18, 8 + radius * 0.18, 8 + radius * 0.18,
            tile="chrome"),
    ]
    resolve_z_fighting(elems)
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
            box(7.1, 4.0, 7.6, 8.9, 12.0, 8.4, tile="chrome", rot={"axis": "y", "angle": 18, "origin": [8.0, 8.0, 8.0]}),
            box(4.0, 7.1, 7.6, 12.0, 8.9, 8.4, tile="chrome", rot={"axis": "x", "angle": 18, "origin": [8.0, 8.0, 8.0]}),
            box(6.9, 6.9, 6.8, 9.1, 9.1, 9.2, tile="gold"),
        ],
    }


def make_beacon_json(tex_ref: str) -> dict:
    return {
        "textures": {"0": tex_ref, "particle": tex_ref},
        "elements": [
            box(2.5, 7.3, 6.8, 13.5, 8.1, 9.2, tile="trim"),
            box(2.8, 8.1, 7.0, 6.6, 9.4, 9.0, tile="amber"),
            box(9.4, 8.1, 7.0, 13.2, 9.4, 9.0, tile="amber"),
            box(6.6, 8.1, 7.1, 9.4, 9.0, 8.9, tile="chrome"),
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


def rig_off(mx: float, my: float, mz: float, scale: float = 2.0) -> tuple[float, float, float]:
    """Exact model-space -> ItemDisplay rig offset conversion scaled proportionally by part scale."""
    k = scale / 16.0
    return (round((8.0 - mx) * k, 4), round((my - 8.0) * k, 4), round((8.0 - mz) * k, 4))


# ---------------------------------------------------------------------------
# 15 Distinct Iconic Real-World Vehicle Builders
# ---------------------------------------------------------------------------

def _build_supercar(tint: bool) -> list[dict]:
    """1. Lamborghini Huracan / Ferrari 488 GTB inspired mid-engine wedge supercar."""
    e: list[dict] = []
    hw = 9.0  # X = [-1, 17]
    nose_z, tail_z = -12.5, 27.5
    floor_y, belt_y, roof_y = 9.1, 15.6, 21.8
    wz_f, wz_r = -5.0, 20.5

    # Build rear/door side body with arches; start nose slightly higher (13.6) so sloped hood & front fender lip sit 100% flush!
    add_side_body_with_arches(e, hw, nose_z + 1.0, tail_z, floor_y, 14.8, [wz_f, wz_r], 3.4, tint, flare_out=0.88)
    # Remove only the two thin horizontal overhang corners ahead of the front wheel arch peak
    e[:] = [el for el in e if not (el["from"][1] >= 14.7 and el["to"][1] <= 15.4 and el["from"][2] < -11.0)]
    # Sculpted rear haunch shoulder rising aggressively over rear wheels
    e.append(box(-1.0, 14.6, 11.2, 1.6, 16.2, tail_z, tile="paint_haunch", tint=tint))
    e.append(box(14.4, 14.6, 11.2, 17.0, 16.2, tail_z, tile="paint_haunch", tint=tint))

    # Low sculpted nose + butter-smooth wedge sloped hood & matching sloped front fenders!
    e.append(box(-1.1, 9.6, nose_z - 0.7, 17.1, 13.8, nose_z + 1.6, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    # Carbon front splitter lip + endplates
    e.append(box(-1.6, 8.9, nose_z - 1.6, 17.6, 9.7, nose_z + 1.4, tile="carbon"))
    e.append(box(-1.6, 9.6, nose_z - 1.4, -1.0, 11.6, nose_z + 0.8, tile="carbon"))
    e.append(box(17.0, 9.6, nose_z - 1.4, 17.6, 11.6, nose_z + 0.8, tile="carbon"))
    # Steeply sloped wedge hood + flush matching sloped fender tops!
    add_angled_panel(e, -0.9, 16.9, 13.7, nose_z + 0.2, 16.0, -0.2, thickness=1.1,
                     tile="paint_hood", tint=tint, up_tile="paint_hood" if tint else "hood_graphic")
    # Recessed lower hood vent
    e.append(box(3.5, 14.5, -8.5, 12.5, 15.1, -5.5, tile="louver"))

    # Aggressive side aero air intakes behind doors!
    for sgn in (-1, 1):
        ix0 = 8.0 + sgn * (hw + 0.1)
        ix1 = 8.0 + sgn * (hw - 0.8)
        e.append(box(ix0, 10.6, 9.5, ix1, 14.6, 15.2, tile="carbon"))
        e.append(box(8.0 + sgn * (hw + 0.22), 11.2, 10.0, 8.0 + sgn * (hw - 0.2), 14.0, 13.5, tile="louver"))

    # Sleek tapered cabin greenhouse (tumblehome X = [0.2, 15.8])
    add_angled_panel(e, 0.8, 15.2, 15.9, -0.6, 21.6, 6.2, thickness=0.35, tile="glass")  # sharply raked windshield!
    add_pillar_strut(e, 0.0, 1.0, 15.8, -0.5, 21.7, 6.2, depth=1.0, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.0, 16.0, 15.8, -0.5, 21.7, 6.2, depth=1.0, tile="paint_pillar", tint=tint)
    # Sculpted curved roof
    e.append(box(0.2, 21.2, 5.8, 15.8, 22.1, 13.5, tile="paint_top", tint=tint,
                 face_tiles={"up": "paint_top" if tint else "roof_detail"}))
    # Louvered mid-engine fastback deck descending to tail!
    add_angled_panel(e, 0.8, 15.2, 21.5, 13.4, 16.5, 26.2, thickness=0.8, tile="carbon", up_tile="louver")
    # Flying buttresses + flush sail panel fillers tucked strictly underneath the slope!
    add_angled_panel(e, -0.6, 1.2, 21.5, 13.2, 16.2, 25.8, thickness=1.2, tile="paint_haunch", tint=tint)
    add_angled_panel(e, 14.8, 16.6, 21.5, 13.2, 16.2, 25.8, thickness=1.2, tile="paint_haunch", tint=tint)
    e.append(box(-0.3, 15.4, 12.2, 1.1, 20.0, 15.6, tile="paint_haunch", tint=tint))
    e.append(box(14.9, 15.4, 12.2, 16.3, 20.0, 15.6, tile="paint_haunch", tint=tint))
    e.append(box(-0.3, 15.4, 15.2, 1.1, 18.4, 19.6, tile="paint_haunch", tint=tint))
    e.append(box(14.9, 15.4, 15.2, 16.3, 18.4, 19.6, tile="paint_haunch", tint=tint))
    # Side windows
    e.append(box(0.35, 15.2, 3.8, 0.7, 20.6, 12.4, tile="glass"))
    e.append(box(15.3, 15.2, 3.8, 15.65, 20.6, 12.4, tile="glass"))

    # Rear fascia, aggressive carbon diffuser & quad exhaust tips
    e.append(box(-1.0, 10.6, tail_z - 1.2, 17.0, 16.2, tail_z + 0.3, tile="paint", tint=tint,
                 face_tiles={"south": "rear_fascia"}))
    e.append(box(-1.2, 9.0, tail_z - 1.0, 17.2, 11.0, tail_z + 0.9, tile="carbon"))
    for ex_x in (3.0, 5.2, 10.8, 13.0):
        e.append(box(ex_x - 0.75, 10.0, tail_z - 0.1, ex_x + 0.75, 11.4, tail_z + 1.3, tile="exhaust"))
    # Sleek swan-neck GT carbon rear wing!
    e.append(box(4.2, 16.0, 24.4, 5.1, 19.3, 25.8, tile="carbon"))
    e.append(box(10.9, 16.0, 24.4, 11.8, 19.3, 25.8, tile="carbon"))
    e.append(box(-1.6, 19.0, 23.8, 17.6, 19.8, 27.6, tile="carbon",
                 rot={"axis": "x", "angle": -9, "origin": [8.0, 19.4, 25.5]}))
    e.append(box(-1.8, 18.2, 23.6, -1.3, 20.7, 27.9, tile="paint_dark", tint=tint))  # wing endplate L
    e.append(box(17.3, 18.2, 23.6, 17.8, 20.7, 27.9, tile="paint_dark", tint=tint))  # wing endplate R

    add_seats_and_dash(e, hw, 1.8, [7.2], floor_y, belt_y)
    add_mirror_pair(e, hw, 16.3, 2.2, tile="carbon")
    return e


def _build_muscle(tint: bool) -> list[dict]:
    """2. 1969 Dodge Charger R/T / Mustang Fastback inspired muscle car with chrome blower!"""
    e: list[dict] = []
    hw = 9.0
    nose_z, tail_z = -12.8, 28.0
    floor_y, belt_y, roof_y = 9.4, 16.8, 23.4
    wz_f, wz_r = -5.2, 20.6

    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_r], 3.5, tint, flare_out=0.78)

    # Long flat sculpted hood with slight rake + dual stripes!
    add_angled_panel(e, -0.8, 16.8, 15.6, nose_z + 0.4, 16.8, 0.2, thickness=1.2,
                     tile="paint_hood", tint=tint, up_tile="paint_hood" if tint else "hood_graphic")
    # Iconic chrome supercharger blower + sleeker butterfly intake scoop!
    e.append(box(5.6, 16.4, -7.2, 10.4, 18.6, -2.0, tile="chrome"))
    e.append(box(6.0, 16.9, -7.8, 10.0, 18.2, -7.0, tile="louver"))
    e.append(box(6.3, 17.2, -8.0, 9.7, 17.9, -7.7, tile="secondary"))  # butterfly intake bar
    # Twin racing stripe overlay strips flush on hood front & trunk
    if not tint:
        e.append(box(5.2, 16.22, nose_z + 0.5, 7.2, 16.58, -7.2, tile="trim"))
        e.append(box(8.8, 16.22, nose_z + 0.5, 10.8, 16.58, -7.2, tile="trim"))
        e.append(box(5.2, 16.95, 23.6, 7.2, 17.28, tail_z - 0.3, tile="trim"))
        e.append(box(8.8, 16.95, 23.6, 10.8, 17.28, tail_z - 0.3, tile="trim"))
    # Recessed iconic Charger quad-headlight grille + chrome bumper!
    e.append(box(-1.1, 11.4, nose_z - 0.6, 17.1, 16.4, nose_z + 1.0, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.5, 9.8, nose_z - 1.3, 17.5, 11.6, nose_z + 0.8, tile="chrome"))
    e.append(box(-1.2, 9.1, nose_z - 1.0, 17.2, 9.9, nose_z + 1.0, tile="trim"))  # lower chin lip

    # Raked windshield + A-pillars + sweeping fastback roof & C-pillars!
    add_angled_panel(e, 0.6, 15.4, 16.9, -0.1, 23.2, 5.2, thickness=0.35, tile="glass")
    add_pillar_strut(e, 0.0, 1.0, 16.7, 0.0, 23.3, 5.2, depth=1.0, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.0, 16.0, 16.7, 0.0, 23.3, 5.2, depth=1.0, tile="paint_pillar", tint=tint)
    e.append(box(0.2, 22.8, 4.9, 15.8, 23.7, 13.8, tile="paint_top", tint=tint))
    # Iconic sweeping fastback rear glass + solid muscular sail panels & wide C-pillars
    add_angled_panel(e, 1.0, 15.0, 23.1, 13.6, 17.2, 24.5, thickness=0.35, tile="glass")
    add_pillar_strut(e, -0.3, 1.5, 16.8, 24.5, 23.3, 13.4, depth=1.35, tile="paint_haunch", tint=tint)
    add_pillar_strut(e, 14.5, 16.3, 16.8, 24.5, 23.3, 13.4, depth=1.35, tile="paint_haunch", tint=tint)
    # Solid Charger fastback sail panels tucked strictly under C-pillar diagonal!
    e.append(box(-0.2, 16.8, 13.4, 1.2, 21.6, 16.2, tile="paint_haunch", tint=tint))
    e.append(box(14.8, 16.8, 13.4, 16.2, 21.6, 16.2, tile="paint_haunch", tint=tint))
    e.append(box(-0.2, 16.8, 15.8, 1.2, 19.6, 19.8, tile="paint_haunch", tint=tint))
    e.append(box(14.8, 16.8, 15.8, 16.2, 19.6, 19.8, tile="paint_haunch", tint=tint))
    # Side glass + B-pillar
    e.append(box(0.4, 17.0, 3.6, 0.7, 22.2, 13.6, tile="glass"))
    e.append(box(15.3, 17.0, 3.6, 15.6, 22.2, 13.6, tile="glass"))
    e.append(box(0.1, 16.8, 10.2, 0.8, 22.8, 11.2, tile="chrome"))
    e.append(box(15.2, 16.8, 10.2, 15.9, 22.8, 11.2, tile="chrome"))

    # Rear deck, ducktail spoiler, full-width red taillight bar, chrome bumper & quad exhaust
    e.append(box(-0.9, 15.8, 23.0, 16.9, 17.2, tail_z, tile="paint_top", tint=tint))
    e.append(box(-1.0, 11.4, tail_z - 1.2, 17.0, 16.8, tail_z + 0.3, tile="paint", tint=tint,
                 face_tiles={"south": "rear_fascia"}))
    e.append(box(-1.4, 9.8, tail_z - 0.8, 17.4, 11.6, tail_z + 1.1, tile="chrome"))
    e.append(box(-0.6, 17.0, tail_z - 1.6, 16.6, 18.8, tail_z + 0.5, tile="trim",
                 rot={"axis": "x", "angle": -20, "origin": [8.0, 17.6, tail_z - 0.6]}))  # ducktail lip
    for ex_x in (2.5, 4.4, 11.6, 13.5):
        e.append(box(ex_x - 0.6, 9.2, tail_z - 0.2, ex_x + 0.6, 10.4, tail_z + 1.4, tile="exhaust"))

    add_seats_and_dash(e, hw, 2.0, [7.8], floor_y, belt_y)
    add_mirror_pair(e, hw, 17.3, 2.4, tile="chrome")
    return e


def _build_sport_coupe(tint: bool) -> list[dict]:
    """3. Nissan Skyline R34 GT-R inspired JDM coupe with intercooler, quad round tails & wing."""
    e: list[dict] = []
    hw = 8.9
    nose_z, tail_z = -12.4, 27.2
    floor_y, belt_y, roof_y = 9.2, 16.5, 22.8
    wz_f, wz_r = -5.0, 20.2

    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_r], 3.4, tint, flare_out=0.82)

    # Sloped R34 hood with twin NACA ducts
    add_angled_panel(e, -0.7, 16.7, 14.8, nose_z + 0.2, 16.6, -0.2, thickness=1.1,
                     tile="paint_hood", tint=tint, up_tile="paint_hood" if tint else "hood_graphic")
    # Aggressive front bumper + big shiny intercooler!
    e.append(box(-1.0, 10.4, nose_z - 0.6, 17.0, 15.2, nose_z + 1.1, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.4, 9.0, nose_z - 1.3, 17.4, 10.4, nose_z + 1.0, tile="carbon"))  # front lip

    # Crisp JDM coupe cabin greenhouse
    add_angled_panel(e, 0.7, 15.3, 16.6, -0.4, 22.6, 4.8, thickness=0.35, tile="glass")
    add_pillar_strut(e, 0.0, 1.0, 16.5, -0.3, 22.7, 4.8, depth=0.95, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.0, 16.0, 16.5, -0.3, 22.7, 4.8, depth=0.95, tile="paint_pillar", tint=tint)
    e.append(box(0.2, 22.2, 4.6, 15.8, 23.1, 14.6, tile="paint_top", tint=tint,
                 face_tiles={"up": "paint_top" if tint else "roof_detail"}))
    add_angled_panel(e, 0.8, 15.2, 22.6, 14.4, 17.0, 21.6, thickness=0.35, tile="glass")
    add_pillar_strut(e, 0.0, 1.2, 16.6, 21.6, 22.7, 14.4, depth=1.15, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 14.8, 16.0, 16.6, 21.6, 22.7, 14.4, depth=1.15, tile="paint_pillar", tint=tint)
    # Solid C-pillar sail corners tucked cleanly underneath slope
    e.append(box(0.0, 16.6, 14.4, 1.1, 20.6, 17.2, tile="paint_pillar", tint=tint))
    e.append(box(14.9, 16.6, 14.4, 16.0, 20.6, 17.2, tile="paint_pillar", tint=tint))
    e.append(box(0.4, 16.7, 3.6, 0.7, 21.8, 14.8, tile="glass"))
    e.append(box(15.3, 16.7, 3.6, 15.6, 21.8, 14.8, tile="glass"))

    # Trunk deck, iconic R34 quad-round taillight fascia & tall GT-R wing!
    e.append(box(-0.9, 15.6, 21.4, 16.9, 17.0, tail_z, tile="paint_top", tint=tint))
    e.append(box(-1.0, 10.6, tail_z - 1.2, 17.0, 16.6, tail_z + 0.3, tile="paint", tint=tint,
                 face_tiles={"south": "rear_fascia"}))
    e.append(box(-1.2, 9.2, tail_z - 0.8, 17.2, 10.8, tail_z + 0.9, tile="carbon"))
    # Single chunky JDM titanium exhaust cannon
    e.append(box(11.6, 9.3, tail_z - 0.2, 13.8, 11.2, tail_z + 1.6, tile="exhaust"))
    # Signature R34 high wing
    e.append(box(1.4, 16.8, 24.4, 2.5, 20.6, 26.8, tile="paint_dark", tint=tint))
    e.append(box(13.5, 16.8, 24.4, 14.6, 20.6, 26.8, tile="paint_dark", tint=tint))
    e.append(box(0.4, 20.2, 24.0, 15.6, 21.0, 27.4, tile="paint_top", tint=tint))
    e.append(box(0.4, 20.0, 23.8, 15.6, 20.4, 24.5, tile="carbon"))  # adjustable flap accent

    add_seats_and_dash(e, hw, 1.8, [7.6], floor_y, belt_y)
    add_mirror_pair(e, hw, 17.0, 2.2, tile="paint_dark", tint=tint)
    return e


def _build_sedan(tint: bool) -> list[dict]:
    """4. BMW M3 E46 inspired crisp 3-box executive sport sedan with angel eyes & quad exhaust."""
    e: list[dict] = []
    hw = 8.9
    nose_z, tail_z = -12.6, 27.6
    floor_y, belt_y, roof_y = 9.4, 16.8, 23.8
    wz_f, wz_r = -5.2, 20.6

    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_r], 3.4, tint, flare_out=0.68)

    # Gently sculpted hood + twin kidney grille fascia
    add_angled_panel(e, -0.7, 16.7, 15.5, nose_z + 0.3, 16.8, -0.6, thickness=1.1,
                     tile="paint_hood", tint=tint, up_tile="paint_hood" if tint else "hood_graphic")
    e.append(box(-1.0, 10.6, nose_z - 0.6, 17.0, 15.8, nose_z + 1.0, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.2, 9.4, nose_z - 1.0, 17.2, 10.8, nose_z + 0.8, tile="trim"))

    # Crisp 4-door 3-box greenhouse with B-pillar
    add_angled_panel(e, 0.6, 15.4, 16.9, -0.8, 23.6, 4.4, thickness=0.35, tile="glass")
    add_pillar_strut(e, 0.0, 1.0, 16.7, -0.7, 23.7, 4.4, depth=0.95, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.0, 16.0, 16.7, -0.7, 23.7, 4.4, depth=0.95, tile="paint_pillar", tint=tint)
    e.append(box(0.2, 23.2, 4.2, 15.8, 24.1, 16.4, tile="paint_top", tint=tint,
                 face_tiles={"up": "paint_top" if tint else "roof_detail"}))
    # Rear window + C-pillars + solid sail corner fillers
    add_angled_panel(e, 0.8, 15.2, 23.6, 16.2, 17.2, 22.0, thickness=0.35, tile="glass")
    add_pillar_strut(e, 0.0, 1.2, 16.8, 22.0, 23.7, 16.2, depth=1.15, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 14.8, 16.0, 16.8, 22.0, 23.7, 16.2, depth=1.15, tile="paint_pillar", tint=tint)
    e.append(box(0.0, 16.8, 16.4, 1.1, 20.8, 18.6, tile="paint_pillar", tint=tint))
    e.append(box(14.9, 16.8, 16.4, 16.0, 20.8, 18.6, tile="paint_pillar", tint=tint))
    # B-pillars & side glass
    e.append(box(0.1, 16.8, 9.8, 0.8, 23.4, 11.0, tile="trim"))
    e.append(box(15.2, 16.8, 9.8, 15.9, 23.4, 11.0, tile="trim"))
    e.append(box(0.4, 17.0, 3.6, 0.7, 22.8, 17.0, tile="glass"))
    e.append(box(15.3, 17.0, 3.6, 15.6, 22.8, 17.0, tile="glass"))
    # Shark-fin roof antenna
    e.append(box(7.6, 24.0, 14.2, 8.4, 25.1, 16.0, tile="paint_dark", tint=tint))

    # Trunk deck, subtle M-lip spoiler, rear fascia & quad exhaust tips
    e.append(box(-0.9, 15.8, 21.8, 16.9, 17.2, tail_z, tile="paint_top", tint=tint))
    e.append(box(-0.6, 17.1, tail_z - 1.1, 16.6, 17.8, tail_z + 0.1, tile="trim"))
    e.append(box(-1.0, 10.6, tail_z - 1.2, 17.0, 16.8, tail_z + 0.3, tile="paint", tint=tint,
                 face_tiles={"south": "rear_fascia"}))
    e.append(box(-1.2, 9.5, tail_z - 0.8, 17.2, 10.9, tail_z + 0.8, tile="trim"))
    for ex_x in (2.8, 4.4, 11.6, 13.2):
        e.append(box(ex_x - 0.55, 9.5, tail_z - 0.1, ex_x + 0.55, 10.6, tail_z + 1.2, tile="exhaust"))

    add_seats_and_dash(e, hw, 1.4, [7.2, 16.2], floor_y, belt_y)
    add_mirror_pair(e, hw, 17.2, 1.8, tile="paint_dark", tint=tint)
    return e


def _build_hatchback(tint: bool) -> list[dict]:
    """5. VW Golf GTI Mk8 inspired sporty hot-hatch with crisp sloped hatch & red accent stripe."""
    e: list[dict] = []
    hw = 8.7
    nose_z, tail_z = -10.8, 23.0
    floor_y, belt_y, roof_y = 9.4, 16.8, 24.4
    wz_f, wz_r = -4.2, 16.6

    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_r], 3.3, tint, flare_out=0.65)

    # Short sporty sloped hood + GTI red-stripe honeycomb fascia!
    add_angled_panel(e, -0.5, 16.5, 15.2, nose_z + 0.2, 16.8, -1.2, thickness=1.1,
                     tile="paint_hood", tint=tint)
    e.append(box(-0.8, 10.4, nose_z - 0.6, 16.8, 15.6, nose_z + 1.0, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.0, 9.3, nose_z - 1.0, 17.0, 10.6, nose_z + 0.8, tile="trim"))

    # Long sporty hatchback greenhouse
    add_angled_panel(e, 0.7, 15.3, 16.9, -1.4, 24.2, 4.0, thickness=0.35, tile="glass")
    add_pillar_strut(e, 0.1, 1.1, 16.7, -1.2, 24.3, 4.0, depth=0.95, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 14.9, 15.9, 16.7, -1.2, 24.3, 4.0, depth=0.95, tile="paint_pillar", tint=tint)
    e.append(box(0.3, 23.8, 3.8, 15.7, 24.7, 19.6, tile="paint_top", tint=tint))
    # Steeply sloped sporty rear hatch glass + black roof spoiler + solid D-pillar corners!
    add_angled_panel(e, 0.9, 15.1, 24.2, 19.5, 17.0, 22.8, thickness=0.35, tile="glass")
    add_pillar_strut(e, 0.1, 1.4, 16.8, 22.6, 24.3, 19.5, depth=1.15, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 14.6, 15.9, 16.8, 22.6, 24.3, 19.5, depth=1.15, tile="paint_pillar", tint=tint)
    e.append(box(0.1, 16.8, 19.6, 1.2, 22.0, 21.8, tile="paint_pillar", tint=tint))
    e.append(box(14.8, 16.8, 19.6, 15.9, 22.0, 21.8, tile="paint_pillar", tint=tint))
    e.append(box(0.2, 24.0, 19.2, 15.8, 25.0, 21.8, tile="trim"))  # GTI roof spoiler!
    # B-pillar & side windows
    e.append(box(0.2, 16.8, 8.6, 0.9, 24.0, 9.8, tile="trim"))
    e.append(box(15.1, 16.8, 8.6, 15.8, 24.0, 9.8, tile="trim"))
    e.append(box(0.45, 17.0, 3.0, 0.75, 23.4, 19.8, tile="glass"))
    e.append(box(15.25, 17.0, 3.0, 15.55, 23.4, 19.8, tile="glass"))

    # Compact hatch rear fascia & twin exhausts
    e.append(box(-0.8, 10.6, tail_z - 1.1, 16.8, 17.0, tail_z + 0.3, tile="paint", tint=tint,
                 face_tiles={"south": "rear_fascia"}))
    e.append(box(-1.0, 9.4, tail_z - 0.8, 17.0, 10.8, tail_z + 0.8, tile="trim"))
    e.append(box(2.8, 9.5, tail_z - 0.1, 4.4, 10.7, tail_z + 1.2, tile="exhaust"))
    e.append(box(11.6, 9.5, tail_z - 0.1, 13.2, 10.7, tail_z + 1.2, tile="exhaust"))

    add_seats_and_dash(e, hw, 0.8, [6.6, 14.8], floor_y, belt_y)
    add_mirror_pair(e, hw, 17.2, 1.4, tile="trim")
    return e


def _build_luxury_suv(tint: bool) -> list[dict]:
    """6. Mercedes-AMG G63 G-Wagon inspired iconic boxy luxury off-roader with spare tire & hood pods."""
    e: list[dict] = []
    hw = 9.2
    nose_z, tail_z = -12.4, 27.6
    floor_y, belt_y, roof_y = 10.6, 18.8, 28.0
    wz_f, wz_r = -5.2, 20.6

    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_r], 3.9, tint,
                              arch_tile="trim", flare_out=1.05)

    # Tall commanding sculpted hood + iconic G-Wagon hood turn-signal pods!
    e.append(box(-1.1, 17.6, nose_z + 0.2, 17.1, 18.9, -0.5, tile="paint_hood", tint=tint))
    e.append(box(-0.6, 18.9, nose_z + 1.2, 0.6, 19.9, nose_z + 3.0, tile="amber"))  # iconic hood pod L
    e.append(box(15.4, 18.9, nose_z + 1.2, 16.6, 19.9, nose_z + 3.0, tile="amber"))  # iconic hood pod R
    # Panamericana grille + square-bezel round LED halo fascia + bash plate!
    e.append(box(-1.3, 12.2, nose_z - 0.6, 17.3, 18.4, nose_z + 1.2, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.8, 10.2, nose_z - 1.5, 17.8, 12.4, nose_z + 0.9, tile="trim"))
    e.append(box(3.0, 10.0, nose_z - 1.4, 13.0, 11.4, nose_z + 0.2, tile="chrome"))  # skid plate

    # Iconic upright G-Wagon cabin + side protective molding strip
    add_angled_panel(e, 0.2, 15.8, 18.8, -0.8, 27.6, 1.4, thickness=0.35, tile="glass")
    add_pillar_strut(e, -0.7, 0.5, 18.7, -0.7, 27.7, 1.4, depth=1.1, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.5, 16.7, 18.7, -0.7, 27.7, 1.4, depth=1.1, tile="paint_pillar", tint=tint)
    e.append(box(-0.6, 27.2, 1.1, 16.6, 28.4, 26.8, tile="paint_top", tint=tint,
                 face_tiles={"up": "paint_top" if tint else "roof_detail"}))
    # Rear upright window + D-pillars
    e.append(box(0.4, 19.0, 26.2, 15.6, 27.0, 26.8, tile="glass"))
    e.append(box(-0.8, 18.8, 25.4, 0.6, 27.6, 27.4, tile="paint_pillar", tint=tint))
    e.append(box(15.4, 18.8, 25.4, 16.8, 27.6, 27.4, tile="paint_pillar", tint=tint))
    # B & C pillars + side privacy glass
    for pz in (8.8, 18.2):
        e.append(box(-0.6, 18.8, pz, 0.3, 27.2, pz + 1.1, tile="trim"))
        e.append(box(15.7, 18.8, pz, 16.6, 27.2, pz + 1.1, tile="trim"))
    e.append(box(-0.3, 19.0, 1.6, 0.1, 26.8, 25.8, tile="glass_dark"))
    e.append(box(15.9, 19.0, 1.6, 16.3, 26.8, 25.8, tile="glass_dark"))
    # Running board side steps + chrome roof rails
    e.append(box(-2.4, 9.8, 0.4, -0.8, 10.6, 15.2, tile="chrome"))
    e.append(box(16.8, 9.8, 0.4, 18.4, 10.6, 15.2, tile="chrome"))
    e.append(box(0.8, 28.4, 2.2, 1.7, 29.4, 25.4, tile="chrome"))
    e.append(box(14.3, 28.4, 2.2, 15.2, 29.4, 25.4, tile="chrome"))
    e.append(box(0.8, 28.8, 7.5, 15.2, 29.3, 8.4, tile="trim"))
    e.append(box(0.8, 28.8, 19.5, 15.2, 29.3, 20.4, tile="trim"))

    # Rear tailgate + iconic hard-shell spare tire cover!
    e.append(box(-1.2, 11.4, tail_z - 1.2, 17.2, 19.0, tail_z + 0.3, tile="paint", tint=tint,
                 face_tiles={"south": "rear_fascia"}))
    e.append(box(-1.6, 10.2, tail_z - 0.8, 17.6, 11.8, tail_z + 1.1, tile="trim"))
    e.append(box(3.2, 14.4, tail_z + 0.2, 12.8, 24.0, tail_z + 2.6, tile="trim"))  # spare tire cover ring
    e.append(box(4.4, 15.6, tail_z + 2.3, 11.6, 22.8, tail_z + 2.9, tile="chrome"))  # polished face

    add_seats_and_dash(e, hw, 1.2, [7.2, 16.5], floor_y, belt_y)
    add_mirror_pair(e, hw, 19.4, 1.2, tile="paint_dark", tint=tint, h=1.8)
    return e


def _build_pickup(tint: bool) -> list[dict]:
    """7. Ford F-150 Raptor inspired crew-cab off-road pickup with hollow bed, chase rack & amber DRLs."""
    e: list[dict] = []
    hw = 9.3
    nose_z, tail_z = -12.6, 28.6
    floor_y, belt_y, roof_y = 10.8, 18.6, 26.8
    wz_f, wz_r = -5.2, 21.6

    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_r], 3.9, tint,
                              arch_tile="trim", flare_out=1.05)

    # Aggressive Raptor hood + blackout grille with 3 amber LEDs + skid plate
    add_angled_panel(e, -1.0, 17.0, 17.8, nose_z + 0.3, 18.6, -1.0, thickness=1.2,
                     tile="paint_hood", tint=tint, up_tile="paint_hood" if tint else "hood_graphic")
    e.append(box(-1.4, 12.0, nose_z - 0.6, 17.4, 18.0, nose_z + 1.2, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.8, 10.2, nose_z - 1.4, 17.8, 12.2, nose_z + 1.0, tile="trim"))
    e.append(box(2.5, 9.8, nose_z - 1.2, 13.5, 11.4, nose_z + 0.4, tile="chrome"))

    # Crew cab greenhouse (-1.0 to 10.6)
    add_angled_panel(e, 0.2, 15.8, 18.6, -1.2, 26.5, 3.0, thickness=0.35, tile="glass")
    add_pillar_strut(e, -0.7, 0.4, 18.5, -1.0, 26.6, 3.0, depth=1.05, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.6, 16.7, 18.5, -1.0, 26.6, 3.0, depth=1.05, tile="paint_pillar", tint=tint)
    e.append(box(-0.5, 26.1, 2.8, 16.5, 27.2, 11.4, tile="paint_top", tint=tint))
    e.append(box(-0.7, 18.6, 10.2, 16.7, 26.6, 11.4, tile="paint", tint=tint))  # back cab bulkhead
    e.append(box(1.5, 19.8, 11.3, 14.5, 25.4, 11.55, tile="glass_dark"))  # rear sliding cab window
    e.append(box(-0.3, 18.8, 2.2, 0.1, 25.8, 10.4, tile="glass"))
    e.append(box(15.9, 18.8, 2.2, 16.3, 25.8, 10.4, tile="glass"))
    # Side step bars
    e.append(box(-2.4, 10.0, 0.0, -1.0, 10.8, 10.8, tile="trim"))
    e.append(box(17.0, 10.0, 0.0, 18.4, 10.8, 10.8, tile="trim"))

    # Hollow corrugated steel pickup bed (11.4..28.6) with wheel-well humps + tailgate + chase rack!
    e.append(box(1.2, 12.6, 11.4, 14.8, 13.6, tail_z - 0.6, tile="bed"))
    e.append(box(1.2, 13.6, 18.2, 3.6, 16.0, 25.0, tile="bed"))  # inner wheel hump L
    e.append(box(12.4, 13.6, 18.2, 14.8, 16.0, 25.0, tile="bed"))  # inner wheel hump R
    # Bed rail caps
    e.append(box(-1.3, 18.4, 11.2, 0.6, 19.1, tail_z, tile="trim"))
    e.append(box(15.4, 18.4, 11.2, 17.3, 19.1, tail_z, tile="trim"))
    # Tailgate + fascia
    e.append(box(-1.2, 11.8, tail_z - 1.2, 17.2, 18.6, tail_z + 0.3, tile="paint", tint=tint,
                 face_tiles={"south": "rear_fascia"}))
    e.append(box(-1.6, 10.4, tail_z - 0.8, 17.6, 12.0, tail_z + 1.0, tile="trim"))
    # Sport chase rack / rollbar with amber roof lights!
    e.append(box(0.0, 19.0, 12.0, 1.1, 26.2, 13.2, tile="trim"))
    e.append(box(14.9, 19.0, 12.0, 16.0, 26.2, 13.2, tile="trim"))
    add_pillar_strut(e, 0.1, 1.0, 19.0, 20.4, 25.8, 13.0, depth=0.95, tile="trim")
    add_pillar_strut(e, 15.0, 15.9, 19.0, 20.4, 25.8, 13.0, depth=0.95, tile="trim")
    e.append(box(0.0, 25.4, 11.8, 16.0, 26.6, 13.2, tile="trim"))
    for lx in (4.0, 7.2, 10.4):
        e.append(box(lx, 26.5, 11.9, lx + 1.6, 27.6, 12.8, tile="amber"))

    add_seats_and_dash(e, hw, 1.0, [6.4], floor_y, belt_y)
    add_mirror_pair(e, hw, 19.2, 1.2, tile="trim", h=1.6)
    return e


def _build_delivery_van(tint: bool) -> list[dict]:
    """8. Mercedes Sprinter inspired European high-roof cargo delivery van."""
    e: list[dict] = []
    hw = 9.0
    nose_z, tail_z = -12.6, 28.4
    floor_y, belt_y, roof_y = 9.8, 17.6, 29.8
    wz_f, wz_r = -5.6, 21.4

    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_r], 3.5, tint,
                              arch_tile="trim", flare_out=0.62)

    # Sloped compact European nose + steep tall Sprinter windshield!
    add_angled_panel(e, -0.8, 16.8, 15.4, nose_z + 0.2, 17.8, -5.8, thickness=1.2, tile="paint_hood", tint=tint)
    e.append(box(-1.0, 10.8, nose_z - 0.6, 17.0, 16.0, nose_z + 1.1, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.4, 9.6, nose_z - 1.2, 17.4, 11.2, nose_z + 0.8, tile="trim"))

    # Steeply raked tall van windshield
    add_angled_panel(e, -0.2, 16.2, 17.7, -6.2, 28.2, 0.2, thickness=0.35, tile="glass")
    add_pillar_strut(e, -0.9, 0.1, 17.6, -6.0, 28.5, 0.2, depth=1.05, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.9, 16.9, 17.6, -6.0, 28.5, 0.2, depth=1.05, tile="paint_pillar", tint=tint)
    # Cab front side windows
    e.append(box(-0.7, 17.6, -2.5, -0.35, 27.0, 2.2, tile="glass"))
    e.append(box(16.35, 17.6, -2.5, 16.7, 27.0, 2.2, tile="glass"))

    # Solid high-roof ribbed cargo body (2.2..28.4) + seamless lower rear barn doors!
    side_tile = "paint" if tint else "cargo_side"
    e.append(box(-1.0, 17.5, 2.2, 17.0, 29.2, tail_z, tile=side_tile, tint=tint,
                 face_tiles={"up": "paint_top", "south": "rear_fascia"}))
    e.append(box(-0.9, 11.2, tail_z - 1.2, 16.9, 17.8, tail_z, tile="paint", tint=tint,
                 face_tiles={"south": "rear_fascia"}))
    # Aerodynamic brow over windshield + roof ribs
    add_angled_panel(e, -0.8, 16.8, 28.0, 0.0, 29.6, 2.6, thickness=1.0, tile="paint_top", tint=tint)
    for rz in (6.5, 12.0, 17.5, 23.0):
        e.append(box(-0.4, 29.2, rz, 16.4, 29.7, rz + 1.0, tile="paint_dark", tint=tint))
    # Rear step bumper
    e.append(box(-1.4, 9.6, tail_z - 0.6, 17.4, 11.2, tail_z + 1.2, tile="trim"))
    e.append(box(-1.0, 11.0, tail_z - 0.1, 17.0, 11.6, tail_z + 1.4, tile="chrome"))  # grip step plate

    add_seats_and_dash(e, hw, -4.0, [0.4], floor_y, belt_y)
    add_mirror_pair(e, hw, 18.6, -3.2, tile="trim", h=2.4)
    return e


def _build_tow_truck(tint: bool) -> list[dict]:
    """9. Ford F-550 Flatbed Wrecker with lengthened car-hauler deck, angled dovetail ramp, headache rack & winch."""
    e: list[dict] = []
    hw = 9.2
    nose_z, tail_z = -13.6, 31.6
    floor_y, belt_y, roof_y = 10.6, 18.4, 26.4
    wz_f, wz_r = -6.8, 23.6

    # Cab section shifted slightly forward (-13.6..6.8) to maximize flatbed deck length!
    add_side_body_with_arches(e, hw, nose_z, 6.8, floor_y, belt_y, [wz_f], 3.8, tint,
                              arch_tile="trim", flare_out=0.95)
    # Heavy chassis frame rails extending back under lengthened flatbed
    e.append(box(3.0, 10.4, 6.2, 5.0, 12.6, tail_z - 1.5, tile="trim"))
    e.append(box(11.0, 10.4, 6.2, 13.0, 12.6, tail_z - 1.5, tile="trim"))
    # Side toolboxes under flatbed ahead of rear axle
    e.append(box(-1.0, 10.4, 7.8, 3.0, 13.8, 16.0, tile="chrome"))
    e.append(box(13.0, 10.4, 7.8, 17.0, 13.8, 16.0, tile="chrome"))

    # Truck cab front fascia, sloped hood, windshield
    add_angled_panel(e, -1.0, 17.0, 17.2, nose_z + 0.3, 18.4, -2.8, thickness=1.2, tile="paint_hood", tint=tint)
    e.append(box(-1.3, 11.4, nose_z - 0.6, 17.3, 17.6, nose_z + 1.1, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.7, 10.0, nose_z - 1.5, 17.7, 12.0, nose_z + 0.9, tile="chrome"))
    add_angled_panel(e, 0.2, 15.8, 18.4, -3.0, 26.2, 0.6, thickness=0.35, tile="glass")
    add_pillar_strut(e, -0.7, 0.4, 18.3, -2.8, 26.3, 0.6, depth=1.05, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.6, 16.7, 18.3, -2.8, 26.3, 0.6, depth=1.05, tile="paint_pillar", tint=tint)
    e.append(box(-0.5, 25.8, 0.4, 16.5, 26.8, 6.8, tile="paint_top", tint=tint))
    e.append(box(-0.7, 18.4, 5.8, 16.7, 26.2, 6.8, tile="paint", tint=tint))
    e.append(box(-0.3, 18.6, 0.2, 0.1, 25.4, 6.0, tile="glass"))
    e.append(box(15.9, 18.6, 0.2, 16.3, 25.4, 6.0, tile="glass"))

    # Headache rack behind cab with hazard stripes & work lights!
    e.append(box(-1.2, 13.8, 6.9, 17.2, 24.4, 7.9, tile="trim"))
    e.append(box(-0.4, 22.8, 7.7, 16.4, 24.2, 8.2, tile="hazard"))
    e.append(box(2.0, 24.4, 7.0, 4.0, 25.6, 7.9, tile="amber"))
    e.append(box(12.0, 24.4, 7.0, 14.0, 25.6, 7.9, tile="amber"))

    # Lengthened hydraulic diamond-plate flatbed deck (z = 7.4..29.0) + side rails + winch drum + dovetail ramp!
    e.append(box(-1.6, 13.6, 7.4, 17.6, 14.8, 29.0, tile="bed"))
    e.append(box(-1.9, 14.2, 7.4, -0.9, 15.6, 29.0, tile="secondary"))
    e.append(box(16.9, 14.2, 7.4, 17.9, 15.6, 29.0, tile="secondary"))
    e.append(box(5.6, 14.8, 8.4, 10.4, 17.8, 11.0, tile="chrome"))  # winch drum
    e.append(box(7.4, 14.8, 11.0, 8.6, 15.2, 26.8, tile="chrome"))  # tow cable
    # Angled rear dovetail loading ramp
    add_angled_panel(e, -1.6, 17.6, 14.2, 28.8, 11.4, tail_z, thickness=1.0, tile="bed", up_tile="hazard")
    # Rear taillight bar
    e.append(box(-1.6, 11.0, tail_z - 1.2, 17.6, 12.6, tail_z + 0.1, tile="rear_fascia"))

    add_seats_and_dash(e, hw, -0.8, [3.2], floor_y, belt_y)
    add_mirror_pair(e, hw, 19.2, -1.0, tile="chrome", h=2.2)
    return e


def _build_box_truck(tint: bool) -> list[dict]:
    """10. Isuzu NPR Cab-Over Box Truck with flat-front nose, wind deflector & ribbed aluminum box."""
    e: list[dict] = []
    hw = 9.0
    nose_z, tail_z = -12.6, 29.8
    floor_y, belt_y = 10.6, 18.2
    wz_f, wz_r = -6.8, 22.8

    # Cab-over front section (-12.6..1.8)
    add_side_body_with_arches(e, hw, nose_z, 1.8, floor_y, belt_y, [wz_f], 3.8, tint, arch_tile="trim", flare_out=0.72)
    # Heavy chassis frame rails under cargo box
    e.append(box(2.8, 10.6, 1.4, 5.0, 13.2, tail_z - 0.8, tile="trim"))
    e.append(box(11.0, 10.6, 1.4, 13.2, 13.2, tail_z - 0.8, tile="trim"))
    e.append(box(-0.6, 10.6, 4.0, 3.0, 13.4, 11.5, tile="chrome"))  # saddle fuel tank L
    e.append(box(13.0, 10.6, 4.0, 16.6, 13.4, 11.5, tile="chrome"))  # saddle fuel tank R

    # Authentic Isuzu flat cab-over front fascia & steep windshield!
    e.append(box(-1.2, 11.8, nose_z - 0.5, 17.2, 18.2, nose_z + 1.2, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.5, 10.2, nose_z - 1.2, 17.5, 12.0, nose_z + 0.9, tile="trim"))
    add_angled_panel(e, -0.5, 16.5, 18.2, nose_z + 0.0, 25.4, nose_z + 3.0, thickness=0.35, tile="glass")
    add_pillar_strut(e, -1.1, 0.0, 18.0, nose_z + 0.1, 25.5, nose_z + 3.0, depth=1.0, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 16.0, 17.1, 18.0, nose_z + 0.1, 25.5, nose_z + 3.0, depth=1.0, tile="paint_pillar", tint=tint)
    e.append(box(-1.0, 25.0, nose_z + 2.8, 17.0, 26.0, 1.8, tile="paint_top", tint=tint))
    e.append(box(-0.8, 18.2, -9.2, -0.4, 25.0, 0.4, tile="glass"))
    e.append(box(16.4, 18.2, -9.2, 16.8, 25.0, 0.4, tile="glass"))
    # Aerodynamic roof wind deflector fairing!
    add_angled_panel(e, -0.6, 16.6, 25.8, -8.5, 31.4, 1.6, thickness=0.8, tile="paint_top", tint=tint)

    # Massive ribbed commercial aluminum cargo box! (untinted white/secondary so livery looks authentic!)
    e.append(box(-2.0, 13.2, 1.8, 18.0, 31.2, tail_z, tile="cargo_side",
                 face_tiles={"up": "secondary", "north": "secondary", "south": "bed", "down": "trim"}))
    # Aluminum corner frame rails
    e.append(box(-2.2, 13.0, 1.6, 18.2, 14.0, tail_z + 0.2, tile="chrome"))
    e.append(box(-2.2, 30.6, 1.6, 18.2, 31.6, tail_z + 0.2, tile="chrome"))
    # Rear step bumper + mudflaps + taillights
    e.append(box(-1.8, 10.2, tail_z - 0.5, 17.8, 12.2, tail_z + 1.0, tile="trim"))
    e.append(box(-1.4, 11.4, tail_z - 0.2, 17.4, 13.0, tail_z + 1.2, tile="rear_fascia"))

    add_seats_and_dash(e, hw, -10.8, [-4.2], floor_y, belt_y)
    add_mirror_pair(e, hw, 19.6, -10.4, tile="chrome", w=1.5, h=3.0)
    return e


def _build_limousine(tint: bool) -> list[dict]:
    """11. Mercedes-Maybach / Lincoln Town Car Stretch VIP Limousine (strictly inside [-15.95, 31.95])."""
    e: list[dict] = []
    hw = 8.8
    nose_z, tail_z = -15.0, 31.0  # Max clean length inside [-15.95, 31.95]!
    floor_y, belt_y, roof_y = 9.2, 16.2, 22.8
    wz_f, wz_r = -7.8, 24.4

    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_r], 3.3, tint, flare_out=0.62)

    # Elegant long luxury hood + Maybach chrome grille!
    add_angled_panel(e, -0.6, 16.6, 15.2, nose_z + 0.2, 16.2, -3.6, thickness=1.1, tile="paint_hood", tint=tint)
    e.append(box(-0.9, 10.4, nose_z - 0.6, 16.9, 15.4, nose_z + 1.0, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.1, 9.2, nose_z - 0.9, 17.1, 10.6, nose_z + 0.8, tile="chrome"))  # chrome lower trim
    # Hood ornament!
    e.append(box(7.8, 15.6, nose_z + 0.6, 8.2, 17.0, nose_z + 1.0, tile="chrome"))

    # Stretched luxury cabin with chrome B/C/D pillars & dark privacy opera glass!
    add_angled_panel(e, 0.7, 15.3, 16.3, -3.8, 22.6, 1.4, thickness=0.35, tile="glass")
    add_pillar_strut(e, 0.1, 1.1, 16.1, -3.6, 22.7, 1.4, depth=0.95, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 14.9, 15.9, 16.1, -3.6, 22.7, 1.4, depth=0.95, tile="paint_pillar", tint=tint)
    e.append(box(0.2, 22.2, 1.2, 15.8, 23.1, 21.8, tile="paint_top", tint=tint,
                 face_tiles={"up": "paint_top" if tint else "roof_detail"}))
    add_angled_panel(e, 0.9, 15.1, 22.6, 21.6, 16.6, 26.2, thickness=0.35, tile="glass_dark")
    add_pillar_strut(e, 0.1, 1.4, 16.2, 26.2, 22.7, 21.6, depth=1.2, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 14.6, 15.9, 16.2, 26.2, 22.7, 21.6, depth=1.2, tile="paint_pillar", tint=tint)
    # Chrome limousine pillar dividers & privacy windows
    for pz in (4.8, 12.2, 18.0):
        e.append(box(0.1, 16.2, pz, 0.9, 22.6, pz + 1.0, tile="chrome"))
        e.append(box(15.1, 16.2, pz, 15.9, 22.6, pz + 1.0, tile="chrome"))
    e.append(box(0.4, 16.4, 0.6, 0.7, 22.0, 4.8, tile="glass"))
    e.append(box(15.3, 16.4, 0.6, 15.6, 22.0, 4.8, tile="glass"))
    e.append(box(0.4, 16.4, 5.6, 0.7, 22.0, 22.4, tile="glass_dark"))
    e.append(box(15.3, 16.4, 5.6, 15.6, 22.0, 22.4, tile="glass_dark"))
    # Chrome window sill trim line
    e.append(box(-0.9, 15.9, -3.5, -0.5, 16.4, 26.2, tile="chrome"))
    e.append(box(16.5, 15.9, -3.5, 16.9, 16.4, 26.2, tile="chrome"))

    # Long rear trunk & luxury fascia
    e.append(box(-0.8, 15.2, 25.8, 16.8, 16.4, tail_z, tile="paint_top", tint=tint))
    e.append(box(-0.9, 10.6, tail_z - 1.0, 16.9, 16.2, tail_z + 0.3, tile="paint", tint=tint,
                 face_tiles={"south": "rear_fascia"}))
    e.append(box(-1.1, 9.4, tail_z - 0.8, 17.1, 10.8, tail_z + 0.8, tile="chrome"))

    add_seats_and_dash(e, hw, -2.0, [2.6, 11.4, 19.6], floor_y, belt_y)
    add_mirror_pair(e, hw, 16.6, -1.6, tile="paint_dark", tint=tint)
    return e


def _build_sportbike(tint: bool) -> list[dict]:
    """12. Ducati Panigale V4 inspired Italian superbike — sleek flowing lines, trellis frame & gold forks."""
    e: list[dict] = []
    # Compact silver/dark engine block & lower carbon belly pan
    e.append(box(6.1, 10.6, 2.2, 9.9, 14.6, 10.2, tile="trim"))
    e.append(box(5.9, 11.4, 4.0, 6.2, 13.8, 8.2, tile="chrome"))   # exposed clutch cover L
    e.append(box(9.8, 11.4, 4.0, 10.1, 13.8, 8.2, tile="chrome"))  # exposed engine cover R
    e.append(box(6.2, 9.8, 1.2, 9.8, 10.8, 10.4, tile="carbon"))   # aero belly pan

    # Exposed Ducati tubular red/chrome trellis frame struts connecting steering head to swingarm!
    add_angled_panel(e, 5.7, 6.2, 17.8, 0.2, 14.4, 10.6, thickness=0.75, tile="paint", tint=tint)
    add_angled_panel(e, 9.8, 10.3, 17.8, 0.2, 14.4, 10.6, thickness=0.75, tile="paint", tint=tint)

    # Flowing front aero fairing & nose cowl (continuous smooth silhouette!)
    e.append(box(5.5, 13.8, -3.4, 10.5, 17.6, 2.6, tile="paint", tint=tint,
                 rot={"axis": "x", "angle": -18, "origin": [8.0, 15.6, -0.4]}))
    # Side fairing blades overlapping nose into belly pan
    e.append(box(5.1, 11.2, -1.8, 5.8, 16.0, 4.8, tile="paint_dark", tint=tint))
    e.append(box(10.2, 11.2, -1.8, 10.9, 16.0, 4.8, tile="paint_dark", tint=tint))
    # Aggressive twin LED eyes & DRL nose intake
    e.append(box(5.7, 15.2, -4.0, 7.3, 16.3, -3.2, tile="headlight_l"))
    e.append(box(8.7, 15.2, -4.0, 10.3, 16.3, -3.2, tile="headlight_r"))
    e.append(box(7.3, 14.9, -3.9, 8.7, 16.0, -3.3, tile="louver"))
    # Raked racing bubble windscreen
    add_angled_panel(e, 6.2, 9.8, 17.6, -2.6, 21.8, 1.4, thickness=0.28, tile="glass")
    # Panigale V4 carbon aero winglets!
    e.append(box(3.5, 14.6, -1.4, 5.4, 15.3, 0.8, tile="carbon"))
    e.append(box(10.6, 14.6, -1.4, 12.5, 15.3, 0.8, tile="carbon"))

    # Smooth sculpted fuel tank seamlessly flowing into rider saddle
    e.append(box(5.6, 16.0, 1.4, 10.4, 18.8, 8.4, tile="paint_top", tint=tint))
    e.append(box(5.9, 18.4, 2.6, 10.1, 19.3, 7.2, tile="paint_top", tint=tint))
    add_angled_panel(e, 5.9, 10.1, 18.6, 6.8, 16.6, 9.6, thickness=1.4, tile="paint_top", tint=tint)

    # Low stepped leather racing saddle + sleek upswept superbike tail cowl tucked cleanly into saddle!
    e.append(box(6.3, 14.8, 8.4, 9.7, 16.2, 14.4, tile="interior"))
    add_angled_panel(e, 5.9, 10.1, 15.8, 12.6, 17.3, 20.6, thickness=1.75, tile="paint", tint=tint)
    e.append(box(6.4, 16.3, 19.8, 9.6, 17.7, 21.0, tile="taillight_l"))  # sharp LED tailbar

    # Gold anodized inverted Ohlins front forks cleanly touching front axle (-5.8, 11.4)!
    add_pillar_strut(e, 5.8, 6.6, 11.2, -5.8, 18.8, -1.4, depth=0.85, tile="gold")
    add_pillar_strut(e, 9.4, 10.2, 11.2, -5.8, 18.8, -1.4, depth=0.85, tile="gold")
    # Curved carbon front fender & rear hugger
    add_angled_panel(e, 6.6, 9.4, 14.6, -8.4, 15.4, -3.4, thickness=0.6, tile="carbon")
    add_angled_panel(e, 6.6, 9.4, 15.2, 14.0, 15.8, 18.2, thickness=0.55, tile="carbon")

    # Rear aluminum swingarm cleanly meeting rear axle (18.2, 11.4)
    e.append(box(6.0, 10.7, 10.0, 6.8, 12.1, 18.4, tile="chrome"))
    e.append(box(9.2, 10.7, 10.0, 10.0, 12.1, 18.4, tile="chrome"))
    # Sleek titanium exhaust canisters angled gently upward
    add_angled_panel(e, 10.1, 11.3, 10.6, 9.2, 12.6, 18.0, thickness=1.25, tile="chrome")
    add_angled_panel(e, 4.7, 5.9, 10.6, 9.2, 12.6, 18.0, thickness=1.25, tile="chrome")
    e.append(box(10.1, 12.0, 17.8, 11.3, 13.4, 18.7, tile="exhaust"))
    e.append(box(4.7, 12.0, 17.8, 5.9, 13.4, 18.7, tile="exhaust"))
    # Clip-on handlebars + brake/clutch levers
    e.append(box(3.4, 17.6, -1.6, 6.4, 18.4, -0.8, tile="trim"))
    e.append(box(9.6, 17.6, -1.6, 12.6, 18.4, -0.8, tile="trim"))
    return e


def _build_garbage_truck(tint: bool) -> list[dict]:
    """13. Mack LR Rear-Loader Garbage Compactor with low-entry cab, ribbed body & angled rear hopper."""
    e: list[dict] = []
    hw = 9.2
    nose_z, tail_z = -12.6, 30.8
    floor_y, belt_y = 10.6, 18.8
    wz_f, wz_m, wz_r = -6.8, 16.5, 24.5

    # Low-entry cab-over (-12.6..2.2)
    add_side_body_with_arches(e, hw, nose_z, 2.2, floor_y, belt_y, [wz_f], 3.9, tint, arch_tile="trim", flare_out=0.8)
    e.append(box(-1.3, 11.6, nose_z - 0.5, 17.3, 18.6, nose_z + 1.2, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.6, 10.2, nose_z - 1.3, 17.6, 12.0, nose_z + 0.9, tile="trim"))
    add_angled_panel(e, -0.6, 16.6, 18.6, nose_z + 0.0, 26.8, nose_z + 3.0, thickness=0.35, tile="glass")
    add_pillar_strut(e, -1.2, -0.1, 18.4, nose_z + 0.1, 26.9, nose_z + 3.0, depth=1.05, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 16.1, 17.2, 18.4, nose_z + 0.1, 26.9, nose_z + 3.0, depth=1.05, tile="paint_pillar", tint=tint)
    e.append(box(-1.1, 26.4, nose_z + 2.8, 17.1, 27.6, 2.2, tile="paint_top", tint=tint))
    e.append(box(-0.9, 18.6, -9.2, -0.5, 26.2, 0.8, tile="glass"))
    e.append(box(16.5, 18.6, -9.2, 16.9, 26.2, 0.8, tile="glass"))

    # Underbody chassis rails & tandem rear axle backing
    e.append(box(2.6, 10.6, 2.0, 13.4, 13.2, 28.0, tile="trim"))

    # Sculpted ribbed green compactor body! (no overlap z-fighting!)
    comp_side = "paint" if tint else "cargo_side"
    e.append(box(-1.6, 13.2, 2.2, 17.6, 30.6, 23.6, tile=comp_side, tint=tint,
                 face_tiles={"up": "paint_top", "north": "paint_dark"}))
    # Horizontal safety stripe slightly proud to prevent z-fighting
    e.append(box(-1.85, 14.0, 2.15, -1.52, 15.6, 23.65, tile="secondary"))
    e.append(box(17.52, 14.0, 2.15, 17.85, 15.6, 23.65, tile="secondary"))
    # Vertical structural reinforcement ribs on both sides
    for rz in (6.5, 12.0, 17.5):
        e.append(box(-2.05, 13.8, rz, -1.52, 30.0, rz + 1.0, tile="paint_dark", tint=tint))
        e.append(box(17.52, 13.8, rz, 18.05, 30.0, rz + 1.0, tile="paint_dark", tint=tint))
    # Rear tandem fender mudguard arches
    for sgn in (-1, 1):
        fx0 = 8.0 + sgn * 9.9
        fx1 = 8.0 + sgn * 8.2
        e.append(box(fx0, 12.6, 12.4, fx1, 13.4, 28.4, tile="trim"))

    # Tapered angled rear compactor hopper + hydraulic cylinders + hazard tailgate!
    e.append(box(-1.4, 12.4, 23.6, 17.4, 26.2, tail_z - 1.2, tile="trim", face_tiles={"south": "rear_fascia"}))
    add_angled_panel(e, -1.4, 17.4, 30.2, 23.4, 25.0, tail_z - 0.6, thickness=1.4, tile="trim")
    # Chrome hydraulic lift rams
    add_pillar_strut(e, -1.8, -0.9, 14.8, 24.4, 25.2, 28.8, depth=0.9, tile="chrome")
    add_pillar_strut(e, 16.9, 17.8, 14.8, 24.4, 25.2, 28.8, depth=0.9, tile="chrome")
    # Rear rider step bar & chrome grab handles
    e.append(box(-1.6, 11.4, 27.6, 17.6, 12.6, tail_z + 0.6, tile="chrome"))
    e.append(box(-1.8, 12.6, tail_z - 0.8, -1.1, 21.0, tail_z - 0.1, tile="chrome"))
    e.append(box(17.1, 12.6, tail_z - 0.8, 17.8, 21.0, tail_z - 0.1, tile="chrome"))

    add_seats_and_dash(e, hw, -10.8, [-4.2], floor_y, belt_y)
    add_mirror_pair(e, hw, 20.0, -10.4, tile="chrome", w=1.5, h=3.2)
    return e


def _build_dump_truck(tint: bool) -> list[dict]:
    """14. Peterbilt 389 6x6 Long-Nose Dump Truck with tall chrome grille & twin vertical exhaust stacks!"""
    e: list[dict] = []
    hw = 8.4
    nose_z, tail_z = -14.2, 30.6
    floor_y, belt_y = 11.0, 19.2
    wz_f, wz_m, wz_r = -8.8, 17.5, 25.5

    # Heavy chassis frame + chrome saddle fuel tanks
    e.append(box(2.8, 10.8, nose_z + 2.0, 13.2, 13.6, tail_z - 1.2, tile="trim"))
    e.append(box(-1.2, 10.8, 2.2, 2.8, 14.2, 9.6, tile="chrome"))
    e.append(box(13.2, 10.8, 2.2, 17.2, 14.2, 9.6, tile="chrome"))

    # Iconic Peterbilt long-nose hood + tall chrome radiator grille + twin chrome bumper!
    e.append(box(1.4, 13.2, nose_z + 0.4, 14.6, 19.4, -3.6, tile="paint_hood", tint=tint))
    e.append(box(1.2, 12.0, nose_z - 0.4, 14.8, 19.6, nose_z + 1.4, tile="chrome",
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.6, 10.4, nose_z - 1.2, 17.6, 12.6, nose_z + 0.8, tile="chrome"))
    # Round classic outboard pod headlights + square fenders over front axle!
    e.append(box(-1.8, 13.6, nose_z + 0.8, 1.4, 16.0, nose_z + 2.8, tile="chrome",
                 face_tiles={"north": "headlight_l"}))
    e.append(box(14.6, 13.6, nose_z + 0.8, 17.8, 16.0, nose_z + 2.8, tile="chrome",
                 face_tiles={"north": "headlight_r"}))
    add_wheel_arch(e, 9.2, wz_f, 4.0, tint, arch_tile="paint_dark", flare_out=0.8)

    # Classic tall conventional semi cab (-3.8..4.6)
    e.append(box(-0.6, 13.4, -3.8, 16.6, 19.4, 4.6, tile="paint", tint=tint))
    e.append(box(0.0, 19.4, -3.6, 16.0, 26.2, -3.0, tile="glass"))  # upright split semi windshield!
    e.append(box(7.7, 19.4, -3.7, 8.3, 26.2, -2.9, tile="chrome"))  # windshield center bar
    e.append(box(-0.6, 19.2, -3.8, 0.4, 26.4, -2.6, tile="paint_pillar", tint=tint))
    e.append(box(15.6, 19.2, -3.8, 16.6, 26.4, -2.6, tile="paint_pillar", tint=tint))
    e.append(box(-0.6, 26.0, -4.0, 16.6, 27.2, 4.8, tile="paint_top", tint=tint))
    e.append(box(-0.8, 25.6, -4.8, 16.8, 26.6, -3.4, tile="chrome"))  # sun visor
    for lx in (2.4, 5.2, 7.6, 10.0, 12.8):
        e.append(box(lx, 27.1, -3.2, lx + 0.9, 27.8, -2.2, tile="amber"))  # classic 5 roof clearance lights!
    e.append(box(-0.6, 19.2, 3.6, 16.6, 26.4, 4.8, tile="paint", tint=tint))
    e.append(box(-0.4, 19.4, -2.6, 0.0, 25.6, 3.6, tile="glass"))
    e.append(box(16.0, 19.4, -2.6, 16.4, 25.6, 3.6, tile="glass"))

    # Twin iconic vertical chrome exhaust stacks behind cab!
    for ex_x in (-1.7, 16.7):
        e.append(box(ex_x, 14.0, 3.4, ex_x + 1.1, 30.8, 4.5, tile="chrome"))
        e.append(box(ex_x, 30.4, 3.6, ex_x + 1.1, 31.4, 4.9, tile="exhaust"))

    # Rear tandem mudguard fenders (dump bed itself is exported as articulated dump_bed.json!)
    for sgn in (-1, 1):
        fx0 = 8.0 + sgn * 9.9
        fx1 = 8.0 + sgn * 8.2
        e.append(box(fx0, 13.0, 13.0, fx1, 13.8, 29.8, tile="trim"))

    add_seats_and_dash(e, hw, -2.6, [1.8], floor_y, belt_y)
    add_mirror_pair(e, hw, 20.6, -2.6, tile="chrome", w=1.4, h=3.2)
    return e


def _build_dump_bed(tint: bool) -> list[dict]:
    """Articulated dump bed shifted so its rear hinge pivot (mx=8.0, my=13.8, mz=26.5) sits at model origin (8,8,8)."""
    tail_z = 30.6
    dy = 8.0 - 13.8
    dz = 8.0 - 26.5
    e: list[dict] = []
    e.append(box(-1.8, 13.6 + dy, 5.8 + dz, 17.8, 15.0 + dy, tail_z + dz, tile="bed"))
    e.append(box(-1.8, 15.0 + dy, 5.8 + dz, -0.3, 26.4 + dy, tail_z + dz, tile="paint", tint=tint))
    e.append(box(16.3, 15.0 + dy, 5.8 + dz, 17.8, 26.4 + dy, tail_z + dz, tile="paint", tint=tint))
    e.append(box(-1.8, 15.0 + dy, 5.8 + dz, 17.8, 26.4 + dy, 7.2 + dz, tile="paint_dark", tint=tint))
    add_angled_panel(e, -1.8, 17.8, 26.6 + dy, 1.2 + dz, 26.2 + dy, 6.2 + dz, thickness=1.0, tile="paint_dark", tint=tint)
    e.append(box(-1.8, 15.0 + dy, tail_z - 1.4 + dz, 17.8, 26.0 + dy, tail_z + 0.2 + dz, tile="secondary",
                 face_tiles={"south": "rear_fascia"}))
    for rz in (10.5, 16.0, 21.5, 26.8):
        e.append(box(-2.25, 15.0 + dy, rz + dz, -1.72, 26.4 + dy, rz + 1.1 + dz, tile="trim"))
        e.append(box(17.72, 15.0 + dy, rz + dz, 18.25, 26.4 + dy, rz + 1.1 + dz, tile="trim"))
    return e


def _build_speedboat(tint: bool) -> list[dict]:
    """15. Riva Aquarama / Cigarette Offshore Speedboat with mathematically exact V-hull bow & teak foredeck!"""
    e: list[dict] = []
    # Main stern-to-mid hull (Z = -2..24, X = [-1.0, 17.0])
    e.append(box(-1.0, 8.0, -2.0, 17.0, 11.4, 24.0, tile="secondary", face_tiles={"down": "trim"}))
    e.append(box(-1.0, 11.4, -2.0, 17.0, 14.8, 24.0, tile="paint", tint=tint))

    # Mathematically exact Y-angled pointed V-hull bow from bow stem (4.8,-14.0) to hull shoulder (-1.0,-2.0)!
    # dx = 5.8, dz = 12.0 -> angle = atan2(dx, dz) = 25.80 deg, length = 13.33!
    bow_ang = math.degrees(math.atan2(5.8, 12.0))
    bow_len = math.sqrt(5.8 * 5.8 + 12.0 * 12.0)
    mid_z = (-14.0 + -2.0) * 0.5
    for sgn in (-1, 1):
        # Left bow wall joins (4.8, -14.0) -> (-1.0, -2.0): mid_x = 1.9, rot angle = +bow_ang?
        # Check rot Y(+a) on vector (0, 0, +dz): x' = +dz*sin(a), z' = +dz*cos(a).
        # Going from bow (-14) to shoulder (-2), dz = +12 > 0.
        # On LEFT side (sgn = -1), we want x to move -5.8 (outward left) -> angle = -bow_ang!
        # On RIGHT side (sgn = +1), we want x to move +5.8 (outward right) -> angle = +bow_ang!
        mid_x = 8.0 + sgn * (3.2 + 5.8 * 0.5)
        ang = sgn * bow_ang
        # Upper white/painted bow wall
        e.append(box(mid_x - 0.55, 11.4, mid_z - bow_len * 0.5, mid_x + 0.55, 14.8, mid_z + bow_len * 0.5,
                     tile="paint", tint=tint, rot={"axis": "y", "angle": ang, "origin": [mid_x, 13.1, mid_z]}))
        # Lower blue hull chine
        e.append(box(mid_x - 0.6, 8.0, mid_z - bow_len * 0.5, mid_x + 0.6, 11.4, mid_z + bow_len * 0.5,
                     tile="secondary", rot={"axis": "y", "angle": ang, "origin": [mid_x, 9.7, mid_z]}))
        # Chrome bow rub rail strip along outer top edge
        e.append(box(mid_x - 0.65, 14.6, mid_z - bow_len * 0.5, mid_x + 0.65, 15.2, mid_z + bow_len * 0.5,
                     tile="chrome", rot={"axis": "y", "angle": ang, "origin": [mid_x, 14.9, mid_z]}))

    # Crisp bow nose cap & chrome cutwater spear
    e.append(box(4.4, 8.0, -14.4, 11.6, 14.8, -13.0, tile="paint", tint=tint))
    e.append(box(4.4, 8.0, -14.45, 11.6, 11.4, -13.0, tile="secondary"))
    e.append(box(4.3, 14.6, -14.6, 11.7, 15.3, -12.8, tile="chrome"))
    e.append(box(7.6, 8.4, -14.8, 8.4, 15.3, -13.8, tile="chrome"))  # cutwater spear!

    # Gorgeous varnished mahogany/teak foredeck filling seamlessly inside bow V!
    e.append(box(-0.6, 14.4, -2.0, 16.6, 15.2, 2.2, tile="teak"))
    e.append(box(1.5, 14.3, -8.0, 14.5, 15.1, -2.0, tile="teak"))
    e.append(box(4.2, 14.2, -13.4, 11.8, 15.0, -8.0, tile="teak"))
    e.append(box(7.6, 15.1, -13.0, 8.4, 15.5, 1.5, tile="chrome"))  # Riva centerline chrome spear!

    # Hollow cockpit floor (teak planks!) + port/starboard gunwales + deck-mounted cleats (ZERO floating!)
    e.append(box(1.0, 11.2, 2.0, 15.0, 12.0, 22.0, tile="teak"))
    e.append(box(-1.0, 14.6, 2.0, 1.2, 16.0, 24.0, tile="teak", face_tiles={"west": "secondary", "east": "interior"}))
    e.append(box(14.8, 14.6, 2.0, 17.0, 16.0, 24.0, tile="teak", face_tiles={"east": "secondary", "west": "interior"}))
    for cx, cz in ((2.6, -5.8), (13.4, -5.8), (-0.4, 15.0), (16.4, 15.0)):
        e.append(box(cx - 0.35, 15.0, cz, cx + 0.35, 16.3, cz + 1.3, tile="chrome"))

    # Sleek raked wraparound speedboat windshield + chrome frame + angled side wings!
    add_angled_panel(e, -0.2, 16.2, 15.8, 0.4, 19.6, 4.6, thickness=0.35, tile="glass")
    add_pillar_strut(e, -0.7, 0.2, 15.6, 0.6, 19.8, 4.6, depth=0.7, tile="chrome")
    add_pillar_strut(e, 15.8, 16.7, 15.6, 0.6, 19.8, 4.6, depth=0.7, tile="chrome")
    e.append(box(-0.7, 19.4, 4.3, 16.7, 20.0, 5.0, tile="chrome"))
    add_angled_panel(e, -0.7, -0.2, 19.6, 4.8, 16.0, 10.6, thickness=0.5, tile="glass")
    add_angled_panel(e, 16.2, 16.7, 19.6, 4.8, 16.0, 10.6, thickness=0.5, tile="glass")

    # Helm dashboard + cream/saddle leather bucket seats + luxury rear sunpad lounge!
    e.append(box(1.2, 12.0, 1.8, 14.8, 15.8, 4.4, tile="interior", face_tiles={"south": "dash"}))
    for sgn in (-1, 1):
        sx0 = 8.0 + sgn * 1.4
        sx1 = 8.0 + sgn * 5.8
        e.append(box(sx0, 12.0, 7.6, sx1, 13.8, 11.8, tile="interior"))
        e.append(box(sx0, 13.6, 10.6, sx1, 17.6, 12.2, tile="interior"))
    e.append(box(1.2, 12.0, 17.2, 14.8, 15.8, 22.8, tile="interior"))  # cream sunpad lounge
    e.append(box(1.2, 15.8, 17.2, 14.8, 16.6, 18.8, tile="interior"))  # backrest bolster
    # Transom stern + twin outboard racing motor housing!
    e.append(box(-1.0, 8.0, 23.2, 17.0, 15.8, 24.4, tile="paint", tint=tint, face_tiles={"south": "rear_fascia"}))
    e.append(box(5.6, 7.4, 24.2, 10.4, 14.8, 27.2, tile="trim"))
    e.append(box(5.4, 13.8, 23.9, 10.6, 16.2, 27.6, tile="secondary"))  # outboard cowling
    e.append(box(6.4, 6.2, 25.0, 9.6, 7.6, 28.4, tile="chrome"))  # lower drive unit (propeller mounts at Z=28.6!)
    # Navigation lights on bow!
    e.append(box(-0.6, 15.2, 1.0, 0.4, 15.8, 2.0, tile="taillight_l"))
    e.append(box(15.6, 15.2, 1.0, 16.6, 15.8, 2.0, tile="amber"))
    return e


# ---------------------------------------------------------------------------
# Master Registry of the 15 Iconic Custom Vehicles (exact model-space math!)
# ---------------------------------------------------------------------------

def _build_lamborghini(tint: bool) -> list[dict]:
    """16. Lamborghini Aventador SVJ v2 — smooth sculpted wedge, tapered nose, tumblehome cabin & flush curved arches."""
    e: list[dict] = []
    hw = 9.4  # X = [-1.4, 17.4]
    nose_z, tail_z = -13.2, 27.6
    floor_y, belt_y, roof_y = 8.9, 14.4, 20.5
    wz_f, wz_r = -5.4, 20.4
    wheel_r = 3.15

    # Smooth flush curved wheel arches (replaces chunky box arch bricks!) + clean door/quarter body panels
    for sgn in (-1, 1):
        ox = 8.0 + sgn * hw
        ix = 8.0 + sgn * (hw - 2.35)
        sx0, sx1 = min(ox, ix), max(ox, ix)
        # Main lower door/rocker span strictly BETWEEN arches (zero floating nose bricks!)
        e.append(box(sx0, floor_y + 0.55, wz_f + 3.85, sx1, belt_y, wz_r - 3.85,
                     tile="paint_door", tint=tint))
        # Slim low rear quarter bumper behind rear arch
        e.append(box(sx0, floor_y + 0.9, wz_r + 3.85, sx1, belt_y + 0.4, tail_z - 0.8,
                     tile="paint_haunch", tint=tint))
        # Smooth 5-segment flush curved arches hugging tires tightly beneath fender line
        add_smooth_arch(e, sgn, hw, wz_f, 11.15, wheel_r - 0.18, tile="paint_haunch", tint=tint, width=1.4, thick=0.58, flare_out=0.20)
        add_smooth_arch(e, sgn, hw, wz_r, 11.15, wheel_r - 0.12, tile="paint_haunch", tint=tint, width=1.6, thick=0.62, flare_out=0.36)
        # Low sleek carbon side skirt flush along the rocker
        sk0 = 8.0 + sgn * (hw + 0.16)
        sk1 = 8.0 + sgn * (hw - 0.8)
        e.append(box(min(sk0, sk1), 8.65, wz_f + 3.8, max(sk0, sk1), 9.45, wz_r - 3.8, tile="carbon"))
        # Deep sculpted rear aero intake scoop tucked cleanly into rear door/haunch
        in0 = 8.0 + sgn * (hw + 0.08)
        in1 = 8.0 + sgn * (hw - 1.25)
        e.append(box(min(in0, in1), 10.2, 8.8, max(in0, in1), 14.0, 15.2, tile="carbon"))
        e.append(box(min(8.0 + sgn * (hw + 0.14), 8.0 + sgn * (hw - 0.2)), 10.7, 9.6,
                     max(8.0 + sgn * (hw + 0.14), 8.0 + sgn * (hw - 0.2)), 13.5, 13.8, tile="louver"))
        # Seamless sloped front fender crest rising smoothly from nose up to A-pillar base
        add_angled_panel(e, sx0, sx1, 12.6, nose_z + 0.4, 14.8, -1.0, thickness=1.05,
                         tile="paint_hood", tint=tint)

    # Solid dark underbody floorpan
    e.append(box(-1.0, floor_y - 0.15, nose_z + 1.0, 17.0, floor_y + 0.75, tail_z - 0.8, tile="carbon"))

    # Pointed aerodynamic shark nose: center fascia + Y-axis tapered cheeks (±14 deg!)
    e.append(box(0.6, 9.3, nose_z - 0.55, 15.4, 12.85, nose_z + 1.6, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    for sgn in (-1, 1):
        cx = 8.0 + sgn * 7.6
        e.append(box(cx - 1.65, 9.3, nose_z - 0.15, cx + 1.65, 12.7, nose_z + 3.2,
                     tile="paint_dark", tint=tint,
                     rot={"axis": "y", "angle": -sgn * 14.0, "origin": [cx, 11.0, nose_z + 0.8]}))
    # Tucked slim carbon front splitter (zero bulky shelf!) + subtle dive planes
    e.append(box(-0.9, 8.72, nose_z - 0.9, 16.9, 9.25, nose_z + 1.6, tile="carbon"))
    e.append(box(-1.45, 9.25, nose_z - 0.4, -0.85, 9.95, nose_z + 1.4, tile="carbon"))
    e.append(box(16.85, 9.25, nose_z - 0.4, 17.45, 9.95, nose_z + 1.4, tile="carbon"))

    # Steeply sloped wedge hood + ultra-slim flush carbon hood ducts
    add_angled_panel(e, -0.75, 16.75, 12.7, nose_z + 0.25, 14.9, -0.8, thickness=0.9,
                     tile="paint_hood", tint=tint, up_tile="paint_hood" if tint else "hood_graphic")
    add_angled_panel(e, 2.2, 5.4, 13.78, -9.4, 14.48, -5.8, thickness=0.14, tile="carbon")
    add_angled_panel(e, 10.6, 13.8, 13.78, -9.4, 14.48, -5.8, thickness=0.14, tile="carbon")

    # Ultra-raked windshield + slim A-pillars + Z-tilted tumblehome 2D side glass + double-bubble roof
    add_angled_panel(e, 0.75, 15.25, 14.8, -1.2, roof_y - 0.15, 5.8, thickness=0.28, tile="glass")
    add_pillar_strut(e, -0.05, 0.8, 14.7, -1.1, roof_y, 5.8, depth=0.78, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.2, 16.05, 14.7, -1.1, roof_y, 5.8, depth=0.78, tile="paint_pillar", tint=tint)
    # Tumblehome inward-tilted 2D side glass planes (±14 deg around Z)
    e.append(plane(0.55, 14.5, 2.6, 0.55, 19.6, 12.2, tile="glass", faces=("west", "east"),
                   rot={"axis": "z", "angle": -14.0, "origin": [0.55, 14.5, 7.4]}))
    e.append(plane(15.45, 14.5, 2.6, 15.45, 19.6, 12.2, tile="glass", faces=("west", "east"),
                   rot={"axis": "z", "angle": 14.0, "origin": [15.45, 14.5, 7.4]}))
    # Double-bubble sculpted roof
    e.append(box(0.85, roof_y - 0.45, 5.4, 15.15, roof_y + 0.18, 13.2, tile="carbon"))
    e.append(box(0.95, roof_y + 0.08, 5.8, 6.2, roof_y + 0.58, 12.8, tile="paint_top", tint=tint))
    e.append(box(9.8, roof_y + 0.08, 5.8, 15.05, roof_y + 0.58, 12.8, tile="paint_top", tint=tint))

    # Smooth exposed V12 louvered rear deck + continuous flush angled flying buttresses (ZERO stair-steps!)
    add_angled_panel(e, 1.5, 14.5, roof_y - 0.2, 13.0, 15.2, 26.2, thickness=0.55, tile="carbon", up_tile="louver")
    for lz, ly in ((14.8, 19.4), (17.4, 18.4), (20.0, 17.4), (22.6, 16.4)):
        e.append(box(2.8, ly - 0.16, lz, 13.2, ly + 0.18, lz + 1.0, tile="trim"))
    for sgn in (-1, 1):
        bx0 = 8.0 + sgn * 8.8
        bx1 = 8.0 + sgn * 6.7
        add_angled_panel(e, min(bx0, bx1), max(bx0, bx1), roof_y - 0.15, 12.6, 14.9, 26.2,
                         thickness=1.25, tile="paint_haunch", tint=tint)
        # Flush inner sail filler closing the triangle between flying buttress and rear shoulder
        add_angled_panel(e, min(bx0, bx1), max(bx0, bx1), 17.8, 12.2, 14.8, 22.8,
                         thickness=2.2, tile="paint_haunch", tint=tint)
        # Flush inner haunch cap seamlessly meeting rear shoulder
        hx0 = 8.0 + sgn * 9.55
        hx1 = 8.0 + sgn * 7.2
        e.append(box(min(hx0, hx1), 13.9, 12.2, max(hx0, hx1), 15.2, tail_z - 0.4,
                     tile="paint_haunch", tint=tint))

    # Rear fascia + wide carbon diffuser + proud high-mounted central quad exhausts
    e.append(box(-1.25, 10.1, tail_z - 1.3, 17.25, 15.2, tail_z + 0.3, tile="paint", tint=tint,
                 face_tiles={"south": "rear_fascia"}))
    e.append(box(-1.45, 8.7, tail_z - 1.0, 17.45, 10.5, tail_z + 0.85, tile="carbon"))
    e.append(box(5.0, 11.9, tail_z + 0.05, 11.0, 13.2, tail_z + 0.72, tile="trim"))
    for ex_x in (5.7, 7.1, 8.9, 10.3):
        e.append(box(ex_x - 0.46, 12.12, tail_z + 0.42, ex_x + 0.46, 12.98, tail_z + 1.22, tile="exhaust"))

    # Twin-pylon SVJ swan-neck carbon rear wing + sleek angular endplates
    e.append(box(4.6, 15.0, 24.4, 5.35, 18.8, 25.8, tile="carbon"))
    e.append(box(10.65, 15.0, 24.4, 11.4, 18.8, 25.8, tile="carbon"))
    e.append(box(-1.8, 18.6, 23.8, 17.8, 19.3, 27.8, tile="carbon",
                 rot={"axis": "x", "angle": -9, "origin": [8.0, 18.95, 25.6]}))
    e.append(box(-2.05, 18.0, 23.6, -1.65, 19.9, 27.9, tile="paint_dark", tint=tint))
    e.append(box(17.65, 18.0, 23.6, 18.05, 19.9, 27.9, tile="paint_dark", tint=tint))

    add_lamborghini_interior(e, hw, floor_y, belt_y)
    add_mirror_pair(e, hw, 15.0, 1.8, tile="carbon", w=1.8, h=0.85, d=0.9)
    return e


def _build_cybertruck(tint: bool) -> list[dict]:
    """17. Tesla Cybertruck Cyberbeast v2 — seamless continuous brushed stainless exoskeleton, zero stair-steps."""
    e: list[dict] = []
    hw = 9.2  # X = [-1.2, 17.2]
    nose_z, tail_z = -12.6, 27.8
    floor_y, belt_y = 10.6, 17.8
    peak_y, peak_z = 25.2, 5.4
    wz_f, wz_r = -5.6, 19.8

    for sgn in (-1, 1):
        ox = 8.0 + sgn * hw
        ix = 8.0 + sgn * (hw - 2.3)
        sx0, sx1 = min(ox, ix), max(ox, ix)
        # Main flat slab-sided stainless walls around trapezoidal wheel cutouts
        e.append(box(sx0, floor_y + 1.2, nose_z + 0.6, sx1, 17.1, wz_f - 4.3, tile="paint_door", tint=tint))
        e.append(box(sx0, floor_y + 1.2, wz_f + 4.3, sx1, belt_y, wz_r - 4.3, tile="paint_door", tint=tint))
        e.append(box(sx0, floor_y + 1.2, wz_r + 4.3, sx1, belt_y, tail_z - 0.4, tile="paint_door", tint=tint))
        # Upper flat beltline bar running cleanly over both wheel arches
        e.append(box(sx0, 16.0, wz_f - 4.3, sx1, belt_y, tail_z - 0.4, tile="paint", tint=tint))
        # Flush angled upper front fender cap matching exact frunk slope (y=16.8 at nose -> y=19.4 at z=-5.0)
        add_angled_panel(e, sx0, sx1, 16.8, nose_z, 19.4, -5.0, thickness=0.9, tile="paint", tint=tint)
        # Thick matte-black lower rocker cladding between arches
        e.append(box(sx0 + (0.0 if sgn > 0 else -0.22), floor_y - 0.2, wz_f + 4.1,
                     sx1 + (0.22 if sgn > 0 else 0.0), floor_y + 1.55, wz_r - 4.1, tile="trim"))
        # Signature flush flat-topped TRAPEZOIDAL matte-black fender flare arches
        for wz in (wz_f, wz_r):
            fx0 = 8.0 + sgn * (hw + 0.42)
            fx1 = 8.0 + sgn * (hw - 0.45)
            af0, af1 = min(fx0, fx1), max(fx0, fx1)
            e.append(box(af0, 15.6, wz - 3.6, af1, 16.45, wz + 3.6, tile="trim"))
            add_pillar_strut(e, af0, af1, floor_y + 0.45, wz - 4.7, 16.15, wz - 3.4, depth=0.88, tile="trim")
            add_pillar_strut(e, af0, af1, floor_y + 0.45, wz + 4.7, 16.15, wz + 3.4, depth=0.88, tile="trim")
            lx = 8.0 + sgn * (hw - 2.35)
            e.append(plane(lx, floor_y + 0.4, wz - 4.2, lx, 15.8, wz + 4.2,
                           tile="wheel_well", faces=("west", "east")))

    # Solid flat underbody floorpan
    e.append(box(-1.0, floor_y - 0.2, nose_z + 1.0, 17.0, floor_y + 1.0, tail_z - 0.8, tile="trim"))

    # Front stainless nose + continuous white LED light bar + heavy matte-black bumper
    e.append(box(-1.2, 12.0, nose_z - 0.5, 17.2, 17.0, nose_z + 1.4, tile="paint", tint=tint,
                 face_tiles={"north": "front_fascia"}))
    e.append(box(-1.42, 10.2, nose_z - 1.0, 17.42, 12.35, nose_z + 1.4, tile="trim"))

    # Continuous straight front triangle: frunk hood -> massive flat raked windshield to apex
    add_angled_panel(e, -1.1, 17.1, 16.8, nose_z, 19.4, -5.0, thickness=0.9,
                     tile="paint_hood", tint=tint, up_tile="paint_hood" if tint else "hood_graphic")
    add_angled_panel(e, -0.8, 16.8, 19.4, -5.0, peak_y, peak_z, thickness=0.32, tile="glass_dark")
    add_pillar_strut(e, -1.2, -0.35, 19.2, -5.0, peak_y + 0.1, peak_z, depth=0.9, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 16.35, 17.2, 19.2, -5.0, peak_y + 0.1, peak_z, depth=0.9, tile="paint_pillar", tint=tint)
    # Cybertruck signature giant single gigawiper on left side of windshield
    add_angled_panel(e, 0.2, 0.82, 19.8, -4.4, 24.4, 3.8, thickness=0.22, tile="trim")

    # Continuous straight rear triangle: roof apex -> rear cabin -> armored ribbed tonneau vault
    add_angled_panel(e, -0.9, 16.9, peak_y, peak_z, 22.4, 12.0, thickness=0.52, tile="glass_dark")
    add_angled_panel(e, -0.9, 16.9, 22.4, 12.0, 17.4, tail_z - 0.2, thickness=0.62, tile="trim", up_tile="louver")

    # Continuous razor-sharp triangular stainless-steel sail panels (ZERO stair-steps!) + subtle tumblehome glass
    for sgn in (-1, 1):
        ox = 8.0 + sgn * hw
        ix = 8.0 + sgn * (hw - 1.15)
        sx0, sx1 = min(ox, ix), max(ox, ix)
        # Main crisp top sail beam from apex to tailgate
        add_angled_panel(e, sx0, sx1, peak_y, peak_z, 17.5, tail_z - 0.2, thickness=1.05,
                         tile="paint_haunch", tint=tint)
        # Smooth continuous angled lower sail filler flush beneath the top beam (zero gaps & zero stair steps!)
        add_angled_panel(e, sx0, sx1, 21.4, 11.4, 17.3, tail_z - 0.5, thickness=2.7,
                         tile="paint_haunch", tint=tint)
        e.append(box(sx0, 17.3, 11.5, sx1, 19.6, 20.8, tile="paint_haunch", tint=tint))
        # Flush 2D plane side windows tucked cleanly behind A-pillar with inward tumblehome (±6 deg)
        gx = 8.0 + sgn * (hw - 0.20)
        e.append(plane(gx, 17.8, -0.2, gx, 21.8, 5.4, tile="glass_dark", faces=("west", "east"),
                       rot={"axis": "z", "angle": sgn * 6.0, "origin": [gx, 17.8, 2.6]}))
        e.append(plane(gx, 17.8, 5.4, gx, 21.6, 11.8, tile="glass_dark", faces=("west", "east"),
                       rot={"axis": "z", "angle": sgn * 6.0, "origin": [gx, 17.8, 8.6]}))
        # Slim matte-black B-pillar divider matching tumblehome tilt
        e.append(box(sx0, 17.7, 5.15, sx1, 24.7, 5.75, tile="trim",
                     rot={"axis": "z", "angle": sgn * 6.0, "origin": [gx, 17.7, 5.45]}))

    # Flat rear stainless tailgate + continuous crimson LED bar + heavy step bumper + tow hitch
    e.append(box(-1.2, 12.2, tail_z - 1.2, 17.2, 17.8, tail_z + 0.3, tile="paint", tint=tint,
                 face_tiles={"south": "rear_fascia"}))
    e.append(box(-1.42, 10.4, tail_z - 0.85, 17.42, 12.6, tail_z + 1.0, tile="trim"))
    e.append(box(6.6, 9.6, tail_z + 0.6, 9.4, 10.8, tail_z + 1.9, tile="carbon"))

    # Bespoke minimalist interior: 2-tier architectural dash, floating 18.5" screen, cantilevered console & 5 seats
    add_cybertruck_interior(e, hw, floor_y, belt_y)
    add_mirror_pair(e, hw, 18.0, -2.0, tile="trim", w=1.8, h=1.1, d=0.85)
    return e


def _build_police(tint: bool) -> list[dict]:
    """18. Police Interceptor Cruiser — black/white patrol sedan with pushbar, prisoner partition & roof lightbar."""
    e: list[dict] = []
    hw = 9.0
    nose_z, tail_z = -12.6, 27.6
    floor_y, belt_y, roof_y = 9.4, 16.5, 22.8
    wz_f, wz_r = -5.2, 20.6
    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_r], 3.4, tint, arch_tile="paint_dark", flare_out=0.35)
    # Sloped black patrol hood & nose fascia + heavy front pushbar
    add_angled_panel(e, -0.8, 16.8, 15.6, nose_z + 0.2, 16.6, -0.2, thickness=1.0, tile="paint_hood", tint=tint)
    e.append(box(-1.0, 9.8, nose_z - 0.6, 17.0, 15.6, nose_z + 1.4, tile="paint", tint=tint, face_tiles={"north": "front_fascia"}))
    # Matte-black bullbar / pushbar
    e.append(box(3.4, 9.4, nose_z - 1.7, 4.3, 14.8, nose_z - 0.7, tile="trim"))
    e.append(box(11.7, 9.4, nose_z - 1.7, 12.6, 14.8, nose_z - 0.7, tile="trim"))
    e.append(box(3.4, 13.6, nose_z - 1.65, 12.6, 14.4, nose_z - 0.85, tile="trim"))
    e.append(box(3.4, 11.2, nose_z - 1.65, 12.6, 12.0, nose_z - 0.85, tile="trim"))
    # Sleek greenhouse + white roof + tumblehome 2D side windows
    add_angled_panel(e, 0.2, 15.8, 16.4, -0.4, roof_y - 0.2, 4.8, thickness=0.32, tile="glass")
    add_pillar_strut(e, -0.6, 0.3, 16.3, -0.3, roof_y, 4.8, depth=0.85, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.7, 16.6, 16.3, -0.3, roof_y, 4.8, depth=0.85, tile="paint_pillar", tint=tint)
    e.append(box(-0.2, roof_y - 0.4, 4.4, 16.2, roof_y + 0.5, 15.8, tile="paint_top", tint=tint))
    add_angled_panel(e, 0.2, 15.8, roof_y - 0.2, 15.5, 16.6, 20.6, thickness=0.32, tile="glass")
    add_pillar_strut(e, -0.6, 0.3, 16.5, 20.6, roof_y, 15.5, depth=0.85, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.7, 16.6, 16.5, 20.6, roof_y, 15.5, depth=0.85, tile="paint_pillar", tint=tint)
    e.append(plane(-0.25, 16.4, 2.2, -0.25, 22.0, 17.8, tile="glass", faces=("west", "east")))
    e.append(plane(16.25, 16.4, 2.2, 16.25, 22.0, 17.8, tile="glass", faces=("west", "east")))
    # Rear deck & patrol fascia
    e.append(box(-0.8, 15.8, 20.4, 16.8, 16.7, tail_z - 0.2, tile="paint", tint=tint))
    e.append(box(-1.0, 10.0, tail_z - 1.2, 17.0, 16.0, tail_z + 0.3, tile="paint", tint=tint, face_tiles={"south": "rear_fascia"}))
    # Lightbar mount base on roof (separate SIREN_RED + SIREN_BLUE animated parts sit on top!)
    e.append(box(2.4, roof_y + 0.45, 6.8, 13.6, roof_y + 0.95, 8.8, tile="trim"))
    # Prisoner steel cage partition between front & rear seats
    e.append(box(0.8, floor_y + 1.2, 10.2, 15.2, roof_y - 0.8, 10.6, tile="grille"))
    add_seats_and_dash(e, hw, 1.4, [7.2, 16.0], floor_y, belt_y)
    add_mirror_pair(e, hw, 16.8, 1.6, tile="trim")
    return e


def _build_ambulance(tint: bool) -> list[dict]:
    """19. City EMS Ambulance — cab-chassis with tall white/crimson medic box, medical crosses & emergency lightbar."""
    e: list[dict] = []
    hw = 9.4
    nose_z, tail_z = -12.4, 29.0
    floor_y, belt_y, roof_y = 9.8, 17.8, 27.6
    wz_f, wz_r = -5.6, 21.8
    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_r], 3.7, tint, arch_tile="trim", flare_out=0.35)
    # Cab hood + front fascia
    add_angled_panel(e, -1.0, 17.0, 16.8, nose_z + 0.2, 17.8, -3.2, thickness=1.0, tile="paint_hood", tint=tint)
    e.append(box(-1.2, 10.2, nose_z - 0.6, 17.2, 17.0, nose_z + 1.6, tile="paint", tint=tint, face_tiles={"north": "front_fascia"}))
    # Cab windshield + roof + side glass
    add_angled_panel(e, -0.4, 16.4, 17.6, -3.2, 23.6, 1.2, thickness=0.35, tile="glass")
    add_pillar_strut(e, -1.2, -0.2, 17.5, -3.0, 23.7, 1.2, depth=0.95, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 16.2, 17.2, 17.5, -3.0, 23.7, 1.2, depth=0.95, tile="paint_pillar", tint=tint)
    e.append(box(-1.2, 23.4, 0.8, 17.2, 24.4, 5.4, tile="paint_top", tint=tint))
    e.append(plane(-0.9, 17.6, -1.4, -0.9, 23.0, 4.8, tile="glass", faces=("west", "east")))
    e.append(plane(16.9, 17.6, -1.4, 16.9, 23.0, 4.8, tile="glass", faces=("west", "east")))
    # Tall rescue medic box module (Z = 5.0..29.0) with crimson stripe & cross texture
    e.append(box(-1.8, 15.8, 5.0, 17.8, roof_y, tail_z - 0.4, tile="paint", tint=tint,
                 face_tiles={"west": "cargo_side", "east": "cargo_side", "south": "rear_fascia"}))
    # Lower rear skirt sealing gap between box floor and step bumper
    e.append(box(-1.6, 11.2, tail_z - 1.6, 17.6, 16.0, tail_z - 0.3, tile="paint_dark", tint=tint))
    # Front brow header + lightbar mounting rail
    e.append(box(-1.6, 24.2, 4.4, 17.6, roof_y + 0.2, 5.4, tile="paint_top", tint=tint))
    e.append(box(1.8, roof_y + 0.1, 5.6, 14.2, roof_y + 0.7, 7.6, tile="trim"))
    # Rear stainless step bumper
    e.append(box(-1.8, 9.8, tail_z - 0.4, 17.8, 11.4, tail_z + 1.1, tile="chrome"))
    add_seats_and_dash(e, hw, -2.0, [2.6, 14.2], floor_y, belt_y)
    add_mirror_pair(e, hw, 18.6, -1.6, tile="trim", w=1.6, h=2.4)
    return e


def _build_fire_truck(tint: bool) -> list[dict]:
    """20. City Fire Engine — crimson cab-over pumper with chrome pump panel, roof aluminum ladder & safety chevrons."""
    e: list[dict] = []
    hw = 9.5
    nose_z, tail_z = -12.6, 29.4
    floor_y, belt_y, roof_y = 10.0, 18.2, 27.2
    wz_f, wz_m, wz_r = -6.8, 17.4, 24.8
    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_m, wz_r], 3.9, tint, arch_tile="chrome", flare_out=0.35)
    # Upright cab-over front face + bright chrome bumper
    e.append(box(-1.5, 10.2, nose_z - 0.6, 17.5, 19.2, nose_z + 1.8, tile="paint", tint=tint, face_tiles={"north": "front_fascia"}))
    e.append(box(-1.8, 9.8, nose_z - 1.5, 17.8, 11.8, nose_z + 0.6, tile="chrome"))
    # Wide flat cab-over panoramic windshield + cab roof
    e.append(box(-1.2, 19.0, nose_z + 0.2, 17.2, 25.4, nose_z + 0.9, tile="glass"))
    e.append(box(-1.5, 18.8, nose_z + 0.2, -0.8, 25.8, -1.8, tile="paint_pillar", tint=tint))
    e.append(box(16.8, 18.8, nose_z + 0.2, 17.5, 25.8, -1.8, tile="paint_pillar", tint=tint))
    e.append(box(-1.5, 25.4, nose_z + 0.2, 17.5, 26.8, -1.8, tile="paint_top", tint=tint))
    e.append(plane(-1.1, 19.0, nose_z + 1.4, -1.1, 24.8, -2.4, tile="glass", faces=("west", "east")))
    e.append(plane(17.1, 19.0, nose_z + 1.4, 17.1, 24.8, -2.4, tile="glass", faces=("west", "east")))
    # Rear equipment & pump body module (with gauge pump panel!)
    e.append(box(-1.6, 16.0, -1.8, 17.6, 26.6, tail_z - 0.4, tile="paint", tint=tint,
                 face_tiles={"west": "cargo_side", "east": "cargo_side", "south": "rear_fascia"}))
    # Lower rear skirt sealing gap between equipment module and rear bumper
    e.append(box(-1.5, 10.6, tail_z - 1.8, 17.5, 16.2, tail_z - 0.3, tile="trim"))
    # Aluminum extension ladder mounted along roof right side
    e.append(box(11.6, 26.6, 1.0, 12.4, 27.6, 27.2, tile="chrome"))
    e.append(box(14.8, 26.6, 1.0, 15.6, 27.6, 27.2, tile="chrome"))
    for rz in range(3, 27, 4):
        e.append(box(12.3, 26.8, rz, 14.9, 27.3, rz + 0.65, tile="chrome"))
    # Lightbar mount bar on cab roof
    e.append(box(1.4, 26.7, -7.8, 14.6, 27.3, -5.8, tile="trim"))
    add_seats_and_dash(e, hw, -9.8, [-6.0, -3.2], floor_y, belt_y)
    add_mirror_pair(e, hw, 19.8, -10.8, tile="chrome", w=1.4, h=2.8)
    return e


def _build_taxi(tint: bool) -> list[dict]:
    """21. Yellow City Taxi — classic checker-striped cab with smooth curved arches & illuminated roof sign."""
    e: list[dict] = []
    hw = 9.0
    nose_z, tail_z = -12.4, 27.4
    floor_y, belt_y, roof_y = 9.4, 16.5, 22.8
    wz_f, wz_r = -5.2, 20.6
    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_r], 3.4, tint, arch_tile="paint_dark", flare_out=0.32)
    add_angled_panel(e, -0.8, 16.8, 15.6, nose_z + 0.2, 16.6, -0.2, thickness=1.0, tile="paint_hood", tint=tint)
    e.append(box(-1.0, 9.8, nose_z - 0.6, 17.0, 15.6, nose_z + 1.4, tile="paint", tint=tint, face_tiles={"north": "front_fascia"}))
    # Greenhouse & roof
    add_angled_panel(e, 0.2, 15.8, 16.4, -0.4, roof_y - 0.2, 4.8, thickness=0.32, tile="glass")
    add_pillar_strut(e, -0.6, 0.3, 16.3, -0.3, roof_y, 4.8, depth=0.85, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.7, 16.6, 16.3, -0.3, roof_y, 4.8, depth=0.85, tile="paint_pillar", tint=tint)
    e.append(box(-0.2, roof_y - 0.4, 4.4, 16.2, roof_y + 0.5, 15.8, tile="paint_top", tint=tint))
    add_angled_panel(e, 0.2, 15.8, roof_y - 0.2, 15.5, 16.6, 20.6, thickness=0.32, tile="glass")
    add_pillar_strut(e, -0.6, 0.3, 16.5, 20.6, roof_y, 15.5, depth=0.85, tile="paint_pillar", tint=tint)
    add_pillar_strut(e, 15.7, 16.6, 16.5, 20.6, roof_y, 15.5, depth=0.85, tile="paint_pillar", tint=tint)
    e.append(plane(-0.25, 16.4, 2.2, -0.25, 22.0, 17.8, tile="glass", faces=("west", "east")))
    e.append(plane(16.25, 16.4, 2.2, 16.25, 22.0, 17.8, tile="glass", faces=("west", "east")))
    # Rear deck & fascia
    e.append(box(-0.8, 15.8, 20.4, 16.8, 16.7, tail_z - 0.2, tile="paint", tint=tint))
    e.append(box(-1.0, 10.0, tail_z - 1.2, 17.0, 16.0, tail_z + 0.3, tile="paint", tint=tint, face_tiles={"south": "rear_fascia"}))
    add_seats_and_dash(e, hw, 1.4, [7.2, 16.0], floor_y, belt_y)
    add_mirror_pair(e, hw, 16.8, 1.6, tile="trim")
    return e


def _build_city_bus(tint: bool) -> list[dict]:
    """22. City Transit Bus — low-floor transit coach with panoramic glass, LED destination header & 8-seat cabin."""
    e: list[dict] = []
    hw = 9.4
    nose_z, tail_z = -14.2, 30.2
    floor_y, belt_y, roof_y = 9.6, 16.8, 28.0
    wz_f, wz_r = -6.8, 21.8
    add_side_body_with_arches(e, hw, nose_z, tail_z, floor_y, belt_y, [wz_f, wz_r], 3.7, tint, arch_tile="trim", flare_out=0.28)
    # Front transit nose + LED route header
    e.append(box(-1.4, 9.8, nose_z - 0.4, 17.4, 17.0, nose_z + 1.6, tile="paint", tint=tint, face_tiles={"north": "front_fascia"}))
    e.append(box(-1.2, 17.0, nose_z - 0.1, 17.2, 24.4, nose_z + 0.5, tile="glass_dark"))  # huge bus windshield
    e.append(box(-1.4, 24.4, nose_z - 0.2, 17.4, 27.6, nose_z + 1.6, tile="paint_top", tint=tint,
                 face_tiles={"north": "roof_detail"}))  # glowing amber destination sign!
    # Rear solid wall & engine grille fascia
    e.append(box(-1.4, 9.8, tail_z - 1.4, 17.4, roof_y, tail_z + 0.2, tile="paint", tint=tint, face_tiles={"south": "rear_fascia"}))
    # Full-length flat roof with dual AC pods
    e.append(box(-1.4, roof_y - 0.8, nose_z + 0.4, 17.4, roof_y, tail_z - 0.2, tile="paint_top", tint=tint))
    e.append(box(2.2, roof_y, 2.0, 13.8, roof_y + 1.3, 14.0, tile="secondary"))
    # Panoramic side window strips + slim dark mullions
    e.append(plane(-1.35, 16.8, nose_z + 1.2, -1.35, 25.0, tail_z - 1.4, tile="glass_dark", faces=("west", "east")))
    e.append(plane(17.35, 16.8, nose_z + 1.2, 17.35, 25.0, tail_z - 1.4, tile="glass_dark", faces=("west", "east")))
    for mz in (-4.0, 5.0, 14.0, 23.0):
        e.append(box(-1.48, 16.8, mz, -1.15, 25.4, mz + 0.8, tile="trim"))
        e.append(box(17.15, 16.8, mz, 17.48, 25.4, mz + 0.8, tile="trim"))
    # 4 rows of passenger seats + driver dash
    add_seats_and_dash(e, hw, -11.4, [-6.0, 3.0, 12.0, 21.0], floor_y, belt_y)
    add_mirror_pair(e, hw, 20.0, -12.6, tile="trim", w=1.6, h=2.8)
    return e


def make_siren_half_json(tex_ref: str, side: str) -> dict:
    """Half lightbar lens (crimson red left / electric blue right) for working SIREN_RED / SIREN_BLUE animation."""
    tile = "taillight_l" if side == "red" else "headlight_r"
    return {
        "textures": {"0": tex_ref, "particle": tex_ref},
        "elements": [
            box(4.6, 7.6, 7.1, 11.4, 8.9, 8.9, tile=tile),
        ],
    }


def make_roof_sign_json(tex_ref: str) -> dict:
    """Illuminated TAXI roof topper sign."""
    return {
        "textures": {"0": tex_ref, "particle": tex_ref},
        "elements": [
            box(5.0, 7.4, 7.2, 11.0, 8.0, 8.8, tile="trim"),
            box(5.2, 8.0, 7.3, 10.8, 9.5, 8.7, tile="amber"),
        ],
    }


CUSTOM_15 = [
    {
        "id": "cv_supercar", "name": "Fjord GT", "cat": "car", "price": 185000.0,
        "scale": 1.95, "sound_profile": "exotic",
        "speed": 160.0, "accel": 94.0, "tank": 65.0, "usage": 3.4, "trunk": 9,
        "primary": (31, 95, 209), "secondary": (244, 247, 251), "interior": (42, 38, 40),
        "caliper": (244, 198, 28), "rim_style": "yspoke", "grille_style": "honeycomb",
        "hb": (4.8, 1.9, 2.4), "wheel_r": 3.4, "wheel_w": 3.1,
        "wheels_m": {"wheel_fl": (-0.2, 11.4, -5.0), "wheel_fr": (16.2, 11.4, -5.0), "wheel_rl": (-0.2, 11.4, 20.5), "wheel_rr": (16.2, 11.4, 20.5)},
        "steering_m": (4.8, 16.2, 3.0), "seats_m": [(4.8, 12.2, 7.2), (11.2, 12.2, 7.2)],
        "body": _build_supercar,
    },
    {
        "id": "cv_muscle", "name": "Fjord Musty", "cat": "car", "price": 62000.0,
        "scale": 2.0, "sound_profile": "muscle",
        "speed": 136.0, "accel": 86.0, "tank": 72.0, "usage": 3.6, "trunk": 18,
        "primary": (217, 37, 37), "secondary": (22, 24, 28), "interior": (46, 38, 34),
        "caliper": (220, 42, 36), "rim_style": "5spoke", "grille_style": "slat",
        "hb": (4.9, 2.05, 2.4), "wheel_r": 3.5, "wheel_w": 3.0,
        "wheels_m": {"wheel_fl": (-0.1, 11.5, -5.2), "wheel_fr": (16.1, 11.5, -5.2), "wheel_rl": (-0.2, 11.5, 20.6), "wheel_rr": (16.2, 11.5, 20.6)},
        "steering_m": (4.8, 17.0, 3.4), "seats_m": [(4.8, 12.6, 7.8), (11.2, 12.6, 7.8)],
        "body": _build_muscle,
    },
    {
        "id": "cv_sport_coupe", "name": "Toyauto Souper", "cat": "car", "price": 78000.0,
        "scale": 1.95, "sound_profile": "exotic",
        "speed": 142.0, "accel": 88.0, "tank": 64.0, "usage": 2.9, "trunk": 18,
        "primary": (28, 118, 224), "secondary": (26, 30, 38), "interior": (38, 42, 48),
        "caliper": (236, 172, 28), "rim_style": "yspoke", "grille_style": "honeycomb",
        "hb": (4.8, 2.0, 2.35), "wheel_r": 3.4, "wheel_w": 2.9,
        "wheels_m": {"wheel_fl": (0.0, 11.4, -5.0), "wheel_fr": (16.0, 11.4, -5.0), "wheel_rl": (0.0, 11.4, 20.2), "wheel_rr": (16.0, 11.4, 20.2)},
        "steering_m": (11.2, 16.8, 3.2), "seats_m": [(11.2, 12.6, 7.6), (4.8, 12.6, 7.6)],  # authentic JDM RHD!
        "body": _build_sport_coupe,
    },
    {
        "id": "cv_sedan", "name": "Donda Accordian", "cat": "car", "price": 24000.0,
        "scale": 2.0, "sound_profile": "street",
        "speed": 104.0, "accel": 68.0, "tank": 60.0, "usage": 2.0, "trunk": 27,
        "primary": (146, 162, 178), "secondary": (36, 40, 48), "interior": (118, 84, 58),
        "caliper": (214, 42, 38), "rim_style": "5spoke", "grille_style": "slat",
        "hb": (4.9, 2.15, 2.35), "wheel_r": 3.4, "wheel_w": 2.7,
        "wheels_m": {"wheel_fl": (0.1, 11.4, -5.2), "wheel_fr": (15.9, 11.4, -5.2), "wheel_rl": (0.1, 11.4, 20.6), "wheel_rr": (15.9, 11.4, 20.6)},
        "steering_m": (4.8, 17.0, 2.8), "seats_m": [(4.8, 12.8, 7.2), (11.2, 12.8, 7.2), (4.8, 12.8, 16.2), (11.2, 12.8, 16.2)],
        "body": _build_sedan,
    },
    {
        "id": "cv_hatchback", "name": "Hauty C3", "cat": "car", "price": 14000.0,
        "scale": 1.75, "sound_profile": "street",
        "speed": 92.0, "accel": 72.0, "tank": 48.0, "usage": 1.6, "trunk": 18,
        "primary": (64, 172, 86), "secondary": (32, 36, 42), "interior": (42, 44, 48),
        "caliper": (222, 38, 34), "rim_style": "black", "grille_style": "honeycomb",
        "hb": (4.2, 2.2, 2.25), "wheel_r": 3.3, "wheel_w": 2.6,
        "wheels_m": {"wheel_fl": (0.2, 11.3, -4.2), "wheel_fr": (15.8, 11.3, -4.2), "wheel_rl": (0.2, 11.3, 16.6), "wheel_rr": (15.8, 11.3, 16.6)},
        "steering_m": (4.8, 17.0, 2.2), "seats_m": [(4.8, 12.8, 6.6), (11.2, 12.8, 6.6), (4.8, 12.8, 14.8), (11.2, 12.8, 14.8)],
        "body": _build_hatchback,
    },
    {
        "id": "cv_luxury_suv", "name": "Land Roamer", "cat": "car", "price": 74000.0,
        "scale": 2.25, "sound_profile": "utility",
        "speed": 114.0, "accel": 68.0, "tank": 85.0, "usage": 3.0, "trunk": 36,
        "primary": (45, 79, 62), "secondary": (166, 174, 186), "interior": (152, 102, 64),
        "caliper": (224, 42, 34), "rim_style": "black", "grille_style": "vertical_chrome",
        "hb": (5.0, 2.65, 2.55), "wheel_r": 3.9, "wheel_w": 3.1,
        "wheels_m": {"wheel_fl": (-0.4, 11.9, -5.2), "wheel_fr": (16.4, 11.9, -5.2), "wheel_rl": (-0.4, 11.9, 20.6), "wheel_rr": (16.4, 11.9, 20.6)},
        "steering_m": (4.8, 19.2, 2.6), "seats_m": [(4.8, 14.8, 7.2), (11.2, 14.8, 7.2), (4.8, 14.8, 16.5), (11.2, 14.8, 16.5)],
        "body": _build_luxury_suv,
    },
    {
        "id": "cv_pickup", "name": "Fjord F-350", "cat": "car", "price": 32000.0,
        "scale": 2.3, "sound_profile": "utility",
        "speed": 106.0, "accel": 66.0, "tank": 82.0, "usage": 2.9, "trunk": 45,
        "primary": (31, 86, 168), "secondary": (36, 38, 44), "interior": (52, 48, 46), "bed": (62, 66, 72),
        "caliper": (236, 152, 24), "rim_style": "beadlock", "grille_style": "honeycomb",
        "hb": (5.1, 2.55, 2.55), "wheel_r": 3.9, "wheel_w": 3.2,
        "wheels_m": {"wheel_fl": (-0.4, 11.9, -5.2), "wheel_fr": (16.4, 11.9, -5.2), "wheel_rl": (-0.4, 11.9, 21.6), "wheel_rr": (16.4, 11.9, 21.6)},
        "steering_m": (4.8, 18.8, 2.4), "seats_m": [(4.8, 14.6, 6.4), (11.2, 14.6, 6.4)],
        "body": _build_pickup,
    },
    {
        "id": "cv_delivery_van", "name": "Bends Sprinter", "cat": "car", "price": 29000.0,
        "scale": 2.35, "sound_profile": "utility",
        "speed": 96.0, "accel": 58.0, "tank": 120.0, "tank_max": 165.0, "usage": 2.7, "trunk": 54,
        "primary": (236, 238, 242), "secondary": (46, 114, 198), "interior": (52, 56, 62), "bed": (96, 100, 108),
        "caliper": (140, 146, 154), "rim_style": "commercial", "grille_style": "slat",
        "hb": (5.1, 2.75, 2.4), "wheel_r": 3.5, "wheel_w": 2.9,
        "wheels_m": {"wheel_fl": (0.0, 11.5, -5.6), "wheel_fr": (16.0, 11.5, -5.6), "wheel_rl": (0.0, 11.5, 21.4), "wheel_rr": (16.0, 11.5, 21.4)},
        "steering_m": (4.6, 18.0, -2.6), "seats_m": [(4.6, 14.0, 0.4), (11.4, 14.0, 0.4)],
        "body": _build_delivery_van,
    },
    {
        "id": "cv_tow_truck", "name": "Fjord F-550 Flatbed", "cat": "car", "price": 56000.0,
        "scale": 3.1, "sound_profile": "diesel",
        "flatbed": {"deckY": 1.32, "deckZ": -1.85, "rampEndZ": -5.4, "maxVehicleLength": 5.8},
        "speed": 94.0, "accel": 56.0, "tank": 160.0, "tank_max": 220.0, "usage": 3.2, "trunk": 36,
        "primary": (238, 178, 26), "secondary": (38, 42, 48), "interior": (48, 48, 52), "bed": (86, 90, 96),
        "caliper": (140, 146, 154), "rim_style": "commercial", "grille_style": "slat",
        "hb": (5.5, 2.55, 2.55), "wheel_r": 3.8, "wheel_w": 3.2, "beacon_m": (8.0, 26.8, 3.4),
        "wheels_m": {"wheel_fl": (-0.2, 11.8, -6.8), "wheel_fr": (16.2, 11.8, -6.8), "wheel_rl": (-0.2, 11.8, 23.6), "wheel_rr": (16.2, 11.8, 23.6)},
        "steering_m": (4.6, 18.6, 0.4), "seats_m": [(4.6, 14.4, 3.2), (11.4, 14.4, 3.2)],
        "body": _build_tow_truck,
    },
    {
        "id": "cv_box_truck", "name": "Fjord F-650 Box Truck", "cat": "car", "price": 64000.0,
        "scale": 2.75, "sound_profile": "diesel",
        "speed": 84.0, "accel": 48.0, "tank": 180.0, "tank_max": 250.0, "usage": 3.6, "trunk": 54,
        "primary": (52, 108, 178), "secondary": (236, 238, 242), "interior": (52, 56, 62), "bed": (168, 174, 182),
        "caliper": (140, 146, 154), "rim_style": "commercial", "grille_style": "slat",
        "hb": (5.4, 3.0, 2.65), "wheel_r": 3.8, "wheel_w": 3.2,
        "wheels_m": {"wheel_fl": (0.0, 11.8, -6.8), "wheel_fr": (16.0, 11.8, -6.8), "wheel_rl": (0.0, 11.8, 22.8), "wheel_rr": (16.0, 11.8, 22.8)},
        "steering_m": (4.6, 18.6, -8.8), "seats_m": [(4.6, 14.6, -4.2), (11.4, 14.6, -4.2)],
        "body": _build_box_truck,
    },
    {
        "id": "cv_limousine", "name": "Fjord Stretch", "cat": "car", "price": 125000.0,
        "scale": 2.45, "sound_profile": "street",
        "speed": 108.0, "accel": 60.0, "tank": 85.0, "usage": 3.3, "trunk": 27,
        "primary": (40, 44, 54), "secondary": (208, 214, 224), "interior": (164, 138, 112),
        "caliper": (200, 206, 216), "rim_style": "chrome", "grille_style": "vertical_chrome",
        "hb": (5.8, 2.05, 2.3), "wheel_r": 3.3, "wheel_w": 2.8,
        "wheels_m": {"wheel_fl": (0.1, 11.3, -7.8), "wheel_fr": (15.9, 11.3, -7.8), "wheel_rl": (0.1, 11.3, 24.4), "wheel_rr": (15.9, 11.3, 24.4)},
        "steering_m": (4.8, 16.4, -0.6),
        "seats_m": [(4.8, 12.6, 2.6), (11.2, 12.6, 2.6), (4.8, 12.6, 11.4), (11.2, 12.6, 11.4), (4.8, 12.6, 19.6), (11.2, 12.6, 19.6)],
        "body": _build_limousine,
    },
    {
        "id": "cv_sportbike", "name": "Apex Street Sportbike", "cat": "bike", "price": 34000.0,
        "scale": 1.65, "sound_profile": "exotic",
        "speed": 148.0, "accel": 96.0, "tank": 26.0, "usage": 2.1, "trunk": 9,
        "primary": (224, 34, 36), "secondary": (28, 30, 36), "interior": (38, 38, 42),
        "caliper": (236, 192, 46), "rim_style": "gold", "grille_style": "honeycomb",
        "hb": (3.2, 1.95, 1.25), "wheel_r": 3.4, "wheel_w": 2.0,
        "wheels_m": {"wheel_f": (8.0, 11.4, -5.8), "wheel_r": (8.0, 11.4, 18.2)},
        "steering_m": (8.0, 19.6, -1.6), "seats_m": [(8.0, 16.4, 10.6), (8.0, 17.6, 16.4)],
        "body": _build_sportbike,
    },
    {
        "id": "cv_garbage_truck", "name": "City Garbage Compactor", "cat": "car", "price": 72000.0,
        "scale": 2.8, "sound_profile": "diesel",
        "speed": 78.0, "accel": 44.0, "tank": 220.0, "tank_max": 300.0, "usage": 3.8, "trunk": 54,
        "primary": (46, 134, 72), "secondary": (238, 188, 28), "interior": (52, 54, 58), "bed": (64, 70, 72),
        "caliper": (140, 146, 154), "rim_style": "commercial", "grille_style": "slat",
        "hb": (5.5, 2.95, 2.6), "wheel_r": 3.9, "wheel_w": 3.2, "beacon_m": (8.0, 27.6, -5.0),
        "wheels_m": {"wheel_fl": (-0.2, 11.9, -6.8), "wheel_fr": (16.2, 11.9, -6.8), "wheel_ml": (-0.2, 11.9, 16.5), "wheel_mr": (16.2, 11.9, 16.5), "wheel_rl": (-0.2, 11.9, 24.5), "wheel_rr": (16.2, 11.9, 24.5)},
        "steering_m": (4.6, 19.0, -8.8), "seats_m": [(4.6, 15.0, -4.2), (11.4, 15.0, -4.2)],
        "body": _build_garbage_truck,
    },
    {
        "id": "cv_dump_truck", "name": "BAD Dumpy", "cat": "car", "price": 78000.0,
        "scale": 2.85, "sound_profile": "ev", "fuel_type": "ELECTRIC",
        "dump_bed_m": (8.0, 13.8, 26.5),
        "speed": 76.0, "accel": 42.0, "tank": 240.0, "tank_max": 320.0, "usage": 2.2, "trunk": 54,
        "primary": (30, 120, 214), "secondary": (52, 56, 62), "interior": (56, 50, 46), "bed": (78, 82, 88),
        "caliper": (140, 146, 154), "rim_style": "commercial", "grille_style": "vertical_chrome",
        "hb": (5.6, 2.9, 2.6), "wheel_r": 4.0, "wheel_w": 3.3,
        "wheels_m": {"wheel_fl": (-0.2, 12.0, -8.8), "wheel_fr": (16.2, 12.0, -8.8), "wheel_ml": (-0.2, 12.0, 17.5), "wheel_mr": (16.2, 12.0, 17.5), "wheel_rl": (-0.2, 12.0, 25.5), "wheel_rr": (16.2, 12.0, 25.5)},
        "steering_m": (4.6, 19.6, -1.0), "seats_m": [(4.6, 15.4, 1.8), (11.4, 15.4, 1.8)],
        "body": _build_dump_truck,
    },
    {
        "id": "cv_speedboat", "name": "SeaBae 32 Offshore", "cat": "boat", "price": 68000.0,
        "scale": 2.45, "sound_profile": "boat",
        "speed": 88.0, "accel": 76.0, "tank": 95.0, "usage": 2.6, "trunk": 27,
        "primary": (32, 114, 206), "secondary": (24, 88, 168), "interior": (224, 212, 192), "bed": (156, 92, 44),
        "caliper": (24, 88, 168), "rim_style": "chrome", "grille_style": "slat",
        "hb": (5.0, 1.85, 2.35), "wheels_m": {}, "propeller_m": (8.0, 6.8, 28.6),
        "steering_m": (4.6, 16.0, 5.0), "seats_m": [(4.6, 13.4, 9.6), (11.4, 13.4, 9.6), (4.6, 13.4, 19.6), (11.4, 13.4, 19.6)],
        "body": _build_speedboat,
    },
    {
        "id": "cv_lamborghini", "name": "Limbo Aventura SVJ", "cat": "car", "price": 425000.0,
        "scale": 2.05, "sound_profile": "exotic",
        "speed": 192.0, "accel": 86.0, "tank": 75.0, "usage": 2.8, "trunk": 18,
        "primary": (244, 196, 18), "secondary": (22, 24, 28), "interior": (34, 34, 38),
        "caliper": (244, 196, 18), "rim_style": "yspoke", "grille_style": "honeycomb",
        "hb": (4.85, 1.82, 2.45), "wheel_r": 3.15, "wheel_w": 2.45,
        "wheels_m": {"wheel_fl": (-0.55, 11.15, -5.4), "wheel_fr": (16.55, 11.15, -5.4), "wheel_rl": (-0.55, 11.15, 20.4), "wheel_rr": (16.55, 11.15, 20.4)},
        "steering_m": (4.8, 15.6, 2.6), "seats_m": [(4.8, 11.8, 6.8), (11.2, 11.8, 6.8)],
        "body": _build_lamborghini,
    },
    {
        "id": "cv_cybertruck", "name": "Cyber Duck", "cat": "car", "price": 135000.0,
        "scale": 2.38, "sound_profile": "ev", "fuel_type": "ELECTRIC",
        "speed": 162.0, "accel": 84.0, "tank": 95.0, "usage": 1.4, "trunk": 45,
        "primary": (196, 204, 212), "secondary": (26, 28, 32), "interior": (42, 44, 48),
        "caliper": (212, 42, 36), "rim_style": "black", "grille_style": "slat",
        "hb": (5.05, 2.35, 2.55), "wheel_r": 3.85, "wheel_w": 2.65,
        "wheels_m": {"wheel_fl": (-0.3, 11.85, -5.6), "wheel_fr": (16.3, 11.85, -5.6), "wheel_rl": (-0.3, 11.85, 19.8), "wheel_rr": (16.3, 11.85, 19.8)},
        "steering_m": (4.8, 18.4, 0.2), "seats_m": [(4.8, 14.2, 3.0), (11.2, 14.2, 3.0), (4.8, 14.2, 10.5), (11.2, 14.2, 10.5)],
        "body": _build_cybertruck,
    },
    {
        "id": "cv_police", "name": "City Police Cruiser", "cat": "car", "price": 48000.0,
        "role_group": "police", "scale": 2.02, "sound_profile": "exotic",
        "speed": 158.0, "accel": 86.0, "tank": 72.0, "usage": 2.6, "trunk": 27,
        "primary": (26, 30, 38), "secondary": (242, 245, 248), "interior": (40, 42, 48),
        "caliper": (222, 38, 34), "rim_style": "black", "grille_style": "honeycomb",
        "hb": (4.9, 2.15, 2.35), "wheel_r": 3.4, "wheel_w": 2.8, "siren_bar_m": (8.0, 23.8, 7.6),
        "wheels_m": {"wheel_fl": (0.1, 11.4, -5.2), "wheel_fr": (15.9, 11.4, -5.2), "wheel_rl": (0.1, 11.4, 20.6), "wheel_rr": (15.9, 11.4, 20.6)},
        "steering_m": (4.8, 17.0, 2.8), "seats_m": [(4.8, 12.8, 7.2), (11.2, 12.8, 7.2), (4.8, 12.8, 16.0), (11.2, 12.8, 16.0)],
        "body": _build_police,
    },
    {
        "id": "cv_ambulance", "name": "City EMS Ambulance", "cat": "car", "price": 68000.0,
        "role_group": "hospital", "scale": 2.45, "sound_profile": "diesel",
        "speed": 122.0, "accel": 68.0, "tank": 160.0, "tank_max": 220.0, "usage": 3.0, "trunk": 45,
        "primary": (242, 244, 248), "secondary": (214, 34, 34), "interior": (48, 52, 58), "bed": (180, 186, 194),
        "caliper": (214, 34, 34), "rim_style": "commercial", "grille_style": "slat",
        "hb": (5.2, 2.8, 2.55), "wheel_r": 3.7, "wheel_w": 3.0, "siren_bar_m": (8.0, 28.1, 6.4),
        "wheels_m": {"wheel_fl": (-0.1, 11.7, -5.6), "wheel_fr": (16.1, 11.7, -5.6), "wheel_rl": (-0.1, 11.7, 21.8), "wheel_rr": (16.1, 11.7, 21.8)},
        "steering_m": (4.6, 18.4, -0.4), "seats_m": [(4.6, 14.4, 2.6), (11.4, 14.4, 2.6), (4.8, 14.4, 14.2), (11.2, 14.4, 14.2)],
        "body": _build_ambulance,
    },
    {
        "id": "cv_fire_truck", "name": "City Fire Engine", "cat": "car", "price": 92000.0,
        "role_group": "fire", "scale": 2.85, "sound_profile": "diesel",
        "speed": 108.0, "accel": 58.0, "tank": 220.0, "tank_max": 300.0, "usage": 3.8, "trunk": 54,
        "primary": (198, 28, 28), "secondary": (248, 206, 46), "interior": (46, 48, 52), "bed": (168, 174, 182),
        "caliper": (248, 206, 46), "rim_style": "commercial", "grille_style": "vertical_chrome",
        "hb": (5.5, 2.85, 2.6), "wheel_r": 3.9, "wheel_w": 3.2, "siren_bar_m": (8.0, 27.6, -6.8),
        "wheels_m": {"wheel_fl": (-0.2, 11.9, -6.8), "wheel_fr": (16.2, 11.9, -6.8), "wheel_ml": (-0.2, 11.9, 17.4), "wheel_mr": (16.2, 11.9, 17.4), "wheel_rl": (-0.2, 11.9, 24.8), "wheel_rr": (16.2, 11.9, 24.8)},
        "steering_m": (4.6, 19.2, -9.2), "seats_m": [(4.6, 15.0, -6.0), (11.4, 15.0, -6.0), (4.6, 15.0, -3.2), (11.4, 15.0, -3.2)],
        "body": _build_fire_truck,
    },
    {
        "id": "cv_taxi", "name": "City Yellow Taxi", "cat": "car", "price": 26000.0,
        "scale": 2.0, "sound_profile": "street",
        "speed": 112.0, "accel": 70.0, "tank": 65.0, "usage": 2.1, "trunk": 27,
        "primary": (246, 198, 22), "secondary": (24, 26, 30), "interior": (52, 48, 46),
        "caliper": (140, 146, 154), "rim_style": "5spoke", "grille_style": "slat",
        "hb": (4.9, 2.15, 2.35), "wheel_r": 3.4, "wheel_w": 2.7, "roof_sign_m": (8.0, 23.6, 8.2),
        "wheels_m": {"wheel_fl": (0.1, 11.4, -5.2), "wheel_fr": (15.9, 11.4, -5.2), "wheel_rl": (0.1, 11.4, 20.6), "wheel_rr": (15.9, 11.4, 20.6)},
        "steering_m": (4.8, 17.0, 2.8), "seats_m": [(4.8, 12.8, 7.2), (11.2, 12.8, 7.2), (4.8, 12.8, 16.0), (11.2, 12.8, 16.0)],
        "body": _build_taxi,
    },
    {
        "id": "cv_city_bus", "name": "City Transit Bus", "cat": "car", "price": 115000.0,
        "role_group": "transit", "scale": 2.95, "sound_profile": "diesel",
        "speed": 92.0, "accel": 46.0, "tank": 260.0, "tank_max": 350.0, "usage": 4.2, "trunk": 36,
        "primary": (240, 244, 248), "secondary": (32, 108, 198), "interior": (48, 56, 68), "bed": (92, 98, 106),
        "caliper": (140, 146, 154), "rim_style": "commercial", "grille_style": "slat",
        "hb": (5.8, 2.95, 2.6), "wheel_r": 3.7, "wheel_w": 3.1,
        "wheels_m": {"wheel_fl": (-0.1, 11.7, -6.8), "wheel_fr": (16.1, 11.7, -6.8), "wheel_rl": (-0.1, 11.7, 21.8), "wheel_rr": (16.1, 11.7, 21.8)},
        "steering_m": (4.6, 18.8, -10.8),
        "seats_m": [(4.6, 14.6, -6.0), (11.4, 14.6, -6.0), (4.6, 14.6, 3.0), (11.4, 14.6, 3.0), (4.6, 14.6, 12.0), (11.4, 14.6, 12.0), (4.6, 14.6, 21.0), (11.4, 14.6, 21.0)],
        "body": _build_city_bus,
    },
]


VANILLA_SOUND_PROFILES = {
    "exotic": (
        '{ start: { sound: "minecraft:entity.blaze.shoot", volume: 0.45, pitch: 0.65, duration: 0.6 }, '
        'idle: { sound: "minecraft:block.note_block.didgeridoo", volume: 0.35, pitch: 0.9, duration: 0.45 }, '
        'accelerate: { sound: "minecraft:entity.minecart.riding", volume: 0.55, pitch: 1.45, duration: 0.5 }, '
        'driving: { sound: "minecraft:entity.minecart.riding", volume: 0.5, pitch: 1.25, duration: 0.65 }, '
        'slowingDown: { sound: "minecraft:entity.minecart.riding", volume: 0.38, pitch: 0.85, duration: 0.55 } }',
        '{ enabled: true, sound: { sound: "minecraft:block.note_block.pling", volume: 0.9, pitch: 1.35, duration: 0.55 } }',
    ),
    "muscle": (
        '{ start: { sound: "minecraft:entity.ender_dragon.growl", volume: 0.3, pitch: 0.8, duration: 0.8 }, '
        'idle: { sound: "minecraft:block.note_block.bass", volume: 0.45, pitch: 0.6, duration: 0.45 }, '
        'accelerate: { sound: "minecraft:entity.minecart.riding", volume: 0.65, pitch: 0.82, duration: 0.55 }, '
        'driving: { sound: "minecraft:entity.minecart.riding", volume: 0.55, pitch: 0.72, duration: 0.7 }, '
        'slowingDown: { sound: "minecraft:block.piston.contract", volume: 0.35, pitch: 0.7, duration: 0.5 } }',
        '{ enabled: true, sound: { sound: "minecraft:item.goat_horn.sound.0", volume: 0.75, pitch: 0.9, duration: 1.1 } }',
    ),
    "street": (
        '{ start: { sound: "minecraft:block.piston.extend", volume: 0.45, pitch: 0.85, duration: 0.55 }, '
        'idle: { sound: "minecraft:block.note_block.bass", volume: 0.25, pitch: 0.75, duration: 0.55 }, '
        'accelerate: { sound: "minecraft:entity.minecart.riding", volume: 0.45, pitch: 1.12, duration: 0.55 }, '
        'driving: { sound: "minecraft:entity.minecart.riding", volume: 0.4, pitch: 1.0, duration: 0.7 }, '
        'slowingDown: { sound: "minecraft:entity.minecart.riding", volume: 0.3, pitch: 0.75, duration: 0.55 } }',
        '{ enabled: true, sound: { sound: "minecraft:item.goat_horn.sound.1", volume: 0.7, pitch: 1.15, duration: 0.9 } }',
    ),
    "utility": (
        '{ start: { sound: "minecraft:block.piston.extend", volume: 0.55, pitch: 0.7, duration: 0.65 }, '
        'idle: { sound: "minecraft:block.note_block.didgeridoo", volume: 0.3, pitch: 0.62, duration: 0.55 }, '
        'accelerate: { sound: "minecraft:entity.minecart.riding", volume: 0.55, pitch: 0.85, duration: 0.6 }, '
        'driving: { sound: "minecraft:entity.minecart.riding", volume: 0.48, pitch: 0.78, duration: 0.75 }, '
        'slowingDown: { sound: "minecraft:block.piston.contract", volume: 0.3, pitch: 0.65, duration: 0.55 } }',
        '{ enabled: true, sound: { sound: "minecraft:item.goat_horn.sound.2", volume: 0.8, pitch: 0.95, duration: 1.0 } }',
    ),
    "diesel": (
        '{ start: { sound: "minecraft:block.piston.contract", volume: 0.65, pitch: 0.55, duration: 0.8 }, '
        'idle: { sound: "minecraft:block.note_block.didgeridoo", volume: 0.4, pitch: 0.5, duration: 0.55 }, '
        'accelerate: { sound: "minecraft:entity.minecart.riding", volume: 0.7, pitch: 0.6, duration: 0.65 }, '
        'driving: { sound: "minecraft:entity.minecart.riding", volume: 0.6, pitch: 0.55, duration: 0.8 }, '
        'slowingDown: { sound: "minecraft:block.piston.contract", volume: 0.45, pitch: 0.5, duration: 0.6 } }',
        '{ enabled: true, sound: { sound: "minecraft:item.goat_horn.sound.3", volume: 0.9, pitch: 0.72, duration: 1.25 } }',
    ),
    "boat": (
        '{ start: { sound: "minecraft:entity.generic.splash", volume: 0.45, pitch: 0.9, duration: 0.6 }, '
        'idle: { sound: "minecraft:entity.boat.paddle_water", volume: 0.25, pitch: 0.7, duration: 0.7 }, '
        'accelerate: { sound: "minecraft:entity.boat.paddle_water", volume: 0.55, pitch: 1.2, duration: 0.5 }, '
        'driving: { sound: "minecraft:entity.player.swim", volume: 0.4, pitch: 0.95, duration: 0.65 }, '
        'slowingDown: { sound: "minecraft:entity.boat.paddle_water", volume: 0.35, pitch: 0.75, duration: 0.6 } }',
        '{ enabled: true, sound: { sound: "minecraft:block.note_block.chime", volume: 0.9, pitch: 0.85, duration: 0.9 } }',
    ),
    "ev": (
        '{ start: { sound: "minecraft:block.note_block.chime", volume: 0.30, pitch: 1.45, duration: 0.45 }, '
        'idle: { sound: "minecraft:block.beacon.ambient", volume: 0.08, pitch: 1.35, duration: 1.2 }, '
        'accelerate: { sound: "minecraft:block.amethyst_block.chime", volume: 0.24, pitch: 1.35, duration: 0.55 }, '
        'driving: { sound: "minecraft:block.beacon.ambient", volume: 0.20, pitch: 1.25, duration: 0.9 }, '
        'slowingDown: { sound: "minecraft:block.amethyst_block.chime", volume: 0.16, pitch: 0.92, duration: 0.5 } }',
        '{ enabled: true, sound: { sound: "minecraft:item.goat_horn.sound.1", volume: 0.75, pitch: 1.10, duration: 0.9 } }',
    ),
}


def _compute_eye_safe_seat_y(raw_sy_px: float, hb_h_blocks: float, scale: float = 2.0) -> float:
    """Places sitting eye height (seatY + 1.22) cleanly in the windshield sightline (68%-76% of roof height)."""
    base_y = (raw_sy_px - 8.0) * scale / 16.0 - 0.12
    target_min = hb_h_blocks * 0.68 - 1.22
    target_max = hb_h_blocks * 0.76 - 1.22
    return round(max(0.28, min(max(target_min, target_max), max(base_y, target_min))), 3)


def append_custom_15(zip_entries: dict[str, bytes], fleet_hjson_dir: Path) -> list[str]:
    """Generates all 15 iconic custom vehicles into zip_entries + fleet_hjson_dir."""
    generated: list[str] = []
    ns = "cityvehicles"

    for spec in CUSTOM_15:
        mid = spec["id"]
        sc = float(spec.get("scale", 2.0))
        tex_ref = f"{ns}:item/{mid}"
        tint_tex_ref = f"{ns}:item/{mid}_tint"

        # 1. Unified 256x256 seamless borderless Atlases (factory + neutral tint) for ALL 22 vehicles + key fob icons
        zip_entries[f"assets/{ns}/textures/item/{mid}.png"] = make_256_smooth_atlas(spec, tint_neutral=False)
        zip_entries[f"assets/{ns}/textures/item/{mid}_tint.png"] = make_256_smooth_atlas(spec, tint_neutral=True)
        key16, key32 = make_key_textures(spec["primary"])
        zip_entries[f"assets/{ns}/textures/item/pixel/{mid}_key.png"] = key16
        zip_entries[f"assets/{ns}/textures/item/{mid}_key.png"] = key32

        # 2. Sculpted Body models (factory + tintable) with zero coplanar Z-fighting
        elems_factory = spec["body"](False)
        elems_tint = spec["body"](True)
        resolve_z_fighting(elems_factory)
        resolve_z_fighting(elems_tint)
        body_factory = {"textures": {"0": tex_ref, "particle": tex_ref}, "elements": elems_factory}
        body_tint = {"textures": {"0": tint_tex_ref, "particle": tint_tex_ref}, "elements": elems_tint}
        zip_entries[f"assets/{ns}/models/item/{mid}/body.json"] = json.dumps(body_factory, separators=(",", ":")).encode("utf-8")
        zip_entries[f"assets/{ns}/models/item/{mid}/body_tint.json"] = json.dumps(body_tint, separators=(",", ":")).encode("utf-8")
        zip_entries[f"assets/{ns}/items/{mid}/body.json"] = json.dumps(
            {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/body"}}, separators=(",", ":")).encode("utf-8")
        zip_entries[f"assets/{ns}/items/{mid}/body_tint.json"] = json.dumps({
            "model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/body_tint",
                      "tints": [{"type": "minecraft:dye", "default": -1}]}
        }, separators=(",", ":")).encode("utf-8")

        # 3. Dual 16x16 GUI + 32x32 3D Keys
        k_item, k_gui, k_world = make_key_models(ns, mid)
        zip_entries[f"assets/{ns}/items/{mid}_key.json"] = json.dumps(k_item, separators=(",", ":")).encode("utf-8")
        zip_entries[f"assets/{ns}/models/item/pixel/{mid}_key.json"] = json.dumps(k_gui, separators=(",", ":")).encode("utf-8")
        zip_entries[f"assets/{ns}/models/item/{mid}_key.json"] = json.dumps(k_world, separators=(",", ":")).encode("utf-8")

        # 4. Parts list with proportional rig_off() alignment
        parts_lines = [
            f'      {{ id: "body", role: PAINTABLE_BODY, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/body", '
            f'tintableItemModel: "{ns}:{mid}/body_tint", xoffset: 0.0, yoffset: 0.0, zoffset: 0.0, '
            f'rotationOffset: 0.0, scale: {sc}, nativeTransform: true, paintable: true }}'
        ]

        # Wheels
        for wname, (mx, my, mz) in spec["wheels_m"].items():
            wjson = add_standard_wheel_json(tex_ref, spec["wheel_r"], spec["wheel_w"])
            zip_entries[f"assets/{ns}/models/item/{mid}/{wname}.json"] = json.dumps(wjson, separators=(",", ":")).encode("utf-8")
            zip_entries[f"assets/{ns}/items/{mid}/{wname}.json"] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/{wname}"}}, separators=(",", ":")).encode("utf-8")
            wrole = "FRONT_WHEEL" if wname.startswith("wheel_f") else "REAR_WHEEL"
            ox, oy, oz = rig_off(mx, my, mz, sc)
            parts_lines.append(
                f'      {{ id: "{wname}", role: {wrole}, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/{wname}", '
                f'xoffset: {ox}, yoffset: {oy}, zoffset: {oz}, '
                f'rotationOffset: 0.0, scale: {sc}, nativeTransform: true, paintable: false }}'
            )

        # Steering wheel
        smx, smy, smz = spec["steering_m"]
        sox, soy, soz = rig_off(smx, smy, smz, sc)
        zip_entries[f"assets/{ns}/models/item/{mid}/steering.json"] = json.dumps(make_steering_json(tex_ref), separators=(",", ":")).encode("utf-8")
        zip_entries[f"assets/{ns}/items/{mid}/steering.json"] = json.dumps(
            {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/steering"}}, separators=(",", ":")).encode("utf-8")
        parts_lines.append(
            f'      {{ id: "steering", role: STEERING_WHEEL, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/steering", '
            f'xoffset: {sox}, yoffset: {soy}, zoffset: {soz}, '
            f'rotationOffset: 0.0, scale: {sc}, nativeTransform: true, paintable: false }}'
        )

        # Optional boat propeller
        if "propeller_m" in spec:
            pmx, pmy, pmz = spec["propeller_m"]
            pox, poy, poz = rig_off(pmx, pmy, pmz, sc)
            zip_entries[f"assets/{ns}/models/item/{mid}/propeller.json"] = json.dumps(make_propeller_json(tex_ref), separators=(",", ":")).encode("utf-8")
            zip_entries[f"assets/{ns}/items/{mid}/propeller.json"] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/propeller"}}, separators=(",", ":")).encode("utf-8")
            parts_lines.append(
                f'      {{ id: "propeller", role: PROPELLER, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/propeller", '
                f'xoffset: {pox}, yoffset: {poy}, zoffset: {poz}, '
                f'rotationOffset: 0.0, scale: {sc}, nativeTransform: true, paintable: false }}'
            )

        # Optional amber warning beacon
        if "beacon_m" in spec:
            bmx, bmy, bmz = spec["beacon_m"]
            box_x, boy, boz = rig_off(bmx, bmy, bmz, sc)
            zip_entries[f"assets/{ns}/models/item/{mid}/beacon.json"] = json.dumps(make_beacon_json(tex_ref), separators=(",", ":")).encode("utf-8")
            zip_entries[f"assets/{ns}/items/{mid}/beacon.json"] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/beacon"}}, separators=(",", ":")).encode("utf-8")
            parts_lines.append(
                f'      {{ id: "beacon", role: SIREN_LIGHT, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/beacon", '
                f'xoffset: {box_x}, yoffset: {boy}, zoffset: {boz}, '
                f'rotationOffset: 0.0, scale: {sc}, nativeTransform: true, paintable: false }}'
            )

        # Optional split red/blue police/EMS/fire emergency lightbar
        if "siren_bar_m" in spec:
            smx, smy, smz = spec["siren_bar_m"]
            for side, mx_off, role in (("red", -3.4, "SIREN_RED"), ("blue", 3.4, "SIREN_BLUE")):
                s_id = f"siren_{side}"
                sx, sy, sz = rig_off(smx + mx_off, smy, smz, sc)
                zip_entries[f"assets/{ns}/models/item/{mid}/{s_id}.json"] = json.dumps(make_siren_half_json(tex_ref, side), separators=(",", ":")).encode("utf-8")
                zip_entries[f"assets/{ns}/items/{mid}/{s_id}.json"] = json.dumps(
                    {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/{s_id}"}}, separators=(",", ":")).encode("utf-8")
                parts_lines.append(
                    f'      {{ id: "{s_id}", role: {role}, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/{s_id}", '
                    f'xoffset: {sx}, yoffset: {sy}, zoffset: {sz}, '
                    f'rotationOffset: 0.0, scale: {sc}, nativeTransform: true, paintable: false }}'
                )

        # Optional illuminated taxi roof sign
        if "roof_sign_m" in spec:
            rmx, rmy, rmz = spec["roof_sign_m"]
            rx, ry, rz = rig_off(rmx, rmy, rmz, sc)
            zip_entries[f"assets/{ns}/models/item/{mid}/roof_sign.json"] = json.dumps(make_roof_sign_json(tex_ref), separators=(",", ":")).encode("utf-8")
            zip_entries[f"assets/{ns}/items/{mid}/roof_sign.json"] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/roof_sign"}}, separators=(",", ":")).encode("utf-8")
            parts_lines.append(
                f'      {{ id: "roof_sign", role: ROOF_SIGN, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/roof_sign", '
                f'xoffset: {rx}, yoffset: {ry}, zoffset: {rz}, '
                f'rotationOffset: 0.0, scale: {sc}, nativeTransform: true, paintable: false }}'
            )

        # Optional articulated dump bed (rear-hinged tilting bed!)
        if "dump_bed_m" in spec:
            dmx, dmy, dmz = spec["dump_bed_m"]
            dox, doy, doz = rig_off(dmx, dmy, dmz, sc)
            bed_elems = _build_dump_bed(False)
            resolve_z_fighting(bed_elems)
            bed_json = {"textures": {"0": tex_ref, "particle": tex_ref}, "elements": bed_elems}
            zip_entries[f"assets/{ns}/models/item/{mid}/dump_bed.json"] = json.dumps(bed_json, separators=(",", ":")).encode("utf-8")
            zip_entries[f"assets/{ns}/items/{mid}/dump_bed.json"] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"{ns}:item/{mid}/dump_bed"}}, separators=(",", ":")).encode("utf-8")
            parts_lines.append(
                f'      {{ id: "dump_bed", role: DUMP_BED, material: LEATHER_BOOTS, itemModel: "{ns}:{mid}/dump_bed", '
                f'xoffset: {dox}, yoffset: {doy}, zoffset: {doz}, '
                f'rotationOffset: 0.0, scale: {sc}, nativeTransform: true, paintable: false }}'
            )

        # 5. Seats & hitboxes scaled proportionally with vehicle scale
        s_ratio = sc / 2.0
        hb_l = round(spec["hb"][0] * s_ratio, 2)
        hb_h = round(spec["hb"][1] * s_ratio, 2)
        hb_w = round(spec["hb"][2] * s_ratio, 2)
        seat_lines = []
        for idx, (mx, my, mz) in enumerate(spec["seats_m"]):
            is_driver = "true" if idx == 0 else "false"
            seat_x = round((8.0 - mz) * sc / 16.0, 3)
            seat_z = round((8.0 - mx) * sc / 16.0, 3)
            seat_y = _compute_eye_safe_seat_y(my, hb_h, sc)
            seat_lines.append(
                f'    {{ type: seat, steer: {is_driver}, xoffset: {seat_x}, yoffset: {seat_y}, zoffset: {seat_z} }}'
            )

        flatbed_block = ""
        if "flatbed" in spec:
            fb = spec["flatbed"]
            flatbed_block = (
                f'  flatbed: {{ deckY: {fb["deckY"]}, deckZ: {fb["deckZ"]}, '
                f'rampEndZ: {fb["rampEndZ"]}, maxVehicleLength: {fb["maxVehicleLength"]} }}\n'
            )

        role_line = f'  requiredRoleGroup: "{spec["role_group"]}"\n' if spec.get("role_group") else ""
        sounds_str, horn_str = VANILLA_SOUND_PROFILES[spec.get("sound_profile", "street")]
        fuel_type = spec.get("fuel_type", "GASOLINE")
        tank_max = spec.get("tank_max", round(spec["tank"] * 1.4, 1))
        exhaust_line = "  exhaust: { enabled: false }\n" if fuel_type == "ELECTRIC" else ""
        hjson_text = (
            "{\n"
            f'  id: "{mid}"\n'
            f'  displayName: "{spec["name"]}"\n'
            f'  typeId: "{spec["cat"]}"\n'
            + role_line +
            f'  iconItemModel: "{ns}:{mid}/body"\n'
            f'  price: {spec["price"]}\n'
            f'  trunkSize: {spec["trunk"]}\n'
            f'  maxSpeed: {{ base: {spec["speed"]}, max: {round(spec["speed"] * 1.25, 1)}, step: 5.0, upgradeCost: 1500.0 }}\n'
            f'  acceleration: {{ base: {spec["accel"]}, max: {round(min(100.0, spec["accel"] + 25.0), 1)}, step: 5.0, upgradeCost: 1250.0 }}\n'
            f'  fuelTank: {{ base: {spec["tank"]}, max: {tank_max}, step: 5.0, upgradeCost: 1000.0 }}\n'
            '  turningRadius: { base: 9.0, max: 14.0, step: 1.0, upgradeCost: 900.0 }\n'
            f'  fuel: {{ usage: {spec["usage"]}, typeId: "{fuel_type}" }}\n'
            + exhaust_line +
            f'  sounds: {sounds_str}\n'
            f'  horn: {horn_str}\n'
            f'  hitbox: {{ length: {hb_l}, width: {hb_w}, height: {hb_h} }}\n'
            + flatbed_block +
            '  permissions: { sitWithoutRidePermission: true }\n'
            '  parts: [\n'
            + "\n".join(seat_lines) + "\n"
            '  ]\n'
            '  rig: {\n'
            '    nativeTransform: true\n'
            f'    scale: {sc}\n'
            '    parts: [\n'
            + "\n".join(parts_lines) + "\n"
            '    ]\n'
            '  }\n'
            '}\n'
        )
        (fleet_hjson_dir / f"{mid}.hjson").write_text(hjson_text, encoding="utf-8")
        generated.append(f"vehicles/fleet/{mid}.hjson")

    return generated
