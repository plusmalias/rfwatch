# Play Console: Data safety form answers

Where: **Play Console → RFWatch → Policy and programs → App content → Data safety**.

These answers are for the build uploaded to Google Play: the **`offline` flavor**
(`./gradlew bundleOfflineRelease`). The `mapsOnline` flavor is distributed on GitHub only.
If it is ever uploaded to Play, use the [mapsOnline answers](#if-the-mapsonline-flavor-is-ever-published-on-play)
instead.

Re-check these answers whenever a dependency, permission or network call is added. Play
compares the form with what the app actually does, and a wrong form is a policy violation.

## The rule these answers rely on

From Google's Data safety guidance
(<https://support.google.com/googleplay/android-developer/answer/10787469>):

- **"Collect"** means transmitting data from your app **off the user's device**. Data that is
  only processed locally on the device and not sent off it does **not** need to be disclosed
  as collected.
- **"Share"** means transferring data to a third party. That includes an on-device transfer to
  another app, even if your app never sends it off the device. **Exception:** a transfer
  "based on a specific user-initiated action, where the user reasonably expects the data to
  be shared" does not need to be disclosed as sharing.
- Data handled by third-party libraries/SDKs in the app counts as your app's data.
- IP addresses should be disclosed according to how they are used. If they are used to
  determine location, disclose location.

How this applies to the offline build, checked against the code:

| Fact | Evidence in the repo |
|---|---|
| No `INTERNET` or `ACCESS_NETWORK_STATE` permission | `app/src/offline/AndroidManifest.xml` removes both with `tools:node="remove"`; `app/src/main/AndroidManifest.xml` doesn't declare them |
| Map never fetches tiles | `MapScreen.kt`: `setUseDataConnection(!isOfflineFlavor && !offlineTiles)` |
| No analytics, ads, crash-reporting or cloud SDKs | `app/build.gradle.kts` dependencies: AndroidX, Compose, Room, SQLCipher, DataStore, Biometric, osmdroid, Okio only |
| No cloud backup / device transfer | `android:allowBackup="false"`, `fullBackupContent="false"`, `res/xml/data_extraction_rules.xml` excludes database, sharedpref and file |
| Exports leave only via the user's own share-sheet action | `EvidenceExporter.export()` writes to `cacheDir/exports` and returns an `ACTION_SEND_MULTIPLE` chooser, started only from a user tap |

So the offline build **collects nothing** and **shares nothing** under Play's definitions.
Evidence exports are user-initiated shares that the user expects, so they are exempt.

## Form answers: offline flavor (the Play build)

### Step 1: Overview
Read it and continue.

### Step 2: Data collection and security

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **No** |

Answering **No** skips the encryption and deletion questions and the data-types steps. The
store listing will show **"No data collected"** and **"No data shared with third parties"**.

> If the Console still shows the security questions (the form changes from time to time),
> answer them truthfully:
> - *Is all of the user data collected by your app encrypted in transit?* Not applicable,
>   because no data is transmitted. If you have to pick, **Yes** is accurate: nothing is
>   transmitted unencrypted.
> - *Do you provide a way for users to request that their data is deleted?* **Yes**: Settings
>   → Wipe all data deletes everything immediately; automatic purge after the retention
>   period (default 30 days); uninstall removes everything. No account exists, so there is
>   no server-side data and no data-deletion URL is needed.
> - *Account creation:* the app has **no accounts** and no login of any kind.

### Step 3: Data types
Skipped (nothing collected or shared).

### Step 4: Data usage and handling
Skipped.

### Optional badges
- **Independent security review (MASA):** No, unless one is commissioned. It's optional,
  paid for by the developer, and done by a Google-authorised lab.
- **Families policy / "Committed to Play Families Policy":** not applicable. The target
  audience is 18+.

### Step 5: Preview, then Submit

## Why each sensitive item is not "collected"

For reviewers, and in case Play support asks. All of these stay on the device.

| Play data type | Used on-device? | Collected (leaves device)? | Notes |
|---|---|---|---|
| Location → Precise / Approximate | Yes, stored in the encrypted DB | **No** | Sightings, devices, events, Home watch |
| App activity → Installed apps | Yes, analysed in memory; names of critical/high-risk apps are stored in the event log | **No** | Stalkerware check (`AppScanner`, `QUERY_ALL_PACKAGES`) |
| Photos and videos | Camera frames are analysed live only | **No** | Camera finder; never saved |
| Audio → Voice or sound recordings | Microphone audio, about 20 s, analysed in memory | **No** | Ultrasonic check; audio never saved |
| Device or other IDs | Other people's Bluetooth/Wi-Fi addresses (bystander devices), not this device's IDs | **No** | Stored locally only |
| App activity → Other user-generated content | Nicknames, marks | **No** | |
| App info and performance | None | **No** | No crash or diagnostics SDK |
| Personal info, Financial, Health, Messages, Contacts, Calendar, Files and docs, Web browsing | Not accessed | **No** | |

## If the mapsOnline flavor is ever published on Play

The mapsOnline build has `INTERNET` and, through osmdroid's
`TileSourceFactory.MAPNIK`, fetches tiles over HTTPS from **`https://tile.openstreetmap.org/`**
(OpenStreetMap Foundation) with the User-Agent `RFWatch/<version> (Android; osmdroid)`
(set in `RfWatchApp.kt`). The tile coordinates show the area being viewed, which is usually
around the user, and the server sees the IP address. That is approximate location leaving
the device. The conservative answers would be:

| Question | Answer |
|---|---|
| Collects or shares required data types? | **Yes** |
| Encrypted in transit? | **Yes** (HTTPS tile URL) |
| Users can request deletion? | **Yes** (on-device wipe; nothing is held by the developer. Note that OSMF's server logs are outside the developer's control) |
| Data type | **Location → Approximate location** |
| Collected / shared | **Collected** (and arguably **Shared** with OSMF, a third party that isn't a service provider acting for the developer. Tick Shared to be safe.) |
| Processed ephemerally? | **Yes**: the app keeps no copy of what it sent; tile images are only cached locally |
| Required or optional? | **Optional**: the map is one screen, and the "offline tiles" setting stops network use |
| Purpose | **App functionality** |

Also add the OSMF tile server to the privacy policy (it is already in `PRIVACY.md`).
Before distributing the maps build widely, check the OSMF Tile Usage Policy
(<https://operations.osmfoundation.org/policies/tiles/>). It forbids heavy or bulk use, and
an app with many users should move to a commercial or self-hosted tile provider.
