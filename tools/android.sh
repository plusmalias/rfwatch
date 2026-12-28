#!/usr/bin/env bash
# Build, test and install an Android app with one command.
# Settings for this app live in tools/android.conf. Works on macOS and Linux.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

APP_MODULE="app"
INSTALL_VARIANT="debug"
CHECK_TASKS="testDebugUnitTest lintDebug assembleDebug"
MUST_NOT_CONTAIN=""
OPEN_SECONDS=60   # how long the app may take to show its first screen
STAY_SECONDS=8    # how long it must then stay open
# shellcheck source=/dev/null
[ -f tools/android.conf ] && . tools/android.conf

OUT="$ROOT/build/android-sh"

usage() {
  cat <<'EOF'
Usage: bash tools/android.sh <command>

  doctor             check that this computer has what it needs
  check              run the tests and build every edition
  install [variant]  build, install on the connected phone, check it opens
  go [variant]       check, then install only if everything passed
  verify             check the built apps don't ask for forbidden permissions
  crash              show this app's latest crash from the phone
  smoke              open the installed app and check it stays open

If more than one phone is connected, set ANDROID_SERIAL to choose one.
EOF
}

say()  { printf '\n== %s\n' "$*"; }
has()  { grep -qF -- "$1" <<<"$2"; }  # has TEXT IN: no pipe, so a match is never lost
fail() { printf '\nFAILED: %s\n' "$*" >&2; exit 1; }

# --- finding tools -----------------------------------------------------------

sdk_dir() {
  local d
  d="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [ -z "$d" ] && [ -f local.properties ]; then
    d="$(sed -n 's/^sdk\.dir=//p' local.properties | tail -1)"
  fi
  if [ -z "$d" ]; then
    for c in "$HOME/Library/Android/sdk" "$HOME/Android/Sdk"; do
      if [ -d "$c" ]; then d="$c"; break; fi
    done
  fi
  printf '%s' "$d"
}

find_adb() {
  local sdk; sdk="$(sdk_dir)"
  if [ -n "$sdk" ] && [ -x "$sdk/platform-tools/adb" ]; then echo "$sdk/platform-tools/adb"
  elif command -v adb >/dev/null 2>&1; then command -v adb
  elif [ -x "$HOME/platform-tools/adb" ]; then echo "$HOME/platform-tools/adb"
  else return 1; fi
}

find_aapt2() {
  local sdk found
  sdk="$(sdk_dir)"
  [ -n "$sdk" ] && [ -d "$sdk/build-tools" ] || return 1
  found="$(find "$sdk/build-tools" -maxdepth 2 -name aapt2 | sort | tail -1)"
  [ -n "$found" ] || return 1
  echo "$found"
}

# Sets ADB and ANDROID_SERIAL, or stops with a reason a person can act on.
need_phone() {
  ADB="$(find_adb)" || fail "adb not found. Install Android platform-tools."
  local all ready count
  all="$("$ADB" devices | sed 1d | grep -v '^[[:space:]]*$' || true)"
  if [ -n "${ANDROID_SERIAL:-}" ]; then
    grep -qxF "$ANDROID_SERIAL device" <<<"$(awk '{print $1, $2}' <<<"$all")" \
      || fail "phone $ANDROID_SERIAL is not connected and ready."
    export ANDROID_SERIAL
    return
  fi
  ready="$(printf '%s\n' "$all" | awk '$2=="device"{print $1}')"
  count="$(printf '%s' "$ready" | grep -c . || true)"
  if [ "$count" -eq 1 ]; then
    ANDROID_SERIAL="$ready"; export ANDROID_SERIAL
  elif [ "$count" -gt 1 ]; then
    fail "more than one phone is connected. Choose one with ANDROID_SERIAL=<id>:
$ready"
  elif has unauthorized "$all"; then
    fail "the phone hasn't allowed this computer. Unlock it and accept the USB debugging prompt."
  else
    fail "no phone found. Plug it in and turn on USB debugging."
  fi
}

# --- reading build output ----------------------------------------------------

# Gradle writes output-metadata.json beside each APK. Prints "variant|appId|apkPath".
list_builds() {
  local dir="$APP_MODULE/build/outputs/apk" m
  [ -d "$dir" ] || return 0
  find "$dir" -name output-metadata.json | sort | while IFS= read -r m; do
    local variant app file
    variant="$(sed -n 's/.*"variantName": *"\([^"]*\)".*/\1/p' "$m" | head -1)"
    app="$(sed -n 's/.*"applicationId": *"\([^"]*\)".*/\1/p' "$m" | head -1)"
    file="$(sed -n 's/.*"outputFile": *"\([^"]*\)".*/\1/p' "$m" | head -1)"
    if [ -f "$(dirname "$m")/$file" ]; then echo "$variant|$app|$(dirname "$m")/$file"; fi
  done
}

pick_build() {
  BUILD="$(list_builds | grep "^$1|" | head -1 || true)"
  [ -n "$BUILD" ] || fail "no built app found for '$1'. Run: bash tools/android.sh install $1"
  APP_ID="$(echo "$BUILD" | cut -d'|' -f2)"
  APK="$(echo "$BUILD" | cut -d'|' -f3-)"
}

capitalise() { printf '%s%s' "$(printf '%s' "$1" | cut -c1 | tr '[:lower:]' '[:upper:]')" "$(printf '%s' "$1" | cut -c2-)"; }

# --- commands ----------------------------------------------------------------

cmd_doctor() {
  local bad=0 sdk
  if command -v java >/dev/null 2>&1 && java -version >/dev/null 2>&1; then
    echo "ok       Java: $(java -version 2>&1 | grep version | head -1)"
  else echo "missing  Java. Install JDK 17 (Temurin is free)."; bad=1; fi
  sdk="$(sdk_dir)"
  if [ -n "$sdk" ] && [ -d "$sdk" ]; then echo "ok       Android SDK: $sdk"
  else echo "missing  Android SDK. Installing Android Studio includes it."; bad=1; fi
  if find_aapt2 >/dev/null; then echo "ok       Android build-tools"
  else echo "missing  Android build-tools. Add them in Android Studio's SDK Manager."; bad=1; fi
  if ADB="$(find_adb)"; then
    echo "ok       adb: $ADB"
    local n; n="$("$ADB" devices | awk 'NR>1 && $2=="device"' | grep -c . || true)"
    if [ "$n" -gt 0 ]; then echo "ok       phone connected ($n)"
    else echo "note     no phone connected (only needed to install)"; fi
  else echo "missing  adb. Install Android platform-tools."; bad=1; fi
  [ "$bad" -eq 0 ] || fail "fix the lines marked missing, then run doctor again."
}

cmd_check() {
  say "Testing and building"
  # shellcheck disable=SC2086  # CHECK_TASKS is a list of words on purpose
  ./gradlew $CHECK_TASKS --console=plain
  cmd_verify
  say "All checks passed"
}

# Fails if a built APK's manifest contains something its edition promises not to.
cmd_verify() {
  [ -n "$MUST_NOT_CONTAIN" ] || { echo "No rules in tools/android.conf, nothing to verify."; return 0; }
  local aapt2 builds bad=0 rule edition text variant app apk dump matched
  aapt2="$(find_aapt2)" || fail "Android build-tools not found, so the built apps can't be checked."
  builds="$(list_builds)"
  [ -n "$builds" ] || fail "nothing is built yet, so there is nothing to verify."
  say "Checking permissions in the built apps"
  for rule in $MUST_NOT_CONTAIN; do
    edition="${rule%%:*}"; text="${rule#*:}"; matched=0
    while IFS='|' read -r variant app apk; do
      case "$variant" in "$edition"*) ;; *) continue ;; esac
      matched=1
      dump="$("$aapt2" dump xmltree --file AndroidManifest.xml "$apk")" || fail "could not read $apk"
      # An unreadable manifest must not pass for a clean one.
      has "\"$app\"" "$dump" || fail "could not read the manifest in $apk"
      if has "\"$text\"" "$dump"; then
        echo "BAD  $variant contains $text"; bad=1
      else
        echo "ok   $variant has no $text"
      fi
    done <<EOF
$builds
EOF
    if [ "$matched" -eq 0 ]; then echo "--   $edition isn't built here, skipped $text"; fi
  done
  [ "$bad" -eq 0 ] || fail "a built app contains something its edition promises not to."
}

cmd_install() {
  local variant="${1:-$INSTALL_VARIANT}" out
  need_phone
  say "Building $variant"
  ./gradlew ":$APP_MODULE:assemble$(capitalise "$variant")" --console=plain
  pick_build "$variant"
  say "Installing $APP_ID on $ANDROID_SERIAL"
  # Updates in place, which keeps the app's data. Never uninstalls: that would erase it.
  if ! out="$("$ADB" install -r "$APK" 2>&1)"; then
    echo "$out"
    case "$out" in
      *UPDATE_INCOMPATIBLE*|*signatures*)
        fail "the copy on the phone was signed by a different computer or key, so Android won't update it.
Uninstalling it would work but ERASES the app's data on the phone. Export anything you need first." ;;
      *VERSION_DOWNGRADE*)
        fail "the phone has a newer version than this one. Raise versionCode in $APP_MODULE/build.gradle.kts." ;;
      *) fail "the phone refused the app (reason above)." ;;
    esac
  fi
  smoke
}

smoke() {
  say "Opening the app"
  mkdir -p "$OUT"
  local since pid screen shown="" waited=0
  # The phone's own clock, so older crashes aren't mistaken for this one.
  since="$("$ADB" shell date +%s | tr -d '\r').000"
  "$ADB" shell am force-stop "$APP_ID"
  # Ask the phone which icon is active, because an app can swap its launcher entry.
  screen="$("$ADB" shell cmd package resolve-activity --brief -a android.intent.action.MAIN \
    -c android.intent.category.LAUNCHER "$APP_ID" | tr -d '\r' | tail -1)"
  case "$screen" in "$APP_ID"/*) ;; *) fail "$APP_ID has no icon to open on this phone." ;; esac
  "$ADB" shell am start -n "$screen" >/dev/null

  # A running process can still be a blank screen, so wait for Android to report a drawn one.
  while [ "$waited" -lt "$OPEN_SECONDS" ]; do
    if has "Displayed $APP_ID/" "$("$ADB" logcat -d -v epoch -T "$since" -s ActivityTaskManager:I ActivityManager:I 2>/dev/null || true)"; then
      shown=1; break
    fi
    if has "Process: $APP_ID," "$(crash_log "$since")"; then break; fi
    sleep 2; waited=$((waited + 2))
  done
  [ -z "$shown" ] || sleep "$STAY_SECONDS"

  "$ADB" exec-out screencap -p >"$OUT/screen.png" 2>/dev/null || true
  pid="$("$ADB" shell pidof "$APP_ID" | tr -d '\r' || true)"
  crash_log "$since" >"$OUT/crash.txt"   # after the process check, so no crash slips between
  if has "Process: $APP_ID," "$(cat "$OUT/crash.txt")"; then
    cat "$OUT/crash.txt"; fail "the app crashed when it opened."
  fi
  [ -n "$pid" ] || fail "the app closed by itself soon after opening."
  [ -n "$shown" ] || fail "the app started but showed nothing within $OPEN_SECONDS seconds. If the phone is locked, unlock it and try again."
  echo "The app opened and stayed open. Screenshot: $OUT/screen.png"
}

crash_log() { "$ADB" logcat -d -b crash -v epoch -T "$1" 2>/dev/null || true; }

cmd_smoke() { need_phone; pick_build "$INSTALL_VARIANT"; smoke; }

cmd_crash() {
  need_phone; pick_build "$INSTALL_VARIANT"
  local log; log="$("$ADB" logcat -d -b crash 2>/dev/null || true)"
  if ! has "Process: $APP_ID," "$log"; then echo "No recent crash from $APP_ID."; return 0; fi
  # Print from the last "FATAL EXCEPTION" that belongs to this app.
  printf '%s\n' "$log" | awk -v app="Process: $APP_ID," '
    /FATAL EXCEPTION/ { if (mine) last=buf; buf=""; mine=0 }
    { buf = buf $0 "\n" }
    index($0, app) { mine=1 }
    END { if (mine) last=buf; printf "%s", last }'
}

case "${1:-}" in
  doctor)  cmd_doctor ;;
  check)   cmd_check ;;
  verify)  cmd_verify ;;
  install) cmd_install "${2:-}" ;;
  go)      need_phone; cmd_check; cmd_install "${2:-}" ;;
  smoke)   cmd_smoke ;;
  crash)   cmd_crash ;;
  ""|-h|--help|help) usage ;;
  *) usage; fail "unknown command '$1'" ;;
esac
