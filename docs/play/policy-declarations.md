# Google Play policy declarations — RFWatch

Owner-facing checklist and ready-to-paste text for the **Play Console → Policy → App content**
declarations that RFWatch's manifest triggers. Written against the manifest on branch
`swarm/a02-manifest-policy` (December 2026). Data safety is covered separately and is not here.

Paste blocks are kept under ~500 characters because several Console fields are length-limited;
trim further if the Console rejects them. Re-check every block whenever the manifest changes.

Sources consulted:
[QUERY_ALL_PACKAGES policy](https://support.google.com/googleplay/android-developer/answer/10158779),
[Background location](https://support.google.com/googleplay/android-developer/answer/9799150),
[FGS background-start restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start),
[FGS types](https://developer.android.com/develop/background-work/services/fgs/service-types),
[Android 14 FGS types required](https://developer.android.com/about/versions/14/changes/fgs-types-required),
[Device and Network Abuse](https://support.google.com/googleplay/android-developer/answer/16559646).

---

## 0. Permission inventory (merged manifest, after this branch)

| Permission | Why | When requested |
|---|---|---|
| `BLUETOOTH_SCAN` (no `neverForLocation`) | BLE tracker / device detection. Results are used to derive location (drive-by localisation, follower geography, direction finding), so `neverForLocation` would be untrue and would also make Android filter beacon results. | First launch (Nearby devices group) |
| `BLUETOOTH_CONNECT` | Device names; user-initiated GATT inspection tools | First launch |
| `BLUETOOTH`, `BLUETOOTH_ADMIN` (≤ API 30) | Legacy BLE on Android 8–11 | Install-time |
| `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE` | Wi-Fi scan + RTT | Install-time |
| `NEARBY_WIFI_DEVICES` (`neverForLocation`) | Wi-Fi APIs on Android 13+ | First launch |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | Required by Android for BLE/Wi-Fi/cell scan results; tags sightings with place for follower detection | First launch |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION` | `MonitorService` (type `location`) | Install-time |
| `POST_NOTIFICATIONS` | Alerts + the ongoing monitoring notification | First launch |
| `CAMERA` | Hidden-camera finder only (IR / lens glint) | **On demand**, when the user opens that tool (`CameraFinderScreen`) |
| `RECORD_AUDIO` | Ultrasonic beacon check only: 20 s, analysed in memory, never stored | **On demand**, when the user taps Start (`UltrasonicScreen`) |
| `QUERY_ALL_PACKAGES` | Stalkerware check (see §3) | Install-time (declaration required) |
| `VIBRATE`, `USE_BIOMETRIC` | Haptic alerts, app lock | Install-time |
| `INTERNET`, `ACCESS_NETWORK_STATE` | **mapsOnline flavor only**, OSM tiles. Removed from the offline flavor. | Install-time |

Removed on this branch: `ACCESS_BACKGROUND_LOCATION` (not needed — see §1), `READ_PHONE_STATE`
(`getAllCellInfo()` only needs fine location; nothing reads phone state), `WAKE_LOCK` (unused),
and any library-merged `READ/WRITE_EXTERNAL_STORAGE` (stripped with `tools:node="remove"`).

> Code follow-up (outside this agent's files): `MainActivity.requiredPermissions()` still asks
> for `READ_PHONE_STATE`; drop it (asking for an undeclared permission is silently denied, but
> it is dead code and confuses reviewers).

---

## 1. Location: no background-location declaration (and the fallback if Play asks for one)

**Decision:** RFWatch does **not** request `ACCESS_BACKGROUND_LOCATION`. Monitoring while the app
is minimised runs in a `location`-type foreground service that is started only from the visible
activity, shows a persistent notification with a **Stop** action, and stops when the user stops
it. Android grants while-in-use location to such a service for as long as it runs.

Play's background-location page says FGS location use is acceptable when the service *"starts as
a continuation of an in-app action the user started"* and *stops when that task ends*; otherwise
it is treated as background access. To stay on the right side of that:

- **Must-fix before submission (MainActivity, not owned here):** today the service starts
  automatically as soon as *any* first-launch permission is granted. Change this to an explicit,
  user-tapped **"Start monitoring"** control (and only when location is granted).
  `MonitorService.start()` now returns `false` and does nothing if location is not granted.
- The notification's **Stop** action and the quick-settings tile both stop monitoring.
- No boot receiver, no auto-restart from the background (sticky restarts that Android 14 refuses
  just stop cleanly).

**If review insists it is background access**, re-add
`<uses-permission android:name="android.permission.ACCESS_BACKGROUND_LOCATION" />`, add an in-app
prominent disclosure + a separate "Allow all the time" request, and submit:

> *Feature (paste):* RFWatch is a counter-surveillance app. Its "Follower detection" feature warns
> the user when a Bluetooth item tracker (AirTag, Tile, SmartTag, etc.) or other device keeps
> appearing at different places they travel, e.g. hidden in a car or bag. This needs the location
> of each Bluetooth/Wi-Fi sighting while the phone is in a pocket and the app is closed during a
> drive or walk. Locations stay on the device, encrypted, and are never uploaded.

> *Video (≤ 30 s, recorded on a real Android device, YouTube unlisted preferred) must show, in
> order:* 1) opening RFWatch → Settings/Monitor and tapping **Start monitoring**; 2) the prominent
> in-app disclosure explaining location use for follower detection; 3) the system location prompt
> and "Allow all the time"; 4) pressing Home / locking the phone, then walking or driving with a
> test tracker; 5) the follower-detection notification arriving while the app is closed; 6) the
> ongoing notification with its Stop action.

---

## 2. Foreground service types (Policy → App content → Foreground service permissions)

Only one type is declared: **`location`** on `.monitor.MonitorService`.

Not declared, deliberately: `connectedDevice` (RFWatch scans; it does not keep connections to
companion hardware — GATT inspection is a short user-initiated action in the visible UI),
`dataSync`, `specialUse`, `microphone`, `camera` (camera and microphone are used only on screen).

**Use case to tick:** *Location* → "Other" (or the closest offered option, e.g. "navigation /
trip tracking" style continuous use). Paste:

> *Description:* While the user has started monitoring, RFWatch runs a location foreground service
> to keep scanning for Bluetooth item trackers and surveillance devices and to record where each
> was seen, so it can warn if a tracker is following the user. It is started only by the user
> from the app, shows a persistent notification with a Stop button, and runs until they stop it.

> *Impact if the task is deferred or interrupted (paste):* Follower detection needs continuous
> sightings at successive places. If the system deferred or killed the scanning, a hidden tracker
> following the user (stalking risk) would go undetected and no alert would be shown. The task
> cannot be scheduled for later because the danger is happening in real time.

> *Video (≤ 30 s):* tap **Start monitoring** in the app → ongoing "RFWatch monitoring"
> notification appears → press Home → move with a test tracker → alert arrives → open the
> notification shade and tap **Stop** → notification disappears.

Platform behaviour implemented in `MonitorService.kt`:
- `startForeground(id, n, FOREGROUND_SERVICE_TYPE_LOCATION)` on API 29+; manifest
  `android:foregroundServiceType="location"` + `FOREGROUND_SERVICE_LOCATION`.
- Location grant checked before `startForegroundService()` (Android 14 throws
  `SecurityException` otherwise, and a service that then fails to call `startForeground()`
  crashes the app).
- `ForegroundServiceStartNotAllowedException` (Android 12+ background start) caught in `start()`.
- Monitor notification channel created on demand (no "invalid channel" crash if the service
  starts before `AlertManager` exists); `FOREGROUND_SERVICE_IMMEDIATE`; neutral text and
  `VISIBILITY_SECRET` in discreet mode.
- Quick-settings tile never starts the FGS (Android 14+ disallows a location FGS from a tile
  tap without background location) — it opens the app instead, using the
  `startActivityAndCollapse(PendingIntent)` overload required on API 34+, and asks the user to
  unlock first when on the lock screen.
- Android 15 restricts some FGS types from `BOOT_COMPLETED`; RFWatch has no boot receiver.

---

## 3. QUERY_ALL_PACKAGES (Policy → App content → Sensitive app permissions)

**Decision: keep.** Play permits broad package visibility for *antivirus / security* apps whose
core purpose needs awareness of every installed app. RFWatch's Stalkerware check
(`scan/AppScanner.kt`, `ui/screens/StalkerwareScreen.kt`) enumerates all packages with
`GET_PERMISSIONS | GET_SIGNING_CERTIFICATES`, hashes signing certificates, and checks installer
source, granted dangerous permissions, accessibility services, notification listeners and device
admins against known stalkerware indicators. Stalkerware hides its launcher icon and exposes no
intents, so `<queries>` cannot find it — only full visibility works.

**Core-purpose category:** Antivirus / anti-malware / security.

> *Declaration (paste):* RFWatch includes an on-device anti-stalkerware scanner, a core feature
> listed in the store description. Stalkerware hides its icon and exposes no intents, so only full
> package visibility can find it. The scan reads each installed app's signing certificate,
> installer, granted permissions and accessibility/device-admin/notification-listener status and
> matches them against known stalkerware indicators. All processing is on the device; the app
> list is never uploaded, shared or sold.

Store-listing requirement: the full description must prominently mention the stalkerware /
spyware scan (e.g. first paragraph: "Scan your phone for stalkerware and spyware apps").
In-app: the Stalkerware screen should say, before the first scan, "This checks every installed
app on this phone. Nothing leaves your device." (UI copy owned by another agent).

---

## 4. Calculator disguise — Deceptive Behavior / Impersonation / Stalkerware review risk

**What it is:** opt-in "Discreet mode" (Settings; **off by default**; a PIN must be set first)
swaps the launcher alias to a generic working calculator so a survivor of intimate-partner abuse
can keep the app on a phone the abuser inspects. Opening it shows a functioning calculator;
the PIN typed into it unlocks RFWatch.

**Policy analysis**
- *Impersonation:* risk is low as long as the label is the generic word "Calculator" and the icon
  is the plain unbranded glyph in `drawable/ic_calc_foreground.xml` (white rounded body, grey
  keys). **Never** use an OEM's calculator name or icon (Google, Samsung, etc.). Label is a
  resource (`@string/disguise_label`, `res/values/discreet_config.xml`).
- *Deceptive behaviour:* the disguised entry does what it says (a working calculator), and the
  feature is disclosed in-app and must be disclosed in the store description ("optional discreet
  mode can disguise the app icon as a calculator for personal safety").
- *Stalkerware / Device and Network Abuse:* Play bans apps that monitor *another* person while
  hiding. RFWatch monitors only the device owner's own surroundings, uploads nothing, and is the
  victim-side counter-measure; similar disguise features exist in domestic-violence safety apps on
  Play. Still, automated review may flag "icon hiding / alias switching", so expect questions.

**Reviewer note (paste into "App access" / review notes):**
> RFWatch is a personal counter-surveillance app for people at risk of stalking. Settings >
> Discreet mode (off by default, requires a PIN) can show the launcher entry as a generic working
> calculator so an abuser checking the phone does not find a safety app. It monitors only the
> user's own surroundings, does not hide from the device owner, and uploads no data. Test PIN:
> <set one in the build you submit>.

**Fallback (kill switch, no code change):** set
`<bool name="disguise_launcher_available">false</bool>` in `res/values/discreet_config.xml`, or
override it in a flavor/build-type resource overlay (e.g. `app/src/play/res/values/`).
`Discreet.setDisguised()` then refuses to enable the disguise, and
`Discreet.syncLauncherAlias()` restores the normal icon for users upgrading from a build that had
it on. Follow-ups outside this agent's files: call `Discreet.syncLauncherAlias(context)` once at
app start (`RfWatchApp.onCreate` or `MainActivity.onCreate`) and hide the Settings toggle when
`Discreet.disguiseAvailable(context)` is false. A `BuildConfig` field can wrap the same resource
from `app/build.gradle.kts` (`resValue("bool", "disguise_launcher_available", "false")`) if the
build owner prefers a Gradle switch.

---

## 5. Exported components (merged manifest)

| Component | exported | Justification / protection |
|---|---|---|
| `.MainActivity` | **false** (was true) | No intent filters; reached only through the aliases and our own PendingIntents |
| `.LauncherDefault`, `.LauncherCalculator` (aliases) | true | Launcher must start them; only `MAIN/LAUNCHER`; only one enabled at a time |
| `androidx.core.content.FileProvider` | false | `grantUriPermissions` for exports via the share sheet |
| `.alerts.MarkMineReceiver` | false | Only our notification PendingIntents |
| `.widget.StatusWidget` | false | AppWidget broadcasts come from the system |
| `.widget.ScanTileService` | true | Required for SystemUI binding; protected by `BIND_QUICK_SETTINGS_TILE` (system-only) |
| `.monitor.MonitorService` | false | Started only by the app (and its own notification PendingIntent) |

Also enabled: `android:enableOnBackInvokedCallback="true"` (predictive back; the app uses only
Compose `BackHandler` / `OnBackPressedDispatcher`, no `onBackPressed()` overrides). A
`localeConfig` was not added: the app ships English only, so a per-app language picker would show
a single entry; add `res/xml/locales_config.xml` + `android:localeConfig` when translations land.

---

## 6. Other Console items the owner must complete

- **Sensitive app permissions:** QUERY_ALL_PACKAGES (§3).
- **Foreground service permissions:** location (§2) with video link.
- **Location permissions:** only if Play asks for background location (§1 fallback).
- **App access / review notes:** discreet-mode explanation and a test PIN (§4); state that no
  login is needed.
- **Store listing:** mention the stalkerware scan, BLE/Wi-Fi tracker detection, follower
  detection with location, camera finder, ultrasonic check (microphone), and the optional
  calculator disguise.
- **Target audience:** adults (18+) is the safest choice for a counter-surveillance tool.
- Data safety form: handled by a separate workstream.
