## What & why

<!-- What does this change and why? Link issues: "Fixes #123". -->

## How was it tested?

- [ ] `./gradlew :core:test`
- [ ] `./gradlew :app:testOfflineDebugUnitTest`
- [ ] `./gradlew :app:lintOfflineDebug`
- [ ] Installed `offlineDebug` on a device / emulator (model + Android version: … )

## Checklist

- [ ] The **offline** flavor still has **no INTERNET permission** (CI checks this).
- [ ] No new network calls, analytics, crash reporters or ad SDKs.
- [ ] New permissions (if any) are justified here and reflected in the privacy policy / Play data-safety notes.
- [ ] No personal data (locations, MACs, IMSI/IMEI) in code, tests, fixtures or screenshots.
- [ ] New native libraries are 16 KB page-size aligned (CI checks this).
- [ ] User-facing changes noted for the release notes.
