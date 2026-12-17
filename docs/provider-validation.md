# Provider validation

Run `./gradlew :app:testDebugUnitTest` from the repository root. ProviderParityTest and ProviderHttpTest use application interceptors that return synthetic responses before DNS. PlannerProviderTest builds requests and converts JSON locally. No account or device is required.

| Route | Offline evidence | Live checks |
| --- | --- | --- |
| Gemini Live | Blocking schema, batch validation, interruption, cancellation, replay and quota messages | Untested |
| Gemini chat | Action schema, image omission, blocked feedback, ambiguous candidates, optional call ID validation, unexpected tool results, thought-tagged calls and trailing data | Untested |
| Gemini streaming planner | Byte fragments including Arabic UTF-8, thought filtering, quota fallback, cancellation, early EOF, empty finish reasons, unexpected tool results, blocked feedback and candidate changes | Untested |
| OpenAI | Action schema, tool round trip, text-only request, endpoint, refusal and choice-index checks | Untested |
| Claude | Action schema, tool round trip, text-only request, endpoint | Untested |
| Kimi | OpenAI-compatible schema, text-only request and endpoint | Untested |
| Qwen Singapore | OpenAI-compatible schema, text-only request and workspace endpoint | Untested |
| Custom HTTPS | OpenAI-compatible schema, text-only request, URL and credential header checks | Untested |

## What the offline tests establish

`LiveEnvelopeTest` verifies that a valid pair of calls retains its order. A malformed sibling or repeated ID invalidates the whole batch. When a frame combines tools with cancellation, interruption, an error or a connection shutdown, the app handles the control signal without starting those tools. Dropped batches receive no tool result. Check the current screen before repeating a stalled request.

Gemini Live and chat accept complete tool arguments only. A call marked `willContinue`, a nonempty `partialArgs` array or a malformed continuation field invalidates the entire batch, even when `args` already contains a usable command. The same checks apply to snake_case fields. Explicit `false` and an empty array are valid. The loopback Live test pairs an incomplete stop request with a screen request and verifies that neither receives a tool result before the next valid screen reply.

`ProviderParityTest` checks a prompt block between two fragments of a command. Neither the pending text nor a fallback request may escape. In a separate quota test, the stream emits a complete scroll command and an unfinished tail before an error. The parser records one scroll and no fallback request. A later failure cannot undo an action already dispatched.

`PlannerProviderTest` covers the shared OpenAI-compatible decoder used for OpenAI, Kimi, Qwen and custom HTTPS. A nonempty refusal invalidates a response even when it contains executable text or a tool call. The decoder accepts an omitted choice index or integer zero. Claude uses a separate content-block format.

OpenAI-compatible endpoints must return `finish_reason: "tool_calls"` for a nonempty tool list. Claude must return `stop_reason: "tool_use"` for tool blocks. A mismatch in either direction rejects the whole response, including any text alongside the calls. This also applies to custom endpoints that return `stop` with a tool call. Gemini has its own completion rules.

The [bilingual evaluation](../tools/evaluation/README.md) measures model decisions separately. Its offline tests check scoring against scripted responses. They do not measure a model's actual success rate.

ProviderHttpTest covers the complete JSON transport for OpenAI, Claude, Kimi, Qwen Singapore and custom HTTPS. Synthetic 429, 503 and 307 responses fail after one attempt without exposing the body. Cancelling during a blocked read cancels the HTTP call and closes the response. A read failure after an otherwise valid tool payload cannot deliver a tool or trigger a retry. These local interceptors do not exercise TLS, server behavior or account limits.

The Live emulator fixture sends a settings request, cancels another ID, resumes the socket and reuses both IDs. The client must reject both and accept a fresh screen request. Each call remembers up to 4,096 request IDs, with 64 additional slots reserved for cancellation and hang-up IDs. Missing, oversized (over 256 characters), duplicate and over-limit IDs cannot trigger a model hang-up. Manual stop remains immediate. The fixture checks reconnect, replay, cancellation and a spoken correction during a delayed hang-up. This protects against delivery of the same ID twice. A new ID for the same user intent still requires a fresh screen check by the model.

`ProviderRecoveryTest` adds offline fixtures for every route: bodies split into tiny pieces, cut tool responses, 429 and 503 after a completed tool, and cancellation mid-body. A cut tool call releases no tool and starts no second request. `ChatRetryTest` runs the real chat loop and refuses a tool call whose ID, name and arguments match one already completed in the same user request. A gateway that reuses an ID for a genuinely new identical step gets an "already done" reply.

## Live validation record

No live requests have been made for this matrix. For each authorized check record the date, route, model, input mode, vision setting, expected outcome and observed outcome. Use synthetic screen content and a reversible action. Verify cancellation during a pending request and check for duplicate actions after reconnect. Keep keys, private endpoints, screen captures and raw provider payloads out of the record.
