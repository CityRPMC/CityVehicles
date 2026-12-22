#!/usr/bin/env python3
"""
Overrides cv_lamborghini and cv_cybertruck in the CityVehicles default pack
using the handcrafted Blockbench 5.1.4 exports in assets_bbmodel/<id>/.

For each vehicle id present under assets_bbmodel/:
- Reads raw_model.json, manifest.json, and texture.png (256x256 per-face UV atlas).
- Uses manifest.json group hierarchy & pivots to split elements cleanly into:
    body, body_tint, wheel_fl, wheel_fr, wheel_rl, wheel_rr, steering
- Recenters each wheel and steering wheel around (8, 8, 8) (including rotation.origin)
  so CityVehicles' VehicleRenderer spins and steers them with zero wobble.
- Marks ONLY `paint_*` elements with `tintindex: 0` on all faces in body_tint.json.
- Desaturates ONLY the UV pixel rectangles used by `paint_*` faces in <id>_tint.png
  to high-value neutral grayscale luminance so RGB dye tinting & VIP FX wraps preserve
  3D ambient occlusion bevels while carbon, glass, lights, rims, calipers & interior stay full-color.
- Updates the matching fleet/<id>.hjson rig offsets from the exact Blockbench group pivots.
"""

from __future__ import annotations

import copy
import json
import re
import struct
import zlib
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parent.parent
ASSETS_BBMODEL_DIR = REPO_ROOT / "assets_bbmodel"

TARGET_SCALES: dict[str, float] = {
    "cv_lamborghini": 2.05,
    "cv_cybertruck": 2.38,
}

BODY_SUBGROUPS = {
    "root",
    "body",
    "chassis_lower",
    "body_paint",
    "aero_carbon",
    "aero_cladding",
    "glass_pillars",
    "lights",
    "interior",
}

PART_GROUPS = ("wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr", "steering")


def _round_list(vals: list[float], digits: int = 4) -> list[float]:
    return [round(float(v), digits) for v in vals]


def _clamp_bounds(val: float) -> float:
    return max(-15.99, min(31.99, float(val)))


def _clamp_angle(val: float) -> float:
    return max(-45.0, min(45.0, float(val)))


def _paeth(a: int, b: int, c: int) -> int:
    p = a + b - c
    pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
    if pa <= pb and pa <= pc:
        return a
    return b if pb <= pc else c


def _decode_png_rgba(png_bytes: bytes) -> tuple[int, int, bytearray]:
    """Minimal pure-stdlib PNG decoder (8-bit RGB/RGBA, non-interlaced)."""
    assert png_bytes[:8] == b"\x89PNG\r\n\x1a\n", "Not a PNG file"
    pos = 8
    idat = bytearray()
    w = h = bit_depth = color_type = 0
    while pos < len(png_bytes):
        length = struct.unpack(">I", png_bytes[pos : pos + 4])[0]
        ctype = png_bytes[pos + 4 : pos + 8]
        chunk = png_bytes[pos + 8 : pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            w, h, bit_depth, color_type, _, _, interlace = struct.unpack(">IIBBBBB", chunk)
            if bit_depth != 8 or color_type not in (2, 6) or interlace != 0:
                raise RuntimeError(f"Unsupported PNG format: depth={bit_depth} color={color_type} interlace={interlace}")
        elif ctype == b"IDAT":
            idat.extend(chunk)
        elif ctype == b"IEND":
            break
    bpp = 4 if color_type == 6 else 3
    stride = w * bpp
    raw = zlib.decompress(bytes(idat))
    out = bytearray(w * h * 4)
    prev = bytearray(stride)
    idx = 0
    for y in range(h):
        ftype = raw[idx]
        idx += 1
        row = bytearray(raw[idx : idx + stride])
        idx += stride
        if ftype == 1:
            for i in range(bpp, stride):
                row[i] = (row[i] + row[i - bpp]) & 0xFF
        elif ftype == 2:
            for i in range(stride):
                row[i] = (row[i] + prev[i]) & 0xFF
        elif ftype == 3:
            for i in range(stride):
                left = row[i - bpp] if i >= bpp else 0
                row[i] = (row[i] + ((left + prev[i]) >> 1)) & 0xFF
        elif ftype == 4:
            for i in range(stride):
                a = row[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                row[i] = (row[i] + _paeth(a, b, c)) & 0xFF
        prev = row
        dst = y * w * 4
        if bpp == 4:
            out[dst : dst + w * 4] = row
        else:
            for x in range(w):
                s = x * 3
                d = dst + x * 4
                out[d], out[d + 1], out[d + 2], out[d + 3] = row[s], row[s + 1], row[s + 2], 255
    return w, h, out


def _encode_png_rgba(w: int, h: int, pixels: bytearray) -> bytes:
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


def _apply_glass_alpha(px: bytearray, w: int, h: int, glass_uv_rects: list[tuple[float, float, float, float]], alpha: int = 105) -> None:
    """Make windshield UV pixels translucent (alpha=105) so exteriors stay glossy while interiors shine through."""
    sx, sy = w / 16.0, h / 16.0
    visited: set[tuple[int, int]] = set()
    for u0, v0, u1, v1 in glass_uv_rects:
        x0 = max(0, int(min(u0, u1) * sx))
        y0 = max(0, int(min(v0, v1) * sy))
        x1 = min(w, max(x0 + 1, int(round(max(u0, u1) * sx))))
        y1 = min(h, max(y0 + 1, int(round(max(v0, v1) * sy))))
        for y in range(y0, y1):
            for x in range(x0, x1):
                if (x, y) in visited:
                    continue
                visited.add((x, y))
                i = (y * w + x) * 4
                if px[i + 3] > 0:
                    px[i + 3] = min(px[i + 3], alpha)


def _build_tint_texture(
    png_bytes: bytes,
    paint_uv_rects: list[tuple[float, float, float, float]],
    glass_uv_rects: list[tuple[float, float, float, float]],
) -> bytes:
    """Create <id>_tint.png by desaturating ONLY paint_* UV pixel rectangles to neutral luminance."""
    w, h, px = _decode_png_rgba(png_bytes)
    sx, sy = w / 16.0, h / 16.0

    visited: set[tuple[int, int]] = set()
    for u0, v0, u1, v1 in paint_uv_rects:
        x0 = max(0, int(min(u0, u1) * sx))
        y0 = max(0, int(min(v0, v1) * sy))
        x1 = min(w, max(x0 + 1, int(round(max(u0, u1) * sx))))
        y1 = min(h, max(y0 + 1, int(round(max(v0, v1) * sy))))
        for y in range(y0, y1):
            for x in range(x0, x1):
                if (x, y) in visited:
                    continue
                visited.add((x, y))
                i = (y * w + x) * 4
                r, g, b, a = px[i], px[i + 1], px[i + 2], px[i + 3]
                if a == 0:
                    continue
                lum = 0.299 * r + 0.587 * g + 0.114 * b
                boosted = int(max(95, min(252, round(lum * 1.12 + 18))))
                px[i], px[i + 1], px[i + 2] = boosted, boosted, boosted

    _apply_glass_alpha(px, w, h, glass_uv_rects, alpha=105)
    return _encode_png_rgba(w, h, px)


def _optimize_png(png_bytes: bytes, glass_uv_rects: list[tuple[float, float, float, float]]) -> bytes:
    w, h, px = _decode_png_rgba(png_bytes)
    _apply_glass_alpha(px, w, h, glass_uv_rects, alpha=105)
    return _encode_png_rgba(w, h, px)


def _translate_elem(elem: dict[str, Any], dx: float, dy: float, dz: float) -> dict[str, Any]:
    e = copy.deepcopy(elem)
    e["from"] = _round_list([_clamp_bounds(e["from"][0] + dx), _clamp_bounds(e["from"][1] + dy), _clamp_bounds(e["from"][2] + dz)])
    e["to"] = _round_list([_clamp_bounds(e["to"][0] + dx), _clamp_bounds(e["to"][1] + dy), _clamp_bounds(e["to"][2] + dz)])
    if "rotation" in e and e["rotation"]:
        rot = e["rotation"]
        if "origin" in rot:
            rot["origin"] = _round_list([rot["origin"][0] + dx, rot["origin"][1] + dy, rot["origin"][2] + dz])
        if "angle" in rot:
            rot["angle"] = round(_clamp_angle(rot["angle"]), 3)
    return e


def _clean_elem(elem: dict[str, Any]) -> dict[str, Any]:
    e = copy.deepcopy(elem)
    e["from"] = _round_list([_clamp_bounds(v) for v in e["from"]])
    e["to"] = _round_list([_clamp_bounds(v) for v in e["to"]])
    rot = e.get("rotation")
    if rot:
        if "angle" in rot:
            ang = round(_clamp_angle(rot["angle"]), 3)
            if abs(ang) < 1e-4:
                del e["rotation"]
            else:
                rot["angle"] = ang
                if "origin" in rot:
                    rot["origin"] = _round_list(rot["origin"])
        else:
            # Convert Blockbench 5.1.4 multi-axis {x, y, z, origin} to dominant single-axis
            axes = [("x", float(rot.get("x", 0))), ("y", float(rot.get("y", 0))), ("z", float(rot.get("z", 0)))]
            dom_axis, dom_ang = max(axes, key=lambda pair: abs(pair[1]))
            dom_ang = round(_clamp_angle(dom_ang), 3)
            if abs(dom_ang) < 1e-4:
                del e["rotation"]
            else:
                e["rotation"] = {
                    "axis": dom_axis,
                    "angle": dom_ang,
                    "origin": _round_list(rot.get("origin", [8.0, 8.0, 8.0])),
                }
    return e


def _make_model_json(texture_ref: str, elements: list[dict[str, Any]]) -> bytes:
    payload = {
        "credit": "CityVehicles Blockbench MCP Studio Model (v1.11)",
        "texture_size": [256, 256],
        "textures": {
            "0": texture_ref,
            "particle": texture_ref,
        },
        "elements": elements,
    }
    return json.dumps(payload, separators=(",", ":")).encode("utf-8")


def _update_hjson_offsets(hjson_path: Path, scale: float, pivots: dict[str, list[float]]) -> None:
    text = hjson_path.read_text(encoding="utf-8")
    for part_id in PART_GROUPS:
        if part_id not in pivots:
            continue
        px, py, pz = pivots[part_id]
        xo = round((px - 8.0) / 16.0 * scale, 4)
        yo = round((py - 8.0) / 16.0 * scale, 4)
        zo = round(-(pz - 8.0) / 16.0 * scale, 4)
        pattern = rf'(id:\s*"{re.escape(part_id)}"[^}}]*?xoffset:\s*)[-0-9.]+([^}}]*?yoffset:\s*)[-0-9.]+([^}}]*?zoffset:\s*)[-0-9.]+'
        repl = rf'\g<1>{xo}\g<2>{yo}\g<3>{zo}'
        new_text, count = re.subn(pattern, repl, text)
        if count == 0:
            raise RuntimeError(f"Could not update rig offsets for {part_id} in {hjson_path}")
        text = new_text
    hjson_path.write_text(text, encoding="utf-8")


def apply_bbmodel_overrides(zip_entries: dict[str, bytes], fleet_hjson_dir: Path) -> list[str]:
    overridden: list[str] = []
    if not ASSETS_BBMODEL_DIR.exists():
        return overridden

    for vid in sorted(TARGET_SCALES.keys()):
        vdir = ASSETS_BBMODEL_DIR / vid
        raw_path = vdir / "raw_model.json"
        man_path = vdir / "manifest.json"
        tex_path = vdir / "texture.png"
        if not (raw_path.exists() and man_path.exists() and tex_path.exists()):
            continue

        raw_model = json.loads(raw_path.read_text(encoding="utf-8"))
        manifest = json.loads(man_path.read_text(encoding="utf-8"))
        raw_png = tex_path.read_bytes()

        elems = raw_model["elements"]
        cubes = manifest["cubes"]
        if len(elems) != len(cubes):
            raise RuntimeError(f"{vid}: element count mismatch ({len(elems)} vs {len(cubes)})")

        pivots = {g["name"]: g["origin"] for g in manifest["groups"]}
        cube_by_name = {c["name"]: c for c in cubes}
        if len(cube_by_name) != len(cubes):
            raise RuntimeError(f"{vid}: duplicate cube names in manifest.json")
        body_elems: list[dict[str, Any]] = []
        body_tint_elems: list[dict[str, Any]] = []
        part_elems: dict[str, list[dict[str, Any]]] = {p: [] for p in PART_GROUPS}
        paint_uv_rects: list[tuple[float, float, float, float]] = []
        glass_uv_rects: list[tuple[float, float, float, float]] = []

        for elem in elems:
            name = elem.get("name", "")
            if name not in cube_by_name:
                raise RuntimeError(f"{vid}: raw_model element '{name}' missing from manifest.json")
            cube = cube_by_name[name]
            parent = cube.get("parent", "body")
            elem_clean = _clean_elem(elem)
            elem_clean["name"] = name

            if parent in PART_GROUPS:
                px, py, pz = pivots[parent]
                part_elems[parent].append(_translate_elem(elem_clean, 8.0 - px, 8.0 - py, 8.0 - pz))
            else:
                # One-way translucent windshield: cull interior-facing down & south faces for clear 1st-person view
                if name.startswith("glass_windshield_"):
                    faces = elem_clean.get("faces", {})
                    for f in faces.values():
                        uv = f.get("uv")
                        if uv and len(uv) == 4:
                            glass_uv_rects.append((float(uv[0]), float(uv[1]), float(uv[2]), float(uv[3])))
                    faces.pop("down", None)
                    faces.pop("south", None)
                # Body element (chassis, paint, carbon/cladding, glass, lights, interior)
                body_elems.append(elem_clean)
                tint_copy = copy.deepcopy(elem_clean)
                if name.startswith("paint_"):
                    for face in tint_copy.get("faces", {}).values():
                        face["tintindex"] = 0
                        uv = face.get("uv")
                        if uv and len(uv) == 4:
                            paint_uv_rects.append((float(uv[0]), float(uv[1]), float(uv[2]), float(uv[3])))
                body_tint_elems.append(tint_copy)

        # Strict sanity assertion: every wheel must be tightly centered around (8, 8, 8)
        for wp in PART_GROUPS[:4]:
            w_elems = part_elems[wp]
            if not w_elems:
                raise RuntimeError(f"{vid}: {wp} has 0 elements!")
            xs = [v for e in w_elems for v in (e["from"][0], e["to"][0])]
            ys = [v for e in w_elems for v in (e["from"][1], e["to"][1])]
            zs = [v for e in w_elems for v in (e["from"][2], e["to"][2])]
            if min(xs) < 5.5 or max(xs) > 10.5 or min(ys) < 3.5 or max(ys) > 12.5 or min(zs) < 3.5 or max(zs) > 12.5:
                raise RuntimeError(
                    f"{vid}/{wp} off-center! x=[{min(xs):.2f},{max(xs):.2f}] "
                    f"y=[{min(ys):.2f},{max(ys):.2f}] z=[{min(zs):.2f},{max(zs):.2f}]"
                )

        # Optimize textures (with translucent windshield alpha!)
        atlas_png = _optimize_png(raw_png, glass_uv_rects)
        tint_png = _build_tint_texture(raw_png, paint_uv_rects, glass_uv_rects)

        tex_ref = f"cityvehicles:item/{vid}"
        tint_ref = f"cityvehicles:item/{vid}_tint"
        zip_entries[f"assets/cityvehicles/textures/item/{vid}.png"] = atlas_png
        zip_entries[f"assets/cityvehicles/textures/item/{vid}_tint.png"] = tint_png

        # Write models
        zip_entries[f"assets/cityvehicles/models/item/{vid}/body.json"] = _make_model_json(tex_ref, body_elems)
        zip_entries[f"assets/cityvehicles/models/item/{vid}/body_tint.json"] = _make_model_json(tint_ref, body_tint_elems)
        for p in PART_GROUPS:
            zip_entries[f"assets/cityvehicles/models/item/{vid}/{p}.json"] = _make_model_json(tex_ref, part_elems[p])

        # Write item definitions (keep existing *_key.json intact!)
        zip_entries[f"assets/cityvehicles/items/{vid}/body.json"] = json.dumps(
            {"model": {"type": "minecraft:model", "model": f"cityvehicles:item/{vid}/body"}}, separators=(",", ":")
        ).encode("utf-8")
        zip_entries[f"assets/cityvehicles/items/{vid}/body_tint.json"] = json.dumps(
            {
                "model": {
                    "type": "minecraft:model",
                    "model": f"cityvehicles:item/{vid}/body_tint",
                    "tints": [{"type": "minecraft:dye", "default": -1}],
                }
            },
            separators=(",", ":"),
        ).encode("utf-8")
        for p in PART_GROUPS:
            zip_entries[f"assets/cityvehicles/items/{vid}/{p}.json"] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"cityvehicles:item/{vid}/{p}"}}, separators=(",", ":")
            ).encode("utf-8")

        # Update .hjson rig offsets from exact Blockbench group pivots
        hjson_path = fleet_hjson_dir / f"{vid}.hjson"
        if hjson_path.exists():
            _update_hjson_offsets(hjson_path, TARGET_SCALES[vid], pivots)

        tint_faces = sum(
            1
            for e in body_tint_elems
            for f in e.get("faces", {}).values()
            if f.get("tintindex") == 0
        )
        print(
            f"Blockbench override [{vid}]: body={len(body_elems)}, paint_faces={tint_faces}, "
            f"wheels={[len(part_elems[p]) for p in PART_GROUPS[:4]]}, steer={len(part_elems['steering'])}, "
            f"atlas={len(atlas_png)/1024:.1f}KB, tint={len(tint_png)/1024:.1f}KB"
        )
        overridden.append(vid)

    return overridden
