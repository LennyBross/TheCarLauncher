import cv2, numpy as np, json, sys, os
src, out = sys.argv[1], sys.argv[2]; os.makedirs(out, exist_ok=True)
meta = json.load(open('svg/meta.json'))
G = 430
for eng, m in meta.items():
    bg = cv2.imread(f'{src}/{eng}-bg.png', cv2.IMREAD_UNCHANGED)[:, :, :3].astype(np.float32) / 255
    car = cv2.imread(f'{src}/{eng}-car.png', cv2.IMREAD_UNCHANGED).astype(np.float32) / 255
    H, W = bg.shape[:2]
    # 1. scene: depth of field + motion: horizontal smear, stronger towards the top (far away)
    k = np.zeros((1, 61), np.float32); k[0, :] = 1 / 61
    smear = cv2.filter2D(bg, -1, k)
    soft = cv2.GaussianBlur(bg, (0, 0), 2.2)
    bg = soft * 0.35 + smear * 0.65
    # 2. car alpha, contact shadow
    a = car[:, :, 3:4]; rgb = car[:, :, :3]
    ys, xs = np.where(a[:, :, 0] > 0.5)
    x0, x1 = xs.min(), xs.max()
    sh = np.zeros((H, W), np.float32)
    cv2.ellipse(sh, ((x0 + x1) // 2, G - 2), ((x1 - x0) // 2 + 10, 14), 0, 0, 360, 1, -1)
    sh = cv2.GaussianBlur(sh, (0, 0), 9)
    bg *= (1 - 0.75 * sh[:, :, None])
    # 3. reflection on the road (wet = stronger), faded and smeared vertically
    wet = m['wet']
    if wet > 0.05:
        fl = car[::-1].copy()
        shift = H - 2 * G   # flip about the ground line
        M = np.float32([[1, 0, 0], [0, 1, -shift]])
        fl = cv2.warpAffine(fl, M, (W, H))
        fl = cv2.GaussianBlur(fl, (0, 0), sigmaX=1.5, sigmaY=4)
        ramp = np.clip(1 - (np.arange(H) - G) / 90.0, 0, 1)[:, None, None]
        ramp[:G] = 0; ramp = ramp.astype(np.float32)
        ra = fl[:, :, 3:4] * ramp * (0.22 + 0.45 * wet)
        bg = bg * (1 - ra) + fl[:, :, :3] * ra
    # 4. car over scene
    img = (bg * (1 - a) + rgb * a).astype(np.float32)
    # 5. bloom: lights, windows, sun
    lum = cv2.cvtColor(img, cv2.COLOR_BGR2GRAY)
    hot = img * (np.clip((lum - 0.72) / 0.28, 0, 1)[:, :, None])
    bl = cv2.GaussianBlur(hot, (0, 0), 7) * 0.9 + cv2.GaussianBlur(hot, (0, 0), 26) * 0.9
    img = 1 - (1 - img) * (1 - np.clip(bl, 0, 1))
    # tail light / head light glow even if not above the threshold
    red = np.clip((rgb[:, :, 2] - rgb[:, :, 1] - 0.5) * 3, 0, 1) * a[:, :, 0]
    rg = cv2.GaussianBlur(red, (0, 0), 14)
    img[:, :, 2] = 1 - (1 - img[:, :, 2]) * (1 - np.clip(rg * 1.4, 0, 1))
    img[:, :, 1] = 1 - (1 - img[:, :, 1]) * (1 - np.clip(rg * 0.25, 0, 1))
    # 6. grade: slight contrast, vignette, grain
    img = np.clip((img - 0.5) * 1.08 + 0.5, 0, 1)
    yy, xx = np.mgrid[0:H, 0:W]
    v = 1 - 0.55 * (((xx - W * 0.55) / (W * 0.75)) ** 2 + ((yy - H * 0.55) / (H * 0.9)) ** 2)
    img *= np.clip(v, 0.25, 1)[:, :, None]
    rng = np.random.default_rng(7)
    img += rng.normal(0, 0.012, img.shape).astype(np.float32)
    o = (np.clip(img, 0, 1) * 255).astype(np.uint8)
    from PIL import Image
    Image.fromarray(cv2.cvtColor(o, cv2.COLOR_BGR2RGB)).save(f'{out}/{eng}.webp', quality=80, method=5)
print('ok')
