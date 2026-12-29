#!/usr/bin/env bash
set -euo pipefail

# Download Libretro Android cores into app/src/main/jniLibs/<abi>/
# Defaults to 4 lightweight retro cores (~5.6 MB total across both ABIs).
# Optional: set INCLUDE_ARCADE=1 to also include fbneo (+~36 MB for both ABIs).

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
JNI_DIR="$ROOT_DIR/app/src/main/jniLibs"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

ABIS=("arm64-v8a" "armeabi-v7a")
CORES=("fceumm" "snes9x" "genesis_plus_gx" "mgba")
if [[ "${INCLUDE_ARCADE:-0}" == "1" ]]; then
  CORES+=("fbneo")
fi

BASE_URL="https://buildbot.libretro.com/nightly/android/latest"

for abi in "${ABIS[@]}"; do
  mkdir -p "$JNI_DIR/$abi"
  for core in "${CORES[@]}"; do
    out_so="$JNI_DIR/$abi/lib${core}_libretro_android.so"
    if [[ -f "$out_so" && -s "$out_so" ]]; then
      echo "[skip] $abi/$core already exists"
      continue
    fi
    zip_path="$TMP_DIR/${abi}_${core}.zip"
    url="$BASE_URL/$abi/${core}_libretro_android.so.zip"
    echo "[fetch] $url"
    curl -fsSL --retry 3 --retry-delay 2 "$url" -o "$zip_path"
    unzip -oq "$zip_path" -d "$TMP_DIR/${abi}_${core}"
    extracted="$(find "$TMP_DIR/${abi}_${core}" -maxdepth 2 -name '*.so' | head -n 1)"
    if [[ -z "$extracted" ]]; then
      echo "ERROR: No .so found in $zip_path" >&2
      exit 1
    fi
    cp "$extracted" "$out_so"
    ls -lh "$out_so"
  done
done

echo "Done fetching cores into $JNI_DIR"
du -sh "$JNI_DIR"/*
