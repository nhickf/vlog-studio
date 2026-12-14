#!/usr/bin/env python3
"""My Daily Dose episode builder: episode JSON spec -> 1080x1920 Short (mp4).

  python3 pipeline/make.py check  episodes/<file>.json   # validate the spec (sources, numbers, length)
  python3 pipeline/make.py voice  episodes/<file>.json   # narration with per-word timings + music bed
  python3 pipeline/make.py stills episodes/<file>.json   # contact sheet of key frames -> build/<slug>/sheet.png
  python3 pipeline/make.py render episodes/<file>.json   # scenes -> out/<name>.mp4 (fits the 7 MB upload limit)
  python3 pipeline/make.py finish episodes/<file>.json   # redo audio mix + upload encode only (after render)
  python3 pipeline/make.py all    episodes/<file>.json   # check + voice + stills + render

See SPEC.md for the episode format.
"""
import json, math, os, re, shutil, subprocess, sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont, ImageFilter
sys.path.insert(0, str(Path(__file__).resolve().parent))
import backdrops as BD

ROOT = Path(__file__).resolve().parent.parent
W, H, FPS = 1080, 1920, 30
BRAND = "MY DAILY DOSE"
TAGLINE = "TECH COLLAPSES, EXPLAINED"
VOICE = "am_michael"
UPLOAD_LIMIT = 7_000_000   # the Drive connector carries about 7.5 MB of file per call

def ffmpeg_bin():
    exe = shutil.which("ffmpeg")
    if exe: return exe
    import imageio_ffmpeg  # pip install imageio-ffmpeg: a static ffmpeg build
    return imageio_ffmpeg.get_ffmpeg_exe()
FFMPEG = ffmpeg_bin()

# ---------------------------------------------------------------- fonts / colors
FD = ROOT / "assets" / "fonts"
_fc = {}
def F(w, s):
    k = (w, s)
    if k not in _fc: _fc[k] = ImageFont.truetype(str(FD / f"Inter-{w}.otf"), s)
    return _fc[k]
def MONO(s): return ImageFont.truetype(str(FD / "DejaVuSansMono-Bold.ttf"), s)

BG = (12, 10, 14); WHITE = (244, 242, 245); GRAY = (138, 136, 147); DIM = (60, 57, 66)
RED = (229, 56, 59); GREEN = (90, 200, 140); PANEL = (40, 36, 44); HILITE = (255, 214, 64)
COLORS = {"white": WHITE, "red": RED, "gray": GRAY, "green": GREEN, "dim": DIM}
def col(name, a): return COLORS.get(name, WHITE) + (int(255 * clamp(a)),)
def rgba(c, a): return tuple(c[:3]) + (int(255 * clamp(a)),)

def clamp(x, a=0.0, b=1.0): return max(a, min(b, x))
def eo(x): x = clamp(x); return 1 - (1 - x) ** 3
def eback(x): x = clamp(x); c = 1.9; return 1 + (c + 1) * (x - 1) ** 3 + c * (x - 1) ** 2
def prog(t, start, dur): return clamp((t - start) / max(dur, 1e-6))

# Pillow ignores alpha on text fills; route translucent text through a mask.
_orig_text = ImageDraw.ImageDraw.text
def _alpha_text(self, xy, text, fill=None, font=None, anchor=None, **kw):
    if fill is not None and len(fill) == 4 and fill[3] < 255:
        if fill[3] <= 2: return
        mask = Image.new("L", self._image.size, 0)
        _orig_text(ImageDraw.Draw(mask), xy, text, fill=fill[3], font=font, anchor=anchor, **kw)
        self._image.paste(Image.new("RGB", self._image.size, fill[:3]), (0, 0), mask); return
    _orig_text(self, xy, text, fill=fill, font=font, anchor=anchor, **kw)
ImageDraw.ImageDraw.text = _alpha_text

def ctext(d, y, s, font, fill, x=W // 2, anchor="mm"): d.text((x, y), s, font=font, fill=fill, anchor=anchor)

def wrap(s, font, maxw, d):
    lines, cur = [], ""
    for w in s.split():
        t = (cur + " " + w).strip()
        if d.textlength(t, font=font) <= maxw or not cur: cur = t
        else: lines.append(cur); cur = w
    lines.append(cur); return lines

def make_bg():
    # flat gradient, no grain: grain is what makes a 1080x1920 video too big to upload
    im = Image.new("RGB", (W, H), BG)
    glow = Image.new("L", (W, H), 0); ImageDraw.Draw(glow).ellipse((-300, 300, W + 300, 1500), fill=60)
    glow = glow.filter(ImageFilter.GaussianBlur(260))
    return Image.composite(Image.new("RGB", (W, H), (48, 12, 18)), im, glow)

# ---------------------------------------------------------------- spec helpers
def line_text(line): return line["text"] if isinstance(line, dict) else line
def line_say(line): return (line.get("say") or line["text"]) if isinstance(line, dict) else line
def line_claims(line): return line.get("claims", []) if isinstance(line, dict) else []

NUMBER_RE = re.compile(r"\d|\b(million|billion|trillion|thousand|hundred|percent|dozen|eleven|twelve|thirteen|fourteen|fifteen|"
                       r"sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety)\w*", re.I)

def check_spec(spec):
    """Returns a list of problems; empty means the spec is ready to voice."""
    errs = []
    for key in ("episode", "topic", "title", "description", "tags", "sources", "claims", "scenes"):
        if key not in spec: errs.append(f"missing top-level key: {key}")
    if errs: return errs
    sources, claims = spec["sources"], spec["claims"]
    for sid, src in sources.items():
        for k in ("outlet", "title", "url", "date"):
            if not src.get(k): errs.append(f"source {sid}: missing {k}")
        if not str(src.get("url", "")).startswith("http"): errs.append(f"source {sid}: url must be http(s)")
    if len(sources) < 3: errs.append(f"need at least 3 sources, have {len(sources)}")
    for cid, c in claims.items():
        if not c.get("claim"): errs.append(f"claim {cid}: missing claim text")
        if not c.get("sources"): errs.append(f"claim {cid}: no sources")
        for sid in c.get("sources", []):
            if sid not in sources: errs.append(f"claim {cid}: unknown source {sid}")
    used = set()
    beats = [sc.get("beat") for sc in spec["scenes"]]
    if not spec["scenes"] or beats[0] != "hook": errs.append("first scene must have beat 'hook'")
    words = 0
    for i, sc in enumerate(spec["scenes"]):
        if not sc.get("lines"): errs.append(f"scene {i}: no lines")
        if not sc.get("backdrop"): errs.append(f"scene {i}: no backdrop")
        for j, ln in enumerate(sc.get("lines", [])):
            txt = line_text(ln); words += len(txt.split())
            for cid in line_claims(ln):
                if cid not in claims: errs.append(f"scene {i} line {j}: unknown claim {cid}")
                used.add(cid)
            if NUMBER_RE.search(txt) and not line_claims(ln):
                errs.append(f"scene {i} line {j}: has a number but cites no claim: {txt!r}")
        for k, el in enumerate(sc.get("elements", [])):
            shown = " ".join(str(el.get(f, "")) for f in ("text", "prefix", "suffix", "label", "kicker"))
            if el.get("type") == "counter": shown += " 1"
            if el.get("type") in ("list",): shown += " ".join(it.get("text", "") for it in el.get("items", []))
            for cid in el.get("claims", []):
                if cid not in claims: errs.append(f"scene {i} element {k}: unknown claim {cid}")
                used.add(cid)
            if re.search(r"\d", shown) and not el.get("claims") and el.get("type") != "terminal":
                errs.append(f"scene {i} element {k} ({el.get('type')}): shows a number but cites no claim")
    for cid in claims:
        if cid not in used: errs.append(f"claim {cid} is never used")
    if not 100 <= words <= 165: errs.append(f"script is {words} words; aim for 110-150 (45-60 s)")
    if len(spec["title"]) > 100: errs.append("title over 100 characters")
    if len(spec["description"]) > 4800: errs.append("description too long")
    for sid in sources:
        if sources[sid]["url"] not in spec["description"]: errs.append(f"description does not list source {sid} url")
    return errs

# ---------------------------------------------------------------- voice
def _norm(w): return re.sub(r"[^a-z0-9]", "", w.lower())

def word_times(timings, text, say, offset):
    """Phoneme timings from Kokoro -> one (start, end) per caption word.
    Caption text may differ from what is spoken ("$5.4" vs "five point four"): each caption word
    takes the spoken words up to the next spoken word that matches the following caption word."""
    groups, cur = [], []
    for tm in timings:
        if tm.phoneme == " ":
            if cur: groups.append(cur); cur = []
        elif tm.phoneme.strip() and not re.fullmatch(r"[.,!?;:\"'—…-]+", tm.phoneme):
            cur.append(tm)
    if cur: groups.append(cur)
    spans = [(g[0].start, g[-1].end) for g in groups]
    words, spoken = text.split(), say.split()
    if not spans: return [{"w": w, "start": offset, "end": offset} for w in words]
    pairs = None
    if len(spans) == len(spoken):
        pairs, j = [], 0
        for i, w in enumerate(words):
            if j >= len(spoken): pairs = None; break
            k = j + 1 if i + 1 < len(words) else len(spoken)   # the last caption word takes any trailing spoken words
            if _norm(w) != _norm(spoken[j]):
                nxt = _norm(words[i + 1]) if i + 1 < len(words) else None
                while k < len(spoken) and (nxt is None or _norm(spoken[k]) != nxt): k += 1
                if nxt is None: k = len(spoken)
            pairs.append((spans[j][0], spans[k - 1][1])); j = k
        if pairs is not None and j != len(spoken): pairs = None
    if pairs is None:  # fall back: spread the speech span by letters per caption word
        a, b = spans[0][0], spans[-1][1]; wts = [max(1, len(_norm(w))) for w in words]
        tot = sum(wts); pairs, acc = [], a
        for wt in wts:
            e = acc + (b - a) * wt / tot; pairs.append((acc, e)); acc = e
    return [{"w": w, "start": round(offset + s, 3), "end": round(offset + e, 3)} for w, (s, e) in zip(words, pairs)]

def build_voice(spec, out):
    import numpy as np, soundfile as sf
    from kokoro_onnx import Kokoro
    models = ROOT / "models"
    k = Kokoro(str(models / "kokoro.onnx"), str(models / "voices.bin"))
    if not k.has_timings: sys.exit("models/kokoro.onnx reports no timings: run setup.sh (needs the v1.1 int8 model)")
    sr, GAP, PAD, LEAD = 24000, 0.12, 0.35, 0.3
    audio, timeline, cur = [], [], 0.0
    def sil(sec):
        nonlocal cur; n = int(sec * sr); audio.append(np.zeros(n, dtype=np.float32)); cur += n / sr
    for sc in spec["scenes"]:
        start = cur; sil(LEAD); marks = []
        for line in sc["lines"]:
            s, r, tms = k.create_timed(line_say(line), voice=spec.get("voice", VOICE), speed=spec.get("speed", 1.15), lang="en-us")
            s = s.astype(np.float32)
            rel = cur - start
            marks.append({"text": line_text(line), "start": round(rel, 3), "end": round(rel + len(s) / sr, 3),
                          "words": word_times(tms, line_text(line), line_say(line), rel)})
            audio.append(s); cur += len(s) / sr; sil(GAP)
        sil(PAD)
        timeline.append({"abs_start": start, "phrases": marks})
    timeline.append({"abs_start": cur, "phrases": [], "end": True}); sil(2.6)
    for i, sc in enumerate(timeline):
        nxt = timeline[i + 1]["abs_start"] if i + 1 < len(timeline) else cur
        sc["frames"] = round(nxt * FPS) - round(sc["abs_start"] * FPS)
    voice = np.concatenate(audio)
    sf.write(out / "voice.wav", voice, sr)
    json.dump(timeline, open(out / "timeline.json", "w"), indent=1)
    # music bed: soft drone + pulse, ducked under the voice (generated, so no licensing questions)
    n = len(voice); t = np.arange(n) / sr
    pad = sum(0.5 * np.sin(2 * np.pi * f * t + ph) for f, ph in ((55, 0), (82.4, 1), (110.2, 2), (164.8, .5)))
    pad *= 0.55 + 0.45 * np.sin(2 * np.pi * 0.07 * t)
    pulse = np.zeros(n); L = int(0.25 * sr); env = np.exp(-np.arange(L) / sr * 18) * np.sin(2 * np.pi * 48 * np.arange(L) / sr)
    for kk in np.arange(0, t[-1], 60 / 92):
        i = int(kk * sr); pulse[i:i + L] += env[:n - i]
    m = pad / np.abs(pad).max() * 0.6 + pulse * 0.5
    m *= np.minimum(1, np.minimum(t / 1.0, (t[-1] - t) / 2.0))
    duck = np.convolve((np.abs(voice) > 0.02).astype(float), np.ones(int(0.25 * sr)) / int(0.25 * sr), "same")
    m *= 1 - 0.5 * np.clip(duck * 3, 0, 1)
    sf.write(out / "music.wav", (m * 0.09).astype(np.float32), sr)
    print(f"voice: {cur:.1f}s total, scene frames {[s['frames'] for s in timeline]}")
    if not 44 <= cur <= 64: print(f"WARNING: {cur:.1f}s is outside 45-60 s: trim or extend the script")

# ---------------------------------------------------------------- element drawing
def pstart(sc, i):
    ph = sc["phrases"]
    if not ph: return 0.0
    i = max(0, min(i, len(ph) - 1)); return ph[i]["start"]
def pend(sc, i):
    ph = sc["phrases"]; i = max(0, min(i, len(ph) - 1)); return ph[i]["end"]

def alpha_of(el, sc, t):
    st = pstart(sc, el.get("at", 0)) + el.get("delay", 0)
    a = eo(prog(t, st - 0.05, 0.35))
    if "until" in el:
        a *= 1 - eo(prog(t, pstart(sc, el["until"]) - 0.25, 0.3))
    return a, st

def stamp(img, text, cx, cy, size, a, scale, angle, color=RED):
    f = F("Black", size); tmp = ImageDraw.Draw(Image.new("L", (1, 1)))
    tw = int(tmp.textlength(text, font=f)); th = int(size * 1.15)
    layer = Image.new("RGBA", (tw + 80, th + 60), (0, 0, 0, 0)); d = ImageDraw.Draw(layer)
    d.rounded_rectangle((6, 6, tw + 74, th + 54), radius=14, outline=color + (255,), width=9)
    _orig_text(d, ((tw + 80) // 2, (th + 60) // 2), text, font=f, fill=color + (255,), anchor="mm")
    layer = layer.resize((max(1, int(layer.width * scale)), max(1, int(layer.height * scale))), Image.BICUBIC)
    layer = layer.rotate(angle, expand=True, resample=Image.BICUBIC)
    alpha = layer.split()[3].point(lambda v: int(v * clamp(a)))
    img.paste(layer.convert("RGB"), (int(cx - layer.width / 2), int(cy - layer.height / 2)), alpha)

def icon(d, name, cx, cy, s, c, a, el, t, st):
    C = rgba(c, a)
    if name == "drop":
        r = 60 * s; d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=C)
        d.polygon([(cx - r * .86, cy - r * .5), (cx, cy - r * 2.3), (cx + r * .86, cy - r * .5)], fill=C)
    elif name in ("person", "people"):
        n = 1 if name == "person" else el.get("count", 3); hi = el.get("highlight", -1)
        for i in range(n):
            x = cx + (i - (n - 1) / 2) * 250 * s
            pa = eo(prog(t, st + i * 0.12, 0.35)) * a
            cc = rgba(RED if i == hi and t > st + 0.6 else GRAY, pa)
            d.ellipse((x - 44 * s, cy - 150 * s, x + 44 * s, cy - 62 * s), fill=cc)
            d.pieslice((x - 90 * s, cy - 50 * s, x + 90 * s, cy + 130 * s), 180, 360, fill=cc)
    elif name == "servers":
        for i in range(3):
            y = cy - 220 * s + i * 150 * s
            d.rounded_rectangle((cx - 170 * s, y, cx + 170 * s, y + 120 * s), radius=16, fill=rgba((52, 48, 58), a), outline=rgba(GRAY, a), width=2)
            d.rounded_rectangle((cx - 130 * s, y + 28 * s, cx + 40 * s, y + 62 * s), radius=6, fill=rgba((20, 20, 26), a))
            d.ellipse((cx + 80 * s, y + 30 * s, cx + 120 * s, y + 70 * s), fill=rgba(c, a))
    elif name == "phone":
        d.rounded_rectangle((cx - 130 * s, cy - 250 * s, cx + 130 * s, cy + 250 * s), radius=int(40 * s), fill=rgba((30, 30, 38), a), outline=rgba(GRAY, a), width=5)
        d.rounded_rectangle((cx - 105 * s, cy - 210 * s, cx + 105 * s, cy + 200 * s), radius=int(18 * s), fill=rgba(c, a * 0.85))
        d.rounded_rectangle((cx - 40 * s, cy - 236 * s, cx + 40 * s, cy - 222 * s), radius=6, fill=rgba(GRAY, a))
    elif name == "warning":
        d.polygon([(cx, cy - 150 * s), (cx + 170 * s, cy + 140 * s), (cx - 170 * s, cy + 140 * s)], fill=C)
        ctext(d, cy + 40 * s, "!", F("Black", int(170 * s)), rgba(BG, a), x=cx)
    elif name == "coin":
        r = 120 * s; d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=C)
        d.ellipse((cx - r * .78, cy - r * .78, cx + r * .78, cy + r * .78), outline=rgba(BG, a * .6), width=8)
        ctext(d, cy + 4, el.get("symbol", "$"), F("Black", int(140 * s)), rgba(BG, a), x=cx)
    elif name == "lock":
        d.arc((cx - 80 * s, cy - 200 * s, cx + 80 * s, cy - 20 * s), 180, 360, fill=rgba(GRAY, a), width=int(26 * s))
        d.line((cx - 80 * s, cy - 110 * s, cx - 80 * s, cy - 40 * s), fill=rgba(GRAY, a), width=int(26 * s))
        d.line((cx + 80 * s, cy - 110 * s, cx + 80 * s, cy - 40 * s), fill=rgba(GRAY, a), width=int(26 * s))
        d.rounded_rectangle((cx - 140 * s, cy - 40 * s, cx + 140 * s, cy + 170 * s), radius=24, fill=C)
    elif name == "chip":
        d.rounded_rectangle((cx - 150 * s, cy - 150 * s, cx + 150 * s, cy + 150 * s), radius=20, fill=rgba((52, 48, 58), a), outline=rgba(c, a), width=6)
        for k in range(-2, 3):
            for (x0, y0, x1, y1) in ((cx + k * 50 * s, cy - 150 * s, cx + k * 50 * s, cy - 200 * s), (cx + k * 50 * s, cy + 150 * s, cx + k * 50 * s, cy + 200 * s),
                                     (cx - 150 * s, cy + k * 50 * s, cx - 200 * s, cy + k * 50 * s), (cx + 150 * s, cy + k * 50 * s, cx + 200 * s, cy + k * 50 * s)):
                d.line((x0, y0, x1, y1), fill=rgba(GRAY, a), width=8)
        ctext(d, cy, el.get("label", "CPU"), F("Black", int(54 * s)), rgba(c, a), x=cx)
    elif name == "device":
        w, h = 340 * s, 460 * s
        d.rounded_rectangle((cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), radius=int(36 * s), fill=rgba((232, 230, 236), a), outline=rgba(GRAY, a), width=3)
        d.rounded_rectangle((cx - w / 2 + 34 * s, cy - h / 2 + 40 * s, cx + w / 2 - 34 * s, cy - h / 2 + 210 * s), radius=int(14 * s), fill=rgba((20, 20, 26), a))
        scr = el.get("screen", "READY"); blink = el.get("blink", False) and int(t * 4) % 2 == 1
        if not blink: ctext(d, cy - h / 2 + 125 * s, scr, F("Black", int(50 * s)), rgba(c, a), x=cx)
        ctext(d, cy + 170 * s, el.get("label", ""), F("Black", int(40 * s)), rgba((40, 40, 48), a), x=cx)

def draw_element(img, d, el, sc, t):
    a, st = alpha_of(el, sc, t)
    if a <= 0.005: return
    typ = el["type"]; y = el.get("y", 800); x = el.get("x", W // 2)
    c = COLORS.get(el.get("color", "white"), WHITE)
    if typ == "text":
        f = F(el.get("weight", "Black"), el.get("size", 90))
        lines = wrap(el["text"], f, el.get("maxw", 940), d)
        lh = el.get("size", 90) * 1.12
        for j, ln in enumerate(lines):
            ctext(d, y + (j - (len(lines) - 1) / 2) * lh + 16 * (1 - a), ln, f, rgba(c, a), x=x)
    elif typ == "counter":
        dur = el.get("duration") or max(0.6, (pend(sc, el.get("at", 0)) - st) * 0.8)
        p = eo(prog(t, st, dur)); v = el.get("from", 0) + (el["to"] - el.get("from", 0)) * p
        s = f"{v:,.{el.get('decimals', 0)}f}"
        ctext(d, y, el.get("prefix", "") + s + el.get("suffix", ""), F("Black", el.get("size", 104)), rgba(c, a), x=x)
        if el.get("label"): ctext(d, y + el.get("size", 104) * 0.85, el["label"], F("Bold", 32), rgba(GRAY, a), x=x)
    elif typ == "stamp":
        s = prog(t, st, 0.3)
        if "until" in el: s *= a
        stamp(img, el["text"], x, y, el.get("size", 88), s, 1.6 - 0.6 * eo(s), el.get("angle", -10), c if el.get("color") else RED)
    elif typ == "strike":
        k = eo(prog(t, st, 0.4)); w = el.get("width", 800)
        d.line((x - w / 2, y, x - w / 2 + w * k, y), fill=rgba(RED, a), width=16)
    elif typ == "icon":
        icon(d, el["name"], x, y + 30 * (1 - a), el.get("scale", 1.0), COLORS.get(el.get("color", "red"), RED), a, el, t, st)
    elif typ == "cross":
        k = eo(prog(t, st, 0.3)); r = el.get("size", 120) * k
        d.line((x - r, y - r, x + r, y + r), fill=rgba(RED, a), width=14); d.line((x - r, y + r, x + r, y - r), fill=rgba(RED, a), width=14)
    elif typ == "pills":
        items = el["items"]; R0 = el.get("radius", 300)
        r = eo(prog(t, st + 0.1, 0.6))
        if r > 0 and r < 1: d.ellipse((x - 80 - 260 * r, y - 80 - 260 * r, x + 80 + 260 * r, y + 80 + 260 * r), outline=rgba(RED, 1 - r), width=6)
        for i, name in enumerate(items):
            pa = eback(prog(t, st + 0.2 + i * 0.09, 0.35))
            if pa <= 0: continue
            ang = -math.pi / 2 + i * 2 * math.pi / len(items)
            px, py = x + R0 * pa * math.cos(ang), y + R0 * 1.05 * pa * math.sin(ang)
            f = F("Bold", 26); tw = d.textlength(name, font=f); aa = clamp(pa) * a
            d.rounded_rectangle((px - tw / 2 - 18, py - 26, px + tw / 2 + 18, py + 26), radius=26, fill=rgba(PANEL, aa), outline=rgba(GRAY, aa), width=2)
            ctext(d, py, name, f, rgba(WHITE, aa), x=px)
    elif typ == "chart":
        x0, x1, y0, y1 = 150, 930, el.get("bottom", 1180), el.get("top", 520)
        d.line((x0, y0, x1, y0), fill=rgba(DIM, a), width=3); d.line((x0, y0, x0, y1), fill=rgba(DIM, a), width=3)
        for fx, lab in el.get("xlabels", []): ctext(d, y0 + 44, lab, F("Bold", 28), rgba(GRAY, a), x=x0 + (x1 - x0) * fx)
        end = pend(sc, el.get("complete_at", len(sc["phrases"]) - 1))
        p = eo(prog(t, st + 0.2, end - st - 0.2))
        seg = [(x0 + (x1 - x0) * fx, y0 - (y0 - y1) * fy) for fx, fy in el["points"]]
        lim = seg[0][0] + (seg[-1][0] - seg[0][0]) * p; drawn = [seg[0]]
        for (ax, ay), (bx, by) in zip(seg, seg[1:]):
            if bx <= lim: drawn.append((bx, by))
            else:
                if ax < lim: drawn.append((lim, ay + (by - ay) * (lim - ax) / (bx - ax)))
                break
        if len(drawn) > 1:
            rising = seg[-1][1] < seg[0][1]
            d.polygon(drawn + [(drawn[-1][0], y0), (drawn[0][0], y0)], fill=rgba((46, 16, 22), a))
            d.line(drawn, fill=rgba(RED, a), width=8, joint="curve")
            hx, hy = drawn[-1]; d.ellipse((hx - 14, hy - 14, hx + 14, hy + 14), fill=rgba(WHITE, a))
        for co in el.get("callouts", []):
            b = eback(prog(t, pstart(sc, co.get("at", 0)) + co.get("delay", 0), 0.4)) * a
            if b <= 0: continue
            bx, by = x0 + (x1 - x0) * co.get("x", 0.6), y0 - (y0 - y1) * co.get("y", 0.5)
            f = F("Bold", 30); tw = d.textlength(co["text"], font=f)
            d.rounded_rectangle((bx - tw / 2 - 22, by - 30, bx + tw / 2 + 22, by + 30), radius=12, fill=rgba(PANEL, clamp(b)), outline=rgba(GRAY, clamp(b)), width=2)
            ctext(d, by, co["text"], f, rgba(WHITE, clamp(b)), x=bx)
    elif typ == "card":
        p = eo(prog(t, st, 0.5)) ; top = y + 900 * (1 - p)
        if "until" in el: p *= a
        d.rounded_rectangle((150, top, W - 150, top + 820), radius=10, fill=rgba((236, 230, 218), p))
        ctext(d, top + 70, el.get("kicker", ""), F("Bold", 30), rgba((90, 84, 76), p))
        d.line((190, top + 110, W - 190, top + 110), fill=rgba((40, 36, 32), p), width=3)
        for j, hl in enumerate(el.get("headline", [])): ctext(d, top + 200 + j * 90, hl, F("Black", 74), rgba((20, 18, 16), p))
        n = len(el.get("headline", []))
        for i in range(8):
            yy = top + 220 + n * 90 + i * 46
            if yy + 18 > top + 790: break
            d.rounded_rectangle((200, yy, W - 200 - (120 if i % 3 == 2 else 0), yy + 18), radius=9, fill=rgba((196, 188, 176), p))
    elif typ == "terminal":
        x0, y0, x1, y1 = 90, el.get("top", 420), W - 90, el.get("bottom", 1180)
        d.rounded_rectangle((x0, y0, x1, y1), radius=22, fill=rgba((22, 22, 28), a), outline=rgba(DIM, a), width=2)
        for i, cc in enumerate(((237, 106, 94), (245, 191, 79), (98, 197, 84))):
            d.ellipse((x0 + 34 + i * 40, y0 + 30, x0 + 58 + i * 40, y0 + 54), fill=rgba(cc, a))
        ctext(d, y0 + 42, el.get("filename", "Lesson.kt"), F("Medium", 26), rgba(GRAY, a))
        f = MONO(40); yy = y0 + 130; cur = None
        for pi, line in el["lines"]:
            ps = pstart(sc, pi); dur = max(0.3, (pend(sc, pi) - ps) * 0.8)
            n = int(len(line) * prog(t, ps, dur))
            if n <= 0: continue
            s = line[:n]; cc = (120, 118, 130) if line.strip().startswith(("//", "#")) else WHITE
            if any(h in line for h in el.get("highlight", [])): cc = RED
            d.text((x0 + 50, yy), s, font=f, fill=rgba(cc, a), anchor="lm")
            cur = (x0 + 50 + d.textlength(s, font=f), yy); yy += 68
        if cur and int(t * 2) % 2 == 0: d.rectangle((cur[0] + 6, cur[1] - 24, cur[0] + 30, cur[1] + 24), fill=rgba(RED, a))
    elif typ == "list":
        for i, it in enumerate(el["items"]):
            b = eo(prog(t, pstart(sc, it.get("at", 0)) + it.get("delay", 0), 0.35)) * a
            if b <= 0: continue
            yy = y + i * el.get("gap", 110)
            d.ellipse((140, yy - 14, 168, yy + 14), fill=rgba(RED, b))
            d.text((200 + 20 * (1 - b), yy), it["text"], font=F("Bold", el.get("size", 48)), fill=rgba(WHITE, b), anchor="lm")

# ---------------------------------------------------------------- frame composition
def run(args): subprocess.run([FFMPEG, "-y", "-loglevel", "error", *args], check=True)

def encode_for_upload(src, dst, duration, limit=UPLOAD_LIMIT):
    """Two-pass H.264 sized to fit the upload limit (Drive connector), 1080x1920 kept."""
    vb = int((limit * 0.93 * 8 / duration - 128_000) / 1000)
    log = str(dst.parent / "x264pass")
    common = ["-c:v", "libx264", "-preset", "slow", "-tune", "animation", "-b:v", f"{vb}k", "-maxrate", f"{int(vb * 1.6)}k",
              "-bufsize", f"{vb * 3}k", "-pix_fmt", "yuv420p", "-passlogfile", log]
    run(["-i", str(src), *common, "-pass", "1", "-an", "-f", "mp4", os.devnull])
    run(["-i", str(src), *common, "-pass", "2", "-c:a", "copy", "-movflags", "+faststart", str(dst)])
    for f in dst.parent.glob("x264pass*"): f.unlink()
    size = dst.stat().st_size
    if size > limit: sys.exit(f"{dst.name} is {size/1e6:.2f} MB, over the {limit/1e6:.1f} MB upload limit")
    return vb

def measure_loudness(path):
    out = subprocess.run([FFMPEG, "-hide_banner", "-nostdin", "-i", str(path), "-af", "ebur128=peak=true", "-f", "null", "-"],
                         capture_output=True, text=True).stderr
    lufs = float(re.findall(r"I:\s+(-?[\d.]+) LUFS", out)[-1]); peak = float(re.findall(r"Peak:\s+(-?[\d.inf]+) dBFS", out)[-1])
    return lufs, peak

def caption_chunks(words, maxw=760, maxn=4, d=None, font=None):
    chunks, cur = [], []
    for w in words:
        trial = " ".join(x["w"] for x in cur + [w])
        if cur and (len(cur) >= maxn or d.textlength(trial, font=font) > maxw): chunks.append(cur); cur = []
        cur.append(w)
    if cur: chunks.append(cur)
    return chunks

class Ep:
    def __init__(self, spec_path):
        self.spec_path = Path(spec_path); self.spec = json.load(open(spec_path))
        self.slug = self.spec_path.stem
        self.out = ROOT / "build" / self.slug; self.out.mkdir(parents=True, exist_ok=True)
    def load_timeline(self):
        self.tl = json.load(open(self.out / "timeline.json"))
        self.total = sum(s["frames"] for s in self.tl) / FPS
        self.bg = make_bg()

    def chrome(self, d, i, sc, t):
        d.ellipse((72, 132, 96, 156), fill=RED)
        d.text((112, 144), BRAND, font=F("Black", 34), fill=WHITE, anchor="lm")
        d.text((W - 72, 144), f"EP.{self.spec['episode']:02d}  {self.spec['topic'].upper()}", font=F("Bold", 28), fill=GRAY, anchor="rm")
        p = (sc["abs_start"] + t) / self.total
        d.rounded_rectangle((72, 196, W - 72, 202), radius=3, fill=DIM)
        d.rounded_rectangle((72, 196, 72 + int((W - 144) * p), 202), radius=3, fill=RED)
        if i < len(self.spec["scenes"]):
            ch = self.spec["scenes"][i].get("chapter", "")
            if ch:
                n = sum(1 for s in self.spec["scenes"][:i + 1] if s.get("chapter"))
                a = eo(prog(t, 0.05, 0.4))
                d.text((72, 290 - 14 * (1 - a)), f"{n:02d}  {ch.upper()}", font=F("Bold", 32), fill=rgba(RED, a), anchor="lm")

    def captions(self, d, sc, t):
        """Word-timed captions: 1-4 words at a time, the word being spoken in yellow."""
        f = F("Black", 80); ph = sc["phrases"]
        for i, p in enumerate(ph):
            chunks = caption_chunks(p["words"], d=d, font=f)
            nxt_phrase = ph[i + 1]["start"] if i + 1 < len(ph) else p["end"] + 0.45
            for c, ch in enumerate(chunks):
                st = ch[0]["start"] - 0.05
                en = chunks[c + 1][0]["start"] - 0.05 if c + 1 < len(chunks) else min(nxt_phrase - 0.05, ch[-1]["end"] + 0.45)
                if not (st <= t < en): continue
                a = eo(prog(t, st, 0.12)); y = 1440 + 14 * (1 - a)
                widths = [d.textlength(w["w"], font=f) for w in ch]; sp = d.textlength(" ", font=f)
                tw = sum(widths) + sp * (len(ch) - 1); x = W / 2 - tw / 2
                d.rounded_rectangle((x - 30, y - 56, x + tw + 30, y + 52), radius=18, fill=(0, 0, 0, int(150 * a)))
                for w, wd in zip(ch, widths):
                    active = w["start"] - 0.03 <= t < max(w["end"], w["start"] + 0.12) or (w is ch[-1] and t >= w["start"])
                    said = t >= w["start"] - 0.03
                    colr = HILITE if active else WHITE
                    d.text((x, y), w["w"], font=f, fill=rgba(colr, a * (1.0 if said else 0.5)), anchor="lm")
                    x += wd + sp

    def end_card(self, d, t):
        a = eo(prog(t, 0.05, 0.5))
        d.ellipse((W / 2 - 30, 610, W / 2 + 30, 670), fill=rgba(RED, a))
        ctext(d, 780, BRAND, F("Black", 112), rgba(WHITE, a))
        ctext(d, 880, TAGLINE, F("Bold", 36), rgba(GRAY, a))
        nx = self.spec.get("next")
        b = eo(prog(t, 0.5, 0.5))
        if nx:
            ctext(d, 1180, nx.get("title", ""), F("Black", 64), rgba(RED, b))
            ctext(d, 1260, nx.get("subtitle", ""), F("Medium", 40), rgba(WHITE, b))
        else:
            ctext(d, 1200, "FOLLOW FOR THE NEXT ONE", F("Black", 56), rgba(RED, b))

    _edge = None
    def edge_mask(self):
        if Ep._edge is None:
            m = Image.new("L", (W, BD.BH), 255); md = ImageDraw.Draw(m)
            for k in range(160):
                v = int(255 * k / 160); md.line((0, k, W, k), fill=v); md.line((0, BD.BH - 1 - k, W, BD.BH - 1 - k), fill=v)
            Ep._edge = m
        return Ep._edge

    def backdrop(self, img, i, sc, t):
        bds = self.spec["scenes"][i].get("backdrop")
        if not bds: return
        if isinstance(bds, str): bds = [{"name": bds}]
        dur = sc["frames"] / FPS
        for b in bds:
            st = pstart(sc, b["at"]) - 0.3 if b.get("at") else 0.0
            a = eo(prog(t, st, 0.5)) if b.get("at") else 1.0
            if "until" in b: a *= 1 - eo(prog(t, pstart(sc, b["until"]) - 0.3, 0.4))
            if a <= 0.01: continue
            layer = BD.render_layer(b["name"], max(0.0, t - st), dur).convert("RGB")
            mask = self.edge_mask().point(lambda v, k=a * b.get("opacity", self.spec.get("backdrop_opacity", 0.5)): int(v * k))
            img.paste(layer, (0, BD.BY), mask)

    def frame(self, i, t):
        sc = self.tl[i]; img = self.bg.copy()
        if not sc.get("end"): self.backdrop(img, i, sc, t)
        d = ImageDraw.Draw(img, "RGBA")
        if sc.get("end"): self.end_card(d, t)
        else:
            for el in self.spec["scenes"][i].get("elements", []): draw_element(img, d, el, sc, t)
        self.chrome(d, i, sc, t); self.captions(d, sc, t)
        if i > 0 and t < 0.15: img = Image.blend(Image.new("RGB", (W, H)), img, clamp(t / 0.15))
        return img

    def stills(self):
        """One frame just before each phrase ends (busiest moment) -> contact sheet."""
        shots = []
        for i, sc in enumerate(self.tl):
            ts = [max(p["start"] + 0.2, p["end"] - 0.3) for p in sc["phrases"]] or [1.5]
            for t in ts: shots.append((i, min(t, sc["frames"] / FPS - 0.05)))
        cols = 5; tw, th = 324, 576; rows = math.ceil(len(shots) / cols)
        sheet = Image.new("RGB", (cols * tw, rows * th), (0, 0, 0))
        for k, (i, t) in enumerate(shots):
            sheet.paste(self.frame(i, t).resize((tw, th)), ((k % cols) * tw, (k // cols) * th))
        sheet.save(self.out / "sheet.png"); print("sheet:", self.out / "sheet.png", f"({len(shots)} frames)")

    def render(self):
        sd = self.out / "scenes"; sd.mkdir(exist_ok=True); files = []
        for i, sc in enumerate(self.tl):
            out = sd / f"{i:02d}.mp4"; tmp = sd / f"{i:02d}.tmp.mp4"
            p = subprocess.Popen([FFMPEG, "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS), "-i", "-",
                                  "-c:v", "libx264", "-preset", "veryfast", "-crf", "14", "-pix_fmt", "yuv420p", "-r", str(FPS), str(tmp)], stdin=subprocess.PIPE)
            for fi in range(sc["frames"]): p.stdin.write(self.frame(i, fi / FPS).tobytes())
            p.stdin.close()
            if p.wait() != 0: sys.exit(f"ffmpeg failed on scene {i}")
            os.replace(tmp, out); files.append(out)
            print(f"scene {i + 1}/{len(self.tl)} rendered", flush=True)
        (sd / "list.txt").write_text("".join(f"file '{f.name}'\n" for f in files))
        run(["-f", "concat", "-safe", "0", "-i", str(sd / "list.txt"), "-c", "copy", str(self.out / "video.mp4")])
        self.finish()

    def finish(self):
        """Mix voice + music, two-pass loudnorm to -14 LUFS / -1.5 dBTP, then size the video for upload."""
        mix = self.out / "mix.wav"
        run(["-i", str(self.out / "voice.wav"), "-i", str(self.out / "music.wav"), "-filter_complex",
             "[0:a][1:a]amix=inputs=2:normalize=0,highpass=f=70,aresample=48000", str(mix)])
        audio = self.out / "audio.m4a"; gain = 0.0
        for _ in range(6):  # measured gain + peak limiter, re-measured on the encoded AAC until -14 +/- 0.5 LUFS
            run(["-i", str(mix), "-af", f"volume={gain:.2f}dB,alimiter=limit=0.79:attack=2:release=50:level=false,aresample=48000",
                 "-c:a", "aac", "-b:a", "128k", str(audio)])
            lufs, peak = measure_loudness(audio)
            if abs(lufs + 14) <= 0.5: break
            gain += -14 - lufs
        print(f"audio: {lufs:.1f} LUFS, true peak {peak:.1f} dBFS")
        if peak > -1.0: sys.exit(f"true peak {peak:.1f} dBFS is above -1 dBFS")
        master = self.out / "master.mp4"
        run(["-i", str(self.out / "video.mp4"), "-i", str(audio), "-map", "0:v", "-map", "1:a", "-c", "copy", "-shortest", str(master)])
        final = ROOT / "out" / f"My Daily Dose EP{self.spec['episode']:02d} {self.spec['topic']}.mp4"
        final.parent.mkdir(exist_ok=True)
        vb = encode_for_upload(master, final, self.total)
        print(f"final: {final}  {final.stat().st_size / 1e6:.2f} MB  {self.total:.1f} s  video {vb} kb/s")

if __name__ == "__main__":
    if len(sys.argv) != 3 or sys.argv[1] not in ("check", "voice", "stills", "render", "finish", "all"): sys.exit(__doc__)
    cmd, path = sys.argv[1], sys.argv[2]
    ep = Ep(path)
    if cmd in ("check", "all", "voice"):
        errs = check_spec(ep.spec)
        for e in errs: print("SPEC:", e)
        if errs: sys.exit(f"{len(errs)} spec problem(s): fix them before voicing")
        print("spec ok")
    if cmd in ("voice", "all"): build_voice(ep.spec, ep.out)
    if cmd in ("stills", "render", "finish", "all"): ep.load_timeline()
    if cmd == "finish": ep.finish()   # redo mix + encode after a render, without redrawing frames
    if cmd in ("stills", "all"): ep.stills()
    if cmd in ("render", "all"): ep.render()
