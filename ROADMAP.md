# Android roadmap

[Issues](https://github.com/iiDon/Jusvoq/issues) · [Milestones](https://github.com/iiDon/Jusvoq/milestones) · [Maintainer board](https://github.com/users/iiDon/projects/4) · [Contributing](CONTRIBUTING.md)

Jusvoq aims to help someone finish a phone task with a short spoken request. Keep the primary flow to one call button, preserve the choice between guidance and control, and keep providers directly connected to the device. The public issues below carry status and acceptance criteria. The project board is a working view for maintainers.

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
- [#13 Release candidate review](https://github.com/iiDon/Jusvoq/issues/13) follows #6–#12. Link test evidence and unresolved limitations. Block release for unintended actions, disclosure of private information, broken stop controls or a failed upgrade. Publish the signed APK and checksum only after verifying the downloaded artifact.

## Tracking

Each issue describes one outcome and its acceptance checks. Move it from **Todo** to **In Progress** when a branch starts. Keep it there during review. Mark **Done** only after merge and verification, or after attaching evidence for a validation-only task. Record newly found regressions as linked issues.
