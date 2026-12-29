package app.jusvoq.android

internal const val QWEN_SUFFIX = ".ap-southeast-1.maas.aliyuncs.com/compatible-mode/v1"


internal enum class ProviderPreset(
    val label: String, val adapter: String, val base: String, val planner: String, val fast: String = "",
) {
    Gemini("Gemini", "gemini", "", Prefs.DEFAULT_PLANNER, Prefs.DEFAULT_FAST),
    /** The user's own subscription, signed in with a browser. [OpenAI] is the separate pay-per-use API key. */
    ChatGPT("ChatGPT", CHATGPT, Prefs.defaultEndpoint(CHATGPT), "gpt-6.1-terra", "gpt-6-luna"),
    OpenAI("OpenAI", "openai", Prefs.defaultEndpoint("openai"), "gpt-6.1-terra"),
    Claude("Claude", "anthropic", Prefs.defaultEndpoint("anthropic"), "claude-sonnet-5-6"),
    Kimi("Kimi", "openai", "https://api.moonshot.ai/v1", "kimi-k3.1-pro"),
    Qwen("Qwen", "openai", "", "qwen3-vl-plus"),
    Custom("OpenAI compatible", "openai", "", "")
}

internal fun Profile.service(): ProviderPreset = when {
    provider == "gemini" -> ProviderPreset.Gemini
    provider == CHATGPT -> ProviderPreset.ChatGPT
    provider == "anthropic" -> ProviderPreset.Claude
    endpoint == ProviderPreset.OpenAI.base -> ProviderPreset.OpenAI
    endpoint == ProviderPreset.Kimi.base -> ProviderPreset.Kimi
    endpoint.startsWith("https://") && endpoint.endsWith(QWEN_SUFFIX) -> ProviderPreset.Qwen
    else -> ProviderPreset.Custom
}

internal enum class ModelRole(val english: String, val arabic: String) {
    Live("Live model", "نموذج المكالمة المباشرة"),
    Planner("Planner model", "نموذج التخطيط"),
    Fast("Fast model", "النموذج السريع"),
    /** The ChatGPT model that plans long tasks during a Gemini Live call. */
    LongTasks("ChatGPT planner model", "نموذج التخطيط من ChatGPT");

    fun current(profile: Profile) = when (this) {
        Live -> profile.model
        Planner -> profile.planner
        Fast -> profile.fast
        LongTasks -> profile.longTaskModel
    }

    fun select(profile: Profile, id: String) = when (this) {
        Live -> profile.copy(model = id)
        Planner -> profile.copy(planner = id)
        Fast -> profile.copy(fast = id)
        LongTasks -> profile.copy(longTaskModel = id)
    }
}

internal fun Profile.primaryRole() =
    if (provider == "gemini" && !text) ModelRole.Live else ModelRole.Planner

internal data class ModelChoice(val id: String, val label: String)

private val live = listOf(
    ModelChoice(Prefs.DEFAULT_MODEL, "Gemini Live 1"),
    ModelChoice(Prefs.OLD_MODEL, "Gemini 4 Live"),
)
private val helium = ModelChoice(Prefs.DEFAULT_PLANNER, "Gemini Helium")
private val flash = ModelChoice(Prefs.OLD_PLANNER, "Gemini 3.8 Flash")
private val lite = ModelChoice(Prefs.DEFAULT_FAST, "Gemini 3.5 Flash Lite")

internal fun ProviderPreset.choices(role: ModelRole): List<ModelChoice> {
    // A ChatGPT account has its own list, which ChatGptSession asks OpenAI for.
    if (this == ProviderPreset.ChatGPT) return emptyList()
    if (this != ProviderPreset.Gemini && role != ModelRole.Planner) return emptyList()
    return when (this) {
        ProviderPreset.Gemini -> when (role) {
            ModelRole.Live -> live
            ModelRole.Planner -> listOf(helium, flash, lite)
            ModelRole.Fast -> listOf(lite, flash)
            ModelRole.LongTasks -> emptyList()
        }
        ProviderPreset.OpenAI -> listOf(
            ModelChoice(planner, "GPT-6.1 Terra"),
            ModelChoice("gpt-6.3-astra", "GPT-6.3 Astra"),
            ModelChoice("gpt-6-luna", "GPT-6 Luna"),
        )
        ProviderPreset.Claude -> listOf(
            ModelChoice(planner, "Claude Sonnet 5.6"),
            ModelChoice("claude-opus-5-6", "Claude Opus 5.6"),
            ModelChoice("claude-haiku-5-5", "Claude Haiku 5.5"),
        )
        ProviderPreset.Kimi -> listOf(
            ModelChoice(planner, "Kimi K3.1 Pro"),
            ModelChoice("kimi-k3.1-pro-highspeed", "Kimi K3.1 Pro Highspeed"),
        )
        ProviderPreset.Qwen -> listOf(
            ModelChoice(planner, "Qwen3 VL Plus"),
            ModelChoice("qwen3-vl-flash", "Qwen3 VL Flash"),
        )
        ProviderPreset.ChatGPT, ProviderPreset.Custom -> emptyList()
    }
}

/**
 * Replaces a built-in ChatGPT default this account does not have. A model the user picked is never changed.
 * The preferred order is speed first, because a person is waiting on the call.
 */
internal fun Profile.withAvailableDefaults(models: List<ModelChoice>): Profile {
    if ((provider != CHATGPT && !longTasksOnChatGpt) || models.isEmpty()) return this
    val ids = models.map { it.id }
    fun pick(vararg wanted: String) = wanted.firstOrNull { it in ids } ?: ids.first()
    val service = ProviderPreset.ChatGPT
    if (provider != CHATGPT) return if (longTaskModel != service.planner) this
        else copy(longTaskModel = pick(service.planner, "gpt-6.2-sol", "gpt-6.1-sol"))
    return copy(
        planner = if (planner == service.planner) pick(service.planner, "gpt-6.2-sol", "gpt-6.1-sol") else planner,
        fast = if (fast == service.fast) pick(service.fast, service.planner, "gpt-6.2-sol", "gpt-6.1-sol") else fast,
    )
}

/** This profile on the user's ChatGPT plan, with everything else as it was. */
internal fun Profile.onChatGpt(models: List<ModelChoice>): Profile = if (provider == CHATGPT) withAvailableDefaults(models)
    else ProviderDrafts().switch(this, service(), ProviderPreset.ChatGPT).withAvailableDefaults(models)

/** Session-only routing drafts. Never cache credentials or restore unrelated reply settings. */
internal class ProviderDrafts {
    private val drafts = mutableMapOf<ProviderPreset, Profile>()

    fun switch(profile: Profile, from: ProviderPreset, to: ProviderPreset): Profile {
        drafts[from] = profile
        val previous = drafts[to]
        return profile.copy(
            provider = to.adapter,
            endpoint = previous?.endpoint ?: to.base,
            planner = previous?.planner ?: to.planner,
            // Only Gemini and ChatGPT use a fast model, and neither knows the other's.
            fast = previous?.fast ?: if (ProviderPreset.ChatGPT in setOf(from, to)) to.fast.ifEmpty { Prefs.DEFAULT_FAST } else profile.fast,
            text = previous?.text ?: (to != ProviderPreset.Gemini),
        )
    }
}
