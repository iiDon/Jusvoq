package app.jusvoq.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong

/** The whole sign-in against a local server. Nothing here proves how OpenAI's real servers behave. */
class ChatGptSessionTest {
    private val openAi = FakeOpenAi()
    @After fun close() = openAi.close()

    private class Vault : PlanVault {
        val writes = CopyOnWriteArrayList<String?>()
        @Volatile var full = false
        override var record: String? = null
            set(v) {
                check(!full) { "disk full" }
                writes += v
                field = v
            }
        override var models: String? = null
        override val hostId = "urn:uuid:00000000-0000-4000-8000-000000000000"
    }

    private val vault = Vault()
    private val clock = AtomicLong(System.currentTimeMillis())
    private fun session(limit: Long = 20_000) = ChatGptSession(vault, openAi.client,
        CoroutineScope(SupervisorJob() + Dispatchers.IO), clock::get, limit, backoff = 1)

    /** Plays the user and the browser: [act] receives the sign-in address and calls back like OpenAI would. */
    private class Browser(val act: (HttpUrl) -> Unit) : PlanBrowser {
        override val page = returnPage("app.fixture", true)
        lateinit var url: HttpUrl
        override suspend fun open(url: String): Boolean {
            this.url = url.toHttpUrl()
            Thread { runCatching { act(this.url) } }.start()
            return true
        }
    }

    private fun HttpUrl.q(name: String) = queryParameter(name)
    private fun get(url: String): Pair<Int, String> = (URI(url).toURL().openConnection() as HttpURLConnection).run {
        responseCode to (if (responseCode == 200) inputStream else errorStream)?.readBytes()?.decodeToString().orEmpty()
    }
    private fun back(url: HttpUrl, query: String) = get("${url.q("redirect_uri")}?state=${url.q("state")}&$query")
    private fun approve(client: String = "oaiapp_1") = Browser { back(it, "code=CODE&client_id=$client") }

    private fun grant(subject: String = "user-1", scope: String = OpenAiAuth.SCOPES, change: (JSONObject) -> Unit = {}, browser: () -> Browser) {
        openAi.token = { form ->
            FakeOpenAi.tokens(1, FakeOpenAi.jwt(FakeOpenAi.claims(form.getValue("client_id"), browser().url.q("nonce")!!, subject).also(change)), scope)
        }
    }

    private fun ChatGptSession.run(browser: Browser, another: Boolean = false): PlanState = runBlocking {
        assertTrue(signIn(another, browser))
        withTimeout(20_000) { state.first { !it.working } }
    }

    private fun signedIn(): ChatGptSession {
        val browser = approve()
        grant { browser }
        val session = session()
        assertEquals(PlanStatus.Ready, session.run(browser).status)
        return session
    }

    @Test fun firstSignInFollowsTheDocumentedFlowAndListsTheAccountsModels() {
        openAi.models = { FakeOpenAi.Answer(200, """{"models":[{"slug":"b","display_name":"Model B","visibility":"list"},
            {"slug":"hidden","display_name":"H","visibility":"hide"},{"slug":"a","display_name":"Model A","visibility":"list"}]}""") }
        val browser = approve()
        grant { browser }
        val session = session()
        val state = session.run(browser)
        assertEquals(PlanState(PlanStatus.Ready, "person@example.com", known = true), state)

        val url = browser.url
        assertEquals(OpenAiAuth.AUTHORIZE, url.toString().substringBefore('?'))
        assertEquals("dynamic_agent_client", url.q("client_id"))
        assertEquals("Jusvoq", url.q("agent_name_hint"))
        assertEquals(vault.hostId, url.q("ext_agent_host_id"))
        assertEquals("code", url.q("response_type"))
        assertEquals("https://api.openai.com/v1", url.q("resource"))
        assertEquals("S256", url.q("code_challenge_method"))
        assertTrue(OpenAiAuth.PLAN_SCOPE in url.q("scope")!!.split(' '))
        assertTrue(Regex("http://127\\.0\\.0\\.1:\\d+/auth/callback").matches(url.q("redirect_uri")!!))
        assertNull(url.q("id_token_hint"))
        assertNull(url.q("prompt"))

        val exchange = openAi.to(OpenAiAuth.TOKEN).single().form
        assertEquals(setOf("grant_type", "client_id", "code", "code_verifier", "redirect_uri", "resource"), exchange.keys)
        assertEquals("oaiapp_1", exchange["client_id"])
        assertEquals(url.q("redirect_uri"), exchange["redirect_uri"])
        assertEquals(url.q("code_challenge"), OpenAiAuth.challenge(exchange.getValue("code_verifier")))

        assertEquals(listOf(ModelChoice("b", "Model B"), ModelChoice("a", "Model A")), session.models.value)
        assertEquals("Bearer SECRET_ACCESS_1", openAi.to(OpenAiAuth.MODELS).single().authorization)
        // Both tokens in one write. The ID token is not kept.
        assertTrue("SECRET_ACCESS_1" in vault.writes.single()!! && "SECRET_REFRESH_1" in vault.writes.single()!!)
        assertFalse("id_token" in vault.writes.single()!!)
        assertFalse("SECRET" in state.toString() || "SECRET" in session.toString())
        // A restart finds the same account and models.
        val restarted = session()
        assertEquals(PlanStatus.Ready, restarted.state.value.status)
        assertEquals(session.models.value, restarted.models.value)
    }

    @Test fun onlyTheExactRedirectWithTheSecretStateIsAccepted() {
        val turnedAway = CopyOnWriteArrayList<Int>()
        var page = ""
        val browser = Browser { url ->
            val redirect = url.q("redirect_uri")!!
            val state = url.q("state")
            Socket("127.0.0.1", redirect.toHttpUrl().port) // a browser's idle spare connection
            for (bad in listOf("$redirect?code=X&state=wrong", "$redirect?code=X", "$redirect/?code=X&state=$state",
                "${redirect.replace("/auth/callback", "/callback")}?code=X&state=$state", "$redirect?error=access_denied&state=no",
                "$redirect?code=X&code=Y&state=$state",
                redirect.replace("/auth/callback", "/favicon.ico"))) turnedAway += get(bad).first
            turnedAway += get("${redirect.replace("127.0.0.1", "localhost")}?code=X&state=$state").first
            page = back(url, "code=CODE&client_id=oaiapp_1").second
        }
        grant { browser }
        assertEquals(PlanStatus.Ready, session().run(browser).status)
        assertEquals(List(8) { 404 }, turnedAway.toList())
        assertNull(CallbackListener.query("code=%zz&state=x"))
        assertEquals("CODE", openAi.to(OpenAiAuth.TOKEN).single().form["code"])
        assertTrue("app.fixture://signed-in" in page)
        assertFalse("CODE" in page || "successful" in page)
        assertThrows(java.io.IOException::class.java) { get(browser.url.q("redirect_uri")!!) }
    }

    @Test fun decliningCancellingAndWaitingTooLongCloseTheListenerAndKeepNothing() {
        val declined = Browser { back(it, "error=access_denied") }
        assertEquals(PlanProblem.Declined, session().run(declined).problem)

        val slow = Browser { }
        assertEquals(PlanProblem.TimedOut, session(limit = 150).run(slow).problem)

        val opened = CompletableDeferred<Unit>()
        val waiting = Browser { opened.complete(Unit) }
        val session = session()
        runBlocking {
            session.signIn(false, waiting)
            assertFalse("One attempt at a time", session.signIn(false, waiting))
            withTimeout(5_000) { opened.await() }
            session.cancel()
            assertEquals(PlanState(PlanStatus.SignedOut), withTimeout(5_000) { session.state.first { !it.working } })
        }
        // Cancelled before it could start.
        session.signIn(false, waiting)
        session.cancel()
        assertEquals(PlanState(PlanStatus.SignedOut), runBlocking { withTimeout(5_000) { session.state.first { !it.working } } })

        for (browser in listOf(declined, slow, waiting)) {
            assertThrows(java.io.IOException::class.java) { get(browser.url.q("redirect_uri")!!) }
        }
        assertTrue(openAi.seen.isEmpty())
        assertTrue(vault.writes.isEmpty())
    }

    @Test fun incompleteOrMixedUpRedirectsNeverReachTheTokenEndpoint() {
        for (query in listOf("code=CODE", "client_id=oaiapp_1", "code=CODE&client_id=dynamic_agent_client", "code=CODE&client_id=a%20b",
            "code=CODE&client_id=oaiapp_1&iss=https://evil.example", "error=server_error")) {
            assertEquals(query, PlanProblem.Unverified, session().run(Browser { back(it, query) }).problem)
        }
        assertTrue(openAi.seen.isEmpty())
    }

    @Test fun idTokenMustPassEveryCheck() {
        val now = 1_800_000_000L
        val keys = FakeOpenAi.keys(FakeOpenAi.KEY_ID, FakeOpenAi.signing.first)
        fun claims(change: JSONObject.() -> Unit = {}) = FakeOpenAi.claims("client", "nonce", now = now).apply(change)
        fun verify(token: String, jwks: String = keys) = IdToken.verify(token, jwks, "client", "nonce", now)

        assertEquals("user-1", verify(FakeOpenAi.jwt(claims()))!!.subject)
        assertNotNull(verify(FakeOpenAi.jwt(claims { put("aud", org.json.JSONArray(listOf("client", "x"))); put("azp", "client") })))
        val bad = mapOf(
            "issuer" to claims { put("iss", "https://auth.openai.com/") }, "audience" to claims { put("aud", "other") },
            "audiences" to claims { put("aud", org.json.JSONArray(listOf("client", "x"))) }, "party" to claims { put("azp", "x") },
            "expired" to claims { put("exp", now - 31) }, "no expiry" to claims { remove("exp") }, "text expiry" to claims { put("exp", "9999999999") },
            "nonce" to claims { put("nonce", "other") }, "no nonce" to claims { remove("nonce") }, "no subject" to claims { remove("sub") },
        )
        for ((name, value) in bad) assertNull(name, verify(FakeOpenAi.jwt(value)))

        val good = FakeOpenAi.jwt(claims())
        val (head, _, signature) = good.split('.')
        val changed = FakeOpenAi.b64(claims { put("sub", "attacker") }.toString().toByteArray())
        assertNull("changed claims", verify("$head.$changed.$signature"))
        val stranger = FakeOpenAi.pair()
        assertNull("other key", verify(FakeOpenAi.jwt(claims(), stranger.second)))
        assertNull("unknown key id", verify(good, FakeOpenAi.keys("other", FakeOpenAi.signing.first)))
        for (header in listOf("""{"alg":"none","kid":"fixture-key"}""", """{"alg":"HS256","kid":"fixture-key"}""", """{"alg":"RS256"}""",
            """{"alg":"RS256","kid":"fixture-key","crit":["b64"]}""")) assertNull(header, verify(FakeOpenAi.jwt(claims(), header = header)))
        val weak = FakeOpenAi.pair(1024)
        assertNull("short key", verify(FakeOpenAi.jwt(claims(), weak.second), FakeOpenAi.keys(FakeOpenAi.KEY_ID, weak.first)))
        for (junk in listOf("", "a.b", "a.b.c", "$good.x")) assertNull(verify(junk))
        assertNull(verify(good, "not json"))
    }

    @Test fun anUnverifiedSignInIsRevokedAndNeverStored() {
        val browser = approve()
        grant(change = { it.put("nonce", "replayed") }) { browser }
        val state = session().run(browser)
        assertEquals(PlanProblem.Unverified, state.problem)
        assertEquals(PlanStatus.SignedOut, state.status)
        assertEquals("SECRET_REFRESH_1", openAi.to(OpenAiAuth.REVOKE).single().form["token"])
        assertTrue(vault.writes.isEmpty())
    }

    @Test fun signInWithoutPlanPermissionIsKeptButCannotBeUsedUntilAllowed() {
        val first = approve()
        grant(scope = "openid profile email offline_access") { first }
        val session = session()
        val state = session.run(first)
        assertEquals(PlanStatus.NotAllowed, state.status)
        assertEquals(PlanProblem.Declined, state.problem)
        assertEquals(PlanProblem.Declined, assertThrows(PlanFailed::class.java) { runBlocking { session.access() } }.problem)
        assertTrue(openAi.to(OpenAiAuth.MODELS).isEmpty())

        // Asking again keeps the registration, asks for consent and may omit the client ID in the redirect.
        val second = Browser { back(it, "code=CODE") }
        grant { second }
        assertEquals(PlanStatus.Ready, session.run(second).status)
        assertEquals("oaiapp_1", second.url.q("client_id"))
        assertEquals("consent", second.url.q("prompt"))
        assertEquals("person@example.com", second.url.q("login_hint"))
        assertNull(second.url.q("agent_name_hint"))
        assertEquals(first.url.q("ext_agent_host_id"), second.url.q("ext_agent_host_id"))
        assertNotEquals(first.url.q("state"), second.url.q("state"))
        assertNotEquals(first.url.q("nonce"), second.url.q("nonce"))
        assertNotEquals(first.url.q("code_challenge"), second.url.q("code_challenge"))
    }

    @Test fun signingInAgainCannotSwapTheAccountOrItsRegistration() {
        val session = signedIn()
        val saved = vault.record
        val stranger = Browser { back(it, "code=CODE") }
        grant(subject = "user-2") { stranger }
        val state = session.run(stranger)
        assertEquals(PlanProblem.OtherAccount, state.problem)
        assertEquals(PlanStatus.Ready, state.status)
        assertEquals(PlanProblem.Unverified, session.run(approve("oaiapp_2")).problem)
        assertEquals(saved, vault.record)
    }

    @Test fun concurrentRequestsShareOneRefreshAndReplaceBothTokensTogether() = runBlocking {
        val session = signedIn()
        assertEquals("SECRET_ACCESS_1", session.access())
        assertEquals(1, openAi.to(OpenAiAuth.TOKEN).size)
        openAi.token = { FakeOpenAi.tokens(2) }
        clock.addAndGet(56 * 60_000L)
        val writes = vault.writes.size
        assertEquals(setOf("SECRET_ACCESS_2"), List(20) { async(Dispatchers.IO) { session.access() } }.awaitAll().toSet())
        val refresh = openAi.to(OpenAiAuth.TOKEN).drop(1).single().form
        assertEquals(mapOf("grant_type" to "refresh_token", "client_id" to "oaiapp_1", "refresh_token" to "SECRET_REFRESH_1",
            "resource" to "https://api.openai.com/v1"), refresh)
        assertEquals(writes + 1, vault.writes.size)
        assertTrue("SECRET_ACCESS_2" in vault.record!! && "SECRET_REFRESH_2" in vault.record!! && "_1\"" !in vault.record!!.replace("oaiapp_1", ""))
    }

    @Test fun stoppingATaskDuringARefreshStillSavesTheNewToken() = runBlocking {
        val session = signedIn()
        val asked = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        openAi.token = { asked.complete(Unit); release.await(); FakeOpenAi.tokens(2) }
        clock.addAndGet(56 * 60_000L)
        val task = launch(Dispatchers.IO) { session.access() }
        withTimeout(5_000) { asked.await() }
        task.cancelAndJoin()
        release.countDown()
        assertEquals("SECRET_ACCESS_2", withTimeout(5_000) { session.access() })
        assertTrue("SECRET_REFRESH_2" in vault.record!!)
        assertEquals(2, openAi.to(OpenAiAuth.TOKEN).size)
    }

    /** Chat asks once from unfinished words and again with the final ones. */
    @Test fun anEarlyRequestAndTheFinalOneShareARefreshAndStopSeparately() = runBlocking {
        val session = signedIn()
        openAi.token = { Thread.sleep(50); FakeOpenAi.tokens(2) }
        clock.addAndGet(56 * 60_000L)
        val earlyOpen = CompletableDeferred<Unit>()
        val earlyClosed = CompletableDeferred<Unit>()
        val finalOpen = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        openAi.responses = { seen, out ->
            if ("EARLY" in seen.body) {
                FakeOpenAi.sse(out, FakeOpenAi.added(0, "message"))
                earlyOpen.complete(Unit)
                try { while (true) { FakeOpenAi.event(out, FakeOpenAi.delta(0, "x")); Thread.sleep(5) } } catch (_: java.io.IOException) { earlyClosed.complete(Unit) }
            } else {
                val events = FakeOpenAi.stream(FakeOpenAi.message("ok"))
                FakeOpenAi.sse(out, events.first())
                finalOpen.complete(Unit)
                finish.await()
                events.drop(1).forEach { FakeOpenAi.event(out, it) }
            }
        }
        val plan = ChatGptPlan(session, true) { true }
        fun ask(text: String) = async(Dispatchers.IO) {
            val turn = Turn(JSONObject().put("role", "user").put("parts", org.json.JSONArray().put(JSONObject().put("text", text))), null)
            plan.complete(openAi.client, JSONObject(geminiRequest("rules", listOf(turn), Agent.toolCatalog(), null, "gpt-6.1-terra", true, false)), "gpt-6.1-terra")
        }
        val early = ask("EARLY")
        val final = ask("FINAL")
        withTimeout(5_000) { earlyOpen.await(); finalOpen.await(); early.cancelAndJoin(); earlyClosed.await() }
        assertFalse(final.isCompleted)
        finish.countDown()
        assertEquals("ok", withTimeout(5_000) { final.await() }.getJSONArray("parts").getJSONObject(0).getString("text"))
        assertEquals("One sign-in, one refresh", 2, openAi.to(OpenAiAuth.TOKEN).size)
        assertEquals(setOf("Bearer SECRET_ACCESS_2"), openAi.to(OpenAiAuth.RESPONSES).map { it.authorization }.toSet())
        assertNull("A dropped request is not a problem", session.state.value.problem)
    }

    @Test fun signingOutEndsTheOpenConnectionBeforeTheNetworkAnswers() = runBlocking {
        val session = signedIn()
        val socket = PlanSocket(openAi.client, session, CoroutineScope(SupervisorJob() + Dispatchers.IO), SocketRoute(), clock::get)
        socket.open()
        withTimeout(5_000) { while (!socket.isOpen) kotlinx.coroutines.delay(2) }
        assertEquals("Bearer SECRET_ACCESS_1", openAi.upgrades.single().authorization)
        val asked = CountDownLatch(1)
        val answer = CountDownLatch(1)
        openAi.revoke = { asked.countDown(); answer.await(10, java.util.concurrent.TimeUnit.SECONDS); FakeOpenAi.Answer(200, "") }
        session.signOut()
        assertTrue(asked.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertFalse(socket.isOpen)
        withTimeout(5_000) { while (!openAi.peers.single().closed) kotlinx.coroutines.delay(2) }
        answer.countDown()
        withTimeout(5_000) { session.state.first { !it.working } }
        assertEquals("Nothing opens again", 1, openAi.upgrades.size)
        socket.close()
    }

    @Test fun theConnectionIsWarmedAtOpenAiWithoutAToken() {
        assertEquals("https://api.openai.com/", warmUrl(Prefs.defaultEndpoint(CHATGPT)).toString())
        assertEquals("api.openai.com", OpenAiAuth.RESPONSES.toHttpUrl().host)
    }

    @Test fun temporaryRefreshErrorsKeepTheSignInAndFinalOnesAskForANewOne() = runBlocking {
        val session = signedIn()
        val saved = vault.record
        openAi.token = { FakeOpenAi.Answer(503, "") }
        clock.addAndGet(56 * 60_000L)
        assertEquals("Still valid for four minutes", "SECRET_ACCESS_1", session.access())
        clock.addAndGet(10 * 60_000L)
        for (answer in listOf(FakeOpenAi.Answer(503, ""), FakeOpenAi.Answer(400, """{"error":"temporarily_unavailable"}"""), FakeOpenAi.Answer(200, "{}"))) {
            openAi.token = { answer }
            assertEquals(PlanProblem.Busy, assertThrows(PlanFailed::class.java) { runBlocking { session.access() } }.problem)
        }
        assertEquals(saved, vault.record)
        assertEquals(PlanStatus.Ready, session.state.value.status)

        for (code in listOf(""""invalid_grant"""", """{"code":"refresh_token_reused","message":"SECRET"}""")) {
            vault.record = saved
            val again = session()
            openAi.token = { FakeOpenAi.Answer(400, """{"error":$code}""") }
            val error = assertThrows(PlanFailed::class.java) { runBlocking { again.access() } }
            assertEquals(PlanProblem.SignInAgain, error.problem)
            assertFalse("SECRET" in error.toString() + error.detail)
            assertEquals(PlanStatus.SignedOut, again.state.value.status)
            assertFalse("SECRET" in vault.record!!)
            assertTrue("The registration is reused", again.state.value.known && "oaiapp_1" in vault.record!!)
        }
    }

    @Test fun signOutRevokesTheNewestTokenAndSaysWhenThatWasNotConfirmed() = runBlocking {
        for ((status, problem, tries) in listOf(Triple(200, null, 1), Triple(503, PlanProblem.NotRevoked, 3), Triple(400, PlanProblem.NotRevoked, 1))) {
            vault.record = null
            val session = signedIn()
            val before = openAi.to(OpenAiAuth.REVOKE).size
            openAi.revoke = { FakeOpenAi.Answer(status, "") }
            session.signOut()
            val state = withTimeout(10_000) { session.state.first { !it.working } }
            assertEquals(PlanState(PlanStatus.SignedOut, "person@example.com", known = true, problem = problem), state)
            val sent = openAi.to(OpenAiAuth.REVOKE).drop(before)
            assertEquals(tries, sent.size)
            assertEquals(mapOf("token" to "SECRET_REFRESH_1", "token_type_hint" to "refresh_token", "client_id" to "oaiapp_1"), sent.first().form)
            assertFalse("SECRET" in vault.record!!)
            assertTrue(session.models.value.isEmpty())
            assertThrows(PlanFailed::class.java) { runBlocking { session.access() } }
        }
    }

    @Test fun aTapAtTheVeryMomentTheLastStepEndsIsNotLost() {
        val session = signedIn()
        // Unconfined runs the tap inside the state change itself, before the finished step's job has ended.
        val taps = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var again: Boolean? = null
        val browser = approve()
        grant { browser }
        taps.launch {
            session.state.first { it.status == PlanStatus.SignedOut }
            again = session.signIn(false, browser)
        }
        session.signOut()
        runBlocking { withTimeout(10_000) { session.state.first { it.status == PlanStatus.Ready } } }
        assertEquals(true, again)
        session.signOut()
        assertEquals(PlanStatus.SignedOut, runBlocking { withTimeout(10_000) { session.state.first { !it.working } } }.status)
    }

    @Test fun afterSigningOutAnotherAccountGetsItsOwnRegistration() {
        val session = signedIn()
        session.signOut()
        runBlocking { withTimeout(10_000) { session.state.first { !it.working } } }
        val other = approve("oaiapp_2")
        grant(subject = "user-2") { other }
        assertEquals(PlanStatus.Ready, session.run(other, another = true).status)
        assertEquals("dynamic_agent_client", other.url.q("client_id"))
        assertNull(other.url.q("login_hint"))
        assertTrue("oaiapp_2" in vault.record!!)
    }

    @Test fun aSignInThatCannotBeSavedIsNotUsed() {
        vault.full = true
        val browser = approve()
        grant { browser }
        val session = session()
        val state = session.run(browser)
        assertEquals(PlanStatus.SignedOut, state.status)
        assertEquals(PlanProblem.NotSaved, state.problem)
        assertEquals(1, openAi.to(OpenAiAuth.REVOKE).size)
    }

    @Test fun offlineIsReportedAsOfflineBeforeTheCodeIsSpent() {
        val browser = approve()
        openAi.jwks = { throw java.io.IOException("down") }
        assertEquals(PlanProblem.Offline, session().run(browser).problem)
        assertTrue(openAi.to(OpenAiAuth.TOKEN).isEmpty())
    }
}
