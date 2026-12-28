# Working on RF Watch

RF Watch is an Android app in Kotlin and Jetpack Compose. `:core` holds the detection logic and has no Android code. `:app` holds the screens and the scanning.

## Before you say a change is done

- Run `bash tools/android.sh check`. It runs the tests, builds all three editions and checks their permissions.
- For a quick check of detection logic alone, run `./gradlew :core:test`.
- Fix a failing test by fixing the code. Don't delete, skip or loosen a test to make it pass.
- Report what you ran and what failed.

## Promises the app makes

- `offline` and `play` never get internet access. Only `mapsOnline` does, for map tiles.
- `play` has no installed-app listing, no background location and no Calculator disguise.
- If a check about these fails, the app is wrong. Don't edit `tools/android.conf` to make it pass.

## Ask the person first

- Installing on their phone (`bash tools/android.sh install`).
- Uninstalling the app or clearing its data. That permanently erases their saved scans.
- Pushing, publishing a release or uploading to Google Play.

Never commit signing keys, passwords, `keystore.properties` or `local.properties`.
