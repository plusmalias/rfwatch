# Google Play store listing

The copy that gets uploaded lives in `fastlane/metadata/android/<locale>/`, the layout used by
fastlane `supply`. You can upload it with `fastlane supply`, or paste it into **Play Console →
Grow users → Store presence → Main store listing**.

| Locale | Folder | Notes |
|---|---|---|
| English (Australia) `en-AU` | `fastlane/metadata/android/en-AU/` | Australian spelling. Set it as the **default language** (the app is designed in Australia) |
| English (United States) `en-US` | `fastlane/metadata/android/en-US/` | US spelling; US emergency and DV-hotline numbers alongside the Australian ones |

## Character limits (checked with `wc -m`)

| Field | File | Limit | en-AU | en-US |
|---|---|---|---|---|
| App name | `title.txt` | 30 | 29 | 29 |
| Short description | `short_description.txt` | 80 | 78 | 78 |
| Full description | `full_description.txt` | 4000 | 3909 | 3940 |
| Release notes (versionCode 4) | `changelogs/4.txt` | 500 | 439 | 439 |

Re-check after every edit:

```bash
wc -m fastlane/metadata/android/*/title.txt fastlane/metadata/android/*/short_description.txt \
      fastlane/metadata/android/*/full_description.txt fastlane/metadata/android/*/changelogs/*.txt
```

Release notes are keyed by **versionCode**. `changelogs/4.txt` assumes the first Play
upload is versionCode 4. If `app/build.gradle.kts` ends up with a different versionCode,
rename the file to match.

## Copy rules followed (Play Metadata policy)

- No emoji, no ALL-CAPS words in the title, no "best", "#1", "free" or "top" claims, no
  ranking or price claims, and no repeated keywords or keyword lists.
- No guarantees. The copy says the opposite: "No result is proof on its own, and the absence
  of an alert is not a guarantee."
- **No law-enforcement evasion framing.** Police, ambulance and fire recognition is presented
  as *situational awareness* ("so you know what is around you"), listed with ambulance and fire,
  and described as something the user can switch off. Don't add copy like "avoid police",
  "beat checkpoints" or "know when cops are coming". It invites a policy rejection and isn't
  what the feature is for.
- No third-party trademarks in the **title** or icon. Tracker brand names (AirTag, SmartTag,
  Tile, Chipolo, Google Find My Device) appear only in the full description, to describe
  compatibility, which is factual nominative use.
- Every feature claim was checked against the code (`app/src/main/java/...`, `core/...`).
  The Play build is the `offline` flavor, so the listing says **no internet permission** and
  doesn't promise street maps. In that build the map shows signal points without a street
  basemap.

## App details

| Setting | Value | Reason |
|---|---|---|
| App or game | App | |
| Free or paid | **Free** | GPL-3.0, no purchases |
| Category | **Tools** | A radio scanner and security-check utility. "Tools" fits better than "Personalization" or "Communication" |
| Tags | Choose from Play's tag list in Console: for example *Security*, *Bluetooth*, *Privacy* if offered | Tags are picked from a fixed list, so you can't type keywords |
| Contains ads | **No** | No ad SDKs in `app/build.gradle.kts` |
| In-app purchases | **No** | |
| Contact email | **Required by Play.** The owner must supply a real address | Play needs an email, and it is shown publicly |
| Website | `https://github.com/plusmalias/rfwatch` | |
| Privacy policy URL | The hosted `PRIVACY.md` (see the release checklist) | Required: the app uses location, camera, microphone and the installed-app list |

## Graphics required

| Asset | Spec | Status |
|---|---|---|
| App icon | 512 × 512 PNG, 32-bit with alpha, ≤ 1 MB | **To make.** Export from `res/drawable/ic_launcher_foreground.xml` on the launcher background colour. Use the RFWatch icon, **not** the calculator disguise icon |
| Feature graphic | 1024 × 500 JPEG or 24-bit PNG, no alpha | **To make** |
| Phone screenshots | 2–8, JPEG or 24-bit PNG, each side 320–3840 px, long side ≤ 2× short side. For promotion eligibility use at least 4 at ≥ 1080 px (9:16) | **To capture** |
| 7" and 10" tablet screenshots | Optional | Only needed if tablets are targeted |

Suggested phone screenshots, in order:

1. Radar screen with a few devices and trend arrows
2. Devices list showing a tracker flagged with a confidence level
3. Protect hub (room sweep, car sweep, camera finder, stalkerware check)
4. Stalkerware check result ("No known stalkerware found")
5. A device's details with Locate / Hunt
6. Settings: retention, wipe all data, discreet mode
7. Evidence export share sheet or the HTML report

Screenshot hygiene: use a test environment. **Blank out or avoid real MAC addresses, SSIDs and
locations** belonging to other people. Don't show the calculator disguise as the main image,
and don't show police alerts in screenshot 1.

## Content rating (IARC questionnaire)

Play Console → Policy and programs → App content → **Content rating**.

| Question area | Answer |
|---|---|
| Category | **"Utility, Productivity, Communication, or Other"**. Not a game, social network, store or news/reference app. Category names may be worded slightly differently in the live questionnaire |
| Violence, blood, sexual content, nudity, profanity, crude humour | No |
| Controlled substances (drugs, alcohol, tobacco) | No |
| Gambling or simulated gambling | No |
| Users can interact or exchange content with each other | **No** (no accounts, chat or uploads) |
| Shares the user's current physical location with other users | **No**. Location is stored only on the device. Exports are sent manually by the user |
| Allows users to purchase digital goods | No |
| Unrestricted internet access / web browser | No (the Play build has no internet permission) |
| Contains references to crime, or fear-themed content? | Answer **No** unless the questionnaire wording clearly covers it. The app has safety guidance and helplines, not violent or frightening content |

Expected result: the lowest age ratings (for example PEGI 3 / ESRB Everyone / ACB G). The
content rating is separate from the **target audience** below.

## Target audience and content

Play Console → App content → **Target audience and content**.

- **Target age group: 18 and over only.** Reasons:
  - The app is built for adults dealing with stalking, domestic and family violence and
    covert surveillance. Its help resources (for example 1800RESPECT) are adult services.
  - It uses location while monitoring in the background, the installed-app list (`QUERY_ALL_PACKAGES`), camera and
    microphone, and records nearby people's device identifiers. That's not suitable for
    children, and any under-18 audience would bring in the **Families policy** (stricter
    rules on location, permissions and data).
  - Discreet mode (calculator disguise) and police-equipment alerts are adult-safety
    features.
- "Could your store listing unintentionally appeal to children?" **No**: no cartoons, games
  or child-oriented language.
- Not part of "Designed for Families".

## Other App content declarations

Answer these in Console. The policy reasoning is in
[`policy-declarations.md`](policy-declarations.md) (written by agent a02):

- **Privacy policy:** URL of the hosted `PRIVACY.md`
- **Ads:** No
- **App access:** "All functionality is available without special access" (no login). If
  the reviewer needs Bluetooth devices nearby to see results, say so in the notes.
- **Data safety:** see [`data-safety.md`](data-safety.md)
- **Government app:** No
- **Financial features:** None
- **Health:** No health features
- **News app:** No
- **Sensitive permissions:** all-packages visibility (`QUERY_ALL_PACKAGES`) and foreground
  service type `location`. a02's branch removes `ACCESS_BACKGROUND_LOCATION` and uses a
  user-started location foreground service instead. If review asks for background location,
  follow the fallback in `policy-declarations.md`
- **Advertising ID:** the app doesn't use it

## Listing risks to watch

- **Calculator disguise.** Play's Deceptive Behavior and impersonation rules apply to apps
  that pretend to be something else. The disguise is opt-in, needs the user to set a PIN, and
  is a recognised personal-safety pattern, but explain it plainly in the listing (as it is
  now: "Disguise the app as a working calculator") and in reviewer notes. Never use the
  calculator icon or name in the listing itself.
- **Police-equipment alerts.** Keep the situational-awareness framing everywhere: listing,
  screenshots, promo text and release notes.
- **Stalkerware policy.** RFWatch *detects* stalkerware and doesn't monitor anyone. Make
  that clear if a reviewer asks.
