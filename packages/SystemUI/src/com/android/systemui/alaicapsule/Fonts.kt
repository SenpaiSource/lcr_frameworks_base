package com.android.systemui.alaicapsule

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.os.Build

/**
 * Each maker has a font of its own, which may not be handed out with an app but is what its phones
 * write in already. Where phone and look do not match, Inter, an open font of very similar build,
 * takes its place.
 */
class Fonts private constructor(titles: Int, private val face: (Int) -> Typeface) {
    val light by lazy { face(300) }
    val regular by lazy { face(400) }
    val medium by lazy { face(500) }
    val semi by lazy { face(600) }
    val heavy by lazy { face(700) }
    /** For titles and times. */
    val bold by lazy { face(titles) }

    companion object {
        private val MAKERS = mapOf(
            Style.COLOR to setOf("oppo", "oneplus", "realme"),
            Style.ONE to setOf("samsung"),
            Style.ORIGIN to setOf("vivo", "iqoo"),
            Style.HARMONY to setOf("huawei"),
            // Apple writes only on its own phones, which this app does not run on.
            Style.IOS to emptySet(),
        )
        private val loaded = HashMap<Style, Fonts>()

        fun get(context: Context, style: Style): Fonts = synchronized(loaded) { loaded.getOrPut(style) {
            val titles = when (style) { Style.ONE -> 700; Style.IOS -> 500; else -> 600 }
            if (Build.MANUFACTURER.lowercase() in MAKERS.getValue(style)) Fonts(titles, ::system)
            else Fonts(titles) { inter(context.applicationContext ?: context, it, if (style == Style.ONE) 14 else 24) }
        } }

        private fun system(weight: Int) = Typeface.create(Typeface.DEFAULT, weight, false)

        private fun inter(context: Context, weight: Int, opticalSize: Int) = runCatching {
            val font = Font.Builder(context.assets, "inter.ttf")
                .setFontVariationSettings("'wght' $weight, 'opsz' $opticalSize").setWeight(weight).build()
            // Scripts that the font lacks come from the system.
            Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).setSystemFallback("sans-serif").build()
        }.getOrElse { system(weight) }
    }
}
