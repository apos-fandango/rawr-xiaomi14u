# Astro stacking prototype (desktop reference)

Python reference for Night / Astro processing before the C++ / GPU port. Not part of the app build.

    pip install rawpy opencv-python-headless numpy scipy
    python3 stack_proto.py frame1.raw frame2.raw ...   # writes out/*.png, out/mask.png

- `astro_proto.py`: raw → half-res RGB, background-subtracted star detection, triangle-invariant matching + RANSAC,
  affine per frame against the middle frame.
- `stack_proto.py`: two stacks from the same frames (star-aligned and fixed), sigma-clipped; sky mask from the stars
  that follow the sky's motion, refined by each stack's frame-to-frame spread and a guided filter on the ground stack.

Credits: triangle matching after astroalign (Beroiz et al., MIT, arXiv:1909.02946); star detection and clipped
stacking after Siril (GPL-3.0); guided filter after He, Sun and Tang (ECCV 2010); "freeze ground" idea after Sequator.
Tested on the CC-BY-SA 4.0 sample set from pixls.us thread 17204 (Canon EOS 700D, 6 × 15 s, ISO 3200), not included.
