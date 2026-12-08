package com.instantshare.app

import android.content.Context
import org.json.JSONObject

/** One set of edit values. Same meaning as the desktop version's presets. */
data class Edit(
    val brightness: Float = 1f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val warmth: Float = 0f,     // -50..50, positive = warmer
    val sharpen: Float = 0f,    // 0 = off, up to 2
    val vignette: Float = 0f,   // 0..1
    val grayscale: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("brightness", brightness.toDouble()).put("contrast", contrast.toDouble())
        .put("saturation", saturation.toDouble()).put("warmth", warmth.toDouble())
        .put("sharpen", sharpen.toDouble()).put("vignette", vignette.toDouble())
        .put("grayscale", grayscale)

    companion object {
        fun fromJson(o: JSONObject) = Edit(
            o.optDouble("brightness", 1.0).toFloat(), o.optDouble("contrast", 1.0).toFloat(),
            o.optDouble("saturation", 1.0).toFloat(), o.optDouble("warmth", 0.0).toFloat(),
            o.optDouble("sharpen", 0.0).toFloat(), o.optDouble("vignette", 0.0).toFloat(),
            o.optBoolean("grayscale", false),
        )
    }
}

object Presets {
    val all: LinkedHashMap<String, Pair<String, Edit>> = linkedMapOf(
        "natural" to ("Natural" to Edit(1.03f, 1.05f, 1.05f, 3f, 0.6f, 0f)),
        "wedding_warm" to ("Wedding Warm" to Edit(1.08f, 1.08f, 1.1f, 12f, 0.8f, 0.25f)),
        "bright_airy" to ("Bright & Airy" to Edit(1.15f, 0.95f, 0.92f, 4f, 0.5f, 0f)),
        "vivid" to ("Vivid Party" to Edit(1.05f, 1.15f, 1.3f, 0f, 1f, 0.2f)),
        "moody" to ("Moody" to Edit(0.95f, 1.2f, 0.85f, -6f, 0.8f, 0.45f)),
        "black_white" to ("Black & White" to Edit(1.05f, 1.2f, 1f, 0f, 0.8f, 0.3f, grayscale = true)),
        "none" to ("No edit (original)" to Edit()),
    )
    fun label(key: String) = all[key]?.first ?: key
}

/** All app settings, stored in SharedPreferences. */
class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var eventName: String
        get() = p.getString("eventName", "My Event")!!
        set(v) = p.edit().putString("eventName", v.trim().take(80).ifEmpty { "My Event" }).apply()
    var preset: String
        get() = p.getString("preset", "wedding_warm")!!
        set(v) = p.edit().putString("preset", v).remove("custom").apply()
    /** Slider overrides on top of the preset, or null. */
    var custom: Edit?
        get() = p.getString("custom", null)?.let { Edit.fromJson(JSONObject(it)) }
        set(v) = p.edit().apply { if (v == null) remove("custom") else putString("custom", v.toJson().toString()) }.apply()
    var watermarkText: String
        get() = p.getString("watermark", "")!!
        set(v) = p.edit().putString("watermark", v.trim()).apply()
    var useLogo: Boolean
        get() = p.getBoolean("useLogo", false)
        set(v) = p.edit().putBoolean("useLogo", v).apply()
    var maxSize: Int
        get() = p.getInt("maxSize", 2400)
        set(v) = p.edit().putInt("maxSize", v.coerceIn(800, 6000)).apply()
    var quality: Int
        get() = p.getInt("quality", 90)
        set(v) = p.edit().putInt("quality", v.coerceIn(50, 100)).apply()
    var publicUrl: String
        get() = p.getString("publicUrl", "")!!
        set(v) = p.edit().putString("publicUrl", v.trim().trimEnd('/')).apply()
    var port: Int
        get() = p.getInt("port", 8080)
        set(v) = p.edit().putInt("port", v.coerceIn(1024, 65535)).apply()
    var saveToGallery: Boolean
        get() = p.getBoolean("saveToGallery", true)
        set(v) = p.edit().putBoolean("saveToGallery", v).apply()
    var ftpEnabled: Boolean
        get() = p.getBoolean("ftpEnabled", true)
        set(v) = p.edit().putBoolean("ftpEnabled", v).apply()
    var ftpPort: Int
        get() = p.getInt("ftpPort", 2121)
        set(v) = p.edit().putInt("ftpPort", v.coerceIn(1024, 65535)).apply()
    var ftpUser: String
        get() = p.getString("ftpUser", "camera")!!
        set(v) = p.edit().putString("ftpUser", v.trim()).apply()
    var ftpPass: String
        get() = p.getString("ftpPass", "camera")!!
        set(v) = p.edit().putString("ftpPass", v).apply()
    var galleryImport: Boolean
        get() = p.getBoolean("galleryImport", false)
        set(v) = p.edit().putBoolean("galleryImport", v).apply()
    /** Only import phone-gallery photos whose folder contains this text (e.g. "Creators" or "Camera Connect"). */
    var galleryFolder: String
        get() = p.getString("galleryFolder", "")!!
        set(v) = p.edit().putString("galleryFolder", v.trim()).apply()

    fun currentEdit(): Edit = custom ?: Presets.all[preset]?.second ?: Edit()
    fun eventSlug(): String = slugify(eventName)

    companion object {
        fun slugify(s: String): String =
            java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFKD)
                .replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifEmpty { "event" }
    }
}
