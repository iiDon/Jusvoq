# Provider validation

Run `./gradlew :app:testDebugUnitTest` from the repository root. ProviderParityTest and ProviderHttpTest use application interceptors that return synthetic responses before DNS. PlannerProviderTest builds requests and converts JSON locally. No account or device is required.

| Route | Offline evidence | Live checks |
| --- | --- | --- |
| Gemini Live | Blocking tool schema, cancellation IDs, quota message parsing | Untested |
| Gemini chat | Action schema, image omission, truncated tool rejection | Untested |
| Gemini streaming planner | Single-byte fragments including Arabic UTF-8, thought filtering, quota fallback, cancellation, early EOF and interrupted commands | Untested |
| OpenAI | Action schema, tool round trip, text-only request, endpoint | Untested |
| Claude | Action schema, tool round trip, text-only request, endpoint | Untested |
| Kimi | OpenAI-compatible schema, text-only request and endpoint | Untested |
| Qwen Singapore | OpenAI-compatible schema, text-only request and workspace endpoint | Untested |
| Custom HTTPS | OpenAI-compatible schema, text-only request, URL and credential header checks | Untested |

A synthetic stream emits a complete scroll command and an unfinished tail before an in-band quota error. The command parser records one scroll and no fallback request. This checks transport replay, not provider-generated duplicates on a later turn.

ProviderHttpTest covers the complete JSON transport for OpenAI, Claude, Kimi, Qwen Singapore and custom HTTPS. Synthetic 429, 503 and 307 responses fail after one attempt without exposing the body. Cancelling during a blocked read cancels the HTTP call and closes the response. A read failure after an otherwise valid tool payload cannot deliver a tool or trigger a retry. These local interceptors do not exercise TLS, server behavior or account limits.

The Live emulator fixture sends a settings request, cancels another ID, resumes the socket and reuses both IDs. The client must reject both and accept a fresh screen request. Each call remembers up to 4,096 request IDs, with 64 additional slots reserved for cancellation and hang-up IDs. Missing, oversized (over 256 characters), duplicate and over-limit IDs cannot trigger a model hang-up. Manual stop remains immediate. The fixture checks reconnect, replay, cancellation and a spoken correction during a delayed hang-up. This protects against delivery of the same ID twice. A new ID for the same user intent still requires a fresh screen check by the model.

## Live validation record

No live requests have been made for this matrix. For each authorized check record the date, route, model, input mode, vision setting, expected outcome and observed outcome. Use synthetic screen content and a reversible action. Verify cancellation during a pending request and check for duplicate actions after reconnect. Keep keys, private endpoints, screen captures and raw provider payloads out of the record.
