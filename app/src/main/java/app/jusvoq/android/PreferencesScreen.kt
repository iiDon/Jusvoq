package app.jusvoq.android

import android.Manifest
import android.app.Activity
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun Reply.title() = when (this) {
    Reply.Voice -> tr("Voice", "صوت")
    Reply.Captions -> tr("Captions", "نص")
    Reply.Silent -> tr("Silent", "صامت")
}

@Composable
internal fun Profile.title() = when (id) {
    "guide" -> tr("Guide", "مرشد")
    "focus" -> tr("Focus", "تركيز")
    "voice" -> tr("Conversation", "محادثة")
    else -> name.ifBlank { tr("Everyday", "يومي") }
}

// Keep directional controls in display strings only, never in editable IDs or requests.
private fun String.withoutDirectionControls() = filterNot {
    it == '\u061c' || it in '\u200e'..'\u200f' || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069'
}

internal fun displayIdentifier(value: String) = "\u2066${value.withoutDirectionControls()}\u2069"

// Unlike a model identifier, a saved profile name may start in either direction.
internal fun Profile.deletionLabel() = "\u2068${name.withoutDirectionControls()}\u2069"

/** What a picker row says: its name, then its value. Blank parts are left out. */
internal fun pickerDescription(name: String, value: String) =
    listOf(name, value).filter { it.isNotBlank() }.joinToString(", ")

/**
 * One focus stop for a picker row, with its label set here instead of merged from the text inside.
 * When a row is scrolled almost out of view Compose drops the hidden text, which left the sliver
 * that was still on screen with no label.
 */
internal fun Modifier.pickerButton(description: String, actionLabel: String, open: () -> Unit) = clearAndSetSemantics {
    role = Role.Button
    contentDescription = description
    onClick(label = actionLabel) { open(); true }
}

/**
 * Whether a provider or model row stacks its "Change" label under the text. [width] is the row's
 * width in dp, [avatar] adds the provider logo. The provider and model rows both use this.
 */
internal fun pickerCrowded(width: Float, avatar: Boolean, fontScale: Float) =
    crowded(width, if (avatar) 94f else 40f, 130f, fontScale)

/** A provider or model choice with a visual "Change" label, which moves under the text when crowded. */
@Composable
private fun PickerRow(avatar: (@Composable () -> Unit)? = null, body: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = pickerCrowded(maxWidth.value, avatar != null, LocalDensity.current.fontScale)
        val change = @Composable {
            Text(tr("Change", "تغيير"), Modifier.clearAndSetSemantics {},
                color = colors.primary, style = MaterialTheme.typography.labelLarge)
        }
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            avatar?.invoke()
            Column(Modifier.weight(1f)) {
                body()
                if (stacked) change()
            }
            if (!stacked) change()
        }
    }
}

/** A text action inside a card, lined up with the text above it. */
@Composable
internal fun CardAction(click: () -> Unit, enabled: Boolean = true, label: @Composable RowScope.() -> Unit) =
    TextButton(click, Modifier.heightIn(min = MIN_TARGET), enabled = enabled,
        contentPadding = PaddingValues(vertical = 8.dp), content = label)

/** The smallest touch target for a button, at any font scale. */
internal val MIN_TARGET = 48.dp

private val workspace = Regex("[a-zA-Z0-9][a-zA-Z0-9-]{0,61}[a-zA-Z0-9]")

@Composable
private fun ProviderPreset.title() = if (this == ProviderPreset.Custom) tr("Custom endpoint", "خدمة مخصّصة") else label

@Composable
private fun ProviderPreset.detail() = when (this) {
    ProviderPreset.Gemini -> tr("Google · Live audio", "Google · مكالمة مباشرة")
    ProviderPreset.Claude -> "Anthropic"
    ProviderPreset.Kimi -> "Moonshot AI"
    ProviderPreset.Qwen -> tr("Alibaba Cloud · Singapore", "Alibaba Cloud · سنغافورة")
    ProviderPreset.Custom -> tr("OpenAI-compatible API", "خدمة متوافقة مع OpenAI")
    ProviderPreset.ChatGPT -> tr("Your ChatGPT plan · No API key", "اشتراكك في ChatGPT · بدون مفتاح API")
    ProviderPreset.OpenAI -> tr("API key · Pay for what you use", "مفتاح API · الدفع حسب الاستخدام")
}

@Composable
internal fun ChoiceDialog(title: String, close: () -> Unit, body: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(readingOrder, shape = RoundedCornerShape(28.dp), color = colors.surface) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(title, Modifier.padding(8.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp), content = body)
                TextButton(close, Modifier.align(Alignment.End)) { Text(tr("Close", "إغلاق")) }
            }
        }
    }
}

@Composable
private fun Choice(title: String, hint: String, selected: Boolean, choose: () -> Unit) {
    Surface(color = if (selected) colors.secondaryContainer else colors.surface, shape = RoundedCornerShape(18.dp)) {
        Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = choose)
            .padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Note(hint)
            }
            RadioButton(selected, onClick = null)
        }
    }
}

@Composable
internal fun ProfilePicker(p: Prefs, current: Profile, close: () -> Unit, choose: (Profile) -> Unit) {
    val base = current.copy(id = "everyday", name = "", guide = false, drawing = true, deep = false, reply = Reply.Captions)
    val presets = listOf(base, base.copy(id = "voice", reply = Reply.Voice), base.copy(id = "guide", guide = true),
        base.copy(id = "focus", drawing = false, reply = Reply.Silent))
    val custom = remember { p.customProfiles() }
    ChoiceDialog(tr("Profiles", "الملفات الشخصية"), close) {
        Text(tr("Presets · same model", "ملفات جاهزة بنفس النموذج"), Modifier.padding(8.dp), color = colors.primary,
            style = MaterialTheme.typography.labelLarge)
        presets.forEach { entry ->
            val hint = when (entry.id) {
                "voice" -> tr("Speak replies and show targets", "رد صوتي مع توضيح مكان الضغط")
                "guide" -> tr("Show the steps without acting", "شرح الخطوات دون تحكّم")
                "focus" -> tr("Control without replies or drawing", "تحكّم بلا ردود أو رسم")
                else -> tr("Captions and visual guidance", "ردود مكتوبة وإرشادات مرئية")
            }
            Choice(entry.title(), hint, entry.id == current.id) { choose(entry) }
        }
        if (custom.isNotEmpty()) {
            Text(tr("Saved profiles", "ملفاتي"), Modifier.padding(8.dp), color = colors.primary,
                style = MaterialTheme.typography.labelLarge)
            custom.forEach { entry ->
                Choice(entry.title(), entry.reply.title() + " · " + displayIdentifier(if (entry.provider == CHATGPT) "ChatGPT" else entry.endpoint.toUri().host.orEmpty().ifBlank { "Gemini" }),
                    entry.id == current.id) { choose(entry) }
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, password: Boolean = false, change: (String) -> Unit) =
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), singleLine = true,
        textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.ContentOrLtr),
        shape = RoundedCornerShape(16.dp), label = { Text(label) },
        colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = colors.onSurfaceVariant.copy(alpha = FIELD_BORDER_ALPHA)),
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Text, autoCorrectEnabled = false),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None)

@Composable
private fun Toggle(name: String, detail: String, on: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(name, fontWeight = FontWeight.Medium)
            Note(detail)
        }
        Switch(on, null)
    }
}

@Composable
private fun Group(title: String, body: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(horizontal = 6.dp).semantics { heading() }, color = colors.primary,
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Surface(Modifier.fillMaxWidth(), color = colors.surface, shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, colors.outlineVariant)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = body)
        }
    }
}

@Composable
internal fun PreferencesScreen(p: Prefs, resumes: Int, close: () -> Unit) {
    val ctx = LocalContext.current
    DisposableEffect(ctx) {
        val window = (ctx as? Activity)?.window
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val alreadySecure = ((window?.attributes?.flags ?: 0) and secure) != 0
        window?.addFlags(secure)
        onDispose { if (!alreadySecure) window?.clearFlags(secure) }
    }
    val initial = remember { Profile.current(p) }
    var profile by remember { mutableStateOf(initial) }
    var advanced by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val existingProfiles = remember { p.customProfiles() }
    var preview by remember { mutableStateOf(p.preview) }
    var restrictedPackage by remember { mutableStateOf(p.restrictedPackage) }
    val readOnly = preview || restrictedPackage != null
    var rememberCalls by remember { mutableStateOf(p.remember) }
    var rememberWays by remember { mutableStateOf(p.rememberWays) }
    var autoAllowNotifications by remember { mutableStateOf(p.autoAllowNotifications) }
    var speaker by remember { mutableStateOf(p.speaker) }
    var replyVoice by remember { mutableStateOf(p.replyVoice) }
    var confirmClearMemory by remember { mutableStateOf(false) }
    var memoryCleared by remember { mutableStateOf(false) }
    var clearFailed by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val drafts = remember { ProviderDrafts() }
    var service by remember { mutableStateOf(profile.service()) }
    var workspaceId by remember {
        mutableStateOf(if (service == ProviderPreset.Qwen) profile.endpoint.removePrefix("https://").removeSuffix(QWEN_SUFFIX) else "")
    }
    val provider = profile.provider
    val gemini = provider == "gemini"
    val url = profile.endpoint.trim().trimEnd('/')
    val valid = gemini || runCatching {
        if (service == ProviderPreset.Qwen && (!workspace.matches(workspaceId) ||
            !url.equals("https://$workspaceId$QWEN_SUFFIX", ignoreCase = true))) return@runCatching false
        val uri = java.net.URI(url)
        uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null
    }.getOrDefault(false)
    val saved = remember(provider, url, valid) { valid && p.keyFor(provider, url).isNotEmpty() }
    var key by remember(provider, url) { mutableStateOf("") }
    var forgetKey by remember(provider, url) { mutableStateOf(false) }
    val plan by p.chatGpt.state.collectAsState()
    val planModels by p.chatGpt.models.collectAsState()
    // The account's list can arrive after ChatGPT was chosen.
    LaunchedEffect(provider, planModels, profile.longTasksOnChatGpt) { profile = profile.withAvailableDefaults(planModels) }

    fun save(next: Profile) {
        if (!valid || Call.active) return
        runCatching {
            if (forgetKey || key.isNotBlank()) p.setKeyFor(provider, url, key)
            val clean = next.copy(endpoint = url, planner = next.planner.trim(), model = next.model.trim(), fast = next.fast.trim(),
                longTaskModel = next.longTaskModel.trim())
            if (clean.custom) p.saveProfiles(p.customProfiles().filterNot { it.id == clean.id } + clean)
            clean.applyTo(p)
            p.remember = rememberCalls
            p.rememberWays = rememberWays
            p.autoAllowNotifications = autoAllowNotifications
            p.speaker = speaker
            p.replyVoice = replyVoice
            p.setSessionMode(preview, restrictedPackage)
        }.onSuccess { close() }.onFailure { failed = true }
    }

    val nameUsed = existingProfiles.any { it.name.equals(name.trim(), true) }
    val nameInvalid = initial.custom && (profile.name.isBlank() || existingProfiles.any {
        it.id != profile.id && it.name.equals(profile.name.trim(), true)
    })
    val canSave = key.none { it.code !in 33..126 } && valid && profile.planner.isNotBlank() && (provider != CHATGPT || profile.fast.isNotBlank()) &&
        (!gemini || (profile.fast.isNotBlank() && (profile.text || profile.model.isNotBlank())))
    var discard by remember { mutableStateOf(false) }
    fun back() {
        if (profile != initial || key.isNotEmpty() || forgetKey || rememberCalls != p.remember || rememberWays != p.rememberWays ||
            preview != p.preview || restrictedPackage != p.restrictedPackage ||
            speaker != p.speaker || replyVoice != p.replyVoice || autoAllowNotifications != p.autoAllowNotifications
        ) {
            discard = true
        } else close()
    }
    BackHandler { back() }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, modifier = readingOrder,
        title = { Text(tr("Discard changes?", "تجاهل التغييرات؟")) },
        confirmButton = { TextButton(close) { Text(tr("Discard", "تجاهل"), color = colors.error) } },
        dismissButton = { TextButton({ discard = false }) { Text(tr("Keep editing", "متابعة التعديل")) } })
    Column(Modifier.fillMaxSize()) {
        // Above the scroll area in z-order: Compose cuts a node's reported bounds by whatever is drawn
        // over it, and a half-scrolled card reports bounds that reach under this header. The traversal
        // index keeps the header first in reading order.
        Row(Modifier.zIndex(1f).semantics { isTraversalGroup = true; traversalIndex = -1f }
            .fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Settings", "الإعدادات"), Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 25.sp)
            TextButton({ back() }, Modifier.heightIn(min = MIN_TARGET)) { Text(tr("Cancel", "إلغاء")) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Group(tr("Connection", "الاتصال")) {
                Surface(onClick = { menu = true },
                    modifier = Modifier.pickerButton(pickerDescription(service.title(), service.detail()),
                        tr("Change provider", "تغيير المزوّد")) { menu = true },
                    shape = RoundedCornerShape(18.dp), color = colors.background) {
                    PickerRow(avatar = {
                        Surface(shape = CircleShape, color = colors.secondaryContainer) {
                            Box(Modifier.size(42.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                                if (service == ProviderPreset.ChatGPT) ChatGptLogo(24.dp, colors.primary)
                                else Text(if (service == ProviderPreset.Custom) "+" else service.label.take(1),
                                    color = colors.primary, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                            }
                        }
                    }) {
                        Text(service.title(), fontWeight = FontWeight.Bold)
                        Note(service.detail())
                    }
                }
                if (service == ProviderPreset.Qwen) {
                    Field(tr("Singapore workspace ID", "معرّف مساحة عمل سنغافورة"), workspaceId) {
                        workspaceId = it.trim()
                        val host = workspaceId.lowercase(java.util.Locale.ROOT)
                        profile = profile.copy(endpoint = if (workspace.matches(workspaceId)) "https://$host$QWEN_SUFFIX" else "")
                    }
                    if (!valid && workspaceId.isNotEmpty()) {
                        Text(tr("Enter only the workspace ID.", "أدخل معرّف مساحة العمل فقط."), color = colors.error)
                    }
                    Note(tr("For another region choose Custom endpoint.", "لمنطقة أخرى اختر خدمة مخصّصة."))
                }
                if (service == ProviderPreset.Custom || (service == ProviderPreset.Claude && profile.endpoint != service.base)) {
                    Field(tr("HTTPS base URL", "رابط الخدمة الآمن"), profile.endpoint) { profile = profile.copy(endpoint = it) }
                    if (!valid) Text(tr("Use HTTPS without credentials or query parameters.", "استخدم HTTPS بدون مفاتيح أو معاملات بحث."), color = colors.error)
                }
                if (service == ProviderPreset.ChatGPT) {
                    ChatGptConnection(p)
                    if (plan.status == PlanStatus.Ready && initial.provider != CHATGPT) {
                        Note(tr("Tap Save to use your ChatGPT plan for calls.", "اضغط حفظ لاستخدام اشتراك ChatGPT في المكالمات."))
                    }
                }
                ModelPicker(p, service, profile.primaryRole(), profile) { profile = it }
                if (service == ProviderPreset.ChatGPT) {
                    ModelPicker(p, service, ModelRole.Fast, profile) { profile = it }
                    Note(tr("Your sign-in stays encrypted on this device. Your requests and screen content go to OpenAI.",
                        "يُحفظ تسجيل دخولك مشفّرًا على جهازك. تُرسل طلباتك ومحتوى الشاشة إلى OpenAI."))
                } else if (valid) {
                    Field(if (saved && !forgetKey) tr("Key saved · Enter to replace", "المفتاح محفوظ · اكتب لتغييره")
                        else tr("API key", "مفتاح API"), key, true) { key = it; forgetKey = false }
                    val host = displayIdentifier(if (gemini) "Google Gemini" else url.toUri().host.orEmpty())
                    Note(tr("Your key stays encrypted on this device. Keys and screen content go to $host.",
                        "يُحفظ المفتاح مشفّرًا على جهازك. يُرسل المفتاح ومحتوى الشاشة إلى $host."))
                    if (saved) CardAction({ key = ""; forgetKey = !forgetKey }) {
                        Text(if (forgetKey) tr("Undo removal", "تراجع عن الإزالة") else tr("Remove key on save", "إزالة المفتاح عند الحفظ"))
                    }
                }
                if (gemini && !saved) CardAction({
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, "https://aistudio.google.com/apikey".toUri())) }
                }) { Text(tr("Get a Gemini key", "احصل على مفتاح Gemini")) }
                if (!gemini) Note(tr("Android speech services may process audio.", "قد تعالج خدمات النطق في أندرويد الصوت."))
            }
            if (menu) ChoiceDialog(tr("Choose a provider", "اختر مزوّد الخدمة"), { menu = false }) {
                ProviderPreset.entries.forEach { option ->
                    Choice(option.title(), option.detail(), option == service) {
                        menu = false
                        if (option != service) {
                            profile = drafts.switch(profile, service, option)
                            service = option
                            workspaceId = if (option == ProviderPreset.Qwen)
                                profile.endpoint.removePrefix("https://").removeSuffix(QWEN_SUFFIX) else ""
                        }
                    }
                }
            }
            Group(initial.title()) {
                if (initial.custom) {
                    Field(tr("Profile name", "اسم الملف"), profile.name) { profile = profile.copy(name = it.take(40)) }
                    if (nameInvalid) Text(tr("Enter a unique name.", "اختر اسمًا غير مستخدم."), color = colors.error)
                }
                Text(tr("Replies", "طريقة الرد"))
                ReplyPicker(profile.reply) { profile = profile.copy(reply = it) }
                if (!readOnly) Toggle(tr("Guide only", "إرشاد فقط"), tr("Explain without controlling the phone.", "شرح الخطوات دون التحكم بالجوال."), profile.guide) { profile = profile.copy(guide = it) }
                if (!readOnly) Toggle(tr("Draw on screen", "الرسم على الشاشة"), tr("Point out where to tap.", "توضيح مكان الضغط تلقائيًا."), profile.drawing) { profile = profile.copy(drawing = it) }
                if (!readOnly && provider == CHATGPT) Toggle(tr("Web search", "البحث في الإنترنت"),
                    tr("Questions about current facts go to OpenAI's search.", "تُرسل أسئلتك عن المعلومات الحديثة إلى بحث OpenAI."),
                    profile.webSearch) { profile = profile.copy(webSearch = it) }
                if (profile.reply == Reply.Voice && !profile.text && gemini) Toggle(tr("Speaker", "مكبّر الصوت"), tr("Play replies aloud.", "تشغيل الردود بصوت مرتفع."), speaker) { speaker = it }
                if (profile.readByPhone) ReplyVoicePicker(p.english, replyVoice) { replyVoice = it }
            }
            Group(tr("Start from anywhere", "ابدأ من أي مكان")) { StartAnywhere(resumes) }
            Surface({ advanced = !advanced }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = colors.surface,
                border = BorderStroke(1.dp, colors.outlineVariant)) {
                Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (advanced) tr("Hide advanced settings", "إخفاء الإعدادات المتقدمة") else tr("Advanced settings", "الإعدادات المتقدمة"),
                        Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    Box(Modifier.rotate(if (advanced) 180f else 0f)) { SessionGlyph(Glyph.Down, 20.dp, colors.primary) }
                }
            }
            AnimatedVisibility(advanced) { Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                Group(tr("Session", "الجلسة")) {
                    SessionModePicker(preview, restrictedPackage) { nextPreview, nextPackage ->
                        preview = nextPreview
                        restrictedPackage = nextPackage
                    }
                    if (!readOnly && android.os.Build.VERSION.SDK_INT >= 33) {
                        Toggle(
                            tr("Automatically allow notifications", "السماح بالإشعارات تلقائيًا"),
                            tr(
                                "For all profiles, approve verified notification prompts at app launch. Android may still require your tap. Turning this off keeps existing permissions.",
                                "وافق على طلبات الإشعارات الموثوقة عند فتح التطبيقات في كل الملفات. قد يطلب أندرويد موافقتك بنفسك. إيقاف الخيار لا يلغي الأذونات السابقة."
                            ),
                            autoAllowNotifications
                        ) { autoAllowNotifications = it }
                    }
                }
                if (service == ProviderPreset.ChatGPT) Group(tr("Model options", "خيارات النموذج")) {
                    Toggle(tr("Deep thinking", "تفكير أعمق"), tr("Slower, and uses more of your plan.", "أبطأ ويستهلك من اشتراكك أكثر."), profile.deep) { profile = profile.copy(deep = it) }
                }
                if (gemini) Group(tr("Model options", "خيارات النموذج")) {
                    Toggle(tr("Planner mode", "استخدام المخطط"), tr("Use separate requests instead of Gemini Live.", "استخدام طلبات منفصلة بدل الاتصال المباشر."), profile.text) { profile = profile.copy(text = it) }
                    if (!profile.text) ModelPicker(p, service, ModelRole.Planner, profile) { profile = it }
                    ModelPicker(p, service, ModelRole.Fast, profile) { profile = it }
                    if (!profile.text) Toggle(tr("Deep thinking", "تفكير أعمق"), tr("Can increase latency.", "قد يطيل وقت الاستجابة."), profile.deep) { profile = profile.copy(deep = it) }
                }
                if (gemini && !profile.text && !profile.guide && !readOnly) Group(tr("Long tasks", "المهام الطويلة")) {
                    LongTasksPicker(p, plan.status == PlanStatus.Ready, profile) { profile = it }
                }
                Group(tr("Privacy and memory", "الخصوصية والذاكرة")) {
                    if (!readOnly) Toggle(tr("Send screenshots", "إرسال صور الشاشة"), tr("Turn off for text-only models. Screen text is still sent.", "أوقفه للنماذج النصية. سيستمر إرسال نص الشاشة."), profile.vision) { profile = profile.copy(vision = it) }
                    if (!readOnly) Toggle(
                        tr("Memory", "الذاكرة"),
                        if (rememberCalls) tr(
                            "Save recent conversations and notes encrypted on this device. Future calls can share them with the same provider.",
                            "تُحفظ المحادثات الأخيرة والملاحظات مشفّرة على هذا الجهاز، ويمكن مشاركتها في المكالمات القادمة مع المزوّد نفسه."
                        ) else tr(
                            "Once saved, this stops saving and sharing memory for all profiles. Existing memory stays on this device until you clear it and can be used again if you turn memory back on.",
                            "بعد الحفظ، يتوقف حفظ الذاكرة ومشاركتها لكل الملفات. تبقى الذاكرة السابقة على الجهاز حتى تمسحها، ويمكن استخدامها مجددًا عند إعادة التفعيل."
                        ),
                        rememberCalls
                    ) { rememberCalls = it }
                    if (!readOnly) {
                        Toggle(tr("Remember how my tasks are done", "تذكّر طريقة تنفيذ طلباتي"),
                            tr("Stays on this phone, is never sent to a model, and repeats a task without the model.",
                                "تبقى على هذا الجوال، وما تُرسل لأي نموذج، وتعيد الطلب بدون النموذج."), rememberWays) { rememberWays = it }
                        OwnWaysList()
                    }
                    if (clearFailed) Text(tr("Some memory could not be deleted. Try again.",
                        "تعذّر مسح بعض البيانات. حاول مرة أخرى."), color = colors.error)
                    CardAction({ confirmClearMemory = true }, enabled = !memoryCleared) {
                        Text(if (memoryCleared) tr("Memory cleared", "مُسحت الذاكرة") else tr("Clear memory", "مسح الذاكرة"))
                    }
                    if (!readOnly) ContactPermission()
                }
                SpeedRow()
                if (initial.custom) TextButton({ remove = true }) { Text(tr("Delete profile", "حذف الملف"), color = colors.error) }
            } }
        }
        if (key.any { it.code !in 33..126 }) Text(tr("Check your key for spaces.", "تأكد من خلو المفتاح من المسافات."), color = colors.error)
        if (failed) Text(tr("Could not save securely. Try again.", "تعذّر الحفظ الآمن. حاول مجددًا."), color = colors.error)
        ProfileActions(canSave, canSave && !nameInvalid, { naming = true }) {
            save(profile.copy(name = profile.name.trim()))
        }
    }
    if (confirmClearMemory) AlertDialog(
        onDismissRequest = { confirmClearMemory = false },
        modifier = readingOrder,
        title = { Text(tr("Clear all saved memory?", "مسح كل الذاكرة المحفوظة؟")) },
        text = {
            Text(modifier = Modifier.verticalScroll(rememberScrollState()), text = tr(
                "This immediately deletes saved conversations, notes and remembered tasks for all profiles and providers on this device. You can’t undo it. Your settings, API keys and any data held by providers are unaffected.",
                "ستُحذف فورًا المحادثات والملاحظات والطلبات المحفوظة لكل الملفات والمزوّدين على هذا الجهاز. لا يمكن التراجع عن الحذف. ستبقى إعداداتك ومفاتيحك والبيانات لدى المزوّدين دون تغيير."
            ))
        },
        confirmButton = {
            TextButton({
                confirmClearMemory = false
                memoryCleared = Memory(ctx).clear()
                clearFailed = !memoryCleared
            }) { Text(tr("Delete now", "حذف الآن"), color = colors.error) }
        },
        dismissButton = { TextButton({ confirmClearMemory = false }) { Text(tr("Cancel", "إلغاء")) } }
    )
    if (naming) AlertDialog(onDismissRequest = { naming = false }, modifier = readingOrder, title = { Text(tr("New profile", "ملف جديد")) },
        text = {
            // Scroll rather than squeeze: at 320 dp high and 200% font the name field lost its label.
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Note(tr("This saves a copy with the current model and reply settings.", "تُحفظ نسخة بالنموذج الحالي وإعدادات الرد."))
                Field(tr("Name", "الاسم"), name) { name = it.take(40) }
                if (nameUsed) Text(tr("This name is in use.", "الاسم مستخدم بالفعل."), color = colors.error)
            }
        },
        confirmButton = { TextButton({
            naming = false
            save(profile.copy(id = UUID.randomUUID().toString(), name = name.trim()))
        }, enabled = name.isNotBlank() && !nameUsed) { Text(tr("Save", "حفظ")) } },
        dismissButton = { TextButton({ naming = false }) { Text(tr("Cancel", "إلغاء")) } })
    if (remove) AlertDialog(onDismissRequest = { remove = false }, modifier = readingOrder,
        title = { Text(tr("Delete this profile?", "حذف هذا الملف؟")) },
        text = {
            val savedName = initial.deletionLabel()
            Text(modifier = Modifier.verticalScroll(rememberScrollState()), text = tr("You’ll delete “$savedName” and switch to Everyday.",
                "سيُحذف الملف «$savedName» وسيتفعّل الملف «يومي»."))
        },
        confirmButton = { TextButton({
            p.saveProfiles(p.customProfiles().filterNot { it.id == initial.id })
            Profile("everyday").applyTo(p)
            close()
        }) { Text(tr("Delete", "حذف")) } }, dismissButton = { TextButton({ remove = false }) { Text(tr("Cancel", "إلغاء")) } })
}

@Composable
private fun ProfileActions(canCopy: Boolean, canSave: Boolean, onCopy: () -> Unit, onSave: () -> Unit) {
    val copyLabel = tr("Save as new", "حفظ كملف جديد")
    val saveLabel = tr("Save", "حفظ")
    val measure = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        val gap = 10.dp
        val padding = ButtonDefaults.ContentPadding
        val direction = LocalLayoutDirection.current
        val density = LocalDensity.current
        val insets = padding.calculateLeftPadding(direction) + padding.calculateRightPadding(direction)
        fun fits(text: String, width: Dp) =
            measure.measure(text, style, softWrap = false).size.width <= with(density) { (width - insets).roundToPx() }
        val saveWidth = (maxWidth - gap) / 2.4f
        val copyWidth = maxWidth - gap - saveWidth
        val stacked = !fits(copyLabel, copyWidth) || !fits(saveLabel, saveWidth)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedButton(onCopy, if (stacked) Modifier.fillMaxWidth() else Modifier.weight(1.4f),
                enabled = canCopy, colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
                border = BorderStroke(1.dp, if (canCopy) colors.outline else colors.outlineVariant)) { Text(copyLabel) }
            Button(onSave, if (stacked) Modifier.fillMaxWidth() else Modifier.weight(1f),
                enabled = canSave) { Text(saveLabel) }
        }
    }
}

@Composable
internal fun selectedAppLabel(pkg: String): String {
    val pm = LocalContext.current.packageManager
    return remember(pkg, pm) {
        try {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                .lineSequence().first().trim().take(60).ifBlank { displayIdentifier(pkg) }
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            displayIdentifier(pkg)
        }
    }
}

@Composable
internal fun modeTitle(preview: Boolean, restrictedPackage: String?) = when {
    restrictedPackage != null -> tr("One app only", "تطبيق واحد فقط")
    preview -> tr("Preview only", "معاينة فقط")
    else -> tr("Use profile settings", "اتباع إعدادات الملف")
}

@Composable
private fun SessionModePicker(preview: Boolean, restrictedPackage: String?, choose: (Boolean, String?) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf(false) }
    val title = tr("Session mode", "وضع الجلسة")
    val previewHint = tr("Share your request and readable screen text with the model to preview the steps.",
        "شارك طلبك والنص المقروء على الشاشة مع النموذج لمعاينة الخطوات.")
    val appHint = tr("Share your request and visible text from one app with the model.",
        "شارك طلبك والنص الظاهر في تطبيق واحد مع النموذج.")
    val mode = modeTitle(preview, restrictedPackage)
    Surface(onClick = { picking = true },
        modifier = Modifier.pickerButton(pickerDescription(title, mode), tr("Change session mode", "تغيير وضع الجلسة")) { picking = true },
        shape = RoundedCornerShape(18.dp), color = colors.background) {
        PickerRow {
            Note(title)
            Text(mode, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge)
        }
    }
    if (restrictedPackage != null) {
        Note(selectedAppLabel(restrictedPackage))
        Note(displayIdentifier(restrictedPackage))
        CardAction({ apps = true }) { Text(tr("Change app", "تغيير التطبيق")) }
    }
    if (preview || restrictedPackage != null) {
        Note(if (preview) previewHint else appHint)
        Note(tr("Silent profiles show captions in this mode.", "تظهر الردود نصيًا للملفات الصامتة في هذا الوضع."))
        Note(tr("No phone control, screenshots, contacts or memory. Applies to all profiles until you change it.",
            "بدون تحكّم أو صور شاشة أو جهات اتصال أو ذاكرة. يسري على جميع الملفات حتى تغيّره."))
    }
    if (picking) ChoiceDialog(title, { picking = false }) {
        Choice(modeTitle(false, null), tr("Restore the controls and sharing options in your settings.",
            "استعادة خيارات التحكّم والمشاركة المحفوظة."), !preview && restrictedPackage == null) {
            choose(false, null)
            picking = false
        }
        Choice(modeTitle(true, null), previewHint, preview) {
            choose(true, null)
            picking = false
        }
        Choice(tr("One app only", "تطبيق واحد فقط"), appHint, restrictedPackage != null) {
            picking = false
            apps = true
        }
    }
    if (apps) AppPicker(restrictedPackage, { apps = false }) {
        choose(false, it)
        apps = false
    }
}

@Composable
private fun AppPicker(selected: String?, close: () -> Unit, choose: (String) -> Unit) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val apps by produceState<List<Pair<String, String>>?>(null, context) {
        value = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(launcher, 0)
                .filter { it.activityInfo.packageName != context.packageName }
                .distinctBy { it.activityInfo.packageName }
                .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
                .sortedBy { it.first.lowercase() }
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(readingOrder, shape = RoundedCornerShape(28.dp), color = colors.surface) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Field(tr("Search apps", "البحث عن تطبيق"), query) { query = it }
                val matches = apps?.filter { (label, id) ->
                    label.contains(query.trim(), ignoreCase = true) || id.contains(query.trim(), ignoreCase = true)
                }
                when {
                    matches == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    matches.isEmpty() -> Note(tr("No matching apps", "لا توجد تطبيقات مطابقة"))
                    else -> LazyColumn(Modifier.weight(1f, fill = false).selectableGroup()) {
                        items(matches, key = { it.second }) { (label, id) ->
                            Choice(label, displayIdentifier(id), id == selected) { choose(id) }
                        }
                    }
                }
                TextButton(close, Modifier.align(Alignment.End)) { Text(tr("Cancel", "إلغاء")) }
            }
        }
    }
}

@Composable
private fun ContactPermission() {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(ctx.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    CardAction({ if (granted) ctx.appInfo() else request.launch(Manifest.permission.READ_CONTACTS) }) {
        Text(if (granted) tr("Manage contacts access", "إدارة إذن جهات الاتصال") else tr("Allow contacts lookup", "السماح بالبحث في جهات الاتصال"))
    }
}

/** The assistant key and the Quick Settings tile. They take effect at once, without Save. */
@Composable
private fun StartAnywhere(resumes: Int) {
    val ctx = LocalContext.current
    val assistant = remember(resumes) { isAssistant(ctx) }
    Column {
        Text(tr("Digital assistant", "المساعد الرقمي"), fontWeight = FontWeight.Medium)
        Note(if (assistant) tr("Jusvoq is your assistant. Use your phone’s assistant key or gesture to start talking.",
            "Jusvoq هو مساعدك. استخدم زر المساعد أو إيماءته في جوالك لبدء الكلام.")
        else tr("Not selected. Choose Jusvoq to start talking with your phone’s assistant key or gesture.",
            "غير محدّد. اختر Jusvoq لتبدأ الكلام بزر المساعد أو إيماءته."))
        CardAction({
            // Android has no request dialog for this role, so the user picks it in system settings.
            listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS)
                .any { page -> runCatching { ctx.startActivity(Intent(page)) }.isSuccess }
        }) { Text(if (assistant) tr("Change assistant", "تغيير المساعد") else tr("Choose assistant", "اختيار المساعد")) }
    }
    if (Build.VERSION.SDK_INT >= 33) TileOffer()
}

@RequiresApi(33)
@Composable
private fun TileOffer() {
    val ctx = LocalContext.current
    val label = stringResource(R.string.app_name)
    var result by remember { mutableStateOf<Int?>(null) }
    val added = result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ||
        result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED
    Column {
        Text(tr("Quick Settings tile", "زر الإعدادات السريعة"), fontWeight = FontWeight.Medium)
        Note(if (result == null || added) tr("Start or end a session from the top of the screen.", "ابدأ الجلسة أو أنهِها من أعلى الشاشة.")
            else tr("Not added. You can add it when you edit Quick Settings.", "لم يُضف الزر. يمكنك إضافته عند تعديل الإعدادات السريعة."))
        CardAction({
            ctx.getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(ctx, SessionTile::class.java), label,
                Icon.createWithResource(ctx, R.drawable.ic_dive), ctx.mainExecutor) { result = it }
        }, enabled = !added) { Text(if (added) tr("Tile added", "أُضيف الزر") else tr("Add tile", "إضافة الزر")) }
    }
}

@Composable
private fun ReplyPicker(selected: Reply, choose: (Reply) -> Unit) {
    val labels = Reply.entries.map { it.title() }
    val measure = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Reserve room for the checkmark and horizontal padding in each segment.
        val labelSpace = constraints.maxWidth / labels.size - with(LocalDensity.current) { 46.dp.roundToPx() }
        if (labels.any { measure.measure(it, style, softWrap = false).size.width > labelSpace }) {
            Column(Modifier.selectableGroup()) {
                Reply.entries.forEachIndexed { i, reply ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(selected == reply, role = Role.RadioButton) { choose(reply) },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected == reply, onClick = null)
                        Text(labels[i], Modifier.padding(horizontal = 12.dp))
                    }
                }
            }
        } else {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                Reply.entries.forEachIndexed { i, reply ->
                    SegmentedButton(selected == reply, { choose(reply) },
                        SegmentedButtonDefaults.itemShape(i, labels.size)) { Text(labels[i]) }
                }
            }
        }
    }
}

/** The phone's voice and speed for replies. Only for profiles whose replies the phone reads. */
@Composable
private fun ReplyVoicePicker(english: Boolean, chosen: ReplyVoice, change: (ReplyVoice) -> Unit) {
    val ctx = LocalContext.current
    val sampler = remember(ctx, english) { VoiceSampler(ctx, english) }
    // Leaving the screen or the app releases the engine. Coming back finds voices installed meanwhile.
    LifecycleResumeEffect(sampler) {
        sampler.open()
        onPauseOrDispose { sampler.close() }
    }
    val all = sampler.voices.orEmpty()
    val choices = remember(all) { ReplyVoices.choices(all, english) }
    val automatic = ReplyVoices.automatic(all, sampler.default, english)
    val selected = choices.find { it.name == chosen.name }
    val names = choices.mapIndexed { i, voice -> voice.name to tr("Voice ${i + 1}", "صوت ${i + 1}") }.toMap()
    val automaticTitle = tr("Automatic", "تلقائي")
    val shown = selected?.let { names[it.name] } ?: listOfNotNull(automaticTitle, names[automatic?.name]).joinToString(" · ")
    val heard = (selected ?: automatic)?.name

    SamplePicker(tr("Voice for replies", "صوت الردود"), shown, tr("Change voice", "تغيير الصوت"), sampler::stop) { close ->
        SampleChoice(automaticTitle, names[automatic?.name] ?: tr("Your phone's own choice", "الصوت الذي يحدده جوالك"),
            selected == null, automatic?.let { { sampler.play(it.name, chosen.speed) } }) {
            change(chosen.copy(name = ""))
            close()
        }
        choices.forEach { voice ->
            val quality = when {
                voice.quality >= android.speech.tts.Voice.QUALITY_HIGH -> tr("High quality", "جودة عالية")
                voice.quality >= android.speech.tts.Voice.QUALITY_NORMAL -> tr("Normal quality", "جودة عادية")
                else -> tr("Basic quality", "جودة منخفضة")
            }
            val internet = if (voice.online) tr("Needs internet, the reply text goes to the speech service",
                "يحتاج إنترنت، ويُرسل نص الرد إلى خدمة النطق") else ""
            SampleChoice(names.getValue(voice.name),
                listOf(quality, voice.country(english), internet).filter { it.isNotBlank() }.joinToString(" · "),
                voice == selected, { sampler.play(voice.name, chosen.speed) }) {
                change(chosen.copy(name = voice.name))
                close()
            }
        }
    }
    if (sampler.voices != null && heard == null) Note(
        if (choices.isEmpty()) tr("Your phone has no installed voice for this language. Add one in its speech settings.",
            "ما في جوالك صوت مثبّت لهذه اللغة. أضف صوتًا من إعدادات النطق.")
        else tr("The voices for this language need internet, so the reply text goes to the speech service. To avoid that, install an offline voice.",
            "أصوات هذه اللغة تحتاج إنترنت، ويُرسل نص الرد إلى خدمة النطق. لتجنّب ذلك ثبّت صوتًا يعمل بدون إنترنت."))
    SamplePicker(tr("Reply speed", "سرعة القراءة"), chosen.speed.title(), tr("Change speed", "تغيير السرعة"), sampler::stop) { close ->
        ReplySpeed.entries.forEach { speed ->
            SampleChoice(speed.title(), if (speed == ReplySpeed.Normal) tr("The speed set on your phone", "السرعة المحددة في جوالك")
                else displayIdentifier("×${speed.factor}"), speed == chosen.speed, heard?.let { { sampler.play(it, speed) } }) {
                change(chosen.copy(speed = speed))
                close()
            }
        }
    }
    CardAction({
        listOf("com.android.settings.TTS_SETTINGS", Settings.ACTION_SETTINGS)
            .any { page -> runCatching { ctx.startActivity(Intent(page)) }.isSuccess }
    }) { Text(tr("Phone speech settings", "إعدادات النطق في الجوال")) }
}

@Composable
private fun ReplySpeed.title() = when (this) {
    ReplySpeed.Slow -> tr("Slow", "بطيئة")
    ReplySpeed.Normal -> tr("Normal", "عادية")
    ReplySpeed.Fast -> tr("Fast", "سريعة")
    ReplySpeed.Faster -> tr("Faster", "أسرع")
}

/** A picker row whose list can play samples. Closing the list stops them. */
@Composable
private fun SamplePicker(title: String, value: String, action: String, stop: () -> Unit,
                         options: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Surface(onClick = { open = true },
        modifier = Modifier.pickerButton(pickerDescription(title, value), action) { open = true },
        shape = RoundedCornerShape(18.dp), color = colors.background) {
        PickerRow {
            Note(title)
            Text(value, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyLarge)
        }
    }
    val close = { stop(); open = false }
    if (open) ChoiceDialog(title, close) { options(close) }
}

/** A choice with a button that plays it. [play] is null when there is nothing to hear. */
@Composable
private fun SampleChoice(title: String, hint: String, selected: Boolean, play: (() -> Unit)?, choose: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Choice(title, hint, selected, choose) }
        if (play != null) IconButton(play) {
            SessionGlyph(Glyph.Speaker, tint = colors.primary, label = tr("Listen to: $title", "استمع إلى: $title"))
        }
    }
}

/** Who plans long tasks in a Gemini Live call. ChatGPT can be chosen only while signed in. */
@Composable
private fun LongTasksPicker(p: Prefs, signedIn: Boolean, profile: Profile, change: (Profile) -> Unit) {
    val onPlan = profile.longTasks == LongTasks.ChatGpt
    val choice = signedIn || onPlan
    Note(tr("Gemini stays the voice of the call and does short steps itself.", "يبقى Gemini صوت المكالمة وينفّذ الخطوات القصيرة بنفسه.") + " " +
        if (choice) tr("Choose who plans tasks with several steps.", "اختر من يخطط للمهام متعددة الخطوات.")
        else tr("It also plans tasks with several steps. Sign in to let your ChatGPT plan do that instead.",
            "وهو يخطط أيضًا للمهام متعددة الخطوات. سجّل الدخول إذا تبي اشتراكك في ChatGPT يتولاها بدله."))
    // A saved choice stays visible after signing out, so it can be changed back.
    if (choice) Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Choice("Gemini", tr("Default", "الافتراضي"), !onPlan) { change(profile.copy(longTasks = LongTasks.Gemini)) }
        Choice(tr("Your ChatGPT plan", "اشتراكك في ChatGPT"), tr("Counts toward your plan or credits.", "يُحسب من اشتراكك أو رصيدك."), onPlan) {
            if (signedIn) change(profile.copy(longTasks = LongTasks.ChatGpt))
        }
    }
    if (onPlan) ModelPicker(p, ProviderPreset.ChatGPT, ModelRole.LongTasks, profile, change)
    if (onPlan || !signedIn) ChatGptConnection(p, longTasks = true)
    Note(tr("With ChatGPT, OpenAI also receives each long task, your recent words as text, app names, visible screen text and, if screenshots are on, pictures of the screen. It gets no audio. Google receives the call as before. Preview and one-app sessions never do this.",
        "مع ChatGPT، تستقبل OpenAI أيضًا كل مهمة طويلة وكلامك الأخير كنص وأسماء التطبيقات والنص الظاهر على الشاشة، وصور الشاشة إذا كانت مفعّلة. ما يصلها أي صوت. وتستقبل Google المكالمة كالمعتاد. ما يحدث هذا أبدًا في جلسات المعاينة أو التطبيق الواحد."))
}

@Composable
private fun ModelPicker(p: Prefs, service: ProviderPreset, role: ModelRole, profile: Profile, change: (Profile) -> Unit) {
    val title = tr(role.english, role.arabic)
    val plan = service == ProviderPreset.ChatGPT
    val account by p.chatGpt.models.collectAsState()
    val choices = if (plan) account else remember(service, role) { service.choices(role) }
    val current = role.current(profile)
    val selected = choices.find { it.id == current }
    var open by remember(service, role) { mutableStateOf(false) }
    var manual by remember(service, role) { mutableStateOf(false) }
    var draft by remember(service, role, current) { mutableStateOf(current) }
    val model = selected?.label ?: current
    val shown = if (model.isBlank()) tr("Enter model ID", "أدخل معرّف النموذج") else displayIdentifier(model)
    var loading by remember(service, role) { mutableStateOf(false) }
    var stale by remember(service, role) { mutableStateOf(false) }
    val show = {
        draft = current
        manual = choices.isEmpty() && !plan
        loading = plan
        open = true
    }
    // A ChatGPT account's models change, so ask again each time. The saved list shows meanwhile.
    if (plan && open) LaunchedEffect(Unit) {
        stale = try {
            p.chatGpt.loadModels()
            false
        } catch (_: ActionFailed) {
            true
        }
        loading = false
    }
    Surface(onClick = show,
        modifier = Modifier.pickerButton(pickerDescription(title, shown), tr("Change model", "تغيير النموذج"), show),
        shape = RoundedCornerShape(18.dp), color = colors.background) {
        PickerRow {
            Note(title)
            Text(shown, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge)
        }
    }
    if (open) ChoiceDialog(title, { open = false }) {
        if (manual) {
            Note(tr("Use a model ID supported by this provider for this role.",
                "استخدم معرّف نموذج يدعمه المزوّد لهذه المهمة."))
            Field(tr("Model ID", "معرّف النموذج"), draft) { draft = it }
            Button({
                change(role.select(profile, draft.trim()))
                open = false
            }, Modifier.fillMaxWidth(), enabled = draft.isNotBlank()) {
                Text(tr("Use this model", "استخدام هذا النموذج"))
            }
            if (choices.isNotEmpty() || plan) TextButton({ manual = false }) {
                Text(tr("Back to models", "العودة للنماذج"))
            }
        } else {
            if (selected == null && current.isNotBlank()) {
                Choice(tr("Custom model", "نموذج مخصّص"), displayIdentifier(current), true) { manual = true }
            }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (stale) Note(if (choices.isEmpty()) tr("Sign in and check your connection to see the models in your plan.",
                "سجّل الدخول وتأكد من الإنترنت لعرض نماذج اشتراكك.")
                else tr("Couldn't update the list. These are the saved models.", "تعذّر تحديث القائمة. هذه النماذج المحفوظة."))
            choices.forEachIndexed { index, option ->
                Choice(displayIdentifier(option.label),
                    if (index == 0 && !plan) tr("Default", "الافتراضي") else displayIdentifier(option.id),
                    selected == option) {
                    change(role.select(profile, option.id))
                    open = false
                }
            }
            TextButton({ manual = true }) {
                Text(tr("Advanced · Enter model ID", "متقدّم · إدخال معرّف النموذج"))
            }
        }
    }
}
