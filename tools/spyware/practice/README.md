# Practice apps

Six tiny apps that look, to the spyware check, like kinds of spyware. Each asks for the access that kind asks for and
does nothing with it. The two services have empty bodies, no app has internet access, and nothing is read, kept, logged
or sent.

**Put them on an emulator only. Never on a real phone**, neither yours nor anyone else's. On a real phone they would set
off real warnings, and one of them hides its own icon.

They are a build of their own, not part of `settings.gradle.kts` in the main folder, so nothing here can ship in RF Watch.
Never commit the built APKs.

| Folder | Package (`com.rfwatch.practice.` +) | What it is like |
| --- | --- | --- |
| hidden | hidden | Switches its own icon off when opened |
| accessibility | accessibility | Can read the screen (Accessibility) |
| notifications | notifications | Can read notifications |
| oldtarget | oldtarget | Made for a very old Android (targetSdk 22) |
| address | address | Has an address from the stalkerware list in its code (`https://spyx.com/`, never opened) |
| copied | copied | Calls itself "System Service" |

## Build

From the main folder, with `ANDROID_HOME` pointing at the Android SDK:

    ./gradlew -p tools/spyware/practice assembleDebug

The APKs are in `tools/spyware/practice/<folder>/build/outputs/apk/debug/`.

## Put them on an emulator

Run these from `tools/spyware/practice`. Check first that the only device listed is an emulator (`emulator-5554` or
similar), and name it with `-s`.

    adb devices
    E=emulator-5554
    for a in hidden accessibility notifications address copied; do
      adb -s $E install -g $a/build/outputs/apk/debug/$a-debug.apk
    done
    # Android 14 and later refuse an app this old unless told otherwise. Leave the flag out on older emulators.
    adb -s $E install -g --bypass-low-target-sdk-block oldtarget/build/outputs/apk/debug/oldtarget-debug.apk

## Switch on by hand

    # Hidden icon: open it once, so it switches its icon off.
    adb -s $E shell am start -n com.rfwatch.practice.hidden/.MainActivity
    # Accessibility. This replaces the list of switched-on services, which is empty on a fresh emulator.
    adb -s $E shell settings put secure enabled_accessibility_services com.rfwatch.practice.accessibility/com.rfwatch.practice.accessibility.ReaderService
    adb -s $E shell settings put secure accessibility_enabled 1
    # Notification access.
    adb -s $E shell cmd notification allow_listener com.rfwatch.practice.notifications/com.rfwatch.practice.notifications.ReaderService
    # Stop battery limits for the two that ask.
    adb -s $E shell dumpsys deviceidle whitelist +com.rfwatch.practice.accessibility
    adb -s $E shell dumpsys deviceidle whitelist +com.rfwatch.practice.notifications

Location "all the time" may need switching on in the app's settings if `-g` didn't grant it.

## Test

With a full edition of RF Watch (not `play`, which can't list apps) and the six apps on the emulator, run
`PracticeAppsDeviceTest` (`app/src/androidTest`). It is skipped on a real phone and when the apps aren't there.

## Remove

    for a in hidden accessibility notifications oldtarget address copied; do adb -s $E uninstall com.rfwatch.practice.$a; done
