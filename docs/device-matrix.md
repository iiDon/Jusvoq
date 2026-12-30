# Device matrix

What ran on which device. An emulator result never counts as a phone result. Empty means untested. See [#11](https://github.com/iiDon/Jusvoq/issues/11).

| Area | Emulator, API 37 | Emulator, API 30 and 33 | Samsung phone | Google, OnePlus, Xiaomi phones |
| --- | --- | --- | --- | --- |
| Install and update | Alpha 30 to 31, kept after a reboot | [Alpha 27 to 28](https://github.com/iiDon/Jusvoq/issues/13#issuecomment-7788678907) | Preview builds installed over each other | |
| Microphone denied, then allowed | Setup and start paths | [Passed](https://github.com/iiDon/Jusvoq/issues/11#issuecomment-7768749700) | | |
| Screen access | Works after an update without toggling | | Once stayed on without starting after an update ([#281](https://github.com/iiDon/Jusvoq/pull/281) explains it in the app) | |
| Speech recognition | No real speech | No real speech | Arabic worked after [#279](https://github.com/iiDon/Jusvoq/pull/279) added a fallback service | |
| Repeated microphone tone | Cannot be heard | | Reported, [#282](https://github.com/iiDon/Jusvoq/pull/282) should fix it on Android 13 and later, not confirmed | |
| Interrupting a spoken reply | By tap only | | | |
| ChatGPT plan sign-in | Browser and cancel only | | One account | |
| Assistant key, tile, app icon | Passed, also from a locked phone | | | |
| Flashlight | No flash on the emulator | | | |
| Wired and Bluetooth audio | | | | |
| Incoming call during a session | [Stops listening and resumes](https://github.com/iiDon/Jusvoq/pull/307), simulated call | | | |
| Battery saver and background limits | Survives battery saver and 10 minutes in the background | | | |

The Android version of the Samsung phone was not recorded. For a new result, add the Android version, the build and a link to the evidence. Never add account names, phone numbers or screenshots of a personal device.
