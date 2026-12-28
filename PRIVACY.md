# RFWatch Privacy Policy

**Effective date:** 28 December 2026
**App:** RFWatch (Android package `com.rfwatch.app`)
**Developer:** Jorden Armstrong ("we", "us")
**Contact:** <https://github.com/plusmalias/rfwatch/issues>, or the contact details on
<https://github.com/plusmalias>

## The short version

- RFWatch has **no accounts, no analytics, no advertising, no crash reporting and no cloud
  service**. We, the developer, **do not receive any of your data**.
- Everything RFWatch records stays **on your phone**, in a database encrypted with SQLCipher.
- The **standard build** (the "offline" build, which is the one published on Google Play)
  **does not have the Android `INTERNET` permission**, so it cannot send data anywhere.
- The **maps build** ("mapsOnline", distributed separately on GitHub) connects to the
  internet **only** to download OpenStreetMap map tiles. See [Map tiles](#map-tiles-maps-build-only).
- Data you choose to **export** leaves the app only when you share it yourself.

## What RFWatch handles, and why

RFWatch is a counter-surveillance and radio situational-awareness tool. To work it needs to
read the radio environment and your phone's position. The table lists everything it touches.
"Stored" means written to the encrypted on-device database. Nothing in this table is sent to
us or to anyone else.

| Data | Why | What happens to it |
|---|---|---|
| **Bluetooth observations** of nearby devices: hardware (MAC) address, advertised name, advertisement payload (manufacturer and service data), signal strength (RSSI), time | Detect item trackers, cameras, skimmers, drones and other devices; follower detection; direction and position estimates | Stored |
| **Wi-Fi observations**: network names (SSID), access-point addresses (BSSID), security type, band, signal strength, time; Wi-Fi RTT distance where your phone supports it | Detect cameras, evil-twin networks, attack tools and fleet/vehicle routers; position estimates | Stored |
| **Cellular information**: serving and neighbouring cell identities, radio type and signal strength | Heuristic IMSI-catcher ("stingray") check | Analysed in memory. Only HIGH-level alerts, with a short summary of the cell, are stored |
| **Precise and approximate location** (GPS / network location), compass heading | Tag sightings with where they were heard, drive-by position estimates, follower detection across places, Home watch, the map | Stored with sightings, events and devices |
| **Background location** (only while you have started monitoring; a persistent notification is shown) | Keep detecting trackers and followers while the app is not on screen | Stored as above |
| **List of installed apps** with their requested permissions, signing certificate and install source | The on-demand **stalkerware check** compares installed apps with public stalkerware and spyware indicators | Analysed in memory when you tap "Scan this phone". Only a summary is stored: the number of apps checked and the names of apps rated critical or high risk, with the reasons |
| **Camera frames** | **Camera finder** (IR LED finder and lens-glint finder), only while that screen is open | Analysed live in memory. **Never recorded, saved or sent** |
| **Microphone audio** | **Ultrasonic beacon check**, about 20 seconds, only when you start it | Analysed in memory. **Audio is never recorded, saved or sent**. Only the result (for example, whether a 17–22 kHz beacon was heard) is stored |
| **Things you enter**: device nicknames, "mine" / "trusted" marks, your Home location, settings | Organise your results, reduce false alarms | Stored |
| **Discreet-mode PIN** | Unlock the calculator disguise | Stored only as a salted hash, never in plain form |
| **Biometric / screen-lock unlock** | Optional app lock | Handled entirely by Android. RFWatch never receives your fingerprint, face or PIN data |

### Information about other people's devices

Radio scanning necessarily picks up devices that belong to other people nearby (their
phones, headphones, cars and Wi-Fi networks). RFWatch stores these observations only on your
phone so it can tell the difference between ordinary background devices and something that
keeps following you. It does not try to identify the people who own those devices. Please
treat this data with care and use RFWatch lawfully (see "Responsible use" in the [README](README.md)).

## What RFWatch does not do

- It does not collect your name, email, phone number, contacts, messages, call logs,
  photos, files or browsing history.
- It does not use advertising IDs, analytics SDKs, crash-reporting SDKs or tracking pixels.
- It does not sell, rent or share data with anyone.
- It does not upload scan data, location or app lists, in any build.

## Map tiles (maps build only)

The **mapsOnline** build is published on GitHub, not on Google Play. When you open its map
screen it downloads street-map images ("tiles") over HTTPS from the OpenStreetMap
Foundation's tile server, `tile.openstreetmap.org` (through the osmdroid map library). Like
any web request, the tile server receives:

- your phone's **IP address**,
- which map tiles were requested, which shows the **area you are looking at** (this is often
  around where you are),
- a User-Agent header identifying the app and version (`RFWatch/<version> (Android; osmdroid)`).

No scan records, device lists, alerts or exact GPS coordinates are sent. Tiles are cached in
the app's private cache folder. The OpenStreetMap Foundation's handling of this data is
covered by its own policy: <https://osmfoundation.org/wiki/Privacy_Policy>. You can avoid all
network use by installing the standard (offline) build instead.

## Exports and sharing

"Export evidence report" and "Export all data" create HTML, CSV, JSON and KML files in the
app's private cache folder and open Android's share sheet. The files go **only where you
choose to send them** (for example, email to a lawyer or a support worker). Once shared, they
are handled by the app or person you sent them to. Exports may contain locations and device
details, so share them carefully. Map links in reports point to openstreetmap.org and are
opened only if you or the recipient tap them.

Spoken alerts use your phone's text-to-speech engine. The text is short (for example,
"Possible police equipment"), and how it is processed depends on the speech engine installed on
your phone.

## Storage, security and backups

- The database is encrypted at rest with **SQLCipher**. Its key is wrapped by a key held in
  the **Android Keystore** (hardware-backed where the phone supports it).
- RFWatch opts out of Android cloud backup and device-to-device transfer, so its database,
  settings and files are not copied to Google Drive or a new phone.
- In discreet mode, screenshots and the Recents preview are blocked.

## Retention and deletion

- **Automatic purge:** sightings, alerts and log entries older than your retention setting
  are deleted automatically. The default is **30 days**, and you can set 1–90 days in
  Settings. The purge runs about every 6 hours.
- The **device list** (each device's identifiers, last seen time and last observed location)
  and your nicknames and "mine" / "trusted" marks are kept until you delete them, so that
  RFWatch keeps recognising devices you have already reviewed.
- **Settings → Wipe all data** deletes everything in the database straight away.
- **Uninstalling** RFWatch, or clearing its storage in Android Settings, removes all of its
  data, including cached map tiles and export files.

Because we never receive your data, we cannot view, correct or delete it for you, and there
is nothing for us to hand over to anyone. You are in full control of it on your device.

## Permissions

| Permission | Used for |
|---|---|
| Nearby devices (Bluetooth scan / connect), Nearby Wi-Fi devices | Scanning; short user-initiated Bluetooth connections to read a device's information or make a tracker play a sound |
| Location (precise, approximate, background) | Required by Android for Bluetooth and Wi-Fi scan results; tagging sightings; follower detection; maps |
| Phone state | Reading cell information for the IMSI-catcher check |
| Query all packages | Stalkerware check |
| Camera | Camera finder only |
| Microphone | Ultrasonic beacon check only |
| Notifications, foreground service, wake lock, vibrate | Alerts and background monitoring |
| Biometric | Optional app lock |
| Internet, network state (**mapsOnline build only**) | Downloading map tiles |

Camera and microphone are requested only when you open the tool that needs them.

## Children

RFWatch is not directed at children and is intended for adults (18+).

## Changes to this policy

If RFWatch's data handling changes, this policy will be updated in the same public
repository before the change is released, and the effective date above will change. The full
history is available in the repository's commit log.

## Contact

Questions or concerns: open an issue at <https://github.com/plusmalias/rfwatch/issues>.
Please don't post sensitive personal details in a public issue. For private contact, use the
details on <https://github.com/plusmalias>.

If you are in Australia and think your privacy has been mishandled, you can also contact the
Office of the Australian Information Commissioner (<https://www.oaic.gov.au>).
