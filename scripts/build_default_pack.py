#!/usr/bin/env python3
"""
Standalone builder for the default CityVehicles 69-vehicle studio fleet and resource pack.
- Generates all 69 custom Blockbench studio cv_* vehicles (including tintable wheel rims)
- Generates the 11 GPU-animated VIP FX wraps (759 body_fx_* models)
- Auto-fits display.gui transforms on all body*.json models
- Writes pack.mcmeta, src/main/resources/pack/CityVehicles-Pack.zip, and vehiclesplus/manifest.json
"""

from __future__ import annotations

import json
import math
import shutil
import sys
import tempfile
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
FLEET_HJSON_DIR = REPO_ROOT / "src/main/resources/vehiclesplus/vehicles/fleet"
MANIFEST_PATH = REPO_ROOT / "src/main/resources/vehiclesplus/manifest.json"
OUTPUT_PACK = REPO_ROOT / "src/main/resources/pack/CityVehicles-Pack.zip"


def _rotate_point(p: list[float], axis: str, angle_deg: float, origin: list[float]) -> tuple[float, float, float]:
    rad = math.radians(angle_deg)
    c, s = math.cos(rad), math.sin(rad)
    x, y, z = p[0] - origin[0], p[1] - origin[1], p[2] - origin[2]
    if axis == "x":
        return (x + origin[0], y * c - z * s + origin[1], y * s + z * c + origin[2])
    if axis == "y":
        return (x * c + z * s + origin[0], y + origin[1], -x * s + z * c + origin[2])
    if axis == "z":
        return (x * c - y * s + origin[0], x * s + y * c + origin[1], z + origin[2])
    return (p[0], p[1], p[2])


def compute_model_bbox(model_json: dict) -> tuple[float, float, float, float, float, float] | None:
    elems = model_json.get("elements")
    if not elems:
        return None
    xs: list[float] = []
    ys: list[float] = []
    zs: list[float] = []
    for e in elems:
        f, t = e["from"], e["to"]
        corners = [
            [f[0], f[1], f[2]], [t[0], f[1], f[2]], [f[0], t[1], f[2]], [t[0], t[1], f[2]],
            [f[0], f[1], t[2]], [t[0], f[1], t[2]], [f[0], t[1], t[2]], [t[0], t[1], t[2]],
        ]
        rot = e.get("rotation")
        if rot:
            axis = rot.get("axis", "y")
            angle = float(rot.get("angle", 0.0))
            origin = rot.get("origin", [8.0, 8.0, 8.0])
            corners = [list(_rotate_point(c, axis, angle, origin)) for c in corners]
        for c in corners:
            xs.append(c[0])
            ys.append(c[1])
            zs.append(c[2])
    return (min(xs), max(xs), min(ys), max(ys), min(zs), max(zs))


def main() -> None:
    sys.path.insert(0, str(REPO_ROOT / "scripts"))
    import generate_custom_15_vehicles
    import generate_vip_fx
    import import_bbmodel_vehicles

    # 1. Preserve existing tuned .hjson fleet templates on disk
    FLEET_HJSON_DIR.mkdir(parents=True, exist_ok=True)

    zip_entries: dict[str, bytes] = {
        "pack.mcmeta": json.dumps(
            {
                "pack": {
                    "pack_format": 46,
                    "supported_formats": [46, 99],
                    "min_format": [46, 0],
                    "max_format": [999, 0],
                    "description": "CityVehicles Production Fleet Pack (69 Blockbench Studio Vehicles, Tintable 3D Rims, 11 VIP FX Wraps)",
                }
            },
            indent=2,
        ).encode("utf-8")
    }

    # 2. Generate base models into zip_entries; emit .hjson ONLY if missing on disk so tuned specs survive
    with tempfile.TemporaryDirectory() as tmp_dir:
        tmp_hjson_dir = Path(tmp_dir)
        generate_custom_15_vehicles.append_custom_15(zip_entries, tmp_hjson_dir)
        for src_hjson in tmp_hjson_dir.glob("*.hjson"):
            dst_hjson = FLEET_HJSON_DIR / src_hjson.name
            if not dst_hjson.exists():
                shutil.copy2(src_hjson, dst_hjson)

    # 2b. Override ALL Blockbench MCP studio vehicles (updating rig.parts in-place on existing .hjson files)
    bb_overridden, added_hjson = import_bbmodel_vehicles.apply_bbmodel_overrides(zip_entries, FLEET_HJSON_DIR, quantize=True)
    generated_files = sorted(f"vehicles/fleet/{p.name}" for p in FLEET_HJSON_DIR.glob("*.hjson"))
    assert len(generated_files) == 69, f"Expected 69 fleet .hjson files, got {len(generated_files)}"
    if bb_overridden:
        print(f"Applied Blockbench studio builds ({len(bb_overridden)}): {', '.join(bb_overridden)}")

    # 3. Generate the 10 GPU-animated VIP FX wraps across all 15 vehicles (150 body_fx models)
    fx_vehicles, fx_models = generate_vip_fx.append_vip_fx(zip_entries)
    from generate_vip_fx import FX_IDS
    print(f"VIP FX wraps: {len(FX_IDS)} animated strips, {fx_vehicles} tintable vehicles, {fx_models} body_fx models")

    # 4. Auto-fit display.gui transforms on every body*.json model
    gui_fitted = 0
    for path in list(zip_entries.keys()):
        if "/models/item/" not in path or not (
            path.endswith("/body.json") or path.endswith("/body_tint.json") or "/body_fx_" in path
        ):
            continue
        model_json = json.loads(zip_entries[path])
        bb = compute_model_bbox(model_json)
        if bb is None:
            continue
        xmin, xmax, ymin, ymax, zmin, zmax = bb
        max_span = max(max(1.0, xmax - xmin), max(1.0, ymax - ymin), max(1.0, zmax - zmin))
        sc = round(min(0.82, 13.5 / max(16.0, max_span)), 3)
        cy = (ymin + ymax) / 2.0
        ty = round(max(-6.0, min(6.0, (8.0 - cy) * sc * 0.65 - 1.0)), 2)
        model_json["display"] = {
            "gui": {
                "rotation": [28, 135, 0],
                "translation": [0, ty, 0],
                "scale": [sc, sc, sc],
            }
        }
        zip_entries[path] = json.dumps(model_json, separators=(",", ":")).encode("utf-8")
        gui_fitted += 1
    print(f"Auto-fitted display.gui transforms on {gui_fitted} body models")

    # 5. Write manifest.json (69 fleet vehicles + gasoline fuel + all bundled rims/*.hjson)
    rims_dir = REPO_ROOT / "src/main/resources/vehiclesplus/rims"
    rim_entries = sorted(f"rims/{p.name}" for p in rims_dir.glob("*.hjson"))
    manifest = list(generated_files) + ["fuels/gasoline.hjson"] + rim_entries
    MANIFEST_PATH.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")

    # 6. Write CityVehicles-Pack.zip
    OUTPUT_PACK.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(OUTPUT_PACK, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as out_zf:
        for path in sorted(zip_entries.keys()):
            out_zf.writestr(path, zip_entries[path])

    size_kb = OUTPUT_PACK.stat().st_size / 1024
    print(f"Default pack entries: {len(zip_entries)} ({size_kb:.1f} KB) -> {OUTPUT_PACK}")
    print(f"Generated default fleet .hjson templates: {len(generated_files)}")


if __name__ == "__main__":
    main()
