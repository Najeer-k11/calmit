package com.ndev.calmit

import android.provider.Settings
import android.view.View

/**
 * System glass on OriginOS 7. Uses undocumented View methods that vivo added, so every call is
 * guarded. When apply() returns false, GlassPanel draws its own glass instead.
 * Calmit is always dark, so only the dark styles are used.
 */
object VivoGlass {
    private val supported by lazy {
        runCatching {
            Class.forName("android.util.FtFeature")
                .getMethod("isFeatureSupport", String::class.java)
                .invoke(null, "vivo.software.glasseffectos7") as Boolean
        }.getOrDefault(false)
    }

    fun apply(view: View, radiusPx: Float): Boolean {
        val applied = runCatching { applyOrThrow(view, radiusPx) }.getOrDefault(false)
        if (!applied) runCatching { View::class.java.getMethod("clearMaterial").invoke(view) }
        return applied
    }

    private fun applyOrThrow(view: View, radiusPx: Float): Boolean {
        val resolver = view.context.contentResolver
        if (!supported || Settings.System.getInt(resolver, "realtime_blur_state", 0) != 1) return false
        val style = when (Settings.Secure.getInt(resolver, "vivo_textures_effects_state", 1)) {
            0 -> 411    // strong
            1 -> 412    // medium
            else -> 256 // soft, frosted
        }
        val int = Int::class.javaPrimitiveType
        val ok = View::class.java.getMethod("setMaterial", int, int)
            .invoke(view, style, 1) as Boolean // 1 = blur the content behind it in this window
        View::class.java.getMethod("setMaterialCornerRadius", Float::class.javaPrimitiveType)
            .invoke(view, radiusPx)
        View::class.java.getMethod("enableMaterialG2Style", Boolean::class.javaPrimitiveType)
            .invoke(view, true)
        return ok
    }
}
