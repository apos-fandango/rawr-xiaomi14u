"""Astro stacking prototype for Rawr X14U Night/Astro (reference implementation, desktop).

Ideas borrowed (credit):
- Star matching by triangle invariants + RANSAC: astroalign, Martin Beroiz et al., MIT
  (https://github.com/quatrope/astroalign, arXiv:1909.02946).
- Star detection on a background-subtracted image, sigma-clipped (winsorized) stacking: Siril, GPL-3.0
  (https://siril.org), same licence as this fork.
- Sky and ground stacked separately and joined: Sequator's "freeze ground" idea (closed source, idea only).
Samples: pixls.us thread 17204, CC-BY-SA 4.0 (Canon 700D raws), used for testing only.
"""
import itertools, sys, time
import numpy as np, cv2, rawpy
from scipy.spatial import cKDTree


# ---------- raw -> half-res linear RGB (2x2 CFA bins, RGGB) ----------
def load_half(path):
    with rawpy.imread(path) as r:
        raw = r.raw_image_visible.astype(np.float32)
        black = np.array(r.black_level_per_channel, np.float32)
        white = float(r.white_level)
        pat = r.raw_pattern
        wb = np.array(r.camera_whitebalance[:3], np.float32)
    h, w = raw.shape
    h -= h % 2; w -= w % 2
    raw = raw[:h, :w]
    planes = {}
    for dy in range(2):
        for dx in range(2):
            c = int(pat[dy, dx])
            p = (raw[dy::2, dx::2] - black[c]) / (white - black[c])
            planes.setdefault(c, []).append(p)
    # colour index: 0 R, 1 G, 2 B, 3 G2
    R = planes[0][0]; B = planes[2][0]
    G = (planes[1][0] + planes[3][0]) * 0.5
    rgb = np.stack([R, G, B], -1)
    return rgb, wb / wb[1]


def luma(rgb):
    return rgb[..., 0] * 0.25 + rgb[..., 1] * 0.5 + rgb[..., 2] * 0.25


# ---------- background + star detection ----------
def background(img, cell=32):
    h, w = img.shape
    sh, sw = h // cell, w // cell
    small = img[:sh * cell, :sw * cell].reshape(sh, cell, sw, cell)
    med = np.median(small.transpose(0, 2, 1, 3).reshape(sh, sw, -1), axis=2).astype(np.float32)
    med = cv2.medianBlur(med, 5)
    return cv2.resize(med, (w, h), interpolation=cv2.INTER_CUBIC)


def detect_stars(lum, max_stars=400, k=6.0):
    bg = background(lum)
    res = lum - bg
    mad = np.median(np.abs(res - np.median(res)))
    sigma = 1.4826 * mad
    sm = cv2.GaussianBlur(res, (0, 0), 1.0)
    dil = cv2.dilate(sm, np.ones((7, 7), np.uint8))
    peaks = (sm == dil) & (sm > k * sigma)
    ys, xs = np.nonzero(peaks)
    h, w = lum.shape
    keep = (ys > 4) & (xs > 4) & (ys < h - 5) & (xs < w - 5)
    ys, xs = ys[keep], xs[keep]
    out = []
    for y, x in zip(ys, xs):
        patch = res[y - 3:y + 4, x - 3:x + 4]
        p = np.clip(patch, 0, None)
        s = p.sum()
        if s <= 0:
            continue
        # roundness / size: reject extended things (lit ground, edges)
        yy, xx = np.mgrid[-3:4, -3:4]
        cy = (p * yy).sum() / s; cx = (p * xx).sum() / s
        m2 = (p * ((yy - cy) ** 2 + (xx - cx) ** 2)).sum() / s
        if m2 > 4.0:   # too spread
            continue
        if patch.min() > 0.5 * patch.max():  # flat plateau, not a point
            continue
        out.append((x + cx, y + cy, sm[y, x]))
    out.sort(key=lambda t: -t[2])
    return np.array(out[:max_stars], np.float64), sigma


# ---------- triangle invariants (astroalign) ----------
def invariants(pts, nn=5):
    tree = cKDTree(pts)
    k = min(nn, len(pts))
    _, idx = tree.query(pts, k)
    tris = set()
    for row in idx:
        for c in itertools.combinations(row, 3):
            tris.add(tuple(sorted(c)))
    tris = np.array(sorted(tris))
    a = pts[tris]
    sides = np.sort(np.stack([np.linalg.norm(a[:, 0] - a[:, 1], axis=1),
                              np.linalg.norm(a[:, 1] - a[:, 2], axis=1),
                              np.linalg.norm(a[:, 0] - a[:, 2], axis=1)], 1), 1)
    inv = np.stack([sides[:, 2] / sides[:, 1], sides[:, 1] / sides[:, 0]], 1)
    return inv, tris


def ordered(tri_pts):
    """Order a triangle's vertices by the side opposite them so matches correspond."""
    p = tri_pts
    d = lambda i, j: np.linalg.norm(p[i] - p[j])
    # vertex opposite shortest side first, etc. (sum of adjacent sides identifies vertices)
    s = [d(0, 1) + d(0, 2), d(1, 0) + d(1, 2), d(2, 0) + d(2, 1)]
    return p[np.argsort(s)]


def similarity(src, dst):
    m, _ = cv2.estimateAffinePartial2D(src.astype(np.float32), dst.astype(np.float32), method=cv2.LMEDS)
    return m


def apply(m, pts):
    return pts @ m[:, :2].T + m[:, 2]


def match(src, dst, nbright=60, tol=2.0):
    s, d = src[:nbright, :2], dst[:nbright, :2]
    inv_s, tri_s = invariants(s)
    inv_d, tri_d = invariants(d)
    tree = cKDTree(inv_d)
    dist, j = tree.query(inv_s, 1)
    cand = np.nonzero(dist < 0.03)[0]
    best, best_n = None, 0
    full_s, full_d = src[:, :2], dst[:, :2]
    dtree = cKDTree(full_d)
    for i in cand:
        ps = ordered(s[tri_s[i]]); pd = ordered(d[tri_d[j[i]]])
        m = cv2.getAffineTransform(ps.astype(np.float32), pd.astype(np.float32))
        # similarity check: reject shear / scale far from 1
        sc = np.sqrt(abs(np.linalg.det(m[:, :2])))
        if not 0.9 < sc < 1.1:
            continue
        dd, _ = dtree.query(apply(m, full_s), 1)
        n = int((dd < tol).sum())
        if n > best_n:
            best_n, best = n, m
    if best is None:
        return None, 0, None
    # refine on all inlier pairs (similarity, then affine)
    dd, jj = dtree.query(apply(best, full_s), 1)
    inl = dd < tol
    m = similarity(full_s[inl], full_d[jj[inl]])
    dd, jj = dtree.query(apply(m, full_s), 1)
    inl = dd < tol
    m, _ = cv2.estimateAffine2D(full_s[inl].astype(np.float32), full_d[jj[inl]].astype(np.float32),
                                method=cv2.LMEDS)
    res = np.linalg.norm(apply(m, full_s[inl]) - full_d[jj[inl]], axis=1)
    return m, int(inl.sum()), float(np.median(res))


if __name__ == '__main__':
    import glob, os
    files = sys.argv[1:]
    t0 = time.time()
    frames, stars = [], []
    for f in files:
        rgb, wb = load_half(f)
        L = luma(rgb)
        st, sig = detect_stars(L)
        frames.append(rgb); stars.append(st)
        print(os.path.basename(f), rgb.shape, 'stars', len(st), 'sigma %.5f' % sig, '%.1fs' % (time.time() - t0))
    ref = len(files) // 2
    for i, st in enumerate(stars):
        if i == ref:
            continue
        m, n, r = match(st, stars[ref])
        if m is None:
            print(i, 'NO MATCH'); continue
        ang = np.degrees(np.arctan2(m[1, 0], m[0, 0]))
        print(i, '->', ref, 'inliers', n, 'resid %.2fpx' % r, 'rot %.3f deg' % ang, 'shift', m[:, 2].round(1))
