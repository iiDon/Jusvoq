package app.jusvoq.android

internal const val QWEN_SUFFIX = ".ap-southeast-1.maas.aliyuncs.com/compatible-mode/v1"


internal enum class ProviderPreset(val label: String, val adapter: String, val base: String, val planner: String) {
    Gemini("Gemini", "gemini", "", Prefs.DEFAULT_PLANNER),
    OpenAI("OpenAI", "openai", Prefs.defaultEndpoint("openai"), "gpt-4.1-mini"),
    Claude("Claude", "anthropic", Prefs.defaultEndpoint("anthropic"), "claude-sonnet-4-6"),
    Kimi("Kimi", "openai", "https://api.moonshot.ai/v1", "kimi-k3.1-pro"),
    Qwen("Qwen", "openai", "", "qwen3-vl-plus"),
    Custom("OpenAI compatible", "openai", "", "")
}

internal fun Profile.service(): ProviderPreset = when {
    provider == "gemini" -> ProviderPreset.Gemini
    provider == "anthropic" -> ProviderPreset.Claude
    endpoint == ProviderPreset.OpenAI.base -> ProviderPreset.OpenAI
    endpoint == ProviderPreset.Kimi.base -> ProviderPreset.Kimi
    endpoint.startsWith("https://") && endpoint.endsWith(QWEN_SUFFIX) -> ProviderPreset.Qwen
    else -> ProviderPreset.Custom
}

internal enum class ModelRole(val english: String, val arabic: String) {
    Live("Live model", "نموذج المكالمة المباشرة"),
    Planner("Planner model", "نموذج التخطيط"),
    Fast("Fast model", "النموذج السريع");

    fun current(profile: Profile) = when (this) {
        Live -> profile.model
        Planner -> profile.planner
        Fast -> profile.fast
    }

    fun select(profile: Profile, id: String) = when (this) {
        Live -> profile.copy(model = id)
        Planner -> profile.copy(planner = id)
        Fast -> profile.copy(fast = id)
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
    if (this != ProviderPreset.Gemini && role != ModelRole.Planner) return emptyList()
    return when (this) {
        ProviderPreset.Gemini -> when (role) {
            ModelRole.Live -> live
            ModelRole.Planner -> listOf(helium, flash, lite)
            ModelRole.Fast -> listOf(lite, flash)
        }
        ProviderPreset.OpenAI -> listOf(
            ModelChoice(planner, "GPT-4.1 mini"),
            ModelChoice("gpt-4.1", "GPT-4.1"),
            ModelChoice("gpt-4.1-nano", "GPT-4.1 nano"),
        )
        ProviderPreset.Claude -> listOf(
            ModelChoice(planner, "Claude Sonnet 4.6"),
            ModelChoice("claude-sonnet-5-5", "Claude Sonnet 5.5"),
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
        ProviderPreset.Custom -> emptyList()
    }
}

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
            text = previous?.text ?: (to != ProviderPreset.Gemini),
        )
    }
}
