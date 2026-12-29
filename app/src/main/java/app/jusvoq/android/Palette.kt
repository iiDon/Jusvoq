package app.jusvoq.android

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.pow

/*
 * Every colour that is shared between the screens, the drawing board, the call island and the
 * overlay windows lives here, so ContrastTest measures the same values the app draws.
 * Colours are ARGB ints unless they are Compose colours.
 */

/** The app's Material colour schemes. Neutrals are set too: the Material defaults are tinted lavender. */
internal fun jusvoqScheme(dark: Boolean): ColorScheme = if (dark) darkColorScheme(
    background = Color(0xff0d111c), surface = Color(0xff171e2c),
    primary = Color(0xff9fc1ff), onPrimary = Color(0xff062355),
    secondaryContainer = Color(0xff20396a), onSecondaryContainer = Color(0xffdae8ff),
    onBackground = Color(0xffe7ecf6), onSurface = Color(0xffe7ecf6),
    surfaceVariant = Color(0xff253046), onSurfaceVariant = Color(0xffbdc8db), surfaceTint = Color(0xff9fc1ff),
    outline = Color(0xff8291ab), outlineVariant = Color(0xff2b364c),
    surfaceContainerLowest = Color(0xff0a0e17), surfaceContainerLow = Color(0xff141a27),
    surfaceContainer = Color(0xff1a2233), surfaceContainerHigh = Color(0xff1d2636),
    surfaceContainerHighest = Color(0xff2a3549),
    error = Color(0xffffb3ba), onError = Color(0xff5c0a18),
    errorContainer = Color(0xff4a1822), onErrorContainer = Color(0xffffdade)
) else lightColorScheme(
    background = Color(0xfff3f6fc), surface = Color.White,
    primary = Color(0xff1455dc), onPrimary = Color.White,
    secondaryContainer = Color(0xffe1ebff), onSecondaryContainer = Color(0xff072968),
    onBackground = Color(0xff0f1728), onSurface = Color(0xff0f1728),
    surfaceVariant = Color(0xffe6ecf7), onSurfaceVariant = Color(0xff52617a), surfaceTint = Color(0xff1455dc),
    outline = Color(0xff6b7a93), outlineVariant = Color(0xffd8e0ed),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xfff7f9fd),
    surfaceContainer = Color(0xfff0f4fb), surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xffe6ecf7),
    error = Color(0xffb3203a), onError = Color.White,
    errorContainer = Color(0xffffe6e8), onErrorContainer = Color(0xff6b0f1c)
)

/** The Start call button and the danger button, both with white text. */
internal object CallButtonColors {
    val START = Color(0xff1254df)
    val START_TOP = Color(0xff246bfa)
    val START_BOTTOM = Color(0xff104dd2)
    val DANGER = Color(0xffc52c44)
}

/** An input's unfocused outline is the secondary text colour at this opacity: 3:1 on every surface. */
internal const val FIELD_BORDER_ALPHA = .75f

/**
 * Colours a drawing can ask for by name. The mid-tone ones keep at least 3:1 against white and
 * black screens. White and black are explicit picks for a dark or a light screen.
 */
internal object InkColors {
    const val RED = 0xFFE5383B.toInt()
    const val ORANGE = 0xFFE96100.toInt()
    const val YELLOW = 0xFFAF8500.toInt()
    const val GREEN = 0xFF259E64.toInt()
    const val BLUE = 0xFF2F6BFF.toInt()
    const val PURPLE = 0xFF8B5CF6.toInt()
    const val PINK = 0xFFEC4899.toInt()
    const val WHITE = 0xFFFFFFFF.toInt()
    const val BLACK = 0xFF111111.toInt()

    val named = mapOf(
        "red" to RED, "orange" to ORANGE, "yellow" to YELLOW, "green" to GREEN, "blue" to BLUE,
        "purple" to PURPLE, "pink" to PINK, "white" to WHITE, "black" to BLACK,
    )
}

/**
 * A thin outline under every drawn mark, so it shows on any screen without changing the ink.
 * No single ink reaches 3:1 on white, light grey, mid grey and black at once (orange is 2.8:1 on
 * #E6E6E6 and 1.3:1 on #808080). Light and mid-tone inks get a dark outline, dark ink a light one,
 * whichever contrasts more with the ink. Partial opacity keeps it soft on screens where the ink
 * already shows. ContrastTest checks the ink-or-halo edge on white to black.
 */
internal object InkHalo {
    const val DARK = 0x9E000000.toInt() // 62% black
    const val LIGHT = 0x80FFFFFF.toInt() // 50% white
    /** How far the halo reaches past each side of the ink, in dp. */
    const val WIDTH_DP = 1.75f
    /** The soft ink-coloured glow outside the halo. Kept faint so it cannot wash out the halo's edge. */
    const val GLOW_ALPHA = 0x40
}

/** The halo for [ink]: light under dark ink, dark under everything else. Ink alpha is ignored. */
internal fun haloFor(ink: Int) = if (readableOn(ink or (0xFF shl 24)) == InkColors.WHITE) InkHalo.LIGHT else InkHalo.DARK

/** Dark panels the board and overlay draw over other apps. Alpha is part of the value. */
internal object PanelColors {
    const val CAPTION = 0xE6121826.toInt()
    const val CAPTION_EDGE = 0x40FFFFFF
    const val CARD = 0xF2121826.toInt()
    const val ANSWER = 0xF7121826.toInt()
    const val QUESTION = 0xFF121826.toInt()
    const val BUTTON = 0xFF263149.toInt()
    const val ALLOW = 0xFF2C69FF.toInt()
    const val SECONDARY_TEXT = 0xFFB8C2D9.toInt()
}

/** The call island is always black. */
internal object IslandColors {
    const val BACKGROUND = 0xFF000000.toInt()
    const val GREEN = 0xFF4ADE80.toInt()
    const val BLUE = 0xFF6EA8FF.toInt()
    const val ORANGE = 0xFFFF9A3C.toInt()
    const val RED = 0xFFFF453A.toInt()
    const val GREY = 0xFF9AA4B8.toInt()
    const val KEY = 0xFF2A2F3A.toInt()
}

/** The pointer: a dark arrowhead with a white rim, and a ring that ripples out when it taps. */
internal object PointerColors {
    const val BODY_TOP = 0xFF3A3F4D.toInt()
    const val BODY_BOTTOM = 0xFF07080C.toInt()
    const val RIM = 0xFFFFFFFF.toInt()
    const val DOT_CENTER = 0xFF85E0FF.toInt()
    const val DOT_EDGE = 0xFF1842DE.toInt()
    const val BLUE = 0xFF4DA3FF.toInt()
    const val VIOLET = 0xFF376BFF.toInt()
    const val PINK = 0xFF79C4FF.toInt()
    // The tap ring sits on any screen, so it uses mid-tone versions of the trail colours.
    const val RING_BLUE = 0xFF208BFF.toInt()
    const val RING_SKY = 0xFF008CFB.toInt()
}

/** WCAG 2.x relative luminance of an sRGB colour. Alpha is ignored. */
internal fun luminance(argb: Int): Double {
    fun channel(shift: Int): Double {
        val c = (argb shr shift and 255) / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
}

/** WCAG 2.x contrast ratio, 1 to 21. Both colours must be opaque. */
internal fun contrast(a: Int, b: Int): Double {
    val x = luminance(a)
    val y = luminance(b)
    return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
}

/** [fg] drawn over an opaque [bg], using fg's own alpha. */
internal fun composite(fg: Int, bg: Int): Int {
    val a = (fg ushr 24) / 255.0
    fun channel(shift: Int) = Math.round((fg shr shift and 255) * a + (bg shr shift and 255) * (1 - a)).toInt()
    return (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

/** White or black, whichever reads better on [fill]. At least 4.5:1 on any fill. */
internal fun readableOn(fill: Int) =
    if (contrast(InkColors.WHITE, fill) >= contrast(0xFF000000.toInt(), fill)) InkColors.WHITE else 0xFF000000.toInt()
