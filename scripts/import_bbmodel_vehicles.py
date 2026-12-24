#!/usr/bin/env python3
"""
Integrates ALL 34 handcrafted Blockbench 5.1.4 studio vehicles from assets_bbmodel/<id>/
into the CityVehicles default fleet and resource pack (v1.13).

For every vehicle id under assets_bbmodel/:
- Reads raw_model.json, manifest.json, and texture.png (256x256 per-face UV atlas).
- Matches elements to manifest.json strictly by unique cube name (never creation/outliner zip order).
- Splits elements into: body, body_tint, present wheels (0/2/3/4), steering, and dump_bed (for cv_dump_truck).
- Recenters each rotating part around (8, 8, 8) (including rotation.origin) with strict bounds assertion.
- Marks ONLY `paint_*` elements with `tintindex: 0` in body_tint.json and desaturates only those UV rects.
- Makes `glass_windshield_*` one-way translucent (alpha=105, culls interior-facing down/south faces).
- Preserves existing 22 .hjson metadata (speeds, prices, sounds, hitbox, seats) and updates `rig.parts`
  from exact Blockbench group pivots.
- Generates complete .hjson templates + 16x16 pixel-art key icons for the 12 new vehicles.
- Optimizes PNGs (pure-stdlib 8-bit indexed palette quantization when requested) to keep the core
  CityVehicles-Pack.zip strictly under 2.0 MB.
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
    # Existing 22 vehicles (preserve tuned real-world scales)
    "cv_ambulance": 2.45,
    "cv_box_truck": 2.75,
    "cv_city_bus": 2.95,
    "cv_cybertruck": 2.38,
    "cv_delivery_van": 2.35,
    "cv_dump_truck": 2.85,
    "cv_fire_truck": 2.85,
    "cv_garbage_truck": 2.80,
    "cv_hatchback": 1.75,
    "cv_lamborghini": 2.05,
    "cv_limousine": 2.45,
    "cv_luxury_suv": 2.25,
    "cv_muscle": 2.00,
    "cv_pickup": 2.30,
    "cv_police": 2.02,
    "cv_sedan": 2.00,
    "cv_speedboat": 2.45,
    "cv_sport_coupe": 1.95,
    "cv_sportbike": 1.65,
    "cv_supercar": 1.95,
    "cv_taxi": 2.00,
    "cv_tow_truck": 3.10,
    # 12 new v1.13 vehicles
    "cv_bicycle": 1.25,
    "cv_scooter": 1.40,
    "cv_atv": 1.55,
    "cv_forklift": 1.85,
    "cv_offroad_jeep": 2.15,
    "cv_gwagon": 2.25,
    "cv_porsche": 1.95,
    "cv_luxury_sedan": 2.18,
    "cv_hypercar": 2.00,
    "cv_classic_cruiser": 2.12,
    "cv_prop_plane": 2.65,
    "cv_private_jet": 3.10,
    # 4 new v1.14 air & marine vehicles
    "cv_helicopter": 2.75,
    "cv_police_heli": 2.75,
    "cv_jetski": 1.65,
    "cv_yacht": 3.05,
    # v1.18 aggressively Hello Kitty Skyline
    "cv_kitty_coupe": 1.95,
}

# Exact vanilla sound presets
CAR_SOUNDS = (
    '{ start: { sound: "minecraft:block.piston.extend", volume: 0.45, pitch: 0.85, duration: 0.55 }, '
    'idle: { sound: "minecraft:block.note_block.bass", volume: 0.25, pitch: 0.75, duration: 0.55 }, '
    'accelerate: { sound: "minecraft:entity.minecart.riding", volume: 0.45, pitch: 1.12, duration: 0.55 }, '
    'driving: { sound: "minecraft:entity.minecart.riding", volume: 0.4, pitch: 1.0, duration: 0.7 }, '
    'slowingDown: { sound: "minecraft:entity.minecart.riding", volume: 0.3, pitch: 0.75, duration: 0.55 } }'
)
BIKE_SOUNDS = (
    '{ start: { sound: "minecraft:entity.blaze.shoot", volume: 0.35, pitch: 0.75, duration: 0.5 }, '
    'idle: { sound: "minecraft:block.note_block.didgeridoo", volume: 0.25, pitch: 0.9, duration: 0.45 }, '
    'accelerate: { sound: "minecraft:entity.minecart.riding", volume: 0.4, pitch: 1.35, duration: 0.5 }, '
    'driving: { sound: "minecraft:entity.minecart.riding", volume: 0.35, pitch: 1.18, duration: 0.65 }, '
    'slowingDown: { sound: "minecraft:entity.minecart.riding", volume: 0.25, pitch: 0.85, duration: 0.5 } }'
)
SPORT_SOUNDS = (
    '{ start: { sound: "minecraft:entity.blaze.shoot", volume: 0.5, pitch: 0.58, duration: 0.6 }, '
    'idle: { sound: "minecraft:block.note_block.didgeridoo", volume: 0.35, pitch: 0.65, duration: 0.45 }, '
    'accelerate: { sound: "minecraft:entity.minecart.riding", volume: 0.55, pitch: 1.35, duration: 0.5 }, '
    'driving: { sound: "minecraft:entity.minecart.riding", volume: 0.5, pitch: 1.15, duration: 0.65 }, '
    'slowingDown: { sound: "minecraft:entity.minecart.riding", volume: 0.38, pitch: 0.8, duration: 0.55 } }'
)
PLANE_SOUNDS = (
    '{ start: { sound: "minecraft:entity.elytra.flying", volume: 0.45, pitch: 0.8, duration: 0.6 }, '
    'idle: { sound: "minecraft:block.note_block.bass", volume: 0.3, pitch: 0.6, duration: 0.5 }, '
    'accelerate: { sound: "minecraft:entity.elytra.flying", volume: 0.6, pitch: 1.15, duration: 0.6 }, '
    'driving: { sound: "minecraft:entity.elytra.flying", volume: 0.55, pitch: 1.0, duration: 0.7 }, '
    'slowingDown: { sound: "minecraft:entity.elytra.flying", volume: 0.4, pitch: 0.75, duration: 0.6 } }'
)
CYCLE_SOUNDS = (
    '{ start: { sound: "minecraft:block.iron_trapdoor.open", volume: 0.3, pitch: 1.4, duration: 0.35 }, '
    'idle: { sound: "minecraft:block.note_block.hat", volume: 0.12, pitch: 1.2, duration: 0.5 }, '
    'accelerate: { sound: "minecraft:block.ladder.step", volume: 0.28, pitch: 1.35, duration: 0.4 }, '
    'driving: { sound: "minecraft:entity.minecart.riding", volume: 0.18, pitch: 1.45, duration: 0.65 }, '
    'slowingDown: { sound: "minecraft:block.ladder.step", volume: 0.2, pitch: 0.9, duration: 0.45 } }'
)

# Metadata for the 12 brand-new v1.13 vehicles
NEW_VEHICLE_SPECS: dict[str, dict[str, Any]] = {
    "cv_bicycle": {
        "displayName": "City Road Bicycle",
        "typeId": "bike",
        "price": 1800.0,
        "trunkSize": 9,
        "maxSpeed": (42.0, 58.0),
        "accel": (55.0, 75.0),
        "fuelTank": (80.0, 100.0),
        "fuelUsage": 0.0,
        "fuelTypeId": "NONE",
        "exhaustEnabled": False,
        "hitbox": (1.85, 0.72, 1.40),
        "seats": [(0.0, 0.25, -0.05, True)],
        "sounds": '{ start: { sound: "minecraft:block.ladder.step", volume: 0.14, pitch: 1.35, duration: 0.3 }, idle: { sound: "minecraft:block.ladder.step", volume: 0.05, pitch: 1.2, duration: 0.9 }, accelerate: { sound: "minecraft:block.ladder.step", volume: 0.18, pitch: 1.4, duration: 0.45 }, driving: { sound: "minecraft:block.ladder.step", volume: 0.15, pitch: 1.25, duration: 0.55 }, slowingDown: { sound: "minecraft:block.ladder.step", volume: 0.12, pitch: 0.95, duration: 0.5 } }',
        "horn": ("minecraft:block.note_block.bell", 0.65, 1.65),
        "key_rgb": (64, 178, 224),
    },
    "cv_scooter": {
        "displayName": "Urban Classic Scooter",
        "typeId": "bike",
        "price": 5200.0,
        "trunkSize": 9,
        "maxSpeed": (68.0, 88.0),
        "accel": (62.0, 82.0),
        "fuelTank": (24.0, 36.0),
        "fuelUsage": 1.1,
        "hitbox": (2.15, 0.92, 1.50),
        "seats": [(0.0, 0.28, -0.08, True), (0.0, 0.28, -0.55, False)],
        "sounds": BIKE_SOUNDS,
        "horn": ("minecraft:block.note_block.pling", 0.75, 1.5),
        "key_rgb": (108, 212, 182),
    },
    "cv_atv": {
        "displayName": "Trail Utility ATV",
        "typeId": "car",
        "price": 12500.0,
        "trunkSize": 18,
        "maxSpeed": (78.0, 102.0),
        "accel": (74.0, 96.0),
        "fuelTank": (34.0, 48.0),
        "fuelUsage": 1.8,
        "hitbox": (2.45, 1.38, 1.60),
        "seats": [(0.0, 0.35, -0.10, True), (0.0, 0.35, -0.62, False)],
        "sounds": BIKE_SOUNDS,
        "horn": ("minecraft:item.goat_horn.sound.1", 0.65, 1.25),
        "key_rgb": (235, 118, 36),
    },
    "cv_forklift": {
        "displayName": "Warehouse Forklift",
        "typeId": "car",
        "price": 19500.0,
        "trunkSize": 18,
        "maxSpeed": (44.0, 62.0),
        "accel": (52.0, 70.0),
        "fuelTank": (48.0, 66.0),
        "fuelUsage": 1.6,
        "hitbox": (3.25, 1.58, 2.30),
        "seats": [(0.0, 0.65, -0.15, True)],
        "sounds": CAR_SOUNDS,
        "horn": ("minecraft:block.note_block.pling", 0.85, 0.9),
        "key_rgb": (238, 192, 32),
    },
    "cv_offroad_jeep": {
        "displayName": "Trail Offroad Jeep",
        "typeId": "car",
        "price": 36000.0,
        "trunkSize": 27,
        "maxSpeed": (96.0, 122.0),
        "accel": (70.0, 95.0),
        "fuelTank": (72.0, 98.0),
        "fuelUsage": 2.4,
        "hitbox": (4.40, 2.15, 2.35),
        "seats": [(0.38, 0.62, 0.15, True), (-0.38, 0.62, 0.15, False), (0.38, 0.62, -0.82, False), (-0.38, 0.62, -0.82, False)],
        "sounds": CAR_SOUNDS,
        "horn": ("minecraft:item.goat_horn.sound.1", 0.75, 1.0),
        "key_rgb": (78, 132, 72),
    },
    "cv_gwagon": {
        "displayName": "AMG G63 Luxury 4x4",
        "typeId": "car",
        "price": 98000.0,
        "trunkSize": 36,
        "maxSpeed": (118.0, 146.0),
        "accel": (80.0, 100.0),
        "fuelTank": (86.0, 118.0),
        "fuelUsage": 2.8,
        "hitbox": (4.95, 2.35, 2.55),
        "seats": [(0.42, 0.72, 0.20, True), (-0.42, 0.72, 0.20, False), (0.42, 0.72, -0.88, False), (-0.42, 0.72, -0.88, False)],
        "sounds": SPORT_SOUNDS,
        "horn": ("minecraft:item.goat_horn.sound.1", 0.78, 0.92),
        "key_rgb": (48, 54, 62),
    },
    "cv_porsche": {
        "displayName": "Torche 911 GT3 RS",
        "typeId": "car",
        "price": 124000.0,
        "trunkSize": 18,
        "maxSpeed": (146.0, 182.0),
        "accel": (92.0, 100.0),
        "fuelTank": (58.0, 82.0),
        "fuelUsage": 2.5,
        "hitbox": (4.65, 2.25, 1.75),
        "seats": [(0.36, 0.26, 0.12, True), (-0.36, 0.26, 0.12, False)],
        "sounds": SPORT_SOUNDS,
        "horn": ("minecraft:item.goat_horn.sound.1", 0.75, 1.25),
        "key_rgb": (218, 224, 232),
    },
    "cv_luxury_sedan": {
        "displayName": "Royal Sovereign Sedan",
        "typeId": "car",
        "price": 142000.0,
        "trunkSize": 36,
        "maxSpeed": (116.0, 144.0),
        "accel": (76.0, 98.0),
        "fuelTank": (82.0, 114.0),
        "fuelUsage": 2.5,
        "hitbox": (5.45, 2.38, 2.18),
        "seats": [(0.40, 0.48, 0.18, True), (-0.40, 0.48, 0.18, False), (0.40, 0.48, -1.05, False), (-0.40, 0.48, -1.05, False)],
        "sounds": CAR_SOUNDS,
        "horn": ("minecraft:item.goat_horn.sound.1", 0.80, 0.88),
        "key_rgb": (178, 186, 198),
    },
    "cv_hypercar": {
        "displayName": "Cento W16 Hypercar",
        "typeId": "car",
        "price": 245000.0,
        "trunkSize": 18,
        "maxSpeed": (168.0, 205.0),
        "accel": (98.0, 100.0),
        "fuelTank": (74.0, 102.0),
        "fuelUsage": 3.2,
        "hitbox": (4.80, 2.38, 1.65),
        "seats": [(0.36, 0.24, 0.08, True), (-0.36, 0.24, 0.08, False)],
        "sounds": SPORT_SOUNDS,
        "horn": ("minecraft:item.goat_horn.sound.1", 0.78, 1.32),
        "key_rgb": (36, 112, 224),
    },
    "cv_classic_cruiser": {
        "displayName": "57 Classic Boulevard Cruiser",
        "typeId": "car",
        "price": 46000.0,
        "trunkSize": 27,
        "maxSpeed": (102.0, 128.0),
        "accel": (66.0, 90.0),
        "fuelTank": (68.0, 94.0),
        "fuelUsage": 2.4,
        "hitbox": (5.20, 2.32, 2.08),
        "seats": [(0.38, 0.44, 0.14, True), (-0.38, 0.44, 0.14, False), (0.38, 0.44, -0.92, False), (-0.38, 0.44, -0.92, False)],
        "sounds": CAR_SOUNDS,
        "horn": ("minecraft:item.goat_horn.sound.1", 0.75, 0.96),
        "key_rgb": (56, 186, 182),
    },
    "cv_prop_plane": {
        "displayName": "Skyline 172 Prop Plane",
        "typeId": "plane",
        "price": 165000.0,
        "trunkSize": 27,
        "maxSpeed": (132.0, 168.0),
        "accel": (78.0, 98.0),
        "fuelTank": (120.0, 165.0),
        "fuelUsage": 3.0,
        "liftoffSpeed": 48.0,
        "hitbox": (5.80, 3.60, 2.65),
        "seats": [(0.42, 0.65, 0.35, True), (-0.42, 0.65, 0.35, False), (0.42, 0.65, -0.65, False), (-0.42, 0.65, -0.65, False)],
        "sounds": PLANE_SOUNDS,
        "horn": ("minecraft:block.note_block.chime", 0.85, 1.0),
        "key_rgb": (218, 224, 232),
    },
    "cv_private_jet": {
        "displayName": "G650 Executive Jet",
        "typeId": "plane",
        "price": 420000.0,
        "trunkSize": 45,
        "maxSpeed": (175.0, 220.0),
        "accel": (92.0, 100.0),
        "fuelTank": (200.0, 260.0),
        "fuelUsage": 4.2,
        "liftoffSpeed": 56.0,
        "hitbox": (7.40, 4.20, 3.10),
        "seats": [(0.42, 0.78, 1.25, True), (-0.42, 0.78, 1.25, False), (0.46, 0.78, -0.15, False), (-0.46, 0.78, -0.15, False), (0.46, 0.78, -1.25, False), (-0.46, 0.78, -1.25, False)],
        "sounds": PLANE_SOUNDS,
        "horn": ("minecraft:block.note_block.chime", 0.90, 0.82),
        "key_rgb": (228, 232, 238),
    },
    "cv_helicopter": {
        "displayName": "Bell 429 Executive Heli",
        "typeId": "helicopter",
        "price": 325000.0,
        "trunkSize": 27,
        "maxSpeed": (124.0, 158.0),
        "accel": (84.0, 100.0),
        "fuelTank": (160.0, 220.0),
        "fuelUsage": 3.6,
        "hitbox": (5.60, 2.85, 3.40),
        "seats": [(0.36, 1.05, 0.82, True), (-0.36, 1.05, 0.82, False), (0.36, 1.05, -0.35, False), (-0.36, 1.05, -0.35, False)],
        "sounds": PLANE_SOUNDS,
        "horn": ("minecraft:block.note_block.chime", 0.85, 0.95),
        "key_rgb": (226, 230, 236),
    },
    "cv_police_heli": {
        "displayName": "CityPD Tactical Air-1",
        "typeId": "helicopter",
        "requiredRoleGroup": "police",
        "price": 0.0,
        "trunkSize": 27,
        "maxSpeed": (134.0, 168.0),
        "accel": (88.0, 100.0),
        "fuelTank": (180.0, 240.0),
        "fuelUsage": 3.4,
        "hitbox": (5.60, 2.85, 3.40),
        "seats": [(0.36, 1.05, 0.82, True), (-0.36, 1.05, 0.82, False), (0.36, 1.05, -0.35, False), (-0.36, 1.05, -0.35, False)],
        "sounds": PLANE_SOUNDS,
        "horn": ("minecraft:block.note_block.flute", 0.95, 1.35),
        "key_rgb": (38, 44, 54),
    },
    "cv_jetski": {
        "displayName": "WaveRunner Sport Jetski",
        "typeId": "boat",
        "price": 18500.0,
        "trunkSize": 9,
        "maxSpeed": (96.0, 126.0),
        "accel": (88.0, 100.0),
        "fuelTank": (42.0, 62.0),
        "fuelUsage": 2.0,
        "hitbox": (2.85, 1.35, 1.45),
        "seats": [(0.0, 0.42, 0.05, True), (0.0, 0.46, -0.58, False)],
        "sounds": '{ start: { sound: "minecraft:entity.generic.splash", volume: 0.45, pitch: 1.15, duration: 0.55 }, idle: { sound: "minecraft:entity.boat.paddle_water", volume: 0.25, pitch: 0.9, duration: 0.65 }, accelerate: { sound: "minecraft:entity.boat.paddle_water", volume: 0.55, pitch: 1.35, duration: 0.5 }, driving: { sound: "minecraft:entity.player.swim", volume: 0.42, pitch: 1.15, duration: 0.6 }, slowingDown: { sound: "minecraft:entity.boat.paddle_water", volume: 0.32, pitch: 0.85, duration: 0.55 } }',
        "horn": ("minecraft:block.note_block.pling", 0.80, 1.3),
        "key_rgb": (24, 168, 216),
    },
    "cv_yacht": {
        "displayName": "Azure 48 Luxury Yacht",
        "typeId": "boat",
        "price": 260000.0,
        "trunkSize": 45,
        "maxSpeed": (78.0, 104.0),
        "accel": (70.0, 92.0),
        "fuelTank": (190.0, 260.0),
        "fuelUsage": 3.4,
        "hitbox": (7.80, 3.25, 3.60),
        "seats": [(0.52, 1.38, -0.30, True), (-0.52, 1.38, -0.30, False), (0.85, 1.32, -1.75, False), (-0.85, 1.32, -1.75, False), (0.45, 1.32, -2.65, False), (-0.45, 1.32, -2.65, False)],
        "sounds": '{ start: { sound: "minecraft:entity.generic.splash", volume: 0.5, pitch: 0.78, duration: 0.7 }, idle: { sound: "minecraft:entity.boat.paddle_water", volume: 0.28, pitch: 0.65, duration: 0.8 }, accelerate: { sound: "minecraft:entity.boat.paddle_water", volume: 0.58, pitch: 1.0, duration: 0.6 }, driving: { sound: "minecraft:entity.player.swim", volume: 0.45, pitch: 0.82, duration: 0.7 }, slowingDown: { sound: "minecraft:entity.boat.paddle_water", volume: 0.35, pitch: 0.7, duration: 0.65 } }',
        "horn": ("minecraft:block.note_block.bass", 0.95, 0.65),
        "key_rgb": (29, 70, 126),
    },
    "cv_kitty_coupe": {
        "displayName": "Hello Kitty Skyline",
        "typeId": "car",
        "price": 125000.0,
        "trunkSize": 18,
        "maxSpeed": (120.0, 210.0),
        "accel": (85.0, 105.0),
        "fuelTank": (60.0, 95.0),
        "fuelUsage": 2.9,
        "hitbox": (4.80, 2.00, 2.45),
        "seats": [(0.42, 0.58, 0.28, True), (-0.42, 0.58, 0.28, False), (0.38, 0.58, -0.58, False), (-0.38, 0.58, -0.58, False)],
        "sounds": CAR_SOUNDS,
        "horn": ("minecraft:block.note_block.bell", 0.90, 1.55),
        "key_rgb": (255, 118, 184),
    },
}

PART_GROUPS = ("wheel_fl", "wheel_fr", "wheel_rl", "wheel_rr", "steering", "rotor_main", "rotor_tail", "propeller")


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
    """Pure-stdlib PNG decoder (8-bit RGB/RGBA, non-interlaced)."""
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


def _png_chunk(ctype: bytes, payload: bytes) -> bytes:
    crc = zlib.crc32(ctype + payload) & 0xFFFFFFFF
    return struct.pack(">I", len(payload)) + ctype + payload + struct.pack(">I", crc)


def _encode_png_rgba(w: int, h: int, pixels: bytearray) -> bytes:
    raw = bytearray()
    stride = w * 4
    for y in range(h):
        raw.append(0)
        raw.extend(pixels[y * stride : (y + 1) * stride])
    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + _png_chunk(b"IHDR", ihdr) + _png_chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + _png_chunk(b"IEND", b"")


def _encode_png_indexed(w: int, h: int, pixels: bytearray, max_colors: int = 256) -> bytes:
    """Pure-stdlib 8-bit indexed palette PNG encoder with quantized fallback for ultra-compact packs."""
    freq: dict[tuple[int, int, int, int], int] = {}
    mv = memoryview(pixels)
    for i in range(0, len(pixels), 4):
        key = (mv[i], mv[i + 1], mv[i + 2], mv[i + 3])
        freq[key] = freq.get(key, 0) + 1

    if len(freq) <= max_colors:
        palette = list(freq.keys())
        lut = {c: idx for idx, c in enumerate(palette)}
        indices = bytearray(w * h)
        for p in range(w * h):
            i = p * 4
            indices[p] = lut[(mv[i], mv[i + 1], mv[i + 2], mv[i + 3])]
    else:
        # Uniform bit-shift quantization (preserves alpha levels cleanly for translucent windshields)
        shift = 2
        while shift <= 5:
            mask = (0xFF << shift) & 0xFF
            qfreq: dict[tuple[int, int, int, int], int] = {}
            for (r, g, b, a), cnt in freq.items():
                qk = (r & mask, g & mask, b & mask, a)
                qfreq[qk] = qfreq.get(qk, 0) + cnt
            if len(qfreq) <= max_colors:
                palette = [c for c, _ in sorted(qfreq.items(), key=lambda kv: -kv[1])]
                lut = {c: idx for idx, c in enumerate(palette)}
                indices = bytearray(w * h)
                for p in range(w * h):
                    i = p * 4
                    indices[p] = lut[(mv[i] & mask, mv[i + 1] & mask, mv[i + 2] & mask, mv[i + 3])]
                break
            shift += 1
        else:
            # Top-N frequency + nearest Euclidean fallback
            palette = [c for c, _ in sorted(freq.items(), key=lambda kv: -kv[1])[:max_colors]]
            exact = {c: idx for idx, c in enumerate(palette)}
            cache: dict[tuple[int, int, int, int], int] = dict(exact)
            indices = bytearray(w * h)
            for p in range(w * h):
                i = p * 4
                key = (mv[i], mv[i + 1], mv[i + 2], mv[i + 3])
                hit = cache.get(key)
                if hit is None:
                    r, g, b, a = key
                    best_i, best_d = 0, 1 << 30
                    for idx, (pr, pg, pb, pa) in enumerate(palette):
                        d = (r - pr) ** 2 + (g - pg) ** 2 + (b - pb) ** 2 + ((a - pa) * 2) ** 2
                        if d < best_d:
                            best_d, best_i = d, idx
                    hit = best_i
                    cache[key] = hit
                indices[p] = hit

    plte = bytearray()
    trns = bytearray()
    has_alpha = False
    for r, g, b, a in palette:
        plte.extend((r, g, b))
        trns.append(a)
        if a < 255:
            has_alpha = True

    raw = bytearray()
    for y in range(h):
        raw.append(0)
        raw.extend(indices[y * w : (y + 1) * w])
    ihdr = struct.pack(">IIBBBBB", w, h, 8, 3, 0, 0, 0)
    chunks = [b"\x89PNG\r\n\x1a\n", _png_chunk(b"IHDR", ihdr), _png_chunk(b"PLTE", bytes(plte))]
    if has_alpha:
        chunks.append(_png_chunk(b"tRNS", bytes(trns)))
    chunks.append(_png_chunk(b"IDAT", zlib.compress(bytes(raw), 9)))
    chunks.append(_png_chunk(b"IEND", b""))
    return b"".join(chunks)


def _apply_glass_alpha(px: bytearray, w: int, h: int, glass_uv_rects: list[tuple[float, float, float, float]], alpha: int = 105) -> None:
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
    quantize: bool = False,
) -> bytes:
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
    return _encode_png_indexed(w, h, px, 192) if quantize else _encode_png_rgba(w, h, px)


def _optimize_png(
    png_bytes: bytes,
    glass_uv_rects: list[tuple[float, float, float, float]],
    quantize: bool = False,
) -> bytes:
    w, h, px = _decode_png_rgba(png_bytes)
    _apply_glass_alpha(px, w, h, glass_uv_rects, alpha=105)
    return _encode_png_indexed(w, h, px, 192) if quantize else _encode_png_rgba(w, h, px)


def _hue_shift(rgb: tuple[int, int, int], light_delta: float, warm_cool: float = 0.0) -> tuple[int, int, int]:
    """Shift luminance while subtly warming highlights and cooling shadows for crisp pixel art."""
    r, g, b = rgb
    if light_delta >= 0:
        nr = r + (255 - r) * light_delta + warm_cool * 10
        ng = g + (255 - g) * light_delta + warm_cool * 4
        nb = b + (255 - b) * light_delta - warm_cool * 8
    else:
        d = -light_delta
        nr = r * (1.0 - d) - warm_cool * 10
        ng = g * (1.0 - d) - warm_cool * 2
        nb = b * (1.0 - d) + warm_cool * 14
    return (max(0, min(255, int(round(nr)))), max(0, min(255, int(round(ng)))), max(0, min(255, int(round(nb)))))


# Signature (primary_rgb, accent_rgb, motif) for ALL 34 CityVehicles v1.13 vehicles
VEHICLE_KEY_STYLES: dict[str, tuple[tuple[int, int, int], tuple[int, int, int], str]] = {
    # Exotics & performance
    "cv_lamborghini":     ((236, 192,  26), ( 32,  36,  44), "super"),
    "cv_cybertruck":      ((178, 186, 196), ( 44,  48,  56), "cyber"),
    "cv_hypercar":        (( 34, 114, 224), ( 22,  28,  42), "super"),
    "cv_porsche":         ((218, 224, 234), (222,  46,  42), "sport"),
    "cv_supercar":        ((208,  38,  44), (242, 196,  48), "super"),
    "cv_sport_coupe":     (( 44, 108, 218), (232, 238, 246), "sport"),
    "cv_kitty_coupe":     ((255, 118, 184), (232,  28,  79), "kitty"),
    "cv_muscle":          ((132,  56, 198), ( 36,  34,  44), "muscle"),
    # Luxury & classic
    "cv_luxury_sedan":    ((174, 182, 194), (228, 190,  86), "luxury"),
    "cv_limousine":       (( 42,  46,  54), (228, 190,  86), "luxury"),
    "cv_gwagon":          (( 54,  60,  70), (206,  52,  52), "luxury"),
    "cv_luxury_suv":      (( 76,  86,  98), (214, 182,  92), "luxury"),
    "cv_classic_cruiser": (( 54, 184, 182), (244, 240, 224), "classic"),
    # Daily drivers
    "cv_sedan":           ((184, 192, 204), ( 66, 128, 198), "car"),
    "cv_hatchback":       (( 52, 168, 112), (238, 242, 246), "car"),
    "cv_pickup":          ((184, 188, 196), (222,  76,  46), "truck"),
    "cv_offroad_jeep":    (( 78, 134,  72), (224,  58,  48), "truck"),
    "cv_atv":             ((232, 118,  34), ( 44,  46,  52), "bike"),
    # Two-wheelers
    "cv_bicycle":         (( 62, 178, 224), (238, 242, 248), "bike"),
    "cv_scooter":         ((106, 212, 182), (178, 122,  78), "bike"),
    "cv_sportbike":       ((214,  48,  44), (236, 240, 246), "bike"),
    # Commercial & utility
    "cv_forklift":        ((238, 190,  32), ( 42,  46,  52), "utility"),
    "cv_delivery_van":    ((224, 230, 238), ( 56,  98, 168), "van"),
    "cv_box_truck":       ((228, 232, 240), ( 46,  52,  62), "van"),
    "cv_tow_truck":       ((232, 166,  28), ( 40,  44,  52), "utility"),
    "cv_dump_truck":      ((228, 162,  24), ( 88,  94, 102), "utility"),
    "cv_garbage_truck":   (( 48, 142,  76), (242, 186,  34), "utility"),
    # Emergency, transit, marine & air
    "cv_police":          (( 38,  44,  54), (238, 242, 248), "police"),
    "cv_ambulance":       ((236, 240, 246), (218,  36,  42), "ambulance"),
    "cv_fire_truck":      ((204,  34,  38), (238, 196,  54), "fire"),
    "cv_taxi":            ((240, 190,  28), ( 30,  32,  38), "taxi"),
    "cv_city_bus":        (( 42, 104, 192), (252, 174,  30), "bus"),
    "cv_speedboat":       (( 32, 114, 206), (176, 122,  72), "boat"),
    "cv_prop_plane":      ((222, 228, 236), ( 44, 108, 188), "plane"),
    "cv_private_jet":     ((230, 234, 242), (216, 174,  58), "plane"),
    "cv_helicopter":      ((226, 230, 236), (240, 164,  24), "heli"),
    "cv_police_heli":     (( 38,  44,  54), (238, 242, 248), "police"),
    "cv_jetski":          (( 24, 168, 216), (242, 248, 255), "boat"),
    "cv_yacht":           (( 29,  70, 126), (178, 124,  74), "boat"),
}


def _make_key_icon_png(
    primary: tuple[int, int, int],
    accent: tuple[int, int, int] = (232, 238, 246),
    motif: str = "car",
) -> bytes:
    """
    Draws a crisp 16x16 diagonal Minecraft-style pixel-art vehicle key fob icon:
    - Hue-shifted highlight/midtone/shadow fob body with dark-tinted selective outline
    - Diagonal metallic key blade with specular bevel & notched teeth
    - Category motif (beacon dots, cross, checker, wing crest, racing stripe, etc.)
    """
    w = h = 16
    px = bytearray(w * h * 4)

    def set_px(x: int, y: int, rgb: tuple[int, int, int], a: int = 255) -> None:
        if 0 <= x < w and 0 <= y < h:
            i = (y * w + x) * 4
            px[i], px[i + 1], px[i + 2], px[i + 3] = rgb[0], rgb[1], rgb[2], a

    # Color ramps (warm lights, cool shadows)
    outline = _hue_shift(primary, -0.72, 0.9)
    dark = _hue_shift(primary, -0.34, 0.65)
    mid = primary
    hi = _hue_shift(primary, 0.30, 0.7)
    spec = _hue_shift(primary, 0.62, 0.5)

    acc_hi = _hue_shift(accent, 0.25, 0.4)
    acc_dark = _hue_shift(accent, -0.25, 0.4)

    steel_out = (52, 60, 74)
    steel_mid = (168, 178, 194)
    steel_hi = (228, 236, 246)
    steel_sh = (118, 128, 144)

    if motif == "classic":
        # Vintage rounded chrome-bow key
        steel_mid = (206, 200, 186)
        steel_hi = (246, 244, 234)
        steel_sh = (146, 140, 128)
        steel_out = (72, 66, 56)

    # 1. Diagonal key blade (bottom-left -> top-right) with 2 crisp notched teeth
    blade_pts = [
        (7, 8, steel_hi), (8, 7, steel_hi), (9, 6, steel_hi), (10, 5, steel_hi), (11, 4, steel_hi), (12, 3, steel_hi), (13, 2, steel_hi),
        (7, 9, steel_mid), (8, 8, steel_mid), (9, 7, steel_mid), (10, 6, steel_mid), (11, 5, steel_mid), (12, 4, steel_mid), (13, 3, steel_mid),
        (14, 2, steel_hi), (14, 3, steel_sh),
        # Two distinct protruding key teeth
        (11, 6, steel_mid), (11, 7, steel_sh),
        (13, 4, steel_mid), (13, 5, steel_sh),
    ]
    blade_outline = [
        (6, 7), (7, 6), (8, 5), (9, 4), (10, 3), (11, 2), (12, 1), (13, 1), (14, 1),
        (15, 2), (15, 3), (14, 4), (14, 5), (13, 6), (12, 6), (12, 7), (11, 8), (10, 7), (9, 8), (8, 9),
    ]
    for x, y in blade_outline:
        set_px(x, y, steel_out)
    for x, y, col in blade_pts:
        set_px(x, y, col)

    # 2. Sleek fob body (lower-left corner, connected cleanly to the blade!)
    fob_rows = [
        "   OOOO  ",
        "  OHHSMO ",
        " OHMMAMO ",
        " OHMMMMO ",
        " OMMAADO ",
        " OMMMDDO ",
        "  ODDDDO ",
        "   OOOO  ",
    ]
    ox, oy = 0, 7
    if motif == "bike":
        fob_rows = [
            "   OOOO  ",
            "  OHHSMO ",
            "  OMMAMO ",
            "  OMMMMO ",
            "  OMMDDO ",
            "  ODDDDO ",
            "   OOOO  ",
        ]
        ox, oy = 0, 8
    elif motif in ("van", "bus", "utility", "truck"):
        fob_rows = [
            "  OOOOO  ",
            " OHHHSMO ",
            " OHMMMAO ",
            " OHMMMDO ",
            " OMMADDO ",
            " OMMDDDO ",
            " ODDDDDO ",
            "  OOOOO  ",
        ]
        ox, oy = 0, 7

    if motif == "luxury":
        outline = (118, 86, 24)
        spec = (255, 242, 178)

    cmap = {"O": outline, "H": hi, "S": spec, "M": mid, "D": dark, "A": acc_hi}
    for ry, row in enumerate(fob_rows):
        for rx, ch in enumerate(row):
            if ch != " ":
                set_px(ox + rx, oy + ry, cmap[ch])

    # Subtle steel/gold keyring eyelet tucked at bottom-left corner
    ring_col = (214, 174, 68) if motif in ("luxury", "fire", "plane") else steel_mid
    set_px(1, 13, steel_out)
    set_px(2, 14, ring_col)
    set_px(1, 14, steel_out)

    # 3. Category-specific crisp pixel motif overlay on the fob face
    if motif == "police":
        # Red & blue LED strobe dots + crisp white center
        set_px(2, 9, (255, 48, 52))
        set_px(3, 9, (242, 246, 255))
        set_px(4, 9, (46, 134, 255))
        set_px(3, 11, (198, 206, 218))
    elif motif == "ambulance":
        # Clear red cross emblem
        set_px(4, 9, accent)
        set_px(3, 10, accent)
        set_px(4, 10, accent)
        set_px(5, 10, accent)
        set_px(4, 11, accent)
    elif motif == "fire":
        # Gold Maltese shield highlight + white reflective stripe
        set_px(3, 9, accent)
        set_px(4, 9, acc_hi)
        set_px(5, 9, accent)
        set_px(3, 11, (244, 246, 250))
        set_px(4, 11, (244, 246, 250))
    elif motif == "taxi":
        # Iconic yellow/black checker band
        set_px(2, 10, accent)
        set_px(4, 10, accent)
        set_px(6, 10, accent)
        set_px(3, 11, accent)
        set_px(5, 11, accent)
    elif motif == "kitty":
        # Cute white kitty ears + cherry-red bow on top of the pink fob!
        set_px(2, 7, (255, 248, 252))
        set_px(3, 8, (255, 148, 200))
        set_px(5, 7, (255, 248, 252))
        set_px(4, 8, (255, 148, 200))
        set_px(4, 9, accent)
        set_px(5, 9, acc_hi)
        set_px(6, 9, accent)
        set_px(3, 11, (255, 248, 252))
        set_px(4, 11, (255, 210, 63))
        set_px(5, 11, (255, 248, 252))
    elif motif == "bus":
        # Amber route header LED bar + glass line
        set_px(2, 9, accent)
        set_px(3, 9, acc_hi)
        set_px(4, 9, accent)
        set_px(5, 9, acc_hi)
        set_px(2, 11, (152, 206, 248))
        set_px(3, 11, (152, 206, 248))
    elif motif in ("super", "sport", "muscle"):
        # Diagonal racing stripe + tiny button dot
        set_px(3, 9, acc_hi)
        set_px(4, 10, accent)
        set_px(5, 11, acc_dark)
        set_px(2, 11, (236, 242, 250))
    elif motif == "cyber":
        # Iconic full-width DRL cyan/white light bar
        set_px(2, 9, (220, 246, 255))
        set_px(3, 9, (255, 255, 255))
        set_px(4, 9, (255, 255, 255))
        set_px(5, 9, (220, 246, 255))
    elif motif == "plane":
        # Wing crest emblem
        set_px(2, 10, acc_hi)
        set_px(3, 10, accent)
        set_px(4, 10, acc_hi)
        set_px(5, 10, accent)
        set_px(4, 9, acc_hi)
    elif motif == "heli":
        # Spinning rotor cross emblem
        set_px(2, 9, acc_hi)
        set_px(3, 9, accent)
        set_px(4, 9, acc_hi)
        set_px(5, 9, accent)
        set_px(4, 10, acc_dark)
        set_px(4, 11, acc_hi)
    elif motif == "boat":
        # Crisp white wave crest + teak dot
        set_px(2, 11, (228, 244, 255))
        set_px(3, 10, (148, 214, 252))
        set_px(4, 11, (228, 244, 255))
        set_px(5, 10, accent)
    elif motif == "classic":
        # Cream two-tone insert + chrome dot
        set_px(2, 10, accent)
        set_px(3, 10, accent)
        set_px(4, 10, accent)
        set_px(5, 10, accent)
        set_px(3, 11, (224, 62, 58))
    elif motif == "luxury":
        # Gold crest badge in center
        set_px(3, 10, accent)
        set_px(4, 10, acc_hi)
        set_px(4, 11, acc_dark)
    else:
        # Clean lock / unlock / panic micro buttons
        set_px(3, 9, (238, 244, 252))
        set_px(4, 10, acc_hi)
        set_px(4, 12, (224, 58, 52))

    # Crisp corner glint on metal blade tip
    set_px(13, 2, (255, 255, 255))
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


def _de_zfight_unrot(elems: list[dict[str, Any]], step: float = 0.035) -> None:
    """Eliminates any remaining coplanar overlapping unrotated face pairs by nudging the smaller box outward."""
    for _ in range(12):
        changed = False
        unrot = [e for e in elems if "rotation" not in e]
        for i in range(len(unrot)):
            e1 = unrot[i]
            f1, t1 = e1["from"], e1["to"]
            for j in range(i + 1, len(unrot)):
                e2 = unrot[j]
                f2, t2 = e2["from"], e2["to"]
                for ax in range(3):
                    o1, o2 = (ax + 1) % 3, (ax + 2) % 3
                    if min(t1[o1], t2[o1]) - max(f1[o1], f2[o1]) > 0.02 and min(t1[o2], t2[o2]) - max(f1[o2], f2[o2]) > 0.02:
                        if abs(f1[ax] - f2[ax]) < 0.015 or abs(t1[ax] - t2[ax]) < 0.015:
                            v1 = (t1[0] - f1[0]) * (t1[1] - f1[1]) * (t1[2] - f1[2])
                            v2 = (t2[0] - f2[0]) * (t2[1] - f2[1]) * (t2[2] - f2[2])
                            target = e1 if v1 <= v2 else e2
                            if abs(f1[ax] - f2[ax]) < 0.015:
                                target["from"][ax] = round(_clamp_bounds(target["from"][ax] - step), 4)
                            if abs(t1[ax] - t2[ax]) < 0.015:
                                target["to"][ax] = round(_clamp_bounds(target["to"][ax] + step), 4)
                            changed = True
                            break
        if not changed:
            break


def _make_model_json(texture_ref: str, elements: list[dict[str, Any]], tex_size: list[int]) -> bytes:
    payload = {
        "credit": "CityVehicles Blockbench MCP Studio Model (v1.13)",
        "texture_size": tex_size,
        "textures": {
            "0": texture_ref,
            "particle": texture_ref,
        },
        "elements": elements,
    }
    return json.dumps(payload, separators=(",", ":")).encode("utf-8")


def _rig_parts_block(vid: str, scale: float, present_parts: list[str], pivots: dict[str, list[float]], has_dump_bed: bool) -> str:
    lines = [
        f'      {{ id: "body", role: PAINTABLE_BODY, material: LEATHER_BOOTS, itemModel: "cityvehicles:{vid}/body", '
        f'tintableItemModel: "cityvehicles:{vid}/body_tint", xoffset: 0.0, yoffset: 0.0, zoffset: 0.0, '
        f'rotationOffset: 0.0, scale: {scale}, nativeTransform: true, paintable: true }}'
    ]
    for p in present_parts:
        px, py, pz = pivots[p]
        xo = round((px - 8.0) / 16.0 * scale, 4)
        yo = round((py - 8.0) / 16.0 * scale, 4)
        zo = round(-(pz - 8.0) / 16.0 * scale, 4)
        if p in ("wheel_fl", "wheel_fr"):
            role = "FRONT_WHEEL"
        elif p in ("wheel_rl", "wheel_rr"):
            role = "REAR_WHEEL"
        elif p == "rotor_main":
            role = "ROTOR_MAIN"
        elif p == "rotor_tail":
            role = "ROTOR_TAIL"
        elif p == "propeller":
            role = "PROPELLER"
        else:
            role = "STEERING_WHEEL"
        tint_attr = (
            f'tintableItemModel: "cityvehicles:{vid}/{p}_tint", '
            if p.startswith("wheel_")
            else ""
        )
        lines.append(
            f'      {{ id: "{p}", role: {role}, material: LEATHER_BOOTS, itemModel: "cityvehicles:{vid}/{p}", '
            f'{tint_attr}xoffset: {xo}, yoffset: {yo}, zoffset: {zo}, rotationOffset: 0.0, scale: {scale}, '
            f'nativeTransform: true, paintable: false }}'
        )
    if has_dump_bed:
        lines.append(
            f'      {{ id: "dump_bed", role: DUMP_BED, material: LEATHER_BOOTS, itemModel: "cityvehicles:{vid}/dump_bed", '
            f'xoffset: 0.0, yoffset: 0.0, zoffset: 0.0, rotationOffset: 0.0, scale: {scale}, '
            f'nativeTransform: true, paintable: false }}'
        )
    return "\n".join(lines)


def _update_existing_hjson_rig(hjson_path: Path, vid: str, scale: float, present_parts: list[str], pivots: dict[str, list[float]], has_dump_bed: bool) -> None:
    text = hjson_path.read_text(encoding="utf-8")
    new_rig_inner = _rig_parts_block(vid, scale, present_parts, pivots, has_dump_bed)
    pattern = r'(rig:\s*\{[^{}]*?parts:\s*\[)[\s\S]*?(\n\s*\])'
    new_text, count = re.subn(pattern, rf'\1\n{new_rig_inner}\2', text, count=1)
    if count == 0:
        raise RuntimeError(f"Could not update rig.parts block in {hjson_path}")
    hjson_path.write_text(new_text, encoding="utf-8")


def _write_new_hjson(hjson_path: Path, vid: str, scale: float, present_parts: list[str], pivots: dict[str, list[float]]) -> None:
    spec = NEW_VEHICLE_SPECS[vid]
    ms_b, ms_m = spec["maxSpeed"]
    ac_b, ac_m = spec["accel"]
    ft_b, ft_m = spec["fuelTank"]
    hl, hw, hh = spec["hitbox"]
    hs, hv, hp = spec["horn"]
    seat_lines = "\n".join(
        f'    {{ type: seat, steer: {"true" if steer else "false"}, xoffset: {sx}, yoffset: {sy}, zoffset: {sz} }}'
        for sx, sy, sz, steer in spec["seats"]
    )
    strat_block = ""
    if "liftoffSpeed" in spec:
        strat_block = f'\n  typeStrategies: [\n    {{ liftoffSpeed: {spec["liftoffSpeed"]} }}\n  ]'
    role_block = ""
    if "requiredRoleGroup" in spec:
        role_block = f'\n  requiredRoleGroup: "{spec["requiredRoleGroup"]}"'
    fuel_type = spec.get("fuelTypeId", "GASOLINE")
    exhaust_line = f'\n  exhaust: {{ enabled: {"true" if spec.get("exhaustEnabled", True) else "false"} }}'
    rig_inner = _rig_parts_block(vid, scale, present_parts, pivots, has_dump_bed=False)
    hjson = (
        "{\n"
        f'  id: "{vid}"\n'
        f'  displayName: "{spec["displayName"]}"\n'
        f'  typeId: "{spec["typeId"]}"{role_block}\n'
        f'  iconItemModel: "cityvehicles:{vid}/body"\n'
        f'  price: {spec["price"]}\n'
        f'  trunkSize: {spec["trunkSize"]}\n'
        f'  maxSpeed: {{ base: {ms_b}, max: {ms_m}, step: 5.0, upgradeCost: 1500.0 }}\n'
        f'  acceleration: {{ base: {ac_b}, max: {ac_m}, step: 5.0, upgradeCost: 1250.0 }}\n'
        f'  fuelTank: {{ base: {ft_b}, max: {ft_m}, step: 5.0, upgradeCost: 1000.0 }}\n'
        '  turningRadius: { base: 9.0, max: 14.0, step: 1.0, upgradeCost: 900.0 }\n'
        f'  fuel: {{ usage: {spec["fuelUsage"]}, typeId: "{fuel_type}" }}{strat_block}{exhaust_line}\n'
        f'  sounds: {spec["sounds"]}\n'
        f'  horn: {{ enabled: true, sound: {{ sound: "{hs}", volume: {hv}, pitch: {hp}, duration: 0.7 }} }}\n'
        f'  hitbox: {{ length: {hl}, width: {hw}, height: {hh} }}\n'
        '  permissions: { sitWithoutRidePermission: true }\n'
        '  parts: [\n'
        f'{seat_lines}\n'
        '  ]\n'
        '  rig: {\n'
        '    nativeTransform: true\n'
        f'    scale: {scale}\n'
        '    parts: [\n'
        f'{rig_inner}\n'
        '    ]\n'
        '  }\n'
        '}\n'
    )
    hjson_path.write_text(hjson, encoding="utf-8")


def _is_dump_bed_elem(name: str) -> bool:
    return (
        name.startswith("chassis_bed_")
        or name.startswith("paint_bed_")
        or name.startswith("trim_bed_")
        or name == "trim_dirt_pile"
        or name == "paint_tailgate"
        or name == "paint_cab_guard"
    )


def apply_bbmodel_overrides(
    zip_entries: dict[str, bytes],
    fleet_hjson_dir: Path,
    quantize: bool = True,
) -> tuple[list[str], list[str]]:
    """Returns (overridden_ids, newly_added_hjson_rel_paths)."""
    overridden: list[str] = []
    added_hjson: list[str] = []
    if not ASSETS_BBMODEL_DIR.exists():
        return overridden, added_hjson

    discovered = sorted(
        p.name for p in ASSETS_BBMODEL_DIR.iterdir()
        if p.is_dir() and (p / "raw_model.json").exists() and (p / "manifest.json").exists() and (p / "texture.png").exists()
    )

    for vid in discovered:
        if vid not in TARGET_SCALES:
            raise RuntimeError(f"Unknown vehicle in assets_bbmodel/: {vid} (add to TARGET_SCALES)")
        scale = TARGET_SCALES[vid]
        vdir = ASSETS_BBMODEL_DIR / vid
        raw_model = json.loads((vdir / "raw_model.json").read_text(encoding="utf-8"))
        manifest = json.loads((vdir / "manifest.json").read_text(encoding="utf-8"))
        raw_png = (vdir / "texture.png").read_bytes()

        tex_size = raw_model.get("texture_size", [256, 256])
        elems = raw_model["elements"]
        cubes = manifest["cubes"]
        if len(elems) != len(cubes):
            raise RuntimeError(f"{vid}: element count mismatch ({len(elems)} vs {len(cubes)})")

        pivots = {g["name"]: g["origin"] for g in manifest["groups"]}
        cube_by_name = {c["name"]: c for c in cubes}
        if len(cube_by_name) != len(cubes):
            raise RuntimeError(f"{vid}: duplicate cube names in manifest.json")

        present_parts = [p for p in PART_GROUPS if p in pivots]
        # Extract spinning nose propeller on cv_prop_plane
        if vid == "cv_prop_plane" and "propeller" not in present_parts:
            present_parts.append("propeller")
            pivots["propeller"] = [8.0, 14.8, -9.85]
        body_elems: list[dict[str, Any]] = []
        body_tint_elems: list[dict[str, Any]] = []
        dump_bed_elems: list[dict[str, Any]] = []
        part_elems: dict[str, list[dict[str, Any]]] = {p: [] for p in present_parts}
        part_tint_elems: dict[str, list[dict[str, Any]]] = {p: [] for p in present_parts if p.startswith("wheel_")}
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

            if vid == "cv_prop_plane" and name in ("stripe_spinner", "chassis_prop_v", "chassis_prop_h"):
                px, py, pz = pivots["propeller"]
                part_elems["propeller"].append(_translate_elem(elem_clean, 8.0 - px, 8.0 - py, 8.0 - pz))
            elif parent in part_elems:
                px, py, pz = pivots[parent]
                translated = _translate_elem(elem_clean, 8.0 - px, 8.0 - py, 8.0 - pz)
                part_elems[parent].append(translated)
                if parent in part_tint_elems:
                    wheel_tint_copy = copy.deepcopy(translated)
                    if name.startswith("rim_"):
                        for face in wheel_tint_copy.get("faces", {}).values():
                            face["tintindex"] = 0
                            uv = face.get("uv")
                            if uv and len(uv) == 4:
                                paint_uv_rects.append((float(uv[0]), float(uv[1]), float(uv[2]), float(uv[3])))
                    part_tint_elems[parent].append(wheel_tint_copy)
            elif vid == "cv_dump_truck" and _is_dump_bed_elem(name):
                dump_bed_elems.append(elem_clean)
            else:
                if name.startswith("glass_windshield_"):
                    faces = elem_clean.get("faces", {})
                    for f in faces.values():
                        uv = f.get("uv")
                        if uv and len(uv) == 4:
                            glass_uv_rects.append((float(uv[0]), float(uv[1]), float(uv[2]), float(uv[3])))
                    faces.pop("down", None)
                    faces.pop("south", None)
                body_elems.append(elem_clean)
                tint_copy = copy.deepcopy(elem_clean)
                if name.startswith("paint_"):
                    for face in tint_copy.get("faces", {}).values():
                        face["tintindex"] = 0
                        uv = face.get("uv")
                        if uv and len(uv) == 4:
                            paint_uv_rects.append((float(uv[0]), float(uv[1]), float(uv[2]), float(uv[3])))
                body_tint_elems.append(tint_copy)

        # Strict sanity assertion: every present wheel must be centered around (8, 8, 8)
        for wp in [p for p in present_parts if p.startswith("wheel_")]:
            w_elems = part_elems[wp]
            if not w_elems:
                raise RuntimeError(f"{vid}: {wp} has 0 elements!")
            xs = [v for e in w_elems for v in (e["from"][0], e["to"][0])]
            ys = [v for e in w_elems for v in (e["from"][1], e["to"][1])]
            zs = [v for e in w_elems for v in (e["from"][2], e["to"][2])]
            if min(xs) < 4.5 or max(xs) > 11.5 or min(ys) < 2.0 or max(ys) > 14.0 or min(zs) < 2.0 or max(zs) > 14.0:
                raise RuntimeError(
                    f"{vid}/{wp} off-center! x=[{min(xs):.2f},{max(xs):.2f}] "
                    f"y=[{min(ys):.2f},{max(ys):.2f}] z=[{min(zs):.2f},{max(zs):.2f}]"
                )

        # Drop stale procedural part models/items for this vehicle (keep *_key.*)
        prefix_models = f"assets/cityvehicles/models/item/{vid}/"
        prefix_items = f"assets/cityvehicles/items/{vid}/"
        for k in list(zip_entries.keys()):
            if (k.startswith(prefix_models) or k.startswith(prefix_items)) and not k.endswith("_key.json"):
                del zip_entries[k]

        atlas_png = _optimize_png(raw_png, glass_uv_rects, quantize=quantize)
        tint_png = _build_tint_texture(raw_png, paint_uv_rects, glass_uv_rects, quantize=quantize)

        tex_ref = f"cityvehicles:item/{vid}"
        tint_ref = f"cityvehicles:item/{vid}_tint"
        zip_entries[f"assets/cityvehicles/textures/item/{vid}.png"] = atlas_png
        zip_entries[f"assets/cityvehicles/textures/item/{vid}_tint.png"] = tint_png

        # Clear any remaining coplanar overlapping unrotated face pairs (zero Z-fighting in-game!)
        _de_zfight_unrot(body_elems)
        _de_zfight_unrot(body_tint_elems)
        _de_zfight_unrot(dump_bed_elems)
        for p in present_parts:
            _de_zfight_unrot(part_elems[p])
            if p in part_tint_elems:
                _de_zfight_unrot(part_tint_elems[p])

        # Write models
        zip_entries[f"{prefix_models}body.json"] = _make_model_json(tex_ref, body_elems, tex_size)
        zip_entries[f"{prefix_models}body_tint.json"] = _make_model_json(tint_ref, body_tint_elems, tex_size)
        for p in present_parts:
            zip_entries[f"{prefix_models}{p}.json"] = _make_model_json(tex_ref, part_elems[p], tex_size)
            if p in part_tint_elems:
                zip_entries[f"{prefix_models}{p}_tint.json"] = _make_model_json(tint_ref, part_tint_elems[p], tex_size)
        has_dump_bed = bool(dump_bed_elems)
        if has_dump_bed:
            zip_entries[f"{prefix_models}dump_bed.json"] = _make_model_json(tex_ref, dump_bed_elems, tex_size)

        # Write item definitions
        zip_entries[f"{prefix_items}body.json"] = json.dumps(
            {"model": {"type": "minecraft:model", "model": f"cityvehicles:item/{vid}/body"}}, separators=(",", ":")
        ).encode("utf-8")
        zip_entries[f"{prefix_items}body_tint.json"] = json.dumps(
            {
                "model": {
                    "type": "minecraft:model",
                    "model": f"cityvehicles:item/{vid}/body_tint",
                    "tints": [{"type": "minecraft:dye", "default": -1}],
                }
            },
            separators=(",", ":"),
        ).encode("utf-8")
        for p in present_parts:
            zip_entries[f"{prefix_items}{p}.json"] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"cityvehicles:item/{vid}/{p}"}}, separators=(",", ":")
            ).encode("utf-8")
            if p in part_tint_elems:
                zip_entries[f"{prefix_items}{p}_tint.json"] = json.dumps(
                    {
                        "model": {
                            "type": "minecraft:model",
                            "model": f"cityvehicles:item/{vid}/{p}_tint",
                            "tints": [{"type": "minecraft:dye", "default": -1}],
                        }
                    },
                    separators=(",", ":"),
                ).encode("utf-8")
        if has_dump_bed:
            zip_entries[f"{prefix_items}dump_bed.json"] = json.dumps(
                {"model": {"type": "minecraft:model", "model": f"cityvehicles:item/{vid}/dump_bed"}}, separators=(",", ":")
            ).encode("utf-8")

        # Update existing .hjson OR emit complete new .hjson for the 12 new vehicles
        hjson_path = fleet_hjson_dir / f"{vid}.hjson"
        if hjson_path.exists():
            _update_existing_hjson_rig(hjson_path, vid, scale, present_parts, pivots, has_dump_bed)
            if vid == "cv_cybertruck":
                txt = hjson_path.read_text(encoding="utf-8")
                txt = re.sub(
                    r'fuel:\s*\{[^}]*\}',
                    'fuel: { usage: 1.4, typeId: "ELECTRIC" }\n  exhaust: { enabled: false }',
                    txt, count=1,
                )
                txt = re.sub(
                    r'sounds:\s*\{[^\n]*\}',
                    'sounds: { start: { sound: "minecraft:block.note_block.chime", volume: 0.30, pitch: 1.45, duration: 0.45 }, '
                    'idle: { sound: "minecraft:block.beacon.ambient", volume: 0.08, pitch: 1.35, duration: 1.2 }, '
                    'accelerate: { sound: "minecraft:block.amethyst_block.chime", volume: 0.24, pitch: 1.35, duration: 0.55 }, '
                    'driving: { sound: "minecraft:block.beacon.ambient", volume: 0.20, pitch: 1.25, duration: 0.9 }, '
                    'slowingDown: { sound: "minecraft:block.amethyst_block.chime", volume: 0.16, pitch: 0.92, duration: 0.5 } }',
                    txt, count=1,
                )
                hjson_path.write_text(txt, encoding="utf-8")
        elif vid in NEW_VEHICLE_SPECS:
            _write_new_hjson(hjson_path, vid, scale, present_parts, pivots)
            added_hjson.append(f"vehicles/fleet/{vid}.hjson")
        else:
            raise RuntimeError(f"Missing .hjson spec for {vid}")

        # Unified custom 16x16 pixel-art key icon & universal item model for ALL 34 vehicles
        # Remove any legacy pixel/<vid>_key.* indirection left by generate_custom_15_vehicles.py
        zip_entries.pop(f"assets/cityvehicles/models/item/pixel/{vid}_key.json", None)
        zip_entries.pop(f"assets/cityvehicles/textures/item/pixel/{vid}_key.png", None)
        style_primary, style_accent, style_motif = VEHICLE_KEY_STYLES.get(
            vid, (NEW_VEHICLE_SPECS.get(vid, {}).get("key_rgb", (184, 192, 204)), (232, 238, 246), "car")
        )
        key_png = _make_key_icon_png(style_primary, style_accent, style_motif)
        zip_entries[f"assets/cityvehicles/textures/item/{vid}_key.png"] = key_png
        zip_entries[f"assets/cityvehicles/models/item/{vid}_key.json"] = json.dumps(
            {"parent": "minecraft:item/generated", "textures": {"layer0": f"cityvehicles:item/{vid}_key"}},
            separators=(",", ":"),
        ).encode("utf-8")
        zip_entries[f"assets/cityvehicles/items/{vid}_key.json"] = json.dumps(
            {"model": {"type": "minecraft:model", "model": f"cityvehicles:item/{vid}_key"}},
            separators=(",", ":"),
        ).encode("utf-8")

        print(
            f"BB [{vid:18s}]: body={len(body_elems):3d} wheels={len([p for p in present_parts if p.startswith('wheel_')])} "
            f"dump={len(dump_bed_elems):2d} atlas={len(atlas_png)/1024:4.1f}KB tint={len(tint_png)/1024:4.1f}KB"
        )
        overridden.append(vid)

    return overridden, added_hjson
