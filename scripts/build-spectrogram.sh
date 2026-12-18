#!/usr/bin/env bash
# Called from build-apk.sh with a private staging directory.
set -euo pipefail
stage=$1
sdk=$2
version=v29.0.1.1
digest=721741f1b05a20c1738166bedf7a5efb2ba4b382da689526d3fc33de22bdd573
cache="build/wgpu/$version"
mkdir -p "$cache" "$stage/lib/arm64-v8a"
if [[ ! -f "$cache/android.zip" ]]; then
    download=$(mktemp "$cache/download.XXXXXX")
    trap 'rm -f "$download"' EXIT
    curl --fail --location --retry 2 "https://github.com/gfx-rs/wgpu-native/releases/download/$version/wgpu-android-aarch64-release.zip" -o "$download"
    echo "$digest  $download" | shasum -a 256 -c -
    mv "$download" "$cache/android.zip"
fi
echo "$digest  $cache/android.zip" | shasum -a 256 -c -
unzip -q "$cache/android.zip" 'include/*' 'lib/libwgpu_native.so' -d "$stage/wgpu"
ndk="${ANDROID_NDK_HOME:-$sdk/ndk/30.0.16248370}"
case "$(uname -s)" in
    Darwin) host=darwin-x86_64 ;;
    Linux) host=linux-x86_64 ;;
    *) echo "Set up an Android NDK toolchain on macOS or Linux." >&2; exit 1 ;;
esac
# Embed WGSL in the JNI library so the shader matches the pipeline in every APK.
python3 - "$stage/shader.h" <<'PY'
import json, pathlib, sys
shader = pathlib.Path("native/spectrum.wgsl").read_text()
pathlib.Path(sys.argv[1]).write_text("static const char shader_source[] =\n" +
    "\n".join(json.dumps(line) for line in shader.splitlines(keepends=True)) + ";\n")
PY
"$ndk/toolchains/llvm/prebuilt/$host/bin/aarch64-linux-android26-clang" -std=c11 -O2 -fPIC -shared \
    -Wall -Werror -I"$stage" -I"$stage/wgpu/include" native/sift_gpu.c -L"$stage/wgpu/lib" \
    -lwgpu_native -landroid -llog -Wl,-z,max-page-size=16384 -Wl,--no-undefined \
    -o "$stage/lib/arm64-v8a/libsift_gpu.so"
cp "$stage/wgpu/lib/libwgpu_native.so" "$stage/lib/arm64-v8a/"
