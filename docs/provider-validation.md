# Provider validation

Run `./gradlew :app:testDebugUnitTest` from the repository root. ProviderParityTest and ProviderHttpTest use application interceptors that return synthetic responses before DNS. PlannerProviderTest builds requests and converts JSON locally. No account or device is required.

| Route | Offline evidence | Live checks |
| --- | --- | --- |
| Gemini Live | Blocking schema, batch validation, interruption, cancellation, replay, quota messages and request IDs across a replaced socket | Untested |
| Gemini chat | Action schema, image omission, blocked feedback, ambiguous candidates, optional call ID validation, unexpected tool results, thought-tagged calls, trailing data, byte-split bodies, a cut at every byte, 429 and 503 retry after a completed tool and cancellation mid-body | Untested |
| Gemini streaming planner | Byte fragments including Arabic UTF-8, thought filtering, quota fallback, 5xx fallback, cancellation (also while a read is blocked), early EOF, a dropped connection or in-band 429, 500 and 503 after a completed command, empty finish reasons, unexpected tool results, blocked feedback and candidate changes | Untested |
| OpenAI | Action schema, tool round trip, text-only request, endpoint, refusal and choice-index checks, byte-split mixed Arabic and English arguments, a body cut at every byte, no streaming request, 429 and 503 after a completed tool, cancellation mid-body, unoffered tools and unusable arguments | Untested |
| OpenAI GPT-6 models | Responses API on OpenAI's own endpoint only, with the same request and event checks as ChatGPT plan. Saved GPT-4.1 profiles keep Chat Completions | Untested |
| ChatGPT plan | Sign-in, ID token checks, refresh, revocation, model list and streaming Responses against a local server, described [below](#chatgpt-plan) | [One sign-in and one Arabic voice session](https://github.com/iiDon/Jusvoq/issues/13#issuecomment-8175788869) on a Samsung phone, before web search and the new request order. Everything else untested |
| Claude | Action schema, tool round trip, text-only request, endpoint, and the same fragment, cut, quota, cancellation, vision-off and tool-scope fixtures as OpenAI | Untested |
| Kimi | OpenAI-compatible schema, text-only request, endpoint and the OpenAI fragment, cut, quota, cancellation and tool-scope fixtures | Untested |
| Qwen Singapore | OpenAI-compatible schema, text-only request, workspace endpoint and the OpenAI fragment, cut, quota, cancellation and tool-scope fixtures | Untested |
| Custom HTTPS | OpenAI-compatible schema, text-only request, URL and credential header checks and the OpenAI fragment, cut, quota, cancellation and tool-scope fixtures | Untested |

## What the offline tests establish

`LiveEnvelopeTest` verifies that a valid pair of calls retains its order. A malformed sibling or repeated ID invalidates the whole batch. When a frame combines tools with cancellation, interruption, an error or a connection shutdown, the app handles the control signal without starting those tools. Dropped batches receive no tool result. Check the current screen before repeating a stalled request.

Gemini Live and chat accept complete tool arguments only. A call marked `willContinue`, a nonempty `partialArgs` array or a malformed continuation field invalidates the entire batch, even when `args` already contains a usable command. The same checks apply to snake_case fields. Explicit `false` and an empty array are valid. The loopback Live test pairs an incomplete stop request with a screen request and verifies that neither receives a tool result before the next valid screen reply.

`ProviderParityTest` checks a prompt block between two fragments of a command. Neither the pending text nor a fallback request may escape. In a separate quota test, the stream emits a complete scroll command and an unfinished tail before an error. The parser records one scroll and no fallback request. A later failure cannot undo an action already dispatched.

`PlannerProviderTest` covers the shared OpenAI-compatible decoder used for OpenAI, Kimi, Qwen and custom HTTPS. A nonempty refusal invalidates a response even when it contains executable text or a tool call. The decoder accepts an omitted choice index or integer zero. Claude uses a separate content-block format.

OpenAI-compatible endpoints must return `finish_reason: "tool_calls"` for a nonempty tool list. Claude must return `stop_reason: "tool_use"` for tool blocks. A mismatch in either direction rejects the whole response, including any text alongside the calls. This also applies to custom endpoints that return `stop` with a tool call. Gemini has its own completion rules.

The [bilingual evaluation](../tools/evaluation/README.md) measures model decisions separately. Its offline tests check scoring against scripted responses. They do not measure a model's actual success rate. It has a route for Gemini Live and one for the chat models through OpenAI's Responses API. The chat route uses the instructions, tools and request that `EvaluationContractTest` exports from the app, and that test fails when they differ. No live run has been made on either route, because no API key was available.

ProviderHttpTest covers the complete JSON transport for OpenAI, Claude, Kimi, Qwen Singapore and custom HTTPS. Synthetic 429, 503 and 307 responses fail after one attempt without exposing the body. Cancelling during a blocked read cancels the HTTP call and closes the response. A read failure after an otherwise valid tool payload cannot deliver a tool or trigger a retry. These local interceptors do not exercise TLS, server behavior or account limits.

`ProviderRecoveryTest` covers recovery on every route. The OpenAI, Kimi, Qwen, custom HTTPS and Claude adapters buffer one non-streaming response. The test delivers it in pieces of 1 to 7 bytes, with mixed Arabic and English command arguments, and checks that the parsed commands are exact. It also cuts a valid tool response at every byte and checks that no tool is released and no second request is made. A gateway that streams anyway is rejected, including at each event boundary. After a completed tool, a 429 or 503 on the next request surfaces once. The retried request is byte for byte the same and holds the completed call and its result once each, and the tool counter stays at one. Gemini chat does the same through `geminiOnce`. Gemini streaming sends commands once after a fallback on 429, 500, 502, 503 or 504 before output. After a completed command, a dropped connection or an in-band 429, 500 or 503 never starts the fallback. For Gemini Live, a test that mirrors the claim logic in `CallService` shares one request ID set across a replaced socket, so replayed or cancelled IDs do not run again and a frame that also carries an error starts nothing. All five encoders drop images when vision is off without leaving an empty message, and every offered tool converts to a portable schema. Calls outside the offered tools, duplicate IDs and non-object arguments reject the whole response.

A delegated planner that fails after some commands ran (quota, lost connection, turn limit) now reports the last four confirmed steps in the note to the live model, so it does not delegate them again. `plannerStopped` has a unit test. The loop itself is `PlannerLoop`, which `LongTasksTest` runs against a local server. `Brain` only picks the provider for it and has no JVM test, because it needs Android preferences.

The Live emulator fixture sends a settings request, cancels another ID, resumes the socket and reuses both IDs. The client must reject both and accept a fresh screen request. Each call remembers up to 4,096 request IDs, with 64 additional slots reserved for cancellation and hang-up IDs. Missing, oversized (over 256 characters), duplicate and over-limit IDs cannot trigger a model hang-up. Manual stop remains immediate. The fixture checks reconnect, replay, cancellation and a spoken correction during a delayed hang-up. This protects against delivery of the same ID twice. A new ID for the same user intent still requires a fresh screen check by the model.

`ProviderRecoveryTest` adds offline fixtures for every route: bodies split into tiny pieces, cut tool responses, 429 and 503 after a completed tool, and cancellation mid-body. A cut tool call releases no tool and starts no second request. `ChatRetryTest` runs the real chat loop and refuses a tool call whose ID, name and arguments match one already completed in the same user request. A gateway that reuses an ID for a genuinely new identical step gets an "already done" reply.

## ChatGPT plan

The `chatgpt` provider follows OpenAI's [open-source sign-in](https://developers.openai.com/siwc/token-sharing-open-source/sign-in), [inference](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference) and [preview limitation](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations) pages. Function tools are grouped in one `namespace` tool, as [Defining namespaces](https://developers.openai.com/api/docs/guides/function-calling#defining-namespaces) describes. There is no fallback to an API key or another provider.

`ChatGptSessionTest` signs in through a real loopback listener and a local copy of the token, key, model and revocation endpoints. It covers:

- the authorization parameters, PKCE, a fresh state and nonce for each attempt, and reuse of the issued client ID and host ID
- requests to the listener with a wrong path, host, state or repeated parameter, which are refused while the real sign-in goes on
- every ID token check: signature, key, algorithm, issuer, audience, expiry, nonce and subject. A rejected sign-in is revoked and not stored
- declined consent, missing plan permission, a different account, cancellation, the time limit and a failed save
- an early request from unfinished speech that overlaps the final one: one shared refresh, and dropping the early one closes only its own connection
- one refresh for many requests, both tokens replaced in one write, a refresh that outlives a stopped task, and final errors kept apart from temporary ones
- sign-out with and without confirmed revocation

`ResponsesApiTest` checks the request fields, that planner commands arrive before the reply ends, a stream cut after every event, invalid and repeated tool calls, error messages, cancellation and the private window check before each send. `PrivateChatBoundaryTest` runs its full matrix on this route.

`PlanSocketTest` checks the open connection of a chat against a local WebSocket server: tool rounds that send only new items, a refused route, every failure before and after output, cancelling, stopping and correcting during an answer, the hour limit, a renewed token, sign-out, and that no step runs twice. Whether OpenAI opens this route for a plan is untested. A real account shows it as **WebSocket** or **HTTP** in **Speed of the last request**. The wiring in `Brain` and `CallService` has no JVM test.

A Gemini Live profile can hand its long tasks to the plan. Only `Brain.plan` uses it. The live model, `check`, `locate`, `risky` and transcription stay with Gemini. `LongTasksTest` covers saved profiles, the text and picture that are sent, commands that run while the reply is still arriving, every plan failure without a second provider, one driver for the phone, and stopping by voice. The connection between `CallService` and these parts has no JVM test.

Normal control and guide chats also offer OpenAI's hosted [`web_search`](https://developers.openai.com/api/docs/guides/tools-web-search) tool beside the namespace. Preview, one-app and planner requests never do. If OpenAI refuses the tool before any output, the request is sent once more without it, and a success is remembered for that model until the app closes or the user signs out. `WebSearchTest` covers the request in each session mode, streamed and failed searches, a turn that mixes a search with a phone tool and its replay, refusals, stop and correction during a search, the time zone, removing citations in Arabic and English, and the sources shown from `url_citation` annotations. Opening a source and the layout of the sources need a device check. **No live account has been checked**, so it is unknown which plans and models allow the tool on this route.

The offline tests cannot show that OpenAI accepts the requests, that a given phone browser returns to the app, or how long Android keeps the app running during a slow sign-in. Check those with a real account and record only the outcome.

Claude's 5.x models always think before they answer. For those the request sets low effort and a 16,384 token limit, because thinking counts toward the limit. Older saved Claude models are sent the same request as before.

## Live validation record

No live requests have been made for this matrix. For each authorized check record the date, route, model, input mode, vision setting, expected outcome and observed outcome. Use synthetic screen content and a reversible action. Verify cancellation during a pending request and check for duplicate actions after reconnect. Keep keys, private endpoints, screen captures and raw provider payloads out of the record.
