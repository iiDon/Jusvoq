# Provider validation

Run `./gradlew :app:testDebugUnitTest` from the repository root. ProviderParityTest uses an application interceptor that returns synthetic responses before DNS. PlannerProviderTest builds requests and converts JSON locally. No account or device is required.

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

A synthetic stream emits a complete scroll command and an unfinished tail before an in-band quota error. The command parser records one scroll and no fallback request. This checks transport replay, not provider-generated duplicates on a later turn. Compatible providers use complete JSON responses, so Gemini streaming tests do not exercise their HTTP cancellation or quota behavior.

## Live validation record

No live requests have been made for this matrix. For each authorized check record the date, route, model, input mode, vision setting, expected outcome and observed outcome. Use synthetic screen content and a reversible action. Verify cancellation during a pending request and check for duplicate actions after reconnect. Keep keys, private endpoints, screen captures and raw provider payloads out of the record.
