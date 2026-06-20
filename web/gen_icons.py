#!/usr/bin/env python3
"""
MESIN · web icon generator
─────────────────────────────────────────────────────────────
Renders Mesin's mark — a Deep-Field terminal prompt (signal
chevron + cursor block) — into the PNGs the PWA manifest and
favicon reference, so the web terminal installs to the home
screen like a real app. Pure standard library (struct + zlib),
anti-aliased via 3× supersampling.

    python3 web/gen_icons.py   # run from repo root

Outputs (relative to web/):
    icons/icon-192.png           192×192   any
    icons/icon-512.png           512×512   any
    icons/icon-maskable-192.png  192×192   maskable (safe zone)
    icons/icon-maskable-512.png  512×512   maskable (safe zone)
"""
import math, os, struct, zlib

HERE = os.path.dirname(os.path.abspath(__file__))

# ── Deep-Field palette (1:1 with the design system) ──
VOID   = (3, 6, 14)
SIGNAL = (52, 245, 214)
AURORA = (92, 240, 168)
ION    = (77, 155, 255)
PLASMA = (176, 107, 255)
XENON  = (214, 251, 244)


def lerp(a, b, t):
    return tuple(a[i] + (b[i] - a[i]) * t for i in range(3))


def seg_dist(px, py, ax, ay, bx, by):
    """Distance from point to segment AB."""
    dx, dy = bx - ax, by - ay
    L2 = dx * dx + dy * dy
    t = 0.0 if L2 == 0 else max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / L2))
    return math.hypot(px - (ax + t * dx), py - (ay + t * dy))


def aa(d, w):
    """1 inside a stroke of half-width w, anti-aliased at the rim."""
    return max(0.0, min(1.0, 1.0 - (d - w) / 0.018))


def sample(nx, ny, scale):
    r = math.hypot(nx, ny)
    glow = max(0.0, 1.0 - r / 1.35)
    wash = lerp(lerp(ION, PLASMA, (nx + 1) / 2), SIGNAL, max(0.0, 0.5 - ny))
    col = lerp(VOID, wash, 0.15 * glow * glow)

    gx, gy = nx / scale, ny / scale
    # Gradient along the prompt direction (signal → aurora: terminal glow).
    t = max(0.0, min(1.0, (gx + 1) / 2))
    ink_col = lerp(SIGNAL, AURORA, t)

    # Prompt chevron "❯": two rounded strokes meeting at the tip.
    d_chev = min(
        seg_dist(gx, gy, -0.42, -0.34, -0.02, 0.0),
        seg_dist(gx, gy, -0.02, 0.0, -0.42, 0.34),
    )
    chev = aa(d_chev, 0.085)

    # Cursor block to the right of the prompt.
    bx0, bx1, by0, by1 = 0.16, 0.44, -0.13, 0.13
    inside = (bx0 - 0.03 < gx < bx1 + 0.03) and (by0 - 0.03 < gy < by1 + 0.03)
    dxb = max(bx0 - gx, 0, gx - bx1)
    dyb = max(by0 - gy, 0, gy - by1)
    d_block = math.hypot(dxb, dyb)
    block = aa(d_block, 0.0) if not inside else 1.0

    ink = max(chev, block)
    if ink <= 0:
        return col
    glowed = lerp(ink_col, XENON, 0.18 * block)
    return lerp(col, glowed, ink)


def render(size, scale):
    SS = 3
    big = size * SS
    inv = 2.0 / big
    px = [[(0, 0, 0)] * big for _ in range(big)]
    for y in range(big):
        ny = (y + 0.5) * inv - 1.0
        row = px[y]
        for x in range(big):
            nx = (x + 0.5) * inv - 1.0
            row[x] = sample(nx, ny, scale)
    out = bytearray()
    for y in range(size):
        out.append(0)
        for x in range(size):
            r = g = b = 0.0
            for dy in range(SS):
                srow = px[y * SS + dy]
                for dx in range(SS):
                    c = srow[x * SS + dx]
                    r += c[0]; g += c[1]; b += c[2]
            n = SS * SS
            out += struct.pack('BBB', int(r / n + 0.5), int(g / n + 0.5), int(b / n + 0.5))
    return bytes(out)


def png(size, data):
    def chunk(ctype, payload):
        c = ctype + payload
        return struct.pack('>I', len(payload)) + c + struct.pack('>I', zlib.crc32(c) & 0xffffffff)
    ihdr = chunk(b'IHDR', struct.pack('>IIBBBBB', size, size, 8, 2, 0, 0, 0))
    idat = chunk(b'IDAT', zlib.compress(data, 9))
    iend = chunk(b'IEND', b'')
    return b'\x89PNG\r\n\x1a\n' + ihdr + idat + iend


def write(rel, size, scale):
    full = os.path.join(HERE, rel)
    os.makedirs(os.path.dirname(full), exist_ok=True)
    with open(full, 'wb') as f:
        f.write(png(size, render(size, scale)))
    print(f'  {rel:30s} {size}×{size}')


if __name__ == '__main__':
    print('MESIN · rendering Deep-Field terminal icons')
    write('icons/icon-192.png',          192, 0.92)
    write('icons/icon-512.png',          512, 0.92)
    write('icons/icon-maskable-192.png', 192, 0.66)
    write('icons/icon-maskable-512.png', 512, 0.66)
    print('done.')
