#!/usr/bin/env bash
set -euo pipefail
DEST="${1:?new fixture directory}"
[[ ! -e "$DEST" ]] || { echo "Fixture path already exists" >&2; exit 1; }
mkdir -p "$DEST"
# Original, synthetic audio only. No account or media provider needed.
for spec in 'first:440:44100:2:2' 'second:660:44100:2:2' 'mismatch:330:22050:1:2' 'longer:440:44100:2:90'; do
    IFS=: read -r name tone rate channels duration <<< "$spec"
    ffmpeg -v error -f lavfi -i "sine=frequency=$tone:sample_rate=$rate:duration=$duration" \
        -ac "$channels" -c:a aac -b:a 64k -use_editlist 0 "$DEST/$name.m4a"
done
ffmpeg -v error -f lavfi -i 'sine=frequency=550:sample_rate=44100:duration=20' \
    -ac 2 -c:a aac -b:a 64k -movflags +empty_moov+default_base_moof+frag_keyframe \
    -frag_duration 1000000 "$DEST/fragmented.m4a"
ffmpeg -v error -f lavfi -i 'color=c=blue:s=64x64:d=0.1' \
    -frames:v 1 -c:v mjpeg -threads 1 -pix_fmt yuvj420p "$DEST/cover.jpg"
