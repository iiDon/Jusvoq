package app.jusvoq.android

import android.Manifest
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts

import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

class MainActivity : ComponentActivity() {
    private var testServer by mutableStateOf<String?>(null)
    private var resumes by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            splashScreen.setOnExitAnimationListener { splash ->
                if (ValueAnimator.areAnimatorsEnabled()) {
                    splash.animate().alpha(0f).setDuration(170)
                        .setInterpolator(DecelerateInterpolator())
                        .withEndAction { splash.remove() }.start()
                } else {
                    splash.remove()
                }
            }
        }
        window.setBackgroundDrawableResource(R.color.launch_canvas)
        enableEdgeToEdge()
        readTestServer(intent)
        setContent { Jusvoq(testServer, resumes) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readTestServer(intent)
    }

    companion object {
        // This single-task activity always shows Session during a call.
        internal var visible = false
            private set
    }

    override fun onStart() {
        super.onStart()
        visible = true
        PhoneControl.instance?.overlay?.syncVisibility()
    }

    override fun onStop() {
        visible = false
        PhoneControl.instance?.overlay?.syncVisibility()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumes++
    }

    private fun readTestServer(i: Intent) {
        if (BuildConfig.DEBUG && Build.HARDWARE == "ranchu") {
            testServer = i.getStringExtra("ws")?.takeIf { CallService.isFixture(it) }
        }
    }
}

internal val colors @Composable get() = MaterialTheme.colorScheme

/**
 * Outside a traversal group Compose orders screen reader focus by the window root's direction,
 * which follows the system locale. Each window's content uses this so Arabic rows on an
 * English phone are read right to left. Dialogs are separate windows and need it too.
 */
internal val readingOrder = Modifier.semantics { isTraversalGroup = true }

/** The sp value that renders as [dp] at any font scale, for logotypes only. */
internal fun unscaledSp(dp: Float, fontScale: Float) = dp / fontScale

/**
 * Whether a row of [fixed] dp plus [text] dp of scalable text overflows [width] dp at [fontScale].
 * A crowded row moves its trailing label or button to its own line, so the main text keeps
 * whole words instead of a few letters per line (320 dp at 200% font).
 */
internal fun crowded(width: Float, fixed: Float, text: Float, fontScale: Float) = width < fixed + text * fontScale

@Composable
internal fun tr(en: String, ar: String) =
    if (LocalLayoutDirection.current == LayoutDirection.Rtl) ar else en

@Composable
private fun Jusvoq(server: String?, resumes: Int) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    var english by remember { mutableStateOf(prefs.english) }
    var settings by rememberSaveable { mutableStateOf(false) }
    val state by Call.state.collectAsState()
    val active = state.phase != Phase.Idle
    val dark = isSystemInDarkTheme()
    val palette = if (dark) darkColorScheme(
        background = Color(0xff0d111c), surface = Color(0xff171e2c),
        primary = Color(0xff9fc1ff), onPrimary = Color(0xff062355),
        secondaryContainer = Color(0xff20396a), onSecondaryContainer = Color(0xffdae8ff),
        onSurfaceVariant = Color(0xffbdc8db)
    ) else lightColorScheme(
        background = Color(0xfff3f6fc), surface = Color.White,
        primary = Color(0xff1455dc), onPrimary = Color.White,
        secondaryContainer = Color(0xffe1ebff), onSecondaryContainer = Color(0xff072968),
        onSurfaceVariant = Color(0xff52617a)
    )
    MaterialTheme(colorScheme = palette, typography = remember(english) { sessionType(english) }) {
        CompositionLocalProvider(LocalLayoutDirection provides if (english) LayoutDirection.Ltr else LayoutDirection.Rtl) {
            Surface(Modifier.fillMaxSize().then(readingOrder), color = colors.background,
                contentColor = colors.onBackground) {
                BackHandler(settings && !active) { settings = false }
                Box(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 20.dp), contentAlignment = Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
                        when {
                            active -> Session(state, prefs)
                            settings -> PreferencesScreen(prefs) { settings = false }
                            else -> Home(state, server, resumes, prefs, {
                                english = !english
                                prefs.english = english
                            }) { settings = true }
                        }
                    }
                }
            }
        }
    }
}

internal fun Context.appInfo() = startActivity(
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${packageName}".toUri())
)

@Composable
private fun Home(state: CallState, server: String?, resumes: Int, p: Prefs, language: () -> Unit, settings: () -> Unit) {
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val activity = LocalActivity.current
    var unsuccessfulRequests by rememberSaveable { mutableIntStateOf(0) }
    val requestMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        unsuccessfulRequests = if (granted) 0 else unsuccessfulRequests + 1
        refresh++
    }
    val mic = remember(resumes, refresh) {
        ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
    LaunchedEffect(mic) { if (mic) unsuccessfulRequests = 0 }
    val micSettings = needsPermissionSettings(mic, unsuccessfulRequests,
        activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO))
    val restrictedPackage = p.restrictedPackage
    val preview = p.preview
    val readOnly = preview || restrictedPackage != null
    val profile = remember(refresh) { Profile.current(p) }
    val key = remember(refresh, server) { server != null || p.providerKey.isNotEmpty() }
    val ready = key && mic && state.controlReady
    var profiles by remember { mutableStateOf(false) }
    var permissionDetails by remember { mutableStateOf(false) }
    if (profiles) ProfilePicker(p, profile, { profiles = false }) {
        it.applyTo(p)
        profiles = false
        refresh++
    }

    var privacy by remember { mutableStateOf(false) }
    val disclosure = tr(
        "During calls your model provider receives your requests, screen content and possibly audio. Speech services may also process audio.",
        "أثناء المكالمات تُرسل طلباتك ومحتوى الشاشة وقد تشمل صوتك إلى مزوّد النموذج. قد تعالج خدمات النطق الصوت أيضًا."
    )
    val stop = tr("Press volume down three times quickly to end a call.", "لإنهاء المكالمة اضغط زر خفض الصوت ثلاث مرات بسرعة.")
    val restricted = tr(
        "If access is restricted, open App info and look for Allow restricted settings in the top menu. Only continue with a trusted app.",
        "إذا كان الإعداد مقيّدًا، ابحث عن السماح بالإعدادات المقيّدة في القائمة العلوية لمعلومات التطبيق. تابع فقط إذا وثقت بالتطبيق."
    )
    if (privacy) AlertDialog(onDismissRequest = { privacy = false }, modifier = readingOrder,
        title = { Text(tr("Privacy & controls", "الخصوصية والتحكّم")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(disclosure)
                Text(stop)
                HorizontalDivider()
                CallNotifications(resumes)
            }
        },
        dismissButton = { TextButton({ ctx.appInfo() }) { Text(tr("App info", "معلومات التطبيق")) } },
        confirmButton = { TextButton({ privacy = false }) { Text(tr("Done", "تم")) } })

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val viewport = maxHeight
        val orbSize = if (ready) minOf(maxWidth * .91f, (viewport * .36f).coerceIn(148.dp, 312.dp))
            else (viewport * .19f).coerceIn(98.dp, 182.dp)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = viewport),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                // A logotype keeps its size (WCAG 1.4.4 exempts logos). Scaled to 200% at 320 dp it read "Jusvo".
                val logoScale = LocalDensity.current.fontScale
                Text("Jusvoq", Modifier.weight(1f), fontFamily = wordmark, fontWeight = FontWeight.Bold,
                    fontSize = unscaledSp(25f, logoScale).sp, letterSpacing = unscaledSp(-1.2f, logoScale).sp, maxLines = 1)
                TextButton(language, contentPadding = PaddingValues(horizontal = 12.dp)) {
                    SessionGlyph(Glyph.Globe, 17.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(tr("العربية", "English"), fontFamily = if (p.english) arabic else wordmark)
                }
                Surface(settings, shape = CircleShape, color = colors.surface,
                    border = BorderStroke(1.dp, colors.onBackground.copy(alpha = .07f))) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        SessionGlyph(Glyph.Settings, label = tr("Settings", "الإعدادات"))
                    }
                }
            }
            Spacer(Modifier.weight(.85f))
            Beacon(orbSize)
            Spacer(Modifier.height(if (ready) 18.dp else 8.dp))
            Text(if (ready) tr("How can I help?", "كيف أقدر أساعدك؟") else tr("Set up Jusvoq", "جهّز مساعدك"),
                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                fontSize = if (ready) 31.sp else 27.sp, textAlign = TextAlign.Center,
                letterSpacing = if (p.english) (-1).sp else 0.sp)
            Spacer(Modifier.height(9.dp))
            if (ready) {
                Text(if (restrictedPackage != null) tr("Start the call, then open the selected app.", "ابدأ المكالمة ثم افتح التطبيق المحدّد.")
                    else if (preview) tr("Ask for a plan without taking action.", "اطلب خطة دون تنفيذ الخطوات.")
                    else if (profile.guide) tr("Guidance only. You’re in control.", "إرشاد فقط، والتحكّم بيدك.")
                    else tr("Try “Show me how to change my wallpaper.”", "جرّب تقول «ورّني كيف أغيّر الخلفية»"),
                    style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
            } else {
                val complete = listOf(key, mic, state.controlReady).count { it }
                Text(tr("$complete of 3 steps complete", "اكتملت $complete من 3 خطوات"), color = colors.onSurfaceVariant)
                Row(Modifier.padding(vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(3) { step ->
                        Spacer(Modifier.size(38.dp, 4.dp).background(
                            if (step < complete) colors.primary else colors.onBackground.copy(alpha = .12f), CircleShape))
                    }
                }
                Surface(shape = RoundedCornerShape(28.dp), color = colors.surface) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Step(Glyph.Key, tr("Connect a model", "ربط النموذج"), tr("Your key is encrypted here.", "مفتاحك مشفّر على جهازك."), key, click = settings)
                        Step(Glyph.Mic, tr("Microphone", "الميكروفون"),
                            if (micSettings) tr("Allow microphone access in App info → Permissions.",
                                "فعّل الميكروفون من معلومات التطبيق ← الأذونات.")
                            else tr("For voice requests.", "لسماع طلباتك أثناء المكالمة."), mic,
                            action = if (micSettings) tr("Settings", "الإعدادات") else null) {
                            if (micSettings) ctx.appInfo() else requestMic.launch(Manifest.permission.RECORD_AUDIO)
                        }
                        Step(Glyph.Screen, tr("Screen access", "الوصول للشاشة"), tr("Control via Accessibility.", "للتحكّم عبر إمكانية الوصول."), state.controlReady) {
                            permissionDetails = true
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Text(disclosure, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(20.dp))
            Spacer(Modifier.weight(1.25f))
            if (state.error.isNotBlank()) ErrorPanel(state.error)
            Surface(onClick = { profiles = true }, modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp), color = colors.surface,
                border = BorderStroke(1.dp, colors.onBackground.copy(alpha = .065f))) {
                Row(Modifier.padding(horizontal = 18.dp, vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                    SessionGlyph(Glyph.Profile, 24.dp, colors.primary)
                    Column(Modifier.weight(1f)) {
                        Text(profile.title(), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                        Text(if (readOnly) modeTitle(preview, restrictedPackage)
                            else if (profile.guide) tr("Guide only", "إرشاد فقط") else tr("Phone control", "التحكّم بالجوال"),
                            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(if (readOnly && profile.reply == Reply.Silent) Reply.Captions.title() else profile.reply.title(), color = colors.primary, style = MaterialTheme.typography.labelLarge)
                    SessionGlyph(Glyph.Down, 18.dp, colors.onSurfaceVariant)
                }
            }
            if (restrictedPackage != null) {
                Text(selectedAppLabel(restrictedPackage), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
            if (ready) {
                Spacer(Modifier.height(14.dp))
                Surface({
                    if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) refresh++
                    else if (!Call.active) CallService.start(ctx, server)
                }, shape = CircleShape, color = Color(0xff1254df)) {
                    Row(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0xff246bfa), Color(0xff104dd2))))
                        .heightIn(min = 68.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                        SessionGlyph(Glyph.Phone, 23.dp, Color.White)
                        Text(tr("Start call", "ابدأ المكالمة"), color = Color.White, fontSize = 19.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold)
                    }
                }
            } else TextButton({ ctx.appInfo() }) { Text(tr("Review app permissions", "مراجعة أذونات التطبيق")) }
            TextButton({ privacy = true }, Modifier.padding(vertical = 6.dp)) {
                SessionGlyph(Glyph.Shield, 16.dp, colors.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
                Text(tr("Privacy & controls", "الخصوصية والتحكّم"), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    if (permissionDetails) {
        val maker = Build.MANUFACTURER
        val menu = when {
            maker.equals("Samsung", true) -> tr("Installed apps", "التطبيقات المثبّتة")
            maker.equals("OnePlus", true) || maker.equals("Xiaomi", true) -> tr("Downloaded apps", "التطبيقات التي تم تنزيلها")
            else -> tr("Downloaded apps or Services", "التطبيقات التي تم تنزيلها أو الخدمات")
        }
        AlertDialog(onDismissRequest = { permissionDetails = false }, modifier = readingOrder, title = { Text(tr("Accessibility", "إمكانية الوصول")) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(tr("Jusvoq uses Accessibility to read screen text, capture screenshots, tap, type and swipe for you. This may expose sensitive content to your model.\n\nOn $maker, look for Jusvoq under $menu. Names vary by device. Only grant access if you trust the app.",
                "يستخدم Jusvoq إمكانية الوصول لقراءة الشاشة وتصويرها والنقر والكتابة والسحب نيابة عنك. قد يكشف ذلك محتوى حساسًا للنموذج.\n\nعلى $maker ابحث عن Jusvoq ضمن $menu. تختلف الأسماء حسب الجهاز. لا تمنح الإذن إلا إذا وثقت بالتطبيق.")); if (Build.VERSION.SDK_INT >= 33) { Spacer(Modifier.height(12.dp)); Note(restricted) } } },
            confirmButton = { TextButton({
                permissionDetails = false
                runCatching { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                    .onFailure { ctx.startActivity(Intent(Settings.ACTION_SETTINGS)) }
            }) { Text(tr("Open settings", "فتح الإعدادات")) } },
            dismissButton = { TextButton({ permissionDetails = false }) { Text(tr("Cancel", "إلغاء")) } })
    }
}

@Composable
internal fun Note(label: String) {
    Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
}

@Composable
private fun Step(icon: Glyph, name: String, why: String, done: Boolean, action: String? = null, click: () -> Unit) {
    Surface(onClick = click, enabled = !done, modifier = Modifier.fillMaxWidth()) {
        BoxWithConstraints {
            val stacked = crowded(maxWidth.value, 92f, 155f, LocalDensity.current.fontScale)
            val status = @Composable {
                if (done) SessionGlyph(Glyph.Check, tint = colors.primary, label = tr("Ready", "جاهز"))
                else Text(action ?: tr("Set up", "إعداد"), color = colors.primary, style = MaterialTheme.typography.labelLarge)
            }
            Row(Modifier.padding(horizontal = 15.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(38.dp).background(colors.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                    SessionGlyph(icon, 20.dp, colors.primary)
                }
                Column(Modifier.weight(1f)) {
                    Text(name, fontWeight = FontWeight.SemiBold)
                    Note(why)
                    if (stacked) status()
                }
                if (!stacked) status()
            }
        }
    }
}

@Composable
private fun ErrorPanel(message: String) {
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp).background(colors.errorContainer, RoundedCornerShape(18.dp))
        .padding(15.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SessionGlyph(Glyph.Alert, 20.dp, colors.onErrorContainer)
        Text(message, style = MaterialTheme.typography.bodyMedium, color = colors.onErrorContainer,
            modifier = Modifier.heightIn(max = 100.dp).verticalScroll(rememberScrollState())
                .semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun Session(s: CallState, p: Prefs) {
    val ctx = LocalContext.current
    val silent = s.silent && !Call.access.readOnly
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var draft by remember { mutableStateOf("") }
    val canSend = draft.isNotBlank() && s.phase != Phase.Connecting
    fun send() {
        if (!canSend) return
        CallService.ask(draft.trim())
        draft = ""
    }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(500) } }
    val sec = ((now - s.startedAt) / 1000).coerceAtLeast(0)
    val elapsed = "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"
    val status = when (s.phase) {
        Phase.Connecting -> tr("Connecting…", "جارٍ الاتصال…")
        Phase.Speaking -> tr("Responding", "يرد عليك")
        Phase.Acting -> tr("Working", "ينفّذ")
        else -> if (s.muted) tr("Muted", "الميكروفون مكتوم") else tr("Listening", "يسمعك")
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxHeight < 440.dp
        val stopBelow = s.phase == Phase.Acting && crowded(maxWidth.value, 110f, 130f, LocalDensity.current.fontScale)
        val stopTask = @Composable { modifier: Modifier ->
            FilledTonalButton(onClick = { CallService.userTouched() },
                modifier = modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 14.dp)) {
                Box(Modifier.size(10.dp).background(colors.onSecondaryContainer, RoundedCornerShape(2.dp)))
                Spacer(Modifier.width(8.dp))
                Text(tr("Stop task", "أوقف المهمة"))
            }
        }
        val orb = minOf(maxWidth * .75f, maxHeight * .32f)
        Column(Modifier.fillMaxSize().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 12.dp)) {
            val list = rememberLazyListState()
            val lines = if (silent) s.lines.filter { it.fromUser } else s.lines
            val centered = lines.isEmpty() && !compact
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (!centered) Beacon(48.dp, active = true)
                // One stop for the status and its timer, read before the Stop task button.
                Column(Modifier.weight(1f).padding(horizontal = 8.dp).semantics(mergeDescendants = true) {}) {
                    Text(if (centered) "Jusvoq" else status,
                        fontSize = 21.sp, fontWeight = FontWeight.Bold,
                        fontFamily = if (centered) wordmark else LocalTextStyle.current.fontFamily)
                    if (s.phase == Phase.Acting) {
                        Text(elapsed, color = colors.onSurfaceVariant, fontFamily = wordmark,
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
                if (s.phase == Phase.Acting) {
                    if (!stopBelow) stopTask(Modifier)
                } else Surface(color = colors.secondaryContainer, shape = CircleShape) {
                    Text(elapsed,
                        Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        color = colors.onSecondaryContainer, fontFamily = wordmark)
                }
            }
            if (stopBelow) stopTask(Modifier.fillMaxWidth())
            if (centered) Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Beacon(orb, active = true)
                Text(status, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                  Note(when {
                      s.phase == Phase.Connecting -> tr("Preparing your session…", "نجهّز المكالمة…")
                      s.muted -> tr("Type below or unmute to speak.", "اكتب طلبك أو شغّل الميكروفون.")
                      Call.restrictedPackage != null -> tr("Open your selected app for guidance.", "افتح التطبيق المحدّد للإرشاد.")
                      Call.preview -> tr("Describe the task to preview its steps.", "صِف المهمة لمعاينة خطواتها.")
                      p.guide -> tr("Ask where to tap. You stay in control.", "اسأل وين تضغط، والتحكّم بيدك.")
                      else -> tr("Say something or type below.", "تكلّم أو اكتب طلبك بالأسفل.")
                  })
            } else {
                // Freeze the reader's snapshot while away from the bottom. Even when the
                // call's rolling transcript drops old lines, the visible text stays put.
                var reading by remember(s.startedAt) { mutableStateOf<List<Line>?>(null) }
                val latest by rememberUpdatedState(lines)
                val displayed = reading ?: lines
                val following = reading == null
                LaunchedEffect(list, s.startedAt) {
                    snapshotFlow {
                        Triple(list.isScrollInProgress, list.lastScrolledBackward, list.canScrollForward)
                    }.collect { (moving, backward, more) ->
                        if (!more) reading = null
                        else if (moving && backward && reading == null) reading = latest
                    }
                }
                LaunchedEffect(following, displayed, this@BoxWithConstraints.constraints) {
                    // A trailing anchor reaches the end even if one caption spans several screens.
                    if (following && displayed.isNotEmpty()) {
                        snapshotFlow { list.isScrollInProgress }.first { !it }
                        if (reading == null) list.scrollToItem(displayed.size)
                    }
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(displayed) { line ->
                        Box(Modifier.fillMaxWidth(), contentAlignment = if (line.fromUser) Alignment.CenterEnd else Alignment.CenterStart) {
                            Surface(shape = RoundedCornerShape(22.dp),
                                color = if (line.fromUser) colors.secondaryContainer else colors.surface) {
                                // Bubble position alone cannot identify a speaker to a screen reader.
                                val speaker = if (line.fromUser) tr("You", "أنت") else tr("Assistant", "المساعد")
                                Text(Call.plain(line.text), Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                                    .semantics { stateDescription = speaker })
                            }
                        }
                    }
                    item { Spacer(Modifier.height(1.dp)) }
                }
                if (!following) {
                    FilledTonalButton(onClick = { reading = null }) {
                        Text(tr("Jump to latest", "انتقل إلى آخر رسالة"))
                    }
                }
            }
            if (s.error.isNotBlank()) ErrorPanel(s.error)
            TextField(draft, { draft = it }, Modifier.fillMaxWidth(), maxLines = if (compact) 1 else 3,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
                shape = RoundedCornerShape(26.dp),
                colors = TextFieldDefaults.colors(focusedContainerColor = colors.surface,
                    unfocusedContainerColor = colors.surface, focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent),
                placeholder = { Text(tr("Type a request", "اكتب طلبك")) },
                trailingIcon = {
                    IconButton(onClick = { send() }, enabled = canSend) {
                        Box(Modifier.size(36.dp).background(colors.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                            SessionGlyph(Glyph.Up, 20.dp, colors.primary, tr("Send", "إرسال"))
                        }
                    }
                })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val size = Modifier.weight(1f).heightIn(min = if (compact) 48.dp else 62.dp)
                val pad = PaddingValues(5.dp)
                val micState = if (s.muted) tr("Muted", "مكتوم") else tr("Not muted", "غير مكتوم")
                FilledTonalButton(
                    onClick = { CallService.mute() },
                    modifier = size.semantics { stateDescription = micState },
                    contentPadding = pad,
                ) {
                    SessionGlyph(
                        if (s.muted) Glyph.Muted else Glyph.Mic,
                        label = if (s.muted) tr("Unmute microphone", "إلغاء كتم الميكروفون")
                            else tr("Mute microphone", "كتم الميكروفون"),
                    )
                }
                if (!s.written) {
                    val speakerState = if (s.speaker) tr("On", "مفعّل") else tr("Off", "متوقف")
                    FilledTonalButton(
                        onClick = { Call.flipSpeaker(ctx) },
                        modifier = size.semantics { stateDescription = speakerState },
                        contentPadding = pad,
                    ) {
                        SessionGlyph(
                            if (s.speaker) Glyph.Speaker else Glyph.Phone,
                            label = if (s.speaker) tr("Turn off speaker", "إيقاف مكبّر الصوت")
                                else tr("Turn on speaker", "تشغيل مكبّر الصوت"),
                        )
                    }
                }
                val endCall = tr("End call", "إنهاء المكالمة")
                Button(
                    onClick = { CallService.stop(ctx) },
                    modifier = Modifier.weight(1.55f).heightIn(min = if (compact) 48.dp else 62.dp)
                        .semantics { contentDescription = endCall },
                    contentPadding = pad,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xffc52c44), contentColor = Color.White)) {
                    SessionGlyph(Glyph.End)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("End", "إنهاء"), Modifier.clearAndSetSemantics {}, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
