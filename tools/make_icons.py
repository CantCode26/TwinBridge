#!/usr/bin/env python3
"""Generate dependency-free launcher PNGs for the startup probe."""

from __future__ import annotations

import math
import struct
import zlib
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
RES_DIR = ROOT / "app" / "src" / "main" / "res"
SIZES = {
    "mdpi": 48,
    "hdpi": 72,
    "xhdpi": 96,
    "xxhdpi": 144,
    "xxxhdpi": 192,
}


def rounded_rect_alpha(x: float, y: float, left: float, top: float, right: float, bottom: float, radius: float) -> float:
    cx = min(max(x, left + radius), right - radius)
    cy = min(max(y, top + radius), bottom - radius)
    distance = math.hypot(x - cx, y - cy)
    return max(0.0, min(1.0, radius + 0.5 - distance))


def mix(a: tuple[int, int, int], b: tuple[int, int, int], amount: float) -> tuple[int, int, int]:
    return tuple(round(a[i] + (b[i] - a[i]) * amount) for i in range(3))


def pixel(size: int, px: int, py: int) -> tuple[int, int, int, int]:
    x = (px + 0.5) / size
    y = (py + 0.5) / size
    background_alpha = rounded_rect_alpha(x, y, 0.04, 0.04, 0.96, 0.96, 0.20)
    if background_alpha <= 0:
        return (0, 0, 0, 0)

    color = mix((20, 100, 244), (18, 184, 166), min(1.0, (x + y) / 2))

    # Two white handset silhouettes with a small bridge between them.
    left_alpha = rounded_rect_alpha(x, y, 0.21, 0.25, 0.44, 0.75, 0.035)
    right_alpha = rounded_rect_alpha(x, y, 0.56, 0.25, 0.79, 0.75, 0.035)
    bridge_alpha = rounded_rect_alpha(x, y, 0.41, 0.465, 0.59, 0.535, 0.025)
    white_alpha = max(left_alpha, right_alpha, bridge_alpha)

    if white_alpha > 0:
        color = mix(color, (255, 255, 255), white_alpha)
    return (*color, round(background_alpha * 255))


def write_png(path: Path, size: int) -> None:
    rows = []
    for py in range(size):
        row = bytearray([0])
        for px in range(size):
            row.extend(pixel(size, px, py))
        rows.append(bytes(row))

    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(b"".join(rows), 9))
    png += chunk(b"IEND", b"")
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(png)


for density, size in SIZES.items():
    output = RES_DIR / f"mipmap-{density}" / "ic_launcher.png"
    write_png(output, size)
    print(f"{output.relative_to(ROOT)}: {output.stat().st_size} bytes")
