#!/usr/bin/env python3
"""
Generates 3 crisp, multi-layer OpenNBS v5 Drake-style radio tracks into
src/main/resources/radio/nbs/ (gods_plan.nbs, one_dance.nbs, passionfruit.nbs).
Uses only Python stdlib.
"""

from __future__ import annotations

import struct
from pathlib import Path

OUT_DIR = Path(__file__).resolve().parent.parent / "src/main/resources/radio/nbs"

# OpenNBS instrument IDs
HARP = 0
BASS = 1
BASEDRUM = 2
SNARE = 3
HAT = 4
GUITAR = 5
FLUTE = 6
BELL = 7
CHIME = 8
BIT = 13
PLING = 15


def _str(s: str) -> bytes:
    b = s.encode("utf-8")
    return struct.pack("<I", len(b)) + b


def write_nbs_v5(
    path: Path,
    title: str,
    author: str,
    tps: float,
    layers: list[tuple[str, int]],
    notes: list[tuple[int, int, int, int, int]],
) -> None:
    """
    notes: list of (tick, layer_idx, instrument, key, velocity)
    OpenNBS key 45 = F#4 (pitch 1.0 in Minecraft).
    """
    by_tick: dict[int, list[tuple[int, int, int, int]]] = {}
    max_tick = 0
    for tick, layer_idx, inst, key, vel in notes:
        by_tick.setdefault(tick, []).append((layer_idx, inst, key, vel))
        if tick > max_tick:
            max_tick = tick

    buf = bytearray()
    # Header (OpenNBS v5)
    buf += struct.pack("<HBBHH", 0, 5, 16, max_tick + 1, len(layers))
    buf += _str(title)
    buf += _str(author)
    buf += _str(author)
    buf += _str("CityVehicles Radio OpenNBS v5 arrangement")
    buf += struct.pack("<H", int(round(tps * 100)))
    buf += struct.pack("<BBBIIIII", 0, 10, 4, 0, 0, 0, 0, 0)
    buf += _str("")
    # v4+ loop settings: loop=1, maxLoopCount=0 (infinite), loopStartTick=0
    buf += struct.pack("<BBH", 1, 0, 0)

    # Note blocks
    prev_tick = -1
    for tick in sorted(by_tick.keys()):
        tick_jump = tick - prev_tick
        prev_tick = tick
        buf += struct.pack("<H", tick_jump)
        tick_notes = sorted(by_tick[tick], key=lambda x: x[0])
        prev_layer = -1
        for layer_idx, inst, key, vel in tick_notes:
            layer_jump = layer_idx - prev_layer
            prev_layer = layer_idx
            buf += struct.pack("<HBB", layer_jump, inst & 0xFF, key & 0xFF)
            buf += struct.pack("<BBh", max(1, min(100, vel)), 100, 0)
        buf += struct.pack("<H", 0)
    buf += struct.pack("<H", 0)

    # Layers metadata
    for name, vol in layers:
        buf += _str(name)
        buf += struct.pack("<BBB", 0, max(0, min(100, vol)), 100)

    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(bytes(buf))
    print(f"Wrote {path.name}: {len(notes)} notes, {max_tick + 1} ticks, {len(buf)} bytes")


def build_gods_plan() -> None:
    # Em - G - D - C trap-bell progression @ ~10 TPS (150 BPM eighth/quarter hybrid)
    # Key map (45 = F#4, 48 = A4, 50 = B4, 51 = C5, 53 = D5, 55 = E5, 43 = E4, 40 = C#4, 39 = C4, 41 = D4)
    # Accurate semitones relative to F#4=45:
    # C4=39, D4=41, E4=43, F#4=45, G4=46, A4=48, B4=50, C5=51, D5=53, E5=55, G5=58(folds)->46
    # Use clean pentatonic hook in C major / A minor (C=39, D=41, E=43, G=46, A=48, B=50)
    layers = [
        ("Pling Hook", 85),
        ("Chime Pad", 55),
        ("808 Bass", 90),
        ("Trap Drums", 75),
    ]
    chords = [
        (39, [48, 51, 55, 51]),  # A minor feel
        (36, [48, 51, 55, 53]),  # F
        (39, [46, 50, 53, 55]),  # G
        (43, [46, 51, 53, 50]),  # C/Em
    ]
    notes: list[tuple[int, int, int, int, int]] = []
    t = 0
    for _rep in range(6):
        for root, arp in chords:
            # 16 ticks per bar
            for step in range(16):
                # Pling arpeggio
                if step in (0, 2, 4, 6, 8, 10, 12, 14):
                    notes.append((t + step, 0, PLING, arp[(step // 2) % len(arp)], 92 if step % 4 == 0 else 74))
                # Soft pad chord
                if step in (0, 8):
                    notes.append((t + step, 1, CHIME, arp[0], 70))
                # 808 Bass
                if step in (0, 3, 6, 10, 14):
                    notes.append((t + step, 2, BASS, root + (12 if step == 14 else 0), 95))
                # Trap kick / snare / rolling hi-hat
                if step in (0, 6, 10):
                    notes.append((t + step, 3, BASEDRUM, 38, 92))
                if step in (4, 12):
                    notes.append((t + step, 3, SNARE, 45, 88))
                if step % 2 == 0 or step in (7, 15):
                    notes.append((t + step, 3, HAT, 50, 68 if step % 2 == 0 else 54))
            t += 16
    write_nbs_v5(OUT_DIR / "gods_plan.nbs", "God's Plan", "Drake", 10.0, layers, notes)


def build_one_dance() -> None:
    # Dancehall / afrobeat bounce @ 10 TPS
    layers = [
        ("Piano Chords", 88),
        ("Lead Melody", 78),
        ("Warm Bass", 88),
        ("Afro Drums", 80),
    ]
    progression = [
        (43, [46, 50, 55]),  # Em-ish
        (41, [45, 48, 53]),  # D/F#
        (39, [43, 46, 51]),  # C
        (41, [45, 50, 53]),  # D
    ]
    notes: list[tuple[int, int, int, int, int]] = []
    t = 0
    for _rep in range(6):
        for root, triad in progression:
            for step in range(16):
                # Syncopated piano stabs
                if step in (0, 3, 6, 8, 11, 14):
                    for k in triad:
                        notes.append((t + step, 0, HARP, k, 82))
                # Light melody bounce
                if step in (2, 6, 10, 12, 15):
                    mel_k = triad[step % len(triad)] + 12
                    notes.append((t + step, 1, FLUTE, mel_k, 74))
                # Sub bass groove
                if step in (0, 6, 8, 14):
                    notes.append((t + step, 2, BASS, root, 92))
                # Classic dancehall tresillo kick + snare
                if step in (0, 4, 8, 12):
                    notes.append((t + step, 3, BASEDRUM, 38, 92))
                if step in (3, 6, 11, 14):
                    notes.append((t + step, 3, SNARE, 46, 82))
                if step % 2 == 1:
                    notes.append((t + step, 3, HAT, 52, 58))
            t += 16
    write_nbs_v5(OUT_DIR / "one_dance.nbs", "One Dance", "Drake", 10.0, layers, notes)


def build_passionfruit() -> None:
    # Dreamy tropical synth & soft bell bounce @ 9.5 TPS
    layers = [
        ("Bell Chords", 80),
        ("Bit Arp", 72),
        ("Smooth Bass", 85),
        ("Soft Perc", 68),
    ]
    chords = [
        (40, [48, 52, 55]),
        (38, [46, 50, 53]),
        (41, [48, 53, 57]),
        (39, [47, 51, 55]),
    ]
    notes: list[tuple[int, int, int, int, int]] = []
    t = 0
    for _rep in range(6):
        for root, triad in chords:
            for step in range(16):
                if step in (0, 6, 12):
                    for k in triad:
                        notes.append((t + step, 0, BELL, k, 72))
                if step in (0, 2, 4, 6, 8, 10, 12, 14):
                    notes.append((t + step, 1, BIT, triad[(step // 2) % 3], 64))
                if step in (0, 4, 8, 12):
                    notes.append((t + step, 2, BASS, root, 86))
                if step in (0, 8):
                    notes.append((t + step, 3, BASEDRUM, 36, 82))
                if step in (4, 12):
                    notes.append((t + step, 3, SNARE, 48, 66))
                if step % 2 == 0:
                    notes.append((t + step, 3, HAT, 54, 52))
            t += 16
    write_nbs_v5(OUT_DIR / "passionfruit.nbs", "Passionfruit", "Drake", 9.5, layers, notes)


def main() -> None:
    build_gods_plan()
    build_one_dance()
    build_passionfruit()


if __name__ == "__main__":
    main()
