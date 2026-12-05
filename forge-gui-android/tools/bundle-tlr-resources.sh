#!/usr/bin/env bash
set -euo pipefail

root=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
assets="$root/forge-gui-android/assets"
bundle=$(mktemp -d)
trap 'rm -rf "$bundle"' EXIT

mkdir -p "$bundle/res/cardsfolder"
(cd "$root/forge-gui" && zip -q -1 -r "$bundle/forge-tlr-resources.zip" res -x 'res/cardsfolder/*' '*.xcf')
(cd "$root/forge-gui/res/cardsfolder" && zip -q -1 -r "$bundle/res/cardsfolder/cardsfolder.zip" .)
(cd "$bundle" && zip -q -1 -r forge-tlr-resources.zip res)
mv "$bundle/forge-tlr-resources.zip" "$assets/forge-tlr-resources.zip"
sha256sum "$assets/forge-tlr-resources.zip" | cut -d ' ' -f1 > "$assets/forge-tlr-build.txt"
