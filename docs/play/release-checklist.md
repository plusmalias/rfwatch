# Google Play release checklist: from zero to production

This is the full path for RFWatch (`com.rfwatch.app`). The Play build is the **`offline`
flavor** (no `INTERNET` permission). The `mapsOnline` flavor stays a GitHub-only APK.

Related docs: [store listing](store-listing.md) · [Data safety answers](data-safety.md) ·
[policy declarations](policy-declarations.md) (agent a02) · [privacy policy](../../PRIVACY.md)

Steps marked **(owner)** need the account holder in person. Nobody else can do them.

---

## 0. Before you start

- [ ] `./gradlew :core:test testOfflineReleaseUnitTest` passes.
- [ ] `targetSdk` meets Play's current requirement. New apps and updates have had to target
      **API 36 (Android 16)** since 31 August 2026. Check
      <https://developer.android.com/google/play/requirements/target-sdk> on the day, and
      check `app/build.gradle.kts`.
- [ ] `versionCode` is higher than any previous upload (Play never accepts a versionCode
      twice). Rename `fastlane/metadata/android/*/changelogs/<versionCode>.txt` to match.
- [ ] `CHANGELOG.md` is updated.

## 1. Create the developer account (owner)

1. Go to <https://play.google.com/console/signup> and sign in with the Google account that
   will own the app. Use a dedicated account, not a personal Gmail you might lose.
2. Choose the account type:
   - **Personal**: an individual. Needs ID verification. **New personal accounts must run a
     closed test with at least 12 testers who stay opted in for 14 consecutive days** before
     they can apply for production access (step 7).
   - **Organization**: a registered business. Needs a **D-U-N-S number** (free from Dun &
     Bradstreet, which can take days or weeks) and organisation verification. The 12-tester
     rule doesn't apply.
3. Pay the one-off **US$25** registration fee.
4. Complete identity verification and verify the contact email and phone number. The
   **developer name and address** may be shown publicly on the listing.
5. Optionally enable 2-Step Verification for every Console user.

## 2. Create the upload key (owner, once)

With **Play App Signing** (required for new apps), Google keeps the app-signing key. You keep
only an **upload key**, which Google can reset if you lose it.

```bash
keytool -genkeypair -v \
  -keystore ~/keys/rfwatch-upload.jks \
  -alias rfwatch-upload \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -storetype PKCS12
```

- Store `rfwatch-upload.jks` and its passwords in a password manager, plus one offline
  backup. **Never commit them.** `.jks`/`.keystore` files belong outside the repo.
- With PKCS12 the key password is the same as the store password.
- Export the certificate if Play support ever asks for it:
  `keytool -export -rfc -keystore ~/keys/rfwatch-upload.jks -alias rfwatch-upload -file upload_cert.pem`

## 3. Build the signed App Bundle

The release signing config reads these environment variables. Agent a01 is adding them to
`app/build.gradle.kts`. When this checklist was written they weren't in the build file yet,
so **confirm the names in `app/build.gradle.kts` before relying on them**:

| Variable | Value |
|---|---|
| `RFW_KEYSTORE_PATH` | Absolute path to `rfwatch-upload.jks` |
| `RFW_KEYSTORE_PASSWORD` | Keystore password |
| `RFW_KEY_ALIAS` | `rfwatch-upload` |
| `RFW_KEY_PASSWORD` | Key password (same as the store password for PKCS12) |

```bash
export RFW_KEYSTORE_PATH="$HOME/keys/rfwatch-upload.jks"
read -rs RFW_KEYSTORE_PASSWORD && export RFW_KEYSTORE_PASSWORD
export RFW_KEY_ALIAS="rfwatch-upload"
export RFW_KEY_PASSWORD="$RFW_KEYSTORE_PASSWORD"

./gradlew clean bundleOfflineRelease
# -> app/build/outputs/bundle/offlineRelease/app-offline-release.aab
```

Check the bundle before uploading:

- [ ] It's signed with the upload key:
      `keytool -printcert -jarfile app/build/outputs/bundle/offlineRelease/app-offline-release.aab`
- [ ] **No INTERNET permission** in the merged manifest. Check
      `app/build/intermediates/merged_manifests/offlineRelease/.../AndroidManifest.xml`, or
      use `bundletool dump manifest --bundle app-offline-release.aab | grep -i internet`,
      which should print nothing.
- [ ] Install it on a real phone with `bundletool build-apks --connected-device` and
      `install-apks`, then smoke-test: scanning, a tracker, the stalkerware check, camera
      finder, ultrasonic check, export, wipe, and disguise on/off.
- [ ] R8 minification didn't break anything: Room, SQLCipher, kotlinx.serialization rule
      packs and osmdroid all load.
- [ ] Keep `app/build/outputs/mapping/offlineRelease/mapping.txt`. Play takes it on upload
      for deobfuscated crash traces.

## 4. Host the privacy policy

Play needs a **public, non-geofenced, active web URL** (not a PDF, and not editable by
others). Options, best first:

1. **GitHub Pages** *(recommended)*: in the repo go to Settings → Pages → *Deploy from a
   branch* → `main`, folder `/ (root)`. The policy is then at
   `https://plusmalias.github.io/rfwatch/PRIVACY` (or `/PRIVACY.html`). Open it in a private
   browser window to confirm.
2. **GitHub file view**: `https://github.com/plusmalias/rfwatch/blob/main/PRIVACY.md`. This
   only works while the repository is **public**.
3. Raw text: `https://raw.githubusercontent.com/plusmalias/rfwatch/main/PRIVACY.md`. It
   works, but it's served as plain text, which reviewers find harder to read.

Then:

- [ ] Paste the URL into **App content → Privacy policy** *and* the store-listing
      **Privacy policy** field.
- [ ] Link it inside the app as well (Settings or an About screen), if the app has a place
      for it.
- [ ] Whenever data handling changes, update `PRIVACY.md` **before** the release that
      changes it.

## 5. Create the app in Play Console

1. **Create app** → name `RFWatch`, default language **English (Australia) – en-AU**,
   **App**, **Free**. Accept the declarations: Developer Program Policies, US export laws,
   Play App Signing.
2. Main store listing: upload the copy from `fastlane/metadata/android/en-AU/` (and add the
   `en-US` translation), or run `fastlane supply`. See [store-listing.md](store-listing.md).
3. Graphics. **(owner/designer)** These must be made or captured:
   - [ ] App icon **512 × 512** PNG (32-bit, ≤ 1 MB)
   - [ ] Feature graphic **1024 × 500** JPEG/24-bit PNG, no transparency
   - [ ] **2–8 phone screenshots** (320–3840 px per side, aspect ratio no more than 2:1;
         ≥ 1080 px recommended). No real bystander MACs, SSIDs or locations.
4. Store settings: category **Tools**, contact email (**owner**: a real address that's
   monitored), website `https://github.com/plusmalias/rfwatch`.

## 6. App content (policy) declarations

**Policy and programs → App content.** Answer every item before the first review:

- [ ] Privacy policy URL (step 4)
- [ ] Ads: **No**
- [ ] App access: no login needed. Explain in the notes that results depend on nearby
      Bluetooth/Wi-Fi devices.
- [ ] Content rating: IARC questionnaire (see [store-listing.md](store-listing.md#content-rating-iarc-questionnaire))
- [ ] Target audience: **18+** (see store-listing.md)
- [ ] Data safety: [data-safety.md](data-safety.md). For the offline build, "No data
      collected or shared".
- [ ] Government app: No · Financial features: None · Health: None · News: No
- [ ] **Sensitive permission declarations**. Follow [policy-declarations.md](policy-declarations.md):
  - **Location**: a02's branch removes `ACCESS_BACKGROUND_LOCATION`. Monitoring runs as a
    user-started foreground service of type `location`. If the Console or a reviewer still
    asks for a background-location declaration, use the fallback text and **video** script in
    `policy-declarations.md` §1.
  - **`QUERY_ALL_PACKAGES`**: the stalkerware / device-security scan.
  - **Foreground service type `location`**: description and video of the monitoring
    notification.
  - Any others the Console asks for after upload. It reads the manifest of the uploaded bundle.

## 7. Testing tracks: internal → closed → production

1. **Internal testing** (up to 100 testers, available within minutes, no review wait):
   - Testing → Internal testing → Create release → upload
     `app-offline-release.aab` → paste the release notes from `changelogs/<versionCode>.txt`.
   - Add testers by email list, share the opt-in link, and install from Play on real devices.
   - Accept **Play App Signing** when prompted on the first upload.
2. **Pre-launch report**: generated automatically for test-track releases (Release →
   Testing → Pre-launch report). Fix crashes, ANRs, accessibility and security warnings.
   Note: the robots grant permissions but won't have trackers nearby, so the scan screens will
   mostly be empty.
3. **Closed testing**:
   - Create a closed track (for example "beta"), add a tester email list or Google Group,
     and roll out the same or a newer build. This release goes through review.
   - **Personal accounts (owner):** at least **12 testers opted in for 14 consecutive
     days**. Keep them engaged, collect feedback, and ship at least one update during the
     test. The clock restarts if you fall below 12.
4. **Apply for production access** (personal accounts): Dashboard → *Apply for production*.
   Answer the questions about the test, the feedback and readiness. Review takes about
   7 days or less.
5. **Production**:
   - Production → Create release → promote the tested build. Use a **staged rollout**, for
     example 10% → 50% → 100%, while watching Android vitals (crash and ANR rates).
   - Countries/regions: start with Australia and add others as wanted. Note the help numbers
     in the en-AU listing are Australian.
   - Expect a review of a few days for the first production release. Sensitive-permission
     declarations can add more time.

## 8. After launch

- [ ] Reply to reviews. Users may ask why there's no street map (the offline build). Point
      them to the GitHub maps build.
- [ ] Watch **Policy status** and the Console inbox for rejections and declaration requests.
- [ ] Each update: bump `versionCode`/`versionName`, update `CHANGELOG.md` and
      `changelogs/<versionCode>.txt`, re-check Data safety if permissions or dependencies
      changed, then go internal → production.
- [ ] Every year, check Play's target-API deadline (normally 31 August).
- [ ] Keep the upload keystore backed up. If it's lost, request an **upload key reset** in
      Console (App integrity), which needs a new key's PEM certificate.
