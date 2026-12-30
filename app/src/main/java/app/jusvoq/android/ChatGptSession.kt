package app.jusvoq.android

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/** The provider name in settings and profiles for a ChatGPT plan. */
internal const val CHATGPT = "chatgpt"

/**
 * OpenAI's "Sign in with ChatGPT" for open-source apps: developers.openai.com/siwc/token-sharing-open-source/sign-in.
 * Fixed addresses, matching auth.openai.com/.well-known/openid-configuration. Tokens go nowhere else.
 */
internal object OpenAiAuth {
    const val ISSUER = "https://auth.openai.com"
    const val AUTHORIZE = "$ISSUER/api/accounts/authorize"
    const val TOKEN = "$ISSUER/api/accounts/oauth/token"
    const val REVOKE = "$ISSUER/api/accounts/oauth/revoke"
    const val JWKS = "$ISSUER/.well-known/jwks.json"
    const val RESOURCE = "https://api.openai.com/v1"
    const val RESPONSES = "$RESOURCE/responses"
    const val MODELS = "$RESOURCE/models"

    /** The public entry point for a first registration. OpenAI answers with a client ID that belongs to this user. */
    const val NEW_CLIENT = "dynamic_agent_client"
    const val APP_NAME = "Jusvoq"
    const val PLAN_SCOPE = "chatgpt.tokens.use.direct"
    const val SCOPES = "openid profile email offline_access resource.invoke $PLAN_SCOPE"

    fun random(): String = ByteArray(32).let {
        SecureRandom().nextBytes(it)
        Base64.getUrlEncoder().withoutPadding().encodeToString(it)
    }

    fun challenge(verifier: String): String = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
}

/** Everything that can go wrong, in words a user can act on. */
internal enum class PlanProblem(en: String, ar: String) {
    Declined("ChatGPT plan use wasn't allowed, so Jusvoq can't use it. Try again and allow it, or use an API key.",
        "ما تم السماح باستخدام اشتراك ChatGPT، فما يقدر Jusvoq يستخدمه. جرّب مرة ثانية واسمح به، أو استخدم مفتاح API."),
    TimedOut("Sign-in took too long. Try again.", "انتهى وقت تسجيل الدخول. حاول مرة أخرى."),
    NoBrowser("No browser could open the sign-in page. Install or enable a browser.", "ما فيه متصفح يفتح صفحة الدخول. ثبّت متصفحًا أو فعّله."),
    Unverified("Sign-in couldn't be verified. Try again.", "تعذّر التحقق من تسجيل الدخول. حاول مرة أخرى."),
    OtherAccount("You signed in with a different ChatGPT account. Use the same one, or sign out and choose another account.",
        "سجّلت الدخول بحساب ChatGPT مختلف. استخدم الحساب نفسه، أو سجّل الخروج واختر حسابًا آخر."),
    NotSaved("Could not save the sign-in securely. Try again.", "تعذّر حفظ تسجيل الدخول بأمان. حاول مجددًا."),
    SignInAgain("Your ChatGPT sign-in ended. Sign in again in Jusvoq.", "انتهى تسجيل دخولك إلى ChatGPT. سجّل الدخول مرة أخرى من Jusvoq."),
    NotRevoked("Signed out on this phone, but OpenAI didn't confirm it. To be sure, disconnect Jusvoq in ChatGPT settings.",
        "تم تسجيل الخروج من هذا الجوال، لكن OpenAI ما أكّدت ذلك. للتأكد، افصل Jusvoq من إعدادات ChatGPT."),
    Offline("Couldn't reach OpenAI. Check your internet connection and try again.", "تعذّر الوصول إلى OpenAI. تأكد من الإنترنت وحاول مرة أخرى."),
    Busy("ChatGPT is not available right now. Try again in a few minutes.", "خدمة ChatGPT غير متاحة الآن. حاول بعد دقائق."),
    UsageLimit("Usage limit reached. Review your plan or this app's limit in ChatGPT settings.",
        "وصلت إلى حد الاستخدام. راجع حد اشتراكك أو حد هذا التطبيق في إعدادات ChatGPT."),
    NotEligible("This ChatGPT account or workspace can't use its plan in other apps. Use another account or an API key.",
        "حساب ChatGPT هذا أو مساحة عمله ما يسمح باستخدام الاشتراك في تطبيقات أخرى. استخدم حسابًا آخر أو مفتاح API."),
    NotPermitted("OpenAI didn't allow this request. Plan use may not be available in your region or workspace.",
        "ما سمحت OpenAI بهذا الطلب. قد لا يتوفر استخدام الاشتراك في منطقتك أو مساحة عملك."),
    Model("Your ChatGPT plan can't use this model. Choose another one in Settings.", "اشتراكك في ChatGPT ما يدعم هذا النموذج. اختر نموذجًا آخر من الإعدادات."),
    Rejected("ChatGPT couldn't handle this request. Try again or choose another model in Settings.",
        "تعذّر على ChatGPT تنفيذ هذا الطلب. حاول مرة أخرى أو اختر نموذجًا آخر من الإعدادات.");

    val said = Said(en, ar)

    /** Problems the user solves on the ChatGPT usage and app page. */
    val usage get() = this == UsageLimit || this == NotRevoked
}

/** [detail] is a status, a machine code or a request ID. It never holds a token, a URL or the server's own words. */
internal class PlanFailed(val problem: PlanProblem, val detail: String = "", english: Boolean = true) :
    ActionFailed(if (english) problem.said.en else problem.said.ar)

internal enum class PlanStatus { SignedOut, Waiting, Finishing, Ready, NotAllowed, SigningOut }

internal data class PlanState(
    val status: PlanStatus,
    val email: String = "",
    /** This phone already registered with an account, so signing in again reuses it. */
    val known: Boolean = false,
    val problem: PlanProblem? = null,
    val detail: String = "",
) {
    val working get() = status == PlanStatus.Waiting || status == PlanStatus.Finishing || status == PlanStatus.SigningOut
}

/** Where the sign-in lives on the phone. [record] is encrypted and replaced as one value. */
internal interface PlanVault {
    /** Setting it throws when the value did not reach the disk. */
    var record: String?
    var models: String?
    val hostId: String
}

internal interface PlanBrowser {
    /** Shown in the browser after the redirect. */
    val page: String
    /** False when no browser can open it. The address is private to this sign-in and must not be logged. */
    suspend fun open(url: String): Boolean
}

/** Gives requests a valid token. [stale] is a token the server just refused. */
internal interface PlanTokens {
    suspend fun access(stale: String? = null): String
    fun report(problem: PlanProblem?, detail: String = "")
}

/** One ChatGPT account: signing in, keeping its token fresh, its models and signing out. */
internal class ChatGptSession(
    private val vault: PlanVault,
    client: OkHttpClient,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val signInLimit: Long = 10 * 60_000L,
    private val backoff: Long = 1_000L,
) : PlanTokens {
    /** Deliberately not a data class: its generated toString would print the tokens. */
    private class Account(
        val clientId: String, val subject: String, val email: String, val allowed: Boolean,
        val access: String = "", val refresh: String = "", val savedAt: Long = 0, val expiresAt: Long = 0,
    ) {
        val signedIn get() = refresh.isNotEmpty()

        fun json() = JSONObject().put("client_id", clientId).put("sub", subject).put("email", email).put("allowed", allowed)
            .put("access_token", access).put("refresh_token", refresh).put("saved_at", savedAt).put("expires_at", expiresAt).toString()

        /** Keeps which registration belongs to whom, as OpenAI asks, and nothing that can be used. */
        fun signedOut() = Account(clientId, subject, email, allowed)

        companion object {
            fun from(text: String) = JSONObject(text).run {
                Account(getString("client_id"), getString("sub"), getString("email"), getBoolean("allowed"),
                    getString("access_token"), getString("refresh_token"), getLong("saved_at"), getLong("expires_at"))
            }
        }
    }

    private class Reply(val status: Int, val body: String, val requestId: String) {
        val ok get() = status == 200
        val json: JSONObject? by lazy { runCatching { modelObject(body) }.getOrNull() }
        /** The OAuth form is {"error": "code"}; OpenAI also uses {"error": {"code": "..."}}. */
        val code get() = ((json?.opt("error") as? String) ?: (json?.optJSONObject("error")?.opt("code") as? String)
            ?: (json?.opt("code") as? String)).orEmpty()
        val detail get() = ResponsesError(status, code, "", requestId).detail
    }

    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).cache(null).callTimeout(20, TimeUnit.SECONDS).build()

    /** One holder at a time: a refresh token works once, so two refreshes would end the session. */
    private val lock = Mutex()
    @Volatile private var account: Account? = runCatching { vault.record?.let(Account::from) }.getOrNull()
    private var job: Job? = null

    private val _state = MutableStateFlow(settled())
    val state: StateFlow<PlanState> = _state
    private val _models = MutableStateFlow(cachedModels())
    /** What this account may use, in OpenAI's order. */
    val models: StateFlow<List<ModelChoice>> = _models

    private fun settled(problem: PlanProblem? = null, detail: String = ""): PlanState {
        val a = account
        val status = when {
            a == null || !a.signedIn -> PlanStatus.SignedOut
            a.allowed -> PlanStatus.Ready
            else -> PlanStatus.NotAllowed
        }
        return PlanState(status, a?.email.orEmpty(), a != null, problem, detail)
    }

    private fun store(next: Account?) {
        account = next
        try { vault.record = next?.json() } catch (_: Exception) { throw PlanFailed(PlanProblem.NotSaved) }
    }

    // ---- signing in ----

    /** Starts one attempt. [another] registers a different account and is only for a signed-out phone. */
    @Synchronized
    fun signIn(another: Boolean, browser: PlanBrowser): Boolean {
        // The state, not the job: a step sets its final state just before its job ends.
        if (_state.value.working) return false
        val known = account.takeUnless { another && account?.signedIn != true }
        _state.value = settled().copy(status = PlanStatus.Waiting)
        val attempt = scope.launch(start = CoroutineStart.LAZY) {
            val failure = try {
                connect(known, browser)
                null
            } catch (e: PlanFailed) {
                e
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                PlanFailed(PlanProblem.Unverified)
            }
            if (failure == null) runCatching { loadModels() }
            _state.value = settled(failure?.problem, failure?.detail.orEmpty())
        }
        job = attempt
        // A cancelled attempt may never have run at all, and a newer one may already be waiting.
        attempt.invokeOnCompletion { if (it is CancellationException) restore(attempt) }
        attempt.start()
        return true
    }

    @Synchronized
    private fun restore(attempt: Job) {
        if (job === attempt) _state.value = settled()
    }

    /** Only while the browser is open. After that the answer is already on its way. */
    @Synchronized
    fun cancel() {
        if (_state.value.status == PlanStatus.Waiting) job?.cancel()
    }

    private suspend fun connect(known: Account?, browser: PlanBrowser) {
        val state = OpenAiAuth.random()
        val nonce = OpenAiAuth.random()
        val verifier = OpenAiAuth.random()
        val listener = try { CallbackListener(state, browser.page) } catch (_: IOException) { throw PlanFailed(PlanProblem.Unverified) }
        val answer = listener.use {
            if (!browser.open(authorizeUrl(known, state, nonce, verifier, it.redirect))) throw PlanFailed(PlanProblem.NoBrowser)
            withTimeoutOrNull(signInLimit) { it.await() } ?: throw PlanFailed(PlanProblem.TimedOut)
        }
        val problem = answer["error"]
        when {
            // Says which server answered, when it says anything.
            answer["iss"].let { it != null && it != OpenAiAuth.ISSUER } -> throw PlanFailed(PlanProblem.Unverified)
            problem == "access_denied" -> throw PlanFailed(PlanProblem.Declined)
            problem != null -> throw PlanFailed(PlanProblem.Unverified, ResponsesError(0, problem, "", "").detail)
        }
        val code = answer["code"]
        val issued = answer["client_id"]
        val clientId = known?.clientId ?: issued.orEmpty()
        if (code.isNullOrBlank() || !CLIENT_ID.matches(clientId) || clientId == OpenAiAuth.NEW_CLIENT ||
            (issued != null && issued != clientId)) throw PlanFailed(PlanProblem.Unverified)
        _state.update { it.copy(status = PlanStatus.Finishing) }

        // Before the code is spent, so a dropped connection here costs nothing.
        val keys = send(Request.Builder().url(OpenAiAuth.JWKS).build())
        if (!keys.ok) throw PlanFailed(PlanProblem.Busy, keys.detail)
        val sentAt = now()
        val reply = send(form(OpenAiAuth.TOKEN, "grant_type" to "authorization_code", "client_id" to clientId, "code" to code,
            "code_verifier" to verifier, "redirect_uri" to listener.redirect, "resource" to OpenAiAuth.RESOURCE))
        if (!reply.ok) throw PlanFailed(if (reply.status in 500..599) PlanProblem.Busy else PlanProblem.Unverified, reply.detail)
        val tokens = tokens(reply) ?: throw PlanFailed(PlanProblem.Unverified)
        val identity = IdToken.verify(tokens.optString("id_token"), keys.body, clientId, nonce, now() / 1000)
        val refusal = when {
            identity == null -> PlanProblem.Unverified
            known != null && known.subject != identity.subject -> PlanProblem.OtherAccount
            else -> null
        }
        if (identity == null || refusal != null) {
            // Tokens we refuse to keep must not stay valid somewhere.
            revoke(clientId, tokens.getString("refresh_token"))
            throw PlanFailed(refusal ?: PlanProblem.Unverified)
        }
        val next = Account(clientId, identity.subject, identity.email.ifEmpty { known?.email.orEmpty() },
            allowed(tokens.optString("scope")), tokens.getString("access_token"), tokens.getString("refresh_token"),
            sentAt, sentAt + tokens.getLong("expires_in") * 1000)
        lock.withLock {
            val before = account
            try {
                store(next)
            } catch (e: PlanFailed) {
                account = before
                revoke(clientId, next.refresh)
                throw e
            }
            if (before?.clientId != clientId) setModels(null)
        }
        if (!next.allowed) throw PlanFailed(PlanProblem.Declined)
    }

    private fun authorizeUrl(known: Account?, state: String, nonce: String, verifier: String, redirect: String): String =
        OpenAiAuth.AUTHORIZE.toHttpUrl().newBuilder().apply {
            addQueryParameter("client_id", known?.clientId ?: OpenAiAuth.NEW_CLIENT)
            if (known == null) addQueryParameter("agent_name_hint", OpenAiAuth.APP_NAME)
            // The email picks the account. The optional id_token_hint is left out: it would put a token in browser history.
            else if (known.email.isNotEmpty()) addQueryParameter("login_hint", known.email)
            // Ask again only after the user turned plan use down.
            if (known?.allowed == false) addQueryParameter("prompt", "consent")
            addQueryParameter("ext_agent_host_id", vault.hostId)
            addQueryParameter("response_type", "code")
            addQueryParameter("redirect_uri", redirect)
            addQueryParameter("scope", OpenAiAuth.SCOPES)
            addQueryParameter("resource", OpenAiAuth.RESOURCE)
            addQueryParameter("state", state)
            addQueryParameter("nonce", nonce)
            addQueryParameter("code_challenge_method", "S256")
            addQueryParameter("code_challenge", OpenAiAuth.challenge(verifier))
        }.build().toString()

    private fun allowed(scope: String) = OpenAiAuth.PLAN_SCOPE in scope.split(' ')

    /** A complete token reply, or null. Half a reply is never used. */
    private fun tokens(reply: Reply): JSONObject? = reply.json?.takeIf {
        fun text(key: String) = (it.opt(key) as? String)?.let { v -> v.isNotEmpty() && v.all { c -> c.code in 33..126 } } == true
        text("access_token") && text("refresh_token") && "bearer".equals(it.opt("token_type") as? String, ignoreCase = true) &&
            (it.opt("expires_in") as? Int ?: 0) in 1..MAX_LIFETIME_SECONDS
    }

    // ---- using the plan ----

    /**
     * Runs in this session's own scope. If the user stops a task in the middle of a refresh, the new refresh token
     * must still be saved, because the old one no longer works.
     */
    override suspend fun access(stale: String?): String = scope.async { lock.withLock { current(stale) } }.await()

    private suspend fun current(stale: String?): String {
        val a = account
        if (a == null || !a.signedIn) throw PlanFailed(PlanProblem.SignInAgain)
        if (!a.allowed) throw PlanFailed(PlanProblem.Declined)
        val time = now()
        // A clock that moved back would make an old token look fresh.
        val valid = a.access != stale && time >= a.savedAt - MARGIN && time < a.expiresAt
        if (valid && time < a.expiresAt - MARGIN) return a.access
        return try {
            refresh(a)
        } catch (e: PlanFailed) {
            // Early renewal can wait for a better moment.
            if (valid && (e.problem == PlanProblem.Offline || e.problem == PlanProblem.Busy)) a.access else throw e
        }
    }

    private suspend fun refresh(a: Account): String {
        val sentAt = now()
        val reply = send(form(OpenAiAuth.TOKEN, "grant_type" to "refresh_token", "client_id" to a.clientId,
            "refresh_token" to a.refresh, "resource" to OpenAiAuth.RESOURCE))
        if (reply.status in 400..499 && reply.code in ENDED) {
            // OpenAI confirmed the session is over. A registration it no longer knows is dropped as well.
            runCatching { store(if (reply.code == "invalid_client") null else a.signedOut()) }
            _state.value = settled(PlanProblem.SignInAgain, reply.detail)
            throw PlanFailed(PlanProblem.SignInAgain, reply.detail)
        }
        // Anything else may pass. The saved sign-in stays.
        if (!reply.ok) throw PlanFailed(PlanProblem.Busy, reply.detail)
        val tokens = tokens(reply) ?: throw PlanFailed(PlanProblem.Busy)
        val scope = tokens.opt("scope") as? String
        val next = Account(a.clientId, a.subject, a.email, scope?.let(::allowed) ?: a.allowed, tokens.getString("access_token"),
            tokens.getString("refresh_token"), sentAt, sentAt + tokens.getLong("expires_in") * 1000)
        // If the disk write fails the new tokens still work until the app closes, so this request goes on.
        runCatching { store(next) }
        if (!next.allowed) {
            _state.value = settled(PlanProblem.Declined)
            throw PlanFailed(PlanProblem.Declined)
        }
        return next.access
    }

    /** What the last request met, shown until one succeeds. */
    override fun report(problem: PlanProblem?, detail: String) = _state.update {
        if (it.status == PlanStatus.Ready) it.copy(problem = problem, detail = detail) else it
    }

    // ---- models ----

    /** Asks OpenAI for this account's models. The saved list stays when that fails. */
    suspend fun loadModels() {
        var token = access()
        var reply = send(models(token))
        if (reply.status == 401) {
            token = access(token)
            reply = send(models(token))
        }
        if (!reply.ok) throw PlanFailed(if (reply.status == 403) PlanProblem.NotPermitted else PlanProblem.Busy, reply.detail)
        val listed = reply.json?.optJSONArray("models") ?: throw PlanFailed(PlanProblem.Busy)
        val found = (0 until listed.length()).mapNotNull(listed::optJSONObject).filter { it.opt("visibility") == "list" }
            .mapNotNull { choice(it.opt("slug") as? String, it.opt("display_name") as? String) }.distinctBy { it.id }.take(100)
        if (found.isNotEmpty()) setModels(found)
    }

    private fun models(token: String) =
        Request.Builder().url(OpenAiAuth.MODELS).header("Authorization", "Bearer $token").build()

    private fun choice(id: String?, name: String?): ModelChoice? =
        if (id == null || id.length !in 1..100 || id.any { it.code !in 33..126 }) null
        else ModelChoice(id, name?.trim()?.take(60)?.ifEmpty { null } ?: id)

    private fun setModels(list: List<ModelChoice>?) {
        vault.models = list?.let { all -> JSONArray(all.map { JSONObject().put("id", it.id).put("name", it.label) }).toString() }
        _models.value = list.orEmpty()
    }

    private fun cachedModels(): List<ModelChoice> = runCatching {
        val list = JSONArray(vault.models ?: "[]")
        (0 until list.length()).mapNotNull { i -> list.getJSONObject(i).let { choice(it.getString("id"), it.getString("name")) } }
    }.getOrDefault(emptyList())

    // ---- signing out ----

    @Synchronized
    fun signOut() {
        if (_state.value.working) return
        _state.value = settled().copy(status = PlanStatus.SigningOut)
        job = scope.launch {
            // Waits for a refresh in progress, so the token revoked here is the latest one.
            val problem = lock.withLock {
                // Before the network is asked, which can take a while.
                PlanSocket.signedOut()
                val a = account
                val confirmed = a == null || !a.signedIn || revoke(a.clientId, a.refresh)
                val saved = runCatching { store(a?.signedOut()) }.isSuccess
                runCatching { setModels(null) }
                ChatGptPlan.signedOut()
                if (!saved) PlanProblem.NotSaved else if (!confirmed) PlanProblem.NotRevoked else null
            }
            _state.value = settled(problem)
        }
    }

    /** True only when OpenAI confirmed it. */
    private suspend fun revoke(clientId: String, token: String): Boolean {
        for (attempt in 0..2) {
            if (attempt > 0) delay(backoff * attempt)
            val status = try {
                send(form(OpenAiAuth.REVOKE, "token" to token, "token_type_hint" to "refresh_token", "client_id" to clientId)).status
            } catch (_: PlanFailed) {
                continue
            }
            if (status == 200) return true
            if (status < 500) return false
        }
        return false
    }

    // ---- wire ----

    private fun form(url: String, vararg fields: Pair<String, String>) = Request.Builder().url(url)
        .post(FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }.build()).build()

    private suspend fun send(request: Request): Reply = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            // The exception text can hold an address, so only the fact is kept.
            override fun onFailure(call: Call, e: IOException) =
                continuation.resumeWith(Result.failure(PlanFailed(PlanProblem.Offline)))

            override fun onResponse(call: Call, response: Response) = continuation.resumeWith(try {
                response.use {
                    val source = it.body.source()
                    if (source.request(MAX_BODY + 1)) Result.failure(PlanFailed(PlanProblem.Busy))
                    else Result.success(Reply(it.code, source.readUtf8(), it.header("x-request-id").orEmpty()))
                }
            } catch (_: IOException) {
                Result.failure(PlanFailed(PlanProblem.Offline))
            })
        })
    }

    private companion object {
        const val MARGIN = 5 * 60_000L
        const val MAX_LIFETIME_SECONDS = 24 * 60 * 60
        const val MAX_BODY = 4_000_000L
        val CLIENT_ID = Regex("[A-Za-z0-9_-]{1,200}")

        /** Refresh answers that no retry can change. */
        val ENDED = setOf("invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_expired",
            "refresh_token_invalidated", "refresh_token_reused", "invalid_client")
    }
}
