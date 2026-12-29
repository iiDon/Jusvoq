# Android roadmap

[Issues](https://github.com/iiDon/Jusvoq/issues) · [Milestones](https://github.com/iiDon/Jusvoq/milestones) · [Maintainer board](https://github.com/users/iiDon/projects/4) · [Contributing](CONTRIBUTING.md)

Jusvoq aims to help someone finish a phone task with a short spoken request. Keep the primary flow to one call button, preserve the choice between guidance and control, and keep providers directly connected to the device. The public issues below carry status and acceptance criteria. The project board is a working view for maintainers.

## Product priorities

1. **Speed.** Measure the time to the first correct visible action and to completion. Count model requests separately. Prefer local work for complete, unambiguous commands.
2. **Task accuracy.** Check the destination and outcome. Keep a correction, refusal, duplicate match or stale screen from causing an unintended action. A faster wrong action fails the run.

The [measurement plan](docs/speed-and-accuracy.md) separates tool benchmarks, device behavior and live model evaluations.

## 1 · Where the app is now

[Releases](https://github.com/iiDon/Jusvoq/releases) are alphas. [Alpha 3](https://github.com/iiDon/Jusvoq/milestone/1) set the baseline for measuring, repeating a scroll safely, model setup and signed updates. Later alphas added:

- sign-in with a ChatGPT plan, web search on that plan, and Gemini Live calls that can hand long tasks to it
- clear requests that run or are answered on the phone without a model
- one quiet microphone, interrupting a spoken reply, and a choice of reply voice and speed
- starting from the assistant key, a Quick Settings tile or the app icon
- sessions limited to one app or to a preview, and TalkBack, large text and landscape layouts

The [release review](docs/release-review.md) says what each release proves and what it does not. The [device matrix](docs/device-matrix.md) lists what ran on which device.

## 2 · Model behavior and latency

[Validation milestone](https://github.com/iiDon/Jusvoq/milestone/2)

1. [#6 Evaluate models in both languages](https://github.com/iiDon/Jusvoq/issues/6). Evaluate tool choice, destination, visible guidance, correction, refusal and verified completion separately, for Gemini Live and for chat models that send several steps in one reply. Separate provider time from Android execution. Publish the device, model, network, sample count and failure rate with each timing comparison. A live run needs an API key.
2. [#7 Prepare during speech](https://github.com/iiDon/Jusvoq/issues/7). Shortcuts are prepared on the phone only. For chat models, unfinished words and the current screen may go to the provider early, never in one-app or preview sessions. No phone action runs until the request is final.
3. [#10 Check provider parity](https://github.com/iiDon/Jusvoq/issues/10). Exercise mixed languages, tool arguments, unsupported capabilities, streamed responses, interruptions and reconnects. Track fixture results separately from live accounts.
4. [#75 Measure the delay a user feels](https://github.com/iiDon/Jusvoq/issues/75), from the final words to the first visible change and to the verified result, on one clock.

Reject a latency improvement that introduces unintended actions, duplicate submissions or missed stops. Every result needs its own measurement on Android.

## 3 · Privacy and control

- **One app only** ([#8](https://github.com/iiDon/Jusvoq/issues/8), done). Restricts screen images, accessibility text and actions to the chosen app, and drops a request when the target is uncertain.
- **Preview only** ([#9](https://github.com/iiDon/Jusvoq/issues/9), done). Shows what would happen without touching the device or saving a preference.

Both are in advanced settings. Every new shortcut, provider feature or early request must be refused in these sessions or proven to keep their limits.

## 4 · Device coverage and release decision

- [#11 Hardware matrix](https://github.com/iiDon/Jusvoq/issues/11) includes Google, Samsung, OnePlus and Xiaomi. Record permission paths, call interruption, Bluetooth routing, screen lock and background restrictions by OS version in the [device matrix](docs/device-matrix.md). Leave uncovered combinations marked untested.
- [#12 Accessibility and localization](https://github.com/iiDon/Jusvoq/issues/12) passed on an emulator. Spoken TalkBack and physical phones are part of #11.
- [#13 Release candidate review](https://github.com/iiDon/Jusvoq/issues/13) follows the other open issues. Track test evidence and unresolved limitations in the [release review](docs/release-review.md). Block release for unintended actions, disclosure of private information, broken stop controls or a failed upgrade. Publish the signed APK and checksum only after verifying the downloaded artifact.

## 5 · Everyday use

Memory deletion ([#71](https://github.com/iiDon/Jusvoq/issues/71)), readable captions ([#72](https://github.com/iiDon/Jusvoq/issues/72)) and microphone setup ([#73](https://github.com/iiDon/Jusvoq/issues/73)) are done. Open in [Android quality and polish](https://github.com/iiDon/Jusvoq/milestone/3):

| Priority | Workstream | Acceptance evidence |
| --- | --- | --- |
| P1 | [#74 Validate visual consistency and real pointer targeting](https://github.com/iiDon/Jusvoq/issues/74) | A set of synthetic captures for setup, call, profiles and errors, in light and dark, both languages and large text. Settings blocks screenshots, so its layout is checked through the accessibility tree. |
| P1 | [#75 Measure first visible action and launch delay](https://github.com/iiDon/Jusvoq/issues/75) | Time the first visible action separately from screen reads and provider responses. Track mistakes and cancellations alongside latency. |

### Proposed performance targets

These are acceptance targets. No live speed result is implied. Compare the same build variants, devices, network and input set. Record failures separately and publish sample counts, p50 and p95.

- Run 30 warm launches per mode. Keep additional p95 delay below 150 ms when permission handling finds no prompt.
- Aim for 250 ms p95 from final transcript to local navigation dispatch. Record visible movement and verified completion separately.
- Run 100 Arabic and English correction and cancellation cases. Any action before final input, after cancellation or outside the granted scope blocks promotion.

## 6 · Stable release gates

[Stable release gates](https://github.com/iiDon/Jusvoq/milestone/4) feeds the [release review](https://github.com/iiDon/Jusvoq/issues/13). Its work on privacy through chat adapters ([#76](https://github.com/iiDon/Jusvoq/issues/76)), signed artifacts and backups ([#77](https://github.com/iiDon/Jusvoq/issues/77)), pending hang-ups ([#78](https://github.com/iiDon/Jusvoq/issues/78)) and required offline checks ([#79](https://github.com/iiDon/Jusvoq/issues/79)) is done. Repeat those checks for every candidate. Keep a release in alpha while critical evidence is missing, above all from physical phones and live accounts.

### Minimum validation matrix

- **Every pull request** runs offline checks. Add a regression case for each fixed defect. Attach synthetic screenshots for visual changes and a device trace for interaction changes. Keep credentials, screen text and recordings from personal devices out of artifacts.
- **Every candidate** exercises fresh install and signed upgrade, Arabic and English, RTL and LTR, compact and landscape, light and dark, 100% and 200% font sizes, reduced motion and TalkBack. Include voice, captions and silent calls, interruption, reconnect and manual stop.
- **Before stable** cover Android 11, Android 13 and the latest tested Android version. Record physical Pixel, Samsung and OnePlus permission and audio routing results separately from emulator tests. Record each live provider, model and untested route in the [provider matrix](docs/provider-validation.md).
- **Stop promotion** on a crash in a primary flow, unintended action, private data exposure, failed stop, lost settings, failed upgrade or signature mismatch. Link a reproducer, fix and passing retest before resuming. Record lesser issues with an owner and follow-up milestone.

## Tracking

Each issue describes one outcome and its acceptance checks. Move it from **Todo** to **In Progress** when a branch starts. Keep it there during review. Mark **Done** only after merge and verification, or after attaching evidence for a validation-only task. Record newly found regressions as linked issues.
