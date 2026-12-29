package app.jusvoq.android

import org.json.JSONObject

enum class Reply { Voice, Captions, Silent }

/** Behavior and model routing only. Credentials, consent and language stay local to the device. */
data class Profile(
    val id: String,
    val name: String = "",
    val guide: Boolean = false,
    val drawing: Boolean = true,
    val reply: Reply = Reply.Captions,
    val deep: Boolean = false,
    val provider: String = "gemini",
    val endpoint: String = "",
    val model: String = Prefs.DEFAULT_MODEL,
    val planner: String = Prefs.DEFAULT_PLANNER,
    val fast: String = Prefs.DEFAULT_FAST,
    val text: Boolean = false,
    val vision: Boolean = true,
    val longTasks: LongTasks = LongTasks.Gemini,
    val longTaskModel: String = ProviderPreset.ChatGPT.planner,
    val webSearch: Boolean = true,
) {
    val custom get() = name.isNotEmpty()

    /** Guide profiles have no tasks to hand over, and only Gemini Live hands them over. */
    val longTasksOnChatGpt get() = provider == "gemini" && !text && !guide && longTasks == LongTasks.ChatGpt

    /** Gemini Live speaks with its own voice. Every other model's replies are read by the phone. */
    val readByPhone get() = reply == Reply.Voice && (text || provider != "gemini")

    fun applyTo(prefs: Prefs) = with(prefs) {
        activeProfile = id
        guide = this@Profile.guide
        drawing = this@Profile.drawing
        quiet = reply != Reply.Voice
        silent = reply == Reply.Silent
        deepThinking = deep
        provider = this@Profile.provider
        endpoint = this@Profile.endpoint
        model = this@Profile.model
        plannerModel = planner
        fastModel = fast
        vision = this@Profile.vision
        textMode = text || provider != "gemini"
        longTasks = this@Profile.longTasks
        longTaskModel = this@Profile.longTaskModel
        webSearch = this@Profile.webSearch
    }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name)
        .put("guide", guide).put("drawing", drawing).put("reply", reply.name)
        .put("deep", deep).put("provider", provider).put("endpoint", endpoint)
        .put("model", model).put("planner", planner).put("fast", fast).put("text", text).put("vision", vision)
        .put("longTasks", longTasks.saved).put("longTaskModel", longTaskModel).put("webSearch", webSearch)

    companion object {
        fun fromJson(json: JSONObject) = with(json) {
            Profile(
                getString("id"), getString("name"), getBoolean("guide"), getBoolean("drawing"),
                Reply.valueOf(getString("reply")), getBoolean("deep"), getString("provider"),
                getString("endpoint"), getString("model"), getString("planner"), getString("fast"),
                getBoolean("text"), optBoolean("vision", true),
                LongTasks.from(optString("longTasks")), optString("longTaskModel").ifBlank { ProviderPreset.ChatGPT.planner },
                optBoolean("webSearch", true)
            )
        }

        fun current(p: Prefs): Profile = with(p) {
            Profile(
                activeProfile, customProfiles().find { it.id == activeProfile }?.name.orEmpty(),
                guide, drawing, when {
                    silent -> Reply.Silent
                    quiet -> Reply.Captions
                    else -> Reply.Voice
                }, deepThinking, provider, endpoint, model, plannerModel, fastModel, textMode, vision,
                longTasks, longTaskModel, webSearch
            )
        }
    }
}
