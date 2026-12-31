# Device matrix

What ran on which device. An emulator result never counts as a phone result. Empty means untested. See [#11](https://github.com/iiDon/Jusvoq/issues/11).

| Area | Emulator, API 37 | Emulator, API 30 and 33 | Samsung phone | Google, OnePlus, Xiaomi phones |
| --- | --- | --- | --- | --- |
| Install and update | Alpha 30 to 31, kept after a reboot | Alpha 30 to 31, kept after a reboot. Fresh install, downgrade refused | Preview builds installed over each other | |
| Microphone denied, then allowed | Setup and start paths | [Passed](https://github.com/iiDon/Jusvoq/issues/11#issuecomment-7768749700) | | |
| Screen access | Works after an update without toggling | Works after an update without toggling | Once stayed on without starting after an update ([#281](https://github.com/iiDon/Jusvoq/pull/281) explains it in the app) | |
| Speech recognition | No real speech | No real speech | Arabic worked after [#279](https://github.com/iiDon/Jusvoq/pull/279) added a fallback service | |
| Repeated microphone tone | Cannot be heard | Cannot be heard. On API 33 our own microphone opens and closes with the session, on API 30 the recognizer uses its own | Reported, [#282](https://github.com/iiDon/Jusvoq/pull/282) should fix it on Android 13 and later, not confirmed | |
| Interrupting a spoken reply | By tap only | | | |
| ChatGPT plan sign-in | Browser and cancel only | Not tested | One account | |
| Assistant key, tile, app icon | Passed, also from a locked phone | Passed on an unlocked phone | | |
| Common switches (`switch`) | | | | |
| Flashlight | No flash on the emulator | The setting changes, no light to see | | |
| Wired and Bluetooth audio | | | | |
| Incoming call during a session | [Stops listening and resumes](https://github.com/iiDon/Jusvoq/pull/307), simulated call | API 30: a Gemini Live session shows that the microphone is busy. A chat session looks at the audio mode itself: it stopped listening within a second of answering, and listened again 1.8 to 2.5 s after hanging up, of which Android took about 1.25 s ([#334](https://github.com/iiDon/Jusvoq/pull/334)) | | |
| Control, privacy and speech suites | Passed | Passed, split screen on API 33 only | | |
| Accessibility audit, 100% and 200% text | 0 findings | 0 findings in 48 screen states each | | |
| Late notification prompt | Hidden from Jusvoq, needs a tap | API 33: Jusvoq can read it and answers it only with the setting on. A touch or a stop prevents it | | |
| Battery saver and background limits | Survives battery saver and 10 minutes in the background | | | |

The Android version of the Samsung phone was not recorded. For a new result, add the Android version, the build and a link to the evidence. Never add account names, phone numbers or screenshots of a personal device.
