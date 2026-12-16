# Verify an Android release

Download the APK and `SHA256SUMS.txt` from the same [Jusvoq release](https://github.com/iiDon/Jusvoq/releases). Use Android SDK Build Tools and Platform Tools. The examples use [Alpha 28](https://github.com/iiDon/Jusvoq/releases/tag/v0.2.0-alpha28), version code 29. See the [release review](release-review.md) and [Arabic instructions](release-review.md#arabic).

## Check integrity and identity

```sh
sha256sum -c SHA256SUMS.txt
apksigner verify --verbose --print-certs Jusvoq-0.2.0-alpha28.apk
```

In PowerShell, compare `(Get-FileHash .\Jusvoq-0.2.0-alpha28.apk -Algorithm SHA256).Hash` with the checksum file. Hexadecimal case is immaterial.

| Check | Expected SHA-256 |
| --- | --- |
| Alpha 28 APK only | `35d78e2fd28ba655cb695912a227faa95a5294a26182965a0db543b2955ac396` |
| Signer certificate | `39384db2f5b84cf01c48563986764b44b868c4da2c533debcc64bb7a5a7def7d` |

The APK digest changes with each build. Compare the certificate with a previously trusted release as well. Stop if verification fails, the signer changes unexpectedly or an additional signer appears.

## Inspect the packaged policy

Run the same policy check as CI against the candidate APK. The check reads the compiled manifest and follows its resource IDs. Signature verification remains a separate step.

```sh
python3 tools/verify_apk.py Jusvoq-0.2.0-alpha28.apk --aapt2 "$ANDROID_HOME/build-tools/36.0.0/aapt2"
```

For manual inspection of the earlier Alpha 8 release, use the following commands.

```sh
aapt2 dump xmltree Jusvoq-0.2.0-alpha08.apk --file AndroidManifest.xml
aapt2 dump resources Jusvoq-0.2.0-alpha08.apk
aapt2 dump xmltree Jusvoq-0.2.0-alpha08.apk --file res/4j.xml
```

Release builds can shorten resource paths. Alpha 8 sets `allowBackup=false` and packages only `xml/data_extraction_rules` at `res/4j.xml`. Its exclusions cover root, files, preferences and databases.

For newer candidates, check the package `app.jusvoq.android`, version code, permissions, exported components and receiver permissions. Reject debugging, cleartext traffic and backups. Resolve both `xml/backup_rules` and `xml/data_extraction_rules` in the resource table, match their IDs to the manifest and run the last command with each resolved path. Require API 30 legacy exclusions and both API 31+ cloud and device-transfer exclusions for app files, preferences, databases, external files and device-protected storage.

## Upgrade and forward recovery drill

1. On a disposable emulator, install the preceding verified release. Save a synthetic profile with a distinct language, reply preference and session mode. Use no personal data or real provider credentials.
2. Run `adb install -r Jusvoq-0.2.0-alpha28.apk`. Reopen the app and check those values, permission status and the ability to edit and save the profile.
3. Simulate a faulty release on the test device. Prepare a corrected build with the same package, signing identity and a higher version code. Include migration support for data already written by the faulty build. Repeat both verification steps and install in place with `adb install -r`.
4. Restart the device. Verify the corrected behavior and saved values. Record the API level, version codes, artifact digests and results. Block distribution on data loss or a failed migration.

Android normally rejects lower version codes. Reverting source still requires a new higher-version build. Uninstalling can destroy local settings, history and encryption keys. Do not depend on backup restoration for recovery.

## Evidence and limits

The Alpha 8 APK matched its published digest and the [Alpha 7 certificate](https://github.com/iiDon/Jusvoq/issues/77). On API 30, the forward recovery rehearsal stopped Alpha 7, installed Alpha 8 in place and rebooted the emulator. Arabic, the Focus profile and silent replies persisted. The Alpha 8 release notes also record preserved preferences on API 33 and 37.

For the subsequent backup rules, the local Android backup transport rejected the debug package on API 30 and 33. Inspect the per-package result even if the overall backup command reports success. Check the packaged release rules separately. Static checks and local backup results cannot establish what a physical manufacturer's transfer utility actually copies.
