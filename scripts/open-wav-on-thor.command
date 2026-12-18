#!/bin/bash
# Double-click in Finder or pass the path of a WAV. adb handles the USB connection.
set -euo pipefail
if [[ $# -gt 1 ]]; then echo "Usage: $0 [recording.wav]" >&2; exit 2; fi
if [[ $# == 0 ]]; then
    source_wav=$(osascript -e 'POSIX path of (choose file with prompt "Open a WAV in SIFT on the Thor" of type {"wav", "wave", "com.microsoft.waveform-audio"})') || exit 0
else
    source_wav=$1
fi
[[ -f "$source_wav" && -r "$source_wav" ]] || { echo "Choose a readable WAV file." >&2; exit 1; }
adb_bin=$(command -v adb || true)
if [[ -z "$adb_bin" ]]; then
    for candidate in /opt/homebrew/bin/adb /usr/local/bin/adb "$HOME/Library/Android/sdk/platform-tools/adb"; do
        if [[ -x "$candidate" ]]; then adb_bin=$candidate; break; fi
    done
fi
[[ -n "$adb_bin" ]] || { echo "Install Android platform-tools (adb) to connect to the Thor." >&2; exit 1; }
device=("$adb_bin" -d)
if [[ -n "${ANDROID_SERIAL:-}" ]]; then device=("$adb_bin" -s "$ANDROID_SERIAL"); fi
"${device[@]}" get-state >/dev/null
app=com.s3g.sift
installed=$("${device[@]}" shell pm path "$app")
[[ "$installed" == package:* ]] || { echo "Install SIFT on the connected Thor first." >&2; exit 1; }
# Only the byte-stream push receives the local name. Shell commands on Android use a restricted path.
stem=${source_wav##*/}
stem=$(printf '%s' "${stem%.*}" | LC_ALL=C tr -c 'A-Za-z0-9_-' '_' | cut -c1-64)
id=$(uuidgen)
folder="Download/SIFT/$id"
leaf="${stem:-recording}.wav"
"${device[@]}" shell mkdir -p "/sdcard/$folder"
"${device[@]}" push "$source_wav" "/sdcard/$folder/$leaf"
echo "Device copy: $folder/$leaf"
# Register the USB copy with Android so the receiving activity can be granted read access.
uri=
media=content://media/external/audio/media
"${device[@]}" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE \
    -d "file:///storage/emulated/0/$folder/$leaf" >/dev/null
for ((i=0; i<30; i++)); do
    row=$("${device[@]}" shell "content query --uri $media --projection _id --where \"relative_path='$folder/'\"")
    if [[ $row =~ _id=([0-9]+) ]]; then
        uri="$media/${BASH_REMATCH[1]}"
        break
    fi
    sleep .3
done
[[ -n "${uri:-}" ]] || { echo "Open the device copy with Takes → Open WAV on the Thor."; exit 1; }
"${device[@]}" shell am start -W --grant-read-uri-permission -a android.intent.action.VIEW -t audio/wav -d "$uri" -n "$app/.SiftActivity"
