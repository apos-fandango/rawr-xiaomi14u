package com.rawr.camera.integration

import com.rawr.camera.settings.model.LensProfile
import com.rawr.camera.settings.preferences.LensProfileCodec
import com.rawr.camera.settings.preferences.BundledDcpProfiles
import org.json.JSONObject

data class DeviceCameraProfile(
    val id: String,
    val name: String,
    val description: String,
    val isDefault: Boolean,
    val lenses: List<LensProfile>
)

/** This device's built-in lenses (native built-in camera profile); the Lens settings start from these. */
object DeviceLensDefaults {
    /** The X14U lens list bundled with this fork (Java resource; read by [x14uLenses]). */
    internal const val X14U_RESOURCE = "/x14u/xiaomi_14_ultra_lenses.json"
    private const val X14U_DEVICE = "aurora"

    /**
     * X14U (Dec 20, user): on a Xiaomi 14 Ultra (every variant is device "aurora") the Lens settings start from this
     * fork's own lens list: aperture / DCG / 50 MP options, the 1x's video lens and the 50 MP routes, which the native
     * built-in profiles can't carry. No colour profiles (users add their own DCPs) and no per-lens overrides.
     */
    private val x14u: List<LensProfile>? by lazy {
        if (android.os.Build.DEVICE != X14U_DEVICE) null else x14uLenses()?.takeIf { it.isNotEmpty() }
    }

    /**
     * The bundled lens list on this device (X14U), or null where the defaults are the native built-in profile. With
     * no saved lens list the camera must get this one: the native side only knows its own built-in profiles.
     */
    val bundledLenses: List<LensProfile>? get() = x14u

    /** The bundled X14U lens list, or null when the resource is missing or doesn't decode. */
    internal fun x14uLenses(): List<LensProfile>? = runCatching {
        DeviceLensDefaults::class.java.getResourceAsStream(X14U_RESOURCE)?.bufferedReader()?.use {
            LensProfileCodec.decode(it.readText())
        }
    }.getOrNull()

    val profiles: List<DeviceCameraProfile> by lazy {
        val native = NativePreviewEngine().deviceCameraProfiles().toList().chunked(5).map { record ->
            DeviceCameraProfile(record[0], record[1], record[2], record[3].toBoolean(),
                BundledDcpProfiles.defaults(record[0], LensProfileCodec.decode(record[4]).orEmpty()))
        }
        x14u?.let { lenses ->
            listOf(DeviceCameraProfile("xiaomi_14_ultra", "Xiaomi 14 Ultra",
                "Rawr X14U's lenses: aperture, DCG, 50 MP and the 1x's video lens", true, lenses)) +
                native.map { it.copy(isDefault = false) }
        } ?: native
    }

    val lenses: List<LensProfile> by lazy {
        x14u ?: run {
            val raw = NativePreviewEngine().builtInCameraProfile()
            BundledDcpProfiles.defaults(JSONObject(raw).optString("id"), LensProfileCodec.decode(raw).orEmpty())
        }
    }
}
