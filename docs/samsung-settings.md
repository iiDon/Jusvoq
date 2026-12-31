# Setting names on Samsung phones

The settings that work in one sentence need the exact title of their switch. These are Samsung's, for `Way` in [Ways.kt](../app/src/main/java/app/jusvoq/android/Ways.kt). They come from public documents. **No Samsung phone was used**, so a wrong one is possible. It then costs a model request and never another switch: only one control with exactly this title is pressed.

## Sources

Samsung's manuals for the Galaxy S22 to S26, in English for Europe and in Arabic for the Middle East. One UI 5 is Android 13, One UI 6 is 14, One UI 7 is 15, One UI 8 is 16 and One UI 9 is 17.

| | English | Arabic |
| --- | --- | --- |
| Android 13 | [M13en](https://downloadcenter.samsung.com/content/UM/202302/20230213223135273/SM-S90X_UM_EU_TT_Eng_Rev.2.0_230125.pdf) | [M13ar](https://downloadcenter.samsung.com/content/UM/202302/20230213223135273/SM-S90X_DS_UM_MEA_TT_Ara_Rev.2.0_230206.pdf) |
| Android 14 | [M14en](https://downloadcenter.samsung.com/content/UM/202311/20231127140638613/SM-S90X_G99X_UM_EU_UU_Eng_Rev.1.0_231106.pdf) | [M14ar](https://downloadcenter.samsung.com/content/UM/202311/20231127140638613/SM-S90X_G99X_UM_MEA_UU_Ara_Rev.1.0_231110.pdf) |
| Android 15 | [M15en](https://downloadcenter.samsung.com/content/UM/202505/20250508173804972/SM-S91X_S90X_G99X_UG_EU_15_Eng_Rev.1.0_250417.pdf) | [M15ar](https://downloadcenter.samsung.com/content/UM/202505/20250508173804972/SM-S91X_S90X_G99X_UG_MEA_15_Ara_Rev.1.0_250425.pdf) |
| Android 16 | [M16en](https://downloadcenter.samsung.com/content/UM/202510/20251013174228715/SM-S91X_S90X_UG_EU_16_Eng_Rev.1.0_250926.pdf) | [M16ar](https://downloadcenter.samsung.com/content/UM/202510/20251017153657066/SM-S91X_S90X_DS_UG_MEA_16_Ara_Rev.1.0_250930.pdf) |
| Android 17 | [M17en](https://downloadcenter.samsung.com/content/UM/202612/20261217164226425/SM-S94X_S93X_S92X_S91X_UG_EU_17_Eng_Rev.1.1_261217.pdf) | [M17ar](https://downloadcenter.samsung.com/content/UM/202610/20261007155034099/SM-S94X_S93X_S92X_S91X_DS_UG_MEA_17_Ara_Rev.1.0_260922.pdf) |

Screenshots on support pages:

- **S1** [Connections, Arabic](https://www.samsung.com/sa/support/mobile-devices/what-to-do-when-your-galaxy-device-is-unable-to-make-or-receive-calls/)
- **S2** [Connections, English pictures on an Arabic page](https://www.samsung.com/ae_ar/support/mobile-devices/tips-to-make-the-most-out-of-your-galaxy-phones-battery/)
- **S3** [Display with Light, Dark and Eye comfort shield](https://www.samsung.com/ae_ar/support/mobile-devices/how-to-configure-dark-mode-on-your-galaxy-device/)
- **S4** [Battery and Power saving, Arabic](https://www.samsung.com/eg/support/mobile-devices/what-is-power-saving-mode-on-my-galaxy-phone)
- **S5** [An app's notifications, Arabic](https://www.samsung.com/ae_ar/support/mobile-devices/how-to-manage-the-notifications-and-permissions-of-apps-through-settings-on-a-galaxy-phone/)
- **S6** [The switch only in the quick panel](https://www.samsung.com/ae/support/mobile-devices/what-to-do-if-your-galaxy-phones-screen-wont-rotate/)
- **S7** [Flight mode one page further, older phones](https://www.samsung.com/sg/support/mobile-devices/how-to-set-flight-mode-on-samsung-mobile-device/)
- **L** [A public copy of Samsung's interface library](https://github.com/tribalfs/sesl-androidx), not published by Samsung: its switch at the top of a page is named after the page and shows "On" or "Off", in Arabic "قيد التشغيل" or "إيقاف التشغيل". S4 shows "غير مفعل".

## Titles

Confidence: **high** is a manual and a screenshot, **medium** is one of them, **low** is neither.

| Setting | Where | English | Arabic | Source | Confidence |
| --- | --- | --- | --- | --- | --- |
| Wi-Fi | Connections, own switch in the row | Wi-Fi | Wi-Fi | M13 to M17, S1, S2 | high |
| Bluetooth | Connections, own switch in the row | Bluetooth | البلوتوث | M13 to M17, S1, S2 | high |
| Airplane mode | Connections, own switch in the row | Flight mode (Europe), Airplane mode (US) | وضع الطيران | M13 to M17, S1, S2, S7 | high |
| Mobile data | Connections → Data usage | Mobile data | بيانات الهاتف المحمول | M16, M17 | medium |
| Dark mode | Display, two choices | Light, Dark | فاتح, داكن | M13 to M17, S3 | high for the words, low for how the choices read to an app |
| Eye comfort shield | Display, own switch in the row | Eye comfort shield | درع لراحة العينَين | M13 to M17, S3 | high |
| Brightness | Display, slider | Brightness | السطوع | M13 to M17, S3 | high for the words, low for the name of the slider |
| Power saving | Battery, own switch in the row | Power saving | توفير الطاقة | M13 to M17, S4 | high |
| Do not disturb | Notifications → its page | Do not disturb | عدم الإزعاج | M13 to M16 | medium. M17 no longer lists the row |
| Location | Location, switch at the top | Location | الموقع | M13 to M17 for the page | medium |
| App notifications | The app's page | Allow notifications | السماح بالإشعارات | S5 | medium |
| Auto rotate | Quick panel only | Auto rotate | التدوير التلقائي | S6 | no switch in Settings is known |

"Location services" / "خدمات الموقع" was a title for location before. The manuals describe it as a page of its own for scanning, so it was removed. "واقي راحة العين" had no source and is now only understood when spoken.

## Unknown

- **Which page an action opens.** No public document says it. `AIRPLANE_MODE_SETTINGS` may open Connections or a page of its own, `BATTERY_SAVER_SETTINGS` Battery or Power saving, and `ZEN_MODE_PRIORITY_SETTINGS` Notifications or Do not disturb. The app handles both. For eye comfort shield it opens Display first, on Samsung phones only. To find out: `adb shell cmd package resolve-activity --brief -a android.settings.AIRPLANE_MODE_SETTINGS`.
- Whether `NIGHT_DISPLAY_SETTINGS`, `AUTO_ROTATE_SETTINGS` and the Wi-Fi panel exist there.
- Whether Android 17 hides some switches from apps on Samsung's pages as it does on Android's own.

## "Allow notifications"

The word "allow" makes a press sensitive. One case is excused: the user's own complete sentence turns the notifications of one app **off**, the page is about that app, and the switch with exactly this title is still on when it is pressed. Every other word of its row is still checked. Turning them on, and every press that a model chose, asks as before.
