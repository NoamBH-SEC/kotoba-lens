#!/usr/bin/env python3
"""
Fit the logo's backdrop lighting to the approved mock-up by least squares.

The backdrop is a sum of simple vector pieces, each blended with `screen` (which is close to adding light):
  base    one radial gradient about (505, 300); its stop colours are the unknowns (hat functions in r)
  rim     the tile outline cut into segments, in three layers:
            line   96 segments,  4 px wide, blur 1.2   (the thin lit edge)
            near   48 segments, 24 px wide, blur 9     (the tight glow in the lower corners)
            far    36 segments, 120 px wide, blur 40   (the wide wash top-left and on the right)
  bowl    the lower half of the ellipse (505, 470) 520 x 250, 12 segments, 40 px wide, blur 25
  ring    the upper half of the circle (503, 394) r 282, 12 segments, 22 px wide, blur 12
Every piece is a stroke with one flat colour, so its picture is known exactly (a blurred band); the
colours that make the sum match the mock-up best are found with bounded least squares, with a
smoothness penalty between neighbouring segments. Pixels covered by artwork are left out of the fit.

Writes backdrop_fit.json next to this file; make_logo.py reads it.
Usage: python3 design/logo/fit_backdrop.py path/to/mockup.png
"""
import json, os, sys
import numpy as np, cv2
from scipy.optimize import lsq_linear
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import make_logo as L

Q = 4                       # fit on a quarter-size grid
G = L.N // Q                # 252

def band(points, width, sigma, clip_y=None):
    """The piece exactly as the logo draws it: rendered by rsvg-convert itself (same blur, same edges),
    at the fitting grid's size, with white light, so its picture is the basis for one unknown colour."""
    import subprocess, tempfile
    clip = (f'<clipPath id="c"><rect x="0" y="{clip_y}" width="{L.N}" height="{L.N}"/></clipPath>'
            if clip_y is not None else "")
    body = f'<path d="{L.seg_d(points)}" stroke="#fff" stroke-width="{width}" fill="none"/>'
    if clip_y is not None:
        body = f'<g clip-path="url(#c)">{body}</g>'
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {L.N} {L.N}" width="{G}" height="{G}">'
           f'<defs>{clip}<filter id="g" filterUnits="userSpaceOnUse" x="-300" y="-300" width="1610" height="1610" color-interpolation-filters="sRGB">'
           f'<feGaussianBlur stdDeviation="{sigma}"/></filter></defs>'
           f'<rect width="{L.N}" height="{L.N}" fill="#000"/><g filter="url(#g)">{body}</g></svg>')
    with tempfile.TemporaryDirectory() as d:
        open(f"{d}/b.svg", "w").write(svg)
        subprocess.run(["rsvg-convert", f"{d}/b.svg", "-o", f"{d}/b.png"], check=True)
        img = cv2.imread(f"{d}/b.png", cv2.IMREAD_GRAYSCALE).astype(np.float32) / 255
    return img

def main(mock_path):
    mock = cv2.cvtColor(cv2.imread(mock_path), cv2.COLOR_BGR2RGB).astype(np.float32)
    mock = cv2.resize(mock, (L.N, L.N), interpolation=cv2.INTER_AREA)
    target = cv2.resize(mock, (G, G), interpolation=cv2.INTER_AREA)

    tile = np.zeros((L.N, L.N), np.uint8)
    cv2.fillPoly(tile, [np.round(np.array(L.rim_points(720, 0))).astype(np.int32)], 1)
    tile_s = cv2.resize(tile.astype(np.float32), (G, G), interpolation=cv2.INTER_AREA)

    # artwork to leave out of the fit
    keep = np.ones((L.N, L.N), np.uint8)
    for x0, y0, x1, y1 in [(45, 222, 968, 508), (160, 115, 275, 220), (735, 115, 850, 220), (160, 490, 255, 585),
                           (755, 490, 850, 585), (262, 525, 812, 706), (165, 728, 852, 822), (125, 836, 885, 892)]:
        keep[y0:y1, x0:x1] = 0
    yy, xx = np.mgrid[0:L.N, 0:L.N]
    keep[(np.abs(np.hypot(xx - 503, yy - 394) - 282) < 12) & (yy < 270)] = 0      # the thin ring line itself
    for x0, x1 in ((30, 280), (730, 985)):                                     # the two lit arcs
        xs = np.arange(x0, x1)
        for x in xs:
            yc = L.ARC_Y0 - L.ARC_K * (x - 508) ** 2
            keep[int(yc - 14):int(yc + 14), x] = 0
    keep_s = cv2.resize((keep * tile).astype(np.float32), (G, G), interpolation=cv2.INTER_AREA) > 0.99

    cols, groups = [], []
    # base: radial hats
    gy, gx = np.mgrid[0:G, 0:G]
    rr = np.hypot(gx * Q + Q / 2 - L.BASE_C[0], gy * Q + Q / 2 - L.BASE_C[1])
    for i, r in enumerate(L.BASE_STOPS):
        lo = L.BASE_STOPS[i - 1] if i else None
        hi = L.BASE_STOPS[i + 1] if i + 1 < len(L.BASE_STOPS) else None
        h = np.zeros_like(rr)
        if lo is not None:
            m = (rr >= lo) & (rr <= r); h[m] = (rr[m] - lo) / (r - lo)
        else:
            h[rr <= r] = 1
        if hi is not None:
            m = (rr > r) & (rr <= hi); h[m] = (hi - rr[m]) / (hi - r)
        else:
            h[rr > r] = 1
        cols.append(h * tile_s); groups.append(("base", i))
    for name, (count, width, sigma, inset) in L.RIM_LAYERS.items():
        for k, seg in enumerate(L.segments(L.rim_points(720, inset), count, closed=True)):
            cols.append(band(seg, width, sigma) * tile_s); groups.append((name, k))
    for k, seg in enumerate(L.segments(L.bowl_points(), L.BOWL[0])):
        cols.append(band(seg, L.BOWL[1], L.BOWL[2], clip_y=520) * tile_s); groups.append(("bowl", k))
    for k, seg in enumerate(L.segments(L.ring_points(), L.RING[0])):
        cols.append(band(seg, L.RING[1], L.RING[2]) * tile_s); groups.append(("ring", k))

    A = np.stack([c[keep_s] for c in cols], 1).astype(np.float64)
    # smoothness between neighbouring segments of the same layer
    reg = []
    lam = {"base": 0.0, "line": 2.0, "near": 1.2, "far": 1.2, "bowl": 1.0, "ring": 1.0}
    for j in range(len(groups) - 1):
        a, b = groups[j], groups[j + 1]
        if a[0] == b[0] and lam[a[0]]:
            row = np.zeros(len(groups)); row[j], row[j + 1] = lam[a[0]], -lam[a[0]]; reg.append(row)
    for name in ("line", "near", "far"):              # closed loops: last joins first
        idx = [j for j, g in enumerate(groups) if g[0] == name]
        row = np.zeros(len(groups)); row[idx[-1]], row[idx[0]] = lam[name], -lam[name]; reg.append(row)
    R = np.array(reg)
    out = {}
    for ch in range(3):
        b = target[..., ch][keep_s].astype(np.float64) / 255
        res = lsq_linear(np.vstack([A, R]), np.concatenate([b, np.zeros(len(R))]), bounds=(0, 1), lsmr_tol="auto")
        out[ch] = res.x
        print("channel", "RGB"[ch], "rms", np.sqrt(np.mean((A @ res.x - b) ** 2)) * 255)
    fit = {}
    for j, (name, k) in enumerate(groups):
        fit.setdefault(name, []).append("#%02x%02x%02x" % tuple(int(round(out[c][j] * 255)) for c in range(3)))
    with open(os.path.join(L.HERE, "backdrop_fit.json"), "w") as fh:
        json.dump(fit, fh, indent=1)
    print("wrote backdrop_fit.json")

if __name__ == "__main__":
    main(sys.argv[1])
