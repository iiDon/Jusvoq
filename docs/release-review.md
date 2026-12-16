# Android release review

**16 December 2026 · Keep Alpha 24 in testing.** [Alpha 24](https://github.com/iiDon/Jusvoq/releases/tag/v0.2.0-alpha24) recognizes more spoken Settings labels, handles correction pauses and [skips repeated quota failures](https://github.com/iiDon/Jusvoq/pull/219) within a Gemini chat step. It retains the Alpha 22 fixes for pending hang-ups when switching windows during restricted [chat](https://github.com/iiDon/Jusvoq/pull/207) and [Live calls](https://github.com/iiDon/Jusvoq/pull/209). Alpha 21 lacks both fixes. See [the release checklist](https://github.com/iiDon/Jusvoq/issues/13).

| Area | Evidence | Remaining work |
| --- | --- | --- |
| Upgrade | [Alpha 23 to 24](https://github.com/iiDon/Jusvoq/issues/13#issuecomment-7785507910) preserved profiles, edits and permission states across reboots on API 33 and 37. | Repeat the [signature, upgrade and recovery checks](release-verification.md) for the next candidate, including API 30. |
| Privacy and call termination | [API 37 debug checks](https://github.com/iiDon/Jusvoq/issues/76#issuecomment-7782804625) covered a window change during a pending hang-up, normal termination, delayed screen responses and keyboard visibility. | Verify secure lock behavior and the signed app with a real provider. |
| Providers | [Adapter tests](provider-validation.md) use local fixtures. The [bilingual evaluation](../tools/evaluation/README.md) defines 42 scenarios. | Record actual model and endpoint results separately. Synthetic checks cannot establish live accuracy. |
| Speed and navigation | [API 33 measurements](https://github.com/iiDon/Jusvoq/issues/75#issuecomment-7782497342) showed 318 ms added p95 with notification handling enabled. | Meet the [150 ms target](speed-and-accuracy.md) and resolve [intermittent Internet page detection](https://github.com/iiDon/Jusvoq/issues/140). |
| Accessibility and devices | [Confirmation tests](https://github.com/iiDon/Jusvoq/issues/12) covered both reading directions on an emulator. | Check TalkBack, [visual targeting](https://github.com/iiDon/Jusvoq/issues/74), [physical device permissions and audio routing](https://github.com/iiDon/Jusvoq/issues/11). |

<a id="arabic"></a>

## مراجعة إصدار أندرويد

**قرار 16 ديسمبر 2026 هو إبقاء Alpha 24 تجريبيًا.** يتعرّف التطبيق على صيغ إضافية لفتح إعدادات الواي فاي ولوحة المفاتيح، ويتوقف عند التصحيح غير المكتمل. إذا بلغ نموذج Gemini حد الاستخدام فلا تعيد الدردشة طلب النموذج نفسه في الخطوة ذاتها. في Alpha 21 كان تغيير النافذة أثناء انتظار تنفيذ أمر إنهاء المكالمة قد يؤدي إلى إنهائها رغم تغيّر الشاشة. يتضمّن Alpha 22 إصلاحًا لهذه المشكلة في [الدردشة](https://github.com/iiDon/Jusvoq/pull/207) و[المكالمة المباشرة](https://github.com/iiDon/Jusvoq/pull/209) عند تقييد المساعد بتطبيق واحد.

### التحقق من التحديث واستعادة التطبيق

1. نزّل ملف التثبيت وملف `SHA256SUMS.txt` من [صفحة Alpha 24](https://github.com/iiDon/Jusvoq/releases/tag/v0.2.0-alpha24).
2. اتبع [خطوات التحقق](release-verification.md#check-integrity-and-identity) لمقارنة بصمة الملف وبصمة شهادة التوقيع. توقّف إذا اختلفت البصمة أو ظهر أكثر من موقّع.
3. للتحديث من Alpha 23، ثبّت الملف فوق النسخة السابقة ثم تحقّق من الملف الشخصي واللغة وطريقة الرد والأذونات بعد إعادة التشغيل.
4. إذا واجهت مشكلة، أوقف المكالمة واحتفظ بالتطبيق وبياناته إلى أن يتوفّر تحديث مصحّح بنفس التوقيع ورقم إصدار أعلى. قد يؤدي حذف التطبيق إلى فقدان الإعدادات والسجل ومفاتيح التشفير.

ما زال تأخير فتح التطبيقات مع خيار إذن الإشعارات يتجاوز الهدف على محاكي أندرويد 13. تشمل الفحوص المتبقية قفل الشاشة الآمن، وقارئ الشاشة، والنماذج المباشرة، والأذونات والصوت على الهواتف الفعلية.
