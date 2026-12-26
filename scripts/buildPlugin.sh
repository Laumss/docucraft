#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
variant=release
# Prefer the same JDK as CI so switching entry points can reuse the Gradle daemon.
if [[ -z "${JAVA_HOME:-}" ]]; then
  for jdk in /usr/lib/jvm/java-17-openjdk-*; do
    if [[ -x "$jdk/bin/javac" ]]; then export JAVA_HOME="$jdk"; break; fi
  done
fi
options=()
usage() {
  echo "Usage: scripts/buildPlugin.sh [--variant dev|release] [--use-existing-bundle] [--offline]" >&2
  exit 2
}
while (($#)); do
  case "$1" in
    --variant) (($# >= 2)) || usage; variant=$2; shift 2 ;;
    --variant=*) variant=${1#*=}; shift ;;
    --use-existing-bundle) options+=(-PuseExistingBundle); shift ;;
    --offline) options+=(--offline); shift ;;
    *) usage ;;
  esac
done
case "$variant" in
  dev) task=packagePluginDebug ;;
  release) task=packagePluginRelease ;;
  *) usage ;;
esac

if [[ ! -f android/local.properties ]]; then
  sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
  if [[ -z "$sdk" ]]; then
    for candidate in "$HOME/Android/Sdk" "$HOME/Library/Android/sdk" "$HOME/.android-sdk-wsl"; do
      if [[ -d "$candidate/platforms" ]]; then sdk=$candidate; break; fi
    done
  fi
  [[ -d "$sdk/platforms" ]] || { echo "Set ANDROID_HOME to the Android SDK" >&2; exit 1; }
  printf 'sdk.dir=%s\n' "$sdk" >android/local.properties
fi
if [[ ! -f node_modules/react-native/cli.js ]]; then
  echo "Missing JS dependencies. Run npm ci first." >&2
  exit 1
fi
(cd android && bash gradlew ":app:$task" --console=plain --max-workers=3 "${options[@]}")
artifact="build/outputs/DocuCraft-$variant.snplg"
[[ -s "$artifact" ]] || { echo "Missing $artifact" >&2; exit 1; }
echo "$artifact"
