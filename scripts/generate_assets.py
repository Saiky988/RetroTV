#!/usr/bin/env python3
"""Generate crisp PNG Android TV banner (320x180) and launcher icons using Python stdlib only."""

from __future__ import annotations

import math
import struct
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "app/src/main/res"


def write_png(path: Path, width: int, height: int, pixels: bytearray) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    raw = bytearray()
    stride = width * 4
    for y in range(height):
        raw.append(0)
        raw.extend(pixels[y * stride : (y + 1) * stride])

    def chunk(ctype: bytes, data: bytes) -> bytes:
        crc = zlib.crc32(ctype + data) & 0xFFFFFFFF
        return struct.pack(">I", len(data)) + ctype + data + struct.pack(">I", crc)

    ihdr = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + chunk(b"IEND", b"")
    path.write_bytes(png)


def set_px(buf: bytearray, w: int, h: int, x: int, y: int, rgba: tuple[int, int, int, int]) -> None:
    if 0 <= x < w and 0 <= y < h:
        idx = (y * w + x) * 4
        r, g, b, a = rgba
        if a == 255:
            buf[idx : idx + 4] = bytes((r, g, b, 255))
        elif a > 0:
            af = a / 255.0
            inv = 1.0 - af
            buf[idx] = int(buf[idx] * inv + r * af)
            buf[idx + 1] = int(buf[idx + 1] * inv + g * af)
            buf[idx + 2] = int(buf[idx + 2] * inv + b * af)
            buf[idx + 3] = min(255, int(buf[idx + 3] + a * inv))


def draw_rect(buf: bytearray, w: int, h: int, x0: int, y0: int, x1: int, y1: int, rgba: tuple[int, int, int, int], r: int = 0) -> None:
    for y in range(y0, y1):
        for x in range(x0, x1):
            if r > 0:
                dx = max(x0 + r - x, 0, x - (x1 - r - 1))
                dy = max(y0 + r - y, 0, y - (y1 - r - 1))
                if dx * dx + dy * dy > r * r:
                    continue
            set_px(buf, w, h, x, y, rgba)


def draw_circle(buf: bytearray, w: int, h: int, cx: float, cy: float, radius: float, rgba: tuple[int, int, int, int]) -> None:
    r2 = radius * radius
    for y in range(int(cy - radius) - 1, int(cy + radius) + 2):
        for x in range(int(cx - radius) - 1, int(cx + radius) + 2):
            if (x - cx) ** 2 + (y - cy) ** 2 <= r2:
                set_px(buf, w, h, x, y, rgba)


FONT_5X7 = {
    "R": ["11110", "10001", "10001", "11110", "10100", "10010", "10001"],
    "E": ["11111", "10000", "10000", "11110", "10000", "10000", "11111"],
    "T": ["11111", "00100", "00100", "00100", "00100", "00100", "00100"],
    "O": ["01110", "10001", "10001", "10001", "10001", "10001", "01110"],
    "V": ["10001", "10001", "10001", "10001", "10001", "01010", "00100"],
}


def draw_text(buf: bytearray, w: int, h: int, text: str, ox: int, oy: int, scale: int, rgba: tuple[int, int, int, int]) -> None:
    cx = ox
    for ch in text:
        glyph = FONT_5X7.get(ch)
        if glyph:
            for gy, row in enumerate(glyph):
                for gx, bit in enumerate(row):
                    if bit == "1":
                        draw_rect(buf, w, h, cx + gx * scale, oy + gy * scale, cx + (gx + 1) * scale, oy + (gy + 1) * scale, rgba)
        cx += 6 * scale


def make_gradient_bg(w: int, h: int) -> bytearray:
    buf = bytearray(w * h * 4)
    for y in range(h):
        for x in range(w):
            t = (x / w) * 0.6 + (y / h) * 0.4
            r = int(11 + 14 * t)
            g = int(17 + 26 * t)
            b = int(29 + 38 * (1 - abs(t - 0.5)))
            # Subtle CRT scanline
            if y % 4 == 0:
                r = max(0, r - 3)
                g = max(0, g - 3)
                b = max(0, b - 3)
            idx = (y * w + x) * 4
            buf[idx : idx + 4] = bytes((r, g, b, 255))
    return buf


def make_banner() -> None:
    w, h = 320, 180
    buf = make_gradient_bg(w, h)
    # Soft glow orb behind gamepad emblem
    for y in range(h):
        for x in range(w):
            d = math.hypot(x - 160, y - 72)
            if d < 110:
                alpha = int(42 * (1.0 - d / 110.0) ** 2)
                set_px(buf, w, h, x, y, (34, 211, 238, alpha))
    # Retro controller silhouette
    draw_rect(buf, w, h, 108, 34, 212, 86, (22, 27, 34, 255), r=20)
    draw_rect(buf, w, h, 111, 37, 209, 83, (34, 211, 238, 220), r=18)
    draw_rect(buf, w, h, 114, 40, 206, 80, (17, 24, 39, 255), r=15)
    # D-pad
    draw_rect(buf, w, h, 129, 56, 151, 64, (226, 232, 240, 255), r=2)
    draw_rect(buf, w, h, 136, 49, 144, 71, (226, 232, 240, 255), r=2)
    # Face buttons (Xbox-ish colors)
    draw_circle(buf, w, h, 184, 52, 4.5, (251, 191, 36, 255))   # Y
    draw_circle(buf, w, h, 194, 60, 4.5, (239, 68, 68, 255))    # B
    draw_circle(buf, w, h, 174, 60, 4.5, (59, 130, 246, 255))   # X
    draw_circle(buf, w, h, 184, 68, 4.5, (34, 197, 94, 255))    # A
    # RETROTV title text
    text_w = (len("RETROTV") * 6 - 1) * 4
    draw_text(buf, w, h, "RETROTV", (w - text_w) // 2, 108, 4, (243, 244, 246, 255))
    draw_text(buf, w, h, "RETRO", (w - text_w) // 2, 108, 4, (34, 211, 238, 255))
    # Bottom accent bar
    draw_rect(buf, w, h, 96, 148, 224, 152, (34, 211, 238, 220), r=2)
    write_png(RES / "drawable-xhdpi/tv_banner.png", w, h, buf)


def make_icon(size: int, round_mask: bool, out_path: Path) -> None:
    buf = make_gradient_bg(size, size)
    cx = cy = size / 2
    s = size / 192.0
    # Rounded tile / controller body
    draw_rect(buf, size, size, int(26 * s), int(56 * s), int(166 * s), int(136 * s), (34, 211, 238, 255), r=int(32 * s))
    draw_rect(buf, size, size, int(33 * s), int(63 * s), int(159 * s), int(129 * s), (17, 24, 39, 255), r=int(26 * s))
    # D-pad
    draw_rect(buf, size, size, int(52 * s), int(90 * s), int(86 * s), int(102 * s), (241, 245, 249, 255), r=int(3 * s))
    draw_rect(buf, size, size, int(63 * s), int(79 * s), int(75 * s), int(113 * s), (241, 245, 249, 255), r=int(3 * s))
    # Buttons
    draw_circle(buf, size, size, 128 * s, 83 * s, 7.2 * s, (251, 191, 36, 255))
    draw_circle(buf, size, size, 141 * s, 96 * s, 7.2 * s, (239, 68, 68, 255))
    draw_circle(buf, size, size, 115 * s, 96 * s, 7.2 * s, (59, 130, 246, 255))
    draw_circle(buf, size, size, 128 * s, 109 * s, 7.2 * s, (34, 197, 94, 255))

    if round_mask:
        r2 = (size / 2 - 2) ** 2
        for y in range(size):
            for x in range(size):
                if (x - cx) ** 2 + (y - cy) ** 2 > r2:
                    idx = (y * size + x) * 4
                    buf[idx + 3] = 0
    write_png(out_path, size, size, buf)


def main() -> None:
    make_banner()
    for folder, px in [("mipmap-mdpi", 48), ("mipmap-hdpi", 72), ("mipmap-xhdpi", 96), ("mipmap-xxhdpi", 144), ("mipmap-xxxhdpi", 192)]:
        make_icon(px, False, RES / folder / "ic_launcher.png")
        make_icon(px, True, RES / folder / "ic_launcher_round.png")
    print("Generated tv_banner.png and mipmap launcher icons.")


if __name__ == "__main__":
    main()
