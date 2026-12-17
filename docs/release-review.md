# Android release review

**17 December 2026 · Keep Alpha 28 in testing.** [Alpha 28](https://github.com/iiDon/Jusvoq/releases/tag/v0.2.0-alpha28) opens [Battery Saver settings](https://github.com/iiDon/Jusvoq/pull/237) directly in English and Arabic and rejects [incomplete Gemini tool batches](https://github.com/iiDon/Jusvoq/pull/240) before dispatch. See [the release checklist](https://github.com/iiDon/Jusvoq/issues/13).

| Area | Evidence | Remaining work |
| --- | --- | --- |
| Upgrade | [Alpha 27 to 28](https://github.com/iiDon/Jusvoq/issues/13#issuecomment-7788678907) preserved profiles, edits and permission states across reboots on API 30, 33 and 37. | Repeat the [signature, upgrade and recovery checks](release-verification.md) for the next candidate and test a corrective build with a higher version code. |
| Privacy and call termination | [API 37 debug checks](https://github.com/iiDon/Jusvoq/issues/76#issuecomment-7782804625) covered a window change during a pending hang-up, normal termination, delayed screen responses and keyboard visibility. | Verify secure lock behavior and the signed app with a real provider. The [offline private chat sweep](https://github.com/iiDon/Jusvoq/pull/247) (126 scenarios on three transports) found no leak, but it cannot reproduce a secure lock screen or real keyboard and split-screen events. |
| Providers | [Adapter tests](provider-validation.md) use local fixtures. The [bilingual evaluation](../tools/evaluation/README.md) now defines 84 scenarios ([#245](https://github.com/iiDon/Jusvoq/pull/245)). Offline tests cover [recovery on every route](https://github.com/iiDon/Jusvoq/pull/246) and [refusal of a resent completed tool call](https://github.com/iiDon/Jusvoq/pull/251). | Record actual model and endpoint results separately. No live account, real TLS or gateway has been tested, and synthetic checks cannot establish live accuracy. |
| Speed and navigation | [API 33 measurements](https://github.com/iiDon/Jusvoq/issues/75#issuecomment-7782497342) showed 318 ms added p95 with notification handling enabled. | Meet the [150 ms target](speed-and-accuracy.md) and resolve [intermittent Internet page detection](https://github.com/iiDon/Jusvoq/issues/140) and [missing observations after Back](https://github.com/iiDon/Jusvoq/issues/195). After [#244](https://github.com/iiDon/Jusvoq/pull/244) a four-core API 37 emulator passed [30/30 outbound and 30/30 return pages](https://github.com/iiDon/Jusvoq/issues/140#issuecomment-7790087106), but a loaded two-core run still failed two outbound rounds. Both issues stay open. |
| Accessibility and devices | [Confirmation tests](https://github.com/iiDon/Jusvoq/issues/12) covered both reading directions on an emulator. | [Partial speech tests](https://github.com/iiDon/Jusvoq/pull/248) (English and Arabic, offline) show no action before a final transcript. Spoken TalkBack output is still untested. Check TalkBack, [visual targeting](https://github.com/iiDon/Jusvoq/issues/74), [physical device permissions and audio routing](https://github.com/iiDon/Jusvoq/issues/11). |

<a id="arabic"></a>

## مراجعة إصدار أندرويد

**قرار 17 ديسمبر 2026 هو إبقاء Alpha 28 تجريبيًا.** يفتح التطبيق إعدادات توفير الطاقة مباشرة بالعربية والإنجليزية، ويرفض مجموعة أوامر Gemini إذا كان أحدها غير مكتمل. لا يزال التحقق من صفحة الإنترنت والعودة منها يتعذّر أحيانًا لغياب عناصر الشاشة عن خدمة الوصول.

### التحقق من التحديث واستعادة التطبيق

1. نزّل ملف التثبيت وملف `SHA256SUMS.txt` من [صفحة Alpha 28](https://github.com/iiDon/Jusvoq/releases/tag/v0.2.0-alpha28).
2. اتبع [خطوات التحقق](release-verification.md#check-integrity-and-identity) لمقارنة بصمة الملف وبصمة شهادة التوقيع. توقّف إذا اختلفت البصمة أو ظهر أكثر من موقّع.
3. للتحديث من Alpha 27، ثبّت الملف فوق النسخة السابقة ثم تحقّق من الملف الشخصي واللغة وطريقة الرد والأذونات بعد إعادة التشغيل.
4. إذا واجهت مشكلة، أوقف المكالمة واحتفظ بالتطبيق وبياناته إلى أن يتوفّر تحديث مصحّح بنفس التوقيع ورقم إصدار أعلى. قد يؤدي حذف التطبيق إلى فقدان الإعدادات والسجل ومفاتيح التشفير.

ما زال تأخير فتح التطبيقات مع خيار إذن الإشعارات يتجاوز الهدف على محاكي أندرويد 13. تشمل الفحوص المتبقية قفل الشاشة الآمن، وقارئ الشاشة، والنماذج المباشرة، والأذونات والصوت على الهواتف الفعلية.
