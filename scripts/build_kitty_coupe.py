#!/usr/bin/env python3
"""
Builds the aggressively Hello Kitty Nissan Skyline GT-R (`cv_kitty_coupe`) in `assets_bbmodel/cv_kitty_coupe/`
from `assets_bbmodel/cv_sport_coupe/`:
- Recolors all primary blue paint pixels into bubblegum-pink (#FF74B8) & hot-pink (#E82E8A) livery.
- Paints dedicated solid swatches + a crisp 32x32 pixel-art Hello Kitty face & red bow decal
  inside the unused bottom-right UV quadrant (192..256, 192..256).
- Adds sculpted 3D Hello Kitty geometry (ears + inner ears, oversized cherry-red roof bow + tails,
  front bumper whiskers + golden nose + cute eyes, hood face decal plate, rear wing bow, and pink side skirts).
"""

from __future__ import annotations

import copy
import json
import pathlib
import struct
import zlib

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / "assets_bbmodel" / "cv_sport_coupe"
DST = ROOT / "assets_bbmodel" / "cv_kitty_coupe"


def _read_png_rgba(path: pathlib.Path) -> tuple[int, int, list[bytearray]]:
    data = path.read_bytes()
    pos = 8
    idat = b""
    w = h = bd = ctype = 0
    while pos < len(data):
        ln = struct.unpack(">I", data[pos:pos + 4])[0]
        tp = data[pos + 4:pos + 8]
        pl = data[pos + 8:pos + 8 + ln]
        pos += 12 + ln
        if tp == b"IHDR":
            w, h, bd, ctype = struct.unpack(">IIBB", pl[:10])
        elif tp == b"IDAT":
            idat += pl
    raw = zlib.decompress(idat)
    bpp = 4 if ctype == 6 else 3
    stride = w * bpp
    rows: list[bytearray] = []
    p = 0
    for y in range(h):
        ft = raw[p]; p += 1
        row = bytearray(raw[p:p + stride]); p += stride
        if ft == 1:
            for i in range(bpp, stride):
                row[i] = (row[i] + row[i - bpp]) & 255
        elif ft == 2 and rows:
            for i in range(stride):
                row[i] = (row[i] + rows[-1][i]) & 255
        elif ft == 3:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                b = rows[-1][i] if rows else 0
                row[i] = (row[i] + ((a + b) >> 1)) & 255
        elif ft == 4:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                b = rows[-1][i] if rows else 0
                c = rows[-1][i - bpp] if (rows and i >= bpp) else 0
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                row[i] = (row[i] + pr) & 255
        if bpp == 3:
            rgba = bytearray(w * 4)
            for x in range(w):
                rgba[x * 4] = row[x * 3]
                rgba[x * 4 + 1] = row[x * 3 + 1]
                rgba[x * 4 + 2] = row[x * 3 + 2]
                rgba[x * 4 + 3] = 255
            rows.append(rgba)
        else:
            rows.append(row)
    return w, h, rows


def _write_png_rgba(path: pathlib.Path, w: int, h: int, rows: list[bytearray]) -> None:
    def chunk(ctype: bytes, payload: bytes) -> bytes:
        crc = zlib.crc32(ctype + payload) & 0xFFFFFFFF
        return struct.pack(">I", len(payload)) + ctype + payload + struct.pack(">I", crc)

    raw = bytearray()
    for y in range(h):
        raw.append(0)
        raw.extend(rows[y])
    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + chunk(b"IEND", b""))


def _fill_rect(rows: list[bytearray], x0: int, y0: int, x1: int, y1: int, rgb: tuple[int, int, int]) -> None:
    for y in range(y0, y1):
        row = rows[y]
        for x in range(x0, x1):
            row[x * 4] = rgb[0]
            row[x * 4 + 1] = rgb[1]
            row[x * 4 + 2] = rgb[2]
            row[x * 4 + 3] = 255


def _uv_box(px0: int, py0: int, px1: int, py1: int) -> list[float]:
    # 256x256 texture mapped onto 0..16 UV units
    s = 16.0 / 256.0
    return [round(px0 * s, 4), round(py0 * s, 4), round(px1 * s, 4), round(py1 * s, 4)]


def _draw_kitty_face(rows: list[bytearray], ox: int, oy: int) -> None:
    """Paints a crisp 32x32 pixel-art Hello Kitty face with cherry-red bow & golden nose."""
    PINK_BG = (255, 118, 184)
    WHITE = (255, 248, 252)
    OUT = (52, 24, 42)
    RED = (232, 28, 79)
    RED_HI = (255, 92, 132)
    GOLD = (255, 210, 63)
    EYE = (36, 18, 30)

    _fill_rect(rows, ox, oy, ox + 32, oy + 32, PINK_BG)

    def px(x: int, y: int, c: tuple[int, int, int]) -> None:
        if 0 <= x < 32 and 0 <= y < 32:
            r = rows[oy + y]
            r[(ox + x) * 4] = c[0]
            r[(ox + x) * 4 + 1] = c[1]
            r[(ox + x) * 4 + 2] = c[2]
            r[(ox + x) * 4 + 3] = 255

    # Ears (upper-left & upper-right)
    for x in range(6, 12):
        for y in range(4, 11):
            if (x - 6) + (y - 4) >= 1 and (11 - x) >= (10 - y) * 0.4:
                px(x, y, WHITE)
    for x in range(20, 26):
        for y in range(4, 11):
            if (25 - x) + (y - 4) >= 1 and (x - 20) >= (10 - y) * 0.4:
                px(x, y, WHITE)

    # Rounded oval head (center 16, 18)
    for y in range(9, 27):
        for x in range(4, 28):
            dx = (x - 15.5) / 11.2
            dy = (y - 17.5) / 8.2
            d = dx * dx + dy * dy
            if d <= 1.0:
                px(x, y, OUT if d > 0.84 else WHITE)

    # Whiskers (3 per side extending outside face)
    for wy in (16, 19, 22):
        for wx in range(1, 7):
            px(wx, wy, OUT)
        for wx in range(25, 31):
            px(wx, wy, OUT)

    # Cute oval eyes
    for ey in range(17, 20):
        for ex in (10, 11, 20, 21):
            px(ex, ey, EYE)

    # Golden nose
    for ny in (19, 20):
        for nx in (15, 16):
            px(nx, ny, GOLD)

    # Iconic cherry-red bow on upper-right ear
    _fill_rect(rows, ox + 17, oy + 6, ox + 22, oy + 11, RED)
    _fill_rect(rows, ox + 23, oy + 7, ox + 28, oy + 12, RED)
    _fill_rect(rows, ox + 21, oy + 8, ox + 24, oy + 11, RED_HI)
    px(18, 7, WHITE)
    px(25, 8, WHITE)


def _cube(name: str, frm: list[float], to: list[float], uv: list[float], rot: list[float] | None = None, origin: list[float] | None = None) -> tuple[dict, dict]:
    cx = (frm[0] + to[0]) * 0.5
    cy = (frm[1] + to[1]) * 0.5
    cz = (frm[2] + to[2]) * 0.5
    org = origin if origin is not None else [round(cx, 3), round(cy, 3), round(cz, 3)]
    ang = 0.0
    axis = "y"
    rvec = rot if rot is not None else [0, 0, 0]
    for idx, ax in enumerate(("x", "y", "z")):
        if abs(rvec[idx]) > 0.001:
            axis = ax
            ang = float(rvec[idx])
            break
    faces = {f: {"uv": uv, "texture": "#0"} for f in ("north", "east", "south", "west", "up", "down")}
    elem = {
        "name": name,
        "from": [round(v, 3) for v in frm],
        "to": [round(v, 3) for v in to],
        "faces": faces,
    }
    if abs(ang) > 0.001:
        elem["rotation"] = {"angle": ang, "axis": axis, "origin": [round(v, 3) for v in org]}
    mcube = {
        "name": name,
        "parent": "body",
        "from": elem["from"],
        "to": elem["to"],
        "origin": [round(v, 3) for v in org],
        "rotation": rvec,
        "inflate": 0,
    }
    return elem, mcube


def main() -> None:
    DST.mkdir(parents=True, exist_ok=True)
    w, h, rows = _read_png_rgba(SRC / "texture.png")
    raw = copy.deepcopy(json.loads((SRC / "raw_model.json").read_text()))
    man = copy.deepcopy(json.loads((SRC / "manifest.json").read_text()))
    man["id"] = "cv_kitty_coupe"

    # Collect UV pixel bounding boxes for glass_* elements so translucent windshields stay clear
    glass_boxes: list[tuple[int, int, int, int]] = []
    for elem in raw.get("elements", []):
        if elem.get("name", "").startswith("glass"):
            for face in elem.get("faces", {}).values():
                uv = face.get("uv")
                if uv and len(uv) == 4:
                    u0, v0, u1, v1 = uv
                    x0 = max(0, int(min(u0, u1) * 16.0) - 1)
                    y0 = max(0, int(min(v0, v1) * 16.0) - 1)
                    x1 = min(w, int(max(u0, u1) * 16.0) + 1)
                    y1 = min(h, int(max(v0, v1) * 16.0) + 1)
                    glass_boxes.append((x0, y0, x1, y1))

    # 1. Aggressively recolor blue paint pixels -> bubblegum pink & hot pink!
    for y in range(h):
        row = rows[y]
        for x in range(w):
            # Leave unused bottom-right quadrant for our new swatches & face decal
            if x >= 192 and y >= 192:
                continue
            r, g, b, a = row[x * 4], row[x * 4 + 1], row[x * 4 + 2], row[x * 4 + 3]
            if a < 250:
                continue
            if any(x0 <= x < x1 and y0 <= y < y1 for x0, y0, x1, y1 in glass_boxes):
                continue
            # Detect blue/cyan Skyline paint pixels (b strongly exceeds r)
            if b > r + 22 and b >= g:
                lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                # Map dark blue -> hot magenta-pink, mid blue -> bubblegum pink, light blue -> pastel blush
                if lum < 0.30:
                    nr, ng, nb = 178 + int(lum * 160), 28 + int(lum * 90), 98 + int(lum * 150)
                elif lum < 0.58:
                    t = (lum - 0.30) / 0.28
                    nr = 226 + int(t * 29)
                    ng = 62 + int(t * 74)
                    nb = 148 + int(t * 50)
                else:
                    t = min(1.0, (lum - 0.58) / 0.42)
                    nr = 255
                    ng = 136 + int(t * 88)
                    nb = 198 + int(t * 48)
                row[x * 4] = min(255, nr)
                row[x * 4 + 1] = min(255, ng)
                row[x * 4 + 2] = min(255, nb)

    # 2. Paint dedicated crisp swatches in bottom-right unused UV quadrant (192..256, 192..256)
    _fill_rect(rows, 192, 192, 208, 208, (255, 248, 252))  # Pearl White (ears, bow highlights)
    _fill_rect(rows, 208, 192, 224, 208, (255, 118, 184))  # Bubblegum Pink (inner ear, skirts)
    _fill_rect(rows, 224, 192, 240, 208, (232, 28, 79))    # Cherry Red (iconic Hello Kitty bow)
    _fill_rect(rows, 240, 192, 256, 208, (255, 210, 63))   # Golden Nose (#FFD23F)
    _fill_rect(rows, 192, 208, 208, 224, (42, 18, 34))     # Whiskers / Eyes (dark plum)
    _fill_rect(rows, 208, 208, 224, 224, (255, 46, 147))   # Hot Pink Neon (underglow/trim)
    _draw_kitty_face(rows, 224, 208)                       # 32x32 crisp Hello Kitty hood decal!

    UV_WHITE = _uv_box(194, 194, 206, 206)
    UV_PINK = _uv_box(210, 194, 222, 206)
    UV_RED = _uv_box(226, 194, 238, 206)
    UV_GOLD = _uv_box(242, 194, 254, 206)
    UV_PLUM = _uv_box(194, 210, 206, 222)
    UV_HOTPINK = _uv_box(210, 210, 222, 222)
    UV_FACE = _uv_box(224, 208, 256, 240)

    _write_png_rgba(DST / "texture.png", w, h, rows)

    # 3. Remove hood vents so the show-car hood decal has zero clipping
    removed = {"trim_hood_vent_r", "trim_hood_vent_l"}
    raw["elements"] = [e for e in raw["elements"] if e.get("name") not in removed]
    man["cubes"] = [c for c in man["cubes"] if c.get("name") not in removed]

    additions: list[tuple[dict, dict]] = []

    # Sculpted 3D Roof Kitty Ears (left & right front roof corners, flush on roof y=19.9)
    # Right ear (driver side RHD)
    additions.append(_cube("trim_kitty_ear_r_base", [2.4, 19.75, 4.9], [5.8, 22.1, 6.2], UV_WHITE))
    additions.append(_cube("trim_kitty_ear_r_tip", [3.0, 22.11, 5.05], [5.2, 23.4, 6.05], UV_WHITE))
    additions.append(_cube("trim_kitty_ear_r_in", [3.1, 20.1, 4.68], [5.1, 22.0, 4.89], UV_PINK))
    # Left ear
    additions.append(_cube("trim_kitty_ear_l_base", [10.2, 19.75, 4.9], [13.6, 22.1, 6.2], UV_WHITE))
    additions.append(_cube("trim_kitty_ear_l_tip", [10.8, 22.11, 5.05], [13.0, 23.4, 6.05], UV_WHITE))
    additions.append(_cube("trim_kitty_ear_l_in", [10.9, 20.1, 4.68], [12.9, 22.0, 4.89], UV_PINK))

    # Oversized 3D Cherry-Red Hello Kitty Bow on Left Ear (iconic asymmetric placement!)
    additions.append(_cube("trim_kitty_bow_knot", [9.4, 20.6, 3.6], [11.0, 22.2, 4.9], UV_RED))
    additions.append(_cube("trim_kitty_bow_loop_r", [6.8, 20.2, 3.7], [9.35, 22.5, 4.8], UV_RED, [0, 0, -12], [9.35, 21.35, 4.25]))
    additions.append(_cube("trim_kitty_bow_loop_l", [11.05, 20.2, 3.7], [13.6, 22.5, 4.8], UV_RED, [0, 0, 12], [11.05, 21.35, 4.25]))
    additions.append(_cube("trim_kitty_bow_hi_r", [7.6, 21.5, 3.56], [8.5, 22.1, 3.69], UV_WHITE))
    additions.append(_cube("trim_kitty_bow_hi_l", [11.9, 21.5, 3.56], [12.8, 22.1, 3.69], UV_WHITE))

    # Cute Front Bumper: Golden Nose, Dark-Plum Eyes & 3 Whiskers per side!
    additions.append(_cube("trim_kitty_nose", [7.15, 11.45, -11.9], [8.85, 12.15, -11.52], UV_GOLD))
    additions.append(_cube("trim_kitty_eye_r", [4.3, 12.25, -11.82], [5.35, 12.95, -11.52], UV_PLUM))
    additions.append(_cube("trim_kitty_eye_l", [10.65, 12.25, -11.82], [11.7, 12.95, -11.52], UV_PLUM))
    for i, wy in enumerate((10.1, 10.95, 11.8)):
        ang = (i - 1) * 7.0
        additions.append(_cube(f"trim_kitty_whisker_r{i}", [0.2, wy, -11.84], [3.3, wy + 0.34, -11.54], UV_PLUM, [0, 0, ang], [3.3, wy + 0.17, -11.69]))
        additions.append(_cube(f"trim_kitty_whisker_l{i}", [12.7, wy, -11.84], [15.8, wy + 0.34, -11.54], UV_PLUM, [0, 0, -ang], [12.7, wy + 0.17, -11.69]))

    # Rear GT Wing Cherry-Red Mini-Bow + Hot-Pink Endplate Stripes
    additions.append(_cube("trim_kitty_wing_knot", [7.35, 18.45, 22.7], [8.65, 19.65, 23.95], UV_RED))
    additions.append(_cube("trim_kitty_wing_bow_r", [5.3, 18.55, 22.8], [7.3, 19.75, 23.85], UV_RED, [0, 0, -10], [7.3, 19.15, 23.3]))
    additions.append(_cube("trim_kitty_wing_bow_l", [8.7, 18.55, 22.8], [10.7, 19.75, 23.85], UV_RED, [0, 0, 10], [8.7, 19.15, 23.3]))
    additions.append(_cube("trim_kitty_wing_stripe_r", [0.42, 17.3, 22.0], [0.54, 18.7, 24.7], UV_HOTPINK))
    additions.append(_cube("trim_kitty_wing_stripe_l", [15.46, 17.3, 22.0], [15.58, 18.7, 24.7], UV_HOTPINK))

    # Crisp 32x32 Pixel-Art Hello Kitty Face Decal Plate on the Hood (flush above paint_hood y=14.2)
    face_elem, face_mc = _cube("trim_kitty_hood_decal", [4.6, 14.21, -8.8], [11.4, 14.29, -2.0], UV_FACE)
    # Rotate 180 deg so ears/bow point back toward the windshield (+z) and chin faces the front bumper (-z)
    face_elem["faces"]["up"]["rotation"] = 180
    # Only put the full face graphic on the `up` face so edges stay crisp pink
    for f in ("north", "east", "south", "west", "down"):
        face_elem["faces"][f]["uv"] = UV_PINK
    additions.append((face_elem, face_mc))

    # Hot-Pink Side Skirt Accent Glow Bars
    additions.append(_cube("trim_kitty_skirt_r", [-0.15, 8.75, 1.2], [0.25, 9.25, 14.8], UV_HOTPINK))
    additions.append(_cube("trim_kitty_skirt_l", [15.75, 8.75, 1.2], [16.15, 9.25, 14.8], UV_HOTPINK))

    for elem, mcube in additions:
        raw["elements"].append(elem)
        man["cubes"].append(mcube)

    (DST / "raw_model.json").write_text(json.dumps(raw, indent=2))
    (DST / "manifest.json").write_text(json.dumps(man, indent=2))
    print(f"Built cv_kitty_coupe: {len(raw['elements'])} elements, {len(additions)} Hello Kitty 3D additions!")


if __name__ == "__main__":
    main()
