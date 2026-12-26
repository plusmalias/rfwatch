# Privacy Policy — RFWatch (Google Play Edition)

**Effective date:** 2026-12-26

RFWatch is an offline-first personal privacy and radio-scanning utility.

## Data Collection & Sharing
- **No data is collected, transmitted, or shared by RFWatch.**
- The Google Play edition of RFWatch does **not** request the Android `INTERNET` permission and cannot connect to external servers.
- All Bluetooth, Wi-Fi, cellular metadata, location samples, alerts, and notes remain exclusively on your device inside a SQLCipher-encrypted database protected by a key stored in the Android Keystore.

## Permissions Used
- **Bluetooth (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`) & Wi-Fi (`NEARBY_WIFI_DEVICES`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`):** Used strictly on-device to detect nearby radios and identify common consumer beacons or trackers.
- **Location (`ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`):** Required by Android to read radio scan results and estimate where a device was observed on your phone. Used only while scanning is active.
- **Phone state (`READ_PHONE_STATE`):** Used locally to read serving and neighbor cellular tower metadata for anomaly checks. No phone numbers, call logs, or SMS contents are accessed.
- **Camera (`CAMERA`, optional):** Accessed only when you open the Camera Finder tool to help visually inspect for IR LEDs or lens glints. No photos or videos are uploaded or saved automatically.
- **Microphone (`RECORD_AUDIO`, optional):** Accessed only when you run the 20-second Ultrasonic Check. Audio is analyzed in memory to measure high-frequency tones and is never recorded or stored.
- **Notifications (`POST_NOTIFICATIONS`) & Biometric (`USE_BIOMETRIC`):** Used for local alerts and optional app lock.

## User Control & Deletion
- You control retention inside **Settings** (1–90 days auto-cleanup for sightings and alerts).
- You can export your data locally (HTML/CSV/JSON/KML) via the Android share sheet whenever you choose, or permanently erase everything with **Wipe all data** in Settings. Uninstalling the app also deletes all stored data.

## Contact
Add your public support email or GitHub issues URL before publishing this policy.
