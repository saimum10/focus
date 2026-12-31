#!/usr/bin/env bash
# Checks that collect-and-verify-apks.sh accepts a good set of APKs and rejects bad ones.
# Needs no Android SDK and no real APK: each fake "APK" is a zip with a few text fields,
# and small stand-ins for aapt2, apksigner and zipalign print them the way the real tools do.
# The real tools are still what CI uses on the real APKs, in the step after the build.
set -euo pipefail

SCRIPT="$(cd "$(dirname "$0")" && pwd)/collect-and-verify-apks.sh"
GRADLE_KTS="$(cd "$(dirname "$0")/../.." && pwd)/app/build.gradle.kts"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
TOOLS="$WORK/sdk/build-tools/36.0.0"
mkdir -p "$TOOLS"

cat > "$TOOLS/aapt2" <<'STUB'
#!/usr/bin/env bash
apk="${@: -1}"
field() { unzip -p "$apk" meta | sed -n "s/^$1=//p"; }
case "$2" in
  badging)
    echo "package: name='com.focus.app' versionCode='$(field code)' versionName='$(field name)'"
    echo "sdkVersion:'$(field min)'"
    echo "targetSdkVersion:'$(field target)'" ;;
  xmltree) if [ "$(field testonly)" = yes ]; then echo "A: android:testOnly(0x01010272)=true"; fi ;;
  permissions) field permission | sed "s/.*/uses-permission: name='&'/" ;;
esac
STUB
cat > "$TOOLS/apksigner" <<'STUB'
#!/usr/bin/env bash
apk="${@: -1}"
signer="$(unzip -p "$apk" meta | sed -n 's/^signer=//p')"
[ -n "$signer" ] || exit 1
echo "Signer #1 certificate DN: CN=$signer"
echo "Signer #1 certificate SHA-256 digest: $(printf %s "$signer" | sha256sum | cut -d' ' -f1)"
STUB
printf '#!/bin/sh\nexit 0\n' > "$TOOLS/zipalign"
chmod +x "$TOOLS"/*

value() { sed -nE "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*\"?([^\" ]+)\"?.*/\\1/p" "$GRADLE_KTS" | head -n 1; }

make_apk() { # <abi|universal> [field=value ...]
  local abi="$1"; shift
  python3 - "$WORK/proj/app/build/outputs/apk/release/app-$abi-release.apk" "$abi" \
    "code=$(value versionCode)" "name=$(value versionName)" "min=$(value minSdk)" "target=$(value targetSdk)" "$@" <<'PY'
import sys, zipfile
path, abi = sys.argv[1:3]
fields = {"signer": "Release", "testonly": "no",
          "permission": "android.permission.RECEIVE_BOOT_COMPLETED"}
fields.update(a.split("=", 1) for a in sys.argv[3:])
machines = {"arm64-v8a": 183, "armeabi-v7a": 40, "x86": 3, "x86_64": 62}
with zipfile.ZipFile(path, "w") as z:
    z.writestr("meta", "".join(f"{k}={v}\n" for k, v in fields.items()))
    for a in fields.get("libs", ",".join(machines) if abi == "universal" else abi).split(","):
        machine = int(fields.get("machine", machines[a]))
        z.writestr(f"lib/{a}/libx.so", b"\x7fELF" + bytes(14) + machine.to_bytes(2, "little"))
PY
}

fresh() {
  rm -rf "$WORK/proj"
  mkdir -p "$WORK/proj/app/build/outputs/apk/release"
  cp "$GRADLE_KTS" "$WORK/proj/app/"
  local a
  for a in arm64-v8a armeabi-v7a x86 x86_64 universal; do make_apk "$a"; done
}

apk_path() { echo "$WORK/proj/app/build/outputs/apk/release/app-$1-release.apk"; }

FAILED=0
run() { # <label> <expected error text, or empty for success>
  local out status=0
  out="$(cd "$WORK/proj" && ANDROID_HOME="$WORK/sdk" GITHUB_STEP_SUMMARY=/dev/null bash "$SCRIPT" 2>&1)" || status=$?
  if { [ -z "$2" ] && [ "$status" -eq 0 ]; } || { [ -n "$2" ] && [ "$status" -ne 0 ] && [[ "$out" == *"$2"* ]]; }; then
    echo "PASS  $1"
  else
    echo "FAIL  $1 (exit $status)"; printf '%s\n' "$out"; FAILED=1
  fi
}

fresh; run "a good set of 5 APKs" ""
for a in arm64-v8a armeabi-v7a x86 x86_64 universal; do
  if [ ! -s "$WORK/proj/dist/fOCUS-$(value versionName)-$a.apk" ]; then
    echo "FAIL  missing published name for $a"; FAILED=1
  fi
done
fresh; cp "$(apk_path x86)" "$(apk_path arm64-v8a)"; run "a renamed APK" "must contain only 'arm64-v8a'"
fresh; make_apk x86 machine=62; run "a library for the wrong CPU" "not built for their ABI"
fresh; make_apk universal libs=x86; run "a universal APK lacking an ABI" "lacks native libs"
fresh; make_apk x86 "signer=Android Debug"; run "a debug-signed APK" "debug certificate"
fresh; make_apk x86 signer=Other; run "two signing keys" "different key than the other"
fresh; make_apk x86 signer=; run "an unsigned APK" "apksigner rejected"
fresh; make_apk x86 permission=android.permission.INTERNET; run "INTERNET permission" "requests android.permission.INTERNET"
fresh; make_apk x86 code=999; run "a different version" "expected"
fresh; make_apk x86 testonly=yes; run "a testOnly APK" "must not be testOnly"
fresh; rm "$(apk_path x86)"; run "a missing APK" "Expected exactly one APK"

exit "$FAILED"
