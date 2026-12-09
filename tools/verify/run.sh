#!/usr/bin/env bash
# Runs a verify script with Python + websockets + httpx from nixpkgs.
# Keys are read by the scripts from ~/purple-night/keys (override with PURPLE_KEYS_DIR); never printed.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p out
exec nix shell --impure --expr \
  'let p = (builtins.getFlake "nixpkgs").legacyPackages.${builtins.currentSystem}; in p.python3.withPackages (ps: [ ps.websockets ps.httpx ])' \
  -c python3 -E -s "$@"
