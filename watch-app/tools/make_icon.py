#!/usr/bin/env python3
"""Draws the app's icon, a dumbbell on black, without any library: python3 watch-app/tools/make_icon.py"""

import struct
import zlib
from pathlib import Path

SIZE = 1024
SMOOTH = 4  # samples across a pixel, for soft edges
BLUE, WHITE = (0x50, 0xA5, 0xFF), (0xFF, 0xFF, 0xFF)
# Left, top, right, bottom, corner radius and color, drawn in this order. The middle is 512.
BARS = [
    (232, 484, 792, 540, 20, WHITE),
    (200, 432, 260, 592, 28, BLUE),
    (278, 352, 366, 672, 36, BLUE),
    (658, 352, 746, 672, 36, BLUE),
    (764, 432, 824, 592, 28, BLUE),
]


def inside(x, y, bar):
    left, top, right, bottom, radius, _ = bar
    if not (left <= x <= right and top <= y <= bottom):
        return False
    dx = max(left + radius - x, x - right + radius, 0)
    dy = max(top + radius - y, y - bottom + radius, 0)
    return dx * dx + dy * dy <= radius * radius


def color(x, y):
    """The pixel's color: the average of its samples."""
    near = [b for b in BARS if b[0] - 1 <= x <= b[2] and b[1] - 1 <= y <= b[3]]
    if not near:
        return b"\0\0\0"
    total = [0, 0, 0]
    for i in range(SMOOTH * SMOOTH):
        at = (x + (i % SMOOTH + 0.5) / SMOOTH, y + (i // SMOOTH + 0.5) / SMOOTH)
        for bar in reversed(near):
            if inside(*at, bar):
                total = [t + c for t, c in zip(total, bar[5])]
                break
    return bytes(round(t / (SMOOTH * SMOOTH)) for t in total)


def chunk(name, data):
    return struct.pack(">I", len(data)) + name + data + struct.pack(">I", zlib.crc32(name + data))


def main():
    rows = b"".join(b"\0" + b"".join(color(x, y) for x in range(SIZE)) for y in range(SIZE))
    picture = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", SIZE, SIZE, 8, 2, 0, 0, 0)) \
        + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b"")
    path = Path(__file__).resolve().parents[1] / "App/Assets.xcassets/AppIcon.appiconset/AppIcon.png"
    path.write_bytes(picture)
    print(path, len(picture), "bytes")


if __name__ == "__main__":
    main()
