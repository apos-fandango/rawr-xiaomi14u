"""Hot-pixel map v2: per-frame residual vs same-colour neighbour median; temporal MEDIAN of the residual (ignores
one-frame spikes, which clipping handles); isolated from the 4 adjacent (other-colour) pixels so real points of
light, which the lens spreads over neighbours, are kept."""
import numpy as np
from hotpix import load_bayer, neighbours, noise_sigma, correct

ADJ = [(-1, 0), (1, 0), (0, -1), (0, 1)]

def residual(a):
    return a - np.median(neighbours(a), 0)

def shift(a, dy, dx):
    p = np.pad(a, 1, mode='reflect'); h, w = a.shape
    return p[1 + dy:1 + dy + h, 1 + dx:1 + dx + w]

def hot_map2(frames, k=6.0, iso=0.25):
    N = len(frames)
    s = np.mean([noise_sigma(a) for a in frames])
    R = np.stack([residual(a) for a in frames])
    rmed = np.median(R, 0)
    adj = np.max(np.stack([shift(rmed, dy, dx) for dy, dx in ADJ]), 0)
    thr = k * s * 1.25 / np.sqrt(N)
    return (rmed > thr) & (adj < iso * rmed), s
