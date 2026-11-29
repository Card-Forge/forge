#!/usr/bin/env bash
# Cuts the built release tarball in izpack/ into forge-install-manager's module archives, next to the tarball.
set -euo pipefail

tarball=$(ls izpack/*.tar.bz2)
mkdir modules-src
tar -xjf "$tarball" -C modules-src
version=$(basename "$tarball" .tar.bz2)
java -jar modules-src/forge-install-manager.jar pack modules-src izpack "${version#forge-installer-}"
cp modules-src/forge-install-manager.jar izpack/
rm -rf modules-src
