# RFWatch: Google Play checklist (`play` flavor)

The `play` flavor removes `INTERNET`, `ACCESS_NETWORK_STATE`, `QUERY_ALL_PACKAGES`, `ACCESS_BACKGROUND_LOCATION` and the
`LauncherCalculator` icon (`app/src/play/AndroidManifest.xml`). The stalkerware check needs the full app list, so in this
edition its screen explains that it is unavailable. The `offline` and `mapsOnline` flavors keep every feature.

**Not tested yet:** the minified release build and the Android 16 (API 36) target have been built and inspected, but never
run on a phone. See section 3.

## 1. Done in the repo
- [x] **Android 16 target.** `./gradlew :app:bundlePlayRelease -PplayTargetSdk=36` builds with the current toolchain
  (AGP 8.5.2, build-tools 34, platform `android-36`). AGP warns that it was not tested with compileSdk 36.
  Always pass the flag: without it the bundle targets API 34, and Play has required API 36 for new apps and updates
  since 31 August 2026.
- [x] **Version** 0.6.0 (versionCode 6).
- [x] **Release signing hook.** Reads `keystore.properties` or environment variables; unsigned when neither is set
  (see [BUILD.md](../BUILD.md#release-signing)). Keystores and `keystore.properties` are git-ignored.
- [x] **Edge-to-edge** (forced on Android 15+): the main screens and the lock screen pad for the system bars and cutout.
- [x] **Back:** uses `BackHandler`, which works with predictive back.
- [x] **Foreground service:** type `location` only. It has no Android 15 time limit and is never started at boot;
  after a restart the app only shows a reminder.
- [x] **Spoken alerts:** the text-to-speech engine is declared in `<queries>`, because this flavor cannot see other apps.
- [x] **Minified build:** Room, SQLCipher, the rule-pack serializers and the `:core` data files are present in the bundle.
- [x] **16 KB pages:** all `arm64-v8a` libraries are 16 KB aligned.

## 2. App changes still needed before submitting
- [ ] **Privacy policy inside the app.** Play requires a link or the text in the app as well as in Play Console. There is none yet.
- [ ] **Show the start/stop control in the review video.** Radar has a Start / Stop card. Monitoring also starts when the app
  opens with permissions granted, until the user stops it; a stop is kept across restarts. Play expects location use in a
  foreground service to follow a user action and end with it, so decide whether opening the app is enough.
- [ ] **Decide on the remaining "Calculator" parts.** The launcher disguise is gone, but with a PIN set the lock screen is still
  a working calculator, and with neutral notifications on the widget and tile are titled "Calculator". A reviewer may read
  this as deceptive.

## 3. Phone test (release build, Android 16)
- [ ] First launch: permissions, database opens, devices appear, vendor names and rule alerts work.
- [ ] Portrait and landscape, gesture and 3-button navigation: nothing sits under the bars or the cutout, on every tab and on the lock screen.
- [ ] Keyboard doesn't cover the text fields in Settings, Devices, Find and Map.
- [ ] Back gesture from tools, tabs, Radar and the lock screen.
- [ ] Monitoring keeps running with the screen off. Android can refuse to restart it if the system kills the app, because this
  edition has no background location.
- [ ] Spoken alert, evidence export and wipe.

A Play install has a different signature from the APKs on GitHub (debug-signed), so it can't update one in place.
Uninstalling deletes the saved history: **export evidence first.**

## 4. Only the owner can do
- [ ] Create the upload keystore outside the repo, back it up, and enrol in Play App Signing.
- [ ] Developer account and identity verification. Personal accounts created after 13 November 2023 also need a closed test
  with **12 testers opted in for 14 days in a row** before applying for production.
- [ ] Put a public contact in [PRIVACY_POLICY.md](PRIVACY_POLICY.md) and host it at a public web page (not a PDF).
- [ ] **Data safety form:** no data collected, no data shared. Play counts data as collected only when it leaves the device;
  exports are sent only when the user shares them.
- [ ] **Foreground service declaration (`location`):** describe the feature, the effect of interrupting it, and link a video of
  the user starting it.
- [ ] Content rating, target audience and the rest of the App content page.
- [ ] Store listing, screenshots, feature graphic.

### Permission reasons (for the forms)
| Permission | Why |
|---|---|
| Fine / coarse location | Android requires it for BLE and Wi-Fi scan results; also records where a device was heard |
| `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT` | Find nearby trackers; connect to one only when the user taps to inspect it or make it ring |
| `NEARBY_WIFI_DEVICES` | Wi-Fi access point scanning and ranging |
| `READ_PHONE_STATE` | Serving and neighbour cell details for the fake-tower check |
| `RECEIVE_BOOT_COMPLETED` | Reminds the user that monitoring is off after a phone restart; starts nothing |
| `CAMERA` (on demand) | Hidden-camera lens-glint / IR LED finder |
| `RECORD_AUDIO` (on demand) | 20-second ultrasonic check, analysed in memory, never saved |

### Listing text
- Describe it as an offline personal privacy scanner, BLE tracker detector and room safety tool.
- Don't promise to detect spyware, stalkers or fake cell towers, and don't advertise the stalkerware check: this edition doesn't have it.
- Keep emails, real MACs/BSSIDs and home locations out of screenshots.
- Keep the GPL-3.0 licence and attributions visible.

## 5. Check a bundle before uploading
```bash
./gradlew :core:test :app:testMapsOnlineDebugUnitTest
./gradlew :app:bundlePlayRelease -PplayTargetSdk=36
grep -E 'targetSdkVersion|versionCode|name="[^"]*(INTERNET|ACCESS_NETWORK_STATE|QUERY_ALL|BACKGROUND_LOCATION|LauncherCalculator)' \
  app/build/intermediates/merged_manifests/playRelease/processPlayReleaseManifest/AndroidManifest.xml
```
Only the version and target lines should print. The bundle is `app/build/outputs/bundle/playRelease/app-play-release.aab`.

## Play policy pages
- [Target API level](https://developer.android.com/google/play/requirements/target-sdk)
- [Testing for new personal accounts](https://support.google.com/googleplay/android-developer/answer/14151465)
- [Foreground service declaration](https://support.google.com/googleplay/android-developer/answer/13392821)
- [Location permissions](https://support.google.com/googleplay/android-developer/answer/9799150)
- [User data and privacy policy](https://support.google.com/googleplay/android-developer/answer/10144311)
- [Data safety form](https://support.google.com/googleplay/android-developer/answer/10787469)
