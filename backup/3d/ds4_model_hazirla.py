import json, struct, sys, numpy as np
src, dst = sys.argv[1], sys.argv[2]
CELL = float(sys.argv[5]) if len(sys.argv) > 5 else 0
d = open(src, 'rb').read()
L = struct.unpack('<I', d[12:16])[0]; j = json.loads(d[20:20+L])
bin0 = 20 + L + 8; B = d[bin0:]
CT = {5126: np.float32, 5125: np.uint32, 5123: np.uint16, 5121: np.uint8}
NC = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3}
def acc(i):
    a = j['accessors'][i]; bv = j['bufferViews'][a['bufferView']]
    n = NC[a['type']]; dt = CT[a['componentType']]
    off = bv.get('byteOffset', 0) + a.get('byteOffset', 0)
    stride = bv.get('byteStride')
    isz = np.dtype(dt).itemsize * n
    if stride and stride != isz:
        raw = np.frombuffer(B, np.uint8, a['count'] * stride, off).reshape(-1, stride)[:, :isz]
        return np.frombuffer(raw.tobytes(), dt).reshape(-1, n) if n > 1 else np.frombuffer(raw.tobytes(), dt)
    arr = np.frombuffer(B, dt, a['count'] * n, off)
    return arr.reshape(-1, n) if n > 1 else arr
mats = j['materials']; name = {i: m['name'] for i, m in enumerate(mats)}
mid = {m['name']: i for i, m in enumerate(mats)}
out = {}   # material index -> list of (P, N) triangle arrays
stats = {}
cab_lo = np.array([-72, 70, -150]); cab_hi = np.array([72, 140, 90])
for p in j['meshes'][0]['primitives']:
    m = p['material']; nm = name[m]
    if nm == 'Material__4.080': stats['EU stars removed'] = 1; continue
    if nm.startswith('interior'): stats['interior dropped'] = stats.get('interior dropped', 0) + 1; continue
    P = acc(p['attributes']['POSITION']).astype(np.float64); N = acc(p['attributes']['NORMAL']).astype(np.float64)
    I = acc(p['indices']).astype(np.int64).reshape(-1, 3)
    tp = P[I]; tn = N[I]                       # (t,3,3)
    c = tp.mean(axis=1)
    if nm in ('black.137', 'chrome.138', 'mattemetal.043'):
        inside = np.all((c > cab_lo) & (c < cab_hi), axis=1)
        stats['cabin dropped ' + nm] = int(inside.sum())
        tp, tn, c = tp[~inside], tn[~inside], c[~inside]
    if nm == 'Material__2.080':              # plate text: the rear one reads backwards, mirror it about its own centre
        rear = c[:, 2] < 0
        cx = (tp[rear][:, :, 0].min() + tp[rear][:, :, 0].max()) / 2
        tp[rear, :, 0] = 2 * cx - tp[rear, :, 0]; tn[rear, :, 0] *= -1
        tp[rear] = tp[rear][:, ::-1]; tn[rear] = tn[rear][:, ::-1]
        stats['plate text mirrored'] = int(rear.sum())
    if nm == 'dark_tinted_glass':            # windows -> opaque black; the lamp lenses keep their tint
        win = c[:, 1] > 98
        stats['window triangles'] = int(win.sum())
        out.setdefault('WIN', []).append((tp[win], tn[win])); tp, tn = tp[~win], tn[~win]
    if nm == 'Material__1.080':              # "PA" on the blue strip goes (a Turkish "TR" is added below)
        nr0 = np.array([0, 0.29, -0.96]); nr0 = nr0 / np.linalg.norm(nr0)
        fpa = (c[:, 2] > 214.715) & (c[:, 0] < -20.7) & (c[:, 0] > -25.6)
        rpa = (c[:, 2] < 0) & (c[:, 0] > 20.7) & (c[:, 0] < 25.6) & (((c - np.array([0, 82.04, -208.29])) @ nr0) > 0.01)
        keep = ~(fpa | rpa); stats['PA removed'] = int((~keep).sum())
        tp, tn = tp[keep], tn[keep]
    if nm == 'black.137':                     # roof spoiler: black -> body white
        sp = (c[:, 1] > float(sys.argv[3])) & (c[:, 2] < float(sys.argv[4])) & ~((np.abs(c[:, 0]) < 10) & (c[:, 1] > 150))
        stats['spoiler -> white'] = int(sp.sum())
        w = mid['white_body_and_spoiler']
        out.setdefault(w, []).append((tp[sp], tn[sp])); tp, tn = tp[~sp], tn[~sp]
    out.setdefault(m, []).append((tp, tn))
# Turkish plates: white "TR" on the blue strip (no EU stars)
def tr_letters():
    w, h, st, gap = 1.19, 2.12, 0.36, 0.35
    T = [[(0, h - st), (w, h - st), (w, h), (0, h)], [((w - st) / 2, 0), ((w + st) / 2, 0), ((w + st) / 2, h - st), ((w - st) / 2, h - st)]]
    o = w + gap; r = w * 0.9
    R = [[(o, 0), (o + st, 0), (o + st, h), (o, h)], [(o, h - st), (o + r, h - st), (o + r, h), (o, h)],
         [(o, h / 2 - st / 2), (o + r, h / 2 - st / 2), (o + r, h / 2 + st / 2), (o, h / 2 + st / 2)],
         [(o + r - st, h / 2), (o + r, h / 2), (o + r, h - st / 2), (o + r - st, h - st / 2)],
         [(o + w * 0.35, h / 2 - st / 2), (o + w * 0.35 + st * 1.2, h / 2 - st / 2), (o + w, 0), (o + w - st * 1.2, 0)]]
    return T + R, 2 * w + gap
quads, tw = tr_letters()
def plate_tris(mapper, nrm):
    P = []; N = []
    for q in quads:
        a, b, c2, dd = [mapper(u, v) for u, v in q]
        P += [[a, b, c2], [a, c2, dd]]; N += [[nrm] * 3] * 2
    return np.array(P), np.array(N)
bw, bh = 25.7 - 20.61, 10.4
u0, v0 = 1.25, 1.49
# front: viewer looks toward -z, right = +x, band x -25.7..-20.61, y 50.8..61.2, z 214.71
fp, fn = plate_tris(lambda u, v: [-25.7 + u0 + u, 50.8 + v0 + v, 214.745], [0, 0, 1])
# rear: viewer looks toward +z, right = -x, band x 25.7..20.61, tilted: z = -208.29 + (y - 82.04) * 0.2992
nr = np.array([0, 0.29, -0.96]); nr = nr / np.linalg.norm(nr)
def rmap(u, v):
    y = 82.04 + (v0 + v) * (9.96 / 10.4); z = -208.29 + (y - 82.04) * 0.2992
    return (np.array([25.7 - u0 - u, y, z]) + nr * 0.03).tolist()
rp, rn = plate_tris(rmap, nr.tolist())
out.setdefault(mid['Material__1.080'], []).append((np.concatenate([fp, rp]), np.concatenate([fn, rn])))
stats['TR letters'] = len(fp) + len(rp)
# glass: opaque black, glossy
g = {'name': 'black_windows', 'doubleSided': True}
mats.append(g); out[len(mats) - 1] = out.pop('WIN')
g['extensions'] = {'KHR_materials_specular': {'specularFactor': 0.5}}
g['pbrMetallicRoughness'] = {'baseColorFactor': [0.008, 0.008, 0.009, 1], 'metallicFactor': 0, 'roughnessFactor': 0.08}
# rebuild: one primitive per material, shared vertices welded, no UVs (the model has no textures)
buf = bytearray(); views = []; accs = []; prims = []
def add(arr, target, ctype, typ, mm=False, stride=None, norm=False, count=None):
    while len(buf) % 4: buf.append(0)
    off = len(buf); b = arr.tobytes(); buf.extend(b)
    v = {'buffer': 0, 'byteOffset': off, 'byteLength': len(b), 'target': target}
    if stride: v['byteStride'] = stride
    views.append(v)
    a = {'bufferView': len(views) - 1, 'componentType': ctype, 'count': count or len(arr), 'type': typ}
    if norm: a['normalized'] = True
    if mm: a['min'] = arr.min(0).tolist(); a['max'] = arr.max(0).tolist()
    accs.append(a); return len(accs) - 1
used = sorted(out)
allp = np.concatenate([a.reshape(-1, 3) for m in out for a, _ in out[m] if len(a)])
lo, hi = allp.min(0), allp.max(0); ctr = (lo + hi) / 2; SC = float((hi - lo).max() / 65000)
for m in used:
    tp = np.concatenate([a for a, _ in out[m]]); tn = np.concatenate([b for _, b in out[m]])
    if len(tp) == 0: continue
    v = np.concatenate([tp.reshape(-1, 3), tn.reshape(-1, 3)], 1).astype(np.float32)
    q = np.round(v * 1000).astype(np.int64)
    _, first, inv = np.unique(q, axis=0, return_index=True, return_inverse=True)
    verts = v[first]; idx = inv.reshape(-1)
    nmx = name.get(m, 'black_windows') if isinstance(m, int) else 'x'
    cell = 0 if CELL <= 0 else {'white_body_and_spoiler': 1.6, 'black.137': 2.0, 'chrome.138': 1.6, 'gunmetal_rims': 2.2, 'tire.138': 2.5,
            'black_windows': 3.0, 'dark_tinted_glass': 1.5, 'mattemetal.043': 3.0, 'brakedisk.087': 3.0, 'mirror.132': 1.0}.get(nmx, 0)
    if cell > 0:   # vertex clustering: merge vertices in the same small cube with a similar normal
        nb = np.round(verts[:, 3:] / np.maximum(np.linalg.norm(verts[:, 3:], axis=1, keepdims=True), 1e-9) * 1.5)
        key = np.concatenate([np.floor(verts[:, :3] / cell), nb], 1).astype(np.int64)
        _, cl = np.unique(key, axis=0, return_inverse=True); cl = cl.reshape(-1)
        k = cl.max() + 1
        sp = np.zeros((k, 3)); sn = np.zeros((k, 3)); cnt = np.zeros(k)
        np.add.at(sp, cl, verts[:, :3]); np.add.at(sn, cl, verts[:, 3:]); np.add.at(cnt, cl, 1)
        verts = np.concatenate([sp / cnt[:, None], sn / np.maximum(np.linalg.norm(sn, axis=1, keepdims=True), 1e-9)], 1).astype(np.float32)
        t = cl[idx].reshape(-1, 3)
        t = t[(t[:, 0] != t[:, 1]) & (t[:, 1] != t[:, 2]) & (t[:, 0] != t[:, 2])]
        srt = np.sort(t, 1); _, ui = np.unique(srt, axis=0, return_index=True); t = t[np.sort(ui)]
        used = np.unique(t); remap = np.full(k, -1); remap[used] = np.arange(len(used))
        verts = verts[used]; idx = remap[t].reshape(-1)
        stats['tris ' + str(m)] = len(t)
    idx = idx.astype(np.uint16 if len(verts) < 65536 else np.uint32)
    qp = np.zeros((len(verts), 4), np.int16); qp[:, :3] = np.round((verts[:, :3] - ctr) / SC)
    pa = add(qp, 34962, 5122, 'VEC3', stride=8, count=len(verts))
    accs[pa]['min'] = qp[:, :3].min(0).tolist(); accs[pa]['max'] = qp[:, :3].max(0).tolist()
    nn = verts[:, 3:] / np.maximum(np.linalg.norm(verts[:, 3:], axis=1, keepdims=True), 1e-9)
    qn = np.zeros((len(verts), 4), np.int8); qn[:, :3] = np.round(nn * 127)
    na = add(qn, 34962, 5120, 'VEC3', stride=4, norm=True, count=len(verts))
    ia = add(idx, 34963, 5123 if idx.dtype == np.uint16 else 5125, 'SCALAR')
    prims.append({'attributes': {'POSITION': pa, 'NORMAL': na}, 'indices': ia, 'material': m, 'mode': 4})
mi = {}
newmats = []
for p in prims:
    if p['material'] not in mi: mi[p['material']] = len(newmats); newmats.append(mats[p['material']])
    p['material'] = mi[p['material']]
APP = len(sys.argv) > 6 and sys.argv[6] == 'app'
ext = sorted({k for m in newmats for k in m.get('extensions', {})} | {'KHR_mesh_quantization'})
node = dict(j['nodes'][0]); node['translation'] = ctr.tolist(); node['scale'] = [SC, SC, SC]
if APP:   # MyDS's 3D pages expect metres, the car's front along +X, and the material names of the old model
    rc = np.array([ctr[2], ctr[1], -ctr[0]]) * 0.01
    node['translation'] = rc.tolist(); node['rotation'] = [0, 0.7071067811865476, 0, 0.7071067811865476]; node['scale'] = [SC * 0.01] * 3
    for mm in newmats:
        mm.get('extensions', {}).pop('KHR_materials_transmission', None)   # opaque paint, no costly transmission pass on the unit's GPU
        if not mm.get('extensions'): mm.pop('extensions', None)
        if mm['name'] == 'white_body_and_spoiler': mm['name'] = 'body'
        if mm['name'] == 'black_windows': mm['name'] = 'window_black'
    ext = sorted({k for m in newmats for k in m.get('extensions', {})} | {'KHR_mesh_quantization'})
nj = {'asset': j['asset'], 'scene': 0, 'scenes': [{'nodes': [0]}], 'nodes': [node], 'extensionsRequired': ['KHR_mesh_quantization'], 'meshes': [{'name': j['meshes'][0].get('name', 'DS4'), 'primitives': prims}],
      'materials': newmats, 'accessors': accs, 'bufferViews': views, 'buffers': [{'byteLength': len(buf)}]}
if ext: nj['extensionsUsed'] = ext
js = json.dumps(nj, separators=(',', ':')).encode()
while len(js) % 4: js += b' '
while len(buf) % 4: buf.append(0)
tot = 12 + 8 + len(js) + 8 + len(buf)
with open(dst, 'wb') as f:
    f.write(struct.pack('<III', 0x46546C67, 2, tot)); f.write(struct.pack('<II', len(js), 0x4E4F534A)); f.write(js)
    f.write(struct.pack('<II', len(buf), 0x004E4942)); f.write(buf)
print(json.dumps(stats, ensure_ascii=False, indent=0)); print('size', len(d), '->', tot)
