#!/usr/bin/env python3
"""MyDS Motor sesi: cinematic cards for the 16 engines.

Each card is a generic car silhouette (no real model, no brand marks) in a scene, drawn as SVG,
rendered by Chrome in two layers (scene, car) and finished with OpenCV: horizontal motion blur on
the scene, bloom on lights, ground reflection, vignette and grain. Output: WebP 1280×540 per engine
plus meta.json with the tailpipe position (for the flame overlay in motorses.html).
"""
import json, math, random, sys, os, subprocess

W, H = 1280, 540
GROUND = 430           # road line in the card
CAR_X, CAR_S = 250, 0.80   # car space (1000 wide, ground y 300) → card

def lerp(a, b, t): return a + (b - a) * t

# ------------------------------------------------------------------ cars
# top profile points from the front bumper bottom to the rear bumper bottom (car space, ground y=300),
# wheels [x, r], sill y, greenhouse polygon, extra lines, lights
CARS = {
 'super': dict(top=[(88, 266), (80, 248), (96, 230), (190, 214), (300, 202), (392, 186), (470, 146), (548, 134), (626, 140), (700, 160), (790, 172), (880, 176), (936, 174), (940, 210), (930, 262)],
               w=[(232, 60), (764, 64)], sill=272,
               glass=[(404, 184), (474, 150), (548, 140), (618, 146), (668, 166), (640, 186)],
               lines=['M640 188 L700 206 L700 236', 'M420 232 C520 226 600 228 668 234', 'M300 214 C380 210 520 206 690 200'],
               head=(92, 232, 60, 9), tail=(918, 184, 22, 8), ex=(936, 250), intake=True),
 'muscle': dict(top=[(66, 264), (60, 226), (74, 206), (200, 200), (330, 194), (424, 186), (500, 140), (590, 132), (680, 140), (790, 180), (920, 188), (948, 196), (950, 250), (940, 266)],
               w=[(222, 63), (770, 65)], sill=272,
               glass=[(436, 182), (506, 144), (590, 137), (676, 145), (760, 180)],
               lines=['M76 218 L930 222', 'M560 186 L560 262', 'M430 240 L700 240'],
               head=(62, 214, 18, 14), tail=(934, 202, 16, 16), ex=(944, 258), stripe=True),
 'gt': dict(top=[(72, 264), (66, 234), (92, 214), (250, 200), (400, 190), (470, 180), (540, 140), (620, 133), (700, 143), (790, 168), (900, 186), (934, 194), (936, 244), (926, 266)],
               w=[(232, 62), (762, 63)], sill=272,
               glass=[(482, 178), (546, 144), (620, 138), (694, 148), (760, 172)],
               lines=['M100 222 C400 214 700 214 920 220', 'M600 180 L604 262'],
               head=(76, 222, 52, 9), tail=(916, 196, 18, 9), ex=(930, 258)),
 'coupe': dict(top=[(112, 264), (106, 234), (132, 216), (300, 204), (420, 190), (500, 146), (572, 137), (644, 146), (740, 176), (840, 200), (892, 210), (896, 256), (884, 268)],
               w=[(256, 59), (730, 61)], sill=274,
               glass=[(434, 186), (504, 150), (572, 142), (638, 150), (700, 172), (690, 186)],
               lines=['M140 226 C400 220 640 222 880 226', 'M560 190 L566 264'],
               head=(114, 224, 46, 9), tail=(874, 212, 20, 8), ex=(888, 258)),
 'sedan': dict(top=[(82, 264), (76, 230), (100, 212), (260, 202), (420, 190), (494, 142), (566, 134), (690, 136), (760, 172), (870, 182), (918, 192), (920, 250), (910, 266)],
               w=[(242, 59), (760, 60)], sill=272,
               glass=[(434, 186), (500, 146), (566, 139), (686, 141), (744, 178)],
               lines=['M92 224 L910 226', 'M592 140 L586 188', 'M586 190 L584 264', 'M420 190 L420 262'],
               head=(82, 220, 44, 10), tail=(900, 196, 18, 12), ex=(912, 258)),
 'rally': dict(top=[(82, 264), (76, 230), (100, 212), (260, 202), (420, 190), (494, 142), (566, 134), (690, 136), (760, 172), (870, 182), (918, 192), (920, 250), (910, 266)],
               w=[(242, 59), (760, 60)], sill=272,
               glass=[(434, 186), (500, 146), (566, 139), (686, 141), (744, 178)],
               lines=['M92 224 L910 226', 'M592 140 L586 188', 'M586 190 L584 264', 'M420 190 L420 262'],
               head=(82, 220, 44, 10), tail=(900, 196, 18, 12), ex=(912, 258), wing=True, scoop=True),
 'hatch': dict(top=[(142, 264), (136, 232), (162, 212), (320, 200), (410, 188), (482, 136), (560, 126), (760, 126), (800, 138), (828, 196), (836, 262)],
               w=[(262, 57), (738, 58)], sill=272,
               glass=[(424, 184), (488, 140), (560, 131), (756, 131), (792, 142), (806, 182)],
               lines=['M150 222 L830 222', 'M610 132 L604 186', 'M604 188 L602 264'],
               head=(140, 216, 40, 12), tail=(822, 150, 12, 40), ex=(826, 260), wing=True),
 'city': dict(top=[(172, 264), (166, 230), (196, 208), (330, 198), (392, 180), (460, 130), (560, 118), (700, 120), (756, 138), (782, 206), (788, 262)],
               w=[(284, 54), (718, 55)], sill=272,
               glass=[(408, 178), (466, 134), (560, 123), (696, 125), (744, 142), (756, 178)],
               lines=['M180 222 L784 222', 'M590 126 L586 180', 'M586 182 L584 264'],
               head=(170, 214, 36, 12), tail=(776, 150, 10, 34), ex=(780, 262)),
 'pickup': dict(top=[(70, 252), (64, 200), (82, 178), (250, 170), (400, 166), (452, 100), (482, 92), (622, 92), (642, 100), (652, 166), (932, 168), (942, 180), (942, 238), (932, 252)],
               w=[(232, 72), (782, 72)], sill=256, lift=10,
               glass=[(410, 162), (460, 104), (484, 98), (560, 98), (560, 162)],
               lines=['M568 98 L570 162', 'M652 168 L652 250', 'M82 204 L936 206', 'M660 176 L930 176'],
               head=(66, 196, 22, 18), tail=(934, 184, 10, 34), ex=(930, 262)),
}

import re
SQUASH = {'super': 0.8, 'muscle': 0.76, 'gt': 0.76, 'coupe': 0.8, 'sedan': 0.7, 'rally': 0.7, 'hatch': 0.74, 'city': 0.86, 'pickup': 0.74}
def squash_car(c, k):
    fx = lambda x: 500 + (x - 500) * k
    c = dict(c)
    c['top'] = [(fx(x), y) for x, y in c['top']]
    c['glass'] = [(fx(x), y) for x, y in c['glass']]
    c['w'] = [(fx(x), r) for x, r in c['w']]
    c['ex'] = (fx(c['ex'][0]), c['ex'][1])
    hx, hy, hw, hh = c['head']; c['head'] = (fx(hx), hy, hw * k, hh)
    tx, ty, tw, th = c['tail']; c['tail'] = (fx(tx + tw) - tw * k, ty, tw * k, th)
    def path(d):
        nums = re.findall(r'-?\d+\.?\d*', d); it = iter(range(len(nums)))
        out, i = d, 0
        parts = re.split(r'(-?\d+\.?\d*)', d)
        res, idx = [], 0
        for t in parts:
            if re.fullmatch(r'-?\d+\.?\d*', t):
                res.append('%.1f' % (fx(float(t)) if idx % 2 == 0 else float(t))); idx += 1
            else:
                if t.strip() and t.strip()[0] in 'MLC': idx = 0 if t.strip()[0] == 'M' else idx
                res.append(t)
        return ''.join(res)
    c['lines'] = [path(l) for l in c.get('lines', [])]
    c['k'] = k
    return c
CARS = {k: squash_car(v, SQUASH[k]) for k, v in CARS.items()}
for _c in CARS.values(): _c['w'] = [(x, round(r * 0.86)) for x, r in _c['w']]

def smooth(pts, closed=False):
    """Catmull-Rom → cubic Bézier path through the points."""
    d = 'M%.1f %.1f' % pts[0]
    n = len(pts)
    for i in range(n - 1):
        p0 = pts[i - 1] if i > 0 else pts[i]
        p1, p2 = pts[i], pts[i + 1]
        p3 = pts[i + 2] if i + 2 < n else p2
        c1 = (p1[0] + (p2[0] - p0[0]) / 6, p1[1] + (p2[1] - p0[1]) / 6)
        c2 = (p2[0] - (p3[0] - p1[0]) / 6, p2[1] - (p3[1] - p1[1]) / 6)
        d += ' C%.1f %.1f %.1f %.1f %.1f %.1f' % (c1 + c2 + p2)
    return d

def body_path(c):
    top = c['top']
    d = smooth(top)
    sill = c['sill']
    rear, front = top[-1], top[0]
    # bottom edge from the rear bumper to the front, with wheel arches
    d += ' L%.1f %.1f' % (rear[0] - 6, sill)
    d += ' L%.1f %.1f Z' % (front[0] + 6, sill)
    return d
    for wx, r in sorted(c['w'], key=lambda w: -w[0]):
        cy = 300 - r - c.get('lift', 0)
        R = r + 9
        d += ' L%.1f %.1f' % (wx + R, sill)
        # arch: up and over the wheel
        dy = sill - cy
        if dy < R:
            a = math.acos(max(-1, min(1, dy / R)))
            x1 = wx + R * math.sin(a)
            x0 = wx - R * math.sin(a)
            d += ' L%.1f %.1f A%.1f %.1f 0 1 0 %.1f %.1f' % (x1, sill, R, R, x0, sill)
        d += ' L%.1f %.1f' % (wx - R, sill)
    d += ' L%.1f %.1f Z' % (front[0] + 6, sill)
    return d

def wheel(wx, r, cy, rim, caliper, spokes=10, uid='w'):
    s = ''
    s += f'<circle cx="{wx}" cy="{cy}" r="{r}" fill="url(#gTyre)"/>'
    s += f'<circle cx="{wx}" cy="{cy}" r="{r*0.97:.1f}" fill="none" stroke="#2c2f36" stroke-width="2"/>'
    rr = r * 0.78
    s += f'<circle cx="{wx}" cy="{cy}" r="{rr:.1f}" fill="#0c0d10"/>'
    # brake disc + caliper
    s += f'<circle cx="{wx}" cy="{cy}" r="{rr*0.78:.1f}" fill="url(#gDisc)"/>'
    s += f'<path d="M{wx+rr*0.25:.1f} {cy-rr*0.75:.1f} A{rr*0.8:.1f} {rr*0.8:.1f} 0 0 1 {wx+rr*0.7:.1f} {cy-rr*0.38:.1f} L{wx+rr*0.52:.1f} {cy-rr*0.28:.1f} A{rr*0.6:.1f} {rr*0.6:.1f} 0 0 0 {wx+rr*0.2:.1f} {cy-rr*0.56:.1f} Z" fill="{caliper}" opacity=".85"/>'
    # spokes
    for i in range(spokes):
        a = i * 2 * math.pi / spokes + 0.2
        a2 = a + (0.13 if spokes > 6 else 0.22)
        x1, y1 = wx + math.cos(a) * rr * 0.2, cy + math.sin(a) * rr * 0.2
        x2, y2 = wx + math.cos(a) * rr * 0.96, cy + math.sin(a) * rr * 0.96
        x3, y3 = wx + math.cos(a2) * rr * 0.96, cy + math.sin(a2) * rr * 0.96
        x4, y4 = wx + math.cos(a2) * rr * 0.2, cy + math.sin(a2) * rr * 0.2
        s += f'<path d="M{x1:.1f} {y1:.1f} L{x2:.1f} {y2:.1f} L{x3:.1f} {y3:.1f} L{x4:.1f} {y4:.1f} Z" fill="url(#gRim{uid})"/>'
    s += f'<circle cx="{wx}" cy="{cy}" r="{rr:.1f}" fill="none" stroke="url(#gRim{uid})" stroke-width="{max(2,r*0.07):.1f}"/>'
    s += f'<circle cx="{wx}" cy="{cy}" r="{rr*0.2:.1f}" fill="url(#gRim{uid})"/>'
    s += f'<circle cx="{wx}" cy="{cy}" r="{rr*0.07:.1f}" fill="#111"/>'
    return s

def car_svg(kind, paint, rim, caliper, accent):
    c = CARS[kind]
    lift = c.get('lift', 0)
    body = body_path(c)
    pr, pg, pb = paint
    hi = f'rgb({min(255,pr+120)},{min(255,pg+120)},{min(255,pb+120)})'
    base = f'rgb({pr},{pg},{pb})'
    dark = f'rgb({int(pr*0.25)},{int(pg*0.25)},{int(pb*0.25)})'
    s = f'''<defs>
<linearGradient id="gPaint" x1="0" y1="0" x2="0" y2="1">
 <stop offset="0" stop-color="{hi}"/><stop offset=".16" stop-color="{base}"/><stop offset=".42" stop-color="{base}"/>
 <stop offset=".47" stop-color="{hi}" stop-opacity=".9"/><stop offset=".52" stop-color="{base}"/><stop offset="1" stop-color="{dark}"/></linearGradient>
<linearGradient id="gSide" x1="0" y1="0" x2="1" y2="0">
 <stop offset="0" stop-color="#000" stop-opacity=".35"/><stop offset=".3" stop-color="#000" stop-opacity="0"/><stop offset=".7" stop-color="#fff" stop-opacity=".07"/><stop offset="1" stop-color="#000" stop-opacity=".4"/></linearGradient>
<linearGradient id="gGlass" x1="0" y1="0" x2="1" y2="1">
 <stop offset="0" stop-color="#3a4558"/><stop offset=".35" stop-color="#0b0f16"/><stop offset=".6" stop-color="#161d2a"/><stop offset="1" stop-color="#05070b"/></linearGradient>
<linearGradient id="gRimw" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="{rim[0]}"/><stop offset=".5" stop-color="{rim[1]}"/><stop offset="1" stop-color="{rim[2]}"/></linearGradient>
<radialGradient id="gTyre"><stop offset=".62" stop-color="#0a0a0c"/><stop offset=".9" stop-color="#1b1c20"/><stop offset="1" stop-color="#0d0d0f"/></radialGradient>
<radialGradient id="gDisc"><stop offset=".2" stop-color="#2a2b2f"/><stop offset=".95" stop-color="#6d6f75"/><stop offset="1" stop-color="#3a3b3f"/></radialGradient>
<linearGradient id="gRim" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="{accent}" stop-opacity=".9"/><stop offset="1" stop-color="{accent}" stop-opacity="0"/></linearGradient>
<clipPath id="cBody"><path d="{body}"/></clipPath>
<mask id="mArch" maskUnits="userSpaceOnUse" x="0" y="0" width="1000" height="320"><rect width="1000" height="320" fill="#fff"/>{''.join(f'<circle cx="{wx:.1f}" cy="{300-r-lift}" r="{r+8}" fill="#000"/>' for wx, r in c['w'])}</mask>
</defs>'''
    # tyres behind the arches
    s += ''.join(f'<circle cx="{wx:.1f}" cy="{300-r-lift}" r="{r+8}" fill="#030304" clip-path="url(#cBody)"/>' for wx, r in c['w'])
    tyres = ''.join(wheel(wx, r, 300 - r - lift, rim, caliper, uid='w') for wx, r in c['w'])
    # wing
    K = c['k']
    s += f'<g transform="translate({500*(1-K):.1f} 0) scale({K} 1)">'
    if c.get('wing') and kind == 'rally':
        s += f'<path d="M820 150 L930 146 L932 158 L824 162 Z M850 160 L856 182 M900 158 L904 186" fill="{dark}" stroke="{dark}" stroke-width="6"/>'
    if c.get('wing') and kind == 'hatch':
        s += f'<path d="M740 122 L812 126 L806 134 L742 132 Z" fill="{dark}"/>'
    s += '</g>'
    s += '<g mask="url(#mArch)">'
    s += f'<path d="{body}" fill="url(#gPaint)"/>'
    s += f'<path d="{body}" fill="url(#gSide)"/>'
    # rim light along the roof/shoulder in the scene colour
    s += f'<path d="{smooth(c["top"][1:-1])}" fill="none" stroke="{accent}" stroke-width="3" stroke-opacity=".9"/>'
    g = c['glass']
    s += f'<path d="{smooth(g)} Z" fill="url(#gGlass)"/>'
    s += f'<path d="{smooth(g)}" fill="none" stroke="#c9d6ea" stroke-opacity=".35" stroke-width="2"/>'
    for ln in c.get('lines', []):
        s += f'<path d="{ln}" fill="none" stroke="#000" stroke-opacity=".45" stroke-width="2.2" clip-path="url(#cBody)"/>'
        s += f'<path d="{ln}" transform="translate(0 2)" fill="none" stroke="#fff" stroke-opacity=".08" stroke-width="1.5" clip-path="url(#cBody)"/>'
    s += f'<g transform="translate({500*(1-K):.1f} 0) scale({K} 1)">'
    if c.get('stripe'):
        s += f'<path d="M70 212 L940 216 L940 226 L72 222 Z" fill="#f2f2f2" fill-opacity=".85" clip-path="url(#cBody)"/>'
    if c.get('intake'):
        s += '<path d="M690 208 C720 206 744 214 760 230 L720 236 C708 226 698 218 690 208 Z" fill="#050608"/>'
    if c.get('scoop'):
        s += f'<path d="M300 200 L360 194 L362 202 L304 206 Z" fill="{dark}"/>'
    s += '</g>'
    s += ''.join(f'<circle cx="{wx:.1f}" cy="{300-r-lift}" r="{r+8}" fill="none" stroke="#000" stroke-opacity=".6" stroke-width="3"/>' for wx, r in c['w'])
    s += '</g>'
    # mirror
    gx, gy = g[0]
    s += f'<path d="M{gx-2} {gy-6} l-26 -4 l-4 12 l28 2 z" fill="url(#gPaint)" stroke="#000" stroke-opacity=".4"/>'
    # sill shadow + lights
    s += f'<rect x="{c["top"][0][0]}" y="{c["sill"]-8}" width="{c["top"][-1][0]-c["top"][0][0]}" height="10" fill="#000" fill-opacity=".45" clip-path="url(#cBody)"/>'
    hx, hy, hw, hh = c['head']
    s += f'<rect x="{hx}" y="{hy}" width="{hw}" height="{hh}" rx="{hh/2}" fill="#eaf4ff"/>'
    tx, ty, tw, th = c['tail']
    s += f'<rect x="{tx}" y="{ty}" width="{tw}" height="{th}" rx="{min(tw,th)/2}" fill="#ff1f1f"/>'
    # exhaust tip
    ex, ey = c['ex']
    s += f'<rect x="{ex-30}" y="{ey-8}" width="36" height="16" rx="7" fill="url(#gRimw)" stroke="#111" stroke-width="1.5"/>'
    s += tyres
    s += f'<ellipse cx="{ex+5}" cy="{ey}" rx="3" ry="6" fill="#050505"/>'
    # front wheels drawn again over the body? no: arches cut the body, tyres show through
    return s

def bike_svg(paint, rim, caliper, accent):
    pr, pg, pb = paint
    base = f'rgb({pr},{pg},{pb})'
    hi = f'rgb({min(255,pr+110)},{min(255,pg+110)},{min(255,pb+110)})'
    s = f'''<defs><linearGradient id="gPaint" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="{hi}"/><stop offset=".4" stop-color="{base}"/><stop offset="1" stop-color="#050505"/></linearGradient>
<linearGradient id="gRimw" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="{rim[0]}"/><stop offset=".5" stop-color="{rim[1]}"/><stop offset="1" stop-color="{rim[2]}"/></linearGradient>
<radialGradient id="gTyre"><stop offset=".72" stop-color="#0a0a0c"/><stop offset=".92" stop-color="#1b1c20"/><stop offset="1" stop-color="#0d0d0f"/></radialGradient>
<radialGradient id="gDisc"><stop offset=".2" stop-color="#2a2b2f"/><stop offset=".95" stop-color="#8d8f95"/><stop offset="1" stop-color="#3a3b3f"/></radialGradient>
<linearGradient id="gRim" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="{accent}" stop-opacity=".9"/><stop offset="1" stop-color="{accent}" stop-opacity="0"/></linearGradient></defs>'''
    s += wheel(290, 92, 208, rim, caliper, spokes=5, uid='w') + wheel(730, 92, 208, rim, caliper, spokes=5, uid='w')
    # frame, fork, swingarm
    s += '<path d="M730 208 L560 196 L500 120" fill="none" stroke="#1a1b1f" stroke-width="18"/>'
    s += '<path d="M290 208 L360 70" fill="none" stroke="url(#gRimw)" stroke-width="14"/>'
    s += '<path d="M372 60 L330 40 M372 60 L392 36" fill="none" stroke="#222" stroke-width="8"/>'
    # engine (V-twin cylinders)
    s += '<path d="M440 150 L470 96 L506 104 L486 156 Z M500 160 L560 110 L590 128 L540 172 Z" fill="#2b2d33" stroke="#6b6e75" stroke-width="3"/>'
    s += '<rect x="440" y="150" width="120" height="50" rx="16" fill="#1d1f24" stroke="#5a5d64" stroke-width="2"/>'
    # tank, seat, tail
    s += '<path d="M380 92 C420 52 520 48 590 80 L586 112 C520 104 440 108 392 120 Z" fill="url(#gPaint)" stroke="' + accent + '" stroke-width="3"/>'
    s += '<path d="M586 84 L700 92 C720 94 732 104 726 114 L600 116 Z" fill="#111" />'
    s += '<path d="M690 96 L770 84 L780 96 L700 112 Z" fill="url(#gPaint)"/>'
    s += '<rect x="764" y="86" width="16" height="8" rx="3" fill="#ff1f1f"/>'
    s += '<path d="M350 62 C330 70 318 86 320 104 L352 98 Z" fill="url(#gPaint)"/>'
    s += '<rect x="318" y="74" width="12" height="18" rx="5" fill="#eaf4ff"/>'
    # exhaust under the seat
    s += '<path d="M540 190 C600 200 660 180 760 150" fill="none" stroke="url(#gRimw)" stroke-width="14"/>'
    s += '<ellipse cx="764" cy="148" rx="4" ry="8" fill="#050505"/>'
    return s

# ------------------------------------------------------------------ scenes
def rnd(seed): random.seed(seed); return random

def scene_svg(sc, seed):
    r = rnd(seed)
    s = '<defs>'
    stops = ''.join(f'<stop offset="{o}" stop-color="{c}"/>' for o, c in sc['sky'])
    s += f'<linearGradient id="gSky" x1="0" y1="0" x2="0" y2="1">{stops}</linearGradient>'
    s += f'<radialGradient id="gSun"><stop offset="0" stop-color="{sc.get("sunc","#fff2c4")}"/><stop offset=".25" stop-color="{sc.get("sunc","#fff2c4")}" stop-opacity=".8"/><stop offset="1" stop-color="{sc.get("sunc","#fff2c4")}" stop-opacity="0"/></radialGradient>'
    s += f'<linearGradient id="gRoad" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="{sc["road"][0]}"/><stop offset="1" stop-color="{sc["road"][1]}"/></linearGradient>'
    s += '</defs>'
    s += f'<rect width="{W}" height="{H}" fill="url(#gSky)"/>'
    if 'sun' in sc:
        x, y, R = sc['sun']
        s += f'<circle cx="{x}" cy="{y}" r="{R}" fill="url(#gSun)"/>'
    # stars
    if sc.get('stars'):
        for i in range(70):
            s += f'<circle cx="{r.uniform(0,W):.0f}" cy="{r.uniform(0,GROUND*0.5):.0f}" r="{r.uniform(.6,1.6):.1f}" fill="#fff" opacity="{r.uniform(.2,.8):.2f}"/>'
    far = sc.get('far')
    if far == 'mountains' or far == 'mesas' or far == 'hills':
        for li, (col, top, amp) in enumerate(sc['layers']):
            pts = []
            x = -20
            while x < W + 40:
                if far == 'mesas':
                    y = top + (0 if r.random() < 0.55 else amp * r.uniform(0.6, 1))
                    pts.append((x, y)); x += r.uniform(60, 160); pts.append((x, y))
                    x += r.uniform(10, 30)
                else:
                    pts.append((x, top + r.uniform(-amp, amp) * (0.6 if far == 'hills' else 1))); x += r.uniform(40, 110) * (1.6 if far == 'hills' else 1)
            d = 'M-20 ' + str(GROUND) + ' ' + ' '.join(f'L{px:.0f} {py:.0f}' for px, py in pts) + f' L{W+40} {GROUND} Z'
            s += f'<path d="{d}" fill="{col}"/>'
    if far in ('city', 'port', 'neon'):
        for li, (col, top, hmax) in enumerate(sc['layers']):
            x = -10
            while x < W:
                bw = r.uniform(30, 90)
                bh = r.uniform(hmax * 0.35, hmax)
                y = top - bh
                s += f'<rect x="{x:.0f}" y="{y:.0f}" width="{bw:.0f}" height="{GROUND-y:.0f}" fill="{col}"/>'
                if li == len(sc['layers']) - 1 or li >= 1:
                    # lit windows
                    for wy in range(int(y) + 8, GROUND - 20, 13):
                        for wx in range(int(x) + 6, int(x + bw) - 6, 11):
                            if r.random() < sc.get('lit', 0.28):
                                wc = r.choice(sc['wincol'])
                                s += f'<rect x="{wx}" y="{wy}" width="5" height="6" fill="{wc}" opacity="{r.uniform(.4,1):.2f}"/>'
                x += bw + r.uniform(2, 14)
        if far == 'neon':
            for i in range(9):
                x, y = r.uniform(40, W - 80), r.uniform(GROUND - 260, GROUND - 90)
                col = r.choice(sc['neon'])
                s += f'<rect x="{x:.0f}" y="{y:.0f}" width="{r.uniform(30,90):.0f}" height="{r.uniform(8,22):.0f}" rx="4" fill="none" stroke="{col}" stroke-width="4"/>'
        if far == 'port':
            for i in range(4):
                x = 120 + i * 300 + r.uniform(-40, 40)
                s += f'<path d="M{x} {GROUND} L{x} {GROUND-250} L{x+160} {GROUND-250} M{x} {GROUND-250} L{x-60} {GROUND-250} M{x+30} {GROUND-250} L{x+30} {GROUND-200}" stroke="#141820" stroke-width="10" fill="none"/>'
    if far == 'trees':
        for li, (col, top, hmax) in enumerate(sc['layers']):
            x = -20
            while x < W + 20:
                h = r.uniform(hmax * 0.5, hmax); w = h * r.uniform(0.25, 0.35)
                s += f'<path d="M{x:.0f} {top:.0f} L{x+w/2:.0f} {top-h:.0f} L{x+w:.0f} {top:.0f} Z" fill="{col}"/>'
                x += w * r.uniform(0.4, 0.8)
            s += f'<rect x="0" y="{top}" width="{W}" height="{GROUND-top}" fill="{col}"/>'
    if far == 'tunnel' or far == 'garage':
        s += f'<rect x="0" y="0" width="{W}" height="{GROUND}" fill="{sc["wall"]}"/>'
        for i in range(14):
            x = i * 100 - 20
            s += f'<rect x="{x}" y="{GROUND-210}" width="6" height="210" fill="#000" opacity=".35"/>'
        for i in range(0, W, 140):
            s += f'<rect x="{i}" y="{40 if far=="tunnel" else 30}" width="90" height="8" rx="4" fill="{sc["lamp"]}"/>'
    if far == 'sea':
        s += f'<rect x="0" y="{GROUND-70}" width="{W}" height="70" fill="{sc["sea"]}"/>'
        for i in range(40):
            y = GROUND - 70 + r.uniform(3, 66)
            s += f'<rect x="{r.uniform(300,900):.0f}" y="{y:.0f}" width="{r.uniform(20,120):.0f}" height="2" fill="#ffd9a0" opacity="{r.uniform(.2,.6):.2f}"/>'
    # street lights / bokeh
    for i in range(sc.get('bokeh', 0)):
        x, y = r.uniform(0, W), r.uniform(GROUND - 230, GROUND - 40)
        col = r.choice(sc['bokehc'])
        s += f'<circle cx="{x:.0f}" cy="{y:.0f}" r="{r.uniform(5,18):.0f}" fill="{col}" opacity="{r.uniform(.25,.75):.2f}"/>'
    # road
    s += f'<rect x="0" y="{GROUND}" width="{W}" height="{H-GROUND}" fill="url(#gRoad)"/>'
    s += f'<rect x="0" y="{GROUND}" width="{W}" height="2" fill="#fff" opacity=".12"/>'
    if sc.get('lanes', True):
        for i in range(-1, 9):
            s += f'<rect x="{i*170+40}" y="{H-36}" width="100" height="5" fill="#e8e2d0" opacity=".55"/>'
    # light streaks (they get motion-blurred later)
    for i in range(sc.get('streaks', 0)):
        y = r.uniform(GROUND - 120, GROUND + 6)
        col = r.choice(sc['streakc'])
        s += f'<rect x="{r.uniform(-100,W):.0f}" y="{y:.0f}" width="{r.uniform(120,420):.0f}" height="{r.uniform(2,5):.1f}" rx="2" fill="{col}" opacity="{r.uniform(.4,.95):.2f}"/>'
    return s

SCENES = {
 'citynight': dict(sky=[(0, '#05060f'), (.55, '#1a1440'), (1, '#3a1d4f')], far='city', layers=[('#0d0c1e', 330, 220), ('#08070f', 380, 170)], wincol=['#ffd27a', '#ffb347', '#a8d8ff'], bokeh=26, bokehc=['#ff9d3c', '#ffd27a', '#ff4f6a', '#6ab0ff'], road=('#15121f', '#050408'), streaks=26, streakc=['#ff8c2a', '#ff4a2a', '#ffd27a'], wet=0.6, stars=False, accent='#ff8c3a'),
 'desert': dict(sky=[(0, '#1d1b3a'), (.45, '#a8475a'), (.8, '#ff9a52'), (1, '#ffd08a')], sun=(930, 400, 240), sunc='#ffd9a0', far='mesas', layers=[('#5a2b3a', 380, -90), ('#2a1420', 410, -40)], road=('#2a1a1c', '#0b0708'), streaks=10, streakc=['#ffb066'], wet=0.25, accent='#ffad5c'),
 'alpine': dict(sky=[(0, '#0a1430'), (.6, '#33507e'), (1, '#9bb4d8')], far='mountains', layers=[('#3d5378', 260, 90), ('#22324f', 330, 60), ('#111a2b', 390, 30)], road=('#1a1e26', '#07080b'), streaks=8, streakc=['#cfe3ff'], wet=0.35, stars=True, accent='#9cc4ff'),
 'neon': dict(sky=[(0, '#090514'), (.6, '#1c0b2e'), (1, '#2b0d3a')], far='neon', layers=[('#120a1f', 340, 230), ('#0a0612', 390, 170)], wincol=['#ff4fd8', '#4ff2ff', '#ffe14f'], neon=['#ff3fd0', '#3ff0ff', '#a14fff', '#ff6b3f'], bokeh=30, bokehc=['#ff3fd0', '#3ff0ff', '#a14fff'], road=('#1a0f24', '#050308'), streaks=22, streakc=['#ff3fd0', '#3ff0ff'], wet=0.75, lit=0.35, accent='#ff4fd8'),
 'rain': dict(sky=[(0, '#0d1218'), (.6, '#243140'), (1, '#4b5d6e')], far='city', layers=[('#1e2833', 320, 230), ('#121a22', 380, 160)], wincol=['#ffe2a6', '#cfe8ff'], lit=0.2, bokeh=34, bokehc=['#ffcc77', '#ff5544', '#9fd2ff'], road=('#1c242d', '#06090c'), streaks=18, streakc=['#ffcc77', '#ff5544'], wet=0.85, accent='#9fd2ff'),
 'highway': dict(sky=[(0, '#020409'), (.7, '#0d1b33'), (1, '#1f3354')], far='hills', layers=[('#0b1322', 380, 40)], bokeh=14, bokehc=['#ffb547', '#ff6a3a'], road=('#121722', '#040507'), streaks=34, streakc=['#ffb547', '#ff3a2a', '#ffffff'], wet=0.4, stars=True, accent='#ffb547'),
 'forest': dict(sky=[(0, '#2d3b4a'), (.6, '#c9a98a'), (1, '#f3d6a8')], sun=(260, 360, 220), sunc='#ffe7b8', far='trees', layers=[('#384a40', 400, 230), ('#1d2b24', 420, 170)], road=('#5a4a3a', '#231c15'), lanes=False, streaks=0, wet=0.05, accent='#ffd58a'),
 'garage': dict(sky=[(0, '#101114'), (1, '#1c1d22')], far='garage', wall='#1a1b20', lamp='#e8f1ff', road=('#2a2b30', '#0c0c0e'), lanes=True, streaks=6, streakc=['#e8f1ff'], wet=0.5, accent='#e8f1ff'),
 'sea': dict(sky=[(0, '#2b3a6b'), (.5, '#c46b8a'), (.85, '#ffb38a'), (1, '#ffd9a6')], sun=(640, 362, 200), sunc='#ffe3b0', far='sea', sea='#3a3f70', road=('#3a2f3a', '#120d12'), streaks=4, streakc=['#ffd9a6'], wet=0.3, accent='#ffc08a'),
 'port': dict(sky=[(0, '#05070a'), (.7, '#1a1a20'), (1, '#3a2a1a')], far='port', layers=[('#14171d', 380, 120)], wincol=['#ffae42'], lit=0.15, bokeh=22, bokehc=['#ff9a2e', '#ffc86a'], road=('#1d1a16', '#060505'), streaks=10, streakc=['#ff9a2e'], wet=0.55, accent='#ff9a2e'),
 'tunnel': dict(sky=[(0, '#08080a'), (1, '#15151a')], far='tunnel', wall='#121216', lamp='#ffb347', road=('#1c1a18', '#050505'), streaks=40, streakc=['#ffb347', '#ffd9a0', '#ff4a2a'], wet=0.45, accent='#ffb347'),
 'coast': dict(sky=[(0, '#132a4a'), (.55, '#e0785a'), (1, '#ffcf8a')], sun=(1020, 380, 230), sunc='#ffe0a6', far='hills', layers=[('#3a2a3a', 390, 50)], road=('#2a2226', '#0a0809'), streaks=8, streakc=['#ffd0a0'], wet=0.3, accent='#ffb070'),
}

# engine → (car, scene, paint rgb, rim gradient, caliper)
SILVER = ('#f4f6f8', '#8c939c', '#3a3e44'); BLACKR = ('#5a5d63', '#1b1c20', '#0a0a0b'); GOLD = ('#ffe7a0', '#c99a3a', '#6a4a14'); BRONZE = ('#e8c49a', '#8a5a34', '#3a2414')
ART = {
 'i6diesel': ('pickup', 'port', (28, 28, 30), BLACKR, '#d02a2a'),
 'i3': ('city', 'sea', (40, 160, 150), SILVER, '#2a2a2a'),
 'i4': ('hatch', 'garage', (190, 20, 26), BLACKR, '#e8e8e8'),
 'i5': ('rally', 'forest', (20, 70, 170), GOLD, '#d02a2a'),
 'i6': ('sedan', 'highway', (52, 56, 64), SILVER, '#2a6bff'),
 'boxer4': ('rally', 'forest', (14, 50, 140), GOLD, '#d8d8d8'),
 'flat6': ('coupe', 'alpine', (170, 174, 180), BLACKR, '#ffd21f'),
 'v6': ('coupe', 'neon', (236, 236, 240), BLACKR, '#ff2a6a'),
 'v6tt': ('gt', 'coast', (14, 70, 50), BRONZE, '#ffcc00'),
 'v8cross': ('muscle', 'desert', (170, 18, 20), BLACKR, '#e8e8e8'),
 'v8flat': ('super', 'citynight', (18, 40, 140), BLACKR, '#ff2a2a'),
 'v8tt': ('gt', 'tunnel', (22, 22, 26), BLACKR, '#ff2a2a'),
 'v10': ('super', 'desert', (150, 190, 20), BLACKR, '#1a1a1a'),
 'v12': ('gt', 'alpine', (110, 10, 24), SILVER, '#c8c8c8'),
 'rotary2': ('coupe', 'rain', (110, 60, 170), BRONZE, '#ffd21f'),
 'vtwin': ('bike', 'tunnel', (20, 20, 22), BLACKR, '#ff2a2a'),
}

def compose(eng):
    kind, scene, paint, rim, cal = ART[eng]
    sc = SCENES[scene]
    acc = sc['accent']
    bg = f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}">' + scene_svg(sc, hash(eng) % 9999) + '</svg>'
    if kind == 'bike':
        inner = bike_svg(paint, rim, cal, acc)
        tx, ts = 400, 0.72
        exx, exy = 770, 148
    else:
        inner = car_svg(kind, paint, rim, cal, acc)
        ts = 1.0
        xs = [x for x, y in CARS[kind]['top']]
        tx = 770 - (min(xs) + max(xs)) / 2 * ts
        exx, exy = CARS[kind]['ex']
    ty = GROUND - 300 * ts
    car = f'<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}"><g transform="translate({tx} {ty:.1f}) scale({ts})">' + inner + '</g></svg>'
    ex = (tx + (exx + 6) * ts, ty + exy * ts)
    return bg, car, ex, sc

if __name__ == '__main__':
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    meta = {}
    for eng in ART:
        bg, car, ex, sc = compose(eng)
        open(f'{out}/{eng}-bg.svg', 'w').write(bg)
        open(f'{out}/{eng}-car.svg', 'w').write(car)
        meta[eng] = {'ex': [round(ex[0]), round(ex[1])], 'wet': sc.get('wet', 0.3), 'accent': sc['accent'], 'scene': ART[eng][1]}
    json.dump(meta, open(f'{out}/meta.json', 'w'), indent=1)
    print('svgs', len(meta))
