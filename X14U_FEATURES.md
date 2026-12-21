# Rawr X14U: what this fork adds

This is a fork of [Rawr](https://github.com/adityawarmanfw/rawr) by Fidocia Wima Adityawarman, tuned for the **Xiaomi 14 Ultra**. It installs as its own app ("Rawr X14U", `com.rawr.camera.x14u`) beside Rawr. Upstream Rawr is merged in selectively: vivo, Samsung, 200 MP and UI-tooling work is left out. The untouched upstream code is on the `upstream-main` branch.

Most of the code was written with Claude (Anthropic) and tested on the phone by the fork's owner. The video YUV path comes from [utalpt/rawr](https://github.com/utalpt/rawr) (Paulo Gonçalves).

**Download:** [debug APK](https://github.com/apos-fandango/rawr-xiaomi14u/releases/tag/debug), rebuilt from `main` on every change.

## How to take a feature

Each feature below lists its commits, oldest first: the first one adds it, and the others are follow-ups and fixes. Cherry-pick them in that order:

```sh
git remote add x14u https://github.com/apos-fandango/rawr-xiaomi14u
git fetch x14u
git cherry-pick <first> <next> ...
```

- **Searching the history:** `git log --grep=<word> x14u/main`. Commit messages are plain descriptions, and many explain why with log evidence.
- **Expect conflicts:** features build on the X14U capture screen (`X14uCaptureLayout.kt`) and on the lens options. Pieces marked **portable** work on other phones; pieces marked **X14U** depend on this phone's cameras, keys or accessories.

## Video

| Feature | What it does | Main files | Commits |
|---|---|---|---|
| **YUV encoder input** (portable; from utalpt) | Our GPU writes NV12/P010 straight into the encoder's buffers through an `ImageWriter`, so the encoder doesn't convert RGBA itself. **Fixed 4K30 frame drops**, see [the investigation](#4k30-frame-drops-solved). `adb shell setprop debug.rawr.enc_yuv 0` brings back the RGBA swapchain. | `video/VideoOutput.cpp`, `video/shaders/video_yuv_pack.comp`, `VideoRecorder.cpp`, `VideoSession.cpp` | 3b8348a, 46015fb, fdd0d29 |
| **Encoder output built outside the session lock** (portable) | The encoder Surface setup (gralloc probes, ~300 ms) no longer holds the session lock, so the camera doesn't drop frames at record start. | `SessionEngine.cpp`, `VideoSession.cpp` | 42675fb, 203b96b |
| **1080p60** | 60 fps where the RAW stream runs at 60 (quad demosaic for 2x reduced video). | `CameraRequestCadence.h`, `NativeAvRecorder.cpp` | 84c307b, 7f454ce, 6ac701f, eac2dc8, a9cfaa9, 31a1fd8 |
| **Video lens / run-as lens** (X14U) | A lens can run as another (hidden) lens in video, e.g. the 1x's "1xV" mode. | `LensOptions.kt`, `CaptureViewModel.kt` | 82b0f02, 7b3dd57 |
| **Crop, downscale, GPU resample** (portable) | Aspect / pixel crop / downscale with GPU resampling; standard sizes (4K, 1080p, Open Gate). | `VideoProcessingResources.h`, `VideoRecorder.cpp` | 4145309, 7a11864 |
| **Gyro stabilisation** (portable) | Off / Standard / Strong, time-synced per frame. | `Stabilizer.h`, `present.frag`, `VideoRecorder.cpp` | 9bd6bac |
| **Horizon Lock / Follow** (portable) | Level video with a fixed crop, or gimbal-like roll follow. | `HorizonLock.h`, `RawDevelopRecorder.cpp`, `PresentRecorder.cpp` | ed338d9, c793e35, 9d04373, 582e91d, 8d3a846, 613d29b, 4d0cbe8 |
| **Hold to record locked** (portable) | Holding the record button records with exposure, focus and WB locked. | `VideoLockSettings.kt`, `VideoCaptureControls.kt` | 6767f76, bc19e1d |
| **Video export from bursts** (portable) | HEVC / H.264 / GIF with deflicker, and stacking. | `BurstViewerActivity.kt`, `StackJni.cpp` | 9b4194b |
| **Real-time profiles** (portable) | Per video mode (1080p30/60, 4K30/60, Open Gate 30), which processing features run while recording: highlight reconstruction, FCC, defringe, denoise, DCP, lens correction, stabilise. Editable in Settings → Video Encoder; defaults from frame-time tests. | `VideoProfiles.kt`, `VideoImageSettings.kt`, `VideoRecorder.cpp` | 59304de, 3e862f6, 2ff756e, e9b8148 |
| **One-pass fast path** (portable; from utalpt) | RAW → YUV in one GPU pass (~11 ms at 4K against 28–34 ms) for 4K60 and Open Gate 30, used while the mode's real-time profile has every feature off; half-size monitor with it. Logged as `VIDEO_FAST_PATH active=… reason=…`. Rawr AE keeps working while recording on it: the pass writes a quarter-size camera-colour image for the meter (Dec 21, after utalpt 36a35cb6). | `VideoRecorder.cpp`, `VideoFastPath` | a6271d7, 5c6db30, bf93ce3, aa6d2ef, e9b8148 |
| **24 fps on the 1x** (X14U) | At 24 fps a lens records on its own 4:3 stream instead of its video lens (1xV kills the camera at a fixed 24 fps). `debug.rawr.rec24_video_lens 1` brings the video lens back. | `RawPreviewCoordinator.kt`, `LensOptionsCodec.kt` | ab2f3a7 |
| **Test switches** | adb switches for encoder tests (`enc_extra_images`, `enc_wait_ms`, `enc_rate`, `enc_prio`, `video_mf_off`, `half_monitor`, `classic_cache`), plus encoder start and thermal logs. | `VideoOutput.cpp`, `NativeAvRecorder.cpp`, `ThermalLog.kt`, `DebugProps.kt` | dfaca25, b68f310, b757f3c, 36253f7 |

## Photo and capture

| Feature | What it does | Main files | Commits |
|---|---|---|---|
| **Lens options** (X14U) | Aperture (four steps, f/1.6 to f/4), DCG, ISZ 2x and 50 MP as rows on one lens; per-lens overrides, video DCP per lens, native f-numbers. | `LensOptions.kt`, `LensProfiles.kt` | 8246f38, 7572538, 25f704c, 7b3dd57 |
| **Real 50 MP RAW** (X14U) | 1x (f/2 only) and 0.5x full-size RAW, with autofocus from the 12 MP viewfinder. See [50 MP findings](#50-mp-findings). | `CaptureViewModel.kt` | 604483d, 4c0222c, 23902d9, 9aec427, 41ad6d8, 7bdb218, 6ea9468 |
| **3x 50 MP** (X14U) | A companion session (opMode 0x900F: a camera-processed 1920x1440 viewfinder beside the RAW16 8192x6144 still) as a run-as lens setting, so the 3x takes real full-size RAW with working focus. AWB never runs there, so the 12 MP view's white balance is carried in; manual WB starts from it. | `CameraDeviceSession.cpp`, `ShotHandover.h`, `CameraWhiteBalanceControls.cpp` | bc92c5c, c4a942e, 88580d9, 1c8096c, e1e51ea, ff92b36, 685ee13, 5d96340, 4ac18e5 |
| **50 MP mode with Rawr's viewfinder** (X14U; operating mode from Alex's app) | One session (Xiaomi opMode 33011, learned from Alex's app) holds the 12 MP RAW viewfinder and the 8192x6144 RAW16 photo stream, so with 50 mp on the 0.5x, 1x and 3x keep Rawr's own viewfinder, live AF and AWB, and shoot 50 MP at the press (merges included; the 1x at every aperture). Photo and Pro only; Video, Burst, Pano and Night run the lens as itself. The 1x viewfinder arrives as MIPI RAW14 packed back to back in RAW16 buffers (10-bit data, 10-bit levels): unpacked on the GPU. The 50 MP mode caps ISO (1x 800, others 400): the shot moves the rest into a longer shutter, up to 1/15 s. Lens session flag runWhileChosen, RAW stream packedBits 14. | `LensOverrides.kt`, `FrameSubmitCoordinator.cpp`, `raw10_unpack.comp`, `NativeCameraController.cpp` | 467433d5, 2528721b, 00902986, f5a0ee33 |
| **ISO ruler past the sensor's range** (X14U) | Rawr's digital gain (Settings → Exposure → Digital Gain, upstream) now shows on the ISO ruler: it goes on past the sensor's highest ISO by that amount (Maximum: up to +4 EV on the ruler), so an ISO there can be set or locked, in ISO priority and with shutter and ISO both locked. The extra stops, the value over the needle and the ISO cell are in the accent colour while gain is in use; in auto the cell shows the effective ISO. | `NativeCameraController.cpp`, `NativeCapabilityProjection.kt`, `NativeExposurePresentation.kt`, `X14uCaptureLayout.kt` | f3a06840 |
| **Slowest shutter per lens** (X14U) | Rawr AE's Slowest Shutter (the SLOWEST tile / Settings → Exposure) is kept per lens. Auto follows the lens: 1/15 s on the ultra-wide, 1/30 s up to 4x (the 1x since Dec 20, for a ~30 fps viewfinder), 1/60 s longer; run-as lenses use their lens's value; video keeps the frame time. | `SettingsModels.kt`, `CaptureSettingsSync.kt`, `X14uCaptureLayout.kt` | 614748b4, 8f975541 |
| **25 MP JPEG** (portable) | The 50 MP chip's third stage, "25" (only while JPEGs are saved): the JPEG (SDR or Ultra HDR, base and gain map) is scaled to half the area at the end (8192x6144 -> 5792x4344, linear-light Lanczos), the DNG stays 50 MP. Kept per lens; the JPEG description notes it. | `OutputAspect.h`, `JpegCaptureWriter.cpp`, `FullSizeJpegSettings.kt` | df710c6 |
| **Manual WB across restarts** (portable) | Full-size stills keep a fixed viewfinder WB, and manual WB survives the camera restart after a 50 MP shot (the transform seed is kept). | `CameraDeviceSession.cpp`, `NativeCameraController.cpp` | 5d96340, 8699131 |
| **Digital zoom** (portable) | Pinch / zoom ruler across the whole lens chain (0.5–10x), centred crop, tap mapping; the zoom and 35 mm equivalent written into JPEG and DNG; the crop kept in merged shots. | `ZoomChain.kt`, `OutputAspect.h`, `DngExif.cpp`, `JpegExif.cpp`, `CaptureJob.cpp` | 5376ffa, 268a2dc, b0c2146, b718302, bf9c6b2, fcde197 |
| **Long exposures** (portable) | Long shutters run as their own capture, not the next viewfinder frame. | `NativeCameraController.cpp` | 271a72c, 565b087 |
| **Burst** (portable) | Hold to shoot at 10/20/30 fps, a pre-capture ring (PRE 1–3 s), Pixel-style stacks Google Photos groups, a private store with a viewer, develop in Rawr or another editor. | `BurstStore.kt`, `BurstViewerActivity.kt`, `PrecaptureRing.h`, `SingleFrameCoordinator.cpp` | 935d75d, f0bd25c, 12a150b, c4223f0, 3d523df, a180961, dcd16ae, e799e09, 3080a17, 752975d |
| **Timed burst** (portable) | Intervalometer. | `TimedBurstSettings.kt` | a92b20b |
| **Exposure bracketing** (X14U) | In Burst: BKT in the top bar; 3/5/7/9 frames at a step of ⅓–3 EV, centred on the meter (the set can be slid along a −4..+4 EV ruler); tap = one set, ISO fixed, each frame its own one-shot request at its shutter; the JPEGs keep their exposure; saved as a JPEG + DNG burst for HDR merging. Not on 50 MP. Idea from Oleg Seknin. | `BracketSettings.kt`, `X14uBracket.kt`, `SessionStillCapture.cpp` | 75317f9c |
| **HDR merge of a bracket set** (X14U) | Burst viewer → HDR: exposure fusion (Mertens et al.) of the set, each frame aligned to its neighbour (Tripod shift or Handheld homography), streamed in two passes, pyramid stopped at ~24 px (no dark halos); Strength blends it toward the 0 EV frame; UltraHDR gain map from the set's highlights when the app's UltraHDR setting is on. Tripod sets: OIS off; white balance locked for every set. | `StackJni.cpp` (fuseHdr), `FrameStack.kt` | d668541c |
| **RAW merge of a bracket set** (X14U) | Burst viewer → HDR → Save DNG: the set's DNGs into one linear 16-bit CFA DNG (aligned on the half-size raw green; per-site bicubic resample; exposure-weighted, fading near clip; BaselineExposure = the added headroom). | `DngConverter.cpp` (mergeBracketDng), `StackJni.cpp` (mergeRawHdr) | (next build) |
| **One JPEG setting** (X14U) | Burst viewer Stack / HDR and Pano JPEGs follow Settings' JPEG quality and chroma subsampling (and UltraHDR for the HDR merge; an UltraHDR file is written by the platform encoder, which picks its own subsampling). | `OutputPrefs.kt` | (next build) |
| **Pano** (portable) | Guided frame sets (manual or automatic) stitched on the phone with a slim static OpenCV build; the canvas is sized within a memory budget. Dec 3: own stitch on OpenCV's matching and bundle adjustment: cameras start from the gyro and real focal length and stay levelled by gravity, exposure and vignetting fitted from the overlaps, seams kept off the frames' soft edges, Lanczos warp and a two-band blend (full detail, no visible seams); Auto Rectilinear up to 120°; the set holds frame 1's tone curve. Dec 4: local alignment: matched points still apart after the turns (parallax from a hand-held turn, near ground vs a far road) pull both frames together with a smooth per-frame shift field; seams cross over in ~15 px. Settings → Capture → "Fill the pano's edges": a wider crop (up to 4% gaps) with the gaps filled by the picture mirrored across its edge. Tall sets (3x3) in Auto come out as Mercator (stitched on a sideways sphere, re-projected), cropped to at most 5:4 around the set's middle: wider, natural shapes (as StopBath's result). | `PanoStitchJni.cpp`, `PanoStitchCore.cpp`, `X14uPano.kt` | 81efe85, 5f22430, 86a70c6, 7f97a64, 604483d, 1fa7d07, 1feb45c, d7766de |
| **Sensor defect concealment** (portable) | Hot or dead pixels hidden in merges (GPU), using the same rule as single frames, plus each lens's learned hot-pixel map (Rexture and HDR+ frames alike, not only HDR+'s alignment copy) and the warm pixels found on the burst's mean: a few steps over black, hidden by one frame's noise but left as coloured dots by the merge. Finding them on the mean is Paulo's idea (93581241); the rule is ours, fitted to a raw 3x 50 MP burst: the 50 MP remosaic smears each defect over 2-5 same-colour pixels, so it looks for one-colour clusters over a dark background and fills them from 4 pixels out (443 of that merge's 507 dots; on the next shots Rexture's dots went from 507 to 122, red 136 to 7). 2-byte sums, so it runs on 50 MP; a journal-backed Rexture burst uses 8 spread frames, a resident one up to 16; `debug.rawr.hot.mean 0` turns it off, and MULTIFRAME_DEFECTS logs warm=, warmKnown=, warmFrames=, warmMs=. Each merge also counts the clusters it found per lens and RAW size (`<lens>_<W>x<H>.warm` in files/hot_pixels); one found in two merges is filled in single photos and their DNGs too (from the same-colour ring 4 pixels out) and in later merges where their mean misses it. Warm clusters stay put: 82% of a morning burst's still stood out three hours later in a single of another scene. Settings → Hot pixels shows them per lens ("· N warm"), Forget clears them. Listing them in DNGs (FixBadPixelsList) is off by default since Android galleries reject such DNGs ([DNGs in Android galleries](#dngs-in-android-galleries-solved)); `debug.rawr.dng_badpixels 1` writes it. | `rx_defect_patch.comp`, `rx_defect_list.comp`, `rx_hot_mean.comp`, `HotPixelConceal.cpp`, `HotPixelMemory.cpp`, `DngGainMapOpcode.cpp` | a726ab1, cb380d83 |
| **Chroma denoise: no green corners** (portable) | The chroma denoise (Ed's #218) measures its noise model from each image; now and then the fit returned a dark-noise term 50-1000x too big (b / a 2-6 instead of 0.004-0.05). Its transform then turns nearly linear and dark, shading-boosted corners took the raw green colour of their surroundings, red and blue clipped at 0 (random neon-green shadows, reported on other phones too). The measured model now keeps b / a under 4x the camera's own noise profile ratio (only the ratio: the profile's level is often wrong), 0.05 without a profile; and a colour estimate that leaves the gamut gives the pixel its own colour instead of clipping a channel. `debug.rawr.chroma_bmax` sets the ceiling outright (0 = upstream); DENOISE_CHROMA_MEASURED logs bmax= and profile=. | `chroma_fit.comp`, `chroma_final.comp`, `ChromaDenoise`, `PostDemosaicProcessor.cpp`, `SingleFrameCaptureContextBuilder.cpp`, `MfsrCaptureJob.cpp`, `RendererEngine.cpp` | |
| **Faces** (portable) | "Focus on Faces" and "Expose for Faces". | `CameraFocusControls.cpp` | 5a70853 |
| **50 MP shot focus test** | `debug.rawr.shot50_focus 0`: the 50 MP shot's session sends no focus distance (AF auto, no trigger), so the lens may stay where the 12 MP view focused it; 1 (default) sends the 12 MP view's distance (lands elsewhere at full size on the 3x). | `CameraRequestControls.cpp` | (next build) |
| **Rexture grain evening switch** | `debug.rawr.rx_even 0` skips upstream's grain evening (#132), `debug.rawr.rx_moving 0` the moving-texture restore; logged as `REXTURE_SWITCHES`. See [Rexture colour cast](#rexture-greenmagenta-cast-solved-upstream). | `MergeProcessor.cpp`, `RextureRecorder.cpp` | a333e9d, 6ffb1df, da5a0aa |
| **Film recipe in DNG** | Spektra recipe written for StopBath. | `DngExif.cpp`, `StopBathSpektra.kt` | cdfabf7, ecbcfab |
| **DNG thumbnail** (portable) | A 512 px JPEG thumbnail developed from the RAW, embedded as IFD1, so Google Photos and galleries show the shot instead of a grey placeholder. `debug.rawr.dng_thumb 0` leaves it out. | `DngThumbnail.cpp`, `DngCaptureWriter.cpp`, `tinydng_write.c` | 0e19ea4 |
| **Film recipe strip** | A FILM plate next to the preset plate (dim with film off or in video) opens the film recipes as cards like the presets: tap to apply, long-press drag to reorder (factory and saved share one order), + opens the recipe editor (the film cells and their rulers / choices in the exposure row, live; Cancel · New recipe · Save names it), ··· shows film / print / exposure / format with Edit (same editor, Update), Rename, Duplicate, Delete. Picking or changing a recipe no longer marks a P preset changed. Film settings (editor and Look → FILM) go by section: the row holds FILM, DIR, PRINT, FILTERS, DIFFUSION, GRAIN, HALATION, SCANNER, OUTPUT; the slot holds the section's settings as chips (the effect's switch first, its settings dimmed while off; picking one turns it on) over the chosen setting's ruler / choices. | `X14uFilmRecipes.kt`, `X14uCaptureLayout.kt`, `FilmSimModels.kt` | 987c7df, 43c57c0, d595415 |
| **Film recipe editor** (Dec 13) | + or Edit opens the editor full screen: the live picture at full width (cropped top and bottom; status bar, top bar and shutter row hidden) over a panel with Basics and the nine sections down the left, the section's settings as tiles in their groups (R / G / B triplets as one linked tile, ⛓ unlinks), stock / paper and other lists as tiles (stocks with their family ribbon), the chosen setting's ruler with a reset knob; ✕ / back cancels, ✓ updates or names a new recipe. With film off, + and Edit turn film on (Cancel turns it off again). ··· widens the card in the strip with film / format, print, exposure, effects; the title row holds Edit (Edit copy for built-ins: a new recipe from it), Rename, Duplicate, Delete. Classic / Bronze draw it with the smoked-glass panel, engraving, knobs and the ruler window. | `X14uFilmEditor.kt`, `X14uFilmRecipes.kt`, `X14uCaptureLayout.kt` | wip/film-editor |
| **Rexture colour kept at few frames** (X14U) | Grain evening no longer pulls colour towards a 12-frame noise level across the whole frame, which cut red / orange saturation on bursts of few frames (HDR+ Quality was fine). Colour is evened only where the merge kept fewer frames than its surroundings. `debug.rawr.rx_even 0` still skips grain evening. | `rx_even.comp` | 934a308 |
| **Tap focus hold on camera 0** (X14U) | "Tap focus holds for" now holds on the 1x with DCG or apertures other than f/2 and on the 0.5x: once the tap's scan ends, the lens is held at its reported distance with AF off until the hold time runs out, like AF-L. | `NativeCameraController.cpp`, `CameraRequestControls.cpp` | ad321a4 |
| **Focus lock gesture and Spot metering** (X14U) | A long press on the viewfinder focuses there and locks it (AF-L), metering there too in A; a tap unlocks (on the square: back to continuous AF). AF-L keeps its held distance through a camera restart (e.g. back from Settings) and shows solid green while held. METER → Spot meters where you tap to focus. Asked for by the fork's owner. | `CaptureViewfinder.kt`, `X14uCaptureLayout.kt`, `FocusControls.kt`, `NativeCaptureScreenController.kt`, `NativeCameraController.cpp`, `SettingsModels.kt` | 3e49437a, 91ead44f, b061d563 |
| **Remember last settings** (X14U) | Settings → Capture, on by default: each mode's aperture, exposure mode and white balance come back after a restart. Off: every mode starts at f/2, Photo on A. | `StartupSettings.kt`, `X14uCaptureLayout.kt` | 08fde0a |
| **Live aperture, 1/3 stops** (X14U) | The 1x (and its video lens, the 2x) gets f/1.67, 1.8, 2.0, 2.2, 2.5, 2.8, 3.2, 3.5 and 4 on camera 0. They change in place (the aperture key on the running request, no camera restart); the F cell is a ruler, CAM 2 picks camera 2's f/2. f/2.0 is the default (raw identical to camera 2's f/2). With rawr AE the same request scales ISO, so the view doesn't flash. Locked while recording. | `NativeCameraController.cpp`, `CameraDeviceSession.cpp`, `LensOptions.kt` | de8d712c, the aperture test commits, a905c132 |
| **Focus peaking** (X14U) | Scored at the look's scale (it runs at half size and is upscaled), Low / Normal / High about 1.7x apart, thinner lines, always on in MF; the Peaking tile opens its levels. | `focus_peaking.comp`, `combined_overlay.comp`, `OverlayTriggerManager.kt`, `X14uToolsPanel.kt` | 13ca6b92 and later |
| **Long shutter dial** (X14U) | The dial reaches the lens's longest shutter (60 / 120 s) and shows marked long speeds (0.5 s … 30, 40, 50, 60, 80, 100, 120 s). | `NativeCapabilityProjection.kt` | 9ee3319f |
| **Video flicker speeds** (X14U) | 1/50, 1/100, 1/150, 1/200, 1/60 and 1/120 on the video shutter dial (as angles at the running frame rate). | `CameraCadencePolicy.h` | X14U video flicker commit |
| **Shutter / ISO A toggle and live S / I** (X14U) | A on the shutter or ISO ruler locks the running value (tap again for auto). A new shutter in S (or ISO in I) reaches the camera at once, also while recording (rawr AE's deadband held the old pair). | `X14uCaptureLayout.kt`, `RawrAutoExposure.h` | X14U A toggle, rawr AE axis commits |
| **Burst layout** (X14U) | Format in the top bar, FPS and PRE beside the shutter, Classic / Bronze PRE fills a ring; DCG at the top bar's far right. | `X14uBurst.kt`, `CaptureTopBar.kt` | fc7a8760, f174d17a |
| **No layout jump after the photo viewer** (X14U) | The capture screen pads by the system bars' size, not their visibility. | `CaptureScreen.kt` | d9df8f42 |

## Capture screen and controls

| Feature | What it does | Main files | Commits |
|---|---|---|---|
| **X14U capture screen** | Stock proportions; Photo / Pro / Video (plus Burst and Pano); each mode keeps its own Look, exposure and WB. | `X14uCaptureLayout.kt` | 92f8e34, 36fcbd9, 6cb8e8e, beabc62, 8292b2d, 3ef8c3a |
| **Modes panel** (swipe up, Dec 13) | Every mode as an icon with its name (own line icons: light trails for Long exp., aperture blades for Pro); tap = open it, ✓ / + puts it on the mode strip or takes it off (Photo always stays, two at least; kept across launches), the mode strip itself at the foot as the live preview (hold and drag to move). ? opens Settings → Help. Minimal plates / Classic glass dials; upright in landscape. | `X14uModesPanel.kt`, `X14uModeOrder.kt` | wip/film-editor |
| **Help** (Dec 13) | Settings → Help: 41 entries by topic with their own search; the settings search lists Help results as a second group; an entry shows its tags, text, where its settings are and Open setting. Every new setting or mode gets an entry (`help/HelpEntries.kt`). | `help/HelpEntries.kt`, `settings/ui/HelpSettings.kt`, `SettingsSearch.kt` | wip/film-editor |
| **Tools panel** (swipe down) | Grids, aspect crop, level, histogram / waveform, overlays, WB presets, location, DCP. | `X14uToolsPanel.kt` | b123eda, 0df1ad6, 2096b83, 41e26c7 |
| **Focus aids** | Focus loupe with a GPU focus meter; MF ruler on a diopter scale; peaking that ignores sensor specks. | `X14uFocusLoupe.kt`, `focus_peaking.comp` | 1bbd356, 0734974, bc97dbb |
| **Level** | Floating horizon line, steadier lock, smooth change to the bubble. | `X14uToolsPanel.kt` | 6f5f8bf, b757f3c |
| **Photography Kit grip over USB** (X14U accessory) | Dial (EV, shutter, ISO, WB, aperture, focus, zoom), zoom lever, record and shutter buttons, read as raw USB HID reports. | `GripUsbReader.kt`, `GripControls.kt` | 713a2fa, 79063f0, 2fa2f3a, 0e4043f, 581f0ab, 3ef8c3a |
| **Presets** | Saved capture presets (P0 baseline, P1…) with a strip and details sheet; Lens off by default when saving, and a group can be left out. | `CapturePresets.kt`, `X14uPresets.kt` | e356097, e7d9bf3, c7869fd, 6cf512b |
| **LUT strength** (portable) | Look → Profile → STRENGTH for an imported LUT (0–100 %, steps of 5, kept per LUT): the tonemap shader mixes the LUT over RAWR NTRL (each with its own grade) below 100 %, per frame without an engine rebuild. Viewfinder, stills, video and the Renderer recipe; greyed with film on. | `tonemap.comp`, `TonemapMath.h`, `LutStrengthSettings.kt` | 8530f8d |
| **Classic / Bronze styles** | A camera-body look (leather, metal, drum rulers); the body is drawn once into a GPU layer. | `X14uClassic.kt` | 2c3ee52, 10bfd96, 7d1703e, 74d7aa8 |
| **Landscape** | Pills, chips and panels turn as a whole. | `X14uCaptureLayout.kt` | c5b872f, 207fe16, a51e4e8 |
| **Night star focus** (Dec 18–19, user's mockups) | Astro / Star trails focusing as in Photo: full viewfinder, Photo's loupe with the star rings and a bar at its foot filled red → yellow → green by the rings (no tick: full = sharpest found); the F ruler opens with the loupe in the slot under the exposure row (✕ closes both, double-tap brings them back, always in Night). The exposure row reads EV · S 10″ (locked) · focus · WB · VF (focusing viewfinder 1/10 … 1 s); Night always opens at f/1.63 and gives the other mode's aperture back; the viewfinder cap is cleared whenever Night's focus view ends. The Night line as icons: tripod (green when steady), ∞ (until stopped), build-up video (tap to turn on / off). | `X14uFocusLoupe.kt`, `X14uCaptureLayout.kt`, `NightSettings.kt` | (this build) |
| **Night sky on the 3x** (Dec 18, user) | Astro and Star trails take the 1x or the 3x (75 mm f/1.8, no DCG; remembered): the 3x's lens opening (~6.9 mm) beats the 1x's (5.3 mm) for each star but its pixels get ~2.7 stops less sky, so Star trails runs it at ISO 1600 (Astro stays 8 s ISO 3200, within its ~8.5 s NPF). Each lens keeps its own Night focus. | `NightPlanner.kt`, `NightSettings.kt`, `X14uCaptureLayout.kt` | (this build) |
| **WB and TINT on the white balance ruler** (Dec 21, user) | WB and TINT stacked at the ruler's right pick what it sets, the selected one lit. A on WB is auto white balance; A on TINT puts back the tint auto WB measured when WB went manual (the camera can't measure tint while the Kelvin is held), Kelvin kept. The value reads "AWB 3510K" / "3450K" and "auto −3 G" / "−18 G". The readout marks only what was set by hand: the Kelvin in the accent, a hand-set tint as "WB −7G". | `X14uCaptureLayout.kt`, `CaptureTransitions.kt` | "White balance ruler: WB and TINT buttons" (Dec 21) |

## Findings

### 4K30 frame drops (solved)

**Symptom:** 4K30 recordings dropped frames, starting a few seconds to a minute into a take, sooner the warmer the phone, and faster with the heavier Bronze UI. 1080p and 24 fps were fine.

**What it wasn't**, each tested with an adb switch on 60–100 s takes:
- the encoder's operating-rate and realtime-priority hints
- bitrate (45 vs 80 Mbps)
- more Surface images or a longer wait for a free one
- the HDR+ frame ring in video
- the idle frame-rate rule

**Cause:** the encoder's input was RGBA, which the platform converted to YUV for every 4K frame on the GPU, the same GPU that also runs our RAW pipeline and the UI. When the phone warmed up, Xiaomi throttled clocks before Android's thermal status changed, and the encoder fell just under 30 fps. It holds about 16 frames, so the backlog took tens of seconds to show.

**Fix:** feed it YUV written by our own GPU pass (utalpt's `ImageWriter` path). Five takes of 67–93 s, Minimal, Bronze and LOG, with the battery up to 41 °C: **0 encoder drops**, and the encoder at 30.0 fps throughout.

**Lesson:** test on long takes, and log temperature. Short takes and Android's thermal status both hid the problem.

### Open Gate 30 frame drops (solved)

**Symptom:** Open Gate (4096x2304) at 30 fps dropped frames even with every video feature off.

**Cause:** the full path takes about 34 ms a frame there (tonemap 24.5, demosaic 7.2, white balance 2.5; `VIDEO_GPU_STAGES`), over the 33.3 ms budget, with peaks of 88–107 ms.

**Fix:** Open Gate 30 records through utalpt's one-pass fast path (~11 ms), like 4K60. Its real-time profile now defaults to every feature off, because any feature on sends it back to the full path (e9b8148). The fast path's monitor is half size, which is why the viewfinder picture looked small before bf93ce3.

### Rexture green/magenta cast (solved upstream)

**Symptom:** after merging upstream #132, every Rexture shot had a blotchy cast: magenta in bright areas, green or yellow-green elsewhere, with fine yellow/purple mottle. The merged DNG had it too; the saved base frame and HDR+ were fine. Upstream's own debug build showed the same, so it wasn't a merge mistake (our Rexture shaders matched upstream byte for byte).

**What we found:** with `debug.rawr.rx_even 0` (grain evening skipped) the colours matched HDR+; with only the colour bands left untouched it was still mottled. The pass split the image into luma (G) and colour (R−G, B−G) before white balance, so a luma change moved R, G and B by the same raw amount and became a colour shift once the white balance gains were applied (large under warm light).

**Fix:** upstream #162 does the split after white balance (cherry-picked as 6ffb1df). Tested on the same wall: Rexture matches HDR+. The `rx_even` switch stays as a fallback.

### DNGs in Android galleries (solved)

**Symptom:** our DNGs showed as grey placeholders in Google Photos (Lightroom drew its own); another X14U user reported Xiaomi Gallery and file managers crashing on a folder with them (Aves worked).

**Cause:** the DNGs had no embedded preview image. Galleries and Android's media scanner read a small JPEG from the file instead of decoding the RAW.

**Fix:** a 512 px JPEG thumbnail developed from the RAW, written as IFD1 near the start of the file (0e19ea4). Confirmed in Google Photos, Xiaomi Gallery and F-Stop. Older DNGs stay grey.

**Second cause, single frames only:** some DNGs still showed grey and wouldn't open in Google Photos or Xiaomi Gallery (fine in Lightroom and Windows), seemingly at random. The failing ones held our hot-pixel list (FixBadPixelsList in OpcodeList1; 20 points on a 3x 50 MP single frame). Merges never write it, which made it look random. The list follows the DNG spec, but Android's DNG decoding rejects it: the same file with only an empty OpcodeList1 opens (the other X14U user found Xiaomi Gallery's libdng_sdk aborting on it too). The list is now left out by default.

### 50 MP findings

- **1x:** the phone's full-size RAW mode exists only at f/2. Other apertures only come through the phone's own processed route, so the 50 mp chip locks Aperture to f/2.
- **3x and 5x:** the phone's own "50 MP" route there is a binned 12 MP frame upscaled, not a real full-size readout. The 3x now takes a real readout through a companion session (opMode 0x900F) that keeps focus working; the 5x is still out.
- **Dec 15, one session for all three:** opMode 33011 (found in Alex's app, see Credits) runs the RAW viewfinder and the full-size photo stream together (refused in every mode tried in November), so the 0.5x, 1x and 3x shoot 50 MP from a live RAW viewfinder with AF; the 1x keeps its apertures there. Full-size stills top out at ISO 800 (1x) and 400 (0.5x, 3x).
- **Detail:** at normal view 50 MP holds about the same real detail as 12 MP (cross-spectrum of tripod pairs), but renders cleaner when magnified; scaled to 25 MP it is about 40 % less grainy than a 12 MP shot enlarged.
- **Quad-Bayer:** every X14U sensor reports a QCFA sensor, but turning remosaic off gives ERROR_CAMERA_DEVICE, so there is no raw quad-Bayer readout.
- **Brightness:** the IMX858 (0.5x, 3x, 5x) at 50 MP is ~0.55 EV darker than at 12 MP with the same settings; the 1x isn't.
- **0.5x:** real 50 MP RAW works, with a measured ISO gain (×1.43, 7bdb218).

## Known issues and open ends

- **One camera frame at record start:** with YUV, 5 of 7 takes lost one camera frame in the first quarter second (`INGRESS_QUEUE_PRESSURE rawDropped=1`). It's not the YUV setup time (moved outside the lock in 46015fb, and it still happened). Next step: per-frame GPU and import timing for the first 2 s of a take.
- **24 fps on the 1x video lens:** the 1x's video lens (1xV, the 16:9 4096x2304 stream) kills the camera a second after a fixed 24 fps range (diagnostics 20261125_112228 and _131228: `Device error received, code 1`, then `encoder output format missing csd-0`, since no frame ever reaches the encoder). Worked around in ab2f3a7: at 24 fps a lens records on its own 4:3 stream. The cause in the camera HAL is unknown.
- **Idle viewfinder at 60 fps:** drops about one camera frame a second; not investigated yet.
- **Heat:** the RAW viewfinder runs the GPU about two thirds busy even when idle. Candidates to cut: the HDR+ ring in video (`video_mf_off`), the half-size monitor (`half_monitor`), and UI redraws while recording.
- **Upstream and forks:** from utalpt, the YUV input and the one-pass fast path are in; his clean recording view, Gyroflow log, WB picker (tap-to-neutralise) and the new look sheet are not ported yet. Upstream is merged up to #171 (skipped: #160 OPPO, vivo, Samsung and UI tooling; #164 / #166 / #169 quad remosaic, which needs raw quad-Bayer). #171's base-frame scoring is ported to our single-buffer full-size path. Also in: #185, the Rexturation grain fix (an even fine grain instead of green grain and mottle; f42b1b6, 268774a, 8b5403d, 96e76af picked as they are); #172–#183 wait for testing (they touch files this fork changed). From utalpt, 85aac78 (camera lens distortion in the DNG) is left out: the X14U reports no lens distortion on any lens, so it would change nothing here.

## Credits

This fork builds on other people's work. When we take code or ideas from someone, they are named here and in the commit.

- **Fidocia Wima Adityawarman** ([adityawarmanfw/rawr](https://github.com/adityawarmanfw/rawr)): Rawr itself, and every upstream change merged here (Rexture, HDR+ Quality, grain evening, chroma denoise and its merge fix #222, full-size bursts, the Rexturation grain fix #185, fine detail sharpening #223 and more).
- **Paulo Gonçalves** ([utalpt](https://github.com/utalpt)): the Xiaomi 17 Ultra fork. Taken from it: the video YUV input and one-pass fast path, the encoder hint findings, the shutter dial's marked speeds (b0f5113), Dynamic Range Local (a36bfa3), landscape-right text (a186b428), the 1.2 s camera stop (54758dd4), long exposure up to 120 s (64c1427c), and (via upstream #210) Rawr as Android's camera app (power-button double press, unlock first), the steady Hold still notice and the lens tap that waits for a photo's frames (ebcbea04, 8be6de00, ce54af28, a7f21b90, b0746f34), the gallery button's fixes (a deleted or trashed photo no longer shows, the phone's gallery when there's no Rawr photo: 82e5c91a, 8c6404a0, 0e99d377, 0afc87a1, dd748e6b), his hot-pixel work (pairs, a learned map per lens, learned pixels concealed in merges: fd226784, 1612bf1c, 14f81de2, cdbb1376, 858a54f4; warm pixels found on a burst's mean: 93581241), and two lost-photo fixes around lens switches (a press during a switch waits for the new lens, 702456a5; a full-size still waits up to 2 s for the new lens's first exposure, 0e30dafb).
- **Steve:** the v26 Dynamic Range patch behind Dynamic Range Local (via utalpt a36bfa3).
- **@kavascript:** reported the upside-down landscape-right text (fixed in utalpt a186b428).
- **Alex ([Unspektrawesome](https://t.me/unspektrawesome), Telegram group):** the idea and behaviour of three features, taken from his app's screens (no code): the focus loupe (its layout and interaction), the burst Develop screen, and hold-to-lock video. Our versions are written from scratch. Also the X14U's 33011 operation mode for 50 MP with a live RAW viewfinder and AF on the 0.5x, 1x and 3x, read from his app's lens setup (the session around it is our own).
- **Astro stacking:** methods from astroalign (Beroiz et al.), Siril, Google's Night Sight astrophotography write-up and Sequator (ideas); details in `THIRD_PARTY_NOTICES.md`, section 6.
- **Star trails:** Olympus / OM System's Live Composite (only new light is added), StarStaX's lighten blending and its gap filling, and Sequator's star trails mode (ideas; our own code).
- **Oleg Seknin:** the idea of exposure (and focus) bracketing in Burst, with a lower and an upper limit and the frames spread between them.
- **Exposure fusion:** T. Mertens, J. Kautz, F. Van Reeth, "Exposure Fusion" (Pacific Graphics 2007), the method behind the HDR merge; our own streaming version, checked against OpenCV's MergeMertens.
- **PlainCam X's developer:** the X14U's 0x900F (36879) operation mode for 50 MP.
- **QualityDoesMatter** (Telegram, developer of Photonvidcam): reported the false colours in 25 MP Ultra HDR highlights, with test images that pinned the cause (fixed in aeb2322a, Dec 17; confirmed by him Dec 18).

## Branches

- **`main`:** the X14U app; each push builds the debug APK.
- **`upstream-main`:** Rawr as published, for diffs.
- **`hold/next-build`:** work in progress.
- **`wip/next-build`:** compile check only.
