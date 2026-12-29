package app.jusvoq.android

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri

/** Where a user reviews this app's share of their plan, sets a limit or disconnects it. */
private const val USAGE = "https://chatgpt.com/settings/usage"

private fun Context.openUsage() {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, USAGE.toUri())) }
}

@Composable
internal fun ChatGptLogo(size: Dp, tint: Color) = Icon(painterResource(R.drawable.chatgpt_logo), null, Modifier.size(size), tint)

/** OpenAI's approved button: its logo and wording, black, or white on a dark screen. */
@Composable
internal fun ChatGptButton(label: String, click: () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ink = if (dark) Color.Black else Color.White
    Surface(click, Modifier.fillMaxWidth(), shape = CircleShape, color = if (dark) Color.White else Color.Black, contentColor = ink) {
        Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
            ChatGptLogo(21.dp, ink)
            Text(label, Modifier.weight(1f, fill = false), fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        }
    }
}

/** Says that requests use the plan, with the way to manage it. Wraps under large text. */
@Composable
internal fun PlanInUse(longTasks: Boolean = false) {
    val ctx = LocalContext.current
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChatGptLogo(18.dp, colors.onSurface)
            Text(if (longTasks) tr("Long tasks use your ChatGPT plan", "المهام الطويلة تستخدم اشتراكك في ChatGPT")
                else tr("Using ChatGPT plan", "يستخدم اشتراك ChatGPT"), style = MaterialTheme.typography.bodyMedium)
        }
        CardAction({ ctx.openUsage() }) { Text(tr("Manage usage", "إدارة الاستخدام")) }
    }
}

/** A problem with the plan. A usage limit puts Manage usage first, as OpenAI asks. */
@Composable
internal fun PlanNotice(problem: PlanProblem, detail: String) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().background(colors.errorContainer, RoundedCornerShape(18.dp)).padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ChatGptLogo(20.dp, colors.onErrorContainer)
            Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                Text(tr(problem.said.en, problem.said.ar), color = colors.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
                if (detail.isNotEmpty()) Text(displayIdentifier(detail), color = colors.onErrorContainer, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (problem.usage) Button({ ctx.openUsage() }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(tr("Manage usage", "إدارة الاستخدام"))
        }
    }
}

/** The plan during a Gemini call that hands long tasks to it: what is wrong with it, or that it is in use. */
@Composable
internal fun LongTasksPlan(state: PlanState, compact: Boolean = false) {
    val problem = state.problem ?: PlanProblem.SignInAgain.takeIf { state.status == PlanStatus.SignedOut || state.status == PlanStatus.NotAllowed }
    if (problem != null) PlanNotice(problem, state.detail) else if (!compact) PlanInUse(longTasks = true)
}

/** Connecting, using and leaving a ChatGPT plan. [use] is offered when signed in but not yet chosen for calls. */
@Composable
internal fun ChatGptConnection(p: Prefs, begin: () -> Unit = {}, longTasks: Boolean = false, use: (() -> Unit)? = null) {
    val ctx = LocalContext.current
    val session = p.chatGpt
    val state by session.state.collectAsState()
    val signIn = { another: Boolean ->
        begin()
        session.signIn(another, SystemBrowser(ctx.applicationContext, p.english))
        Unit
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (state.status) {
            PlanStatus.SignedOut, PlanStatus.NotAllowed -> {
                Note(tr("Use your ChatGPT plan here, with no API key. Requests count toward your plan or credits. Jusvoq doesn't charge you.",
                    "استخدم اشتراكك في ChatGPT هنا بدون مفتاح API. تُحسب الطلبات من اشتراكك أو رصيدك، ولا يأخذ Jusvoq أي رسوم."))
                if (state.known && state.email.isNotEmpty()) Note(displayIdentifier(state.email))
                ChatGptButton(tr("Continue with ChatGPT", "المتابعة باستخدام ChatGPT")) { signIn(false) }
                if (state.status == PlanStatus.NotAllowed) CardAction({ session.signOut() }) { Text(tr("Sign out", "تسجيل الخروج")) }
                else if (state.known) CardAction({ signIn(true) }) { Text(tr("Use a different account", "استخدام حساب آخر")) }
            }
            PlanStatus.Waiting -> {
                Progress(tr("Finish signing in in your browser, then return here.", "أكمل تسجيل الدخول في المتصفح ثم ارجع هنا."))
                CardAction({ session.cancel() }) { Text(tr("Cancel sign-in", "إلغاء تسجيل الدخول")) }
            }
            PlanStatus.Finishing -> Progress(tr("Finishing sign-in…", "نكمل تسجيل الدخول…"))
            PlanStatus.SigningOut -> Progress(tr("Signing out…", "جارٍ تسجيل الخروج…"))
            PlanStatus.Ready -> {
                if (use != null) {
                    Note(tr("You're signed in to ChatGPT.", "أنت مسجّل الدخول في ChatGPT."))
                    ChatGptButton(tr("Use your ChatGPT plan", "استخدم اشتراكك في ChatGPT"), use)
                } else {
                    PlanInUse(longTasks)
                    if (state.email.isNotEmpty()) Note(displayIdentifier(state.email))
                    CardAction({ session.signOut() }) { Text(tr("Sign out of ChatGPT", "تسجيل الخروج من ChatGPT")) }
                }
            }
        }
        state.problem?.let { PlanNotice(it, state.detail) }
    }
}

@Composable
private fun Progress(label: String) = Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
    Text(label, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
}

/** Shown once, after the first sign-in that really uses the plan. */
@Composable
internal fun PlanWelcome(longTasks: Boolean, close: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(onDismissRequest = close, modifier = readingOrder, icon = { ChatGptLogo(32.dp, colors.onSurface) },
        title = { Text(tr("You're using your ChatGPT plan", "أنت تستخدم اشتراكك في ChatGPT"), textAlign = TextAlign.Center) },
        text = {
            Text(if (longTasks) tr("Long tasks in your Gemini calls now use your ChatGPT plan. You can manage usage in ChatGPT settings.",
                "تستخدم المهام الطويلة في مكالمات Gemini الآن اشتراكك في ChatGPT. تقدر تدير الاستخدام من إعدادات ChatGPT.")
                else tr("Jusvoq's requests now use your ChatGPT plan. You can manage usage in ChatGPT settings.",
                "تستخدم طلبات Jusvoq الآن اشتراكك في ChatGPT. تقدر تدير الاستخدام من إعدادات ChatGPT."),
                Modifier.verticalScroll(rememberScrollState()))
        },
        dismissButton = { TextButton({ ctx.openUsage() }) { Text(tr("Manage usage", "إدارة الاستخدام")) } },
        confirmButton = { TextButton(close) { Text(tr("Got it", "حسنًا")) } })
}
