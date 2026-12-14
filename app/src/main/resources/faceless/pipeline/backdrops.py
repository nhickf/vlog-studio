"""Animated illustrated backdrops, drawn behind a scene's elements.

Each backdrop draws on an RGBA layer of size (W, BH) covering the visual zone (y BY..BY+BH of the frame).
`t` is seconds since the backdrop appeared. Everything is flat vector art in the channel palette;
it is composited at reduced opacity so foreground text stays readable.
"""
import math, random
from PIL import Image, ImageDraw

W, BH, BY = 1080, 1000, 300
RED = (229, 56, 59); WHITE = (244, 242, 245); GRAY = (138, 136, 147)
INK = (26, 23, 30); INK2 = (38, 34, 44); INK3 = (56, 50, 64)
AMBER = (245, 181, 70); GREEN = (90, 200, 140); BLUE = (90, 140, 230)

def R(seed): return random.Random(seed)

def city(d, t):
    d.rectangle((0, 0, W, BH), fill=(18, 14, 26))
    rnd = R(1)
    for i in range(60):  # stars
        x, y = rnd.uniform(0, W), rnd.uniform(0, 380); tw = 0.5 + 0.5 * math.sin(t * 2 + i)
        d.ellipse((x - 2, y - 2, x + 2, y + 2), fill=(200, 200, 220, int(60 + 120 * tw)))
    d.ellipse((780, 90, 900, 210), fill=(230, 220, 200, 200))
    for layer, (base, col, wmin) in enumerate(((560, INK2, 70), (680, INK3, 90))):
        rnd = R(10 + layer); x = -20 - (t * (6 + layer * 10)) % 200
        while x < W + 200:
            bw = rnd.randint(wmin, wmin + 90); bh = rnd.randint(120, 420 - layer * 80)
            top = base - bh + layer * 120
            d.rectangle((x, top, x + bw, BH), fill=col)
            if layer == 1:
                for wy in range(int(top) + 20, BH - 20, 34):
                    for wx in range(int(x) + 12, int(x + bw) - 16, 26):
                        on = (hash((wx // 26, wy // 34, int(t * 0.7 + (wx * 7 + wy) % 13))) % 5) < 2
                        if on: d.rectangle((wx, wy, wx + 12, wy + 16), fill=AMBER + (170,))
            x += bw + rnd.randint(4, 20)

def trading(d, t):
    d.rectangle((0, 0, W, BH), fill=(14, 16, 22))
    for gx in range(0, W, 90): d.line((gx, 0, gx, BH), fill=(40, 44, 56), width=1)
    for gy in range(0, BH, 90): d.line((0, gy, W, gy), fill=(40, 44, 56), width=1)
    rnd = R(5); price = 0.0; cw = 34; shift = (t * 60) % cw; start = int(t * 60 // cw)
    vals = []
    for i in range(start + 40):
        o = price; price += rnd.gauss(0.6, 3.0); vals.append((o, price))
    win = vals[start:start + 34]; lo_v = min(min(v) for v in win) - 2; hi_v = max(max(v) for v in win) + 2
    Y = lambda v: 820 - (v - lo_v) / (hi_v - lo_v) * 640
    for k, (o, c) in enumerate(win):
        x = k * cw - shift + 20; yo, yc = Y(o), Y(c)
        colr = GREEN if c >= o else RED
        d.line((x + 10, min(yo, yc) - rnd.uniform(6, 24), x + 10, max(yo, yc) + rnd.uniform(6, 24)), fill=colr + (200,), width=3)
        d.rectangle((x, min(yo, yc), x + 20, max(yo, yc) + 3), fill=colr + (220,))
    d.rectangle((0, BH - 70, W, BH), fill=(24, 26, 34))
    tick = "  FTT -42.1%   BTC -8.3%   ETH -11.6%   SOL -24.0%   NASDAQ -1.2%   " * 3
    d.text((-(t * 120) % 700, BH - 35), tick, fill=GRAY, anchor="lm")

def servers(d, t):
    d.rectangle((0, 0, W, BH), fill=(12, 14, 20))
    for side in (-1, 1):
        for r in range(6):
            depth = r / 6; x0 = W / 2 + side * (480 - 340 * depth); w = 150 * (1 - depth * 0.7)
            y0, y1 = 120 + 200 * depth, BH - 60 - 260 * depth
            xa, xb = (x0 - w, x0) if side < 0 else (x0, x0 + w)
            d.rectangle((xa, y0, xb, y1), fill=(30 + r * 3, 32 + r * 3, 42 + r * 3), outline=(60, 62, 76))
            rnd = R(r * 7 + side)
            for k in range(int((y1 - y0) / 22)):
                y = y0 + 10 + k * 22
                blink = (math.sin(t * rnd.uniform(3, 9) + rnd.uniform(0, 6)) > 0.3)
                c = (GREEN if rnd.random() > 0.15 else RED) if blink else (40, 44, 50)
                d.rectangle((xa + 8, y, xa + 8 + 6 * (1 - depth * .6), y + 5), fill=c)
    d.polygon([(W / 2 - 160, BH), (W / 2 + 160, BH), (W / 2 + 40, 420), (W / 2 - 40, 420)], fill=(20, 22, 30))

def crowd(d, t):
    d.rectangle((0, 0, W, BH), fill=(20, 14, 20))
    for row in range(4):
        rnd = R(30 + row); y = 430 + row * 150; s = 0.7 + row * 0.25
        c = [(40, 34, 44), (52, 44, 56), (64, 54, 68), (78, 66, 82)][row]
        x = -40 + rnd.uniform(0, 60)
        while x < W + 60:
            bob = math.sin(t * 3 + x * 0.05 + row) * 6 * s
            hx, hy = x, y + bob
            d.ellipse((hx - 30 * s, hy - 70 * s, hx + 30 * s, hy - 10 * s), fill=c)
            d.pieslice((hx - 60 * s, hy, hx + 60 * s, hy + 150 * s), 180, 360, fill=c)
            if rnd.random() < 0.35:  # phone held up, glowing
                px, py = hx + 30 * s, hy - 50 * s - abs(bob)
                d.rectangle((px, py, px + 18 * s, py + 30 * s), fill=(200, 220, 255, 200))
            x += rnd.uniform(70, 110) * s

def courtroom(d, t):
    d.rectangle((0, 0, W, BH), fill=(24, 18, 16))
    d.polygon([(80, 160), (W / 2, 40), (W - 80, 160)], fill=(48, 38, 34))
    for i in range(6):
        x = 130 + i * 165
        d.rectangle((x, 170, x + 60, 760), fill=(58, 46, 40)); d.rectangle((x - 12, 160, x + 72, 185), fill=(70, 56, 48))
    d.rectangle((60, 760, W - 60, BH), fill=(70, 46, 32)); d.rectangle((60, 760, W - 60, 790), fill=(96, 64, 44))
    # gavel: strikes once every 2.4 s
    ph = (t % 2.4) / 2.4; ang = -55 + 55 * min(1, ph / 0.18) if ph < 0.18 else -55 * min(1, (ph - 0.18) / 0.5)
    ang = math.radians(ang); px, py = 700, 700
    hx, hy = px + 220 * math.cos(ang), py + 220 * math.sin(ang)
    d.line((px, py, hx, hy), fill=(150, 104, 70), width=16)
    perp = (math.cos(ang + math.pi / 2), math.sin(ang + math.pi / 2))
    d.polygon([(hx + perp[0] * 50, hy + perp[1] * 50), (hx - perp[0] * 50, hy - perp[1] * 50),
               (hx - perp[0] * 50 + 40 * math.cos(ang), hy - perp[1] * 50 + 40 * math.sin(ang)),
               (hx + perp[0] * 50 + 40 * math.cos(ang), hy + perp[1] * 50 + 40 * math.sin(ang))], fill=(170, 120, 80))
    d.rectangle((880, 745, 1000, 762), fill=(120, 84, 58))
    if 0.15 < ph < 0.35:
        k = (ph - 0.15) / 0.2; r = 40 + 120 * k
        d.ellipse((940 - r, 755 - r * 0.3, 940 + r, 755 + r * 0.3), outline=WHITE + (int(160 * (1 - k)),), width=4)

def fire(d, t):
    d.rectangle((0, 0, W, BH), fill=(20, 10, 10))
    for layer, (c, hgt) in enumerate((((120, 20, 20), 420), ((200, 60, 30), 300), ((245, 150, 50), 180))):
        pts = [(0, BH)]
        for x in range(0, W + 40, 40):
            y = BH - hgt - 60 * math.sin(x * 0.02 + t * (3 + layer)) - 40 * math.sin(x * 0.05 - t * 5)
            pts.append((x, y))
        pts.append((W, BH)); d.polygon(pts, fill=c + (230,))
    rnd = R(9)
    for i in range(40):
        x0 = rnd.uniform(0, W); sp = rnd.uniform(60, 160); y = BH - ((t * sp + rnd.uniform(0, BH)) % BH)
        x = x0 + 20 * math.sin(t * 2 + i); a = int(255 * (y / BH))
        d.ellipse((x - 4, y - 4, x + 4, y + 4), fill=(255, 180, 80, a))

def money(d, t):
    d.rectangle((0, 0, W, BH), fill=(14, 18, 14))
    rnd = R(4)
    for i in range(36):
        x0 = rnd.uniform(-40, W); sp = rnd.uniform(80, 200); ph = rnd.uniform(0, BH + 200)
        y = (t * sp + ph) % (BH + 200) - 100; x = x0 + 40 * math.sin(t * 1.5 + i)
        ang = math.sin(t * 2 + i) * 0.6; w2, h2 = 70, 34
        ca, sa = math.cos(ang), math.sin(ang)
        pts = [(x + dx * ca - dy * sa, y + dx * sa + dy * ca) for dx, dy in ((-w2, -h2), (w2, -h2), (w2, h2), (-w2, h2))]
        d.polygon(pts, fill=(70, 130, 80, 200), outline=(120, 190, 130, 220))
        d.ellipse((x - 14, y - 14, x + 14, y + 14), outline=(140, 210, 150, 200), width=3)

def lab(d, t):
    d.rectangle((0, 0, W, BH), fill=(14, 20, 26))
    for sy in (260, 560):
        d.rectangle((40, sy, W - 40, sy + 16), fill=(60, 70, 80))
        rnd = R(sy)
        for k in range(9):
            x = 90 + k * 110; h = rnd.randint(90, 180); c = rnd.choice([(229, 56, 59), (90, 200, 140), (90, 140, 230), (245, 181, 70)])
            if rnd.random() < 0.5:
                d.rectangle((x, sy - h, x + 40, sy), outline=(160, 180, 190), width=3)
                lvl = h * (0.4 + 0.15 * math.sin(t + k)); d.rectangle((x + 3, sy - lvl, x + 37, sy - 3), fill=c + (160,))
            else:
                d.polygon([(x, sy), (x + 70, sy), (x + 45, sy - h + 40), (x + 25, sy - h + 40)], outline=(160, 180, 190), fill=c + (120,))
                d.rectangle((x + 25, sy - h, x + 45, sy - h + 40), outline=(160, 180, 190), width=3)
            for b in range(3):
                by = sy - ((t * 50 + b * 40 + k * 13) % h)
                d.ellipse((x + 15 + b * 6, by, x + 23 + b * 6, by + 8), fill=WHITE + (90,))
    d.rectangle((0, 820, W, BH), fill=(30, 36, 44))

def code(d, t):
    d.rectangle((0, 0, W, BH), fill=(10, 12, 16))
    rnd = R(2); toks = ["val", "if", "return", "{", "}", "account", "balance", "limit", "user", "fun", "null", "=", "->", "//", "0x7f", "await"]
    lines = [[rnd.choice(toks) for _ in range(rnd.randint(2, 7))] for _ in range(80)]
    off = (t * 40) % 34; first = int(t * 40 // 34)
    for i in range(32):
        ln = lines[(first + i) % len(lines)]; y = i * 34 - off; x = 40 + (hash(i + first) % 4) * 40
        for tk in ln:
            c = RED if tk in ("null", "limit") else (90, 140, 230) if tk in ("val", "fun", "if", "return") else (110, 106, 120)
            d.text((x, y), tk, fill=c + (150,)); x += 14 * len(tk) + 18

def newsroom(d, t):
    d.rectangle((0, 0, W, BH), fill=(22, 20, 18))
    rnd = R(8)
    for i in range(10):
        x = rnd.uniform(-60, W - 200); y = rnd.uniform(0, BH - 200) + 30 * math.sin(t * 0.6 + i)
        ang = rnd.uniform(-15, 15) + 3 * math.sin(t + i)
        pg = Image.new("RGBA", (300, 380), (0, 0, 0, 0)); pd = ImageDraw.Draw(pg)
        pd.rectangle((0, 0, 300, 380), fill=(200, 194, 182, 120))
        pd.rectangle((20, 20, 280, 60), fill=(60, 56, 50, 150))
        for k in range(9): pd.rectangle((20, 80 + k * 30, 280 - (60 if k % 3 == 2 else 0), 92 + k * 30), fill=(120, 114, 104, 120))
        pg = pg.rotate(ang, expand=True)
        d._image.paste(pg, (int(x), int(y)), pg)

BACKDROPS = {f.__name__: f for f in (city, trading, servers, crowd, courtroom, fire, money, lab, code, newsroom)}

def render_layer(name, t, dur):
    """Return the RGBA backdrop layer with a slow push-in over the scene."""
    layer = Image.new("RGBA", (W, BH), (0, 0, 0, 255)); d = ImageDraw.Draw(layer, "RGBA")
    BACKDROPS[name](d, t)
    z = 1.0 + 0.06 * min(1.0, t / max(dur, 1.0))
    if z > 1.001:
        nw, nh = int(W * z), int(BH * z)
        layer = layer.resize((nw, nh), Image.BILINEAR).crop(((nw - W) // 2, (nh - BH) // 2, (nw - W) // 2 + W, (nh - BH) // 2 + BH))
    return layer
