# Engine-order tables from the Procedural Engine Sounds Dataset (Doerfler, CC BY-NC 4.0).
# For each engine set: mean order magnitudes (orders 0.5..12) per rpm bucket and load state,
# plus the noise floor in 4 bands. Own implementation (numpy), after the paper's idea of
# pitch-adaptive order tracking driven by the embedded rpm channel.
import numpy as np, wave, json, glob, os, sys
SRC = '/mnt/user-data/uploads/motor-sesleri'
ORD = np.arange(0.5, 12.01, 0.5)
RPM = np.arange(750, 7001, 250)
N, HOP, SR = 8192, 2048, 48000
win = np.hanning(N)
BANDS = [(60, 250), (250, 1000), (1000, 4000), (4000, 12000)]
def load(p):
    w = wave.open(p); d = np.frombuffer(w.readframes(w.getnframes()), dtype='<i2').reshape(-1, 4).astype(np.float32) / 32768
    return (d[:, 0] + d[:, 1]) / 2, d[:, 2] * 1e4, d[:, 3] * 1e3
out = {}
for s in 'ABCDEFGH':
    acc = {l: [[[] for _ in RPM] for __ in ORD] for l in (0, 1)}
    nacc = {l: [[[] for _ in RPM] for __ in BANDS] for l in (0, 1)}
    for p in sorted(glob.glob(f'{SRC}/00[1-5]_Engine-{s}.wav')):
        x, rpm, tq = load(p)
        freqs = np.fft.rfftfreq(N, 1 / SR)
        for i in range(0, len(x) - N, HOP):
            r = float(np.median(rpm[i:i + N])); t = float(np.median(tq[i:i + N]))
            if r < 600: continue
            if np.ptp(rpm[i:i + N]) > 150: continue          # rpm must be steady inside the window
            X = np.abs(np.fft.rfft(x[i:i + N] * win)) / (N / 4)
            f1 = r / 60.0
            bi = int(np.argmin(np.abs(RPM - r)))
            l = 1 if t > 25 else 0
            harm = np.zeros_like(X)
            for k, o in enumerate(ORD):
                f = o * f1; b = int(round(f / (SR / N)))
                if b < 2 or b + 2 >= len(X): continue
                m = X[b - 2:b + 3].max(); acc[l][k][bi].append(m); harm[b - 2:b + 3] = X[b - 2:b + 3]
            res = X - harm
            for k, (lo, hi) in enumerate(BANDS):
                sel = (freqs >= lo) & (freqs < hi); nacc[l][k][bi].append(float(np.sqrt(np.mean(res[sel] ** 2))))
    tab = {}
    for l in (0, 1):
        A = np.full((len(ORD), len(RPM)), np.nan); Nz = np.full((len(BANDS), len(RPM)), np.nan)
        for k in range(len(ORD)):
            for b in range(len(RPM)):
                if acc[l][k][b]: A[k, b] = np.median(acc[l][k][b])
        for k in range(len(BANDS)):
            for b in range(len(RPM)):
                if nacc[l][k][b]: Nz[k, b] = np.median(nacc[l][k][b])
        # fill empty rpm buckets by interpolation along rpm (log magnitude)
        for M in (A, Nz):
            for k in range(M.shape[0]):
                row = M[k]; ok = ~np.isnan(row)
                if ok.sum() >= 2: M[k] = np.exp(np.interp(RPM, RPM[ok], np.log(row[ok] + 1e-9)))
                elif ok.sum() == 1: M[k] = row[ok][0]
                else: M[k] = 1e-6
        tab['load' if l else 'coast'] = {'orders': A.round(6).tolist(), 'noise': Nz.round(6).tolist(),
                                          'covered': [int(len(acc[l][0][b]) > 0) for b in range(len(RPM))]}
    out[s] = tab
    print(s, 'covered load', sum(tab['load']['covered']), 'coast', sum(tab['coast']['covered']), 'of', len(RPM))
json.dump({'source': 'Procedural Engine Sounds Dataset — R. Doerfler (Zenodo 10.5281/zenodo.16883336), CC BY-NC 4.0; order tables computed by MyDS',
           'orders': ORD.tolist(), 'rpm': RPM.tolist(), 'bands': BANDS, 'engines': out}, open('/home/claude/esynth/orders.json', 'w'))
print('size', os.path.getsize('/home/claude/esynth/orders.json'))
