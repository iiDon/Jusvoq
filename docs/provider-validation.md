# Provider validation

Run `./gradlew :app:testDebugUnitTest` from the repository root. ProviderParityTest and ProviderHttpTest use application interceptors that return synthetic responses before DNS. PlannerProviderTest builds requests and converts JSON locally. No account or device is required.

| Route | Offline evidence | Live checks |
| --- | --- | --- |
| Gemini Live | Blocking schema, batch validation, interruption, cancellation, replay, quota messages and request IDs across a replaced socket | Untested |
| Gemini chat | Action schema, image omission, blocked feedback, ambiguous candidates, optional call ID validation, unexpected tool results, thought-tagged calls, trailing data, byte-split bodies, a cut at every byte, 429 and 503 retry after a completed tool and cancellation mid-body | Untested |
| Gemini streaming planner | Byte fragments including Arabic UTF-8, thought filtering, quota fallback, 5xx fallback, cancellation (also while a read is blocked), early EOF, a dropped connection or in-band 429, 500 and 503 after a completed command, empty finish reasons, unexpected tool results, blocked feedback and candidate changes | Untested |
| OpenAI | Action schema, tool round trip, text-only request, endpoint, refusal and choice-index checks, byte-split mixed Arabic and English arguments, a body cut at every byte, no streaming request, 429 and 503 after a completed tool, cancellation mid-body, unoffered tools and unusable arguments | Untested |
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

The [bilingual evaluation](../tools/evaluation/README.md) measures model decisions separately. Its offline tests check scoring against scripted responses. They do not measure a model's actual success rate.

ProviderHttpTest covers the complete JSON transport for OpenAI, Claude, Kimi, Qwen Singapore and custom HTTPS. Synthetic 429, 503 and 307 responses fail after one attempt without exposing the body. Cancelling during a blocked read cancels the HTTP call and closes the response. A read failure after an otherwise valid tool payload cannot deliver a tool or trigger a retry. These local interceptors do not exercise TLS, server behavior or account limits.

`ProviderRecoveryTest` covers recovery on every route. The OpenAI, Kimi, Qwen, custom HTTPS and Claude adapters buffer one non-streaming response. The test delivers it in pieces of 1 to 7 bytes, with mixed Arabic and English command arguments, and checks that the parsed commands are exact. It also cuts a valid tool response at every byte and checks that no tool is released and no second request is made. A gateway that streams anyway is rejected, including at each event boundary. After a completed tool, a 429 or 503 on the next request surfaces once. The retried request is byte for byte the same and holds the completed call and its result once each, and the tool counter stays at one. Gemini chat does the same through `geminiOnce`. Gemini streaming sends commands once after a fallback on 429, 500, 502, 503 or 504 before output. After a completed command, a dropped connection or an in-band 429, 500 or 503 never starts the fallback. For Gemini Live, a test that mirrors the claim logic in `CallService` shares one request ID set across a replaced socket, so replayed or cancelled IDs do not run again and a frame that also carries an error starts nothing. All five encoders drop images when vision is off without leaving an empty message, and every offered tool converts to a portable schema. Calls outside the offered tools, duplicate IDs and non-object arguments reject the whole response.

A delegated planner that fails after some commands ran (quota, lost connection, turn limit) now reports the last four confirmed steps in the note to the live model, so it does not delegate them again. `plannerStopped` has a unit test. The `Brain.plan` wiring has no JVM test because `Brain` needs Android preferences.

The Live emulator fixture sends a settings request, cancels another ID, resumes the socket and reuses both IDs. The client must reject both and accept a fresh screen request. Each call remembers up to 4,096 request IDs, with 64 additional slots reserved for cancellation and hang-up IDs. Missing, oversized (over 256 characters), duplicate and over-limit IDs cannot trigger a model hang-up. Manual stop remains immediate. The fixture checks reconnect, replay, cancellation and a spoken correction during a delayed hang-up. This protects against delivery of the same ID twice. A new ID for the same user intent still requires a fresh screen check by the model.

`ProviderRecoveryTest` adds offline fixtures for every route: bodies split into tiny pieces, cut tool responses, 429 and 503 after a completed tool, and cancellation mid-body. A cut tool call releases no tool and starts no second request. `ChatRetryTest` runs the real chat loop and refuses a tool call whose ID, name and arguments match one already completed in the same user request. A gateway that reuses an ID for a genuinely new identical step gets an "already done" reply.

## Live validation record

No live requests have been made for this matrix. For each authorized check record the date, route, model, input mode, vision setting, expected outcome and observed outcome. Use synthetic screen content and a reversible action. Verify cancellation during a pending request and check for duplicate actions after reconnect. Keep keys, private endpoints, screen captures and raw provider payloads out of the record.
