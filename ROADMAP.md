# Android roadmap

[Issues](https://github.com/iiDon/Jusvoq/issues) · [Milestones](https://github.com/iiDon/Jusvoq/milestones) · [Maintainer board](https://github.com/users/iiDon/projects/4) · [Contributing](CONTRIBUTING.md)

Jusvoq aims to help someone finish a phone task with a short spoken request. Keep the primary flow to one call button, preserve the choice between guidance and control, and keep providers directly connected to the device. The public issues below carry status and acceptance criteria. The project board is a working view for maintainers.

## Product priorities

1. **Speed.** Measure the time to the first correct visible action and to completion. Count model requests separately. Prefer local work for complete, unambiguous commands.
2. **Task accuracy.** Check the destination and outcome. Keep a correction, refusal, duplicate match or stale screen from causing an unintended action. A faster wrong action fails the run.

The [measurement plan](docs/speed-and-accuracy.md) separates tool benchmarks, device behavior and live model evaluations.

## 1 · Alpha 3

[Milestone](https://github.com/iiDon/Jusvoq/milestone/1) · Baseline [Alpha 2](https://github.com/iiDon/Jusvoq/releases/tag/v0.2.0-alpha02)

| Track | Deliverable | Evidence |
| --- | --- | --- |
| Performance | [#1 Measure tool latency](https://github.com/iiDon/Jusvoq/issues/1) | Session-scoped aggregates, deterministic timing tests, no user content in logs |
| Conversation | [#2 Repeat a scroll safely](https://github.com/iiDon/Jusvoq/issues/2) | English and Arabic follow-ups, app switch, expiry, cancellation and ambiguous requests |
| Call UI | [#3 Remove the duplicate timer](https://github.com/iiDon/Jusvoq/issues/3) | Foreground, app switch and return in both directions, mute and stop remain reachable |
| Collaboration | [#4 Publish the workflow](https://github.com/iiDon/Jusvoq/issues/4) | Linked issues, templates and documented review process |
| Launcher | [#18 Increase icon padding](https://github.com/iiDon/Jusvoq/issues/18) | Standard and themed icons under circle and squircle masks, unchanged splash and in-call artwork |
| Model setup | [#19 Choose models by provider and role](https://github.com/iiDon/Jusvoq/issues/19) | English and Arabic choices, provider switching, saved profiles and custom IDs |
| Distribution | [#5 Verify a signed update](https://github.com/iiDon/Jusvoq/issues/5) | Integrated tests, retained profile, matching signing identity and download checksum |

Package the release only after review and integration. Reopen a defect if the signed app behaves differently from the test build.

## 2 · Model behavior and latency

[Validation milestone](https://github.com/iiDon/Jusvoq/milestone/2)

1. [#6 Establish a bilingual Gemini baseline](https://github.com/iiDon/Jusvoq/issues/6) after #1. Evaluate tool choice, destination, visible guidance, correction, refusal and verified completion separately. Separate provider time from Android execution. Publish the device, model, network, sample count and failure rate with each timing comparison.
2. [#7 Prepare context during speech](https://github.com/iiDon/Jusvoq/issues/7) after #6. A partial transcript may be revised. Run no phone actions until the request is final. Compare the same scenarios before and after this change.
3. [#10 Check provider parity](https://github.com/iiDon/Jusvoq/issues/10). Exercise mixed languages, tool arguments, unsupported capabilities, streamed responses, interruptions and reconnects. Track fixture results separately from live accounts.

Reject a latency improvement that introduces unintended actions, duplicate submissions or missed stops. [Freefall](https://github.com/walidboulanouar/freefall) is a reference for interaction patterns. Android results require their own measurements.

## 3 · Privacy and control

- [#8 Limit a session to one app](https://github.com/iiDon/Jusvoq/issues/8). Restrict both screen images and accessibility text. Block action on an uncertain target and explain the pause. Cover notifications, keyboards and transitions before enabling the option.
- [#9 Preview a plan](https://github.com/iiDon/Jusvoq/issues/9). Show what would happen without touching the device or saving a preference. Execution needs a new request and current evidence.

Both features belong in advanced settings. Validate them in isolation and together with guidance, drawing disabled, screenshots disabled and silent replies.

## 4 · Device coverage and release decision

- [#11 Hardware matrix](https://github.com/iiDon/Jusvoq/issues/11) includes Google, Samsung, OnePlus and Xiaomi. Record permission paths, call interruption, Bluetooth routing, screen lock and background restrictions by OS version. Leave uncovered combinations marked untested.
- [#12 Accessibility and localization](https://github.com/iiDon/Jusvoq/issues/12) follows #3. Check TalkBack, large text, reduced motion, dark and light themes, profiles, compact windows and rotation with Arabic and English UI.
- [#13 Release candidate review](https://github.com/iiDon/Jusvoq/issues/13) follows #6–#12. Track test evidence and unresolved limitations in the [release review](docs/release-review.md). Block release for unintended actions, disclosure of private information, broken stop controls or a failed upgrade. Publish the signed APK and checksum only after verifying the downloaded artifact.

## 5 · Everyday use

[Android quality and polish](https://github.com/iiDon/Jusvoq/milestone/3) is the next product milestone. The owner of each linked issue records the tested build, device, locale and outcome in its pull request. The reviewer checks the evidence and records any remaining gaps on the issue.

| Priority | Workstream | Acceptance evidence |
| --- | --- | --- |
| P0 | [#71 Confirm memory deletion and clarify retention](https://github.com/iiDon/Jusvoq/issues/71) | Cancel, Back and turning off memory preserve stored data. Only explicit confirmation erases it. Check across a restart. |
| P1 | [#72 Keep streaming captions readable while scrolling](https://github.com/iiDon/Jusvoq/issues/72) | Keep the reader’s position for 30 incoming updates. Verify returning to live captions in both languages. |
| P1 | [#73 Separate microphone setup from optional notifications](https://github.com/iiDon/Jusvoq/issues/73) | Notification denial leaves the call usable. Recovery from microphone denial refreshes readiness. |
| P1 | [#74 Validate visual consistency and real pointer targeting](https://github.com/iiDon/Jusvoq/issues/74) | Compare synthetic captures for setup, call, profiles, settings and errors. The native pointer must mark only the intended row, with no marks when disabled. |
| P1 | [#75 Measure first visible action and launch delay](https://github.com/iiDon/Jusvoq/issues/75) | Time the first visible action separately from screen reads and provider responses. Track mistakes and cancellations alongside latency. |

### Proposed performance targets

These are acceptance targets. No live speed result is implied. Compare the same build variants, devices, network and input set. Record failures separately and publish sample counts, p50 and p95.

- Run 30 warm launches per mode. Keep additional p95 delay below 150 ms when permission handling finds no prompt.
- Aim for 250 ms p95 from final transcript to local navigation dispatch. Record visible movement and verified completion separately.
- Run 100 Arabic and English correction and cancellation cases. Any action before final input, after cancellation or outside the granted scope blocks promotion.

## 6 · Stable release gates

[Stable release gates](https://github.com/iiDon/Jusvoq/milestone/4) feeds the [release review](https://github.com/iiDon/Jusvoq/issues/13). Keep a release in alpha while critical evidence is missing.

| Owner | Required evidence |
| --- | --- |
| Privacy | [#76 Exercise privacy boundaries through chat adapters](https://github.com/iiDon/Jusvoq/issues/76). No forbidden data, screenshots, writes or actions in local fixtures across app switches and reconnects. |
| Release engineering | [#77 Verify signed artifacts and backup exclusions](https://github.com/iiDon/Jusvoq/issues/77). Verify the downloaded APK, signer continuity, upgrade, backup exclusions and a signed forward recovery. |
| Call lifecycle | [#78 Cancel pending hang-up when the request changes](https://github.com/iiDon/Jusvoq/issues/78). A late callback cannot terminate a corrected request or a replacement call. Explicit stop always works. |
| Test infrastructure | [#79 Require offline fixture tests and track Android lint debt](https://github.com/iiDon/Jusvoq/issues/79). Require offline Python tests, Android unit tests, lint and release assembly in protected branch checks. Review any new warning. |

### Minimum validation matrix

- **Every pull request** runs offline checks. Add a regression case for each fixed defect. Attach synthetic screenshots for visual changes and a device trace for interaction changes. Keep credentials, screen text and recordings from personal devices out of artifacts.
- **Every candidate** exercises fresh install and signed upgrade, Arabic and English, RTL and LTR, compact and landscape, light and dark, 100% and 200% font sizes, reduced motion and TalkBack. Include voice, captions and silent calls, interruption, reconnect and manual stop.
- **Before stable** cover Android 11, Android 13 and the latest tested Android version. Record physical Pixel, Samsung and OnePlus permission and audio routing results separately from emulator tests. Record each live provider, model and untested route in the [provider matrix](docs/provider-validation.md).
- **Stop promotion** on a crash in a primary flow, unintended action, private data exposure, failed stop, lost settings, failed upgrade or signature mismatch. Link a reproducer, fix and passing retest before resuming. Record lesser issues with an owner and follow-up milestone.

## Tracking

Each issue describes one outcome and its acceptance checks. Move it from **Todo** to **In Progress** when a branch starts. Keep it there during review. Mark **Done** only after merge and verification, or after attaching evidence for a validation-only task. Record newly found regressions as linked issues.
