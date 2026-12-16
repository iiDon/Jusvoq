package app.jusvoq.android

import android.animation.ValueAnimator
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val wordmark = FontFamily(Font(R.font.jusvoq_latin, FontWeight.Medium))
internal val arabic = FontFamily(Font(R.font.jusvoq_arabic, FontWeight.Medium))

internal fun sessionType(english: Boolean): Typography {
    val base = Typography()
    fun TextStyle.local() = copy(
        fontFamily = if (english) wordmark else arabic,
        letterSpacing = if (english) (-.12).sp else 0.sp
    )
    return base.copy(
        headlineLarge = base.headlineLarge.local(), headlineMedium = base.headlineMedium.local(),
        headlineSmall = base.headlineSmall.local(), titleLarge = base.titleLarge.local(),
        titleMedium = base.titleMedium.local(), titleSmall = base.titleSmall.local(),
        bodyLarge = base.bodyLarge.local(), bodyMedium = base.bodyMedium.local(),
        bodySmall = base.bodySmall.local(), labelLarge = base.labelLarge.local(),
        labelMedium = base.labelMedium.local(), labelSmall = base.labelSmall.local(),
        displayLarge = base.displayLarge.local(), displayMedium = base.displayMedium.local(),
        displaySmall = base.displaySmall.local()
    )
}

internal enum class Glyph(val data: String) {
    Settings("M10 2h4l.7 2.5 2 .9 2.3-1.2 2.8 4-1.9 2v3.6l1.9 2-2.8 4-2.3-1.2-2 .9L14 22h-4l-.7-2.5-2-.9L5 19.8l-2.8-4 1.9-2v-3.6l-1.9-2 2.8-4 2.3 1.2 2-.9Z M15.6 12a3.6 3.6 0 1 1-7.2 0 3.6 3.6 0 1 1 7.2 0"),
    Mic("M9 5a3 3 0 0 1 6 0v6a3 3 0 0 1-6 0Z M5 10v1a7 7 0 0 0 14 0v-1 M12 18v4 M9 22h6"),
    Muted("M9 5a3 3 0 0 1 6 0v6 M9 9v2a3 3 0 0 0 4.5 2.6 M5 10v1a7 7 0 0 0 12 5 M19 12v-2 M12 18v4 M9 22h6 M2 2l20 20"),
    Profile("M12 3l10 5-10 5L2 8Z M2 12l10 5 10-5 M2 16l10 5 10-5"),
    Globe("M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0 M2 12h20 M12 2Q4 12 12 22Q20 12 12 2Z"),
    Phone("M4 3h3q1 0 1.4 1.5L9.6 8 7.4 10.3q2 4 6.3 6.3l2.3-2.2 3.5 1.2Q21 16 21 17v3q0 2-3 1.6Q4 19 2.4 6 2 3 4 3Z"),
    End("M2 15q-1-3 1-4 9-6 18 0 2 1 1 4l-1 2-5-2v-3q-4-1-8 0v3l-5 2Z"),
    Speaker("M3 9h4l5-5v16l-5-5H3Z M16 8q4 4 0 8 M19 5q6 7 0 14"),
    Key("M21 8a6 6 0 0 1-7 6l-7 7H3v-4l7-7a6 6 0 1 1 11-2Z M16 7l1 1"),
    Screen("M8 2h8q3 0 3 3v14q0 3-3 3H8q-3 0-3-3V5q0-3 3-3Z M10 18h4"),
    Shield("M12 2l8 3v6q0 7-8 11-8-4-8-11V5Z M8.5 11.5l2.5 2.5 5-5"),
    Check("M4 12l5 5L20 6"),
    Down("M6 9l6 6 6-6"),
    Up("M12 20V4 M5 11l7-7 7 7"),
    Alert("M22 12a10 10 0 1 1-20 0 10 10 0 1 1 20 0 M12 7v6 M12 16v.1")
}

@Composable
internal fun SessionGlyph(icon: Glyph, size: Dp = 22.dp, tint: Color = LocalContentColor.current, label: String? = null) {
    val path = remember(icon) { PathParser().parsePathString(icon.data).toPath() }
    Canvas(Modifier.size(size).then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)) {
        scale(this.size.minDimension / 24f, pivot = Offset.Zero) {
            drawPath(path, tint, style = Stroke(1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Read the animation state in the drawing phase only. */
@Composable
internal fun Beacon(size: Dp, active: Boolean = false) {
    val dark = isSystemInDarkTheme()
    val blue = if (dark) Color(0xff3292ff) else Color(0xff4185ff)
    val breath = if (ValueAnimator.areAnimatorsEnabled()) {
        rememberInfiniteTransition(label = "Breathing").animateFloat(
            0f, 1f, infiniteRepeatable(tween(2200, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "Halo"
        )
    } else null
    val input = if (active) Call.level.collectAsState() else null
    val output = if (active) Call.voice.collectAsState() else null
    val centerColor = if (dark) Color(0xff1c2c49) else Color.White
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val pulse = (breath?.value ?: .5f) + maxOf(input?.value ?: 0f, output?.value ?: 0f).coerceIn(0f, 1f)
            val radius = this.size.minDimension / 2
            drawCircle(Brush.radialGradient(
                listOf(blue.copy(alpha = .36f), blue.copy(alpha = .15f), blue.copy(alpha = 0f)),
                radius = radius * (1.08f + pulse * .08f)
            ))
            for (index in 0..2) {
                val ring = radius * (.61f + index * .14f + pulse * .035f)
                drawCircle(blue.copy(alpha = .035f), ring)
                drawCircle(Brush.linearGradient(listOf(
                    Color.White.copy(alpha = if (dark) .23f else .84f),
                    blue.copy(alpha = .06f), blue.copy(alpha = .26f)
                )), ring, style = Stroke(1.dp.toPx()))
            }
            drawCircle(Brush.linearGradient(listOf(centerColor, centerColor.copy(alpha = .8f))), radius * .505f)
            drawCircle(Color.White.copy(alpha = if (dark) .16f else .9f), radius * .505f, style = Stroke(1.dp.toPx()))
        }
        Image(painterResource(R.drawable.jusvoq_symbol), null, Modifier.fillMaxSize(.405f))
    }
}
