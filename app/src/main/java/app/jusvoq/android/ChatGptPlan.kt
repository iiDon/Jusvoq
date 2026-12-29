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
    private val english: () -> Boolean,
) {
    /** Models that refused the reasoning setting. */
    private val plain = ConcurrentHashMap.newKeySet<String>()

    /**
     * [check] runs right before every request leaves, because getting a token can take a moment and a private
     * window may have closed meanwhile. Text reaches [onText] while the model is still writing.
     * [search] offers OpenAI's web search beside the phone tools.
     */
    suspend fun complete(
        http: OkHttpClient, payload: JSONObject, model: String, check: () -> Unit = {}, onText: (String) -> Unit = {},
        search: Boolean = false,
    ): JSONObject {
        var stale: String? = null
        val tools = ResponsesApi.declared(payload).isNotEmpty()
        val wanted = search && tools && model !in searchless
        var searching = wanted
        while (true) {
            val token = try { tokens.access(stale) } catch (e: PlanFailed) { throw failed(e.problem, e.detail) }
            val reasoning = ResponsesApi.reasons(model) && model !in plain
            val request = Request.Builder().url(OpenAiAuth.RESPONSES).header("Authorization", "Bearer $token")
                .post(ResponsesApi.encode(payload, model, vision, reasoning, searching).toString().toRequestBody(JSON)).build()
            check()
            try {
                return responsesStream(http, request, tools, onText, searching).also {
                    // Only a success without the tool proves that the tool was the problem.
                    if (wanted && !searching) searchless += model
                    tokens.report(null)
                }
            } catch (_: ProviderOffline) {
                throw failed(PlanProblem.Offline)
            } catch (e: ResponsesError) {
                // Every repeat changes the request, and every one follows a refusal before any output, so no command runs twice.
                if (e.status == 401 && stale == null) stale = token
                else if (e.status == 400 && reasoning && e.param.startsWith("reasoning")) plain += model
                else if (searching && WebSearch.refused(e)) searching = false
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

        /** The next account may have other rights. */
        fun signedOut() = noSearch.clear()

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
