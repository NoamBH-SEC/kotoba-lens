#!/usr/bin/env python3
"""
Kotoba Lens app logo, rebuilt as vector geometry from the approved mock-up (no generated pixels).

Everything is placed on the mock-up's own 1010 x 1010 pixel grid, so every coordinate below can be
checked against it directly; the SVG is then written at 1024 x 1024.

  tile          rounded square, corner radius 265 (~26 %), rim light strongest top-left and bottom-right
  backdrop      dark navy radial field, a lit ring (circle r 282 about (503, 394)) above the glasses,
                and the lower rim of a lit ellipse (rx 520, ry 250 about (505, 470)) behind the bubble
  lenses        superellipses: exponent 5 on the top half (square shoulders), 2.6 on the bottom half
                (round chin), the bottom tapered 10 % and pulled 14 px toward the nose
  frame         the lens outlines offset by 14 px, joined to a brow drawn as a smooth spline
  camera        rounded body + square face; lens rings at r 39 / 31 / 23 around (226, 282)
  pagoda        two-roof pagoda with a spire, drawn from straight lines and quadratic eaves
  type          KOTOBA in Michroma (thickened to the mock's 16 px stem), LENS in Lexend Exa SemiBold,
                これは 本です in Noto Sans JP Medium, each glyph fitted to the mock-up's measured positions

Fonts (SIL Open Font License) are subset to the letters used and kept in design/logo/fonts.
Needs: fontTools, shapely, rsvg-convert, Pillow.

Run from anywhere:  python3 design/logo/make_logo.py
"""
import math, os, subprocess
from fontTools.ttLib import TTFont
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.pens.boundsPen import BoundsPen
from fontTools.varLib.instancer import instantiateVariableFont
from shapely.geometry import Polygon, box
from shapely.ops import unary_union

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
FONTS = os.path.join(HERE, "fonts")
N = 1010                      # the mock-up's grid
TILE_R = 265
KOTOBA_GROW = 8.5            # extra weight for Michroma, to reach the mock-up's 16 px stems
MID = 512                     # the glasses' axis of symmetry (measured from the two lens rims)


# ------------------------------------------------------------------ helpers
def f(v):
    return f"{v:.1f}".rstrip("0").rstrip(".")

def poly_d(coords):
    pts = list(coords)
    return "M" + " L".join(f"{f(x)},{f(y)}" for x, y in pts) + " Z"

def shape_d(geom):
    """SVG path for a shapely (Multi)Polygon, holes included (use fill-rule evenodd)."""
    geoms = getattr(geom, "geoms", [geom])
    out = []
    for g in geoms:
        out.append(poly_d(g.exterior.coords))
        out += [poly_d(i.coords) for i in g.interiors]
    return " ".join(out)

def catmull(points, closed=False, samples=12):
    """Smooth curve through the given points (Catmull-Rom), returned as a point list."""
    p = list(points)
    if closed:
        p = [p[-1]] + p + [p[0], p[1]]
    else:
        p = [p[0]] + p + [p[-1]]
    out = []
    for i in range(1, len(p) - 2):
        p0, p1, p2, p3 = p[i - 1], p[i], p[i + 1], p[i + 2]
        for s in range(samples):
            t = s / samples
            t2, t3 = t * t, t * t * t
            out.append(tuple(0.5 * ((2 * p1[k]) + (-p0[k] + p2[k]) * t + (2 * p0[k] - 5 * p1[k] + 4 * p2[k] - p3[k]) * t2
                                    + (-p0[k] + 3 * p1[k] - 3 * p2[k] + p3[k]) * t3) for k in (0, 1)))
    if not closed:
        out.append(p[-2])
    return out

# ------------------------------------------------------------------ type
_fonts = {}
def font(name, wght=None):
    key = (name, wght)
    if key not in _fonts:
        ft = TTFont(os.path.join(FONTS, name))
        if wght and "fvar" in ft:
            ft = instantiateVariableFont(ft, {"wght": wght})
        _fonts[key] = ft
    return _fonts[key]

def fitted_word(fontname, text, lefts, top, base, wght=None, grow=0.0, widths=None):
    """Each glyph scaled to the measured cap height and placed at its measured left ink edge.
    `grow` is the stroke used to thicken the letters, so the outline is fitted inside by grow/2.
    `widths` (optional) sets a horizontal scale from the measured ink widths."""
    ft = font(fontname, wght)
    gs = ft.getGlyphSet(); cmap = ft.getBestCmap()
    glyphs = [gs[cmap[ord(ch)]] for ch in text]
    bounds = []
    for g in glyphs:
        bp = BoundsPen(gs); g.draw(bp); bounds.append(bp.bounds)
    cap = ft["OS/2"].sCapHeight
    k = ((base - top) - grow) / cap
    sx = 1.0
    if widths:
        sx = sum(w - grow for w in widths) / sum((b[2] - b[0]) * k for b in bounds)
    out = []
    for g, b, x in zip(glyphs, bounds, lefts):
        pen = SVGPathPen(gs)
        g.draw(TransformPen(pen, (k * sx, 0, 0, -k, x + grow / 2 - b[0] * k * sx, base - grow / 2)))
        out.append(pen.getCommands())
    return " ".join(out)

def fitted_jp(text, boxes, top, base, wght=650):
    """Japanese: each character's ink box fitted to the measured box (uniform scale, centred)."""
    ft = font("NotoSansJP-bubble.ttf", wght)
    gs = ft.getGlyphSet(); cmap = ft.getBestCmap()
    out = []
    chars = [c for c in text if c != " "]
    # one scale for the line, from the tallest measured character (本)
    inks = []
    for ch in chars:
        bp = BoundsPen(gs); gs[cmap[ord(ch)]].draw(bp); inks.append(bp.bounds)
    k = (base - top) / max(b[3] - b[1] for b in inks)
    for ch, b, (x0, x1) in zip(chars, inks, boxes):
        cx_ink = (b[0] + b[2]) / 2
        cy_ink = (b[1] + b[3]) / 2
        pen = SVGPathPen(gs)
        g = gs[cmap[ord(ch)]]
        g.draw(TransformPen(pen, (k, 0, 0, -k, (x0 + x1) / 2 - cx_ink * k, (top + base) / 2 + cy_ink * k)))
        out.append(pen.getCommands())
    return " ".join(out)


# ------------------------------------------------------------------ geometry
def tile_d(inset=0.0):
    i = inset; r = TILE_R - inset; w = N - 2 * inset
    return (f"M{f(i + r)},{f(i)} H{f(i + w - r)} A{f(r)},{f(r)} 0 0 1 {f(i + w)},{f(i + r)} V{f(i + w - r)} "
            f"A{f(r)},{f(r)} 0 0 1 {f(i + w - r)},{f(i + w)} H{f(i + r)} A{f(r)},{f(r)} 0 0 1 {f(i)},{f(i + w - r)} "
            f"V{f(i + r)} A{f(r)},{f(r)} 0 0 1 {f(i + r)},{f(i)} Z")

# Left lens: its inner rim traced on the mock-up (clockwise from the top-left), joined by a closed
# Catmull-Rom spline; the right lens is its mirror image about x = MID.
LENS_PTS = [(162, 266), (300, 265), (418, 267), (438, 278), (446, 302), (448, 340), (443, 366), (431, 402),
            (410, 437), (384, 462), (350, 479), (300, 487), (250, 484), (206, 468), (178, 449), (163, 424),
            (155, 398), (150, 354), (148, 300), (151, 274)]

def mirror(pts):
    return [(2 * MID - x, y) for x, y in pts]

LENS_L = Polygon(catmull(LENS_PTS, closed=True, samples=10)).buffer(0)
LENS_R = Polygon(mirror(catmull(LENS_PTS, closed=True, samples=10))).buffer(0)

# Top edge of the frame (the lit brow line), left temple tip to right hinge.
BROW_TOP = catmull([(56, 296), (62, 276), (84, 263), (130, 250), (200, 244), (300, 241), (380, 248), (440, 262), (470, 272),
                    (MID, 274), (554, 272), (584, 262), (644, 248), (724, 241), (824, 244), (896, 254), (934, 266),
                    (950, 284)], samples=14)

# The nose arch under the bridge (an inverted U) and the far temple's curl behind the right hinge.
ARCH = catmull([(470, 420), (472, 360), (478, 330), (493, 316), (MID, 313), (531, 316), (546, 330), (552, 360),
                (554, 420)], samples=10)
CURL_R = catmull([(953, 300), (951, 316), (932, 330), (916, 344), (903, 366), (890, 400), (880, 425)], samples=10)
TEMPLE_L_LOW = catmull([(56, 300), (60, 318), (70, 327), (92, 330), (128, 332), (150, 338)], samples=10)

def frame_geometry():
    rimL = LENS_L.buffer(19, join_style=1)
    rimR = LENS_R.buffer(19, join_style=1)
    brow = Polygon(BROW_TOP + [(953, 300), (950, 318), (880, 318), (140, 318)]).buffer(0)
    bridge = box(440, 262, 584, 360).difference(Polygon(ARCH))
    hingeR = Polygon([(880, 260)] + catmull([(940, 270), (950, 284), (953, 300)], samples=6) + CURL_R[:6]
                     + [(880, 340)]).buffer(0)
    temple = Polygon(BROW_TOP[:30] + [(150, 300), (150, 338)] + TEMPLE_L_LOW[::-1]).buffer(0)
    outer = unary_union([g.buffer(0) for g in (rimL, rimR, brow, bridge, hingeR, temple)])
    if outer.geom_type != "Polygon":
        outer = max(outer.geoms, key=lambda g: g.area)
    return outer, outer.difference(LENS_L).difference(LENS_R)


def pagoda():
    """A two-roof pagoda (measured on the mock-up): spire with rings, upswept hipped roofs, a balcony
    storey and a hall, centred on x = 732."""
    cx = 732
    parts = []
    parts.append(f"M{cx},262 L{cx + 2.2},300 L{cx + 3.4},320 L{cx - 3.4},320 L{cx - 2.2},300 Z")       # spire
    for y, w in ((282, 4.5), (292, 5.5), (302, 6.5), (311, 7.5)):                                       # rings
        parts.append(f"M{cx - w},{y} h{2 * w} v3.2 h{-2 * w} Z")
    def roof(top, ridge, half, tip_y, under_y, thick):
        # concave hipped roof: ridge at `top`, eaves swept up to the tips, a curved underside
        return (f"M{cx - ridge},{top} L{cx + ridge},{top} "
                f"C{cx + ridge + half * 0.25},{top + (tip_y - top) * 0.9} {cx + half * 0.7},{tip_y + 6} {cx + half},{tip_y} "
                f"L{cx + half - 4},{tip_y + thick} "
                f"C{cx + half * 0.65},{under_y + 2} {cx + half * 0.3},{under_y} {cx},{under_y} "
                f"C{cx - half * 0.3},{under_y} {cx - half * 0.65},{under_y + 2} {cx - half + 4},{tip_y + thick} "
                f"L{cx - half},{tip_y} "
                f"C{cx - half * 0.7},{tip_y + 6} {cx - ridge - half * 0.25},{top + (tip_y - top) * 0.9} {cx - ridge},{top} Z")
    parts.append(roof(318, 6, 93, 350, 366, 7))
    parts.append(f"M{cx - 42},362 h84 v30 h-84 Z")                       # upper storey
    parts.append(f"M{cx - 56},386 h112 v6 h-112 Z")                       # balcony rail
    parts.append(roof(390, 34, 100, 412, 425, 7))
    parts.append(f"M{cx - 66},422 h132 v76 h-132 Z")                      # hall
    return " ".join(parts), cx

def pagoda_light(cx):
    """Lit openings and posts, drawn lighter over the silhouette."""
    w = [f"M{cx + i * 17 - 3},{366} h6 v18 h-6 Z" for i in range(-2, 3)]
    w += [f"M{cx - 54 + i * 14},{393.5} h2 v6 h-2 Z" for i in range(9)]
    w += [f"M{cx + i * 19 - 5},{436} h10 v26 h-10 Z" for i in range(-3, 4)]
    return " ".join(w)

def foliage(pads, seed, r=(2.5, 6.5), per=30):
    """Leaf clusters: for each pad (cx, cy, rx, ry), small circles scattered inside the ellipse
    (a seeded random generator, so the drawing is the same every run)."""
    import random
    rnd = random.Random(seed)
    out = []
    for cx, cy, rx, ry in pads:
        for _ in range(per):
            t = rnd.uniform(0, 2 * math.pi); u = math.sqrt(rnd.random())
            out.append(f'<circle cx="{f(cx + rx * u * math.cos(t))}" cy="{f(cy + ry * u * math.sin(t))}" '
                       f'r="{f(rnd.uniform(*r))}"/>')
    return "".join(out)

def pine(x0, y0, scale=1.0, flip=1, seed=1):
    """A Japanese pine: a leaning trunk carrying rounded clouds of needles on branches that reach
    toward `flip` (seeded randomness, so the drawing never changes)."""
    import random
    rnd = random.Random(seed)
    pads = []
    y = y0
    for i in range(6):
        length = (34 + 30 * math.sin(math.pi * (i + 1) / 7)) * scale
        tx = x0 - flip * 3 * i * scale
        for j in range(3):
            t = (j + 0.6) / 3
            pads.append((tx + flip * length * t + rnd.uniform(-6, 6) * scale,
                         y + rnd.uniform(-5, 5) * scale - 8 * t * scale,
                         rnd.uniform(11, 17) * scale, rnd.uniform(8, 12) * scale))
        y += rnd.uniform(28, 40) * scale
    return foliage(pads, seed=seed * 13 + 1, r=(1.2 * scale + 0.6, 3.4 * scale + 0.6), per=34)

def scene_svg(cx, pag, lensR_d):
    return f'''
      <rect x="560" y="250" width="340" height="250" fill="url(#sky)"/>
      <rect x="560" y="250" width="340" height="250" fill="url(#skyTop)"/>
      <g fill="#1d4f94" opacity="0.6" filter="url(#b2)">{pine(608, 404, 0.5, 1, 3)}{pine(586, 440, 0.45, 1, 4)}</g>
      <g fill="#164686" filter="url(#b1)">
        <path d="M878,256 Q864,330 872,400 Q878,450 868,500" stroke="#164686" stroke-width="7" fill="none"/>
        {pine(874, 270, 1.0, -1, 7)}{pine(890, 252, 0.75, -1, 8)}
      </g>
      <g filter="url(#b1)">
        <path d="{pag}" fill="url(#pagodaFill)"/>
        <path d="{pagoda_light(cx)}" fill="#2f63a8" opacity="0.35"/>
      </g>
      <rect x="560" y="390" width="340" height="110" fill="url(#mist)" opacity="0.6"/>
      <path d="M560,250 L690,250 L580,420 L560,420 Z" fill="url(#sheen)"/>
      <path d="{lensR_d}" fill="none" stroke="#04183a" stroke-width="56" opacity="0.6" filter="url(#b16)"/>'''


# ------------------------------------------------------------------ backdrop pieces (colours fitted by fit_backdrop.py)
BASE_C = (505, 300)
BASE_STOPS = [0, 120, 240, 360, 480, 600, 720]
#               segments, stroke width, blur, inset from the tile edge
RIM_LAYERS = {"line": (96, 4, 1.2, 1.5), "near": (48, 24, 9, 0), "far": (36, 120, 40, 0)}
BOWL = (12, 40, 25)        # lower half of the ellipse (505, 470) rx 520 ry 250
RING = (12, 22, 12)        # upper half of the circle (503, 394) r 282

def rim_points(n=720, inset=0.0):
    """The tile outline, clockwise from the top-left end of the top edge."""
    r = TILE_R - inset; a, b = inset, N - inset
    straight = (b - a) - 2 * r
    arc = math.pi * r / 2
    pieces = [("l", (a + r, a), (b - r, a)), ("a", (b - r, a + r), -90), ("l", (b, a + r), (b, b - r)),
              ("a", (b - r, b - r), 0), ("l", (b - r, b), (a + r, b)), ("a", (a + r, b - r), 90),
              ("l", (a, b - r), (a, a + r)), ("a", (a + r, a + r), 180)]
    total = 4 * (straight + arc)
    pts = []
    for i in range(n):
        s = total * i / n
        for kind, p0, p1 in pieces:
            length = straight if kind == "l" else arc
            if s <= length:
                if kind == "l":
                    t = s / length if length else 0
                    pts.append((p0[0] + (p1[0] - p0[0]) * t, p0[1] + (p1[1] - p0[1]) * t))
                else:
                    ang = math.radians(p1 + 90 * s / length)
                    pts.append((p0[0] + r * math.cos(ang), p0[1] + r * math.sin(ang)))
                break
            s -= length
    return pts

# Two thin lit arcs below the glasses, on the parabola y = 776.5 - (x - 508)^2 / 1067.6
# (least-squares fit to the mock-up's highlight ridge), brightest next to the bubble.
ARC_Y0, ARC_K = 776.5, 74 / 79000
def arc_points(x0, x1, n=60):
    return [(x0 + (x1 - x0) * i / n, ARC_Y0 - ARC_K * (x0 + (x1 - x0) * i / n - 508) ** 2) for i in range(n + 1)]

def bowl_points(n=240):
    return [(505 + 520 * math.cos(math.pi * i / n), 470 + 250 * math.sin(math.pi * i / n)) for i in range(n + 1)]

def ring_points(n=240):
    return [(503 + 282 * math.cos(math.pi + math.pi * i / n), 394 + 282 * math.sin(math.pi + math.pi * i / n))
            for i in range(n + 1)]

def segments(points, count, closed=False):
    n = len(points) if closed else len(points) - 1
    out = []
    for k in range(count):
        i0, i1 = round(k * n / count), round((k + 1) * n / count)
        seg = [points[i % len(points)] for i in range(i0, i1 + 1)]
        out.append(seg)
    return out

def _runs(pts, gap=12):
    runs, cur = [], []
    for p in pts:
        if cur and math.hypot(p[0] - cur[-1][0], p[1] - cur[-1][1]) > gap:
            runs.append(cur); cur = []
        cur.append(p)
    if cur:
        runs.append(cur)
    return [r for r in runs if len(r) > 2]

def seg_d(seg):
    return "M" + " L".join(f"{f(x)},{f(y)}" for x, y in seg)

def backdrop_svg():
    import json
    fit = json.load(open(os.path.join(HERE, "backdrop_fit.json")))
    stops = "".join(f'<stop offset="{r / BASE_STOPS[-1]:.4f}" stop-color="{c}"/>' for r, c in zip(BASE_STOPS, fit["base"]))
    out = [f'<radialGradient id="base" gradientUnits="userSpaceOnUse" cx="{BASE_C[0]}" cy="{BASE_C[1]}" r="{BASE_STOPS[-1]}">'
           f'{stops}</radialGradient>',
           f'<rect width="{N}" height="{N}" fill="url(#base)"/>']
    blur_ids = {}
    def blur(sig):
        return f"g{str(sig).replace('.', '_')}"
    layers = []
    for name, (count, width, sigma, inset) in RIM_LAYERS.items():
        segs = segments(rim_points(720, inset), count, closed=True)
        layers.append((sigma, "".join(f'<path d="{seg_d(sg)}" stroke="{c}" stroke-width="{width}"/>'
                                      for sg, c in zip(segs, fit[name]) if c != "#000000")))
    segs = segments(bowl_points(), BOWL[0])
    layers.append((BOWL[2], '<g clip-path="url(#belowGlasses)">' + "".join(
        f'<path d="{seg_d(sg)}" stroke="{c}" stroke-width="{BOWL[1]}"/>' for sg, c in zip(segs, fit["bowl"]) if c != "#000000") + "</g>"))
    segs = segments(ring_points(), RING[0])
    layers.append((RING[2], "".join(f'<path d="{seg_d(sg)}" stroke="{c}" stroke-width="{RING[1]}"/>'
                                    for sg, c in zip(segs, fit["ring"]) if c != "#000000")))
    filters = []
    for sigma, body in layers:
        fid = blur(sigma)
        if fid not in blur_ids:
            blur_ids[fid] = sigma
            filters.append(f'<filter id="{fid}" filterUnits="userSpaceOnUse" x="-300" y="-300" width="1610" height="1610" color-interpolation-filters="sRGB">'
                           f'<feGaussianBlur stdDeviation="{sigma}"/></filter>')
        # each segment blends on its own so overlapping light adds up, as in the fit
        body = body.replace("<path ", f'<path style="mix-blend-mode:screen" ')
        out.append(f'<g fill="none" filter="url(#{fid})" style="mix-blend-mode:screen">{body}</g>')
    return "".join(filters), "\n  ".join(out)


# ------------------------------------------------------------------ the drawing
def build():
    outer, frame = frame_geometry()
    lensL_d, lensR_d = poly_d(LENS_L.exterior.coords), poly_d(LENS_R.exterior.coords)
    pag, pcx = pagoda()

    kotoba = fitted_word("Michroma-KOTOBA.ttf", "KOTOBA", [180, 286, 409, 516, 643, 744], 742, 812, grow=KOTOBA_GROW,
                         widths=[82, 104, 88, 105, 84, 92])
    lens_word = fitted_word("LexendExa-LENS.ttf", "LENS", [373, 453, 536, 626], 843, 884, wght=600,
                            widths=[29, 32, 38, 31])
    jp = fitted_jp("これは 本です", [(349, 384), (393, 440), (448, 491), (515, 565), (573, 618), (624, 668)], 580, 630)

    brow_d = "M" + " L".join(f"{f(x)},{f(y)}" for x, y in BROW_TOP)
    pl = lambda pts: "M" + " L".join(f"{f(x)},{f(y)}" for x, y in pts)
    outer_d, frame_d = poly_d(outer.exterior.coords), shape_d(frame)
    arch_d = pl(ARCH)
    curl_r = pl(CURL_R)
    curl_l1 = pl(catmull([(60, 318), (78, 334), (104, 352), (126, 378), (142, 412)], samples=10))
    curl_l2 = pl(catmull([(112, 332), (122, 356), (134, 386), (148, 418)], samples=10))
    hollow_l = pl(catmull([(62, 320), (92, 332), (128, 334), (147, 340)], samples=8)
                  + [(148, 420)] + catmull([(142, 412), (126, 378), (104, 352), (78, 334), (62, 320)], samples=8)) + " Z"
    hollow_r = pl(CURL_R[8:] + [(876, 430), (893, 330), (935, 318)]) + " Z"
    # lower outer edge of the rims, lit by the blue light below
    ext = [(x, y) for x, y in outer.exterior.coords]
    outer_low = " ".join(pl(run) for run in _runs([(x, y) for x, y in ext if y > 372 and 140 < x < 890]))
    scene = scene_svg(pcx, pag, lensR_d)
    arcL, arcR = pl(arc_points(30, 265)), pl(arc_points(750, 985))
    rimMid = poly_d(LENS_L.buffer(10).exterior.coords) + " " + poly_d(LENS_R.buffer(10).exterior.coords)
    trees_left = pine(420, 395, 0.5, -1)

    back_defs, back = backdrop_svg()
    svg = f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {N} {N}" width="1024" height="1024">
<title>Kotoba Lens</title>
<defs>
  {back_defs}
  <clipPath id="tile"><path d="{tile_d()}"/></clipPath>
  <clipPath id="lensL"><path d="{lensL_d}"/></clipPath>
  <clipPath id="lensR"><path d="{lensR_d}"/></clipPath>
  <clipPath id="frameClip"><path d="{shape_d(frame)}" fill-rule="evenodd" clip-rule="evenodd"/></clipPath>

  <filter id="b1" x="-20%" y="-20%" width="140%" height="140%"><feGaussianBlur stdDeviation="1.2"/></filter>
  <filter id="b2" x="-20%" y="-20%" width="140%" height="140%"><feGaussianBlur stdDeviation="2.5"/></filter>
  <filter id="b5" x="-30%" y="-30%" width="160%" height="160%"><feGaussianBlur stdDeviation="5"/></filter>
  <filter id="b9" x="-40%" y="-40%" width="180%" height="180%"><feGaussianBlur stdDeviation="9"/></filter>
  <filter id="b16" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="16"/></filter>
  <filter id="b30" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="30"/></filter>
  <filter id="b45" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="45"/></filter>

  <!-- backdrop -->
  <radialGradient id="bg" gradientUnits="userSpaceOnUse" cx="505" cy="400" r="640">
    <stop offset="0" stop-color="#001022"/><stop offset="0.5" stop-color="#000c1c"/>
    <stop offset="0.8" stop-color="#000913"/><stop offset="1" stop-color="#00060d"/>
  </radialGradient>
  <linearGradient id="floor" gradientUnits="userSpaceOnUse" x1="0" y1="690" x2="0" y2="1010">
    <stop offset="0" stop-color="#000206" stop-opacity="0"/><stop offset="0.45" stop-color="#000206" stop-opacity="0.85"/>
    <stop offset="1" stop-color="#000206" stop-opacity="0.9"/>
  </linearGradient>
  <!-- rim light: four corner washes (strongest top-left and bottom-right) -->
  <linearGradient id="rimTL" gradientUnits="userSpaceOnUse" x1="40" y1="40" x2="560" y2="560">
    <stop offset="0" stop-color="#2d8bff"/><stop offset="0.35" stop-color="#1f6fe0" stop-opacity="0.75"/>
    <stop offset="0.75" stop-color="#1560c8" stop-opacity="0"/></linearGradient>
  <linearGradient id="rimBR" gradientUnits="userSpaceOnUse" x1="970" y1="970" x2="450" y2="450">
    <stop offset="0" stop-color="#3a95ff"/><stop offset="0.35" stop-color="#1f6fe0" stop-opacity="0.8"/>
    <stop offset="0.75" stop-color="#1560c8" stop-opacity="0"/></linearGradient>
  <linearGradient id="rimBL" gradientUnits="userSpaceOnUse" x1="40" y1="970" x2="420" y2="590">
    <stop offset="0" stop-color="#2178f0" stop-opacity="0.9"/><stop offset="1" stop-color="#1560c8" stop-opacity="0"/></linearGradient>
  <linearGradient id="rimR" gradientUnits="userSpaceOnUse" x1="1010" y1="0" x2="1010" y2="1010">
    <stop offset="0.15" stop-color="#1d6be0" stop-opacity="0"/><stop offset="0.5" stop-color="#1d6be0" stop-opacity="0.55"/>
    <stop offset="0.85" stop-color="#1d6be0" stop-opacity="0.2"/></linearGradient>
  <linearGradient id="rimT" gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="1010" y2="0">
    <stop offset="0.2" stop-color="#1d6be0" stop-opacity="0.55"/><stop offset="0.55" stop-color="#1d6be0" stop-opacity="0.35"/>
    <stop offset="0.8" stop-color="#1d6be0" stop-opacity="0"/></linearGradient>
  <!-- ring above the glasses: bright at the crown, gone by the sides -->
  <linearGradient id="ringFade" gradientUnits="userSpaceOnUse" x1="340" y1="0" x2="680" y2="0">
    <stop offset="0" stop-color="#3db8ff" stop-opacity="0"/><stop offset="0.3" stop-color="#3db8ff" stop-opacity="0.85"/>
    <stop offset="0.5" stop-color="#46c0ff"/><stop offset="0.7" stop-color="#3db8ff" stop-opacity="0.85"/>
    <stop offset="1" stop-color="#3db8ff" stop-opacity="0"/></linearGradient>
  <linearGradient id="ringFaint" gradientUnits="userSpaceOnUse" x1="0" y1="110" x2="0" y2="330">
    <stop offset="0" stop-color="#1f7ae8" stop-opacity="0.55"/><stop offset="1" stop-color="#1f7ae8" stop-opacity="0"/></linearGradient>
  <!-- the lit ellipse below the glasses: bright at the sides, dark behind the bubble -->
  <linearGradient id="bowl" gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="1010" y2="0">
    <stop offset="0" stop-color="#1a6fe0" stop-opacity="0.9"/><stop offset="0.3" stop-color="#1a6fe0" stop-opacity="0.65"/>
    <stop offset="0.5" stop-color="#1a6fe0" stop-opacity="0.15"/><stop offset="0.7" stop-color="#1a6fe0" stop-opacity="0.65"/>
    <stop offset="1" stop-color="#1a6fe0" stop-opacity="0.9"/></linearGradient>
  <linearGradient id="arcFadeL" gradientUnits="userSpaceOnUse" x1="30" y1="0" x2="265" y2="0">
    <stop offset="0" stop-color="#2a8cf0" stop-opacity="0"/><stop offset="0.5" stop-color="#2a8cf0" stop-opacity="0.35"/>
    <stop offset="0.75" stop-color="#3aa8ff"/><stop offset="0.88" stop-color="#2a8cf0" stop-opacity="0.35"/>
    <stop offset="1" stop-color="#2a8cf0" stop-opacity="0"/></linearGradient>
  <linearGradient id="arcFadeR" gradientUnits="userSpaceOnUse" x1="985" y1="0" x2="750" y2="0">
    <stop offset="0" stop-color="#2a8cf0" stop-opacity="0"/><stop offset="0.5" stop-color="#2a8cf0" stop-opacity="0.4"/>
    <stop offset="0.75" stop-color="#3aa8ff"/><stop offset="0.88" stop-color="#2a8cf0" stop-opacity="0.35"/>
    <stop offset="1" stop-color="#2a8cf0" stop-opacity="0"/></linearGradient>
  <clipPath id="belowGlasses"><rect x="0" y="520" width="{N}" height="300"/></clipPath>

  <!-- frame: dark front face; the top face and edges are lit separately -->
  <linearGradient id="frame" gradientUnits="userSpaceOnUse" x1="0" y1="240" x2="0" y2="505">
    <stop offset="0" stop-color="#1a2b42"/><stop offset="0.12" stop-color="#0a1528"/><stop offset="0.6" stop-color="#08111f"/>
    <stop offset="0.9" stop-color="#0b1d38"/><stop offset="1" stop-color="#163b68"/></linearGradient>
  <linearGradient id="frameSide" gradientUnits="userSpaceOnUse" x1="40" y1="0" x2="972" y2="0">
    <stop offset="0" stop-color="#2f5d9c" stop-opacity="0.5"/><stop offset="0.1" stop-color="#2f5d9c" stop-opacity="0"/>
    <stop offset="0.9" stop-color="#3a6fb2" stop-opacity="0"/><stop offset="1" stop-color="#4a7fc0" stop-opacity="0.45"/></linearGradient>
  <linearGradient id="bridgeLit" gradientUnits="userSpaceOnUse" x1="0" y1="272" x2="0" y2="318">
    <stop offset="0" stop-color="#a9c6ea"/><stop offset="0.3" stop-color="#5e8cc6"/><stop offset="0.75" stop-color="#2a4e80"/>
    <stop offset="1" stop-color="#132a4a"/></linearGradient>
  <linearGradient id="bridgeMask" gradientUnits="userSpaceOnUse" x1="462" y1="0" x2="562" y2="0">
    <stop offset="0" stop-color="#fff" stop-opacity="0"/><stop offset="0.25" stop-color="#fff" stop-opacity="0.85"/>
    <stop offset="0.5" stop-color="#fff"/><stop offset="0.75" stop-color="#fff" stop-opacity="0.85"/>
    <stop offset="1" stop-color="#fff" stop-opacity="0"/></linearGradient>
  <mask id="bridgeM"><rect x="440" y="250" width="150" height="90" fill="url(#bridgeMask)"/></mask>
  <linearGradient id="hingeLit" gradientUnits="userSpaceOnUse" x1="880" y1="0" x2="954" y2="0">
    <stop offset="0" stop-color="#3f6596" stop-opacity="0"/><stop offset="0.75" stop-color="#3f6596" stop-opacity="0.55"/>
    <stop offset="0.93" stop-color="#6f95c4" stop-opacity="0.85"/><stop offset="1" stop-color="#2a4a76" stop-opacity="0.6"/></linearGradient>
  <linearGradient id="templeLit" gradientUnits="userSpaceOnUse" x1="0" y1="252" x2="0" y2="340">
    <stop offset="0" stop-color="#5a7ba6" stop-opacity="0.7"/><stop offset="0.35" stop-color="#2f4f7a" stop-opacity="0.75"/>
    <stop offset="0.8" stop-color="#14294a" stop-opacity="0.6"/><stop offset="1" stop-color="#3a6fb8" stop-opacity="0.7"/></linearGradient>
  <linearGradient id="archLit" gradientUnits="userSpaceOnUse" x1="0" y1="310" x2="0" y2="400">
    <stop offset="0" stop-color="#3c84e0"/><stop offset="0.5" stop-color="#3c84e0" stop-opacity="0.7"/>
    <stop offset="1" stop-color="#3c84e0" stop-opacity="0"/></linearGradient>
  <linearGradient id="lensReflect" gradientUnits="userSpaceOnUse" x1="450" y1="262" x2="250" y2="420">
    <stop offset="0" stop-color="#14407a" stop-opacity="0.55"/><stop offset="0.55" stop-color="#0c2a55" stop-opacity="0.2"/>
    <stop offset="1" stop-color="#0c2a55" stop-opacity="0"/></linearGradient>
  <linearGradient id="lensFloor" gradientUnits="userSpaceOnUse" x1="0" y1="380" x2="0" y2="490">
    <stop offset="0" stop-color="#1d5fb0" stop-opacity="0"/><stop offset="1" stop-color="#2a74d0" stop-opacity="0.85"/></linearGradient>
  <linearGradient id="rimLow" gradientUnits="userSpaceOnUse" x1="0" y1="400" x2="0" y2="505">
    <stop offset="0" stop-color="#2f78d8" stop-opacity="0"/><stop offset="0.7" stop-color="#2f78d8" stop-opacity="0.45"/>
    <stop offset="1" stop-color="#4a9bff" stop-opacity="0.8"/></linearGradient>
  <linearGradient id="outerLit" gradientUnits="userSpaceOnUse" x1="0" y1="372" x2="0" y2="505">
    <stop offset="0" stop-color="#2f6fc6" stop-opacity="0"/><stop offset="1" stop-color="#4a9bff"/></linearGradient>
  <linearGradient id="rimInner" gradientUnits="userSpaceOnUse" x1="0" y1="262" x2="0" y2="490">
    <stop offset="0" stop-color="#3a6aa8"/><stop offset="0.35" stop-color="#3f92ff"/><stop offset="1" stop-color="#b0e0ff"/></linearGradient>

  <!-- lenses -->
  <radialGradient id="lensDark" gradientUnits="userSpaceOnUse" cx="290" cy="340" r="220">
    <stop offset="0" stop-color="#010c1c"/><stop offset="0.75" stop-color="#021022"/><stop offset="1" stop-color="#04203f"/></radialGradient>
  <radialGradient id="lensGlare" gradientUnits="userSpaceOnUse" cx="420" cy="470" r="160">
    <stop offset="0" stop-color="#4a88c8" stop-opacity="0.7"/><stop offset="0.5" stop-color="#2a63a8" stop-opacity="0.3"/>
    <stop offset="1" stop-color="#2a63a8" stop-opacity="0"/></radialGradient>
  <radialGradient id="sky" gradientUnits="userSpaceOnUse" cx="760" cy="320" r="230" fx="800" fy="330">
    <stop offset="0" stop-color="#4f9cf6"/><stop offset="0.35" stop-color="#3780e4"/>
    <stop offset="0.75" stop-color="#174d9c"/><stop offset="1" stop-color="#0a2c60"/></radialGradient>
  <radialGradient id="skyTop" gradientUnits="userSpaceOnUse" cx="690" cy="285" r="120">
    <stop offset="0" stop-color="#5aa0f6" stop-opacity="0.75"/><stop offset="1" stop-color="#5aa0f6" stop-opacity="0"/></radialGradient>
  <linearGradient id="mist" gradientUnits="userSpaceOnUse" x1="0" y1="390" x2="0" y2="495">
    <stop offset="0" stop-color="#2e6cc0" stop-opacity="0"/><stop offset="1" stop-color="#2e6cc0" stop-opacity="0.5"/></linearGradient>
  <linearGradient id="pagodaFill" gradientUnits="userSpaceOnUse" x1="0" y1="262" x2="0" y2="498">
    <stop offset="0" stop-color="#021a3e"/><stop offset="0.55" stop-color="#031c42"/><stop offset="1" stop-color="#0a3268"/></linearGradient>
  <linearGradient id="sheen" gradientUnits="userSpaceOnUse" x1="560" y1="250" x2="660" y2="400">
    <stop offset="0" stop-color="#ffffff" stop-opacity="0.12"/><stop offset="1" stop-color="#ffffff" stop-opacity="0"/></linearGradient>

  <!-- camera -->
  <linearGradient id="camBody" gradientUnits="userSpaceOnUse" x1="0" y1="232" x2="0" y2="335">
    <stop offset="0" stop-color="#22385a"/><stop offset="0.12" stop-color="#132238"/><stop offset="0.7" stop-color="#0b1526"/>
    <stop offset="1" stop-color="#0a1322"/></linearGradient>
  <linearGradient id="camPlate" gradientUnits="userSpaceOnUse" x1="133" y1="240" x2="191" y2="328">
    <stop offset="0" stop-color="#1c3050"/><stop offset="0.5" stop-color="#112038"/><stop offset="1" stop-color="#0b1628"/></linearGradient>
  <linearGradient id="camEdge" gradientUnits="userSpaceOnUse" x1="0" y1="232" x2="0" y2="335">
    <stop offset="0" stop-color="#a9c4e8"/><stop offset="0.18" stop-color="#4f6c94" stop-opacity="0.8"/>
    <stop offset="0.6" stop-color="#22385a" stop-opacity="0.5"/><stop offset="1" stop-color="#3f7fd6"/></linearGradient>
  <linearGradient id="camFace" gradientUnits="userSpaceOnUse" x1="177" y1="235" x2="282" y2="332">
    <stop offset="0" stop-color="#34507a"/><stop offset="0.35" stop-color="#1b2d48"/><stop offset="1" stop-color="#0e1a2e"/></linearGradient>
  <radialGradient id="camRing" gradientUnits="userSpaceOnUse" cx="223" cy="280" r="38">
    <stop offset="0.7" stop-color="#0a111c"/><stop offset="0.9" stop-color="#17233a"/><stop offset="1" stop-color="#22324c"/></radialGradient>
  <linearGradient id="camRingEdge" gradientUnits="userSpaceOnUse" x1="195" y1="250" x2="252" y2="312">
    <stop offset="0" stop-color="#6a7c96"/><stop offset="0.5" stop-color="#2c3a50"/><stop offset="0.85" stop-color="#b8d0f0"/>
    <stop offset="1" stop-color="#eef6ff"/></linearGradient>
  <radialGradient id="camGlass" gradientUnits="userSpaceOnUse" cx="215" cy="272" r="26">
    <stop offset="0" stop-color="#2f62a6"/><stop offset="0.45" stop-color="#112a50"/><stop offset="1" stop-color="#040912"/></radialGradient>

  <!-- type -->
  <linearGradient id="word" gradientUnits="userSpaceOnUse" x1="0" y1="742" x2="0" y2="812">
    <stop offset="0" stop-color="#f4f9ff"/><stop offset="0.55" stop-color="#e6f0fd"/><stop offset="1" stop-color="#c9daf0"/></linearGradient>
  <linearGradient id="lensWord" gradientUnits="userSpaceOnUse" x1="373" y1="0" x2="657" y2="0">
    <stop offset="0" stop-color="#3aa6f6"/><stop offset="1" stop-color="#46bafc"/></linearGradient>
  <linearGradient id="jp" gradientUnits="userSpaceOnUse" x1="0" y1="580" x2="0" y2="630">
    <stop offset="0" stop-color="#e8f3ff"/><stop offset="1" stop-color="#b9d6f2"/></linearGradient>
  <linearGradient id="spk" gradientUnits="userSpaceOnUse" x1="698" y1="0" x2="766" y2="0">
    <stop offset="0" stop-color="#a6d8ff"/><stop offset="1" stop-color="#4aa3f5"/></linearGradient>
  <linearGradient id="ruleL" gradientUnits="userSpaceOnUse" x1="140" y1="0" x2="318" y2="0">
    <stop offset="0" stop-color="#1f7fe8" stop-opacity="0"/><stop offset="0.35" stop-color="#2a8ef0"/><stop offset="1" stop-color="#5fd0ff"/></linearGradient>
  <linearGradient id="ruleR" gradientUnits="userSpaceOnUse" x1="870" y1="0" x2="705" y2="0">
    <stop offset="0" stop-color="#1f7fe8" stop-opacity="0"/><stop offset="0.35" stop-color="#2a8ef0"/><stop offset="1" stop-color="#5fd0ff"/></linearGradient>
</defs>

<g clip-path="url(#tile)">
  <!-- 1. backdrop: fitted light (see fit_backdrop.py) -->
  {back}
  <!-- the two lit arcs under the glasses -->
  <g fill="none" stroke-linecap="round">
    <path d="{arcL}" stroke="url(#arcFadeL)" stroke-width="34" opacity="0.35" filter="url(#b16)" transform="translate(0,-12)"/>
    <path d="{arcR}" stroke="url(#arcFadeR)" stroke-width="34" opacity="0.35" filter="url(#b16)" transform="translate(0,-12)"/>
    <path d="{arcL}" stroke="url(#arcFadeL)" stroke-width="9" opacity="0.6" filter="url(#b5)"/>
    <path d="{arcR}" stroke="url(#arcFadeR)" stroke-width="9" opacity="0.6" filter="url(#b5)"/>
    <path d="{arcL}" stroke="url(#arcFadeL)" stroke-width="2.6"/>
    <path d="{arcR}" stroke="url(#arcFadeR)" stroke-width="2.6"/>
  </g>
  <!-- the ring's thin lit line -->
  <circle cx="503" cy="394" r="282" fill="none" stroke="url(#ringFade)" stroke-width="12" opacity="0.45" filter="url(#b5)"/>
  <circle cx="503" cy="394" r="282" fill="none" stroke="url(#ringFade)" stroke-width="4"/>

  <!-- 2. viewfinder corners -->
  <g fill="none" stroke-linecap="round" stroke-linejoin="round">
    <path id="corners" d="M180,201 V147 Q180,133 194,133 H256 M830,201 V147 Q830,133 816,133 H754 M180,504 V551 Q180,565 194,565 H237 M830,504 V551 Q830,565 816,565 H773"
          stroke="#1c8cff" stroke-width="16" filter="url(#b9)" opacity="0.9"/>
    <path d="M180,201 V147 Q180,133 194,133 H256 M830,201 V147 Q830,133 816,133 H754 M180,504 V551 Q180,565 194,565 H237 M830,504 V551 Q830,565 816,565 H773"
          stroke="#43c4ff" stroke-width="7.5"/>
    <path d="M180,201 V147 Q180,133 194,133 H256 M830,201 V147 Q830,133 816,133 H754 M180,504 V551 Q180,565 194,565 H237 M830,504 V551 Q830,565 816,565 H773"
          stroke="#a6ecff" stroke-width="2.5" opacity="0.8"/>
  </g>

  <!-- 3. glasses -->
  <g>
    <!-- soft shadow of the frame on the backdrop -->
    <path d="{outer_d}" fill="#000308" opacity="0.6" filter="url(#b16)" transform="translate(0,8)"/>
    <!-- left lens: dark glass, lit from below right -->
    <path d="{lensL_d}" fill="url(#lensDark)"/>
    <g clip-path="url(#lensL)">
      <rect x="140" y="250" width="330" height="250" fill="url(#lensGlare)"/>
      <path d="{lensL_d}" fill="none" stroke="url(#lensFloor)" stroke-width="40" filter="url(#b9)"/>
      <g fill="#0c2c58" opacity="0.5" filter="url(#b5)">{trees_left}</g>
      <rect x="140" y="250" width="330" height="250" fill="url(#lensReflect)"/>
      <path d="M452,262 Q330,360 300,500" stroke="#9cc4f4" stroke-opacity="0.08" stroke-width="60" fill="none" filter="url(#b16)"/>
      <path d="{lensL_d}" fill="none" stroke="#2f82ea" stroke-width="22" opacity="0.35" filter="url(#b9)"/>
      <path d="{lensL_d}" fill="none" stroke="#000814" stroke-width="24" opacity="0.55" filter="url(#b9)"/>
    </g>
    <!-- right lens: the scene -->
    <g clip-path="url(#lensR)">{scene}</g>

    <!-- frame body: dark front face -->
    <path d="{frame_d}" fill="url(#frame)" fill-rule="evenodd"/>
    <g clip-path="url(#frameClip)">
      <path d="{frame_d}" fill="url(#frameSide)" fill-rule="evenodd"/>
      <!-- the bridge: polished, lit from above -->
      <rect x="440" y="262" width="144" height="70" fill="url(#bridgeLit)" mask="url(#bridgeM)"/>
      <!-- top face of the brow, then the specular edge -->
      <path d="{brow_d}" fill="none" stroke="#2a4466" stroke-width="7" opacity="0.75" transform="translate(0,4)" filter="url(#b1)"/>
      <path d="{brow_d}" fill="none" stroke="#7f9cc0" stroke-width="6" opacity="0.4" filter="url(#b2)"/>
      <path d="{brow_d}" fill="none" stroke="#dce9f8" stroke-width="2.6"/>
      <!-- right hinge face: lighter toward the end -->
      <rect x="880" y="250" width="80" height="90" fill="url(#hingeLit)"/>
      <!-- left temple: lit top, falling into shadow underneath -->
      <path d="M40,250 L150,250 L150,345 L40,345 Z" fill="url(#templeLit)" opacity="0.5"/>
      <path d="{rimMid}" fill="none" stroke="#132c4e" stroke-width="5" opacity="0.6" filter="url(#b2)"/>
      <path d="{rimMid}" fill="none" stroke="url(#rimLow)" stroke-width="8" filter="url(#b2)"/>
      <!-- inner bevel: a dark ring just outside each lens -->
      <path d="{lensL_d} {lensR_d}" fill="none" stroke="#000309" stroke-width="12" opacity="0.85" filter="url(#b2)"/>
    </g>
    <!-- the dark hollows: under the left temple, inside the right curl -->
    <path d="{hollow_l}" fill="#01050c"/>
    <path d="{hollow_r}" fill="#01050c"/>
    <!-- lit edges -->
    <g fill="none" stroke-linecap="round">
      <path d="{curl_l1}" stroke="#4a92ec" stroke-width="2.4" opacity="0.85"/>
      <path d="{curl_l2}" stroke="#3a7fd8" stroke-width="2" opacity="0.7"/>
      <path d="{curl_r}" stroke="#5aa0f0" stroke-width="2.6" opacity="0.9"/>
      <path d="{arch_d}" stroke="url(#archLit)" stroke-width="2.2"/>
      <path d="{outer_low}" stroke="url(#outerLit)" stroke-width="3"/>
      <path d="{outer_low}" stroke="url(#outerLit)" stroke-width="10" opacity="0.45" filter="url(#b5)"/>
    </g>
    <path d="{lensL_d} {lensR_d}" fill="none" stroke="#3a9bff" stroke-width="7" opacity="0.45" filter="url(#b2)"/>
    <path d="{lensL_d} {lensR_d}" fill="none" stroke="url(#rimInner)" stroke-width="2.6"/>

    <!-- camera clip on the left hinge -->
    <rect x="125" y="232" width="158" height="103" rx="18" fill="#000308" opacity="0.6" filter="url(#b5)" transform="translate(2,5)"/>
    <rect x="125" y="232" width="158" height="103" rx="18" fill="url(#camBody)"/>
    <rect x="126" y="233" width="156" height="101" rx="17" fill="none" stroke="url(#camEdge)" stroke-width="2"/>
    <rect x="133" y="240" width="58" height="88" rx="12" fill="url(#camPlate)"/>
    <rect x="177" y="234" width="106" height="99" rx="18" fill="url(#camFace)"/>
    <rect x="178" y="235" width="104" height="97" rx="17" fill="none" stroke="url(#camEdge)" stroke-width="2.6"/>
    <circle cx="223" cy="280" r="38" fill="url(#camRing)"/>
    <circle cx="223" cy="280" r="37" fill="none" stroke="url(#camRingEdge)" stroke-width="2.4"/>
    <circle cx="223" cy="280" r="28" fill="#02050a"/>
    <circle cx="223" cy="280" r="27.5" fill="none" stroke="#1f2d42" stroke-width="1.2"/>
    <circle cx="223" cy="280" r="20" fill="url(#camGlass)"/>
    <circle cx="223" cy="280" r="14" fill="none" stroke="#2d5a96" stroke-opacity="0.55" stroke-width="1.3"/>
    <circle cx="223" cy="280" r="7" fill="#03070f"/>
    <circle cx="222" cy="278" r="2.3" fill="#eef7ff"/>
    <ellipse cx="211" cy="268" rx="6" ry="3" fill="#bcd6ff" opacity="0.28" transform="rotate(-35 211 268)"/>
    <!-- status light -->
    <rect x="140" y="256" width="25" height="54" rx="12" fill="#1d8cff" opacity="0.7" filter="url(#b9)"/>
    <rect x="146" y="262" width="13" height="42" rx="6.5" fill="#1d8cff" filter="url(#b5)"/>
    <rect x="148" y="265" width="9" height="34" rx="4.5" fill="#3aa2ff"/>
    <rect x="150" y="268" width="5" height="28" rx="2.5" fill="#bff4ff"/>
  </g>

  <!-- 4. speech bubble -->
  <path id="bubble" d="M342.5,541 H731 A62.5,62.5 0 0 1 731,666 H374 L312,697 L327,666 H342.5 A62.5,62.5 0 0 1 342.5,541 Z"
        fill="#000a18" fill-opacity="0.92" stroke="#1d8cff" stroke-width="15" stroke-linejoin="round" filter="url(#b5)"/>
  <path d="M342.5,541 H731 A62.5,62.5 0 0 1 731,666 H374 L312,697 L327,666 H342.5 A62.5,62.5 0 0 1 342.5,541 Z"
        fill="#000a18" stroke="#3cc0ff" stroke-width="7.5" stroke-linejoin="round"/>
  <path d="M342.5,541 H731 A62.5,62.5 0 0 1 731,666 H374 L312,697 L327,666 H342.5 A62.5,62.5 0 0 1 342.5,541 Z"
        fill="none" stroke="#a8f0ff" stroke-width="2.4" stroke-linejoin="round" opacity="0.85"/>
  <path d="{jp}" fill="url(#jp)"/>
  <g fill="url(#spk)">
    <path d="M698,594 Q698,590 702,590 H711 L728,577 Q733,574 733,580 V630 Q733,636 728,633 L711,620 H702 Q698,620 698,616 Z"/>
  </g>
  <g fill="none" stroke="url(#spk)" stroke-width="5" stroke-linecap="round">
    <path d="M746,593 Q752,605 746,617"/>
    <path d="M759,585 Q770,605 759,625"/>
  </g>

  <!-- 5. wordmark -->
  <path d="{kotoba}" fill="#9cc8ff" opacity="0.25" filter="url(#b5)"/>
  <path d="{kotoba}" fill="url(#word)" stroke="url(#word)" stroke-width="{KOTOBA_GROW}" stroke-linejoin="round"/>
  <path d="{lens_word}" fill="#2a9cff" opacity="0.6" filter="url(#b5)"/>
  <path d="{lens_word}" fill="url(#lensWord)"/>
  <g stroke-linecap="round">
    <path d="M140,862.5 H317 M705,862.5 H870" stroke="#2a8ef0" stroke-width="8" filter="url(#b5)" opacity="0.8"/>
    <path d="M140,862.5 H317" stroke="url(#ruleL)" stroke-width="3"/>
    <path d="M870,862.5 H705" stroke="url(#ruleR)" stroke-width="3"/>
  </g>
</g>
</svg>
'''
    return svg


def render(svg_name, png_name, px):
    subprocess.run(["rsvg-convert", "-w", str(px), "-h", str(px), os.path.join(HERE, svg_name),
                    "-o", os.path.join(HERE, png_name)], check=True)


def android_icons():
    """Adaptive icon foreground as PNGs: the whole logo fills the visible 72 of the 108 dp,
    and the backdrop colour runs out under the mask."""
    from PIL import Image
    big = os.path.join(HERE, "kotoba-logo-1024.png")
    art = Image.open(big).convert("RGBA")
    for module in ("app/app", "app/wear"):
        res = os.path.join(ROOT, module, "src/main/res")
        for dens, px in (("mdpi", 108), ("hdpi", 162), ("xhdpi", 216), ("xxhdpi", 324), ("xxxhdpi", 432)):
            canvas = Image.new("RGBA", (px, px), (0, 10, 24, 255))
            inner = round(px * 74 / 108)
            a = art.resize((inner, inner), Image.LANCZOS)
            o = (px - inner) // 2
            canvas.alpha_composite(a, (o, o))
            d = os.path.join(res, f"mipmap-{dens}")
            os.makedirs(d, exist_ok=True)
            canvas.convert("RGB").save(os.path.join(d, "ic_launcher_foreground.png"))
        with open(os.path.join(res, "mipmap-anydpi-v26/ic_launcher.xml"), "w") as fh:
            fh.write('''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by design/logo/make_logo.py -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_bg" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
''')
        with open(os.path.join(res, "values/ic_launcher_bg.xml"), "w") as fh:
            fh.write('<?xml version="1.0" encoding="utf-8"?>\n<resources>\n'
                     '    <color name="ic_launcher_bg">#000A18</color>\n</resources>\n')
        old = os.path.join(res, "drawable/ic_launcher_foreground.xml")
        if os.path.exists(old):
            os.remove(old)


def main(preview_only=False):
    with open(os.path.join(HERE, "kotoba-logo.svg"), "w") as fh:
        fh.write(build())
    render("kotoba-logo.svg", "kotoba-logo-1024.png", 1024)
    render("kotoba-logo.svg", "kotoba-icon-192.png", 192)
    if not preview_only:
        android_icons()
    print("ok")


if __name__ == "__main__":
    import sys
    main(preview_only="--preview" in sys.argv)
