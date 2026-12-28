# Contributing to RFWatch

Thanks for helping. RFWatch is a safety tool for people who may be tracked or stalked, so
two principles override everything else: **it must not leak data**, and **it must be honest
about what it can and cannot detect**.

## Ground rules

- **Offline by default.** The `offline` flavor ships with *no* `INTERNET` permission. CI fails
  any build where it reappears. Only `mapsOnline` may use the network, and only for map tiles.
- **No trackers in the anti-tracker.** No analytics, crash reporters, ad SDKs, or remote config.
- **No personal data in the repo.** Test fixtures use synthetic MACs (`02:00:00:…`, locally
  administered), fake IMSIs and made-up coordinates — never real captures.
- **Honest UI.** Detection is heuristic; wording must not overstate certainty.
- Security issues: **do not open a public issue** — see [SECURITY.md](SECURITY.md).

## Project layout

| Module  | What                                                                 |
|---------|----------------------------------------------------------------------|
| `:core` | Pure Kotlin/JVM: parsers, detection rules, direction-finding maths. No Android deps. |
| `:app`  | Android app (Jetpack Compose, Room + SQLCipher, scanners, UI).       |

Put logic in `:core` whenever it does not need Android APIs — it is faster to test and
runs without an SDK.

## Building and testing

Requires JDK 17 and (for `:app`) the Android SDK — see [BUILD.md](BUILD.md).

```bash
./gradlew :core:test                      # JVM-only, no Android SDK needed for the tests themselves
./gradlew :app:testOfflineDebugUnitTest   # app unit tests
./gradlew :app:lintOfflineDebug           # Android lint
./gradlew :app:assembleOfflineDebug :app:assembleMapsOnlineDebug
```

CI (`.github/workflows/ci.yml`) runs all of the above on every push and pull request, then
checks the APKs with `.github/scripts/verify-apk.sh`:

- the offline APK must not request `android.permission.INTERNET`;
- all 64-bit native libraries must be 16 KB page-size aligned (Google Play requirement).

You can run the same check locally after a build:

```bash
.github/scripts/verify-apk.sh app/build/outputs/apk/offline/debug/app-offline-debug.apk offline
```

## Adding or fixing a detection rule

1. Open (or reference) a **Tracker field report** issue with the identifying data.
2. Add the rule plus a unit test in `:core` that uses synthetic advertisement data.
3. Add a negative test showing a similar, harmless device is *not* flagged.
4. Note the source of the signature (vendor docs, public research, your own capture).

## Pull requests

- One topic per PR; keep diffs focused.
- Fill in the PR template checklist.
- Code style: Kotlin official style (`kotlin.code.style=official`), settings in `.editorconfig`.
- New dependencies need a reason in the PR description; prefer none. Dependabot proposes
  version bumps weekly.
- By contributing you agree your work is licensed under the project's
  [GPL-3.0](LICENSE) license.

## Releases (maintainers)

Push a tag `vX.Y.Z` (or `vX.Y.Z-rc1` for a pre-release). `.github/workflows/release.yml`
builds the signed offline AAB plus offline and mapsOnline APKs, attaches them with
SHA-256 checksums to a GitHub Release, and — if `PLAY_SERVICE_ACCOUNT_JSON` is configured —
uploads the AAB to the Play **internal** testing track. Bump `versionCode`/`versionName` in
`app/build.gradle.kts` before tagging.
