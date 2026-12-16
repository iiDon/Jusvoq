# Android release review

**17 December 2026 · Keep Alpha 26 in testing.** [Alpha 26](https://github.com/iiDon/Jusvoq/releases/tag/v0.2.0-alpha26) checks [Live requests](https://github.com/iiDon/Jusvoq/pull/228) against the tools offered for the connection. A hang-up must arrive separately. The [transcription fallback](https://github.com/iiDon/Jusvoq/pull/227) skips a repeated request to the same rate-limited model. See [the release checklist](https://github.com/iiDon/Jusvoq/issues/13).

| Area | Evidence | Remaining work |
| --- | --- | --- |
| Upgrade | [Alpha 25 to 26](https://github.com/iiDon/Jusvoq/issues/13#issuecomment-7786723913) preserved profiles, edits and permission states across reboots on API 33 and 37. | Repeat the [signature, upgrade and recovery checks](release-verification.md) for the next candidate, including API 30. |
| Privacy and call termination | [API 37 debug checks](https://github.com/iiDon/Jusvoq/issues/76#issuecomment-7782804625) covered a window change during a pending hang-up, normal termination, delayed screen responses and keyboard visibility. | Verify secure lock behavior and the signed app with a real provider. |
| Providers | [Adapter tests](provider-validation.md) use local fixtures. The [bilingual evaluation](../tools/evaluation/README.md) defines 50 scenarios. | Record actual model and endpoint results separately. Synthetic checks cannot establish live accuracy. |
| Speed and navigation | [API 33 measurements](https://github.com/iiDon/Jusvoq/issues/75#issuecomment-7782497342) showed 318 ms added p95 with notification handling enabled. | Meet the [150 ms target](speed-and-accuracy.md) and resolve [intermittent Internet page detection](https://github.com/iiDon/Jusvoq/issues/140). |
| Accessibility and devices | [Confirmation tests](https://github.com/iiDon/Jusvoq/issues/12) covered both reading directions on an emulator. | Check TalkBack, [visual targeting](https://github.com/iiDon/Jusvoq/issues/74), [physical device permissions and audio routing](https://github.com/iiDon/Jusvoq/issues/11). |

<a id="arabic"></a>

## مراجعة إصدار أندرويد

**قرار 17 ديسمبر 2026 هو إبقاء Alpha 26 تجريبيًا.** تتحقق المكالمات المباشرة من أن كل أداة مطلوبة متاحة للجلسة. يتطلب إنهاء المكالمة طلبًا مستقلًا. يتجنب التطبيق تكرار طلب التفريغ الصوتي مع النموذج نفسه إذا بلغ حد الاستخدام.

### التحقق من التحديث واستعادة التطبيق

1. نزّل ملف التثبيت وملف `SHA256SUMS.txt` من [صفحة Alpha 26](https://github.com/iiDon/Jusvoq/releases/tag/v0.2.0-alpha26).
2. اتبع [خطوات التحقق](release-verification.md#check-integrity-and-identity) لمقارنة بصمة الملف وبصمة شهادة التوقيع. توقّف إذا اختلفت البصمة أو ظهر أكثر من موقّع.
3. للتحديث من Alpha 25، ثبّت الملف فوق النسخة السابقة ثم تحقّق من الملف الشخصي واللغة وطريقة الرد والأذونات بعد إعادة التشغيل.
4. إذا واجهت مشكلة، أوقف المكالمة واحتفظ بالتطبيق وبياناته إلى أن يتوفّر تحديث مصحّح بنفس التوقيع ورقم إصدار أعلى. قد يؤدي حذف التطبيق إلى فقدان الإعدادات والسجل ومفاتيح التشفير.

ما زال تأخير فتح التطبيقات مع خيار إذن الإشعارات يتجاوز الهدف على محاكي أندرويد 13. تشمل الفحوص المتبقية قفل الشاشة الآمن، وقارئ الشاشة، والنماذج المباشرة، والأذونات والصوت على الهواتف الفعلية.
