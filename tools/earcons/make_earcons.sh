#!/usr/bin/env bash
# Regenerates app/src/main/res/raw/earcon_*.ogg from make_earcons.py (needs nix for ffmpeg).
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="$here/../../app/src/main/res/raw"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$out"
python3 "$here/make_earcons.py" "$tmp"
for wav in "$tmp"/*.wav; do
  name="$(basename "$wav" .wav)"
  nix shell nixpkgs#ffmpeg -c ffmpeg -loglevel error -y -i "$wav" -c:a libvorbis -q:a 3 -map_metadata -1 -fflags +bitexact "$out/$name.ogg"
done
ls -l "$out"
