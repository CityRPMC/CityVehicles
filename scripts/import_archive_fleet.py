#!/usr/bin/env python3
"""
Phase 1 deterministic importer for CityVehicles:
- Extracts all 39 `cityvehicles` municipal/transit rigs + 23 deduplicated `arkham_rides` civilian rigs
  (collapsing 15 colored karts into 3 RGB-tintable kart chassis: ar_comet_kart, ar_hornet_kart, ar_volt_kart).
- Extracts exact rigs.json offsets from the 6 Sift JARs and computes exact offsets for the 6 CityBus models.
- Generates RGB-tintable `body_tint` item models & normalized luminance textures for the 23 civilian `ar_*` vehicles.
- Builds the unified Nexo-compatible `src/main/resources/pack/CityVehicles-Pack.zip` (existing 117 VehiclesPlus tintable
  models + all 62 imported fleet vehicles, keys, and fuel icons).
- Emits 62 bundled `.hjson` templates in `src/main/resources/vehiclesplus/vehicles/fleet/` and updates
  `src/main/resources/vehiclesplus/manifest.json`.
"""

from __future__ import annotations

import io
import json
import math
import os
import re
import struct
import tarfile
import zipfile
import zlib
from pathlib import Path

ARCHIVE_PATH = Path("/Users/sharansawlani/Downloads/archive-2026-12-22T012612Z.tar.gz")
REPO_ROOT = Path(__file__).resolve().parent.parent
OUTPUT_UNIFIED_PACK = REPO_ROOT / "src/main/resources/pack/CityVehicles-Pack.zip"
FLEET_HJSON_DIR = REPO_ROOT / "src/main/resources/vehiclesplus/vehicles/fleet"
MANIFEST_PATH = REPO_ROOT / "src/main/resources/vehiclesplus/manifest.json"

SKIPPED_KART_CLONES = {
    "ar_arctic_kart",
    "ar_bubblegum_kart",
    "ar_carbon_kart",
    "ar_cobalt_kart",
    "ar_ember_kart",
    "ar_emerald_kart",
    "ar_lagoon_kart",
    "ar_lilac_kart",
    "ar_lime_kart",
    "ar_scarlet_kart",
    "ar_solar_kart",
    "ar_ultraviolet_kart",
}

ROLE_GROUP_BY_JAR = {
    "CityPolice-Arkham.jar": "police",
    "CityFire-Arkham.jar": "fire",
    "CityHospital-Arkham.jar": "hospital",
    "CityTransit-Arkham.jar": "transit",
    "CityTaxi-Arkham.jar": None,
    "ArkhamRides-Arkham.jar": None,
}

# Clean metadata table for category, buyPrice, maxSpeedKmh, accel, tankLiters, fuelType, trunkSize, roleGroup
BUS_MODELS = ["cv_coach", "cv_decker", "cv_heritage", "cv_minibus", "cv_tour", "cv_transit"]

DISPLAY_NAMES = {
    # Police
    "cv_patrol": "PD Patrol Cruiser",
    "cv_interceptor": "PD Interceptor Sedan",
    "cv_k9": "PD K9 SUV",
    "cv_transport": "PD Prisoner Transport Van",
    "cv_tactical": "SWAT Tactical Truck",
    "cv_motorcycle": "PD Pursuit Motorcycle",
    "cv_offroad": "PD Offroad 4x4",
    "cv_boat": "PD Harbor Patrol Boat",
    "cv_helicopter": "PD Air Support Helicopter",
    # Fire
    "cv_engine": "Fire Pumper Engine",
    "cv_ladder": "Fire Ladder Truck",
    "cv_tanker": "Fire Water Tanker",
    "cv_rescue": "Heavy Rescue Squad",
    "cv_brush": "Brush Fire 4x4",
    "cv_chief": "Fire Chief SUV",
    # Hospital
    "cv_ambulance": "EMS Ambulance",
    "cv_medic": "EMS Medic Van",
    "cv_response": "EMS Rapid Response SUV",
    "cv_blood": "Blood Bank Mobile Unit",
    "cv_medbike": "EMS Paramedic Bike",
    "cv_medevac": "Medevac Air Ambulance",
    # Taxi
    "cv_cab": "City Yellow Cab",
    "cv_london": "Classic London Taxi",
    "cv_hybrid": "Hybrid City Taxi",
    "cv_airport": "Airport Shuttle Taxi",
    "cv_classic": "Vintage Checker Cab",
    "cv_tuk": "City Tuk-Tuk Taxi",
    # Transit
    "cv_tram": "City Light Rail Tram",
    "cv_metro": "Metro Subway Car",
    "cv_express": "Regional Express Train",
    "cv_streetcar": "Historic Streetcar",
    "cv_monorail": "Elevated Monorail",
    "cv_gondola": "Skyway Gondola Cabin",
    # Bus
    "cv_coach": "Intercity Highway Coach",
    "cv_decker": "Double-Decker City Bus",
    "cv_heritage": "Heritage City Bus",
    "cv_minibus": "Neighborhood Minibus",
    "cv_tour": "Open-Top Tour Bus",
    "cv_transit": "Low-Floor Transit Bus",
    # Arkham Rides (civilian / deduplicated)
    "ar_baggage_tug": "Airport Baggage Tug",
    "ar_bumper_car": "Arcade Bumper Car",
    "ar_citrus_truck": "Citrus Delivery Truck",
    "ar_city_bicycle": "City Commuter Bicycle",
    "ar_city_bus": "Arkham City Bus",
    "ar_city_express": "City Express Railcar",
    "ar_comet_kart": "Comet Racing Kart",
    "ar_harbor_tram": "Harbor Waterfront Tram",
    "ar_hornet_kart": "Hornet Racing Kart",
    "ar_island_hopper": "Island Hopper Seaplane",
    "ar_motor_scooter": "Urban Motor Scooter",
    "ar_mw_dash": "Snow Dasher Sled",
    "ar_mw_kart": "Turbo Track Kart",
    "ar_mw_plow": "Municipal Snow Plow",
    "ar_mw_sleigh": "Winter Sleigh",
    "ar_mw_yacht": "Harbor Cruiser Yacht",
    "ar_passenger_coach": "Rail Passenger Coach",
    "ar_pizza_truck": "Pizza Delivery Truck",
    "ar_retro_convertible": "Retro Convertible",
    "ar_school_bus": "District School Bus",
    "ar_swan_boat": "Park Swan Pedal Boat",
    "ar_volt_kart": "Volt Electric Kart",
    "ar_yellow_taxi": "Downtown Yellow Taxi",
}

NON_PAINT_KEYWORDS = (
    "wheel", "tire", "tyre", "rim", "glass", "window", "windshield",
    "light", "lamp", "seat", "steer", "engine", "exhaust", "rotor", "propeller",
)


# ---------------------------------------------------------------------------
# Pure-Python minimal PNG RGBA reader / luminance-normalizer / writer
# ---------------------------------------------------------------------------

def _paeth(a: int, b: int, c: int) -> int:
    p = a + b - c
    pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
    if pa <= pb and pa <= pc:
        return a
    return b if pb <= pc else c


def decode_png_rgba(data: bytes) -> tuple[int, int, bytearray] | None:
    """Decodes an 8-bit PNG (RGB, RGBA, Grayscale, Gray+Alpha, or Palette) into RGBA bytes."""
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        return None
    pos = 8
    width = height = bit_depth = color_type = interlace = 0
    palette = b""
    trns = b""
    idat_chunks: list[bytes] = []
    while pos + 8 <= len(data):
        length = struct.unpack(">I", data[pos : pos + 4])[0]
        ctype = data[pos + 4 : pos + 8]
        chunk = data[pos + 8 : pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            width, height, bit_depth, color_type, _, _, interlace = struct.unpack(">IIBBBBB", chunk)
        elif ctype == b"PLTE":
            palette = chunk
        elif ctype == b"tRNS":
            trns = chunk
        elif ctype == b"IDAT":
            idat_chunks.append(chunk)
        elif ctype == b"IEND":
            break
    if bit_depth != 8 or interlace != 0 or width == 0 or height == 0:
        return None
    bpp_map = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}
    bpp = bpp_map.get(color_type)
    if bpp is None:
        return None
    raw = zlib.decompress(b"".join(idat_chunks))
    stride = width * bpp
    recon = bytearray(height * stride)
    src = 0
    for y in range(height):
        flt = raw[src]
        src += 1
        row_start = y * stride
        prev_start = (y - 1) * stride
        for x in range(stride):
            v = raw[src]
            src += 1
            a = recon[row_start + x - bpp] if x >= bpp else 0
            b = recon[prev_start + x] if y > 0 else 0
            c = recon[prev_start + x - bpp] if (y > 0 and x >= bpp) else 0
            if flt == 0:
                recon[row_start + x] = v
            elif flt == 1:
                recon[row_start + x] = (v + a) & 0xFF
            elif flt == 2:
                recon[row_start + x] = (v + b) & 0xFF
            elif flt == 3:
                recon[row_start + x] = (v + ((a + b) >> 1)) & 0xFF
            elif flt == 4:
                recon[row_start + x] = (v + _paeth(a, b, c)) & 0xFF
            else:
                return None
    rgba = bytearray(width * height * 4)
    for y in range(height):
        for x in range(width):
            di = (y * width + x) * 4
            si = y * stride + x * bpp
            if color_type == 6:
                rgba[di : di + 4] = recon[si : si + 4]
            elif color_type == 2:
                rgba[di] = recon[si]
                rgba[di + 1] = recon[si + 1]
                rgba[di + 2] = recon[si + 2]
                rgba[di + 3] = 255
            elif color_type == 0:
                g = recon[si]
                rgba[di : di + 4] = bytes((g, g, g, 255))
            elif color_type == 4:
                g, a = recon[si], recon[si + 1]
                rgba[di : di + 4] = bytes((g, g, g, a))
            elif color_type == 3:
                idx = recon[si]
                if idx * 3 + 2 < len(palette):
                    rgba[di] = palette[idx * 3]
                    rgba[di + 1] = palette[idx * 3 + 1]
                    rgba[di + 2] = palette[idx * 3 + 2]
                    rgba[di + 3] = trns[idx] if idx < len(trns) else 255
    return width, height, rgba


def encode_png_rgba(width: int, height: int, rgba: bytearray) -> bytes:
    def chunk(ctype: bytes, payload: bytes) -> bytes:
        crc = zlib.crc32(ctype + payload) & 0xFFFFFFFF
        return struct.pack(">I", len(payload)) + ctype + payload + struct.pack(">I", crc)

    raw = bytearray()
    row_bytes = width * 4
    for y in range(height):
        raw.append(0)
        raw.extend(rgba[y * row_bytes : (y + 1) * row_bytes])
    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + chunk(b"IEND", b"")


def is_texture_region_paintable(width: int, height: int, rgba: bytearray, uv: list[float] | None) -> bool:
    if uv is None or len(uv) != 4:
        x0, y0, x1, y1 = 0, 0, width, height
    else:
        u0, v0, u1, v1 = uv
        x0 = max(0, min(width - 1, int(math.floor(min(u0, u1) / 16.0 * width))))
        x1 = max(x0 + 1, min(width, int(math.ceil(max(u0, u1) / 16.0 * width))))
        y0 = max(0, min(height - 1, int(math.floor(min(v0, v1) / 16.0 * height))))
        y1 = max(y0 + 1, min(height, int(math.ceil(max(v0, v1) / 16.0 * height))))
    opaque = 0
    colored = 0
    bright_sum = 0.0
    for y in range(y0, y1):
        for x in range(x0, x1):
            di = (y * width + x) * 4
            r, g, b, a = rgba[di], rgba[di + 1], rgba[di + 2], rgba[di + 3]
            if a < 180:
                continue
            opaque += 1
            mx, mn = max(r, g, b), min(r, g, b)
            sat = (mx - mn) / mx if mx > 0 else 0.0
            lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
            bright_sum += lum
            if sat >= 0.18 and 0.10 <= lum <= 0.96:
                colored += 1
    if opaque == 0:
        return False
    return (colored / opaque) >= 0.35 and (bright_sum / opaque) >= 0.16


def normalize_tint_texture(png_bytes: bytes, uv_rects: list[list[float]]) -> bytes | None:
    decoded = decode_png_rgba(png_bytes)
    if decoded is None:
        return None
    width, height, rgba = decoded
    mask = bytearray(width * height)
    for uv in uv_rects:
        u0, v0, u1, v1 = uv
        x0 = max(0, min(width - 1, int(math.floor(min(u0, u1) / 16.0 * width))))
        x1 = max(x0 + 1, min(width, int(math.ceil(max(u0, u1) / 16.0 * width))))
        y0 = max(0, min(height - 1, int(math.floor(min(v0, v1) / 16.0 * height))))
        y1 = max(y0 + 1, min(height, int(math.ceil(max(v0, v1) / 16.0 * height))))
        for y in range(y0, y1):
            for x in range(x0, x1):
                mask[y * width + x] = 1
    max_lum = 0.0
    for i in range(width * height):
        if not mask[i]:
            continue
        di = i * 4
        if rgba[di + 3] < 180:
            continue
        lum = (0.299 * rgba[di] + 0.587 * rgba[di + 1] + 0.114 * rgba[di + 2]) / 255.0
        if lum > max_lum:
            max_lum = lum
    if max_lum < 0.05:
        return None
    scale = min(1.85, 0.94 / max_lum)
    for i in range(width * height):
        if not mask[i]:
            continue
        di = i * 4
        r, g, b, a = rgba[di], rgba[di + 1], rgba[di + 2], rgba[di + 3]
        if a < 180:
            continue
        mx, mn = max(r, g, b), min(r, g, b)
        sat = (mx - mn) / mx if mx > 0 else 0.0
        if sat < 0.10 and mx < 60:
            continue  # Preserve dark trim/tires
        lum = (0.299 * r + 0.587 * g + 0.114 * b) * scale
        out_v = max(25, min(250, int(round(lum))))
        rgba[di] = out_v
        rgba[di + 1] = out_v
        rgba[di + 2] = out_v
    return encode_png_rgba(width, height, rgba)


# ---------------------------------------------------------------------------
# Rig & Template helpers
# ---------------------------------------------------------------------------

def infer_category(model_id: str) -> str:
    if model_id in ("cv_helicopter", "cv_medevac"):
        return "HELICOPTER"
    if model_id == "ar_island_hopper":
        return "PLANE"
    if model_id in ("cv_boat", "ar_swan_boat", "ar_mw_yacht"):
        return "BOAT"
    if model_id in ("cv_motorcycle", "cv_medbike", "ar_city_bicycle", "ar_motor_scooter"):
        return "BIKE"
    return "CAR"


def infer_role_and_stats(model_id: str, jar_name: str, category: str) -> dict:
    role_group = ROLE_GROUP_BY_JAR.get(jar_name)
    is_transit = model_id in ("cv_tram", "cv_metro", "cv_express", "cv_streetcar", "cv_monorail", "cv_gondola", "ar_city_express", "ar_harbor_tram", "ar_passenger_coach")
    is_bus = model_id in BUS_MODELS or model_id in ("ar_city_bus", "ar_school_bus")
    is_kart = "kart" in model_id
    is_heavy = model_id in ("cv_engine", "cv_ladder", "cv_tanker", "cv_rescue", "cv_tactical", "cv_transport", "cv_ambulance", "cv_blood", "ar_pizza_truck", "ar_citrus_truck", "ar_mw_plow")

    if is_transit:
        return {"speed": 85.0, "accel": 42.0, "tank": 120.0, "fuelType": "DIESEL", "price": 180000.0, "trunk": 0, "roleGroup": role_group or "transit", "usage": 1.2}
    if category == "HELICOPTER":
        return {"speed": 145.0, "accel": 60.0, "tank": 140.0, "fuelType": "AVIATION_JET", "price": 240000.0, "trunk": 18, "roleGroup": role_group, "usage": 4.5}
    if category == "PLANE":
        return {"speed": 165.0, "accel": 65.0, "tank": 160.0, "fuelType": "AVIATION_JET", "price": 280000.0, "trunk": 27, "roleGroup": role_group, "usage": 4.8}
    if category == "BOAT":
        return {"speed": 72.0 if "swan" not in model_id else 28.0, "accel": 48.0, "tank": 90.0, "fuelType": "GASOLINE", "price": 42000.0 if "yacht" in model_id else 12000.0, "trunk": 27, "roleGroup": role_group, "usage": 2.4}
    if category == "BIKE":
        if "bicycle" in model_id:
            return {"speed": 34.0, "accel": 65.0, "tank": 100.0, "fuelType": "GASOLINE", "price": 1200.0, "trunk": 0, "roleGroup": role_group, "usage": 0.0}
        if "scooter" in model_id:
            return {"speed": 58.0, "accel": 70.0, "tank": 22.0, "fuelType": "GASOLINE", "price": 4500.0, "trunk": 9, "roleGroup": role_group, "usage": 1.4}
        return {"speed": 125.0, "accel": 85.0, "tank": 35.0, "fuelType": "GASOLINE", "price": 24000.0, "trunk": 9, "roleGroup": role_group, "usage": 2.1}
    if is_kart:
        kart_stats = {
            "ar_comet_kart": (104.0, 90.0, 15500.0),
            "ar_hornet_kart": (100.0, 92.0, 14500.0),
            "ar_volt_kart": (98.0, 96.0, 16500.0),
            "ar_mw_kart": (102.0, 91.0, 15000.0),
        }
        kspd, kacc, kprice = kart_stats.get(model_id, (98.0, 92.0, 14500.0))
        return {"speed": kspd, "accel": kacc, "tank": 30.0, "fuelType": "GASOLINE", "price": kprice, "trunk": 0, "roleGroup": None, "usage": 2.0}
    if is_bus:
        return {"speed": 78.0, "accel": 40.0, "tank": 140.0, "fuelType": "DIESEL", "price": 95000.0, "trunk": 36, "roleGroup": role_group or "transit", "usage": 3.5}
    if is_heavy:
        return {"speed": 92.0, "accel": 50.0, "tank": 120.0, "fuelType": "DIESEL", "price": 68000.0, "trunk": 45, "roleGroup": role_group, "usage": 3.4}
    if role_group == "police":
        # Distinct pursuit/utility police stats
        police_speeds = {
            "cv_interceptor": (142.0, 84.0, 56000.0),
            "cv_patrol": (132.0, 78.0, 48000.0),
            "cv_k9": (124.0, 74.0, 50000.0),
            "cv_offroad": (120.0, 72.0, 52000.0),
        }
        pspd, pacc, pprice = police_speeds.get(model_id, (132.0, 78.0, 48000.0))
        return {"speed": pspd, "accel": pacc, "tank": 70.0, "fuelType": "GASOLINE", "price": pprice, "trunk": 27, "roleGroup": "police", "usage": 2.8}
    if model_id in ("cv_cab", "cv_london", "cv_hybrid", "cv_airport", "cv_classic", "cv_tuk", "ar_yellow_taxi"):
        return {"speed": 95.0 if model_id != "cv_tuk" else 52.0, "accel": 62.0, "tank": 60.0, "fuelType": "GASOLINE", "price": 21000.0 if model_id != "cv_tuk" else 6500.0, "trunk": 27, "roleGroup": None, "usage": 2.1}
    if model_id == "ar_retro_convertible":
        return {"speed": 118.0, "accel": 72.0, "tank": 62.0, "fuelType": "GASOLINE", "price": 38000.0, "trunk": 18, "roleGroup": None, "usage": 2.6}
    return {"speed": 65.0, "accel": 58.0, "tank": 50.0, "fuelType": "GASOLINE", "price": 15000.0, "trunk": 18, "roleGroup": role_group, "usage": 2.0}


def map_part_role(part_name: str) -> str:
    low = part_name.lower()
    if low == "body":
        return "PAINTABLE_BODY"
    if low in ("wheel_fl", "wheel_fr", "wheel_f") or low.startswith("wheel_f"):
        return "FRONT_WHEEL"
    if low.startswith("wheel_"):
        return "REAR_WHEEL"
    if low == "steering":
        return "STEERING_WHEEL"
    if low == "throttle":
        return "THROTTLE_LEVER"
    if low == "red":
        return "SIREN_RED"
    if low == "blue":
        return "SIREN_BLUE"
    if low == "rotor":
        return "ROTOR_MAIN"
    if low == "tailrotor":
        return "ROTOR_TAIL"
    if low == "propeller":
        return "PROPELLER"
    if low == "door":
        return "FRONT_DOOR"
    if low == "sign":
        return "ROOF_SIGN"
    return "DECORATION"


def compute_model_bbox(model_json: dict) -> tuple[float, float, float, float, float, float] | None:
    elems = model_json.get("elements", [])
    if not elems:
        return None
    xs = [v for e in elems for v in (e["from"][0], e["to"][0])]
    ys = [v for e in elems for v in (e["from"][1], e["to"][1])]
    zs = [v for e in elems for v in (e["from"][2], e["to"][2])]
    return min(xs), max(xs), min(ys), max(ys), min(zs), max(zs)


def compute_bus_rig(model_id: str, model_jsons: dict[str, dict]) -> dict:
    """Derives exact pixel rig coordinates for the 6 CityBus models from their model JSON bounds."""
    body_bb = compute_model_bbox(model_jsons["body"])
    assert body_bb is not None
    xmin, xmax, ymin, ymax, zmin, zmax = body_bb
    body_scale = 3.0  # Clean Minecraft street bus proportions (2.56–2.65 blocks wide, 4.6–6.9 blocks long)
    width = (xmax - xmin) * body_scale
    length = (zmax - zmin) * body_scale
    height = (ymax - ymin) * body_scale + 8.0
    z_center = (zmin + zmax) / 2.0

    # Derive wheel scale (2.0) and ground radius from wheel_fl.json
    w_bb = compute_model_bbox(model_jsons.get("wheel_fl", {}))
    wheel_scale = 2.0
    w_r = ((w_bb[3] - w_bb[2]) / 2.0) * wheel_scale if w_bb else 8.0

    # Place axles proportionally inside body span with front overhang & rear overhang
    front_z = (zmin - 8.0) * body_scale + length * 0.22
    rear_z = (zmax - 8.0) * body_scale - length * 0.24
    track_x = width * 0.44

    parts = {"body": [0.0, 0.0, 0.0]}
    part_scales = {"body": body_scale}
    for pname in sorted(model_jsons.keys()):
        if pname == "body":
            continue
        if pname == "wheel_fl":
            parts[pname] = [-round(track_x, 2), round(w_r, 2), round(front_z, 2)]
            part_scales[pname] = wheel_scale
        elif pname == "wheel_fr":
            parts[pname] = [round(track_x, 2), round(w_r, 2), round(front_z, 2)]
            part_scales[pname] = wheel_scale
        elif pname == "wheel_rl":
            parts[pname] = [-round(track_x, 2), round(w_r, 2), round(rear_z, 2)]
            part_scales[pname] = wheel_scale
        elif pname == "wheel_rr":
            parts[pname] = [round(track_x, 2), round(w_r, 2), round(rear_z, 2)]
            part_scales[pname] = wheel_scale
        elif pname == "wheel_ml":
            parts[pname] = [-round(track_x, 2), round(w_r, 2), round((rear_z - 14.0), 2)]
            part_scales[pname] = wheel_scale
        elif pname == "wheel_mr":
            parts[pname] = [round(track_x, 2), round(w_r, 2), round((rear_z - 14.0), 2)]
            part_scales[pname] = wheel_scale
        elif pname == "steering":
            parts[pname] = [-round(track_x * 0.45, 2), round(w_r + 16.0, 2), round((zmin - 8.0) * body_scale + 10.0, 2)]
            part_scales[pname] = 2.0
        elif pname == "door":
            parts[pname] = [round(width * 0.49, 2), round(w_r + 14.0, 2), round((zmin - 8.0) * body_scale + 22.0, 2)]
            part_scales[pname] = 2.5

    driver_seat = [-round(track_x * 0.45, 2), round(w_r + 8.0, 2), round((zmin - 8.0) * body_scale + 18.0, 2)]
    passengers = [
        [-round(track_x * 0.45, 2), round(w_r + 8.0, 2), round((z_center - 8.0) * body_scale - 6.0, 2)],
        [round(track_x * 0.45, 2), round(w_r + 8.0, 2), round((z_center - 8.0) * body_scale - 6.0, 2)],
        [-round(track_x * 0.45, 2), round(w_r + 8.0, 2), round((z_center - 8.0) * body_scale + 14.0, 2)],
        [round(track_x * 0.45, 2), round(w_r + 8.0, 2), round((z_center - 8.0) * body_scale + 14.0, 2)],
    ]
    return {
        "width": round(width, 2),
        "length": round(length, 2),
        "height": round(height, 2),
        "seat": driver_seat,
        "passengers": passengers,
        "parts": parts,
        "_part_scales": part_scales,
        "_jar": "CityBus",
    }


def pick_part_scale(part_name: str, part_pos: list[float], body_scale: float, part_json: dict | None) -> float:
    if part_name == "body":
        return body_scale
    if part_name.startswith("wheel_") and part_json:
        bb = compute_model_bbox(part_json)
        if bb and (bb[3] - bb[2]) > 0.05:
            model_r = (bb[3] - bb[2]) / 2.0
            inferred = part_pos[1] / model_r
            # Snap cleanly to common scales (2.0 or 4.0) when close
            if abs(inferred - 2.0) < 0.45:
                return 2.0
            if abs(inferred - 4.0) < 0.55:
                return 4.0
            return round(max(0.5, min(6.0, inferred)), 2)
    return 2.0 if body_scale <= 2.5 else (4.0 if body_scale >= 3.5 and part_name not in ("rotor", "tailrotor", "propeller") else 2.0)


def generate_ar_tintable_variant(model_id: str, body_json: dict, zip_entries: dict[str, bytes]) -> str | None:
    """Creates body_tint item/model/textures for a civilian ar_* model inside zip_entries. Returns tint itemModel key."""
    textures = body_json.get("textures", {})
    elements = body_json.get("elements", [])
    if not textures or not elements:
        return None

    tint_model = json.loads(json.dumps(body_json))
    t_textures = tint_model.get("textures", {})
    t_elements = tint_model.get("elements", [])

    # Cache decoded source textures
    decoded_cache: dict[str, tuple[int, int, bytearray] | None] = {}
    uv_regions_by_tex: dict[str, list[list[float]]] = {}
    tinted_keys: set[str] = set()
    tinted_faces = 0

    for elem in t_elements:
        ename = str(elem.get("name", "")).lower()
        if any(k in ename for k in NON_PAINT_KEYWORDS):
            continue
        faces = elem.get("faces", {})
        for fname, fobj in faces.items():
            raw_key = str(fobj.get("texture", ""))
            tex_key = raw_key[1:] if raw_key.startswith("#") else raw_key
            tex_ref = str(t_textures.get(tex_key, ""))
            if not tex_ref or ":" not in tex_ref:
                continue
            if any(k in tex_key.lower() or k in tex_ref.lower() for k in NON_PAINT_KEYWORDS):
                continue
            ns, rel = tex_ref.split(":", 1)
            tex_zip_path = f"assets/{ns}/textures/{rel}.png"
            if tex_zip_path not in decoded_cache:
                raw_png = zip_entries.get(tex_zip_path)
                decoded_cache[tex_zip_path] = decode_png_rgba(raw_png) if raw_png else None
            dec = decoded_cache[tex_zip_path]
            uv = fobj.get("uv")
            if dec is not None:
                w, h, rgba = dec
                if not is_texture_region_paintable(w, h, rgba, uv):
                    continue
                fobj["tintindex"] = 0
                tinted_keys.add(tex_key)
                tinted_faces += 1
                uv_regions_by_tex.setdefault(tex_zip_path, []).append(uv if (uv and len(uv) == 4) else [0.0, 0.0, 16.0, 16.0])

    if tinted_faces == 0:
        return None

    # Rewrite tinted textures to normalized grayscale luminance copies
    for tex_key in tinted_keys:
        tex_ref = t_textures.get(tex_key, "")
        ns, rel = tex_ref.split(":", 1)
        src_path = f"assets/{ns}/textures/{rel}.png"
        src_bytes = zip_entries.get(src_path)
        if not src_bytes:
            continue
        normalized = normalize_tint_texture(src_bytes, uv_regions_by_tex.get(src_path, []))
        if normalized is None:
            continue
        tint_rel = f"{rel}_tint"
        tint_path = f"assets/{ns}/textures/{tint_rel}.png"
        zip_entries[tint_path] = normalized
        t_textures[tex_key] = f"{ns}:{tint_rel}"

    tint_model_path = f"assets/arkham_rides/models/item/{model_id}/body_tint.json"
    tint_item_path = f"assets/arkham_rides/items/{model_id}/body_tint.json"
    zip_entries[tint_model_path] = json.dumps(tint_model, separators=(",", ":")).encode("utf-8")
    zip_entries[tint_item_path] = json.dumps({
        "model": {
            "type": "minecraft:model",
            "model": f"arkham_rides:item/{model_id}/body_tint",
            "tints": [{"type": "minecraft:dye", "default": -1}],
        }
    }, separators=(",", ":")).encode("utf-8")
    return f"arkham_rides:{model_id}/body_tint"


def format_hjson_template(
    model_id: str,
    rig: dict,
    part_scales: dict[str, float],
    ns: str,
    jar_name: str,
    tint_model_key: str | None,
) -> str:
    category = infer_category(model_id)
    meta = infer_role_and_stats(model_id, jar_name, category)
    display_name = DISPLAY_NAMES.get(model_id, model_id.replace("cv_", "").replace("ar_", "").replace("_", " ").title())
    hb_w = round(max(1.0, rig["width"] / 16.0), 3)
    hb_h = round(max(1.0, rig["height"] / 16.0), 3)
    hb_l = round(max(1.2, rig["length"] / 16.0), 3)

    # Convert seats with elevated first-person (F1) windshield sightlines (eyeY = seatY + 1.22 in 68%-76% roof band)
    def eye_safe_seat_y(raw_sy_px: float) -> float:
        base_y = raw_sy_px / 16.0 - 0.10
        target_min = hb_h * 0.68 - 1.22
        target_max = hb_h * 0.76 - 1.22
        return round(max(0.28, min(max(target_min, target_max), max(base_y, target_min))), 3)

    seats_lines = []
    sx, sy, sz = rig["seat"]
    seats_lines.append(
        f'    {{ type: seat, steer: true, xoffset: {round(-sz / 16.0, 3)}, yoffset: {eye_safe_seat_y(sy)}, zoffset: {round(-sx / 16.0, 3)} }}'
    )
    extra_seats = rig.get("passengers")
    if not extra_seats and rig.get("passenger"):
        extra_seats = [rig["passenger"]]
    for ps in (extra_seats or []):
        px, py, pz = ps
        seats_lines.append(
            f'    {{ type: seat, steer: false, xoffset: {round(-pz / 16.0, 3)}, yoffset: {eye_safe_seat_y(py)}, zoffset: {round(-px / 16.0, 3)} }}'
        )

    parts_lines = []
    for pname, pos in rig["parts"].items():
        px, py, pz = pos
        role = map_part_role(pname)
        scale = part_scales.get(pname, 2.0)
        item_model = f"{ns}:{model_id}/{pname}"
        paintable = "true" if (pname == "body" and tint_model_key is not None) else "false"
        tint_field = f', tintableItemModel: "{tint_model_key}"' if (pname == "body" and tint_model_key is not None) else ""
        # ItemDisplayRenderer already applies a 180-deg Y rotation to model -Z forward -> CityVehicles +Z forward
        lx = round(-px / 16.0, 4)
        ly = round(py / 16.0, 4)
        lz = round(-pz / 16.0, 4)
        parts_lines.append(
            f'      {{ id: "{pname}", role: {role}, material: LEATHER_BOOTS, itemModel: "{item_model}"{tint_field}, '
            f'xoffset: {lx}, yoffset: {ly}, zoffset: {lz}, rotationOffset: 0.0, scale: {scale}, '
            f'nativeTransform: true, paintable: {paintable} }}'
        )

    role_line = f'  requiredRoleGroup: "{meta["roleGroup"]}"\n' if meta["roleGroup"] else ""
    body_icon = f"{ns}:{model_id}/body"

    return (
        "{\n"
        f'  id: "{model_id}"\n'
        f'  displayName: "{display_name}"\n'
        f'  typeId: "{category.lower()}"\n'
        f'  iconItemModel: "{body_icon}"\n'
        f'{role_line}'
        f'  price: {meta["price"]}\n'
        f'  trunkSize: {meta["trunk"]}\n'
        f'  maxSpeed: {{ base: {meta["speed"]}, max: {round(meta["speed"] * 1.25, 1)}, step: 5.0, upgradeCost: 1500.0 }}\n'
        f'  acceleration: {{ base: {meta["accel"]}, max: {round(min(100.0, meta["accel"] + 25.0), 1)}, step: 5.0, upgradeCost: 1250.0 }}\n'
        f'  fuelTank: {{ base: {meta["tank"]}, max: {round(meta["tank"] * 1.4, 1)}, step: 5.0, upgradeCost: 1000.0 }}\n'
        f'  turningRadius: {{ base: 9.0, max: 14.0, step: 1.0, upgradeCost: 900.0 }}\n'
        f'  fuel: {{ usage: {meta["usage"]}, typeId: "{meta["fuelType"]}" }}\n'
        f'  hitbox: {{ length: {hb_l}, width: {hb_w}, height: {hb_h} }}\n'
        '  permissions: { sitWithoutRidePermission: true }\n'
        '  parts: [\n'
        + "\n".join(seats_lines) + "\n"
        '  ]\n'
        '  rig: {\n'
        '    nativeTransform: true\n'
        f'    scale: {part_scales.get("body", 2.0)}\n'
        '    parts: [\n'
        + "\n".join(parts_lines) + "\n"
        '    ]\n'
        '  }\n'
        '}\n'
    )


def main() -> None:
    assert ARCHIVE_PATH.is_file(), f"Missing archive: {ARCHIVE_PATH}"

    # 1. Start clean fleet-only resource pack with pack.mcmeta (no legacy VehiclesPlus models)
    zip_entries: dict[str, bytes] = {
        "pack.mcmeta": json.dumps({
            "pack": {
                "pack_format": 46,
                "supported_formats": [34, 99],
                "min_format": 34,
                "max_format": 99,
                "description": "CityVehicles Fleet Pack (62 Arkham/City Models)",
            }
        }, indent=2).encode("utf-8")
    }

    # 2. Extract rigs.json from the 6 Sift JARs + copy cityvehicles & filtered arkham_rides assets
    all_rigs: dict[str, tuple[dict, str, str]] = {}  # id -> (rig, ns, jar_name)
    model_jsons_by_id: dict[str, dict[str, dict]] = {}

    with tarfile.open(ARCHIVE_PATH, "r:gz") as tf:
        for member in tf.getmembers():
            if not member.isfile():
                continue
            name = member.name

            # Collect rigs.json from the 6 mini-plugin JARs
            if name in ROLE_GROUP_BY_JAR:
                jar_bytes = tf.extractfile(member).read()
                ns = "arkham_rides" if name == "ArkhamRides-Arkham.jar" else "cityvehicles"
                with zipfile.ZipFile(io.BytesIO(jar_bytes)) as jz:
                    if "rigs.json" in jz.namelist():
                        rigs = json.loads(jz.read("rigs.json"))
                        for mid, rig_data in rigs.items():
                            if mid in SKIPPED_KART_CLONES:
                                continue
                            all_rigs[mid] = (rig_data, ns, name)
                continue

            # Copy resourcepack assets from cityvehicles and arkham_rides (skipping 12 kart clones)
            for ia_prefix, ns in (
                ("ItemsAdder/contents/cityvehicles/resourcepack/", "cityvehicles"),
                ("ItemsAdder/contents/arkham_rides/resourcepack/", "arkham_rides"),
            ):
                if name.startswith(ia_prefix + f"assets/{ns}/"):
                    rel = name[len(ia_prefix):]
                    if any(clone in rel for clone in SKIPPED_KART_CLONES):
                        continue
                    data = tf.extractfile(member).read()
                    zip_entries[rel] = data
                    m = re.match(rf"assets/{ns}/models/item/([^/]+)/([^/]+)\.json$", rel)
                    if m:
                        mid, pname = m.group(1), m.group(2)
                        model_jsons_by_id.setdefault(mid, {})[pname] = json.loads(data)

    # 3. Compute rigs for the 6 CityBus models
    for bus_id in BUS_MODELS:
        if bus_id in model_jsons_by_id and bus_id not in all_rigs:
            bus_rig = compute_bus_rig(bus_id, model_jsons_by_id[bus_id])
            all_rigs[bus_id] = (bus_rig, "cityvehicles", "CityBus")

    # 4. Generate RGB-tintable body variants for the 23 civilian arkham_rides vehicles + emit 62 .hjson templates
    FLEET_HJSON_DIR.mkdir(parents=True, exist_ok=True)
    for old_file in FLEET_HJSON_DIR.glob("*.hjson"):
        old_file.unlink()

    generated_files: list[str] = []
    tint_count = 0
    for mid in sorted(all_rigs.keys()):
        rig, ns, jar_name = all_rigs[mid]
        p_jsons = model_jsons_by_id.get(mid, {})
        body_json = p_jsons.get("body", {})
        body_bb = compute_model_bbox(body_json)
        if "_part_scales" in rig:
            part_scales = rig["_part_scales"]
        else:
            if body_bb:
                z_span = max(0.01, body_bb[5] - body_bb[4])
                inferred = rig["length"] / z_span
                body_scale = 4.0 if inferred >= 3.0 else 2.0
            else:
                body_scale = 4.0 if ns == "arkham_rides" else 2.0
            part_scales = {
                pname: pick_part_scale(pname, pos, body_scale, p_jsons.get(pname))
                for pname, pos in rig["parts"].items()
            }

        tint_model_key = None
        if ns == "arkham_rides" and body_json:
            tint_model_key = generate_ar_tintable_variant(mid, body_json, zip_entries)
            if tint_model_key:
                tint_count += 1

        hjson_text = format_hjson_template(mid, rig, part_scales, ns, jar_name, tint_model_key)
        out_path = FLEET_HJSON_DIR / f"{mid}.hjson"
        out_path.write_text(hjson_text, encoding="utf-8")
        generated_files.append(f"vehicles/fleet/{mid}.hjson")

    # 4b. Append the 15 brand-new custom Arkham/City-style vehicles
    import sys
    sys.path.insert(0, str(REPO_ROOT / "scripts"))
    import generate_custom_15_vehicles
    custom_files = generate_custom_15_vehicles.append_custom_15(zip_entries, FLEET_HJSON_DIR)
    generated_files.extend(custom_files)
    generated_files.sort()

    # 4c. Generate 10 GPU-animated VIP FX wraps across all 38 tintable vehicles
    import generate_vip_fx
    fx_vehicles, fx_models = generate_vip_fx.append_vip_fx(zip_entries)
    print(f"VIP FX wraps: 10 animated strips, {fx_vehicles} tintable vehicles, {fx_models} body_fx models")

    # 4d. Inject auto-fitted display.gui transforms into every body*.json so 3D vehicles fit cleanly in GUI slots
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
        span_x = max(1.0, xmax - xmin)
        span_y = max(1.0, ymax - ymin)
        span_z = max(1.0, zmax - zmin)
        max_span = max(span_x, span_y, span_z)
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

    # 5. Write fleet-only vehiclesplus/manifest.json (77 fleet templates + default fuel & rim)
    manifest = list(generated_files) + ["fuels/gasoline.hjson", "rims/default.hjson"]
    MANIFEST_PATH.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")

    # 6. Write slim fleet-only CityVehicles-Pack.zip with clean deflate compression
    OUTPUT_UNIFIED_PACK.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(OUTPUT_UNIFIED_PACK, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as out_zf:
        for path in sorted(zip_entries.keys()):
            out_zf.writestr(path, zip_entries[path])

    size_mb = OUTPUT_UNIFIED_PACK.stat().st_size / (1024 * 1024)
    print(f"Fleet pack entries: {len(zip_entries)} ({size_mb:.2f} MB) -> {OUTPUT_UNIFIED_PACK}")
    print(f"Generated fleet .hjson templates: {len(generated_files)} (tintable ar_* bodies: {tint_count})")


if __name__ == "__main__":
    main()
