# RFWatch — Google Play Submission Checklist (`play` flavor)

The `play` product flavor in `app/build.gradle.kts` (`app/src/play/AndroidManifest.xml`) strips:
- `INTERNET` and `ACCESS_NETWORK_STATE` (strictly offline on-device processing)
- `QUERY_ALL_PACKAGES` (no full installed-app listing; stalkerware UI shows a Play-edition explanation)
- `ACCESS_BACKGROUND_LOCATION` (v1 monitors via foreground service while the user runs scanning)
- `.LauncherCalculator` disguised launcher alias (avoids *Deceptive Behavior* review triggers; PIN lock + neutral notifications + shake-to-hide remain)

Your `offline` and `mapsOnline` flavors are untouched and retain all features.

## 1. Required Online Upgrade Steps Before Uploading `.aab`
This machine's offline toolchain has `android-34` and cached `android-database-sqlcipher:4.5.4`. Before building the Play Store upload bundle:

1. **Install Android 16 SDK (API 36):**
   ```bash
   sdkmanager "platforms;android-36" "build-tools;36.0.0"
   ```
   Build with:
   ```bash
   ./gradlew :app:bundlePlayRelease -PplayTargetSdk=36
   ```
   Verify edge-to-edge system bar insets on Android 15/16.

2. **Migrate SQLCipher for 16 KB page-size support (hard Play cutoff: Feb 1, 2027):**
   - Replace deprecated `net.zetetic:android-database-sqlcipher:4.5.4` with `net.zetetic:sqlcipher-android:4.12.0` (or latest stable).
   - Update imports in `app/src/main/java/com/rfwatch/app/data/RfWatchDatabase.kt`:
     - Replace `net.sqlcipher.database.SQLiteDatabase.loadLibs(context)` with `System.loadLibrary("sqlcipher")`.
     - Replace `net.sqlcipher.database.SupportFactory` with `net.zetetic.database.sqlcipher.SupportOpenHelperFactory`.
   - Test opening and migrating an encrypted DB on a **16 KB page-size** emulator image.

3. **Release signing (never commit keystores):**
   - Generate an upload keystore stored outside the repo, configure Play App Signing in Play Console, and supply credentials via environment variables or an untracked `keystore.properties`.

## 2. Play Console Declarations & Forms
- **Privacy Policy URL:** Host `docs/PRIVACY_POLICY.md` (e.g. GitHub Pages) and link it in Play Console.
- **Data Safety Form:** Declare **No data collected / No data shared** (the `play` flavor has zero `INTERNET` permission; all scans and exports stay on-device unless the user explicitly shares an exported report).
- **Foreground Service (`location`):** Record a short video showing the user starting passive RF/BLE monitoring, the persistent notification appearing, and stopping it cleanly.
- **Runtime Permissions Justification:**
  - `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`: Required by Android for BLE/Wi-Fi scan results and localizing observed devices on the user's phone.
  - `BLUETOOTH_SCAN` / `BLUETOOTH_CONNECT`: Passive discovery of nearby BLE beacons and trackers.
  - `NEARBY_WIFI_DEVICES` (`neverForLocation`): Passive Wi-Fi AP scanning.
  - `READ_PHONE_STATE`: Local serving/neighbor cell metadata for anomaly heuristics.
  - `CAMERA` (optional, on-demand): Hidden-camera lens-glint/IR LED finder.
  - `RECORD_AUDIO` (optional, on-demand): 20 s in-memory ultrasonic tone check (never recorded or saved).
- **Personal Developer Account Gate:** Complete **12 opted-in testers for 14 consecutive days** in Closed Testing before applying for Production access.

## 3. Store Listing Guidelines
- Frame around *"offline personal privacy scanner, BLE tracker detector, and room safety tool."*
- Avoid claiming guaranteed detection of spyware, stalkers, or fake cell towers.
- Crop any personal emails, real BSSIDs/MACs, or home locations out of store screenshots.
- Keep GPL-3.0 licence and open-source attributions visible.

## 4. Verification Command (Local)
```bash
./gradlew :core:test :app:compilePlayDebugKotlin :app:processPlayDebugManifest :app:compileMapsOnlineDebugKotlin
```
Check `app/build/intermediates/merged_manifest/playDebug/processPlayDebugManifest/AndroidManifest.xml` to confirm zero `INTERNET`, `QUERY_ALL_PACKAGES`, `ACCESS_BACKGROUND_LOCATION`, or `LauncherCalculator`.
