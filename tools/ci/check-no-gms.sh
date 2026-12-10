#!/usr/bin/env bash
# Fails if any com.google.android.gms / com.google.firebase artifact appears in the dependency
# graph of any project (all configurations). Purple targets GrapheneOS without Play services.
set -euo pipefail
cd "$(dirname "$0")/../.."

projects=$(./gradlew -q projects --console=plain | grep -oE "Project '[^']+'" | sed -E "s/Project '([^']+)'/\1/")
tasks=(":dependencies")
for p in $projects; do tasks+=("$p:dependencies"); done

report=$(mktemp)
# The root build also throws on resolution of a forbidden module; capture either failure.
if ! ./gradlew -q --no-configuration-cache "${tasks[@]}" > "$report" 2>&1; then
  cat "$report"
  echo "::error::dependency report failed (forbidden dependency or build error, see above)"
  exit 1
fi

if grep -nE 'com\.google\.(android\.gms|firebase)' "$report"; then
  echo "::error::Google Play services / Firebase artifact found in dependency graph"
  exit 1
fi
echo "OK: no com.google.android.gms / com.google.firebase artifacts in $(echo "$projects" | wc -w) projects"
