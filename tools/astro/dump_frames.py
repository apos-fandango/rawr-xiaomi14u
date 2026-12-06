"""Dumps raw files' CFA as packed little-endian uint16 (for native/astro_stack's astro_stack_tool).
python3 dump_frames.py OUTDIR raw1 raw2 ...  -> OUTDIR/<name>.u16, prints W H BLACK WHITE."""
import sys, os, numpy as np, rawpy
out = sys.argv[1]; os.makedirs(out, exist_ok=True)
for f in sys.argv[2:]:
    with rawpy.imread(f) as r:
        a = r.raw_image_visible
        h, w = a.shape; a = np.ascontiguousarray(a[:h - h % 2, :w - w % 2]).astype('<u2')
        a.tofile(os.path.join(out, os.path.splitext(os.path.basename(f))[0] + '.u16'))
        print(a.shape[1], a.shape[0], np.mean(r.black_level_per_channel), r.white_level, r.raw_pattern.tolist())
