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

make_apk() { # <variant> <abi|universal> [field=value ...]
  local variant="$1" abi="$2"; shift 2
  python3 - "$WORK/proj/app/build/outputs/apk/$variant/app-$abi-$variant.apk" "$variant" "$abi" \
    "code=$(value versionCode)" "name=$(value versionName)" "min=$(value minSdk)" "target=$(value targetSdk)" "$@" <<'PY'
import sys, zipfile
path, variant, abi = sys.argv[1:4]
fields = {"variant": variant, "signer": "Release", "testonly": "yes" if variant == "debug" else "no",
          "permission": "android.permission.RECEIVE_BOOT_COMPLETED"}
fields.update(a.split("=", 1) for a in sys.argv[4:])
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
  mkdir -p "$WORK/proj/app/build/outputs/apk/debug" "$WORK/proj/app/build/outputs/apk/release"
  cp "$GRADLE_KTS" "$WORK/proj/app/"
  local v a
  for v in debug release; do
    for a in arm64-v8a armeabi-v7a x86 x86_64 universal; do make_apk "$v" "$a"; done
  done
}

apk_path() { echo "$WORK/proj/app/build/outputs/apk/$1/app-$2-$1.apk"; }

FAILED=0
run() { # <label> <expected error text, or empty for success>
  local out status=0
  out="$(cd "$WORK/proj" && ANDROID_HOME="$WORK/sdk" GITHUB_STEP_SUMMARY=/dev/null bash "$SCRIPT" debug release 2>&1)" || status=$?
  if { [ -z "$2" ] && [ "$status" -eq 0 ]; } || { [ -n "$2" ] && [ "$status" -ne 0 ] && [[ "$out" == *"$2"* ]]; }; then
    echo "PASS  $1"
  else
    echo "FAIL  $1 (exit $status)"; printf '%s\n' "$out"; FAILED=1
  fi
}

fresh; run "a good set of 10 APKs" ""
fresh; cp "$(apk_path debug x86)" "$(apk_path debug arm64-v8a)"; run "a renamed APK" "must contain only 'arm64-v8a'"
fresh; make_apk debug x86 machine=62; run "a library for the wrong CPU" "not built for their ABI"
fresh; make_apk release universal libs=x86; run "a universal APK lacking an ABI" "lacks native libs"
fresh; make_apk release x86 "signer=Android Debug"; run "a debug-signed release" "debug certificate"
fresh; make_apk release x86 signer=Other; run "two release keys" "different key than the other release"
fresh; for a in arm64-v8a armeabi-v7a x86 x86_64 universal; do make_apk debug "$a" signer=Other; done
run "debug and release keys differ" "debug and release APKs are signed with different keys"
fresh; make_apk release x86 signer=; run "an unsigned APK" "apksigner rejected"
fresh; make_apk release x86 permission=android.permission.INTERNET; run "INTERNET permission" "requests android.permission.INTERNET"
fresh; make_apk release x86 code=999; run "a different version" "expected"
fresh; make_apk release x86 testonly=yes; run "a testOnly release" "must not be testOnly"
fresh; make_apk debug x86 testonly=no; run "a debug APK that is not testOnly" "not marked testOnly"
fresh; rm "$(apk_path debug x86)"; run "a missing APK" "Expected exactly one APK"

exit "$FAILED"
