#!/usr/bin/env bash
# Collects the real ABI-split APKs that Gradle produced, gives them their published
# names (fOCUS-<variant>-<abi>.apk) in ./dist, and VERIFIES them by content:
#   * file exists and is non-empty
#   * package id, versionCode, versionName, minSdk and targetSdk match app/build.gradle.kts
#   * native libraries match the ABI: folder names AND the CPU type in each .so header
#   * no INTERNET or QUERY_ALL_PACKAGES permission; the merged permission list is reported
#   * debug is testOnly, release is not
#   * zip alignment, including 16 KB pages for native libraries (zipalign)
#   * signature verifies (apksigner); release APKs must not be debug-signed;
#     all APKs of one run that share a signing key are checked to really share it
#   * no two APKs have the same content; exactly 5 APKs per requested variant end up in ./dist
#
# Usage: collect-and-verify-apks.sh <variant>...      e.g.  debug   |   debug release
# Files are copied, never rebuilt or repackaged: each one is a genuine Gradle output.
set -euo pipefail

if [ "$#" -eq 0 ]; then
  echo "usage: $0 <variant>... (debug|release)" >&2
  exit 2
fi

PACKAGE="com.focus.app"
OUT_DIR="dist"
ABIS=(arm64-v8a armeabi-v7a x86 x86_64)
SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"

if [ -z "$SDK_ROOT" ] || [ ! -d "$SDK_ROOT/build-tools" ]; then
  echo "::error::Android SDK build-tools not found (ANDROID_HOME='${SDK_ROOT}')" >&2
  exit 1
fi
BUILD_TOOLS="$(ls -d "$SDK_ROOT"/build-tools/* | sort -V | tail -n 1)"
AAPT2="$BUILD_TOOLS/aapt2"
APKSIGNER="$BUILD_TOOLS/apksigner"
ZIPALIGN="$BUILD_TOOLS/zipalign"
for tool in "$AAPT2" "$APKSIGNER" "$ZIPALIGN"; do
  [ -x "$tool" ] || { echo "::error::Missing tool: $tool" >&2; exit 1; }
done
echo "Using build-tools: $BUILD_TOOLS"

GRADLE_FILE="app/build.gradle.kts"
gradle_value() { # <name> -> the value assigned in app/build.gradle.kts
  local value
  value="$(sed -nE "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*\"?([^\" ]+)\"?.*/\1/p" "$GRADLE_FILE" | head -n 1)"
  [ -n "$value" ] || { echo "::error::$1 not found in $GRADLE_FILE" >&2; return 1; }
  printf '%s\n' "$value"
}
VERSION_CODE="$(gradle_value versionCode)"
VERSION_NAME="$(gradle_value versionName)"
MIN_SDK="$(gradle_value minSdk)"
TARGET_SDK="$(gradle_value targetSdk)"

rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR"

find_apk() { # <variant> <abi-or-universal>
  local variant="$1" abi="$2"
  local matches=( "app/build/outputs/apk/${variant}/app-${abi}-${variant}"*.apk )
  if [ "${#matches[@]}" -ne 1 ] || [ ! -e "${matches[0]}" ]; then
    echo "::error::Expected exactly one APK for ${variant}/${abi}, found: ${matches[*]}" >&2
    return 1
  fi
  printf '%s\n' "${matches[0]}"
}

native_abis() { # <apk> -> sorted, comma-separated ABI folders under lib/
  unzip -Z1 "$1" | awk -F/ '$1 == "lib" && NF >= 3 { print $2 }' | sort -u | paste -sd, -
}

check_elf() { # <apk>: every lib/<abi>/*.so must be an ELF file built for that CPU
  python3 - "$1" <<'PY'
import sys, zipfile
MACHINES = {"arm64-v8a": 183, "armeabi-v7a": 40, "x86": 3, "x86_64": 62}  # ELF e_machine
apk = sys.argv[1]
bad = []
with zipfile.ZipFile(apk) as z:
    for name in z.namelist():
        parts = name.split("/")
        if len(parts) != 3 or parts[0] != "lib" or not name.endswith(".so") or parts[1] not in MACHINES:
            continue
        with z.open(name) as f:
            head = f.read(20)
        if len(head) < 20 or head[:4] != b"\x7fELF" or int.from_bytes(head[18:20], "little") != MACHINES[parts[1]]:
            bad.append(name)
if bad:
    print(f"::error::{apk} has libraries that are not built for their ABI folder: {', '.join(bad)}", file=sys.stderr)
    sys.exit(1)
PY
}

declare -A SEEN_CONTENT=() # sha256 -> file name
declare -A SIGNER_OF=()    # variant -> certificate SHA-256

SUMMARY="${GITHUB_STEP_SUMMARY:-/dev/null}"
PERMISSION_NOTES="$(mktemp)"
trap 'rm -f "$PERMISSION_NOTES"' EXIT
{
  echo "### APK verification"
  echo
  echo "| File | Size (bytes) | Native ABIs inside | Package | Signer |"
  echo "|---|---|---|---|---|"
} >> "$SUMMARY"

verify_apk() { # <variant> <abi-or-universal> <src> <dest>
  local variant="$1" abi="$2" src="$3" dest="$4"
  cp "$src" "$dest"

  [ -s "$dest" ] || { echo "::error::$dest is empty" >&2; return 1; }
  local size; size="$(stat -c %s "$dest")"

  local badging pkg
  badging="$("$AAPT2" dump badging "$dest")"
  pkg="$(printf '%s\n' "$badging" | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -n 1)"
  if [ "$pkg" != "$PACKAGE" ]; then
    echo "::error::$dest has package '$pkg', expected '$PACKAGE'" >&2
    return 1
  fi

  local hash; hash="$(sha256sum "$dest" | cut -d' ' -f1)"
  if [ -n "${SEEN_CONTENT[$hash]:-}" ]; then
    echo "::error::$dest is byte for byte the same file as ${SEEN_CONTENT[$hash]}" >&2
    return 1
  fi
  SEEN_CONTENT[$hash]="$(basename "$dest")"

  local code name min target
  code="$(printf '%s\n' "$badging" | sed -n "s/^package: .*versionCode='\([^']*\)'.*/\1/p" | head -n 1)"
  name="$(printf '%s\n' "$badging" | sed -n "s/^package: .*versionName='\([^']*\)'.*/\1/p" | head -n 1)"
  # aapt2 prints "sdkVersion" or "minSdkVersion", depending on its version.
  min="$(printf '%s\n' "$badging" | sed -nE "s/^(minSdkVersion|sdkVersion):'([^']*)'.*/\2/p" | head -n 1)"
  target="$(printf '%s\n' "$badging" | sed -n "s/^targetSdkVersion:'\([^']*\)'.*/\1/p" | head -n 1)"
  if [ "$code/$name/$min/$target" != "$VERSION_CODE/$VERSION_NAME/$MIN_SDK/$TARGET_SDK" ]; then
    echo "::error::$dest has versionCode/versionName/minSdk/targetSdk $code/$name/$min/$target, expected $VERSION_CODE/$VERSION_NAME/$MIN_SDK/$TARGET_SDK" >&2
    return 1
  fi

  local permissions
  permissions="$("$AAPT2" dump permissions "$dest" | sed -nE "s/^uses-permission[^:]*: name='([^']*)'.*/\1/p" | sort -u)"
  for forbidden in android.permission.INTERNET android.permission.QUERY_ALL_PACKAGES; do
    if printf '%s\n' "$permissions" | grep -qx "$forbidden"; then
      echo "::error::$dest requests $forbidden" >&2
      return 1
    fi
  done

  # Debug must be testOnly (removable Device Owner), release must never be.
  local manifest test_only="no"
  manifest="$("$AAPT2" dump xmltree --file AndroidManifest.xml "$dest")"
  case "$manifest" in *testOnly*) test_only="yes" ;; esac
  if [ "$variant" = "debug" ] && [ "$test_only" != "yes" ]; then
    echo "::error::$dest (debug) is not marked testOnly" >&2
    return 1
  fi
  if [ "$variant" = "release" ] && [ "$test_only" = "yes" ]; then
    echo "::error::$dest (release) must not be testOnly" >&2
    return 1
  fi

  local abis; abis="$(native_abis "$dest")"
  if [ "$abi" = "universal" ]; then
    for expected in "${ABIS[@]}"; do
      case ",$abis," in
        *",$expected,"*) ;;
        *) echo "::error::$dest (universal) lacks native libs for $expected (found: ${abis:-none})" >&2; return 1 ;;
      esac
    done
  else
    if [ "$abis" != "$abi" ]; then
      echo "::error::$dest must contain only '$abi' native libs, found: '${abis:-none}'" >&2
      return 1
    fi
  fi

  check_elf "$dest"
  "$ZIPALIGN" -c -P 16 4 "$dest" > /dev/null || { echo "::error::$dest is not zip aligned" >&2; return 1; }

  # The label before "certificate" differs between build-tools versions, so match on what follows it.
  local certs signer digest
  certs="$("$APKSIGNER" verify --print-certs "$dest")" || { echo "::error::apksigner rejected $dest" >&2; return 1; }
  signer="$(printf '%s\n' "$certs" | sed -n 's/^.*certificate DN: //p' | head -n 1)"
  digest="$(printf '%s\n' "$certs" | sed -n 's/^.*certificate SHA-256 digest: //p' | sort -u | paste -sd+ -)"
  if [ -z "$signer" ] || [ -z "$digest" ]; then
    echo "::error::could not read the signing certificate of $dest" >&2
    return 1
  fi
  if [ "$variant" = "release" ] && [[ "$certs" == *"Android Debug"* ]]; then
    echo "::error::$dest is signed with a debug certificate" >&2
    return 1
  fi
  if [ -n "${SIGNER_OF[$variant]:-}" ] && [ "${SIGNER_OF[$variant]}" != "$digest" ]; then
    echo "::error::$dest is signed with a different key than the other $variant APKs" >&2
    return 1
  fi
  SIGNER_OF[$variant]="$digest"

  echo "OK  $(basename "$dest")  size=$size  abis=$abis  package=$pkg  version=$name($code)  signer=$signer  cert=$digest"
  echo "| \`$(basename "$dest")\` | $size | ${abis} | $pkg | ${signer}<br>\`${digest}\` |" >> "$SUMMARY"
  LAST_PERMISSIONS="$permissions"
}

LAST_PERMISSIONS=""
for variant in "$@"; do
  case "$variant" in debug | release) ;; *) echo "::error::unknown variant '$variant'" >&2; exit 2 ;; esac
  for abi in "${ABIS[@]}" universal; do
    src="$(find_apk "$variant" "$abi")"
    verify_apk "$variant" "$abi" "$src" "$OUT_DIR/fOCUS-${variant}-${abi}.apk"
  done
  count="$(find "$OUT_DIR" -maxdepth 1 -name "fOCUS-${variant}-*.apk" | wc -l | tr -d ' ')"
  if [ "$count" -ne 5 ]; then
    echo "::error::Expected exactly 5 ${variant} APKs in $OUT_DIR, found $count" >&2
    exit 1
  fi
  echo "Merged permissions ($variant universal): $(printf '%s' "$LAST_PERMISSIONS" | paste -sd' ' -)"
  printf '\nMerged permissions (%s universal):\n\n%s\n\n' "$variant" "$(printf '%s\n' "$LAST_PERMISSIONS" | sed 's/^/- /')" >> "$PERMISSION_NOTES"
done

# Release signing secrets sign both build types, so a debug APK must be able to update a release one.
if [ -n "${SIGNER_OF[debug]:-}" ] && [ -n "${SIGNER_OF[release]:-}" ] && [ "${SIGNER_OF[debug]}" != "${SIGNER_OF[release]}" ]; then
  echo "::error::debug and release APKs are signed with different keys" >&2
  exit 1
fi
cat "$PERMISSION_NOTES" >> "$SUMMARY"

expected_total=$(( 5 * $# ))
total="$(find "$OUT_DIR" -maxdepth 1 -name 'fOCUS-*.apk' | wc -l | tr -d ' ')"
if [ "$total" -ne "$expected_total" ]; then
  echo "::error::Expected $expected_total APKs in $OUT_DIR, found $total" >&2
  exit 1
fi
echo "All $total APKs verified."
