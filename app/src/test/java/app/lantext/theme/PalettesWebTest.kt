package app.lantext.theme

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The computer inbox gets its palettes from generated blocks in styles.css and
 * app.js. This test fails when they drift from [Palettes]; run it with
 * UPDATE_WEB_PALETTES=1 to rewrite them.
 */
class PalettesWebTest {
    @Test
    fun stylesCssMatchesPalettes() = check("styles.css", "/* palettes:begin */", "/* palettes:end */", css())

    @Test
    fun appJsMatchesPalettes() = check("app.js", "// palettes:begin", "// palettes:end", js())

    @Test
    fun legacyIdsResolveForward() {
        assertEquals("tokyo_night", Palettes.resolve(null))
        assertEquals("tokyo_night", Palettes.resolve("nope"))
        assertEquals("nord", Palettes.resolve("Nord"))
        assertEquals("deep_ocean", Palettes.resolve("fern"))
        Palettes.LEGACY.values.forEach { assertEquals(it, Palettes.resolve(it)) }
    }

    private fun hex(c: Long) = "#%06x".format(c and 0xFFFFFF)

    private fun css(): String = buildString {
        for (p in Palettes.ALL) {
            for (dark in listOf(false, true)) {
                val c = p.colors(dark)
                val mode = if (dark) "dark" else "light"
                append("html[data-palette=\"${p.id}\"][data-resolved=\"$mode\"] {\n")
                append("  --bg: ${hex(c.background)};\n")
                append("  --surface: ${hex(c.surface)};\n")
                append("  --surface-2: ${hex(c.surfaceVariant)};\n")
                append("  --ink: ${hex(c.onSurface)};\n")
                append("  --muted: ${hex(c.muted)};\n")
                append("  --line: ${hex(c.outline)};\n")
                append("  --primary: ${hex(c.primary)};\n")
                append("  --on-primary: ${hex(c.onPrimary)};\n")
                append("  --primary-container: ${hex(c.primaryContainer)};\n")
                append("  --on-primary-container: ${hex(c.onPrimaryContainer)};\n")
                append("  --primary-strong: ${hex(c.secondary)};\n")
                append("  --incoming: ${hex(c.surfaceVariant)};\n")
                append("  --outgoing: ${hex(c.primary)};\n")
                append("  --outgoing-ink: ${hex(c.onPrimary)};\n")
                append("  --danger: ${hex(c.error)};\n")
                append("  --glow: ${if (p.glass) hex(c.primary) else "transparent"};\n")
                append("}\n")
            }
        }
    }

    private fun js(): String = buildString {
        append("const PALETTES = [\n")
        for (p in Palettes.ALL) {
            val swatch = listOf(p.light.primary, p.dark.primary, p.light.background).joinToString(", ") { "\"${hex(it)}\"" }
            append("  { id: \"${p.id}\", name: \"${p.label}\", swatch: [$swatch] },\n")
        }
        append("];\n")
        append("const DEFAULT_PALETTE = \"${Palettes.DEFAULT}\";\n")
        append("const LEGACY_PALETTES = {")
        append(Palettes.LEGACY.entries.joinToString(", ") { "${it.key}: \"${it.value}\"" })
        append("};\n")
    }

    private fun check(name: String, begin: String, end: String, generated: String) {
        val file = listOf(File("src/main/assets/web/$name"), File("app/src/main/assets/web/$name")).first { it.isFile }
        val text = file.readText()
        val start = text.indexOf(begin).also { require(it >= 0) { "$begin missing in $name" } } + begin.length + 1
        val stop = text.indexOf(end)
        val current = text.substring(start, stop)
        if (current != generated && System.getenv("UPDATE_WEB_PALETTES") == "1") {
            file.writeText(text.substring(0, start) + generated + text.substring(stop))
            return
        }
        assertEquals("$name palettes are out of date; rerun with UPDATE_WEB_PALETTES=1", generated, current)
    }
}
