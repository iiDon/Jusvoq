package app.jusvoq.android

import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WCAG 2.x contrast of every foreground and background pair the app draws, in both themes.
 * Normal text needs 4.5:1. Large text and graphics that carry meaning (icons, borders, the pointer
 * and drawing ink) need 3:1. Ratios are measured on the colours the app really uses (Palette.kt
 * and the Material defaults for anything the scheme leaves unset).
 */
class ContrastTest {
    private val failures = mutableListOf<String>()
    private var pairs = 0

    private fun check(name: String, fg: Int, bg: Int, min: Double) {
        pairs++
        val ratio = contrast(fg, bg)
        if (ratio < min) failures += "%s: %.2f:1 (needs %.1f)".format(name, ratio, min)
    }

    private fun done() = assertTrue("${failures.size} of $pairs pairs fail:\n" + failures.joinToString("\n"), failures.isEmpty())

    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    // Typical screens the board and the island's neighbours sit on.
    private val lightScreens = listOf(white, 0xFFF3F6FC.toInt(), 0xFFF2F2F2.toInt())
    private val darkScreens = listOf(black, 0xFF0D111C.toInt(), 0xFF171E2C.toInt(), 0xFF121212.toInt())
    private val screens = lightScreens + darkScreens + 0xFF808080.toInt()

    @Test
    fun themeTextOnItsSurfacesAndContainers() {
        for (dark in listOf(true, false)) {
            val c = jusvoqScheme(dark)
            val theme = if (dark) "dark" else "light"
            // AlertDialog and menus use surfaceContainerHigh.
            val surfaces = mapOf(
                "background" to c.background, "surface" to c.surface, "dialog" to c.surfaceContainerHigh,
            )
            for ((name, bg) in surfaces) {
                check("$theme onBackground on $name", c.onBackground.toArgb(), bg.toArgb(), 4.5)
                check("$theme onSurface on $name", c.onSurface.toArgb(), bg.toArgb(), 4.5)
                check("$theme onSurfaceVariant on $name", c.onSurfaceVariant.toArgb(), bg.toArgb(), 4.5)
                check("$theme primary text on $name", c.primary.toArgb(), bg.toArgb(), 4.5)
                check("$theme error text on $name", c.error.toArgb(), bg.toArgb(), 4.5)
                // Borders, the focus ring and the check mark.
                check("$theme primary graphic on $name", c.primary.toArgb(), bg.toArgb(), 3.0)
                check("$theme outline on $name", c.outline.toArgb(), bg.toArgb(), 3.0)
            }
            check("$theme onSurfaceVariant on secondaryContainer", c.onSurfaceVariant.toArgb(), c.secondaryContainer.toArgb(), 4.5)
            check("$theme primary on secondaryContainer", c.primary.toArgb(), c.secondaryContainer.toArgb(), 4.5)
            check("$theme onSecondaryContainer on secondaryContainer", c.onSecondaryContainer.toArgb(), c.secondaryContainer.toArgb(), 4.5)
            // A call switch that is on swaps the container pair.
            check("$theme secondaryContainer on onSecondaryContainer", c.secondaryContainer.toArgb(), c.onSecondaryContainer.toArgb(), 4.5)
            check("$theme onPrimary on primary", c.onPrimary.toArgb(), c.primary.toArgb(), 4.5)
            check("$theme onErrorContainer on errorContainer", c.onErrorContainer.toArgb(), c.errorContainer.toArgb(), 4.5)
            check("$theme onError on error", c.onError.toArgb(), c.error.toArgb(), 4.5)
        }
        done()
    }

    @Test
    fun inputBorderKeepsThreeToOneOnEverySurface() {
        for (dark in listOf(true, false)) {
            val c = jusvoqScheme(dark)
            val border = (c.onSurfaceVariant.toArgb() and 0x00FFFFFF) or ((FIELD_BORDER_ALPHA * 255).toInt() shl 24)
            for ((name, bg) in mapOf("background" to c.background, "surface" to c.surface, "dialog" to c.surfaceContainerHigh)) {
                check("${if (dark) "dark" else "light"} unfocused input border on $name", composite(border, bg.toArgb()), bg.toArgb(), 3.0)
            }
        }
        done()
    }

    @Test
    fun whiteButtonTextOnCallAndDangerButtons() {
        for ((name, fill) in mapOf(
            "Start call top" to CallButtonColors.START_TOP, "Start call" to CallButtonColors.START,
            "Start call bottom" to CallButtonColors.START_BOTTOM, "Stop and delete" to CallButtonColors.DANGER,
        )) check("white on $name", white, fill.toArgb(), 4.5)
        done()
    }

    @Test
    fun islandTextAndIconsOnItsBlackBody() {
        val body = IslandColors.BACKGROUND
        check("status text", white, body, 4.5)
        for ((name, tint) in mapOf(
            "green" to IslandColors.GREEN, "blue" to IslandColors.BLUE, "orange" to IslandColors.ORANGE,
            "red" to IslandColors.RED, "grey" to IslandColors.GREY,
        )) {
            check("$name timer", tint, body, 4.5)
            check("$name wave bars", tint, body, 3.0)
        }
        check("muted mic icon", IslandColors.RED, body, 3.0)
        check("end icon on red", white, IslandColors.RED, 3.0)
        check("idle control icon on key", white, IslandColors.KEY, 3.0)
        check("active control icon", black, white, 3.0)
        done()
    }

    @Test
    fun captionsAndPanelsOverLightAndDarkScreens() {
        for (screen in screens) {
            val at = "over %06X".format(screen and 0xFFFFFF)
            // The panels are translucent, so the screen behind them shows through a little.
            check("caption text $at", white, composite(PanelColors.CAPTION, screen), 4.5)
            check("callout card text $at", white, composite(PanelColors.CARD, screen), 4.5)
            check("answer text $at", white, composite(PanelColors.ANSWER, screen), 4.5)
            check("answer Done button text $at", white, PanelColors.BUTTON, 4.5)
        }
        check("question title", white, PanelColors.QUESTION, 4.5)
        check("question detail", PanelColors.SECONDARY_TEXT, PanelColors.QUESTION, 4.5)
        check("Allow button", white, PanelColors.ALLOW, 4.5)
        check("Decline button", white, PanelColors.BUTTON, 4.5)
        done()
    }

    @Test
    fun pointerShowsOnLightAndDarkScreens() {
        for (screen in lightScreens) {
            check("pointer body top over %06X".format(screen and 0xFFFFFF), PointerColors.BODY_TOP, screen, 3.0)
            check("pointer body bottom over %06X".format(screen and 0xFFFFFF), PointerColors.BODY_BOTTOM, screen, 3.0)
        }
        for (screen in darkScreens) check("pointer rim over %06X".format(screen and 0xFFFFFF), PointerColors.RIM, screen, 3.0)
        check("rim against body top", PointerColors.RIM, PointerColors.BODY_TOP, 3.0)
        check("rim against body bottom", PointerColors.RIM, PointerColors.BODY_BOTTOM, 3.0)
        check("dot edge inside the rim", PointerColors.DOT_EDGE, PointerColors.RIM, 3.0)
        for (screen in lightScreens + darkScreens) {
            val at = "over %06X".format(screen and 0xFFFFFF)
            check("tap ring blue $at", PointerColors.RING_BLUE, screen, 3.0)
            check("tap ring violet $at", PointerColors.VIOLET, screen, 3.0)
            check("tap ring sky $at", PointerColors.RING_SKY, screen, 3.0)
        }
        done()
    }

    @Test
    fun midToneInksShowOnEveryLightAndDarkScreen() {
        val midTone = InkColors.named - "white" - "black"
        assertEquals(setOf("red", "orange", "yellow", "green", "blue", "purple", "pink"), midTone.keys)
        for ((name, ink) in midTone + ("default" to InkColors.ORANGE)) {
            for (screen in lightScreens + darkScreens) check("$name ink over %06X".format(screen and 0xFFFFFF), ink, screen, 3.0)
        }
        done()
    }

    @Test
    fun whiteAndBlackInkShowOnTheScreenTheyAreMeantFor() {
        for (screen in darkScreens) check("white ink over %06X".format(screen and 0xFFFFFF), InkColors.WHITE, screen, 3.0)
        for (screen in lightScreens) check("black ink over %06X".format(screen and 0xFFFFFF), InkColors.BLACK, screen, 3.0)
        done()
    }

    @Test
    fun everyInkOrItsHaloStandsOutOnAnyScreen() {
        // The board draws over any app, so one ink colour cannot suit every screen. The halo under
        // the ink must give the mark a 3:1 edge: either the halo against the screen (the mark's
        // outline) or the ink against the halo (the line inside it). The ink's faint glow tints
        // the screen just outside the halo, so both plain and tinted screens are checked.
        val anyScreen = listOf(white, 0xFFE6E6E6.toInt(), 0xFF808080.toInt(), 0xFF121212.toInt(), black)
        val inks = InkColors.named + ("default" to InkColors.ORANGE) + mapOf(
            "tap ring blue" to PointerColors.RING_BLUE, "tap ring violet" to PointerColors.VIOLET,
            "tap ring sky" to PointerColors.RING_SKY,
        )
        for ((name, ink) in inks) for (screen in anyScreen) {
            val glow = (InkHalo.GLOW_ALPHA shl 24) or (ink and 0xFFFFFF)
            for ((at, behind) in listOf("" to screen, " with glow" to composite(glow, screen))) {
                val halo = composite(haloFor(ink), behind)
                pairs++
                val edge = maxOf(contrast(halo, behind), contrast(ink, halo))
                if (edge < 3.0) failures += "%s ink or halo over %06X%s: %.2f:1 (needs 3.0)".format(name, screen and 0xFFFFFF, at, edge)
            }
        }
        done()
    }

    @Test
    fun haloIsLightUnderDarkInkAndDarkUnderLightInk() {
        assertEquals(InkHalo.LIGHT, haloFor(InkColors.BLACK))
        for (ink in listOf(InkColors.WHITE, InkColors.ORANGE, InkColors.YELLOW, InkColors.GREEN, InkColors.PINK)) {
            assertEquals(InkHalo.DARK, haloFor(ink))
        }
        // Partial opacity: soft on screens where the ink already shows.
        assertTrue(InkHalo.DARK ushr 24 in 1..254 && InkHalo.LIGHT ushr 24 in 1..254)
        assertTrue(InkHalo.WIDTH_DP in 1.5f..2f)
    }

    @Test
    fun tagAndBadgeTextReadsOnEveryInkFill() {
        for ((name, ink) in InkColors.named + ("default" to InkColors.ORANGE)) {
            check("tag text on $name", readableOn(ink), ink, 4.5)
        }
        done()
    }

    @Test
    fun readableOnPicksAReadableColourForAnyFill() {
        // A model can ask for any #RRGGBB, so the text colour must work for all of them.
        var worst = 21.0
        for (r in 0..255 step 5) for (g in 0..255 step 5) for (b in 0..255 step 5) {
            val fill = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            worst = minOf(worst, contrast(readableOn(fill), fill))
        }
        assertTrue("worst text contrast on a fill is $worst", worst >= 4.5)
    }

    @Test
    fun contrastMathMatchesTheWcagDefinition() {
        assertEquals(21.0, contrast(white, black), 1e-9)
        assertEquals(1.0, contrast(0xFF123456.toInt(), 0xFF123456.toInt()), 1e-9)
        // Published reference value: #767676 on white is the lightest grey that passes 4.5:1.
        assertEquals(4.54, contrast(0xFF767676.toInt(), white), 0.01)
        assertEquals(0xFF808080.toInt(), composite(0x80FFFFFF.toInt(), black) and 0xFF808080.toInt())
    }
}
