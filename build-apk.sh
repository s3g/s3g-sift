#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"
root="$PWD"
case "$(uname -s)" in
    Darwin) sdk_default="$HOME/Library/Android/sdk" ;;
    *) sdk_default="$HOME/Android/Sdk" ;;
esac
sdk="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$sdk_default}}"
bt="$sdk/build-tools/34.0.0"
android="$sdk/platforms/android-34/android.jar"
if [[ -z "${JAVA_HOME:-}" && -d /opt/homebrew/opt/openjdk@17 ]]; then
    export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
fi
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
manifest=AndroidManifest.xml
output=build/s3g-sift.apk
sources=(src/com/s3g/sift/*.java)
case "${1:-}" in
    "") ;;
    --navigation-test)
        manifest=tests/android/AndroidManifest.xml
        output=build/sift-navigation-test.apk
        sources+=(tests/EditorTest.java tests/WavImportTest.java tests/android/NavigationCheck.java)
        ;;
    *) echo "Usage: bash build-apk.sh [--navigation-test]" >&2; exit 2 ;;
esac
mkdir -p build
stage=$(mktemp -d "$root/build/stage.XXXXXXXX")
trap 'rm -rf -- "$stage"' EXIT
mkdir -p "$stage/classes" "$stage/dex" "$stage/licenses/assets/licenses"
cp LICENSE "$stage/licenses/assets/licenses/SIFT-BSD-3-Clause.txt"
cp native/LICENSE-wgpu-native "$stage/licenses/assets/licenses/wgpu-native-MIT.txt"
bash scripts/build-spectrogram.sh "$stage" "$sdk"
javac --release 8 -encoding UTF-8 -classpath "$android" -d "$stage/classes" "${sources[@]}"
jar cf "$stage/classes.jar" -C "$stage/classes" .
"$bt/d8" --min-api 26 --lib "$android" --output "$stage/dex" "$stage/classes.jar"
"$bt/aapt2" compile --dir res -o "$stage/res.zip"
"$bt/aapt2" link -R "$stage/res.zip" -I "$android" -A assets -A "$stage/licenses/assets" --manifest "$manifest" \
    --min-sdk-version 26 --target-sdk-version 34 --version-code 20 --version-name 0.16.0-poc -o "$stage/base.apk"
(cd "$stage/dex" && zip -q "$stage/base.apk" classes.dex)
(cd "$stage" && zip -q base.apk lib/arm64-v8a/*.so)
"$bt/zipalign" -f 4 "$stage/base.apk" "$stage/aligned.apk"
key="$root/.debug/sift.keystore"
if [[ ! -f "$key" ]]; then
    (umask 077; mkdir -p .debug; keytool -genkeypair -keystore "$key" -alias sift -storepass android -keypass android \
        -dname "CN=s3g SIFT Local Development" -keyalg RSA -keysize 2048 -validity 10000)
fi
"$bt/apksigner" sign --ks "$key" --ks-key-alias sift --ks-pass pass:android --out "$stage/sift.apk" "$stage/aligned.apk"
"$bt/apksigner" verify "$stage/sift.apk"
mv "$stage/sift.apk" "$output"
echo "Built $root/$output"
