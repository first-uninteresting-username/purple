#!/usr/bin/env bash
# Runs the kotlin-genai Live harness on the JVM (uses the repo's Gradle wrapper + JDK 21 from nixpkgs).
set -euo pipefail
cd "$(dirname "$0")"
exec nix shell nixpkgs#jdk21 -c ../../../gradlew -p . --no-configuration-cache -q run "$@"
