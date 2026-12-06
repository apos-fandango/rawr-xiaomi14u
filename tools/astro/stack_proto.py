"""Two-stack merge prototype (see astro_proto.py for credits)."""
import sys, os, time, numpy as np, cv2
from astro_proto import load_half, luma, detect_stars, match

def clipped_stack(stk, k=2.5):
    # winsorized-style: per-pixel median + MAD clip, then mean of survivors (Siril's sigma clipping, simplified)
    med = np.median(stk, 0)
    mad = np.median(np.abs(stk - med), 0) * 1.4826 + 1e-6
    keep = np.abs(stk - med) <= k * mad
    n = keep.sum(0).clip(1)
    mean = (stk * keep).sum(0) / n
    var = ((stk - mean) ** 2 * keep).sum(0) / n
    return mean, var, n

def render(rgb, wb, gain=1.0, out=None):
    x = rgb * wb[None, None, :] * gain
    x = np.clip(x, 0, 1)
    # simple display curve: asinh stretch like astro tools
    s = 40.0
    y = np.arcsinh(x * s) / np.arcsinh(s)
    return (np.clip(y, 0, 1) ** (1 / 1.1) * 255).astype(np.uint8)[..., ::-1]

files = sys.argv[1:]
frames, stars, wbs = [], [], []
for f in files:
    rgb, wb = load_half(f); frames.append(rgb); wbs.append(wb)
    st, _ = detect_stars(luma(rgb)); stars.append(st)
ref = len(files) // 2
h, w, _ = frames[0].shape
t = time.time()
warped = []
for i, fr in enumerate(frames):
    if i == ref:
        warped.append(fr); continue
    m, n, r = match(stars[i], stars[ref])
    warped.append(cv2.warpAffine(fr, m.astype(np.float32), (w, h), flags=cv2.INTER_LINEAR, borderMode=cv2.BORDER_REFLECT))
sky_stk = np.stack(warped); gnd_stk = np.stack(frames)
sky, sky_var, sky_n = clipped_stack(sky_stk)
gnd, gnd_var, gnd_n = clipped_stack(gnd_stk)
print('stacks %.1fs' % (time.time() - t))
# 1) where the sky is: stars that follow the sky's motion in most frames (lamps on the ground don't)
from scipy.spatial import cKDTree
ref_st = stars[ref][:, :2]
votes = np.zeros(len(ref_st))
for i in range(len(files)):
    if i == ref: continue
    m, n, r = match(stars[i], stars[ref])
    moved = stars[i][:, :2] @ m[:, :2].T + m[:, 2]
    d, j = cKDTree(moved).query(ref_st, 1)
    votes += d < 1.5
sky_stars = ref_st[votes >= (len(files) - 1) * 0.6]
print('sky stars', len(sky_stars), 'of', len(ref_st))
dens = np.zeros((h, w), np.float32)
for x, y in sky_stars:
    dens[int(round(y)), int(round(x))] = 1
r = 60  # ~ the gap between stars in a sparse sky
dens = cv2.dilate(dens, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (2*r+1, 2*r+1)))
dens = cv2.morphologyEx(dens, cv2.MORPH_CLOSE, cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (4*r+1, 4*r+1)))
prior = cv2.GaussianBlur(dens, (0, 0), r / 2)
# 2) at the edge: which stack holds still (spread before clipping, so a passing star still counts)
raw_var = lambda stk: luma(stk.var(0))
lv_s = cv2.GaussianBlur(raw_var(sky_stk), (0, 0), 3)
lv_g = cv2.GaussianBlur(raw_var(gnd_stk), (0, 0), 3)
ratio = np.log((lv_g + 1e-9) / (lv_s + 1e-9))
pr = np.clip(prior, 1e-3, 1 - 1e-3)
logit = 2.0 * np.log(pr / (1 - pr)) + 2.0 * ratio
coarse = (1 / (1 + np.exp(-logit))).astype(np.float32)
# edge-aware refine (guided filter, He et al.): the mask follows the silhouette edges of the ground stack
def guided(I, p, r, eps):
    box = lambda x: cv2.boxFilter(x, -1, (2*r+1, 2*r+1))
    mI, mp = box(I), box(p)
    a = (box(I*p) - mI*mp) / (box(I*I) - mI*mI + eps)
    b = mp - a*mI
    return box(a)*I + box(b)
G = luma(gnd); G = np.sqrt(np.clip(G / np.percentile(G, 99.5), 0, 1)).astype(np.float32)
mask = np.clip(guided(G, coarse, 12, 1e-3), 0, 1).astype(np.float32)
# 3) ghosts: where the two stacks disagree by more than the noise, something on the ground moved against the
#    stars (branches, roof edges) -> the fixed stack, except at the sky's own stars (which the fixed stack loses)
Ls, Lg = cv2.GaussianBlur(luma(sky), (0, 0), 1.5), cv2.GaussianBlur(luma(gnd), (0, 0), 1.5)
dd = Lg - Ls
nsig = 1.4826 * np.median(np.abs(dd - np.median(dd)))
starmask = np.zeros((h, w), np.uint8)
for x, y in sky_stars:
    cv2.circle(starmask, (int(round(x)), int(round(y))), 6, 1, -1)
# fainter sky stars too: bright compact spots in the sky stack
resid = luma(sky) - cv2.GaussianBlur(luma(sky), (0, 0), 4)
starmask |= (resid > 6 * nsig).astype(np.uint8)
starmask = cv2.dilate(starmask, np.ones((5, 5), np.uint8))
ghost = np.clip((np.abs(dd) / nsig - 4) / 4, 0, 1) * (1 - starmask)
ghost = cv2.dilate(ghost.astype(np.float32), np.ones((5, 5), np.uint8))
ghost = cv2.GaussianBlur(ghost, (0, 0), 3)
mask = np.clip(mask * (1 - ghost), 0, 1)
print('ghost px %.3f%%' % (100 * (ghost > 0.5).mean()))
cv2.imwrite('out/prior.png', (prior * 255).astype(np.uint8))
merged = sky * mask[..., None] + gnd * (1 - mask[..., None])
wb = wbs[ref]
o = 'out'; os.makedirs(o, exist_ok=True)
for name, img in [('single', frames[ref]), ('sky_only', sky), ('ground_only', gnd), ('merged', merged)]:
    cv2.imwrite(f'{o}/{name}.png', render(img, wb, gain=3.0))
cv2.imwrite(f'{o}/mask.png', (mask * 255).astype(np.uint8))
np.save(f'{o}/merged.npy', merged.astype(np.float32)); np.save(f'{o}/mask.npy', mask)
# noise in a sky patch (std of luma after removing smooth background), single vs merged
def patch_noise(img, y0, x0, s=200):
    L = luma(img)[y0:y0+s, x0:x0+s]
    return float(np.std(L - cv2.GaussianBlur(L, (0, 0), 10)))
print('mask mean %.2f' % mask.mean())
