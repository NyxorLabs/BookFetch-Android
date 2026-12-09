#!/usr/bin/env bash
# Host-only FFmpeg for LAME smoke tests. Never ship this binary in the APK.
set -euo pipefail
cache="${1:?package cache directory required}"

if command -v ffmpeg >/dev/null && command -v ffprobe >/dev/null; then
    ffmpeg -version | sed -n '1p'
    ffprobe -version | sed -n '1p'
    exit 0
fi

mkdir -p "$cache"
shopt -s nullglob
archives=/var/cache/apt/archives
cached=("$cache"/*.deb)
if ((${#cached[@]} > 0)); then
    sudo cp -- "${cached[@]}" "$archives/"
fi

apt_options=(-o Acquire::Retries=1 -o Acquire::http::Timeout=15 -o Acquire::https::Timeout=15)
update() {
    timeout --kill-after=10s 60s sudo apt-get "${apt_options[@]}" \
        -o APT::Update::Error-Mode=any update
}
download() {
    timeout --kill-after=10s 120s sudo apt-get "${apt_options[@]}" \
        -y --download-only --no-install-recommends install ffmpeg
}

# A continuously trickling mirror may never hit the HTTP idle timeout.
# Bound total time for package downloads before trying an official fallback.
if ! update || ! download; then
    echo "::warning::Default Ubuntu mirror failed or exceeded download budget; trying archive.ubuntu.com."
    # Only switch Ubuntu archive URLs. Keep the existing suites, signed-by
    # keyrings, signature verification, security sources and APT policy.
    sources=(/etc/apt/sources.list.d/*.sources /etc/apt/sources.list.d/*.list)
    if [[ -f /etc/apt/sources.list ]]; then sources+=(/etc/apt/sources.list); fi
    if ((${#sources[@]} == 0)); then
        echo "::error::Ubuntu package sources not found"
        exit 1
    fi
    sudo sed -i -E \
        's#https?://([[:alnum:]-]+\.)*archive\.ubuntu\.com/ubuntu/?#https://archive.ubuntu.com/ubuntu/#g' \
        "${sources[@]}"
    update
    download
fi

# Save only completed .deb archives, not partial downloads or APT metadata.
# APT still selects the current signed repository package versions.
downloaded=("$archives"/*.deb)
if ((${#downloaded[@]} > 0)); then
    cp -- "${downloaded[@]}" "$cache/"
fi
# All required package bytes must already be present. No unbounded downloads
# during dpkg installation.
sudo apt-get -y --no-download --no-install-recommends install ffmpeg
ffmpeg -version | sed -n '1p'
ffprobe -version | sed -n '1p'
