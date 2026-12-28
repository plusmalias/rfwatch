# Changelog

All notable changes to RFWatch are recorded here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/). Play Store release notes for each build live in
`fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt`.

## [Unreleased]: first Google Play release (planned versionCode 4)

### Added
- Privacy policy (`PRIVACY.md`), ready to host for the Play listing.
- Google Play release documents in `docs/play/`: store listing, Data safety answers and a
  release checklist.
- Store-listing copy and release notes in fastlane format (`en-AU`, `en-US`).

<!-- Other changes from the Play-readiness work (build/SDK, manifest and policy, security,
     detection, UI) should be listed here by whoever merges them. -->

## [0.3.0] (versionCode 3)

Public test builds (debug-signed APKs on GitHub Releases).

### Added
- Hunt fingerprint database (3,297 rules), deeper Bluetooth LE device identification.
- Tactical radar and redesigned map screen.
- JSON, CSV and KML data export alongside the HTML evidence report.

### Existing features at this version
- Item-tracker detection (Apple Find My / AirTag, Samsung SmartTag, Tile, Chipolo, Google
  Find My Device), follower detection, Home watch, GPS-tracker and drone Remote ID recognition.
- Protect hub: room sweep, car sweep, camera finder (IR and lens), stalkerware check,
  skimmer check, ultrasonic beacon check, cell / IMSI-catcher heuristics, location scope.
- Awareness alerts for emergency-service and public-safety equipment, evil-twin Wi-Fi and
  wireless attack tools.
- Radar, Hunt mode, heading sweep, drive-by locate, Wi-Fi RTT ranging, map and history.
- Discreet mode (calculator disguise, neutral notifications, shake to hide, app lock).
- SQLCipher-encrypted database with a Keystore-wrapped key, 30-day default retention, wipe
  all data, no cloud backup.
- Two flavors: `offline` (no INTERNET permission, the default) and `mapsOnline`
  (OpenStreetMap tiles only).

[Unreleased]: https://github.com/plusmalias/rfwatch/compare/v0.3.0...HEAD
[0.3.0]: https://github.com/plusmalias/rfwatch/releases/tag/v0.3.0
