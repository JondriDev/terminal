#!/usr/bin/env python3
"""
MESIN · XENO terminal icon generator
─────────────────────────────────────
Draws the terminal mark — a bioluminescent prompt chevron and a block cursor
on the deep-field void — with no third-party deps (pure struct + zlib). Emits
the PWA / favicon assets referenced by index.html and manifest.webmanifest:

    favicon.png                       (64)
    icons/icon-192.png                (192)
    icons/icon-512.png                (512)
    icons/icon-maskable-192.png       (192, glyph in the safe zone)
    icons/icon-maskable-512.png       (512, glyph in the safe zone)

Run:  python3 gen_icons.py        (from web/)
"""

import math
import os
import struct
import zlib

# ── Deep-Field palette (sRGB), matching the design system ──
VOID    = (0x03, 0x06, 0x0e)
PANEL   = (0x09, 0x14, 0x24)   # raised glass panel
SIGNAL  = (0x34, 0xf5, 0xd6)   # bioluminescent teal
ION     = (0x4d, 0x9b, 0xff)   # electric blue
XENON   = (0xd6, 0xfb, 0xf4)   # pale luminescence

SS = 3   # supersample factor (anti-aliasing)


def clamp(x, lo, hi):
    return lo if x < lo else hi if x > hi else x


def smoothstep(a, b, x):
    if b == a:
        return 0.0 if x < a else 1.0
    t = clamp((x - a) / (b - a), 0.0, 1.0)
    return t * t * (3 - 2 * t)


def lerp(c0, c1, t):
    return tuple(c0[i] + (c1[i] - c0[i]) * t for i in range(3))


def add_glow(acc, color, amount):
    for i in range(3):
        acc[i] += color[i] * amount


def seg_dist(px, py, ax, ay, bx, by):
    """Distance from point to segment AB."""
    vx, vy = bx - ax, by - ay
    wx, wy = px - ax, py - ay
    seg2 = vx * vx + vy * vy
    t = clamp((wx * vx + wy * vy) / seg2, 0.0, 1.0) if seg2 else 0.0
    dx, dy = px - (ax + t * vx), py - (ay + t * vy)
    return math.hypot(dx, dy)


def rounded_box_sdf(px, py, hw, hh, r):
    """Signed distance to a rounded rectangle centred at origin."""
    qx, qy = abs(px) - (hw - r), abs(py) - (hh - r)
    return math.hypot(max(qx, 0.0), max(qy, 0.0)) + min(max(qx, qy), 0.0) - r


def render(size, glyph):
    s = size * SS
    cx = cy = s / 2.0
    half = s / 2.0
    g = glyph  # overall glyph scale

    # Prompt chevron "›" — two strokes meeting at a point, left of centre.
    ax, ay = cx - 0.34 * half * g, cy - 0.26 * half * g
    mx, my = cx - 0.06 * half * g, cy
    bx, by = cx - 0.34 * half * g, cy + 0.26 * half * g
    stroke = 0.060 * half * g

    # Block cursor — filled rounded square, right of the chevron.
    cur_cx = cx + 0.26 * half * g
    cur_hw = 0.105 * half * g
    cur_hh = 0.165 * half * g
    cur_r = 0.030 * half * g

    glow = 0.16 * half * g

    raw = bytearray()
    for y in range(s):
        raw.append(0)  # PNG filter byte: none
        for x in range(s):
            fx, fy = x + 0.5, y + 0.5
            rn = math.hypot(fx - cx, fy - cy) / half

            # Background: raised panel fading to deep void + edge vignette.
            col = list(lerp(PANEL, VOID, smoothstep(0.0, 1.05, rn)))
            col = list(lerp(tuple(col), VOID, smoothstep(0.84, 1.0, rn)))

            # Faint scanlines beneath the glyph (the "instrumented glass" read).
            if (y // SS) % 4 == 0:
                add_glow(col, SIGNAL, 0.015)

            # Chevron strokes.
            d_chev = min(seg_dist(fx, fy, ax, ay, mx, my),
                         seg_dist(fx, fy, mx, my, bx, by))
            edge = smoothstep(stroke, stroke - 1.5 * SS, d_chev)
            col = list(lerp(tuple(col), ION, 0.85 * edge))
            col = list(lerp(tuple(col), SIGNAL, 0.85 * smoothstep(stroke * 0.6, 0.0, d_chev)))
            add_glow(col, SIGNAL, 0.7 * math.exp(-(d_chev / glow) ** 2))

            # Block cursor.
            d_cur = rounded_box_sdf(fx - cur_cx, fy - cy, cur_hw, cur_hh, cur_r)
            fill = smoothstep(1.5 * SS, -1.5 * SS, d_cur)
            col = list(lerp(tuple(col), SIGNAL, 0.92 * fill))
            # Bright inner core toward xenon.
            col = list(lerp(tuple(col), XENON, 0.5 * smoothstep(0.0, -cur_hw * 0.8, d_cur)))
            add_glow(col, SIGNAL, 0.55 * math.exp(-(max(d_cur, 0.0) / glow) ** 2))

            raw.extend(bytes(clamp(int(round(c)), 0, 255) for c in col))

    return downsample(raw, s)


def downsample(raw, s):
    out_size = s // SS
    stride = 1 + s * 3
    out = bytearray()
    for oy in range(out_size):
        out.append(0)
        for ox in range(out_size):
            r = gg = b = 0
            for j in range(SS):
                base = (oy * SS + j) * stride + 1 + (ox * SS) * 3
                for i in range(SS):
                    p = base + i * 3
                    r += raw[p]; gg += raw[p + 1]; b += raw[p + 2]
            n = SS * SS
            out.extend((r // n, gg // n, b // n))
    return out_size, out


def chunk(ctype, data):
    c = ctype + data
    return struct.pack('>I', len(data)) + c + struct.pack('>I', zlib.crc32(c) & 0xffffffff)


def write_png(path, size, glyph):
    out_size, rows = render(size, glyph)
    ihdr = chunk(b'IHDR', struct.pack('>IIBBBBB', out_size, out_size, 8, 2, 0, 0, 0))
    png = b'\x89PNG\r\n\x1a\n' + ihdr + chunk(b'IDAT', zlib.compress(bytes(rows), 9)) + chunk(b'IEND', b'')
    os.makedirs(os.path.dirname(path) or '.', exist_ok=True)
    with open(path, 'wb') as f:
        f.write(png)
    print(f'  ✓ {path}  ({out_size}×{out_size})')


if __name__ == '__main__':
    os.chdir(os.path.dirname(os.path.abspath(__file__)))
    print('MESIN · rendering the terminal mark…')
    write_png('favicon.png',                 64,  1.05)
    write_png('icons/icon-192.png',         192,  0.92)
    write_png('icons/icon-512.png',         512,  0.92)
    write_png('icons/icon-maskable-192.png', 192, 0.66)   # safe zone
    write_png('icons/icon-maskable-512.png', 512, 0.66)   # safe zone
    print('Done.')
