package com.rawr.camera.help

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.rawr.camera.settings.model.SettingsSection

/**
 * X14U (Dec 13): the Help section's entries (Settings → Help, its own search; also found by the settings search).
 * Text reviewed by the user (Project doc "Rawr X14U - help section", v3). Rule: every new setting or mode gets an entry
 * here, added with the feature. English only.
 *
 * Kept outside settings/ so the generated settings search index doesn't take these titles for settings rows.
 */
data class HelpEntry(
    val id: String,
    val topic: HelpTopic,
    val heading: String,
    val tags: List<String>,
    /** Paragraphs. */
    val body: List<String>,
    /** "Where": the key settings and where they are, or null. */
    val where: String?,
    /** Searched but not shown. */
    val keywords: List<String>,
    /** "Open setting" goes here, or null when the setting isn't in Settings. */
    val link: SettingsSection?
)

enum class HelpTopic(val label: String) {
    Shooting("Shooting"),
    Lenses("Lenses and aperture"),
    Film("Film"),
    Controls("Presets and controls"),
    Video("Video"),
    Viewfinder("Viewfinder tools"),
    Processing("Processing"),
    Troubleshooting("Troubleshooting"),
    Credits("Credits")
}

private fun e(
    id: String, topic: HelpTopic, heading: String, tags: List<String>, body: List<String>,
    where: String? = null, keywords: List<String> = emptyList(), link: SettingsSection? = null
) = HelpEntry(id, topic, heading, tags, body, where, keywords, link)

object HelpEntries {
    val all: List<HelpEntry> = listOf(
        // Shooting
        e("photo", HelpTopic.Shooting, "Photo", listOf("MODE"), listOf(
            "The everyday mode. Rawr reads the camera's RAW data and develops it itself, so colour, tone and noise come from Rawr, not the phone's processing. Looks, film and the AE options are the same in every mode; exposure mode, white balance and self-timer are kept per mode.",
            "Exposure modes, on the mode dial. A auto: the camera picks shutter and ISO; on the 1x you set the aperture, so it is a camera's aperture priority too. S shutter priority: you set the shutter, ISO follows. I ISO priority: you set the ISO, the shutter follows. M manual: you set both. The dial follows the values too: set a shutter speed on its ruler and it turns to S. (Until December 2026 this was two modes, Photo and Pro.)",
            "Tap a value in the exposure row to set it on its ruler: shutter (S), ISO (I), aperture (F), white balance and focus. A on the shutter or ISO ruler locks the running value; tap again for auto. On the white balance ruler, WB and TINT on the right pick what it sets: A on WB is auto white balance (Kelvin and tint), A on TINT puts back the tint the camera measured and keeps your Kelvin. While WB is on auto or a preset, TINT is a shift on top of it and the camera keeps measuring: MG is green to magenta, AB is blue to amber, and A sets the one shown back to 0. The shift is kept per mode and saved in profiles; a white balance set by hand ignores it. Under the value, what you set by hand is in red: the Kelvin, and a tint as −7G (green) or +7M (magenta). With a shift on, WB reads WB± there; TINT on the ruler shows its values."
        ), "Exposure row cells; A toggles. Merge: Rexture or HDR+ and the number of frames (beside the shutter). Format: JPEG / DNG in the top bar.",
            listOf("still", "picture", "shot", "auto", "priority", "shutter priority", "iso priority", "exposure mode", "pro", "manual", "shutter", "iso", "aperture", "white balance", "tint", "wb shift", "awb", "amber", "magenta", "m mode")),
        e("night", HelpTopic.Shooting, "Astro", listOf("MODE"), listOf(
            "For the night sky, on a tripod (it was called Night until Dec 23). Stars plans a set of long frames for the light, then aligns and merges them; Auto runs about 4 minutes, shorter times are on the time row above the shutter. For a night photo in the hand, use Photo: it merges up to 30 frames.",
            "The shot starts only on a steady phone. Pressed in the hand, it waits up to 10 s for the phone to be still (WAIT and the seconds left at the top) and then gives up without a photo (NOT STEADY). Press again to cancel the wait. The top line says TOO BRIGHT while the scene is too bright for the night sky, else the plan's ISO.",
            "Star trails: the stars' arcs drawn over a long run, the sky and ground kept clean. Keep some ground in view: if the phone sags or is touched, each frame is put back onto the first by it, and a frame shaken while it was exposing is left out and rebuilt from the frames on either side. The burst viewer's Star trails stack does the same from a run's DNGs.",
            "Stars and Star trails run on the 1x or the 3x (pick it on the lens pill; Astro remembers it). The 1x sees the wide sky and is the cleanest. The 3x (75 mm f/1.8) takes in more of each star and draws them as smaller points, for constellations up close, the Milky Way's core or tighter circles around Polaris, but is noisier per pixel and has no DCG, so Star trails runs it at ISO 1600. Each lens keeps its own Night focus.",
            "VIEW in the exposure row is the star view: the viewfinder at the plan's exposure, so stars show for framing and focus. AUTO (default) uses it only while the scene is dark enough for the night sky and shows a normal view otherwise (daylight, a lit room), going back by itself at dusk; ON always uses it; OFF always shows the normal view. VIEW changes only the viewfinder, never the shot.",
            "Stars and Star trails share a look of their own, which starts on RAWR NTRL; the look button changes it, and Photo and the other modes keep theirs. A look changes only the JPEG, never the DNG. A preset tapped in Astro brings its look here too, but not its exposure.",
            "Stars and Star trails even out the lens's darker corners by themselves on the 1x (at f/1.63) and the 3x, in the JPEG and in the DNG's shading map. There is nothing to calibrate.",
            "There, the Stars JPEG also takes a glow at the horizon off the sky, so all of it is equally dark. The DNG keeps everything.",
            "Stars draws its stars finer from 8 frames on, in the JPEG and the DNG: the sky drifts a little between the frames, so together they see more detail than one frame does. The photo takes longer to finish than before.",
            "MILKY WAY in the exposure row (Stars only): OFF, GENTLE, MEDIUM (default) or STRONG, how bright its band comes out of that even sky in the JPEG. It shows in the finished photo, not in the viewfinder. When the band can't be told from other light, a lamp's haze or a town, the sky stays even. STRONG can also bring out a lamp's reflection.",
            "Runs and their exports are kept in DCIM/Rawr Astro (DCIM/Rawr Night before Dec 23)."
        ), "Time: Auto, 30 s … 4 min. Stop merges the frames already taken.",
            listOf("astro", "night", "star view", "stars", "dark", "tripod", "sky", "milky way", "star trails", "trails", "3x", "telephoto", "lens", "corners", "vignetting", "flat")),
        e("long-exposure", HelpTopic.Shooting, "Long exposure", listOf("MODE"), listOf(
            "Its own mode (not part of Astro). It blends many frames into one long exposure. Smooth averages them, so water, clouds and crowds turn silky. Light trails keep each spot's brightest moment, so car lights and fireworks draw lines. Still things stay sharp; a tripod helps for longer ones."
        ), "Plan: Smooth / Light trails. Length: on the time row above the shutter.",
            listOf("long exp", "motion blur", "light trails", "car lights", "water", "waterfall", "clouds", "smooth", "nd")),
        e("burst", HelpTopic.Shooting, "Burst", listOf("MODE"), listOf(
            "Hold the shutter to shoot at 10, 20 or 30 fps. PRE keeps the 1–3 seconds before you pressed. Bursts go to a private store with a viewer, where you pick frames and develop them in Rawr or another editor, or export a video or GIF.",
            "In the viewer's list, hold a burst to select it, tap others to add them, and Delete removes them together after asking once. Exported photos stay. Inside a burst, « and » go to the one above and below it in the list; back in the list, the one you saw last is outlined."
        ), "FPS and PRE beside the shutter; format in the top bar.",
            listOf("continuous", "sports", "action", "fps", "pre-capture", "sequence", "delete bursts", "burst viewer", "next burst")),
        e("timed-burst", HelpTopic.Shooting, "Timed burst", listOf("BURST"), listOf(
            "Takes frames at a set interval, for time-lapses and slow changes. In Burst mode, tap the Timed burst button in the top bar, left of the chevron. The photos are saved in Burst's format (the button beside it: JPEG, RAW + JPEG or RAW).",
            "Use a tripod. Start after waits 3–60 seconds before the first photo, so the shake from your press and a tripod head's settling die out. OIS (the lens's stabiliser) is off while a run goes: on a tripod it lets the picture jump slightly from one photo to the next.",
            "In the burst viewer, Stack and Export video line the frames up. For a timed run, Align Tripod in Stack and Steady in Export video shift each frame by the small drift measured on the still parts of the scene, so the land stays put and sharp. Handheld alignment is for runs shot without a tripod; on a tripod it softens fine detail a little. Tripod alignment also follows a small change in the picture's size over a long run (the lens refocusing as it warms).",
            "Once you've merged, stacked or exported a video from a burst, View exports appears at the bottom right of the frame. It shows what you made: tap one to see it large, Open shows it in the gallery (a DNG in a RAW editor, a video in the player), Share sends it. Back returns to the frames."
        ), "Timed burst panel: photos, interval, Start after, focus, exposure, merge. Burst viewer: Stack (Align Off · Tripod · Handheld) and Export video (Steady).",
            listOf("intervalometer", "timelapse", "time-lapse", "interval", "delay", "start delay", "ois", "stabiliser", "stabilizer",
                "align", "steady", "stack", "average", "tripod", "drift", "jitter")),
        e("exposure-bracket", HelpTopic.Shooting, "Exposure bracketing", listOf("BURST"), listOf(
            "Takes a set of 3, 5, 7 or 9 photos from darker to brighter, for scenes one photo can't hold, like a sunset or a room with a bright window. Merge them later in an HDR editor (Lightroom, Photomatix, darktable). Each set is saved as a RAW + JPEG burst (RAW only when Burst's format button says RAW), numbered from the darkest photo.",
            "You choose how many photos and the step between them, as on a camera: 5 photos at 1 EV are −2, −1, 0, +1 and +2. The set is centred on the metered exposure, so it follows the scene. ISO stays fixed and only the shutter changes, so every photo has the same noise. A tap on the shutter takes one set. The photos are taken one after another, so anything that moves can show twice when merged. Not with 50 MP.",
            "Tripod or Handheld: on a tripod OIS is turned off and the camera settles briefly before the first photo, so the photos line up exactly. Handheld keeps OIS as you set it, which keeps the longer photos sharp. White balance is locked for the set either way, so the photos match in colour.",
            "Optional: drag the set along the ruler to move it darker or brighter, for example −3 to +1 for a bright sky. Double-tap the ruler to centre it again. Press and hold on the ruler (the panel clears, and the viewfinder and histogram show the frame held, zebras too if they are on in the tools menu): on the darkest or brightest frame to see it; on a frame inside the set to make it the new end on that side (the frames beyond go); outside the set to add frames at the step out to there. Keep holding and drag to slide the set while you watch; let go to return. A trimmed set can have 2 to 9 frames; the Frames buttons regroup it where it is, double-tap centres it again. Frames longer than the viewfinder can run show slower.",
            "To make one photo from a set, open it in the burst viewer and tap HDR. Rawr merges it on the phone (exposure fusion): shadows come from the brighter photos and highlights from the darker ones, with a natural look. Align starts as the set was taken (Tripod or Handheld). Deghost (on by default) uses only the 0 EV photo where something moved between the photos (leaves, people, water), in both the JPEG and the DNG merge. Strength blends the merge with the 0 EV photo: lower keeps more of the scene's own contrast (many frames over a wide range can look flat at 100%). The photo is saved with the set's exports. It is a finished look; with UltraHDR on in Settings it carries a gain map, so on an HDR screen bright lights in it glow as they did.",
            "Save DNG (or Both) merges the set's DNGs into one RAW (RAWR_…_HDR.dng): the darker photos' highlights and the brighter photos' clean shadows in one linear 16-bit DNG that opens at the 0 EV photo's brightness, with more room to pull highlights back and lift shadows in any RAW editor. JPEG + DNG sets keep their DNGs for a few days.",
            "Save Edit DNG makes the same DNG and offers the apps that can take it (Rawr's DNG editor, Lightroom, Snapseed and other RAW editors). In Rawr's DNG editor it opens at the 0 EV photo's brightness with the extra highlight range kept and a starting look for it (AgX tone mapping widened to the merge's range, local tone on: shadows +1.5 EV, highlight protection 2.5 EV, local contrast boost), to develop on the phone and export a JPEG. In other RAW editors the DNG opens at that brightness too if they read its BaselineExposure; if one opens it dark, add the exposure written in the file's description (\"headroom=+4 EV\")."
        ), "In Burst mode, the bracket icon in the top bar (three frames) opens the panel; the frames and EV buttons beside the shutter open it too. Off / On, Frames 3 · 5 · 7 · 9, Step ⅓ to 3 EV (a step too wide for the frames is dimmed), Tripod | Handheld, and the ruler (−4 to +4 EV). The badge at the top shows the set; the histogram sits below it. Tap the picture or X to close the panel; opening the tools menu closes it too.",
            listOf("bracket", "bracketing", "aeb", "hdr", "exposure bracket", "ev", "merge", "sunset", "backlight", "high dynamic range",
                "exposure fusion", "hdr merge", "merge hdr", "strength", "tripod", "handheld", "ois", "raw merge", "hdr dng", "ultrahdr", "gain map")),
        e("pano", HelpTopic.Shooting, "Pano", listOf("MODE"), listOf(
            "Guided frame sets stitched on the phone. Turn the phone through the marks; Rawr aligns the frames with the gyro, matches them, evens out exposure and blends the seams. 3x3 sets give tall, wide scenes."
        ), "Auto projection (Rectilinear up to 120°, Mercator for 3x3). Settings → Capture → Fill the pano's edges.",
            listOf("panorama", "stitch", "wide", "360", "3x3"), SettingsSection.Capture),
        e("video", HelpTopic.Shooting, "Video", listOf("MODE"), listOf(
            "Records from the RAW stream with Rawr's own processing. Each video mode (1080p30/60, 4K30/60, Open Gate 30) has a real-time profile that decides which processing runs while recording.",
            "Chosen while a photo is still being made, Video waits for it: \"Finishing photo…\" shows over the live picture and Video opens by itself, a few seconds after a 12 MP photo and up to about ten after a 50 MP one. The phone can't do both without dropped frames. Choose a photo mode to stay in Photo."
        ), "Resolution and fps; shutter angle; stabilisation; Settings → Video Encoder → real-time profiles.",
            listOf("movie", "recording", "4k", "1080p", "open gate", "raw video"), SettingsSection.VideoEncoder),
        e("modes-panel", HelpTopic.Shooting, "Modes panel", listOf("CONTROLS"), listOf(
            "Swipe up on the picture to see every mode. Tap an icon to open it. ✓ takes a mode off the mode dial, + puts it back; Photo always stays. Hold a mode on the dial at the foot and drag it to move it."
        ), null, listOf("modes", "swipe up", "mode strip", "mode dial", "hide mode", "reorder modes")),
        e("mode-dial", HelpTopic.Shooting, "Mode dial", listOf("CONTROLS"), listOf(
            "The dial above the shutter holds the modes, with Photo as its exposure modes: M manual, S shutter priority, A auto, I ISO priority. Turn it with a finger, or tap a mode on it. The camera changes when the dial comes to rest, not at every mode it passes, and shows the mode with what it means for a moment.",
            "Hold a mode and drag it to move it along the dial; M S A I move together. The Modes panel (swipe up on the picture) sets which modes are on the dial. A mode opened from there that isn't on it shows its name instead, with a ✕ back to the mode you had before."
        ), null, listOf("dial", "drum", "mode", "modes", "pasm", "m s a i", "manual", "auto", "priority", "mode strip", "close", "x")),
        e("merges", HelpTopic.Shooting, "Merges: Rexture and HDR+", listOf("PROCESSING"), listOf(
            "Merging several frames lowers noise and keeps highlights. Rexture keeps fine texture and grain natural; HDR+ Quality is the classic merge. More frames give a cleaner result but take longer; single frame is fastest.",
            "With a shutter longer than the viewfinder's (a few seconds and up), the frames are taken after the press, one after another, so 30 frames at 30 s take 15 minutes. While they are taken the shutter shows a stop square: press it to stop, and the frames already taken are merged.",
            "Rexolution (off) goes through the whole burst again for finer detail. Zoomed photos: only when you zoom (28 mm, 35 mm, the pinch or the ruler, on any lens), where it gives real detail instead of an enlarged crop. All photos: also without zoom, as 24 MP photos with much larger files. The merged DNG is finer too. It needs a steady, sharp burst of 12 MP Rexture frames; 50 MP photos and the 46 mm lens (already cut from 50 MP by the camera) stay as they are. Settings > Capture > Multiframe.",
            "Rexture Native RGB (on) makes the JPEG straight from the merged colours. Off, the Demosaic setting builds the colours again, which can leave fine grey dots in dark places under warm lamps but keeps slightly more of the finest detail in dim light. In good light the two look the same. The DNG doesn't change. Settings → Multiframe → Rexture Native RGB."
        ), "Merge and frame count beside the shutter.",
            listOf("rexture", "hdr+", "frames", "multi frame", "noise", "merge", "native rgb", "dots", "grain", "demosaic")),
        e("50mp", HelpTopic.Shooting, "50 MP and 25 MP", listOf("LENS"), listOf(
            "The 1x, 0.5x and 3x can take real full-size 50 MP RAW. It looks about as detailed as 12 MP at normal size but cleaner when you crop or print. \"25\" keeps a 50 MP DNG and scales the JPEG to 25 MP. Film simulation works on 50 / 25 MP shots too.",
            "With 50 MP on, the lens can run in its 50 MP mode the whole time in Photo: the viewfinder and autofocus stay live and the shutter takes the 50 MP photo at once, merges included. The phone warms faster in this mode; turn 50 MP off when you don't need it. Video, Burst, Pano and Night always use the normal 12 MP mode.",
            "50 MP is for good light: the 50 MP mode goes no higher than ISO 800 on the 1x and ISO 400 on the 0.5x and 3x, so in dim light the photo takes a longer shutter (up to 1/15 s) and past that comes out darker than the viewfinder."
        ), "The 50 MP chip on the lens row: 12 · 50 · 25.",
            listOf("50mp", "full size", "high resolution", "25mp", "crop")),
        e("dcg", HelpTopic.Shooting, "DCG", listOf("LENS"), listOf(
            "Dual conversion gain reads the sensor in a mode with more dynamic range, which helps the darkest shadows. In the top bar (far right in Burst and Pano)."
        ), null, listOf("dual conversion gain", "dynamic range", "shadows", "high dynamic range")),

        // Lenses and aperture
        e("lens-row", HelpTopic.Lenses, "Lens row", listOf("LENS"), listOf(
            "Picks the camera: 0.5x, 1x, 2x (in-sensor zoom on the 1x), 3x and 5x. Pinch or use the zoom ruler for the steps in between (digital, centred crop); the zoom and 35 mm equivalent are written into the files."
        ), null, listOf("lens", "zoom", "0.5x", "1x", "2x", "3x", "5x", "isz")),
        e("aperture", HelpTopic.Lenses, "Aperture", listOf("LENS"), listOf(
            "The 1x has a real variable aperture from f/1.63 to f/4 in 1/3 stops; it changes live, without restarting the camera. Wider gives more blur and light; narrower gives more depth of field. Other lenses have a fixed aperture (shown greyed). Locked while recording."
        ), "APERTURE in the exposure row. Settings → Capture → \"f/2 on its own camera\".",
            listOf("f-stop", "aperture", "f/1.63", "f/4", "depth of field", "bokeh", "blades"), SettingsSection.Capture),
        e("remember-settings", HelpTopic.Lenses, "Remember last settings", listOf("SETTINGS"), listOf(
            "On by default: each mode's aperture, exposure mode and white balance come back after a restart. Off: every mode starts at f/2, Photo on A."
        ), "Settings → Capture.", listOf("restart", "startup", "keep settings"), SettingsSection.Capture),
        e("continuous-af", HelpTopic.Lenses, "Continuous AF", listOf("FOCUS"), listOf(
            "On (the default): focus follows the picture by itself. Off: the lens moves only when you ask, with a tap, the grip's half press or a long press, and then stays there, also after you let go and after the photo. The next half press or tap focuses again.",
            "With it off, opening Rawr, changing the lens and leaving manual focus still focus once by themselves. The shutter doesn't focus first: the photo is taken with focus where it is. Focus on Faces rests. Video, and a timed run set to focus for each shot, always use continuous AF."
        ), "Settings → Capture → Continuous AF.", listOf("s-af", "c-af", "single af", "autofocus", "one shot", "half press", "full-time af", "refocus"), SettingsSection.Capture),
        e("tap-focus-hold", HelpTopic.Lenses, "Tap focus hold", listOf("FOCUS"), listOf(
            "After a tap, focus stays where it landed for the time you set, like AF-L. With Continuous AF off it stays anyway; the time is then how long the half press keeps the tap's focus before it focuses again.",
            "While a tap holds focus, FOCUS counts the seconds down, or reads TAP when it holds until the next tap. The box dims 2 seconds after focusing and is gone 5 seconds later, but focus is held as long as FOCUS says so.",
            "Tap the box to let go, which also puts the focus point back in the middle. If the box has gone, tap the picture to bring it back, then tap the box.",
            "When the time is up, the point itself is kept: the grip's half press and AF-L focus there."
        ), "Settings → Capture → \"Tap focus holds for\".", listOf("af lock", "focus lock", "tap to focus"), SettingsSection.Capture),
        e("faces", HelpTopic.Lenses, "Faces", listOf("FOCUS"), listOf(
            "\"Focus on Faces\" and \"Expose for Faces\" make focus and exposure follow faces in the frame. \"Face Detection\" off stops looking for faces altogether: no face boxes, and the two above have nothing to follow. The FACES cell in the AE panel is Expose for Faces: it reads Off while Face Detection is off, and turning it On turns Face Detection back on."
        ), "Settings → Capture → Face Detection; Settings → Capture → Focus on Faces; Settings → Capture → Expose for Faces (also FACES in the AE panel).",
            listOf("face detection", "portrait", "people"), SettingsSection.Capture),

        // Film
        e("rextone", HelpTopic.Processing, "Rextone looks (experimental)", listOf("LOOK"), listOf(
            "Ed's look engine: a look holds the whole rendering (tone mapper, colour, curves, LUT), plus Local tone (brings shadows and highlights in where the scene's range is wider than the picture's) and Dehaze.",
            "Off, the app renders exactly as before. Switching it on turns your film recipes into film looks (F1, F2… as on the strip; hidden recipes become hidden looks) and today's settings into a look of your own, so the picture doesn't change; RAWR NTRL and AgX RAWR come built in (L1, L2). A saved look never changes by itself: editing a recipe later doesn't touch its film look.",
            "On the capture screen the right pill shows the look in use (its number and name, marked while it has unsaved changes): tap it for the Looks strip; double tap for RAWR NTRL; hold it to edit the look. LOOK → TONE: CON (tonal contrast around mid-grey, the look's colour balance contrast) then the tone mapper's main settings (CURVE is the mapper's own contrast; AgX SHLDR and TOE, Sigmoid SKEW and WHITE, filmic WHITE and BLACK, Profile curve EXP and SHD, Technical LUT its LUT, Custom curve opens its curves; RAWR NTRL has none, it is the neutral base), then Local tone and Dehaze. COLOUR: SAT, VIB, BRIL, CHROMA. A film look's TONE has only Local tone and Dehaze (the film does the rest; FILM tab). Changing any of them changes the look, which shows as changed until Update or Revert; a lit cell is one changed since the look was saved. The old tone sliders are retired with Rextone (as in Ed's plan), and there is no EV: brightness is the exposure row's (in full manual its EV sets the render exposure). Capture presets with the Look group keep the look. The grip's Profile and film recipe controls step through the looks.",
            "The Looks strip works like the film recipe cards: every shown look as a card, tone looks with a plain ribbon and a small curve, film looks with their stock's ribbon. Tap a card to use it; ··· for its details and Edit, Rename, Duplicate, Hide, Delete; hold and drag to move it (the numbers follow the order); + opens NEW LOOK in the editor's place: Tone look or Film look, then what it starts from, a tone mapper (a clean look on it) or a copy of one of your looks (the one in use first); each tap shows on the picture; Edit › opens the editor on the new look and ✓ names it; ✕ puts back the look you had; Update or Revert while it has unsaved changes. Tap \"Looks\" for the show / hide mode.",
            "Edit opens a film look in the film editor and a tone look in the tone editor (✓ saves into the look; a built-in look asks for a name).",
            "Settings → Image → Rextone looks groups the looks (tone looks, your film looks, built-in recipes, plain stocks, which start folded) with how many of each are shown, Show all / Hide all and a search. Sort by name or by film stock rearranges the order once; moving tiles afterwards goes on from there."
        ), "Settings → Image → Rextone looks.", listOf("look", "local tone", "dehaze", "rextone", "look engine", "film look", "look pill", "looks strip", "look cards", "sort"), SettingsSection.Looks),
        e("tone-editor", HelpTopic.Processing, "Tone look editor", listOf("LOOK"), listOf(
            "The tone editor opens full screen with the live picture on top, like the recipe editor: ✕ (or back) puts the look back as it was, ✓ saves it, hold the before / after button to see it as it was. The undo button takes one step back; hold it, or tap its small triangle, for redo, Reset (back to the look as you opened the editor; it can be undone too) and History, which lists every step by the setting and value it changed: tap one to go back (or forward) to it. A slider drag or a moved curve point is one step; up to 50, until the editor closes. While an editor is open the picture takes no gestures: no focus, zoom, loupe or swipes. The sections: SPATIAL (Local tone and Dehaze, and whether each runs in video), COLOUR, CURVES, TONEMAP and LUT. A dot marks the sections you changed. Drag a row's slider, move away from the row for finer steps, double tap to reset.",
            "COLOUR → Wheels: choose Global, Shadows, Mid or Highs, then drag in the large wheel to push that range toward a hue (angle) by a chroma (distance from the centre); double tap the wheel to centre it; its rows give luminance, hue and chroma exactly. Balance holds chroma, vibrance, saturation, brilliance and contrast, by range. Equalizer: choose hue, saturation or brightness, then drag a colour's node up or down (or tap it and use its row). Limit keeps colours inside the gamut.",
            "CURVES: L (luminance) and R, G, B curves, in stops around mid-grey, before the tone mapper. Tap to add a point, drag to move one (the line under the square shows its input and output in stops), drag it out of the square to remove it, double tap to straighten. Behind the curve, the picture's histogram for that channel, as it goes into the curve, on the same stops (it doesn't move when you drag a point); along the left edge, the same tones as they come out of the curve (it follows every drag); the dashed line is mid-grey, the shaded strip on the right where the raw clipped (no curve brings detail back there). RESULT over the square is the finished picture's histogram, black to white, after the tone mapper and everything else; a spike in the last bar and the percentage mean pure white in the output.",
            "TONEMAP picks the tone mapper (RAWR NTRL, AgX, Sigmoid, filmic rgb, Custom curve, Profile curve, Technical LUT) and shows its own settings; AgX lists a preset, then every setting under its group (exposure range, curve, advanced curve, look, primaries before and after). LUT adds a look LUT on top, with its strength. Film looks open in the film recipe editor, which then has a SPATIAL section for the look's Local tone and Dehaze.",
            "LIVE / REF (top left of the picture, both editors, look engine on): REF shows a reference DNG with the look instead of the live picture, so you can judge it on known scenes. The strip under it picks a picture (hold one to remove it, + adds DNGs, up to 6 of about 12.5 MP each); the grid button shows every reference at once with the look. References are the same for every look and stay on this phone. In REF the curves show the reference's own histograms (luminance, R, G, B); they stay still while you edit, since the picture does not change. The editor remembers LIVE or REF."
        ), null, listOf("tone editor", "colour wheels", "color wheels", "equalizer", "curves", "tonemap", "sigmoid", "filmic", "agx", "lut", "histogram", "reference", "ref", "contact sheet", "undo", "redo"), SettingsSection.Looks),
        e("dng-editor-look", HelpTopic.Processing, "Looks in the DNG editor", listOf("LOOK"), listOf(
            "RENDER in Rawr's DNG editor has the photo's look: Look picks one of yours, film looks included, and the rows under it are the ones of the camera's look editor: Local tone, Dehaze, the tone mapper's own settings, colour balance, wheels, equalizer, gamut limit, curves and a look LUT. A film look has its film settings, Local tone and Dehaze.",
            "What you change stays in this photo. A dot marks each group that differs from the saved look, and Revert brings that look back. Save as new keeps the result as a look of its own; Update writes it into the look it came from, for the camera too (not for the two built-in looks).",
            "A photo whose look isn't among your saved ones shows Custom. Photos taken with Rextone looks off keep the older tone sliders."
        ), null, listOf("dng editor", "develop", "render", "look", "edit photo", "tone mapping", "profile", "contrast", "curves")),
        e("film-recipes", HelpTopic.Film, "Film recipes", listOf("FILM"), listOf(
            "Film simulates a real film stock, its print paper and the scan, from measured spectral data (spektrafilm). The first card switches film on or off and shows the active recipe; tap another card to apply it; hold and drag to reorder; ··· shows its details and Edit, Rename, Duplicate, Hide, Delete. Built-in recipes carry a padlock: Edit copy starts your own from them.",
            "Hidden recipes stay out of the strip, the grip and the FILM tab; the plain stocks start hidden. Tap \"Film recipes\" (it shows how many are hidden) for the show / hide mode: every recipe shows, the hidden ones dimmed; tap a card to hide or show it, then Done. The recipe in use always shows, even when hidden, until you choose another."
        ), null, listOf("film simulation", "recipe", "portra", "ektar", "velvia", "emulation", "spektrafilm", "hide", "show", "hidden", "plain stocks")),
        e("film-video", HelpTopic.Film, "Film in video", listOf("FILM", "VIDEO"), listOf(
            "The film you use for photos is recorded in video too, at 24 and 30 fps, and the viewfinder shows it. Film and its recipe are shared by all modes: turning film off in Video turns it off in Photo. They can't change while recording.",
            "Left out of video for lack of time: halation, print diffusion and the scanner. The grain is new in every frame.",
            "No film in LOG or at 60 fps. 4K and Open Gate film in one pass over the sensor's pixels, so there film also stays out with a digital focal length, stabilisation or horizon lock on, and with film on they record without lens correction, highlight reconstruction, FCC, defringe and denoise. When film is on and the recording can't have it, FILM OFF and the reason show over the picture."
        ), null, listOf("film video", "film off", "film simulation video", "recipe video", "spektrafilm", "halation", "grain")),
        e("recipe-editor", HelpTopic.Film, "Recipe editor", listOf("FILM"), listOf(
            "+ (or Edit) opens the editor full screen with the live picture on top. The sections run along the top (Basics holds the settings most recipes change), the parts of the open section under them, then one row per setting. Drag a row's slider; move your finger away from the row while dragging for finer steps. Double tap a row to reset it; switches toggle on their row, lists open with ›. Hold the before / after button to see the recipe as it was before. ✓ saves (a new recipe asks for a name), ✕ or back cancels."
        ), null, listOf("edit recipe", "new recipe", "film settings", "grain", "halation", "compare", "before")),
        e("film-basics", HelpTopic.Film, "Film basics", listOf("FILM"), listOf(
            "Stock and format pick the film. Film EV is the exposure on the negative; push / pull develops it harder or softer. Paper and Print EV set the print. Y and M filtration warm, cool or tint the print like an enlarger's filters."
        ), null, listOf("film ev", "push", "pull", "print ev", "filtration", "yellow", "magenta", "warmth")),
        e("film-effects", HelpTopic.Film, "Grain, halation, diffusion", listOf("FILM"), listOf(
            "Grain adds the film's own grain structure. Halation adds the red glow around bright lights that comes from light bouncing behind the film. Diffusion softens highlights like a diffusion filter. Each switches on in its section; Amount / Strength set how much."
        ), null, listOf("grain", "halation", "glow", "bloom", "diffusion", "pro-mist")),
        e("linked-rgb", HelpTopic.Film, "Linked R / G / B", listOf("FILM"), listOf(
            "Settings with a red, green and blue value show as one tile while all three match; its ruler moves all three together. ⛓ unlinks them to set each channel."
        ), null, listOf("rgb", "link", "channels", "chain")),
        e("spectral-model", HelpTopic.Film, "Spectral model", listOf("FILM"), listOf(
            "How colours are turned into spectra before the film sees them. Hanatos 2026 is the newest; Hanatos 2025 is spektrafilm's default; Mallett 2019 works only inside sRGB."
        ), "Settings → Image → Film Simulation → Film → Spectral model. Also in the recipe editor (from a card's Edit or a new recipe): Film → Model.",
            listOf("hanatos", "mallett", "rgb to raw", "spectral upsampling", "spectral model", "colours", "colors"), SettingsSection.FilmSim),

        // Presets and controls
        e("gestures", HelpTopic.Controls, "Viewfinder gestures", listOf("CONTROLS"), listOf(
            "Tap the picture to focus there. A long press focuses there and locks it (AF-L); in A it also meters from that spot (the AE circle). A double tap opens the focus loupe, when it's switched on in Settings. Swipe down for Tools, swipe up for Modes, pinch to zoom."
        ), "Settings → Display & Control → Monitoring → Focus loupe.",
            listOf("tap", "long press", "double tap", "swipe", "pinch", "gestures", "ae circle", "spot metering", "exposure point", "af-l"),
            SettingsSection.Monitoring),
        e("focus-lock", HelpTopic.Controls, "Focus lock (AF-L)", listOf("FOCUS"), listOf(
            "Long-press the picture to focus there and lock it. The square turns green with an L and stays there. After a trip to Settings it focuses once more at the same point. In A the same press meters from that spot; drag the AE circle to meter somewhere else while focus stays locked.",
            "A tap on the green square unlocks it (back to continuous AF; with Continuous AF off the lens stays where it is). A tap elsewhere unlocks and focuses there. A on the focus ruler locks where the lens is now, without a new focus search, and in AF-L goes back to AF. A pulsing orange square means focus isn't locked yet."
        ), null, listOf("af-l", "af lock", "focus lock", "lock focus", "long press", "hold focus", "tripod")),
        e("exposure-menu", HelpTopic.Controls, "Exposure menu: AE, low light, detail", listOf("EXPOSURE"), listOf(
            "The ± button beside the lenses opens three tabs. AE: Rawr or the device's AE, FACES, METER, BALANCE and DR (dynamic range: Off, Low, Medium, Strong, Local; how far shadows are lifted once AE has kept the highlights). LOW LIGHT: how Rawr AE behaves in the dark (NIGHT, SLOWEST, GAIN). DETAIL: SHARPEN (Off to Sharpest), FINE (the fine detail method) and NOISE (photo denoise; in Video the video denoise).",
            "These are the same settings as in Settings → Image, so both places always agree. Sharpening and denoise change the JPEG; the DNG stays as captured. With Rextone looks on there is no DR: the look's Local tone does that job (LOOK → TONE → LOCAL TONE). RESET on DETAIL puts sharpening and denoise back to their defaults; elsewhere it goes back to P0's AE options."
        ), null, listOf("exposure menu", "ae", "low light", "detail", "dynamic range", "dr", "sharpen", "sharpening", "noise", "denoise", "fine")),
        e("motion-shutter", HelpTopic.Controls, "Motion: a faster shutter when something moves", listOf("EXPOSURE"), listOf(
            "± → AE → BALANCE → Motion. While the scene is still it works as Balanced. When something moves in the picture, the shutter runs up to 2 stops faster and ISO makes up the difference, so brightness stays the same; about a second after the movement ends it goes back. The shutter and ISO on the screen show it as it happens.",
            "Your own movement doesn't count, neither hand shake nor framing; a subject you follow with the phone does. While you move the phone to frame, the shutter mostly stays as it was and is decided once you hold steadier. It adjusts before you press, so let the subject move in the picture for a moment first. It goes as far as Fastest would; in dim light it stops at ISO 12800, or where ISO and digital gain (LOW LIGHT → GAIN) run out, so the photo is never darker than with Balanced; near darkness it stays on Balanced. For photos with Rawr AE in A; S, I and M keep your own values, and a held half press keeps the shutter too."
        ), "± → AE → BALANCE; also Settings → Image → Shutter / ISO Balance.",
            listOf("motion", "movement", "blur", "motion blur", "fast shutter", "balance", "kids", "pets", "action", "fastest")),
        e("spot-metering", HelpTopic.Controls, "Spot metering", listOf("EXPOSURE"), listOf(
            "METER → Spot (Tools → Exposure, with Rawr AE): in A, exposure is metered from a small spot where you tap to focus, shown by the AE circle: it blinks while the exposure adjusts, then turns green, with a vibration if you placed it. Drag the circle to meter somewhere else; tap it, or the focus box, to put it back in the middle. Before the first tap it meters where the focus point is. In S, I and M there's no spot (the other values are yours)."
        ), "Tools → Exposure → METER; also Settings → Capture → Metering.",
            listOf("spot", "spot metering", "metering", "ae circle", "meter", "exposure point")),
        e("presets", HelpTopic.Controls, "Presets", listOf("PRESETS"), listOf(
            "Saved capture setups (P0 is the baseline). Tap the preset plate to open the strip; apply, reorder, or save the current settings, leaving groups (such as Lens) out. With Rextone looks on, Look holds the whole look, its film too. A * means the current settings differ from the preset.",
            "Photo (with Burst and Pano), Video and Long exposure each keep their own EV while the app runs. Astro has none: Stars and Star trails set the exposure themselves and show its shutter and ISO. EV is saved with Exposure, in full manual too. Applying a preset sets its EV in place of the one set before; the two are never added. P0 goes back to A, EV 0 and auto white balance, unless you have saved your own exposure and white balance into it with Update.",
            "The preset and look plates are under the shutter, with a gear between them that opens Settings."
        ), null, listOf("preset", "gear", "save settings", "p0", "p1", "recall")),
        e("tools", HelpTopic.Controls, "Tools panel", listOf("CONTROLS"), listOf(
            "Swipe down on the picture for the Tools: grids, aspect crop, level, histogram / waveform / vectorscope, overlays (peaking, highlights, false colour), WB presets, location and DCP.",
            "The tabs at its foot switch between TOOLS and MY PANEL; the panel opens at the page you used last."
        ), null, listOf("swipe down", "grid", "level", "histogram", "waveform", "overlays", "white balance", "location")),
        e("my-panel", HelpTopic.Controls, "My panel", listOf("CONTROLS"), listOf(
            "Twelve settings of your choice on one page: swipe down on the picture (or tap the arrow at the top), then MY PANEL. Each shows its value, in peach when it is changed. Tap one to change it: On / Off switches at once, more choices open in its row.",
            "Hold a setting and it jiggles: drag it to another place, where the two change places, or tap its pencil to choose what goes there. A tap anywhere else on the panel lets it settle. In the list, settings already on the panel are in peach; picking one swaps the two. Leave empty clears the place, and a + adds a setting again. Reset panel puts back the first twelve.",
            "They are the same settings as in AE, DETAIL, LOOK, Tools, the lens options and Settings, so a value is the same everywhere. One that doesn't apply in a mode shows –.",
            "AF HOLD is how long a tap holds focus; TAP is until the next tap (only with Focus on Faces off). DR is dynamic range: Global keeps the strength set in the AE menu. It shows – with a Rextone look, which has its own (LOCAL), and for LOG. OIS shows – on a lens without it, ULTRA HDR where no JPEG is saved.",
            "With the grip and Navigate menus on, the lever moves the ring and the dial changes the ringed setting. The ring appears once you use the grip, and goes when you touch the panel. Open My panel is one of the jobs for the Rec button, its hold and the half press."
        ), "Swipe down on the picture, then MY PANEL.", listOf("my panel", "custom panel", "quick settings", "super control panel", "favourites", "favorites", "customise", "customize", "ois", "ultra hdr", "dynamic range", "af hold")),
        e("rulers", HelpTopic.Controls, "Rulers and the A button", listOf("CONTROLS"), listOf(
            "Values are set on rulers: drag to change, tap the value cell to open it. On shutter and ISO, A lit means auto; tap it to lock the running value.",
            "The focus ruler runs from close-up (the flower) to far (the mountains). It shows no distances, as in the stock camera: what the lenses report is often wrong. Judge by the picture, with the loupe or peaking. The far end is about infinity, but not exactly on every lens and every time: for a far subject let autofocus find it, then lock it with A on the focus ruler, a long press on the picture or the grip's half press."
        ), null, listOf("ruler", "dial", "auto", "lock", "infinity", "manual focus", "far")),
        e("jpeg-color-space", HelpTopic.Controls, "JPEG colour space", listOf("JPEG"), listOf(
            "Every JPEG carries an sRGB colour profile, so viewers and websites show its colours as meant. Settings → JPEG → Color Space can switch to Display P3: wider, richer greens, reds and blues on phones, Macs and browsers that read profiles; viewers that ignore profiles show it dull.",
            "AgX renders straight into P3; NTRL and LUT looks are carried over; film, log and Rec.709 looks stay sRGB (the JPEG is tagged with what was rendered). Ultra HDR follows. From upstream Rawr (Ed)."
        ), null, listOf("color space", "colour space", "p3", "display p3", "srgb", "icc", "profile", "jpeg")),
        e("slowest-shutter", HelpTopic.Controls, "Slowest shutter per lens", listOf("EXPOSURE"), listOf(
            "Rawr AE's slowest shutter in dim light (SLOWEST under LOW LIGHT in the exposure menu, or Settings → Exposure) is kept per lens: changing it changes it only for the lens you are on. Past it, ISO and then digital gain make up the light.",
            "Auto follows the lens: 1/15 s on the ultra-wide, 1/30 s up to 4x (the 1x included: a smooth viewfinder, since photos are its frames), 1/60 s on longer lenses (hand shake grows with the focal length). A 50 MP or other run-as lens uses its lens's value. Video keeps the frame time. For moving subjects pick 1/60 or faster."
        ), null, listOf("slowest shutter", "shutter", "blur", "shake", "auto exposure", "lens")),
        e("digital-gain", HelpTopic.Controls, "ISO past the sensor (digital gain)", listOf("EXPOSURE"), listOf(
            "Past the sensor's highest real ISO the picture is brightened after the RAW, by up to Settings → Exposure → Digital Gain (Maximum lets auto go on; the ruler stops at +4 EV). DNGs keep the RAW as captured and carry the brightening as BaselineExposure.",
            "The JPEG's ISO is the photo's, sensor ISO × gain (as cameras report their extended ISOs), and its EXIF comment says how it was made, e.g. \"Sensor ISO 800 (DCG) + 2.0 EV digital gain\". The DNG's ISO is the sensor's.",
            "The ISO ruler goes on past the real maximum by that much; that part and the ISO shown while gain is in use are in the accent colour. A locked ISO there keeps the sensor at its maximum and adds the rest as gain, also with shutter and ISO both locked. DCG's real maximum is ISO 800 (the camera takes any higher ISO as 800), so with DCG the ruler's real part ends at 800 and the Digital Gain limit is 2 EV higher than set (+2 EV set = up to +4 EV, ISO 12800), reaching the same ISO as without DCG."
        ), null, listOf("digital gain", "iso", "extended iso", "high iso", "dcg", "gain")),
        e("grip", HelpTopic.Controls, "Photography Kit grip", listOf("ACCESSORY"), listOf(
            "With the Xiaomi Photography Kit grip on USB, its dial sets EV, shutter, ISO, WB, aperture, focus or zoom, the lever zooms, and its buttons shoot and record.",
            "Half press works as on a camera: in Photo and Burst it focuses, then keeps focus and exposure while you hold it (AE-L and AF-L show on the picture), so you can reframe and press fully. Let go and both go back to auto. The EV dial still works while you hold. In Video it only focuses.",
            "The dial can do something else in M, S, A and I (Settings → Display & Control → Grip controls, Photo), and in A its own thing on the 1x: only that lens has an aperture to set, so Aperture is offered there. The other modes have a row for the 1x and one for the other lenses. While the aperture can't change (50 MP holds it, or while recording), a dial set to Aperture does what it does on the other lenses.",
            "Half press focuses where you last tapped. If that tap has just focused, half press keeps it. A focus you locked with a long press and manual focus stay as they are. To put the point back in the middle, tap its box, or set Rec button or Rec button hold to Centre focus (Settings → Display & Control → Grip controls).",
            "Opened a photo with the thumbnail? Press the grip's shutter, half is enough, to go back to shooting. That press doesn't take a photo. The grip does nothing else in the gallery meanwhile. It works for ten minutes after opening the photo and needs the grip read over USB (Settings → Display & Control)."
        ), null, listOf("gallery", "google photos", "review", "back to shooting", "centre focus", "center", "focus point", "grip", "usb", "dial", "zoom lever", "xiaomi photography kit", "half press", "ae-l", "ae lock", "exposure lock", "recompose")),
        e("styles", HelpTopic.Controls, "Styles: Minimal, Classic, Bronze", listOf("DISPLAY"), listOf(
            "Classic and Bronze draw a camera-body look (leather, metal, drum rulers); Minimal is flat. The accent colour follows your choice."
        ), "Settings → Display & Control → Control Style.", listOf("theme", "look", "skin", "leather", "metal"), SettingsSection.ControlStyle),
        e("landscape", HelpTopic.Controls, "Landscape", listOf("DISPLAY"), listOf(
            "Turn the phone and the controls turn with it; the layout stays put."
        ), null, listOf("rotate", "horizontal")),

        // Video
        e("shutter-angle", HelpTopic.Video, "Shutter angle and flicker", listOf("VIDEO"), listOf(
            "Video shutter is set as an angle (180° = classic motion blur). Under mains lights, pick a flicker-safe speed: 1/50 or 1/100 (50 Hz countries), 1/60 or 1/120 (60 Hz)."
        ), null, listOf("shutter angle", "180", "motion blur", "flicker", "50hz", "60hz", "lights")),
        e("stabilisation", HelpTopic.Video, "Stabilisation and horizon", listOf("VIDEO"), listOf(
            "Gyro stabilisation: Off, Standard, Strong. Horizon Lock keeps the horizon level with a fixed crop; Follow rolls gently like a gimbal."
        ), null, listOf("stabilisation", "stabilization", "gyro", "eis", "horizon lock", "gimbal", "shaky")),
        e("record-locked", HelpTopic.Video, "Hold to record locked", listOf("VIDEO"), listOf(
            "Hold the record button to record with exposure, focus and white balance locked."
        ), null, listOf("lock", "exposure lock", "focus lock")),
        e("long-burst", HelpTopic.Shooting, "Long burst", listOf("MODE"), listOf(
            "In testing. Up to 300 frames in one go, 30 a second, as RAW only. In Burst, tap the format button in the top bar until it says RAW LONG. Hold the shutter to shoot; let go to stop, or it stops by itself at the number of frames beside the shutter.",
            "It keeps no frames from before the press, and it takes much space: about 2.5 GB for 300 frames. In dim light the camera stays at 30 frames a second, so photos there need a higher ISO.",
            "In the burst viewer it works like any burst. The pictures there have plain colours; your look comes when you develop a frame. Keep writes the frames you picked as DNGs and deletes the rest."
        ), "In Burst mode, the format button at the left of the top bar. FPS and FRAMES beside the shutter.",
            listOf("burst", "300", "raw", "sequence", "action", "fps", "long")),
        e("raw-video", HelpTopic.Video, "RAW video", listOf("VIDEO"), listOf(
            "In testing. Records what the sensor sees instead of a finished video: every frame, compressed without loss, with the sound. Looks, film, LOG, zoom and stabilisation aren't in the file; you grade it afterwards. Pick OPEN in the size menu for the whole 4:3 sensor.",
            "Files are very large, about 15 GB a minute at 30 fps on the 1x. They are saved as .rraw in Documents/Rawr RAW. Recording stops by itself, and the clip is kept, when the storage is nearly full.",
            "While it's on, the gallery button in Video opens your RAW videos. There you play them (without sound), develop a single frame, convert a clip or delete it; hold one in the list to select several.",
            "To edit a clip, convert it to CinemaDNG: a folder with a DNG for each frame and the sound as a WAV, for DaVinci Resolve and similar apps. Convert can delete the .rraw afterwards. Deleting a clip leaves its DNG folder alone."
        ), "Settings → Video Encoder → RAW Video.", listOf("raw", "rraw", "cinemadng", "dng", "davinci", "resolve", "grading", "lossless"), SettingsSection.VideoEncoder),
        e("realtime-profiles", HelpTopic.Video, "Real-time profiles", listOf("VIDEO"), listOf(
            "Each video mode lists which processing runs while recording. Fewer features keep heavy modes (4K60, Open Gate) smooth; with all off they use the fast one-pass path."
        ), "Settings → Video Encoder → real-time profiles.", listOf("4k60", "frame drops", "performance", "profile"), SettingsSection.VideoEncoder),
        e("video-crop", HelpTopic.Video, "Crop and Open Gate", listOf("VIDEO"), listOf(
            "Pick the aspect and size: 4K, 1080p, or Open Gate (4096x2304). Cropping uses the GPU to resample cleanly."
        ), null, listOf("aspect", "2.39", "crop", "open gate", "4096")),

        // Viewfinder tools
        e("peaking", HelpTopic.Viewfinder, "Focus peaking", listOf("FOCUS"), listOf(
            "Outlines the sharp edges. Low, Normal, High set how strong an edge must be; always on in MF."
        ), null, listOf("peaking", "focus aid", "manual focus", "mf")),
        e("loupe", HelpTopic.Viewfinder, "Focus loupe", listOf("FOCUS"), listOf(
            "Magnifies the focus point while you focus manually, with a focus meter. Double-tap the picture to open it, once it's switched on.",
            "The meter's bar fills from red through yellow to green as the spot gets sharper: full and green is the sharpest it has been since the loupe opened. Turn past it and the bar drops back, so turn back to where it was full."
        ), "Settings → Display & Control → Monitoring → Focus loupe.",
            listOf("loupe", "magnify", "zoom in focus", "double tap"), SettingsSection.Monitoring),
        e("star-focus", HelpTopic.Viewfinder, "Star focus (Astro)", listOf("ASTRO", "FOCUS"), listOf(
            "In Astro, FOCUS in the exposure row shows the focus with a ★. In the dark on a steady phone, tap it to open the loupe for focusing on stars (otherwise it is greyed and the tap says why), with the FOCUS ruler under the exposure row; tap it again, or ✕ on the loupe, to close both. Double-tap the picture also opens and closes the loupe. Drag the dashed box onto a few stars; moving it only zooms, it never focuses.",
            "Turn the FOCUS ruler (1x: about 1 m … 5 m, the scale reads true infinity at about 1.6 m; 3x: 2 m … ∞). Each star bright enough to measure gets a ring: red is soft, yellow closer, green sharpest, and the bar along the loupe's foot fills the same way for all of them: full and green is the sharpest found. The loupe shows rings on its 4 brightest stars. The rings are measured on the RAW at full resolution over the last second or two, so wait a moment after each move. Faint stars get no ring rather than a guess.",
            "At first green means the sharpest that star has been so far. Once you have turned past the sharpest point on both sides, Rawr finds that point from all the rings, and green then means close to it: turn back until they go green.",
            "Astro starts at the focus you last set there on that lens. After a move towards near, the lens goes a little past and comes back, so every value is reached the same way (the focus motor has a little play). While the loupe is open the viewfinder runs longer frames (VF in the exposure row), so the stars show and can be measured."
        ), "Astro: ★ FOCUS in the exposure row.",
            listOf("star focus", "star peaking", "infinity", "focus on stars", "astro focus", "loupe", "rings", "split")),
        e("night-vf", HelpTopic.Viewfinder, "Star view and its speed (Astro)", listOf("ASTRO", "FOCUS"), listOf(
            "VIEW in Astro's exposure row: STAR VIEW AUTO, ON or OFF (see Astro), and below it how long each star view frame is: 1/10, 1/5 (default), 1/2 or 1 s. The speed shows beside VIEW.",
            "Faster frames make framing and turning the focus smooth but show fewer faint stars; slower frames show more stars but the picture lags. Star peaking adds up the frames since the lens last moved, so the rings work at any speed. The photo itself is not affected.",
            "S next to it shows the frame the plan takes (Star trails: 10 s), with a lock: Astro sets it, and Astro always shoots wide open (f/1.63 on the 1x; the 3x is f/1.8)."
        ), "Astro: VIEW in the exposure row.",
            listOf("viewfinder speed", "fps", "frame rate", "laggy", "slow viewfinder", "vf", "refresh", "aperture")),
        e("level", HelpTopic.Viewfinder, "Level", listOf("TOOLS"), listOf(
            "A horizon line that turns into a bubble when you point up or down; it locks green when level."
        ), null, listOf("level", "horizon", "tilt", "bubble")),
        e("scopes", HelpTopic.Viewfinder, "Histogram, waveform, vectorscope", listOf("TOOLS"), listOf(
            "Show the brightness spread (histogram, waveform) and colour (vectorscope) of the live picture."
        ), null, listOf("scopes", "exposure", "clipping")),
        e("overlays", HelpTopic.Viewfinder, "Overlays", listOf("TOOLS"), listOf(
            "Raw highlights and shadows mark clipping on the sensor data; false colour maps brightness to colours."
        ), null, listOf("false colour", "false color", "zebras", "highlights", "shadows", "clipping")),

        // Processing
        e("jpeg-dng", HelpTopic.Processing, "JPEG and DNG", listOf("OUTPUT"), listOf(
            "JPEG is developed by Rawr; DNG keeps the RAW for editing elsewhere (with a preview so galleries show it). Ultra HDR JPEGs carry a gain map for HDR screens."
        ), "Settings → JPEG; Settings → RAW (DNG compression, and the base frame's DNG beside a merged photo).", listOf("raw", "dng", "jpeg", "ultra hdr", "format"), SettingsSection.Jpeg),
        e("hot-pixels", HelpTopic.Processing, "Hot pixels", listOf("RAW"), listOf(
            "Hot pixels are photosites that always read too bright: coloured dots in dark photos. Rawr removes them from the RAW before demosaicing, while each is still one pixel, so they never spread into a blob.",
            "Low, Medium and High set how hard one photo is searched for new ones, in its JPEG and in every frame of a merge. High can take faint stars for hot pixels: use Low for single photos of the night sky. Stars, Star trails and Long exp. clean their stacks by themselves.",
            "Learned pixels: one that stands out alone in two photos of the same lens is remembered and fixed from then on, at every level, and in the DNG too. A single photo's DNG gets only these, so a star is never removed from it by mistake. Photos saved as RAW only teach too. To teach a lens at once: Learned pixels → Learn from the next photo, cover the lens, take one photo.",
            "Off leaves the RAW as the sensor gave it."
        ), "Settings → RAW → Hot pixel cleanup and Learned pixels.",
            listOf("hot pixel", "stuck pixel", "dots", "specks", "warm", "learn", "teach", "dark frame", "raw", "dng"), SettingsSection.Dng),
        e("denoise-demosaic", HelpTopic.Processing, "Denoise, demosaic, highlights", listOf("PROCESSING"), listOf(
            "Denoise (single shots): colour noise only, measured from each photo, brightness grain and detail kept (upstream Rawr #218). Merges have their own switch, Multiframe → Chroma Denoise. Video keeps the older wavelet denoise with its sliders. Burst frames are single shots; stacks average them. Demosaic picks how colour is rebuilt from the sensor. Highlight reconstruction recovers clipped highlights.",
            "The HL button has its METHOD and COMPRESSION. Propagation takes the colour from around the blown area. Inpaint Opposed rebuilds it from the channels that aren't blown and can be compressed: higher keeps more in the brights, 0 leaves them white. Video runs it in the modes whose real-time profile has it: 1080p at first, 4K and Open Gate only if you switch it on there."
        ), "Settings → Image → Denoise / Demosaic / Highlight Reconstruction.",
            listOf("noise reduction", "demosaic", "amaze", "rcd", "highlight reconstruction"), SettingsSection.Image),
        e("keep-bright-areas", HelpTopic.Processing, "Keep bright areas", listOf("PROCESSING"), listOf(
            "In a dark scene Rawr brightens the photo after the sensor. A lit spot in it, sun on a floor or a wall by a lamp, can turn white that way although the RAW still holds it. Keep bright areas brings such spots back down with their detail, and leaves the rest of the picture as bright as it was. The exposure and the RAW don't change.",
            "It works by itself, only where a lit area would end up more than a stop over white. Daylight photos stay as they are, lamps stay white, and what the sensor itself clipped can't come back.",
            "It is for Photo mode and its viewfinder, and needs Rextone looks. Video, Pano, Burst, Astro and Long exp. don't use it. Rawr's DNG editor has the switch too, under Highlight recovery."
        ), "Settings → Image → Highlight Reconstruction → Keep bright areas.",
            listOf("highlights", "blown", "white", "bright", "dark room", "lit", "clipped", "local tone"), SettingsSection.HighlightReconstruction),
        e("fine-detail", HelpTopic.Processing, "Fine detail sharpening (experimental)", listOf("PROCESSING"), listOf(
            "A different capture sharpening (upstream Rawr #223): it lifts fine texture only where it stands above the photo's own measured noise, so flat areas and grain aren't sharpened. It replaces the usual capture sharpening at the same Low … Sharpest level. JPEG only; DNGs are not changed. Photos made with it say so in their JPEG description, so you can compare. The DNG editor has its own Fine detail switch under Capture sharpening."
        ), "Settings → Experimental → Fine Detail Sharpening; level: Capture Sharpening.",
            listOf("sharpening", "fine detail", "texture", "capture sharpening", "experimental"), SettingsSection.Experimental),
        e("lut-strength", HelpTopic.Processing, "LUT strength", listOf("LOOK"), listOf(
            "An imported LUT can be mixed in from 0 to 100 %, kept per LUT. Greyed while film is on. Not in Settings: tap the Look button on the viewfinder (left end of the lens row), pick a LUT profile, then set STRENGTH."
        ), null, listOf("lut", "profile", "strength", "cube")),

        // Troubleshooting
        e("dng-grey", HelpTopic.Troubleshooting, "DNG shows grey in the gallery", emptyList(), listOf(
            "Older DNGs have no preview; new ones do. Lightroom and Aves open both."
        ), null, listOf("grey", "gray", "placeholder", "google photos", "gallery")),

        e("focus-check", HelpTopic.Troubleshooting, "Focus check", listOf("DEBUG", "FOCUS"), listOf(
            "A test for manual focus at infinity. Put the phone on something steady with a far, detailed subject in the middle, in Photo, and start it: Rawr goes back to the camera, moves the 1x and each longer lens through known positions, from near and from far and also past the end of the focus scale, and measures how sharp the picture is at each. Autofocus is measured before and after.",
            "It takes about half a minute a lens and no photos. The lens and the focus mode come back at the end. The shutter, or leaving the camera, stops it. The results are in the log: export it with Export Diagnostic Bundle."
        ), "Settings > Debug > Focus check.",
            listOf("infinity", "manual focus", "test", "sharp", "calibrate", "lens"), SettingsSection.Debug),
        e("power-readout", HelpTopic.Troubleshooting, "Power readout", listOf("DEBUG"), listOf(
            "Shows what the app costs while you use it, without root: the power drawn from the battery (watts, a 10 second average), the phone's heat state, the battery temperature, Rawr's share of the CPU, its memory and the viewfinder's frame rate. The dot is the heat state: dim none, accent light, orange moderate, red severe. Tap the box for the full card; tap again to close it.",
            "The power is measured at the battery, so it only works unplugged; while charging the box shows USB. The same numbers go into Export Diagnostic Bundle every 10 seconds with what was on at the time (looks, Local tone, Dehaze, the tone editor, REF, scopes, recording), whether the readout is shown or not.",
            "The card's GPU row shows the GPU's clock and how busy it is, where Android lets an app read them (otherwise \"not readable\"). GPU mem, where the phone allows it, is all of Rawr's GPU memory; the Memory line leaves most of it out. Free RAM is how much memory the phone has left for other apps. LT skip is a test switch: while Local tone has nothing to compress it measures the scene on one frame in three instead of every frame. Tap it to compare the power with it on and off in one sitting."
        ), "Settings > Debug > Power Readout.",
            listOf("power", "battery", "watts", "heat", "temperature", "thermal", "cpu", "memory", "fps", "drain", "hot", "gpu", "clock", "skip"), SettingsSection.Debug),

        // Credits
        e("credits", HelpTopic.Credits, "Credits", emptyList(), listOf(
            "Rawr by Fidocia Wima Adityawarman; the Xiaomi 17 Ultra fork by Paulo Gonçalves (utalpt); spektrafilm by Andrea Volpato; other credits as in X14U_FEATURES.md and THIRD_PARTY_NOTICES.md."
        ), null, listOf("credits", "thanks", "license", "open source"))
    )

    fun byId(id: String?): HelpEntry? = all.firstOrNull { it.id == id }

    /** Entries holding every word of [query] in the heading, text, tags or keywords; heading matches first. */
    fun search(query: String): List<HelpEntry> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()
        return all.filter { entry ->
            val text = (listOf(entry.heading) + entry.body + listOfNotNull(entry.where) + entry.tags + entry.keywords)
                .joinToString(" ").lowercase()
            words.all { it in text }
        }.sortedBy { entry -> if (words.all { it in entry.heading.lowercase() }) 0 else 1 }
    }
}

/** X14U: which Help entry is open (Settings → Help); null = the topic list. Shared with the settings search. */
object HelpNav {
    var openId by mutableStateOf<String?>(null)
}
