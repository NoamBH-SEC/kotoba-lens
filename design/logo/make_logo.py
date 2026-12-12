#!/usr/bin/env python3
"""
Kotoba Lens logo, built from geometry (no generated images).

Everything sits on Android's 108-unit adaptive-icon grid; the visible part of any icon shape is the
circle of radius 33 around the centre (54, 54), so every element is checked to stay inside it.

Construction
  phi           = (1 + sqrt 5) / 2                     golden ratio
  lens width    W = 22
  lens height   H = W / sqrt(phi)        ~ 18.87      (the Kepler triangle ratio: W : H = sqrt(phi))
  lens corner   R = H / phi^2            ~ 7.21
  frame stroke  S = W / 9                ~ 2.44
  bridge gap    G = W / 3                ~ 7.33
  lens centre   y = 54 + S / 1.5         = 56         (sits a little low: the camera clip weighs on top)
  camera clip   9.6 x 12.4 on the left hinge, corner = width / phi^2, camera radius = width / pi
  言            the kanji for "word" (as in 言葉, kotoba), drawn as 4 strokes + a box on a 10 x 12 cell

Writes: kotoba-icon.svg, kotoba-logo.svg, kotoba-construction.svg, the Android vector drawables,
and PNG previews (needs rsvg-convert).

Run from the repository root:  python3 design/logo/make_logo.py
"""
import math, os, subprocess

PHI = (1 + 5 ** 0.5) / 2
HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))

# ---- colours: the app's dark palette (OKLCH, hue 255) ----
BG = "#0D1014"        # app background
FRAME = "#E7EAED"     # text colour: the frame
GLASS = "#152C48"     # accent subtle: tinted lens
BLUE = "#81B4F6"      # accent text: the glyph
LED = "#3072C1"       # accent: the clip's light
MUTED = "#9FA5AD"

# ---- geometry (108 grid) ----
C = 54.0
W = 22.0
H = W / math.sqrt(PHI)
R = H / PHI ** 2
S = W / 9
G = W / 3
CY = 56.0
LX = C - G / 2 - W            # left lens x
RX = C + G / 2                # right lens x
TOP = CY - H / 2
BOT = CY + H / 2
SAFE = 33.0
TEMPLE = 3.4                  # temple arms: as long as the safe circle allows

# camera clip: an upright block clipped onto the left hinge, like the real one on a glasses arm
CLIP_W, CLIP_H = 9.6, 12.4
CLIP_CX, CLIP_CY = LX + 0.2, TOP + 4.2
CLIP_R = CLIP_W / PHI ** 2         # ~3.67
CAM_R = CLIP_W / math.pi           # ~3.06: the lens fills the clip's width at the same ratio as a circle to its diameter... rounded
CAM_CX, CAM_CY = CLIP_CX, CLIP_CY - 1.7
LED_R = 0.8
LED_CX, LED_CY = CLIP_CX, CLIP_CY + 3.9

def rrect(x, y, w, h, r):
    """Rounded rectangle as an SVG/Android path (clockwise)."""
    return (f"M{x+r:.3f},{y:.3f} H{x+w-r:.3f} A{r:.3f},{r:.3f} 0 0 1 {x+w:.3f},{y+r:.3f} "
            f"V{y+h-r:.3f} A{r:.3f},{r:.3f} 0 0 1 {x+w-r:.3f},{y+h:.3f} H{x+r:.3f} "
            f"A{r:.3f},{r:.3f} 0 0 1 {x:.3f},{y+h-r:.3f} V{y+r:.3f} A{r:.3f},{r:.3f} 0 0 1 {x+r:.3f},{y:.3f} Z")

def circle(cx, cy, r):
    return (f"M{cx-r:.3f},{cy:.3f} A{r:.3f},{r:.3f} 0 1 0 {cx+r:.3f},{cy:.3f} "
            f"A{r:.3f},{r:.3f} 0 1 0 {cx-r:.3f},{cy:.3f} Z")

def line(x1, y1, x2, y2):
    return f"M{x1:.3f},{y1:.3f} L{x2:.3f},{y2:.3f}"

# 言 on a 10 x 12 cell, centred in the right lens
GX = RX + W / 2
GY = CY - 0.3
GS = 0.86                          # glyph scale, to sit inside the smaller lens
gw, gh = 10.0 * GS, 12.6 * GS
g0x, g0y = GX - gw / 2, GY - gh / 2
GLYPH_STROKE = 1.35
u = GS
glyph = " ".join([
    line(g0x + 4.0*u, g0y + 0.2*u, g0x + 6.2*u, g0y + 1.2*u),          # the short top stroke
    line(g0x, g0y + 3.0*u, g0x + gw, g0y + 3.0*u),                     # long horizontal
    line(g0x + 1.6*u, g0y + 5.5*u, g0x + gw - 1.6*u, g0y + 5.5*u),     # two shorter horizontals
    line(g0x + 1.6*u, g0y + 8.0*u, g0x + gw - 1.6*u, g0y + 8.0*u),
    rrect(g0x + 1.6*u, g0y + 9.8*u, gw - 3.2*u, gh - 9.8*u, 0.4),      # 口
])

frame = " ".join([
    rrect(LX, TOP, W, H, R),
    rrect(RX, TOP, W, H, R),
    f"M{LX+W:.3f},{TOP+3.2:.3f} Q{C:.3f},{TOP-0.6:.3f} {RX:.3f},{TOP+3.2:.3f}",   # bridge
    line(RX + W - 0.6, TOP + 2.2, RX + W + TEMPLE, TOP + 2.2),                     # right temple (the clip covers the left)
])
glint = " ".join([line(LX + 6.0, BOT - 5.0, LX + 10.5, BOT - 9.5), line(LX + 9.0, BOT - 4.0, LX + 12.0, BOT - 7.0)])
clip_body = rrect(CLIP_CX - CLIP_W / 2, CLIP_CY - CLIP_H / 2, CLIP_W, CLIP_H, CLIP_R)

# Every corner of the artwork must be inside the safe circle
def check():
    pts = [(RX + W + TEMPLE + S / 2, TOP + 2.2), (LX - S / 2, BOT), (RX + W + S / 2, BOT),
           (CLIP_CX - CLIP_W / 2, CLIP_CY - CLIP_H / 2), (CLIP_CX - CLIP_W / 2, CLIP_CY + CLIP_H / 2)]
    worst = max(math.hypot(x - C, y - C) for x, y in pts)
    assert worst <= SAFE, f"outside the safe zone: {worst:.2f}"
    return worst

def art(mono=False, colour=None):
    """The icon artwork as SVG elements on the 108 grid."""
    f = colour or FRAME
    if mono:
        return f'''
  <path d="{frame}" fill="none" stroke="{f}" stroke-width="{S}" stroke-linecap="round" stroke-linejoin="round"/>
  <path d="{glyph}" fill="none" stroke="{f}" stroke-width="{GLYPH_STROKE}" stroke-linecap="round" stroke-linejoin="round"/>
  <path d="{clip_body}" fill="{f}"/>
  <path d="{circle(CAM_CX, CAM_CY, CAM_R)}" fill="#000" />'''
    return f'''
  <path d="{rrect(RX, TOP, W, H, R)}" fill="{GLASS}"/>
  <path d="{glint}" fill="none" stroke="{FRAME}" stroke-opacity="0.35" stroke-width="1.2" stroke-linecap="round"/>
  <path d="{frame}" fill="none" stroke="{f}" stroke-width="{S}" stroke-linecap="round" stroke-linejoin="round"/>
  <path d="{glyph}" fill="none" stroke="{BLUE}" stroke-width="{GLYPH_STROKE}" stroke-linecap="round" stroke-linejoin="round"/>
  <path d="{clip_body}" fill="{FRAME}"/>
  <path d="{circle(CAM_CX, CAM_CY, CAM_R)}" fill="{BG}"/>
  <path d="{circle(CAM_CX, CAM_CY, CAM_R * 0.42)}" fill="{BLUE}"/>
  <path d="{circle(CAM_CX + CAM_R * 0.45, CAM_CY - CAM_R * 0.45, CAM_R * 0.16)}" fill="{FRAME}"/>
  <path d="{circle(LED_CX, LED_CY, LED_R)}" fill="{LED}"/>'''

# ---- the wordmark, from Inter's own outlines ----
def text_path(text, size, x, y, tracking=0.0, font="inter_semibold.ttf"):
    from fontTools.ttLib import TTFont
    from fontTools.pens.svgPathPen import SVGPathPen
    from fontTools.pens.transformPen import TransformPen
    f = TTFont(os.path.join(ROOT, "app/app/src/main/res/font", font))
    gs = f.getGlyphSet(); cmap = f.getBestCmap(); upm = f["head"].unitsPerEm
    k = size / upm
    widths = [gs[cmap[ord(ch)]].width * k for ch in text]
    total = sum(widths) + tracking * (len(text) - 1)
    cx = x - total / 2                      # centred on x
    out = []
    for ch, w in zip(text, widths):
        pen = SVGPathPen(gs)
        gs[cmap[ord(ch)]].draw(TransformPen(pen, (k, 0, 0, -k, cx, y)))
        out.append(pen.getCommands())
        cx += w + tracking
    return " ".join(out), total

def write(name, svg):
    with open(os.path.join(HERE, name), "w") as fh:
        fh.write(svg)

def render(name, px):
    subprocess.run(["rsvg-convert", "-w", str(px), "-h", str(px), "-o",
                    os.path.join(HERE, name.replace(".svg", f"-{px}.png")), os.path.join(HERE, name)], check=True)

def main():
    worst = check()

    # 1. The icon on its own (rounded square, the way a launcher shows it)
    # (a launcher shows only the middle 72 x 72 of the 108 grid, so the preview is cropped the same way)
    write("kotoba-icon.svg", f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="18 18 72 72" width="1024" height="1024">
  <title>Kotoba Lens icon</title>
  <rect x="18" y="18" width="72" height="72" rx="16" fill="{BG}"/>{art()}
</svg>''')

    # 2. Full logo: icon art, viewfinder corners, wordmark
    sc = 9.6
    ox, oy = 512 - C * sc, 372 - CY * sc
    corners = []
    cx0, cy0, cx1, cy1, L = 150, 170, 874, 590, 64
    for (x, y, dx, dy) in [(cx0, cy0, 1, 1), (cx1, cy0, -1, 1), (cx0, cy1, 1, -1), (cx1, cy1, -1, -1)]:
        corners.append(f"M{x},{y + dy * L} V{y + dy * 14} Q{x},{y} {x + dx * 14},{y} H{x + dx * L}")
    kotoba, kw = text_path("KOTOBA", 150, 512, 815, tracking=10)
    lens, lw = text_path("LENS", 52, 512, 905, tracking=34, font="inter_medium.ttf")
    rule_gap, rule_len = 34, 150
    write("kotoba-logo.svg", f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1024 1024" width="1024" height="1024">
  <title>Kotoba Lens</title>
  <rect width="1024" height="1024" rx="228" fill="{BG}"/>
  <path d="{' '.join(corners)}" fill="none" stroke="{LED}" stroke-width="10" stroke-linecap="round"/>
  <g transform="translate({ox:.2f},{oy:.2f}) scale({sc})">{art()}
  </g>
  <path d="{kotoba}" fill="{FRAME}"/>
  <path d="{lens}" fill="{BLUE}"/>
  <path d="M{512 - lw/2 - rule_gap - rule_len},887 h{rule_len} M{512 + lw/2 + rule_gap},887 h{rule_len}"
        stroke="{LED}" stroke-width="3" stroke-linecap="round"/>
</svg>''')

    # 3. Construction drawing: the grid, the safe circle and the key measurements
    write("kotoba-construction.svg", f'''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="1024" height="1024">
  <title>Kotoba Lens icon construction</title>
  <rect width="108" height="108" fill="{BG}"/>
  <g stroke="{MUTED}" stroke-opacity="0.18" stroke-width="0.15">
    {' '.join(f'<path d="M{i},0 V108 M0,{i} H108"/>' for i in range(0, 109, 6))}
  </g>
  <circle cx="54" cy="54" r="{SAFE}" fill="none" stroke="{LED}" stroke-width="0.3" stroke-dasharray="1 1"/>
  <circle cx="54" cy="54" r="36" fill="none" stroke="{MUTED}" stroke-opacity="0.4" stroke-width="0.2"/>
  <g opacity="0.55">{art()}</g>
  <g fill="none" stroke="{BLUE}" stroke-width="0.25">
    <rect x="{LX}" y="{TOP:.3f}" width="{W}" height="{H:.3f}"/>
    <rect x="{RX}" y="{TOP:.3f}" width="{W}" height="{H:.3f}"/>
    <circle cx="{LX+R:.3f}" cy="{BOT-R:.3f}" r="{R:.3f}"/>
    <circle cx="{CAM_CX:.3f}" cy="{CLIP_CY:.3f}" r="{CAM_R:.3f}"/>
    <rect x="{g0x:.3f}" y="{g0y:.3f}" width="{gw}" height="{gh}"/>
  </g>
  <g fill="{FRAME}" font-family="sans-serif" font-size="2.4">
    <text x="{LX}" y="{BOT+5:.1f}">W = 24, H = W/√φ = {H:.2f}</text>
    <text x="{LX}" y="{BOT+8.2:.1f}">R = H/φ² = {R:.2f}, stroke = W/8, gap = W/3</text>
    <text x="{RX-2}" y="{TOP-8:.1f}">言 on a 10 × 12.6 cell</text>
    <text x="6" y="103">safe circle r = 33 (artwork reaches {worst:.1f})</text>
  </g>
</svg>''')

    for n in ("kotoba-icon.svg", "kotoba-logo.svg", "kotoba-construction.svg"):
        render(n, 1024)
    render("kotoba-icon.svg", 192)
    pass

    # 4. Android: adaptive icon layers (vector drawables, same paths)
    def vec(paths, size=108):
        body = "\n".join(paths)
        return f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by design/logo/make_logo.py: change the geometry there, not here. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="{size}dp" android:height="{size}dp" android:viewportWidth="108" android:viewportHeight="108">
{body}
</vector>
'''
    def fill(d, c, alpha=None):
        a = f' android:fillAlpha="{alpha}"' if alpha is not None else ""
        return f'    <path android:pathData="{d}" android:fillColor="{c}"{a}/>'
    def stroke(d, c, w, alpha=None):
        a = f' android:strokeAlpha="{alpha}"' if alpha is not None else ""
        return (f'    <path android:pathData="{d}" android:strokeColor="{c}" android:strokeWidth="{w}"'
                f' android:strokeLineCap="round" android:strokeLineJoin="round"{a}/>')
    fg = [fill(rrect(RX, TOP, W, H, R), GLASS), stroke(glint, FRAME, 1.2, 0.35), stroke(frame, FRAME, S),
          stroke(glyph, BLUE, GLYPH_STROKE), fill(clip_body, FRAME), fill(circle(CAM_CX, CAM_CY, CAM_R), BG),
          fill(circle(CAM_CX, CAM_CY, CAM_R * 0.42), BLUE),
          fill(circle(CAM_CX + CAM_R * 0.45, CAM_CY - CAM_R * 0.45, CAM_R * 0.16), FRAME),
          fill(circle(LED_CX, LED_CY, LED_R), LED)]
    # Themed (monochrome) icon: one colour; the camera lens is cut out with evenOdd
    mono = [stroke(frame, "#FFFFFFFF", S), stroke(glyph, "#FFFFFFFF", GLYPH_STROKE),
            f'    <path android:pathData="{clip_body} {circle(CAM_CX, CAM_CY, CAM_R)}" android:fillColor="#FFFFFFFF" android:fillType="evenOdd"/>']
    # Notification icon (24 grid): the glasses alone, white
    k = 24 / 64; nx, ny = 54 - 32, CY - 12
    note_frame = " ".join([rrect(LX, TOP, W, H, R), rrect(RX, TOP, W, H, R),
                           f"M{LX+W:.3f},{TOP+3.2:.3f} Q{C:.3f},{TOP-0.6:.3f} {RX:.3f},{TOP+3.2:.3f}"])
    note = f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by design/logo/make_logo.py: the glasses alone, white (言 is too small to read at status-bar size) -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp" android:height="24dp" android:viewportWidth="70" android:viewportHeight="70">
    <group android:translateX="-19" android:translateY="{-(CY - 35):.2f}">
{stroke(note_frame, "#FFFFFFFF", 4.6)}
    </group>
</vector>
'''
    adaptive = '''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_bg" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
'''
    for module in ("app/app", "app/wear"):
        res = os.path.join(ROOT, module, "src/main/res")
        os.makedirs(os.path.join(res, "drawable"), exist_ok=True)
        os.makedirs(os.path.join(res, "mipmap-anydpi-v26"), exist_ok=True)
        os.makedirs(os.path.join(res, "values"), exist_ok=True)
        open(os.path.join(res, "drawable/ic_launcher_foreground.xml"), "w").write(vec(fg))
        open(os.path.join(res, "drawable/ic_launcher_monochrome.xml"), "w").write(vec(mono))
        open(os.path.join(res, "mipmap-anydpi-v26/ic_launcher.xml"), "w").write(adaptive)
        open(os.path.join(res, "values/ic_launcher_bg.xml"), "w").write(
            f'<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <color name="ic_launcher_bg">{BG}</color>\n</resources>\n')
    open(os.path.join(ROOT, "app/app/src/main/res/drawable/ic_notification.xml"), "w").write(note)
    print(f"ok: H={H:.3f} R={R:.3f} artwork reaches r={worst:.2f} of {SAFE}")

if __name__ == "__main__":
    main()
