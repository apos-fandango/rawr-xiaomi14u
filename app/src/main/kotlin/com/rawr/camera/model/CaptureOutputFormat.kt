package com.rawr.camera.model

/** Primary export choice; a capture always has at least one requested format. */
enum class CaptureOutputFormat(val dng: Boolean, val jpeg: Boolean, val label: String) {
    DngAndJpeg(true, true, "RAW + JPEG"),
    Jpeg(false, true, "JPEG"),
    Dng(true, false, "RAW");

    fun next() = entries[(ordinal + 1) % entries.size]
    companion object {
        /** X14U: Pano with the merge on (DNG only isn't offered then). */
        @Volatile var jpegRequired = false

        /** X14U Night STAR TRAILS (Dec 18, user): the format is held at RAW + JPEG (the frames are DNG anyway). */
        @Volatile var dngAndJpegLocked = false

        fun from(dng: Boolean, jpeg: Boolean) = when {
            !jpeg -> Dng
            dng -> DngAndJpeg
            else -> Jpeg
        }

        /** The format a capture uses: DNG on a DNG-only (200 MP) lens, else the chosen one. */
        fun from(dng: Boolean, jpeg: Boolean, dngOnly: Boolean) = if (dngOnly) Dng else from(dng, jpeg)
    }
}
