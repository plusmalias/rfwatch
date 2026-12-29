#!/usr/bin/env bash
# Turns on RF Watch's deep scan on your own phone, from your own computer (Mac or Linux).
# It gives the app two permissions that only a computer can give, checks they took, and prints how to
# undo it. It never installs, uninstalls or clears anything, and copies nothing off the phone.
#
# Usage: tools/spyware/deep_scan.sh        (phone plugged in, USB debugging on, screen unlocked)
set -u

PKG=com.rfwatch.app
PERMS="android.permission.DUMP android.permission.PACKAGE_USAGE_STATS"

LATER="Not trying again now? Turn USB debugging off: Developer options, Revoke USB debugging authorisations, then USB debugging off. Left on, it is a risk in itself."
# Once a phone shows up at all, debugging is on, so every way out says to turn it off.
stop() { printf '%s\n' "$@" >&2; [ -z "${LIST:-}" ] || printf '%s\n' "$LATER" >&2; exit 1; }

ADB=$(command -v adb || true)
for place in ./adb "$HOME/Library/Android/sdk/platform-tools/adb" "$HOME/Android/Sdk/platform-tools/adb"; do
  [ -z "$ADB" ] && [ -x "$place" ] && ADB=$place
done
[ -n "$ADB" ] || stop "adb isn't on this computer." \
  "Get \"SDK Platform-Tools\" from developer.android.com/tools/releases/platform-tools, then run this from its folder."

# Arguments are fixed words from this script. </dev/null: adb shell would otherwise swallow our input.
phone() { "$ADB" -s "$SERIAL" shell "$@" </dev/null 2>&1 | tr -d '\r'; }

# ---- Exactly one phone
LIST=$("$ADB" devices 2>/dev/null </dev/null | tr -d '\r' | sed 1d | grep -v '^[[:space:]]*$' | grep -v '^\*')
[ -n "$LIST" ] || stop "No phone found. Check the cable carries data, and that USB debugging is on in Developer options."
if printf '%s\n' "$LIST" | grep -q 'unauthorized'; then
  stop "The phone hasn't allowed this computer yet. Unlock it, tap Allow on the USB debugging message, and run this again."
fi
[ "$(printf '%s\n' "$LIST" | wc -l | tr -d ' ')" = 1 ] || stop "More than one phone or emulator is connected. Leave only your phone plugged in." "$LIST"
printf '%s\n' "$LIST" | grep -q '[[:space:]]device$' || stop "The phone isn't ready: $LIST"
SERIAL=$(printf '%s\n' "$LIST" | awk '{print $1}')

# ---- Which edition
USER_ID=$(phone am get-current-user | tail -1)
case "$USER_ID" in ''|*[!0-9]*) USER_ID=0 ;; esac
phone pm list packages --user "$USER_ID" "$PKG" | grep -qx "package:$PKG" || stop "RF Watch isn't installed on this phone for the person using it now."
INFO=$(phone dumpsys package "$PKG")
VERSION=$(printf '%s\n' "$INFO" | sed -n 's/^ *versionName=//p' | head -1)
case "$VERSION" in
  *-play*) stop "This is the Google Play edition ($VERSION). It has no deep scan." ;;
  *-online*) EDITION="online maps edition" ;;
  *) EDITION="offline edition" ;;
esac
printf '%s\n' "$INFO" | grep -q 'android\.permission\.DUMP' || stop "RF Watch $VERSION doesn't have the deep scan yet. Update it first."
echo "Found RF Watch $VERSION ($EDITION)."

# ---- Give the two permissions, then look rather than assume
for p in $PERMS; do
  OUT=$(phone pm grant --user "$USER_ID" "$PKG" "$p")
  [ -z "$OUT" ] || printf '%s\n' "$OUT" | head -2 >&2
done
INFO=$(phone dumpsys package "$PKG")
MISSING=""
for p in $PERMS; do
  printf '%s\n' "$INFO" | grep -qF "$p: granted=true" || MISSING="$MISSING $p"
done
if [ -n "$MISSING" ]; then
  MAKER=$(phone getprop ro.product.manufacturer | tr '[:upper:]' '[:lower:]')
  case "$MAKER" in
    xiaomi|redmi|poco) HINT="On Xiaomi phones, also turn on \"USB debugging (Security settings)\" in Developer options." ;;
    oppo|oneplus|realme) HINT="On some $MAKER phones, turn on \"Disable permission monitoring\" in Developer options and restart the phone." ;;
    *) HINT="The phone may be managed by a workplace, or its maker may block this." ;;
  esac
  stop "The phone didn't accept:$MISSING" "$HINT"
fi

cat <<END
Done. The deep scan is on, and stays on after a restart or an app update.

Now turn USB debugging off again: Developer options, Revoke USB debugging authorisations, then USB debugging off.
Left on, it is a risk in itself.

To undo the deep scan later, plug the phone in with USB debugging on and run:
END
for p in $PERMS; do echo "  adb shell pm revoke --user $USER_ID $PKG $p"; done
