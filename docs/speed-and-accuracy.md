# Speed and task accuracy

Keep fast decisions separate from planning and measure where time goes. Try the least expensive route with enough evidence. All routes must respect the active session, cancellation and confirmation rules.

| Evidence | Route | Check |
| --- | --- | --- |
| Complete standalone shortcut from text or final speech in idle control chat | Dispatch locally | No planner request. Check the resulting page or scroll receipt. |
| Complete request for one installed app, the flashlight, media volume or playback in idle control chat | Dispatch locally with `open`, `torch`, `volume` or `media` | Require the exact app name and one matching package. Read the flashlight and volume back from Android. A media key is only sent, so check whether sound started or stopped. |
| Complete request for a common setting: Wi-Fi, mobile data, Bluetooth, dark mode, Do Not Disturb, battery saver, airplane mode, auto-rotate, night light, location, one app's notifications, ringer, brightness | Dispatch locally with `switch` | Open the documented page, require exactly one switch with a known title, press once. At most two known rows may lead to it. Success is the state Android reports, or the switch on the page where Android reports none. A press alone proves nothing: some switches ignore apps. Anything unexpected goes to the model with a note of what was done. An ignored press goes to the user, never to a retry. |
| Two or three of these in one sentence: open, settings page, switch, flashlight, volume, media, timer, alarm | Run them one after the other locally | Every part must be a complete request by itself before anything runs. See [Several requests in one sentence](#several-requests-in-one-sentence). |
| The same sentence whose steps a model finished twice, with **Remember how my tasks are done** on | Repeat the learned steps locally | Same package, version, Android build and languages. Before each step the same page and exactly one control with that exact title, one press, then the page or state it led to before. At the first difference the model goes on with a note that names no titles. Two misses in a row or "that's wrong" delete it. See [What proves a learned step](#what-proves-a-learned-step). |
| A name to press, `click @"Family"` | Press only an element whose title is exactly that | Wait up to 1.5 s for the exact title. Then report at most three similar titles with their numbers. A state or count after the name is allowed. Words inside a message never count. |
| A name further down a list, `find` or `scroll to @"Family"` | Look for the exact title on the screen, in what the page holds, then through the list for about 8 seconds | Offer a similar name only after that. Stop where the list ends or, when it is provably sorted, where the name would be. Never press. See [Long lists](#long-lists). |
| Known full UI label | Ask for `find(target="Language", exact=true)` | Match normalized text on each observed screen. A duplicate on that screen needs clarification. No visual lookup. |
| Visible icon or uncertain label | Use ordinary find with vision if available | Check fresh evidence. A miss on a text search cannot rule out an icon. |
| One explicit correction between two different named Settings pages in idle control chat | Dispatch the replacement locally | Require a complete open request, a correction cue and the full replacement label. Never reuse the first destination. |
| Multiple steps or other completed corrections | Plan with current evidence | Stop at a screen change and discard stale targets. Verify the outcome before reporting success. |

## Reproduce the tool benchmark

Use the English API 37 disposable emulator with the debug app, accessibility, vision and SideTest fixture enabled as described in [e2e.py](../tools/e2e.py). Run `python tools/e2e.py --bench-find` with the fake providers. Record the commit, emulator API, device profile, vision state and failures. The fixture contains no matching label. After one warm-up for each mode the harness alternates which mode runs first in 30 pairs. It checks a negative result and fixture identity, then reports nearest-rank percentiles for successful WebSocket tool round trips and counts local HTTP requests.

| API 37 debug, c33cb32 | Successful | HTTP requests | p50 | p95 |
| --- | ---: | ---: | ---: | ---: |
| Default find | 30/30 | 30 | 455.4 ms | 840.8 ms |
| Exact find | 30/30 | 0 | 13.3 ms | 52.9 ms |

This measures the cost of the visual fallback on a miss. A visible match can already avoid inference. Live audio and video transport run separately. Run `python tools/e2e.py` to check successful English and Arabic lookups, subsequent taps and settings content. The settings check exercises the executor directly. Unit tests cover phrase routing.

## Separate rendering from tool completion

Build matching app and fixture APKs with `./gradlew -PwithFixture :app:assembleDebug :fixture:assembleDebug`. Use an English API 33+ disposable emulator with hardware acceleration. Install both debug APKs and leave notification access denied for the fixture. Run `python tools/e2e.py --bench-launch` with automatic notification handling disabled, then enabled. The fixture never requests notification access. Abort on a grant, unknown permission state, changed process, reconnect or ambiguous frame timestamps.

The harness excludes one warm-up and measures 30 returns from the launcher. It polls for the launcher for up to five seconds instead of a fixed pause. It checks the foreground package and the visible Stores label. Before the next attempt it waits until the current attempt has logged its tool return and, with handling on, the end of the late-prompt watch. After each return to the launcher, it samples the latest logged timestamp before starting the host timer. This excludes delayed events from earlier attempts. Report each mode separately.

Keep both runs on the same emulator boot with the same installed APKs. Save the complete UTF-8 console output of each run outside the repository, first with the shortcut off and then on. Run `python tools/e2e.py --compare-launch off.log on.log` to check the added host round-trip p95 against the 150 ms budget. The comparison uses unrounded nanoseconds and rejects incomplete runs or a change in the boot or APK fingerprints. The separately reported dispatch-to-frame times measure buffer submission and do not enter this budget.

- **Dispatch to frame submission** uses two Android elapsed-realtime timestamps. The debug app records intent dispatch only for the fixture on an emulator. The fixture registers a frame commit callback on resume. A submitted buffer can still wait for composition and display.
- **Dispatch to verified content** ends when the foreground root belongs to the destination, has children and the screen reader confirms the package. Frame submission can occur on either side of this event. The probe count measures foreground checks in the launch loop, excluding reads inside the screen reader and permission checks. Compare these figures together to see the cost of earlier detection.
- **Observation** measures device time from the end of settling until the notification check returns or is skipped, before the final screen read. The benchmark rejects a branch that disagrees with the selected mode. The polling window includes time spent verifying a populated target screen. A failed verification discards that candidate.
- **Ready to return** measures device time from verified content until the tool response, including its screen, is ready to send.
- **Return to next action** measures device time from that response until the late-prompt watch ends. Any phone action or screen read for a model waits this long at most. It is zero when the watch ended first or ran inline.

### A real late prompt

Build the Notify Demo with `./gradlew -PwithFixture :app:assembleDebug :notifydemo:assembleDebug` and install both. It asks for notifications a short time after a screen reader first looks at its title, then logs fixed events. Counting from that read keeps the request after the launch tool's own settling on any emulator speed, and the harness moves the delay until the prompt takes the screen after the tool returned and before the watch window ends. A trial where the prompt came earlier, or after the next action had already run, is retried and counted, not scored. Run `python tools/e2e.py --check-late-prompt on` (or `off`, add `--rtl` for Arabic, `--trials N`, `--scenarios a,b`) on an API 33+ disposable emulator with the debug build and accessibility on. The harness sets the opt-in and app language itself.

- **next** and **after-prompt**: the next action comes at once or after the prompt shows. It must stop with "Permission request pending", and the demo's press counter must stay at zero. A press logged after the demo paused went behind the prompt and fails. Without the opt-in no grant may happen.
- **stop**, **spoken**, **task-stop** and **takeover**: the watch is cancelled while the prompt is still due. No grant, no press and no answer may follow.
- The demo's permission is reset with `pm clear` and `pm revoke` after every trial, and the fixture must stay denied. The run counts unwanted grants.

On API 37 the permission dialog is the focused window with no readable root, so Jusvoq cannot see what it is or press Allow. The late-prompt watch ends with the person to respond, and the first action after such a launch stops with a message that does not name the permission.
- **Tool round trip** runs on the host clock from the synthetic tool request to its response. It includes screen settling, notification observation and the final screen read. These measurements exclude speech recognition and cloud inference. The difference in host p95 values includes run-to-run variation and cannot isolate the cost of observation.

### Android 13

On API 33 (`Jusvoq_API33`, the Google APIs image, debug build, other programs running) the benchmark ran six times with notification handling off and seven times with it on, 30 launches each. Six launches failed in two of these runs: 1 with it off and 5 with it on.

| Median of the runs | Off | On |
| --- | ---: | ---: |
| p50 | 712 ms | 716 ms |
| p95 | 870 ms | 806 ms |

One run says little here: p95 ranged from 736 to 1079 ms with it off and from 748 to 1251 ms with it on. Of the four pairs that `--compare-launch` accepts, two met the 150 ms budget (-263 and -99 ms) and two did not (+340 and +161 ms). The runs together show no added cost.

### Late notification prompts

With automatic notification handling on, Android can show the prompt up to 650 ms after the app's content first appears. The launch tool returns once the normal 250 ms settle ends. If the app is in front, the watch then finishes its 700 ms window in the background, while the model reads the result. The next phone action, launch, drawing or screen read for a model waits for the watch first. The launch tool's own result is the only screen read that does not wait. If the watch answers a prompt, the next screen read shows the result. If a prompt it may not answer is still in front, the next action stops and asks the person to respond. A stop, correction, new input, touch takeover, session change or call end cancels the watch. A cancelled watch never touches the screen. A prompt already in front when settling ends is answered before the tool returns, as before. In chat mode, a next model request that needs a screenshot waits for the watch. One with text only does not, and the next action still does.

## Check Settings round trips

On the disposable English API 37 emulator with the debug build and local fixture, run `python tools/e2e.py --bench-chain`. Each of 30 trials starts at the Settings root. The Internet page must expose both Network preferences and Add network together before the fixture sends two Back presses in one batch.

The debug control fixture also counts missing roots across the entire run, including internal reads. `active_null` means Android returned no root for the active window. `active_unowned` means the root lacked a package name. When no candidate remains and the keyboard is absent, the counts distinguish an empty list (`no_windows`), a list without application windows (`no_app_windows`) and other unreadable lists (`no_candidate`). The counts describe the initial window list. `active_recovered` counts reads where a separate active root passed the ownership checks. A miss and a recovery can therefore describe the same read.

During an unlocked control session, a missing focused application root or absent application windows can trigger a fresh active-window lookup. The reader drops old rows and requires an active, focused application window matching the new root. On API 37 it refreshes the window itself. The window ID, owner, window event generation and session must still match after traversal. Preview and private sessions do not use this path.

After Back, the executor checks whether Android has published the destination root before continuing. A missing or empty root gets up to 1.2 seconds of polling. A populated root with the old ID gets a 400 ms grace period because closing a keyboard or changing fragments can legitimately leave the same window active. After navigation, a change in active application window identity during traversal invalidates that observation. For successful batches ending in Back, click, open or settings, the final screen read allows up to 2.4 seconds for a missing root or empty content. A readable screen returns immediately. No action is replayed. These budgets exclude time spent inside Android calls.

These are best-effort observations from the debug process log. A restart, missing log access or detected loss of earlier entries makes the summary unavailable. Log rotation can undercount repeated events. Counts do not identify a particular trial or change the pass criteria.

Each outbound result reports the primary titles from the two action receipts as fixed categories. The expected pair is `network,internet`. A receipt identifies the chosen row. It cannot prove that navigation succeeded. If the destination check fails, the report counts observations with each marker alone, both together or neither, including the initial tool result. It also counts exact Settings package headers and hidden, empty or missing observations. These counts can overlap. Titles outside the allowlist, subtitles, network names and screen contents stay out of the report.

The return check requires two completed actions and Connected devices in the immediate response. If it fails, the fixture samples the screen again after roughly 250 ms and one second. It records elapsed times, fixed marker flags and allowlisted foreground categories only. A later root marker helps distinguish a late frame from a persistent miss. It never changes the outcome or triggers another Back press.

## Replay speech corrections without a provider

“Open battery saver settings” and “افتح إعدادات توفير الطاقة” open Battery Saver directly. Use `settings battery_saver` for that page and `settings battery` for battery usage. Neither changes the power mode. The replay checks both languages against the foreground Settings activity. Run `python tools/speech_replay.py --battery-saver` to isolate those two cases.

“Open network settings” and “افتح إعدادات الشبكة والإنترنت” open the network overview. “Open on-screen keyboard settings” and “افتح إعدادات لوحة المفاتيح على الشاشة” open the list of input methods. These shortcuts only open pages. The planner can request the same destinations with `settings network` and `settings keyboard`. Use `settings wifi` for the Wi-Fi page.

The replay checks these four destinations after the timed trials. Each starts from an About phone draft. Four additional trials start from Display and retain the correction in the final transcript. Both “Open display settings, no, I mean open network settings” and “افتح إعدادات الشاشة، لا، قصدي افتح لي إعدادات الشبكة” select only the network overview. The replacement can also name the page directly. The local rule recognizes “no I mean”, “actually I mean”, their past-tense forms and “لا قصدي” with optional commas between cue words. Ending after the second “open” or “افتح لي” pauses navigation until the user supplies a destination. A question, repeated correction, generic Settings page or extra task falls outside the rule.

The fixture requires one first-dispatch timing sample after final input, the expected foreground activity and zero HTTP connections. Unit tests check that the local command contains only the replacement. These six checks do not contribute to the Display timings.

The speech fixture also mutes and unmutes within one main-thread callback while an About phone draft is pending. After a new Display draft starts, the old final must be rejected. Only the new final may dispatch, and it must reuse the new draft. Both languages run outside the timing samples. This exercises the call mute handler and recognition cycle with synthetic callbacks. It does not measure microphone capture or vendor recognition services.

Select the disposable English `Jusvoq_QA` API 37 emulator with `ANDROID_SERIAL`. Install matching debug and SideTest builds, leave SideTest notifications denied, enable Jusvoq accessibility and select control mode with guidance off. Leave provider credentials empty. Run `python tools/speech_replay.py --smoke` for a quick check or omit the flag for 100 trials. The harness force-stops the debug app on exit. Android may require re-enabling accessibility before another run.

Before timing starts, the fixture prepares Display settings in each language. A trailing pause or an unfinished correction (“no, I meant…” or “لا، قصدي…”) must leave the fixture in front without dispatching an action or contacting a provider. The fixture repeats each correction without punctuation and verifies reuse of an unchanged draft. A pause without a correction cue still requires trailing dots in the transcript.

Each of 25 rounds then tests both languages. An interrupted About phone draft must reject a late completion. A second draft changes to Display settings at final input. The fixture checks foreground windows, draft reuse, the dispatch count, SideTest notification permission, loopback traffic and persistent session files. It aborts on the first failure. No permission prompt is generated.

The timer starts at final transcript processing and stops inside the action lock before executing the first tool. The harness verifies the destination separately. This measures local routing on synthetic text. Microphone capture, recognition, provider inference and visible rendering are outside the timer.

## Inspect a delegated planner turn

Debug builds emit one fixed-size `JusvoqPlanner` sample per turn to Android's bounded log buffer. A turn retains only its first timings. The sample contains durations in milliseconds and an outcome. Missing boundaries are `null`, so a cancellation before acquiring the action lock cannot be mistaken for zero wait.

| Field | Interval |
| --- | --- |
| observationMs | Start of the turn through the screen read and optional image capture |
| firstCommandMs | Entering the provider stream through parsing the first complete valid line, including notes or completion |
| lockMs | First executor request through acquisition of the action mutex |
| executorMs | First permitted command through its normal return, including any settling or confirmation wait |

The provider interval includes client overhead, network time and any retries. The executor returning does not verify the destination. Check the foreground and expected page content separately. A later rejected line makes the turn fail even when its first action returned. These intervals omit gaps and may overlap other work. Use an independent end-to-end clock for totals.

## Compare equivalent requests

Run `python tools/e2e.py --bench-planner` on a disposable English API 37 emulator with the matching debug and SideTest builds. Use control mode, accessibility and vision enabled. The harness opens SideTest before each request, excludes a warmup per route and alternates which route runs first in 30 pairs. The direct Settings tool and the local fake planner both request Battery settings. The fake planner returns a command split across two events, with no injected delay.

The host timer measures tool request through tool response or matching task completion, then an independent screen check for **Battery usage**. Total time includes both intervals. Each successful direct attempt requires zero HTTP requests and each delegated attempt requires one. Failed verifications and unexpected request counts fail the run and are excluded from percentiles. Missing completion evidence, reconnects or process changes invalidate the run. The direct tool still collects its own screen response. Neither route measures speech recognition, a real provider or physical display latency.

## Repeat the request, then add to it

The ChatGPT plan stores nothing between requests, so every step sends everything again. OpenAI can skip what it has already read, but only up to the first change. From GPT-5.6 on it saves a request at its cache breakpoints and at the end of its last message, and the next request must reach the same point unchanged. See the official [prompt caching guide](https://developers.openai.com/api/docs/guides/prompt-caching).

On the Responses API (the ChatGPT plan, and GPT-6 with an API key) a chat request is ordered like this:

1. Tools, then one developer message with the rules, the app list and memory. The top-level `instructions` field is not used, because from GPT-6.2 on it is read after the input and never cached.
2. The conversation of this call.
3. The time, as a developer message written by the app, once per user request. A user's request, a screen or a tool result never gets that role. Memory and app names stay framed as data, never instructions.
4. The user's words with the screen, then each step's calls and results.
5. The newest picture, in a message of its own after the line "[picture of the screen at this step]". Later requests keep that line and drop the picture, so only one picture is ever sent.

Explicit breakpoints (`prompt_cache_breakpoint`) stand on the rules and on the last two picture lines. Everything before the newest picture can then be reused, and the first step of the next user request can reuse the rules. A step without a picture needs none, because OpenAI marks the end of the last message by itself. Only GPT-5.6 and later get the field. The plan's documentation does not mention it. If a request is refused with status 400 and names the field or names nothing, it is repeated once without it, and the model is remembered only when leaving it out is what helped.

Old screens stay as text up to 24,000 characters, then all of them are dropped together. That is about ten ordinary screens, so most requests never drop any, and it is still a third of one picture's upload. The instructions say that only the newest shows the phone now, and the existing checks on element numbers still run before every press. Old labels are also dropped when the newest result has no screen of its own. Private sessions and all other providers still send only the newest screen. Outside private sessions, the time moved to the end of their instructions.

`RequestPrefixBenchmark` runs the real chat, request builder and HTTP client against a local fake server. The screens and the 75 kB pictures are synthetic. One user request takes six model requests, and a second one takes two.

| Request | Sent before | Sent after | Reusable text before | Reusable text after | Local time before / after |
| --- | ---: | ---: | ---: | ---: | ---: |
| 1, step 2 | 116 kB | 118 kB | 0 of 15,225 | 15,040 of 17,566 | 5.2 / 5.6 ms |
| 1, step 3 | 116 kB | 121 kB | 0 of 15,610 | 17,548 of 20,111 | 6.1 / 5.2 ms |
| 1, step 4 | 116 kB | 123 kB | 0 of 15,967 | 20,092 of 22,662 | 6.2 / 5.8 ms |
| 1, step 5 | 117 kB | 126 kB | 0 of 16,319 | 22,645 of 25,217 | 6.3 / 5.8 ms |
| 1, step 6 | 117 kB | 128 kB | 0 of 16,669 | 25,199 of 27,771 | 6.1 / 6.2 ms |
| Next user request | 115 kB | 116 kB | 0 of 15,176 | 12,854 of 15,472 | 6.2 / 5.8 ms |

These rows are for `gpt-6.2-sol`. "Before" is commit 614f4cd. Text is in characters, without pictures. "Reusable" applies the guide's matching rules to the bytes that were sent. It was zero before because no request repeated an earlier one up to a point where that one was saved. Local time runs from the tool result to the request reaching the fake server, on a PC, with a picture that is already encoded.

**Provider time was not measured.** The table shows what can be reused, not that it was or how much time it saves. A debug build writes `input`, `cached` and `output` token counts of each response to Android's log under `JusvoqUsage`, numbers only, so a real account can show it: `adb logcat -s JusvoqUsage`.

From GPT-6.2 on, OpenAI also drops the model's earlier reasoning when something before it changed, and removing an old picture is such a change. That was already so when old screens were rewritten. It does not stop the reuse above, because every later request looks the same there. Keeping old pictures would avoid it, but each step would upload all of them again, and a tap by position could then aim at a screen that is gone.

Run it with `./gradlew testDebugUnitTest --tests '*RequestPrefixBenchmark' -i`. `RequestPrefixTest` fails if a step stops reusing everything before its picture.

## One open connection on the ChatGPT plan

A chat on the plan opens one WebSocket to the Responses API when the call starts and closes it at the end. Later steps name the last response and send only what is new, as OpenAI's [WebSocket guide](https://developers.openai.com/api/docs/guides/websocket-mode) describes. OpenAI reports up to about 40% faster runs with 20 or more tool calls. **The plan's pages do not promise that this route is open to an app**, so HTTP stays the fallback for every request:

- Nobody waits for the connection. A request that finds none ready, or finds it busy, uses HTTP.
- A problem before any output sends the same request over HTTP at once. If no event arrives, that is after 8 seconds. After output nothing is repeated.
- A refused route is not tried again until the app closes. Two unanswered requests in a row give it a 10 minute rest.
- A step leaves something out only when model, tools, effort, rules and every earlier item are the same. Otherwise it is sent in full. A picture sent earlier stays in the server's context, so after two old ones the next step starts over.
- The API has no event that cancels a response, so stopping one ends the connection and opens a new one. It is also renewed after 55 minutes and with a new token, and closed at sign-out.
- Private sessions, long tasks and the yes/no judge stay on HTTP.
- There is no warm-up with `generate: false`, because the documentation does not say whether it counts toward the plan's limits.

`PlanSocketBenchmark`, one task of six steps with `gpt-6.1-terra` against a local fake server:

| Step | Text only, HTTP | Text only, WebSocket | With pictures, HTTP | With pictures, WebSocket |
| --- | ---: | ---: | ---: | ---: |
| 1 | 16.4 kB, 2.1 ms | 16.4 kB, 1.7 ms | 116.7 kB, 5.2 ms | 116.7 kB, 7.6 ms |
| 2 | 18.8 kB, 1.7 ms | 6.2 kB, 1.1 ms | 119.3 kB, 5.0 ms | 106.5 kB, 6.6 ms |
| 4 | 23.8 kB, 1.9 ms | 6.2 kB, 1.3 ms | 124.6 kB, 5.5 ms | 124.6 kB, 7.6 ms (starts over) |
| 6 | 28.7 kB, 2.2 ms | 6.2 kB, 1.5 ms | 129.9 kB, 5.8 ms | 106.5 kB, 7.2 ms |

Bytes are counted before compression. Local time is the median of 10 runs on a PC without encryption. With a picture the WebSocket costs about 2 ms more. **Provider time was not measured**, so this does not show that a step is faster for the user. **Speed of the last request** names the transport that answered.

## The end of a sentence

The wait starts at the last spoken word, not at the final transcript. With our own microphone (Android 13 and later, when the speech service reads our sound) the app decides when the sound ends. `SentenceEnd` picks the silence from the partial words:

| Partial words | Silence | Before |
| --- | ---: | ---: |
| A complete request the phone handles itself: an app, the flashlight, a common setting, a Settings page, media | 0.48 s | 1.52 s |
| A complete one that often goes on: “stop” (the music, only while no task runs), “ارجع” (للشاشة الرئيسية), “ارفع الصوت” (على الآخر), a timer (ونص), an alarm, a question about the phone (في لندن) | 0.76 s | 1.52 s |
| Other words that can stand alone, or a number that can still grow (“volume twenty”) | 0.76 s | 1.52 s |
| Words that trail off: a joining word, a preposition, a correction cue, a contact, a message, a timer without its length, a single word | 1.52 s | 1.52 s |
| No partial words, or words that still change | 1.52 s | 1.52 s |

- A shorter silence counts only when the words did not change for 350 ms, no voice came more than 600 ms after their last change, and the recognizer has read the sound up to the last voice.
- 0.48 s is longer than the usual gaps between words of one breath, and leaves time for the last partial result plus those 350 ms. Partial results that come late make the wait longer, up to the old limit. The values are a starting point: only real speech can confirm them.
- These are upper limits. A recognizer that notices the end by itself was faster before too, so the real saving is at most 1.04 s and 0.76 s.
- **Nothing runs before the final words.** When someone goes on within 1.52 s of their last word, the gate keeps all of that sound for the next recognizer. A phone action or a model step that has not started waits for those words, at most 8 seconds, and the model gets both parts. An action that had already run stays, and the next words reach the model with it in the conversation.
- A reply read aloud closes the microphone or, on a speaker, covers the user's voice. See the next section for when it may start.
- Recognizers that open the microphone themselves are unchanged. Android's silence extras are not set, because their documentation says they may have no effect, and services treat them differently.

`SentenceEndTest`, `VoiceGateTest` and `ContinuationTest` check this in Arabic and English with a synthetic clock and synthetic sound. They prove the rules, not how a real recognizer behaves.

### Which sentences need no model

`PlainRequest` takes the politeness off a sentence before the routers read it: wishes and fillers at both ends (“الله يعافيك”, “تكفى”, “hey”), a request around the verb (“ممكن تفتحين لي…”, “ابيك تشغل…”, “could you…”), forms for a woman, and “حقت”. It knows a fixed list of verbs, and every router still has to understand all of the rest. A question mark is only ignored after such a request. Spellings that recognizers mix (ه/ة, ى/ي, hamza) are one in all routers.

`SentenceCorpusTest` runs 448 sentences as people say them through the real routers. The table has 424 of them, and 24 traps for the politeness rules came later and all stay with the model. About a third belong to the model on purpose. The second set of 90 was written after the rules and run once before anything was changed for it. "Before" is the old code with the same sentences.

| Sentences | Right | Needlessly to the model | Wrong action |
| --- | ---: | ---: | ---: |
| Arabic, before → after | 173 → 315 of 315 | 133 → 0 | 9 → 0 |
| English, before → after | 60 → 109 of 109 | 48 → 0 | 1 → 0 |
| Second set, before these rules | 37 of 90 | 51 | 2 |
| Second set, first run with them | 74 of 90 | 15 | 1 |
| Second set, now | 84 of 90 | 6 | 0 |

The sentences and what they should do were written by the same author as the rules, so real speech will do worse than the first two rows. The second set is the better guess.

An alarm is set locally only with its part of the day (“الساعة 7 الصبح”, “7 am”). A day, a repetition or a name goes to the model.

#### Several requests in one sentence

`JoinedRequest` cuts a sentence at “و”, “ثم”, “وبعدين”, “and”, “then” or a comma into at most three parts. Every part must be a complete request for one of the routers, or become one with the verb before it (“طف الواي فاي والبلوتوث”, “turn Wi-Fi and Bluetooth off”). It tries every cut, and two different readings are no answer. These go to the model as a whole:

- two parts about the same thing, two apps or pages, airplane mode with Wi-Fi, Bluetooth or mobile data
- a search, a route, a call, a chat, or any part with a time, a condition or an unknown word
- an app with “play music” or “next song”, the camera with the flashlight, “open Settings and turn on…”
- a timer and then something that could belong to its end or last as long
- an app that is named first and then the internet goes off, or anything after it with “then”

An app or page runs last, so that it stays in front. Before each next part the phone waits while the user is talking. A correction or “stop” ends it. After a failed part the model gets a note of what ran, what failed and what did not run. Only for a locked phone or a permission question the phone answers itself.

For 6 s after a local request, and while it runs, a short sentence can add to it: “والبلوتوث”, “and open WhatsApp”. It does not count as a correction. It runs after the first, and only when it would have been understood in the same sentence. When the first fails, the model gets both.

| Sentences | Right | Needlessly to the model | Wrong action |
| --- | ---: | ---: | ---: |
| 60 (40 Arabic), before this | 25 | 35 | 0 |
| The same, first run with the rules | 60 | 0 | 0 |
| 25 new ones, first run | 23 | 2 | 0 |
| 25 new ones, now | 24 | 1 | 0 |

An older test then found a case that neither set had: “open settings and turn on Bluetooth” ended on the main Settings page. It stays with the model now.

**Cut-off sentences.** The test cuts every sentence after each word. Where the shorter part already is a complete request that gets 0.48 s, the next word must begin a thought of its own, such as “و…”, “اذا”, “بعد”, “in” or “when”. Those can follow any request, and nobody can know it earlier. The gate still listens then, and holds the action back when it hears more.

### What the recognizer hears

**Words to expect: measured and removed.** With [`EXTRA_BIASING_STRINGS`](https://developer.android.com/reference/android/speech/RecognizerIntent#EXTRA_BIASING_STRINGS) (our own request words and the names of well-known installed apps) Google's recognizer wrote 52 of 80 spoken requests right, and 54 of 80 without, with the same texts. More silence in front, a slower handover and waiting for the recognizer only helped when the sound before the voice was digital silence, which no microphone gives.

**Another reading.** A recognizer can give [several results](https://developer.android.com/reference/android/speech/SpeechRecognizer#RESULTS_RECOGNITION), the likeliest first. `OtherHearing` takes a later one (it never decided in 545 results on the device, so it only guards against other recognizers) only when the first is no request the phone knows, and the other opens an app or a Settings page, or changes a switch, the volume or the flashlight, and differs by one confused letter (ط/ت, غ/ف, ق/ف …) or the lost "فاي". "Stop" counts while a task runs. Never calls, chats, searches, routes, timers, alarms or answers, and nothing when two readings do different things or the recognizer finds the other one less than half as likely. `SentenceCorpusTest` confuses every letter of every sentence this way: none that belongs to the model becomes an action.

**First words.** A recognizer that broke down, because it was busy, offline or did not have the language, used to take the sound it already had with it, and the next one began in the middle of the sentence. Now the next one gets all of it again, when the voice ended less than 3 s ago. Such a failure also no longer counts the voice as noise of the room. On the device 13 of 13 sentences came back whole. An error on the first sentence of a session no longer sends the recognizer back to its own microphone: only sound it did not read twice, or three breakdowns in a row, does.

**Nothing understood.** When somebody clearly spoke and the recognizer ends without words, Jusvoq says once "I didn't catch that. Say it again." A partial result needs 0.32 s of voice, otherwise it takes 1.2 to 10 s of sound whose loudness varies like a voice. Never for the reply's own voice, over a running task, or when somebody already goes on. A second time only after a minute, a third time only once something was understood. One hour of noise gets at most two questions. In the simulation of `NotHeardTest`, without any partial words, Jusvoq would ask after:

| Loud sound needed | 0.6 s | 0.8 s | 1.0 s | **1.2 s** |
| --- | ---: | ---: | ---: | ---: |
| Sentences of four words | 100 % | 98 % | 90 % | **76 %** |
| Sentences of seven words | 100 % | 100 % | 100 % | **100 %** |
| Coughs | 52 % | 28 % | 8 % | **1 %** |
| Knocks | 0 % | 0 % | 0 % | **0 %** |
| A fan or an engine, 0 % only because its loudness hardly varies | 0 % | 0 % | 0 % | **0 %** |

The sounds are synthetic, so the limits are a starting point.

**Other voices in the room.** A TV caused 11 to 14 model requests a minute on the device. The model answers them with `[silent]`, but only after the words and the screen were sent. `RoomTalk` counts such answers in a row, at most 90 s back. After two there are no early requests. After six nothing more is sent, and the user is told once, on the screen only. In the next ten minutes three are enough. While it waits a sentence still goes out when it is

- understood by the phone alone, a contact request, "stop", typed, or said while a task runs,
- said again within 30 s, or the first one after 20 s without other voices,
- as loud as the sentences that were answered and not as the others, when the two groups differ at least 1.6 times.

A tap on the island, the microphone button or a real answer ends the wait. Nothing is held for 30 s after Jusvoq asked something. Private sessions do the same. Sessions without replies are left out, because every request ends with `[silent]` there, and so are recordings sent to Gemini, whose words are not known on the phone.

`RoomTalkTest` lives through 20 minutes 300 times. Assumed: 12 sentences a minute from a TV and 8 from a family, the model is silent for 93 % of them and wrongly for 5 % of the user's, and a voice varies in loudness by about a third.

| Scene | Requests a minute | Wrong answers or actions in 20 min | The user must repeat or tap: room a third as loud | room as loud as the user |
| --- | ---: | ---: | ---: | ---: |
| TV, nobody asks | 19.3 → 1.0 | 17.3 → 1.2 | – | – |
| TV and the user | 20.1 → 5.8 | 16.8 → 5.6 | 13 % | 87 % |
| Family and the user | 7.7 → 3.9 | 5.9 → 3.5 | 7 % | 38 % |
| The user alone, with pauses | 1.1 → 1.1 | 0 | 0 % | 0 % |
| The user, who also talks to somebody | 3.5 → 3.1 | 1.5 → 1.5 | 0.1 % | 0.5 % |

**What a mistake costs.** A held request costs the user one repetition or one tap. A sentence of the room that goes out costs 1 to 1.6 requests with somebody's words and the screen, and about one in 14 gets an answer or an action nobody asked for. Four silent answers instead of six would hold 4 % of the requests of somebody who only turned to another person for a moment.

**Left out.** Without the loudness 92 % of the user's requests beside a TV would be held once. Recognizing a request by its words found 34 of 40 sentences it was made for and 8 of 35 new ones, and it doubled the requests of a TV that runs alone.

**No internet.** When a recognizer that needs the internet fails twice because of the network, Jusvoq says so once and that typing works. The next voice, or a look after 2 to 30 s, tries again. After six failures another recognizer of the phone gets its chance. Google's service says "language not supported" for Arabic when a session starts without internet. The permission to ask Android about the network is not used. Instead Jusvoq looks whether the phone has an address in any network, and then whether the user's model provider accepts a connection, over which nothing is sent. A private session only looks at the addresses. Without internet it waits as above, and looks again at each try. With internet the language is really missing.

**Times.** While somebody may still be talking, "حط منبه الساعة ثمان الا ربع" makes no early request: its "الصبح" is likely still to come, and then the phone does it alone.

## When the voice may start

No reply used to be read before 1.52 s of silence. Now the **final** words are judged by the same `SentenceEnd`: words that sound complete need 0.76 s, all others still 1.52 s. The long wait also stays

- after any sound that follows the sentence, and while someone really goes on,
- for words that may be the reply's own, and in private sessions,
- when the user could not be heard over the reply: the microphone is closed then, the recognizer is not known to take our sound, the reply before on this speaker taught no echo yet, or the user's voice is not at least twice as loud as the echo would need.

On a speaker `ReplyEar` used to be deaf for the first second of a reply, while it learned the echo. Now it remembers the echo of the reply before, for the same devices and volume. Until 2 s after the user's last word it listens from the start, and a voice counts when it is four times louder than that echo for 0.2 s. The first reply on a speaker, or after turning the volume up, still waits 1.52 s unless an earlier session knew the place.

**Somebody in the middle of a reply.** On a speaker a voice needs ten loud pieces of 40 ms. Three quiet pieces in a row used to start the count again, and the silence of a "t" or "p" next to a gap between two words is that long. That is why English was missed far more often than Arabic. Now six quiet pieces are allowed. For that a piece must be four times louder than the echo can be instead of 2.5 times, and a sound that gets louder and softer together with the reply is the reply. The sound that is kept for the recognizer grows with the gaps, so the first word stays in it.

`InterruptTest`, synthetic sound. Somebody talks for 1.8 s, 1000 tries for each number:

| Echo | Loudness of the user | Missed, English | Missed, Arabic | Time to stop, English |
| ---: | ---: | ---: | ---: | ---: |
| 0.5 to 2 % | 4000 | 30 → 1 % | 0 → 1 % | 0.40 → 0.50 s |
| 0.5 to 2 % | 2000 | 49 → 29 % | 27 → 29 % | 0.40 → 0.52 s |
| 5 % | 4000 | 37 → 13 % | 10 → 12 % | 0.40 → 0.54 s |
| 5 % | 2000 | 70 → 66 % | 55 → 60 % | 0.40 → 0.57 s |
| 10 % | 4000 | 66 → 59 % | 49 → 54 % | 0.40 → 0.57 s |
| 20 % and more, or a user at 1000 | | over 90 % | over 85 % | |

The reply alone, with an echo of 0.5 to 50 % that becomes up to 4 times louder at once, slowly or back and forth, 3000 replies for each of 18 cases: up to 14 stopped themselves before, none now. In a hall with a reverberation of 1.7 s it was up to 173 and is now at most 16. Five times instead of four would make that 4, but miss more people.

**From one session to the next.** `EchoBook` keeps the share of the reply that came back and its loudest moment for at most eight places, for 30 days and only for the same phone build. A place is a fingerprint of the kind and name of the output, and the volume step. An output without a name of its own is not kept. The phone can lie somewhere else next time, so a remembered echo has to be exceeded eight times instead of four, and what the reply itself shows in its first moments counts at once when it is more. The first reply of the session replaces it. When a reply was stopped by words that were its own, or by nothing understandable, the entry is deleted and the session goes back to 1.52 s.

How often a first reply would stop itself, in 300 simulated replies for each number:

| Real echo | 0.5 % | 2 % | 5 % | 10 % | 20 % | 50 % |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Remembered right, or 2 or 4 times too low | 0 | 0 | 0 | 0 | 0 | 0 |
| 8 times too low | 0 | 0 | 0 | 0.3 % | 0.3 % | 0.3 % |

The price: with an echo of 2 % the user has to be twice as loud as with this session's own echo, or the long wait stays.

**Volume.** An echo from a louder step also counts for quieter ones, because it can only be too high. It is never scaled up: no measured pair of steps supports a number, steps differ between phones, and an echo canceller does not follow the volume evenly.

**Classic Bluetooth** looks the same to Android for headphones and loudspeakers. Headphones teach an echo of nearly nothing and then get the short wait like a speaker, once the phone has an echo canceller. Another device has another name, so it starts from nothing.

**The reply's own words.** The recognizer also gets the moment before the voice, so no first letter is lost. On a speaker that moment holds the end of our own reply, and a made-up echo turned "and is the sea blue too" into "Your store and is the sea blue too". Those pieces are now silence, from the first sound of the reply until 0.08 s before the voice that stopped it. What was recorded before the reply could be heard stays, and in a headset everything does. `Interruptions` still only compares the whole sentence with the reply: cutting equal words off its start would miss misheard ones like these, and could cut words the user really repeats.

**Early requests.** Once the microphone was silent for 0.48 s and the recognizer read everything, partial words need to stay the same for only 120 ms instead of 350 ms. The measured last change came 0.08 to 0.50 s after the last sound. In a simulation of these late changes (spread by 30 and 80 ms, with other changes before them) this asked 229 ms before the final words on average, and 6 % of the requests had incomplete words. The old rule gave 89 ms and 26 %. 0.40 s of silence gave 234 ms and 11 %, 0.52 s gave 185 ms and 1 %. While the user may still be talking only one early request is made, and the second is kept for the silence. A recognizer with its own microphone keeps the old times.

`QuickStartTest` runs the real gate, early requests, chat and ear on one clock, with recognizer times measured on an emulator with computer voices. Seconds from the last sound to the first sound of the reply, for a model that answers in:

| Request, before → after | 0.3 s | 0.6 s | 1.2 s |
| --- | ---: | ---: | ---: |
| English, short | 1.62 → 0.95 | 1.64 → 1.25 | 1.96 → 1.85 |
| English, with a pause | 1.63 → 0.87 | 1.65 → 1.37 | 1.97 → 1.97 |
| English, open (“write a poem…”) | 1.64 → 1.64 | 1.62 → 1.62 | 1.98 → 1.86 |
| Arabic, short | 1.69 → 1.07 | 1.71 → 1.32 | 2.15 → 1.92 |
| Arabic, with a pause | 1.67 → 1.28 | 1.67 → 1.60 | 2.19 → 2.20 |
| Arabic, open | 1.68 → 1.66 | 1.74 → 1.67 | 2.34 → 1.95 |

These are the times when the short wait is allowed. When it is not, only the earlier request helps, mostly with the slower model.

**Words that follow a pause.** The same test lets the user go on for one second after a complete question, with pauses from 0.68 to 1.6 s (120 runs for each model). With a headset nothing is lost, before and after. On a speaker with a known echo 15, 15 and 0 were lost before (0.3, 0.6 and 1.2 s), and none now. What changes is how they arrive: with the 0.3 s model 100 of the 120 stop a reply that has just begun and become the next request, instead of joining the first one (15 before with a headset). On a speaker the microphone opens again for the reply, assumed to take 0.16 s. The first moment of the words can be missing then, and a word of a quarter second can fall into it completely. That is not more often than before, but at other pauses.

**Not done:** the second half of a question gets no early request while the first half is being answered. That request would have to contain what the running step ends with, its answer or what was already read of it, and this is not known before it ends.

## Where the time goes on a real phone

**Settings → Advanced settings → Speed of the last request** shows the last 20 voice requests of this app run, in release builds too, and copies them as text. It holds numbers only: the last loud sound, the end of the sound, the final words, the request sent, the first text or tool call, the full answer, the first action, the first sound of the reply, the number of model steps, the token counts, and which route answered. Never words, labels, app names or screens. It is kept in memory, never sent and never saved.

- **Hearing you** runs from the last loud sound to the final words. The model's part starts at the final words, so an early request shows only what was still awaited. Times are those of the first model step and tokens are the sum of all steps.
- Token counts and the first sign of an answer exist only for the Responses API (a ChatGPT plan and GPT-6 with a key).
- With a recognizer that uses its own microphone the last loud sound is not known, so times start where that recognizer reported the end. Gemini Live sessions are not included.

## Send less, think as hard as needed

Every chat step used to send a screenshot and ask for low reasoning effort. Now each step decides.

**Picture.** `PictureRule` sends one when the element list is poor (fewer than three named elements, controls without words, a web page, map, camera, video or a large image without a description), when the user asks how something looks or what is shown, after a failed, stale or repeated step, and when the model calls `screen(picture=true)`. Otherwise the step is text only. The instructions say so, and a picture that could not be taken is reported to the model. A list that does not name everything ends with one fixed line. Recorded requests keep their picture, because the app does not know the words. Gemini Live and long tasks are unchanged.

**Effort.** A request starts at `low`. It rises to `medium` for the rest of the request after a failed or stale step, after the same step with the same screen, or at once for three or more parts or a comparison. Changing `reasoning.effort` itself can rewrite the start of the prompt and lose the cache, so on GPT-6 and later the app adds a [`configuration_update`](https://developers.openai.com/api/docs/guides/reasoning#change-reasoning-mid-conversation) before a user message, as documented. The plan's documentation does not mention this item. If it is refused, the request is repeated once with `medium` for the whole request, and that is remembered. The user's **deep thinking** setting still means `medium` from the start. Gemini and Claude keep their fixed level.

**Last step.** The model can mark one command as the end of the request (`finishes`). The app ends the turn without another request only when it confirmed the result itself: the opened app is in front, a Settings page replaced the old screen, the flashlight or volume was read back, or the same switch now shows the other state. A question, more parts than steps, or anything unconfirmed goes back to the model. Several commands in the last reply end the turn too, when the app confirmed each of them by itself. Its words for all of them are then the answer.

| Task (fake model, `LighterStepsTest`) | Requests before | Now |
| --- | ---: | ---: |
| Dark mode on and volume 20 | 2 | 1 |
| Volume 20 and open an app | 2 | 1 |
| Open YouTube and search in it | 2 | 1 |
| Two switches on the open page | 2 | 1 |
| A Settings page, then two switches on it | 3 | 2 |
| Open YouTube, search, play the first | 3 | 3, or 2 with the sound |

The app cannot prove a plain press or typed words, so a reply with one of them goes back to the model as before. The saving needs a model that sends the commands together and marks them as the end.

**Playback.** A last press in a music or video app is proved by the sound (`PlayProof`): nothing could be heard right before it, then the media stream is active for 0.6 s within 3 s, the media volume is above zero, our own voice is silent, the same app is in front and the page shows no new ad label. Android does not tell apps who plays, so this proves only that something plays, and the reply says only that, with the pressed title. Anything else goes on with the model, which then gets the page as it is after the wait. "Play … on YouTube" used to end at the results. Now the phone opens them and the model presses one.

| Request (fake model, `PlaybackTest`) | Requests before | Now |
| --- | ---: | ---: |
| "Play X on YouTube", "شغل X في اليوتيوب" | 0, only the results opened. Playing one took a second sentence and 2 requests | 1, and it plays |
| The same in words only the model understands | 3 | 2 |
| "Open YouTube, search for X, play the first" | 3 | 2 |
| "Play X on Spotify" | 0, start not confirmed | 0, start confirmed by the sound |

`TypicalRequestsBenchmark` runs five requests through the real chat, request builder and HTTP client against a local fake server, with `gpt-6.1-terra`. Phone, pictures (75 kB) and model replies are synthetic. Before is commit 1147e24.

| Request, before → after | Model requests | Sent | Pictures | Reusable text | Local time |
| --- | ---: | ---: | ---: | ---: | ---: |
| Open an app and tap a row | 3 → 3 | 346 → 47 kB | 3 → 0 | 27,986 of 44,333 → 29,390 of 46,276 | 17.2 → 7.9 ms |
| Change a setting | 3 → 2 | 346 → 30 kB | 3 → 0 | 27,951 of 44,393 → 13,913 of 29,355 | 14.6 → 3.9 ms |
| Search inside an app | 3 → 3 | 346 → 47 kB | 3 → 0 | 27,879 of 44,153 → 29,283 of 46,096 | 14.4 → 5.7 ms |
| Ask what is on the screen | 1 → 1 | 114 → 114 kB | 1 → 1 | 0 of 13,200 → 0 of 14,010 | 5.4 → 6.2 ms |
| Five step task | 6 → 6 | 706 → 107 kB | 6 → 0 | 81,283 of 102,164 → 84,253 of 105,404 | 35.3 → 13.2 ms |

Text is in characters and summed over the request. Local time is the median of three runs on a PC and leaves out the screenshot and its JPEG, about 90 ms per picture on the emulator (see the table of parts below). **Provider time was not measured**, and the fake model marks its last step and never needs a picture, so a real one may ask for more. "Change a setting" reuses less because it sends one request less.

**Kept as it was.** The picture stays 720 px wide with `detail: auto`. OpenAI documents sizes for `gpt-6-astra` but not for `gpt-6.1-terra`. By that table a 720 × 1600 picture costs about 1,380 tokens, and `low` about 154, but `low` shrinks it to about 230 px wide, too small for Arabic labels. `none` is not used: the guide advises it only for tasks without reasoning or chains of tool calls, and the app cannot know before a request that only the closing sentence is left.

Run it with `./gradlew testDebugUnitTest --tests '*TypicalRequestsBenchmark' -i`.

## Early requests and the delay a person feels

`tools/speech_timing.py` puts synthetic words where a recognizer delivers them, so partial words reach the real early request. A local server answers for the model. **Speech recognition and the provider's own time are not included**, so a real request takes longer.

Run `early` in control mode, `private` with Preview only and again with Jusvoq fixture as the only app, and `visible` in control mode. Start the emulator fresh with `-no-snapshot-load` for `visible`: after two hours of tests the same Settings page took 5 to 9 seconds to open even by hand, against 0.2 seconds after a fresh start.

### Early requests

The server's first answer opens About phone and its second one opens Display, so the page in front shows which answer was used. In half of the trials the early answer had already arrived, in the other half it was still on its way (a correction always came before the answer). English and Arabic, 20 trials each.

| Case | Passed | What had to happen |
| --- | ---: | --- |
| Final words unchanged | 40/40 | The prepared answer is used, with no second request |
| Only the final words differ | 40/40 | The early answer is dropped, one new request |
| The partial words change | 40/40 | The first early request is dropped, the second one is used |
| Corrected before the answer | 40/40 | Only the corrected request acts |
| Mute, stop, call ended | 120/120 | No tool runs and a running request is cancelled |
| Another window in front | 40/40 | The early answer is dropped, one new request |
| Preview only, one app only | 80/80 | Nothing is sent before the final words |

No tool ran before the final words in any of the 400 trials.

### From the final words to the page

All times come from one device clock. Pixel 9 Pro emulator, API 37, debug build of 3b42720 with these test hooks, vision on. One warm-up, then 30 trials per row. No failures. The target app was already running. Other programs were using the computer during most rows, so read these as an upper range for this emulator, not as a phone's speed.

| Milliseconds, p50 / p95 | First action | First visible change | Right page verified | Step returned |
| --- | ---: | ---: | ---: | ---: |
| Open an app, English | 2 / 4 | 202 / 263 | 206 / 264 | 824 / 873 |
| Open an app, Arabic | 2 / 4 | 176 / 263 | 179 / 266 | 810 / 895 |
| Settings page, English | 2 / 2 | 547 / 676 | 552 / 681 | 910 / 1154 |
| Settings page, Arabic | 2 / 4 | 591 / 914 | 604 / 922 | 1044 / 1255 |
| One model step, English | 178 / 273 | 1182 / 1725 | 1183 / 1729 | 1351 / 1932 |
| One model step, Arabic | 225 / 273 | 1312 / 1819 | 1313 / 1827 | 1551 / 1982 |

- **First visible change** is the first readable content of the target app that differs from before, as an accessibility service sees it. For the opened app, its first frame was submitted about 40 ms earlier (p50 162 and 143 ms).
- **Right page verified** is the first time a label of that page is visible. **Step returned** is the end of the app's own step, including the wait for a quiet screen.
- The flashlight and the volume are left out, because they may change nothing on the screen.
- The model step opens the same page as the Settings rows. Its server adds no delay.
- In 2 of the 60 Settings trials the step returned before the page was visible. The app waits 500 ms for a first sign of change, and a slower page is still loading then. The next section has the fix.
- The model step seems slower even after its first action here. It is not: these rows were measured last, on an emulator that had slowed down.

### The same page by both routes

`python tools/speech_timing.py routes` opens the Settings page by the local shortcut and by one model step in turn, so neither gets the fresher emulator. Two runs of 30 pairs, same emulator, other programs running. From the first action to the first visible change, p50 was 429 ms by the shortcut and 387 ms by the model step in one run, and 494 and 501 ms in the other. The model step costs nothing extra there.

With a server that answers at once, the time before the first action of a model step was (p50 of the two runs):

| Part | Time |
| --- | ---: |
| Read the screen | 4 ms |
| Android's screenshot, with one copy | 53 and 67 ms |
| Scale it and make the JPEG | 33 and 24 ms |
| Build the request | 2 ms |
| Send it, get the answer and read it | 7 ms |

### A page that is slow to appear

After 500 ms without a sign of change the step used to end, and the model could be given the screen of the app it had just left. Now, when a Settings page was requested from another app, the step also waits while that app is still in front, for at most 3 seconds after the launch. It asks once when the page is already there.

| Screen the model got after its step | Before | After |
| --- | ---: | ---: |
| Slowed or worn-out emulator | 51 of 124 from the right page | 124 of 124 |
| Fresh emulator | 62 of 62 | 62 of 62 |

Every other screen was still the previous app's or unreadable. On a fresh emulator the usual step is not slower. Two runs of 30 pairs per version, in the order after, before, before, after:

| Step returned, p50 / p95 in ms | Before | After |
| --- | ---: | ---: |
| Local shortcut | 758 / 1147 and 635 / 1429 | 758 / 1027 and 796 / 984 |
| Model step | 895 / 1202 and 1007 / 1670 | 760 / 1259 and 1050 / 1324 |

When a page really is slow, the step now takes as long as the page. With the emulator slowed on purpose, the local shortcut returned after 1047 ms instead of 528 ms (p50), and the model step after 2140 ms instead of 1998 ms.

## Next measurements

- [#75](https://github.com/iiDon/Jusvoq/issues/75) Repeat the visible delay on a real phone with **Speed of the last request**, check that real pauses in Arabic are not cut off, and measure cold starts separately.
- [#6](https://github.com/iiDon/Jusvoq/issues/6) Replay equivalent Arabic and English goals with identical starting screens for each model. Include an explicit request, a correction, a duplicate label, a missing target and an interruption. Score the final state, unnecessary tool calls and unwanted actions separately.
- [#10](https://github.com/iiDon/Jusvoq/issues/10) Compare adapters using the same scenarios. Record provider, model and transport. Keep untested combinations explicit. Store aggregate timings only, with no screen contents, audio, credentials or contact names.

## Waits inside one step

A sleep is replaced only where an event or a cheap read says the same thing sooner. The upper limits did not change. These values come from the code and from tests with a virtual clock, not from a phone.

| Wait | Before | After | Why it is safe |
| --- | --- | --- | --- |
| Press of a shipped or learned way, before its runner looks | 250 to 1800 ms quiet screen | none | The runner itself waits for the next page or the new state. It stays while a permission prompt is still possible. |
| Proof of a switch that only the page shows | one look after the quiet screen | the new state for 250 ms | A switch that jumps and falls back is no success. |
| State after the press | every 120 ms | every 60 ms | Still Android's own state. |
| Page with a constantly moving part | up to 1800 ms | about 625 ms | At most three moving texts on a page that is mostly still. A control that moves, a list or a loading page still waits. |
| Before a tap at a place on the screen | none | 0 ms when nothing changed for 150 ms and the window has the focus, else until the page held still for 100 ms, at most 600 ms | Such a tap hits whatever is there when it lands. A press on an element goes to that element and does not wait. |
| Empty page, `look()` | 250 ms, five times | next change, at most 250 ms, 1250 ms in all | Same limit. |
| Name not there yet, `named()` | 150 ms | next change, at most 150 ms | Same limits for the exact and the similar name. |
| App content after a launch | 100 ms | next change, at most 100 ms | The prompt windows still count from the content that was seen. |
| Text field, search results, screen for the model | 100, 150, 120 ms | next change, at most the same | Same limits. |
| Second try when a row's summary loaded | 160 ms | until the page holds still, at most 160 ms | Every check runs again. |
| Row that the page built anew between the look and the press | none, left to the model | until the page holds still, at most 160 ms, only then | Nothing was sent, so the only row with the same title, state and kind is checked from the start and pressed once. Android 11's Wi-Fi panel does this. |

Not shortened: the 50 ms after the call island stops taking touches and the 250 ms before a further Back, because no event says when Android applied them, and the prompt guards. A press without a visible result is never repeated: a slow one looks the same, and a second press could undo a switch or open a page twice. Only when the last check stopped a press before it was sent does the model hear that nothing was pressed and that it may do it.

Bluetooth passes two pages on Android's own Settings. The first one is opened with `FLAG_ACTIVITY_NO_HISTORY`, so it is gone once the next page is open and one Back less leads to the user's app.

## Reading a reply from its first sentence

A chat reply used to be read when all of it had arrived. On the Responses routes (HTTP and WebSocket) the voice now starts with the first complete sentence.

**What allows it.** Text before a tool call could claim something that has not happened. So only a message whose first event, [`response.output_item.added`](https://developers.openai.com/api/reference/resources/responses/streaming-events), already has `phase: "final_answer"` is read early. OpenAI documents `commentary` for notes before tool calls and `final_answer` for [the completed answer](https://developers.openai.com/api/docs/guides/reasoning#phase-parameter). The field is optional and OpenAI's example of that event does not show it. Without it the reply is read at its end, as before. The documentation does not say in words that no tool call can follow a final answer. If one does, the voice stops at once and the history says that the reply broke off.

- A request made while the user still speaks only collects its answer. When the final words take it over, after the same checks as before (same words, window, screen and history, not too old), it is read by the same rules from the first sentence that is there. Until then nothing of it is spoken, shown or kept.
- Not for a private session, quiet or silent replies, or while the user may still be talking.
- A correction, a stop, a touch, a mute, a phone call, a failed stream or `[silent]` later in the text stops the voice. Nothing more of that reply is read. New words also end the request, so the user does not wait for the rest. The history keeps only what was heard, marked as cut short. If the stream had finished, it keeps the whole reply with that mark.
- All parts are one reading. A late part is waited for in silence with the microphone closed, and the check for the app's own voice knows every word given to the engine so far.
- A part ends at `.`, `!`, `?`, `؟` or a new line when something follows it. Numbers, abbreviations, links, list numbers and open brackets do not end one. Citation marks and links are cleaned over the whole text so far. Once a list of sources may have begun, the rest waits for the end.

Simulated with a virtual clock at 60 tokens a second, four characters each, the first word comes earlier by 0 ms for one sentence, about 0.5 s for three and about 1.1 s for six. **No live model or phone was measured.**

## What proves a learned step

A press is learned only when the screen shows that it opened something. The first proof that applies is used, and a repeat needs the same one.

| Proof | Rule | Not enough |
| --- | --- | --- |
| Selected tab | Not selected before, the only selected one of its bar afterwards, and something beside the tabs changed | A tab that only lights up, the same name in another bar, a tab that was open already |
| Name of the page | Another pane title, heading near the top or window title than before | The same title, such as "YouTube" on every page |
| Layout of the page | Other resource names of its large parts than before | No names on one of the two pages, a name that is there twice, or one that holds every page |

- A bar is two to seven controls side by side with exactly one selected, outside anything that scrolls. Chips, stories and lists hold the user's own things and cannot be told from tabs there.
- Counts and notes behind the name of a tab ("Inbox, 3 new") are ignored.
- A tab can be pressed from any other tab of the same bar. Any other step also needs the tab it was learned on, because the pages can look alike.
- What differs between the two learning runs, such as a heading that is the title of a video, is dropped. If no proof is left, the task is not learned.
- Names of pages, layouts and selected tabs are kept only as fingerprints. The exact name of what was pressed is still kept, encrypted on the phone.

Debug builds write to the log tag `JusvoqWays` why a run taught nothing, such as `not learned: NO_PROOF after 3 steps, last CLICK`. These are codes, never words of the user or the screen.

## Long lists

A search by name used to stop after six screens, about 70 names. Now it goes on while the list shows new names, for about 8 seconds. That is a choice, not a measurement: about as long as somebody watches a list move without wondering what is wrong. A stop, a touch or a correction ends it before the next step.

| List | How it is searched |
| --- | --- |
| Offers Android's "scroll to position", as current versions of `RecyclerView` do | Straight from screen to screen, also to the part above the start |
| The same, and sorted | The end first, then the middle of what is left, until the place of the name is on the screen |
| Anything else, such as `ListView` and Compose | Page by page. When it is at its end already, upwards |

**When an order is believed.** At least 12 rows must stand in rising order without one that contradicts, and any contradiction above only counts as another section, such as favourites. Names are compared only by letters that every sorting agrees on. Accents, digits, signs, spaces against letters, ة, ى, ؤ and ئ, and a leading "ال" or "The" give no answer, and then the search goes on. A page by page search also looks at six screens first, so it never sees less than before, and needs 24 rows in order.

**The letter of a group in the row of its first name.** An older Google Contacts reads "D · Diana Dixon" for the first name under D. `RowHeadings` decides by the rest of the same list: a first part of one letter or a sign such as ★ or # is a heading when the row has one part more than the others, the name begins with that letter (any of its words, for lists sorted by the last name), and two groups show this. Then the name is the title. One such row alone can also be somebody saved as "D". It is found by both names, no name presses it, and the model gets its number. "X · last message" among chats stays X. A sorted list only proves that a name is missing when no row in doubt stands where the name would be. After a page built its rows anew, and in remembered steps, such a row counts with its name, never with its letter alone.

**Rows without their names yet.** Some apps show "…", or one and the same text in most rows, while a list loads. Such a screen gets up to 0.6 s, a list that can jump gets a second look at those rows at the end, and they never prove an order. When some stay like that the result says how many, and never "the whole list". After two waits for nothing the search goes on without waiting, because a call log can also show one name in most rows.

**A page with its own search.** On a device a page of Contacts took 0.65 to 0.7 s, so a name near the end of 300 needed two searches and 17 s, and the app's own search needs one step. When a list cannot jump, says how many names it has, and the pace of its second screen shows that the rest does not fit into the 8 seconds, the search stops there and names that search field. It goes on when the order is proven and the name is close: between the rows seen, or with the last letter seen or the next one. When the model searches the same page again within a minute, it goes on as before.

**What a miss tells the model.** How much was searched and why it stopped, and the page's own search field or button when it has one. Nothing is typed by itself. After the time is over, the same search goes on from there.

**The way back** to a similar name, or to the start when there is none, is one step where the list takes a position. Without that it goes back over at most six screens, and otherwise says how far up the name is.

Simulated, with 12 names on a screen and an assumed 0.45 s for a page and 0.1 s for a step to a position. **Nothing here was measured on a phone.**

| Names | Wanted name | Six screens, before | By pages | To positions, unsorted | To positions, sorted |
| ---: | --- | --- | --- | --- | --- |
| 30 | last | found, 0.9 s | found, 0.9 s | found, 0.1 s | found, on the first screen |
| 30 | missing | certain, 0.9 s | certain, 0.9 s | certain, 0.3 s | certain, 0.3 s |
| 200 | last | not reached, 2.8 s | found, 8.3 s | found, 0.1 s | found, 0.6 s |
| 200 | missing | not certain, 2.8 s | not certain, 8.3 s | certain, 1.9 s | certain, 0.3 s |
| 1000 | last | not reached, 2.8 s | not reached, 8.3 s | found, 0.1 s | found, 0.9 s |
| 1000 | missing | not certain, 2.8 s | not certain, 8.3 s | not certain, 8 s | certain, 0.9 s |

"Last" is the last name of the unsorted list, which stands elsewhere in the sorted one. It is found at once because the end is looked at first. A name in the middle of an unsorted list takes up to the time of a missing one.

## A touch of the user that Android drops

A touch by the user stops a running task. In device runs on Android 17, 7 of 48 touches at a page change did not. These were the user's touches, never presses by Jusvoq, as an earlier version of this page assumed.

**Why.** Jusvoq learns of a touch from `ACTION_OUTSIDE` on the call island. While one page replaces another, there can be a moment without any window under the finger. Android's [input dispatcher](https://android.googlesource.com/platform/frameworks/native/+/refs/heads/main/services/inputflinger/dispatcher/InputDispatcher.cpp) then drops the touch ("no touchable window"), and it tells no other window either: in the current source the search for outside windows gives nothing without a touched one, and Android 11 and 16 stop before they send it. No app gets this touch, so no click, scroll or new page follows from it.

**What was looked at:**

| Signal | Why not |
| --- | --- |
| `ACTION_OUTSIDE` on another window | The same dispatcher drops it |
| Clicks, scrolls or pages that Jusvoq did not cause | A dropped touch causes none |
| `TYPE_TOUCH_INTERACTION_START`, touch controllers | Only with touch exploration, which changes how every touch works |
| `setMotionEventSources` | Takes the touches away from the apps |
| `setObservedMotionEventSources` | A hidden test API |
| A window over the whole screen | Takes the user's touches |

So nothing was changed. A second touch, once the new page is there, stops the task. So does saying "stop", and three quick presses of volume down end the session.
