#!/usr/bin/env bash
# Verifies a built RFWatch APK. Used by ci.yml and release.yml.
#
#   verify-apk.sh <apk> offline   -> FAIL if android.permission.INTERNET is requested
#   verify-apk.sh <apk> online    -> FAIL if INTERNET is missing (flavor sanity check)
#
# Both modes also FAIL unless every 64-bit native library is 16 KB page-size compatible
# (Google Play requirement for apps targeting Android 15+):
#   1. zipalign -c -P 16 : uncompressed .so entries are 16 KB aligned inside the zip
#   2. readelf           : every ELF PT_LOAD segment has p_align >= 0x4000
#
# Needs $ANDROID_HOME with build-tools 35.0.0+ (zipalign -P), and binutils readelf.
set -euo pipefail

apk="${1:?usage: verify-apk.sh <apk> offline|online}"
mode="${2:?usage: verify-apk.sh <apk> offline|online}"
[[ -f "$apk" ]] || { echo "::error::APK not found: $apk"; exit 1; }

bt_dir="${BUILD_TOOLS_DIR:-}"
if [[ -z "$bt_dir" ]]; then
  bt_dir="$(find "${ANDROID_HOME:?ANDROID_HOME not set}/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n1)"
fi
aapt2="$bt_dir/aapt2"
zipalign="$bt_dir/zipalign"
echo "== Verifying $apk ($mode) with build-tools at $bt_dir"

fail=0

# ---- 1. Permission check --------------------------------------------------------
perms="$("$aapt2" dump permissions "$apk")"
echo "$perms"
if grep -q "name='android.permission.INTERNET'" <<<"$perms"; then
  has_internet=1
else
  has_internet=0
fi
case "$mode" in
  offline)
    if [[ $has_internet -eq 1 ]]; then
      echo "::error file=$apk::Offline flavor requests android.permission.INTERNET — it must not."
      fail=1
    else
      echo "OK: no INTERNET permission in offline APK."
    fi
    ;;
  online)
    if [[ $has_internet -eq 0 ]]; then
      echo "::error file=$apk::mapsOnline flavor is missing android.permission.INTERNET."
      fail=1
    else
      echo "OK: mapsOnline APK has INTERNET (expected)."
    fi
    ;;
  *) echo "::error::unknown mode '$mode' (offline|online)"; exit 2 ;;
esac

# ---- 2. Zip-level 16 KB alignment of native libs ----------------------------------
if "$zipalign" -c -P 16 -v 4 "$apk" > /tmp/zipalign.log 2>&1; then
  echo "OK: zipalign -c -P 16 passed."
else
  grep -E '\.so|BAD|FAIL' /tmp/zipalign.log || tail -n 40 /tmp/zipalign.log
  echo "::error file=$apk::zipalign -c -P 16 failed: native libs not 16 KB aligned in the APK."
  fail=1
fi

# ---- 3. ELF LOAD segment alignment (64-bit ABIs only; 32-bit ABIs are exempt) ----
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
unzip -q -o "$apk" 'lib/arm64-v8a/*.so' 'lib/x86_64/*.so' -d "$tmp" 2>/dev/null || true
mapfile -t libs < <(find "$tmp" -name '*.so' | sort)
if [[ ${#libs[@]} -eq 0 ]]; then
  echo "OK: no 64-bit native libraries in APK."
fi
for so in "${libs[@]}"; do
  rel="${so#"$tmp"/}"
  # Align column is the last field of each LOAD line, e.g. 0x4000.
  bad=""
  while read -r align; do
    if (( align < 16384 )); then bad="$align"; break; fi
  done < <(readelf -lW "$so" | awk '$1=="LOAD" { print $NF }')
  if [[ -n "$bad" ]]; then
    echo "::error file=$apk::$rel has ELF LOAD alignment $bad (< 0x4000) — not 16 KB page compatible."
    fail=1
  else
    echo "OK: $rel LOAD segments 16 KB aligned."
  fi
done

if [[ $fail -ne 0 ]]; then
  echo "== $apk FAILED verification"
  exit 1
fi
echo "== $apk passed verification"
