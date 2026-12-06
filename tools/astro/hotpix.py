"""Hot-pixel map from the run itself (Pixel Night Sight / Siril cosmetic-correction style).

A pixel is hot when, in (nearly) every frame, it stands far above the MEDIAN of its 8 same-colour neighbours
(2 px away on the Bayer grid) and those neighbours are much darker than it (isolated: a real point of light is
spread over several pixels by the lens). Median, not max: on the X14U hot pixels often come in same-colour pairs.
Correction: replace with the neighbours' median, ignoring neighbours that are hot themselves.
"""
import numpy as np, rawpy

OFFS = [(-2, -2), (-2, 0), (-2, 2), (0, -2), (0, 2), (2, -2), (2, 0), (2, 2)]


def load_bayer(path):
    with rawpy.imread(path) as r:
        a = r.raw_image_visible.astype(np.float32)
        bl = np.array(r.black_level_per_channel, np.float32).mean()
        wl = float(r.white_level)
    return a - bl, wl - bl


def neighbours(a):
    p = np.pad(a, 2, mode='reflect')
    h, w = a.shape
    return np.stack([p[2 + dy:2 + dy + h, 2 + dx:2 + dx + w] for dy, dx in OFFS])


def noise_sigma(a):
    d = a[:, 2:] - a[:, :-2]
    return float(np.median(np.abs(d - np.median(d))) * 1.4826 / np.sqrt(2))


def frame_candidates(a, k=8.0, isolation=0.5):
    nb = neighbours(a)
    med = np.median(nb, 0)
    r = a - med
    s = noise_sigma(a)
    # isolated: even the brightest neighbour is well below the pixel (pairs: allow one bright neighbour)
    second = np.sort(nb, 0)[-2]
    return (r > k * s) & (second - med < isolation * r), med


def hot_map(frames, need=0.8, **kw):
    votes = np.zeros(frames[0].shape, np.int16)
    for a in frames:
        c, _ = frame_candidates(a, **kw)
        votes += c
    return votes >= max(1, int(np.ceil(need * len(frames))))


def correct(a, hot):
    nb = neighbours(a)
    nh = neighbours(hot.astype(np.float32)) > 0.5
    nb = np.where(nh, np.nan, nb)
    med = np.nanmedian(nb, 0)
    med = np.where(np.isnan(med), np.median(neighbours(a), 0), med)
    return np.where(hot, med, a)


if __name__ == '__main__':
    import sys, glob
    files = sys.argv[1:]
    frames, fs = [], []
    for f in files:
        a, full = load_bayer(f)
        frames.append(a)
    hot = hot_map(frames)
    print('frames', len(frames), 'hot pixels', int(hot.sum()), '(%.0f ppm)' % (hot.mean() * 1e6))
    s = np.mean([noise_sigma(a) for a in frames])
    for i, a in enumerate(frames):
        c = correct(a, hot)
        before = int(((a - np.median(neighbours(a), 0)) > 10 * s).sum())
        after = int(((c - np.median(neighbours(c), 0)) > 10 * s).sum())
        print(f'frame {i}: >10σ spikes before {before}, after {after}')
