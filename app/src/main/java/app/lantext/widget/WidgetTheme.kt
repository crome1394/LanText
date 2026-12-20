package app.lantext.widget

import android.content.Context
import android.content.res.Configuration
import app.lantext.data.AppSettings
import app.lantext.theme.Palettes

data class WidgetColors(
    val background: Int,
    val title: Int,
    val status: Int,
    val button: Int,
    val buttonText: Int,
)

object WidgetTheme {
    val MODES = setOf("auto", "light", "dark")

    fun normalizePalette(raw: String?): String = Palettes.resolve(raw)

    fun normalizeMode(raw: String?): String {
        val id = raw?.trim()?.lowercase().orEmpty()
        return if (id in MODES) id else "auto"
    }

    fun colors(context: Context, settings: AppSettings): WidgetColors {
        val dark = when (normalizeMode(settings.webMode)) {
            "dark" -> true
            "light" -> false
            else -> {
                val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                night == Configuration.UI_MODE_NIGHT_YES
            }
        }
        return colors(normalizePalette(settings.webPalette), dark)
    }

    /** Dark: a surface card with an accent button. Light: an accent card with a paper button. */
    fun colors(palette: String, dark: Boolean): WidgetColors {
        val c = Palettes.get(palette).colors(dark)
        return if (dark) {
            WidgetColors(argb(c.surface), argb(c.onSurface), argb(c.muted), argb(c.primary), argb(c.onPrimary))
        } else {
            WidgetColors(argb(c.primary), argb(c.onPrimary), argb(c.onPrimary) and STATUS_ALPHA_MASK, argb(c.onPrimary), argb(c.primary))
        }
    }

    /** Status text on the accent card, a little softer than the title. */
    private const val STATUS_ALPHA_MASK = 0xD9FFFFFF.toInt()

    private fun argb(color: Long): Int = color.toInt()
}
