package app.jusvoq.android

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Sends model requests on the user's ChatGPT plan. There is no fallback to a key or another provider. */
internal class ChatGptPlan(
    private val tokens: PlanTokens, private val vision: Boolean,
    /** Models that work only without web search. Shared by all sessions until the app closes or the user signs out. */
    private val searchless: MutableSet<String> = noSearch,
    /** Models that refuse cache breakpoints, for as long. The plan's documentation does not mention the field. */
    private val markless: MutableSet<String> = noMarks,
    /** Models that refuse an effort update inside the conversation, for as long. */
    private val fixed: MutableSet<String> = ResponsesApi.fixedEffort,
    private val english: () -> Boolean,
) {
    /** Models that refused the reasoning setting. */
    private val plain = ConcurrentHashMap.newKeySet<String>()

    /**
     * [check] runs right before every request leaves, because getting a token can take a moment and a private
     * window may have closed meanwhile. Text reaches [onText] while the model is still writing.
     * [search] offers OpenAI's web search beside the phone tools.
     *
     * A refused request is repeated with one thing less each time: another token, no reasoning setting, no effort update,
     * no cache breakpoints, no web search. Nothing comes back once removed, so this ends after six requests at most.
     *
     * [socket] is the open connection of a chat. It gets the first request only. When it has no answer to give, the same
     * request goes over HTTP at once.
     */
    suspend fun complete(
        http: OkHttpClient, payload: JSONObject, model: String, check: () -> Unit = {}, onText: (String) -> Unit = {},
        search: Boolean = false, onUsage: (TokenUsage) -> Unit = {}, socket: PlanSocket? = null,
    ): JSONObject {
        var stale: String? = null
        val tools = ResponsesApi.declared(payload).isNotEmpty()
        var searching = search && tools && model !in searchless
        var marking = payload.optBoolean(APPEND_ONLY) && ResponsesApi.breakpoints(model) && model !in markless
        var updating = ResponsesApi.harder(payload) && ResponsesApi.updates(model) && model !in fixed
        // What this request learned about the model. A guess counts only when leaving it out was the last change.
        val named = mutableListOf<MutableSet<String>>()
        var guess: MutableSet<String>? = null
        var line = socket
        while (true) {
            val token = try { tokens.access(stale) } catch (e: PlanFailed) {
                socket?.drop()
                throw failed(e.problem, e.detail)
            }
            val reasoning = ResponsesApi.reasons(model) && model !in plain
            val body = ResponsesApi.encode(payload, model, vision, reasoning, searching, marking, updating)
            val request = Request.Builder().url(OpenAiAuth.RESPONSES).header("Authorization", "Bearer $token")
                .post(body.toString().toRequestBody(JSON)).build()
            check()
            try {
                val tried = line
                line = null
                val reply = tried?.ask(token, body, tools, searching, onText, onUsage) ?: run {
                    if (tried != null) check()
                    responsesStream(http, request, tools, onText, searching, onUsage).also { tried?.workedOverHttp() }
                }
                return reply.also {
                    // Only a success right after leaving something out proves that it was the problem.
                    (named + listOfNotNull(guess)).forEach { it += model }
                    tokens.report(null)
                }
            } catch (_: ProviderOffline) {
                throw failed(PlanProblem.Offline)
            } catch (e: ResponsesError) {
                // Every repeat changes the request, and every one follows a refusal before any output, so no command runs twice.
                if (e.status == 401 && stale == null) { stale = token; guess = null }
                else if (e.status == 400 && reasoning && e.param.startsWith("reasoning")) { plain += model; guess = null }
                else if (updating && reasoning && ResponsesApi.refusedUpdate(e, body) != false) {
                    updating = false
                    if (e.param.isEmpty()) guess = fixed else { named += fixed; guess = null }
                } else if (marking && e.status == 400 && ("prompt_cache" in e.param || e.param.isEmpty())) {
                    marking = false
                    if (e.param.isEmpty()) guess = markless else { named += markless; guess = null }
                } else if (searching && WebSearch.refused(e)) {
                    searching = false
                    if (e.param.startsWith("tools")) { named += searchless; guess = null } else guess = searchless
                }
                else throw failed(problem(e), e.detail)
            }
        }
    }

    private fun failed(problem: PlanProblem, detail: String = ""): PlanFailed {
        tokens.report(problem, detail)
        return PlanFailed(problem, detail, english())
    }

    companion object {
        private val noSearch: MutableSet<String> = ConcurrentHashMap.newKeySet()
        private val noMarks: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /** The next account may have other rights. */
        fun signedOut() {
            noSearch.clear()
            noMarks.clear()
            ResponsesApi.fixedEffort.clear()
        }

        private val JSON = "application/json".toMediaType()

        /** developers.openai.com/siwc/token-sharing-open-source/errors-and-recovery */
        fun problem(e: ResponsesError): PlanProblem = when (e.code) {
            "subscription_sharing_usage_limit_exceeded" -> PlanProblem.UsageLimit
            "subscription_sharing_user_not_eligible" -> PlanProblem.NotEligible
            "subscription_sharing_usage_unavailable", "subscription_sharing_user_unavailable" -> PlanProblem.Busy
            "subscription_sharing_invalid_user" -> PlanProblem.SignInAgain
            "subscription_sharing_unsupported_capability" ->
                if (e.param == "model" || e.param.isEmpty()) PlanProblem.Model else PlanProblem.Rejected
            "model_not_found" -> PlanProblem.Model
            else -> when (e.status) {
                401 -> PlanProblem.SignInAgain
                403 -> PlanProblem.NotPermitted
                404 -> PlanProblem.Model
                0, 408, 429, in 500..599 -> PlanProblem.Busy
                else -> PlanProblem.Rejected
            }
        }
    }
}
