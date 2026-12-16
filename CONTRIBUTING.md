# Contributing to Jusvoq

Read the [roadmap](ROADMAP.md) and look for an existing issue before starting work. Keep issue reports reproducible using synthetic data. Write public descriptions in English when possible. Arabic reports are welcome.

## From issue to merge

1. Agree on an observable outcome and acceptance checks in the issue. Name the affected mode, language, Android version and provider when relevant.
2. Branch from current main using issue/NUMBER-short-description. Keep unrelated changes in separate pull requests.
3. Add a regression test for a bug. Exercise both language directions for visual changes. Use the [build and emulator instructions](README.md#development).
4. Open a pull request against main with a closing reference such as `Closes #123`. Describe how to reproduce the original problem, the fix, tests run, and any missing coverage.
5. Review the actual diff and relevant test output. Check failure paths and privacy impact. Address findings on the same branch and review the new head. A comment from the author account cannot count as an independent approval.
6. Merge only after checks pass. Re-test affected paths on the integrated revision. Record the resulting commit and verification evidence on the issue.

## Safety and privacy

Use a disposable emulator for automation. Never include credentials, provider payloads, transcripts, private screenshots, signing material, local paths or personal identifiers in public artifacts. Report a suspected private data exposure through a private maintainer channel. Avoid publishing a reproduction containing actual data.

## Release verification

Use a separate release issue and pull request for version changes. Increment the Android version code. Build from the reviewed commit, sign outside the repository and verify the signing certificate. Install over the previous release without clearing data, check saved profiles and call controls, then download the published APK and compare its SHA-256 checksum. Keep pre-release status until the release candidate review is complete.
