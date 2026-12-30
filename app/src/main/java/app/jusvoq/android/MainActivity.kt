package app.jusvoq.android

import android.Manifest
import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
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
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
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
        /** Nothing but this app is on the screen. In split screen the agent may be working beside it. */
        internal var alone = false
            private set
        /** Touches now go to this app or its keyboard. Ends as soon as another app takes over, before [visible] does. */
        internal var focused = false
            private set
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        focused = hasFocus
    }

    /** In split screen the focus may be on either side, so a touch on this side is reported by itself. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        PhoneControl.instance?.overlay?.ours(event.eventTime)
        return super.dispatchTouchEvent(event)
    }

    private fun shown(now: Boolean, split: Boolean) {
        visible = now
        alone = now && !split
        PhoneControl.instance?.overlay?.syncVisibility()
    }

    override fun onStart() {
        super.onStart()
        shown(true, isInMultiWindowMode)
    }

    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean, newConfig: Configuration) {
        super.onMultiWindowModeChanged(isInMultiWindowMode, newConfig)
        if (visible) shown(true, isInMultiWindowMode)
    }

    override fun onStop() {
        focused = false
        shown(false, split = false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        AccessSetup.returned()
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

/** A landscape phone or tablet: Home puts its artwork beside the controls, so the call button needs no scrolling. */
internal fun sideBySide(width: Float, height: Float) = width >= 560f && width > height

/**
 * Whether the main button stays at the bottom while the rest scrolls. With large text or on a very
 * short screen it would leave too little room to read, so it scrolls with the content instead.
 */
internal fun pinnedAction(height: Float, beside: Boolean, fontScale: Float) =
    fontScale <= 1.3f && height >= (if (beside) 280f else 560f)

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
    MaterialTheme(colorScheme = jusvoqScheme(dark), typography = remember(english) { sessionType(english) }) {
        CompositionLocalProvider(LocalLayoutDirection provides if (english) LayoutDirection.Ltr else LayoutDirection.Rtl) {
            Surface(Modifier.fillMaxSize().then(readingOrder), color = colors.background,
                contentColor = colors.onBackground) {
                BackHandler(settings && !active) { settings = false }
                BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 20.dp),
                    contentAlignment = Alignment.TopCenter) {
                    val widest = when {
                        !sideBySide(maxWidth.value, maxHeight.value) || settings && !active -> 560.dp
                        active -> 720.dp
                        else -> 900.dp
                    }
                    Box(Modifier.widthIn(max = widest).fillMaxSize()) {
                        when {
                            active -> Session(state, prefs)
                            settings -> PreferencesScreen(prefs, resumes) { settings = false }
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
    val plan by p.chatGpt.state.collectAsState()
    val onPlan = profile.provider == CHATGPT
    val longTasks = !readOnly && profile.longTasksOnChatGpt
    val key = remember(refresh, server, plan.status) { SessionStart.hasModel(p, server) }
    fun usePlan() {
        val next = profile.onChatGpt(p.chatGpt.models.value)
        if (next.custom) p.saveProfiles(p.customProfiles().filterNot { it.id == next.id } + next)
        next.applyTo(p)
        refresh++
    }
    // Signing in from this screen is the whole choice, so nothing else has to be saved.
    var connecting by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(connecting, plan.status) {
        if (connecting && !plan.working) {
            connecting = false
            if (plan.status == PlanStatus.Ready) usePlan()
        }
    }
    var welcomed by remember { mutableStateOf(p.planWelcomed) }
    if ((onPlan || longTasks) && plan.status == PlanStatus.Ready && !welcomed) PlanWelcome(longTasks) {
        welcomed = true
        p.planWelcomed = true
    }
    val ready = key && mic && state.controlReady
    var profiles by remember { mutableStateOf(false) }
    var permissionDetails by remember { mutableStateOf(false) }
    LaunchedEffect(state.controlReady) { if (state.controlReady) permissionDetails = false }
    val stuck = accessStuck(state.controlReady, resumes)
    val restart = tr("Screen access is on, but Android has not started it. Turn Jusvoq off, then on again.",
        "الوصول للشاشة مفعّل، لكن أندرويد ما شغّله. أوقف Jusvoq ثم فعّله من جديد.")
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

    fun askForMic() {
        if (micSettings) ctx.appInfo() else requestMic.launch(Manifest.permission.RECORD_AUDIO)
    }
    val header = @Composable {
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
                border = BorderStroke(1.dp, colors.outlineVariant)) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    SessionGlyph(Glyph.Settings, label = tr("Settings", "الإعدادات"))
                }
            }
        }
    }
    val hero = @Composable { orb: Dp ->
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Beacon(orb)
            Spacer(Modifier.height(if (ready) 18.dp else 10.dp))
            Text(if (ready) tr("How can I help?", "كيف أقدر أساعدك؟") else tr("Set up Jusvoq", "جهّز مساعدك"),
                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
                fontSize = if (ready) 31.sp else 27.sp, textAlign = TextAlign.Center,
                letterSpacing = if (p.english) (-1).sp else 0.sp)
            Spacer(Modifier.height(8.dp))
            if (ready) {
                Text(if (restrictedPackage != null) tr("Start the call, then open the selected app.", "ابدأ المكالمة ثم افتح التطبيق المحدّد.")
                    else if (preview) tr("Ask for a plan without taking action.", "اطلب خطة دون تنفيذ الخطوات.")
                    else if (profile.guide) tr("Guidance only. You’re in control.", "إرشاد فقط، والتحكّم بيدك.")
                    else tr("Try “Show me how to change my wallpaper.”", "جرّب تقول «ورّني كيف أغيّر الخلفية»"),
                    style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
            } else {
                val complete = listOf(key, mic, state.controlReady).count { it }
                Text(tr("$complete of 3 steps complete", "اكتملت $complete من 3 خطوات"), color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center)
                Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(3) { step ->
                        Spacer(Modifier.size(38.dp, 5.dp).background(
                            if (step < complete) colors.primary else colors.outlineVariant, CircleShape))
                    }
                }
            }
        }
    }
    val error = @Composable { modifier: Modifier ->
        if (state.error.isNotBlank()) Box(modifier) { ErrorPanel(tr(state.error.en, state.error.ar)) }
    }
    val details = @Composable {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (ready) {
                ProfileCard(profile, preview, restrictedPackage) { profiles = true }
                if (onPlan) plan.problem.let { if (it == null) PlanInUse() else PlanNotice(it, plan.detail) }
                else if (longTasks) LongTasksPlan(plan)
            } else {
                Surface(shape = RoundedCornerShape(28.dp), color = colors.surface,
                    border = BorderStroke(1.dp, colors.outlineVariant)) {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Step(Glyph.Key, tr("Connect a model", "ربط النموذج"), tr("Your ChatGPT plan or an API key.", "اشتراكك في ChatGPT أو مفتاح API."),
                            key, next = !key, click = settings)
                        if (!key) Box(Modifier.padding(start = 15.dp, end = 15.dp, bottom = 14.dp)) {
                            ChatGptConnection(p, begin = { connecting = true }, use = ::usePlan)
                        }
                        StepDivider()
                        Step(Glyph.Mic, tr("Microphone", "الميكروفون"),
                            if (micSettings) tr("Allow microphone access in App info → Permissions.",
                                "فعّل الميكروفون من معلومات التطبيق ← الأذونات.")
                            else tr("For voice requests.", "لسماع طلباتك أثناء المكالمة."), mic, next = key,
                            action = if (micSettings) tr("Settings", "الإعدادات") else null, click = ::askForMic)
                        StepDivider()
                        Step(Glyph.Screen, tr("Screen access", "الوصول للشاشة"), if (stuck) restart else tr("Control via Accessibility.", "للتحكّم عبر إمكانية الوصول."),
                            state.controlReady, next = key && mic, action = if (stuck) tr("Fix", "إصلاح") else null) { permissionDetails = true }
                    }
                }
                Text(disclosure, Modifier.padding(horizontal = 6.dp), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    val actions = @Composable {
        Column(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            when {
                ready -> MainButton(tr("Start call", "ابدأ المكالمة"), Glyph.Phone) {
                    if (SessionStart.start(ctx, server) != null) refresh++
                }
                // The one thing to do next, in the place where Start call will be.
                !key -> MainButton(tr("Connect your model", "اربط نموذجك"), Glyph.Key, settings)
                !mic -> MainButton(if (micSettings) tr("Open app settings", "افتح إعدادات التطبيق")
                    else tr("Allow microphone", "اسمح بالميكروفون"), Glyph.Mic, ::askForMic)
                else -> MainButton(if (stuck) tr("Restart screen access", "أعد تشغيل الوصول للشاشة")
                    else tr("Turn on screen access", "فعّل الوصول للشاشة"), Glyph.Screen) { permissionDetails = true }
            }
            TextButton({ privacy = true }, Modifier.padding(vertical = 4.dp).heightIn(min = 48.dp)) {
                SessionGlyph(Glyph.Shield, 16.dp, colors.onSurfaceVariant)
                Spacer(Modifier.width(6.dp))
                Text(tr("Privacy & controls", "الخصوصية والتحكّم"), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val beside = sideBySide(maxWidth.value, maxHeight.value)
        val pinned = pinnedAction(maxHeight.value, beside, LocalDensity.current.fontScale)
        val viewport = maxHeight
        val width = maxWidth
        Column(Modifier.fillMaxSize()) {
            if (beside) {
                header()
                // Above both columns, so it is seen and read before anything else.
                error(Modifier.padding(bottom = 8.dp))
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    Centered(Modifier.weight(.85f).fillMaxHeight()) {
                        hero(minOf(width * .3f, (viewport * if (ready) .46f else .3f).coerceIn(84.dp, 300.dp)))
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Centered(Modifier.weight(1f).fillMaxWidth()) {
                            details()
                            if (!pinned) actions()
                        }
                        if (pinned) actions()
                    }
                }
            } else {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())
                    .heightIn(min = if (pinned) viewport - PINNED_ACTIONS else viewport)) {
                    header()
                    Spacer(Modifier.weight(1f))
                    // Large text needs the room, so that Start call still fits below it.
                    hero(if (ready) minOf(width * .88f, (viewport * if (pinned) .36f else .19f).coerceIn(96.dp, 312.dp))
                        else (viewport * .15f).coerceIn(88.dp, 136.dp))
                    Spacer(Modifier.height(22.dp))
                    Spacer(Modifier.weight(1f))
                    error(Modifier.padding(bottom = 14.dp))
                    details()
                    if (!pinned) actions()
                }
                if (pinned) actions()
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
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (stuck) Text(restart, color = colors.onSurface, fontWeight = FontWeight.SemiBold)
                Text(tr("Jusvoq uses Accessibility to read screen text, capture screenshots, tap, type and swipe for you. This may expose sensitive content to your model.\n\nOn $maker, look for Jusvoq under $menu. Names vary by device. Only grant access if you trust the app.",
                "يستخدم Jusvoq إمكانية الوصول لقراءة الشاشة وتصويرها والنقر والكتابة والسحب نيابة عنك. قد يكشف ذلك محتوى حساسًا للنموذج.\n\nعلى $maker ابحث عن Jusvoq ضمن $menu. تختلف الأسماء حسب الجهاز. لا تمنح الإذن إلا إذا وثقت بالتطبيق."))
                // A service that is already on has passed this check.
                if (Build.VERSION.SDK_INT >= 33 && !stuck) RestrictedHelp()
            } },
            confirmButton = { TextButton({
                permissionDetails = false
                AccessSetup.open(ctx)
            }) { Text(tr("Open settings", "فتح الإعدادات")) } },
            dismissButton = { TextButton({ permissionDetails = false }) { Text(tr("Cancel", "إلغاء")) } })
    }
}

/** Android 13+ can block accessibility for an app installed from a file. */
@Composable
private fun RestrictedHelp() {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().background(colors.secondaryContainer, RoundedCornerShape(18.dp)).padding(15.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(tr("Android blocked the switch?", "أندرويد منع التفعيل؟"), color = colors.onSecondaryContainer, fontWeight = FontWeight.SemiBold)
        Text(tr("1. Try to turn Jusvoq on once.\n2. Open App info, then Allow restricted settings in the top menu.\n3. Turn Jusvoq on again.\n\nOnly continue if you trust the app.",
            "1. جرّب تفعيل Jusvoq مرة.\n2. افتح معلومات التطبيق، ومن القائمة العلوية اختر السماح بالإعدادات المقيّدة.\n3. فعّل Jusvoq من جديد.\n\nتابع فقط إذا وثقت بالتطبيق."),
            color = colors.onSecondaryContainer, style = MaterialTheme.typography.bodyMedium)
        TextButton({ ctx.appInfo() }, Modifier.heightIn(min = 48.dp)) { Text(tr("App info", "معلومات التطبيق")) }
    }
}

/** About the height of the pinned main button and the privacy link, to centre what is above them. */
private val PINNED_ACTIONS = 138.dp

/** Content centred in the space it has. It scrolls when it does not fit. */
@Composable
private fun Centered(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(modifier) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
            verticalArrangement = Arrangement.Center, content = content)
    }
}

/** The one main action of a screen. */
@Composable
private fun MainButton(label: String, icon: Glyph, click: () -> Unit) {
    Surface(click, shape = CircleShape, color = CallButtonColors.START) {
        Row(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(CallButtonColors.START_TOP, CallButtonColors.START_BOTTOM)))
            .heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
            SessionGlyph(icon, 23.dp, Color.White)
            Text(label, Modifier.weight(1f, fill = false), color = Color.White, fontSize = 19.sp, lineHeight = 30.sp,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
    }
}

/** The active profile. Opens the profile picker. */
@Composable
private fun ProfileCard(profile: Profile, preview: Boolean, restrictedPackage: String?, open: () -> Unit) {
    val readOnly = preview || restrictedPackage != null
    Surface(onClick = open, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant)) { BoxWithConstraints {
        val stacked = crowded(maxWidth.value, 129f, 130f, LocalDensity.current.fontScale)
        val reply = @Composable {
            Text(if (readOnly && profile.reply == Reply.Silent) Reply.Captions.title() else profile.reply.title(),
                color = colors.primary, style = MaterialTheme.typography.labelLarge)
        }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            Box(Modifier.size(40.dp).background(colors.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                SessionGlyph(Glyph.Profile, 21.dp, colors.primary)
            }
            Column(Modifier.weight(1f)) {
                Text(profile.title(), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Bold)
                Text(if (readOnly) modeTitle(preview, restrictedPackage)
                    else if (profile.guide) tr("Guide only", "إرشاد فقط") else tr("Phone control", "التحكّم بالجوال"),
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                if (restrictedPackage != null) Text(selectedAppLabel(restrictedPackage),
                    color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                if (stacked) reply()
            }
            if (!stacked) reply()
            SessionGlyph(Glyph.Down, 18.dp, colors.onSurfaceVariant)
        }
    } }
}

@Composable
private fun StepDivider() = HorizontalDivider(Modifier.padding(start = 67.dp, end = 16.dp), color = colors.outlineVariant)

@Composable
internal fun Note(label: String) {
    Text(label, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
}

@Composable
private fun Step(
    icon: Glyph, name: String, why: String, done: Boolean, next: Boolean, action: String? = null, click: () -> Unit,
) {
    // The next step stands out. The main button below does the same thing.
    val current = next && !done
    val state = if (done) tr("Ready", "جاهز") else action ?: tr("Set up", "إعداد")
    // Set here instead of merged from the texts inside, which Compose drops while they are scrolled out of view.
    val spoken = pickerDescription(name, "$why $state")
    val whole = if (done) Modifier.clearAndSetSemantics { contentDescription = spoken; disabled() }
        else Modifier.pickerButton(spoken, state, click)
    Surface(onClick = click, enabled = !done, modifier = whole.fillMaxWidth(), color = Color.Transparent,
        contentColor = colors.onSurface) {
        BoxWithConstraints {
            val stacked = crowded(maxWidth.value, 92f, 155f, LocalDensity.current.fontScale)
            val status = @Composable {
                if (done) Box(Modifier.size(26.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                    SessionGlyph(Glyph.Check, 15.dp, colors.onPrimary, state)
                }
                else Text(state, color = colors.primary, style = MaterialTheme.typography.labelLarge)
            }
            Row(Modifier.padding(horizontal = 15.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(40.dp).background(if (current) colors.primary else colors.secondaryContainer, CircleShape),
                    contentAlignment = Alignment.Center) {
                    SessionGlyph(icon, 20.dp, if (current) colors.onPrimary else colors.primary)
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
    Row(Modifier.fillMaxWidth().background(colors.errorContainer, RoundedCornerShape(18.dp))
        .padding(15.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SessionGlyph(Glyph.Alert, 20.dp, colors.onErrorContainer)
        Text(message, style = MaterialTheme.typography.bodyMedium, color = colors.onErrorContainer,
            modifier = Modifier.heightIn(max = 100.dp).verticalScroll(rememberScrollState())
                .semantics { liveRegion = LiveRegionMode.Polite })
    }
}

/** A call switch. Like the call island, it is filled while [on]. [name] is for sighted users; [label] says what a tap does. */
@Composable
private fun CallControl(
    icon: Glyph, name: String?, label: String, state: String, on: Boolean, modifier: Modifier, click: () -> Unit,
) {
    FilledTonalButton(
        onClick = click,
        modifier = modifier.semantics { stateDescription = state },
        contentPadding = PaddingValues(5.dp),
        colors = if (on) ButtonDefaults.filledTonalButtonColors(colors.onSecondaryContainer, colors.secondaryContainer)
            else ButtonDefaults.filledTonalButtonColors(),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SessionGlyph(icon, label = label)
            if (name != null) Text(name, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelSmall, maxLines = 1)
        }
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
        else -> if (s.muted) tr("Muted", "الميكروفون مكتوم") else if (s.micBusy) tr("Microphone busy", "الميكروفون مشغول")
            else tr("Listening", "يسمعك")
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
                      s.micBusy -> tr("In use by a call or another app.", "تستخدمه مكالمة أو تطبيق آخر.")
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
                        reading = readerSnapshot(reading, latest, moving, backward, more)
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
                        // The square corner and the gap on the far side show who is talking.
                        Box(Modifier.fillMaxWidth().padding(start = if (line.fromUser) 40.dp else 0.dp, end = if (line.fromUser) 0.dp else 40.dp),
                            contentAlignment = if (line.fromUser) Alignment.CenterEnd else Alignment.CenterStart) {
                            Surface(shape = if (line.fromUser) RoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp)
                                else RoundedCornerShape(22.dp, 22.dp, 22.dp, 6.dp),
                                border = if (line.fromUser) null else BorderStroke(1.dp, colors.outlineVariant),
                                color = if (line.fromUser) colors.secondaryContainer else colors.surface) {
                                // Bubble position alone cannot identify a speaker to a screen reader.
                                val speaker = if (line.fromUser) tr("You", "أنت") else tr("Assistant", "المساعد")
                                Column {
                                    Text(Call.plain(line.text), Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                                        .semantics { stateDescription = speaker })
                                    if (line.sources.isNotEmpty()) Sources(line.sources)
                                }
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
            if (s.error.isNotBlank()) ErrorPanel(tr(s.error.en, s.error.ar))
            if (p.provider == CHATGPT) {
                val plan by p.chatGpt.state.collectAsState()
                val problem = plan.problem
                if (problem != null) PlanNotice(problem, plan.detail) else if (!compact) PlanInUse()
            } else if (remember { p.longTasksOnChatGpt }) {
                val plan by p.chatGpt.state.collectAsState()
                LongTasksPlan(plan, compact)
            }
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
                        Box(Modifier.size(38.dp).background(if (canSend) colors.primary else colors.secondaryContainer, CircleShape),
                            contentAlignment = Alignment.Center) {
                            SessionGlyph(Glyph.Up, 20.dp, if (canSend) colors.onPrimary else colors.onSurfaceVariant, tr("Send", "إرسال"))
                        }
                    }
                })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val size = Modifier.weight(1f).heightIn(min = if (compact) 48.dp else 62.dp)
                val pad = PaddingValues(5.dp)
                val named = !compact && LocalDensity.current.fontScale <= 1.3f
                CallControl(
                    if (s.muted) Glyph.Muted else Glyph.Mic, tr("Mute", "كتم").takeIf { named },
                    if (s.muted) tr("Unmute microphone", "إلغاء كتم الميكروفون") else tr("Mute microphone", "كتم الميكروفون"),
                    if (s.muted) tr("Muted", "مكتوم") else tr("Not muted", "غير مكتوم"), s.muted, size,
                ) { CallService.mute() }
                if (!s.written) CallControl(
                    if (s.speaker) Glyph.Speaker else Glyph.Phone, tr("Speaker", "المكبّر").takeIf { named },
                    if (s.speaker) tr("Turn off speaker", "إيقاف مكبّر الصوت") else tr("Turn on speaker", "تشغيل مكبّر الصوت"),
                    if (s.speaker) tr("On", "مفعّل") else tr("Off", "متوقف"), s.speaker, size,
                ) { Call.flipSpeaker(ctx) }
                val endCall = tr("End call", "إنهاء المكالمة")
                Button(
                    onClick = { CallService.stop(ctx) },
                    modifier = Modifier.weight(1.55f).heightIn(min = if (compact) 48.dp else 62.dp)
                        .semantics { contentDescription = endCall },
                    contentPadding = pad,
                    colors = ButtonDefaults.buttonColors(containerColor = CallButtonColors.DANGER, contentColor = Color.White)) {
                    SessionGlyph(Glyph.End)
                    Spacer(Modifier.width(8.dp))
                    Text(tr("End", "إنهاء"), Modifier.clearAndSetSemantics {}, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

/** The pages behind a reply. The real site always comes first and is never cut, because a page can choose any title. */
@Composable
private fun Sources(sources: List<Source>) = Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp)) {
    val ctx = LocalContext.current
    for (source in sources) {
        val open = { runCatching { ctx.startActivity(browse(source.url)) }; Unit }
        val site = displayIdentifier(source.host)
        val title = if (source.title.isEmpty()) "" else "\u2068${source.title}\u2069"
        Surface(onClick = open, modifier = Modifier.heightIn(min = MIN_TARGET)
            .pickerButton(pickerDescription(tr("Source: $site", "المصدر: $site"), title), tr("Open in browser", "فتح في المتصفح"), open),
            shape = RoundedCornerShape(14.dp), color = colors.background) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.Center) {
                Text(site, color = colors.primary, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge)
                if (title.isNotEmpty()) Text(title, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
