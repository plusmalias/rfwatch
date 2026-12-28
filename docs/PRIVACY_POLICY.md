# Privacy Policy — RFWatch (Google Play Edition)

**Effective date:** 2026-12-28

RFWatch is an offline-first personal privacy and radio-scanning utility.

## Data Collection & Sharing
- **No data is collected, transmitted, or shared by RFWatch.**
- The Google Play edition of RFWatch does **not** request the Android `INTERNET` permission and cannot connect to external servers.
- Bluetooth, Wi-Fi and cellular records, location samples, alerts and device names you enter are kept on your device in a SQLCipher-encrypted database. Its key is protected by the Android Keystore.
- App settings, including a salted hash of your PIN if you set one, are kept in the app's private storage outside that database.
- When you export, the report files are **not encrypted**. The latest export stays in the app's private cache until the next export, until you use **Wipe all data**, or until you clear the app's cache or uninstall. Where a shared copy goes is your choice.
- Android cloud backup and device-to-device transfer are turned off for this app's data.
- If spoken alerts are on, the alert text is passed to the text-to-speech engine chosen on your phone, which has its own privacy policy.

## Permissions Used
- **Bluetooth (`BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT`) & Wi-Fi (`NEARBY_WIFI_DEVICES`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_STATE`):** Used on-device to detect nearby radios and identify trackers. RFWatch connects to a nearby Bluetooth device only when you tap to inspect it or make it play a sound.
- **Location (`ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`):** Required by Android to read radio scan results and estimate where a device was observed on your phone. Used while monitoring is running, including when the app is in the background with its monitoring notification showing. This edition does not request "Allow all the time" location.
- **Phone state (`READ_PHONE_STATE`):** Used locally to read serving and neighbor cellular tower metadata for anomaly checks. No phone numbers, call logs, or SMS contents are accessed.
- **Camera (`CAMERA`, optional):** Accessed only when you open the Camera Finder tool to help visually inspect for IR LEDs or lens glints. No photos or videos are saved or uploaded.
- **Microphone (`RECORD_AUDIO`, optional):** Accessed only when you run the 20-second Ultrasonic Check. Audio is analyzed in memory to measure high-frequency tones and is never recorded or stored.
- **Notifications (`POST_NOTIFICATIONS`) & Biometric (`USE_BIOMETRIC`):** Used for local alerts and optional app lock.
- **Start-up (`RECEIVE_BOOT_COMPLETED`):** Used only to remind you, after a phone restart, that monitoring is off. Nothing is scanned until you open the app.

## User Control & Deletion
- You control retention inside **Settings** (1–90 days, 30 by default). Older sightings, alerts and log entries are deleted automatically while monitoring runs. The device list is kept until you wipe, including where each device was last observed, when it was seen, and your own marks and names.
- If you set a Home, its location and the list of devices learned there are also kept, whatever the retention setting, until you use **Clear Home**, move Home or wipe. Clearing Home does not remove those devices from the device list.
- You can export your data locally (HTML/CSV/JSON/KML) via the Android share sheet whenever you choose, or use **Wipe all data** in Settings to erase the whole scan database, including Home, and the latest export file. That does not remove app settings; clear the app's storage in Android Settings, or uninstall, to remove everything. Copies you have already shared are not affected.

## Contact
Add your public support email or GitHub issues URL before publishing this policy.
