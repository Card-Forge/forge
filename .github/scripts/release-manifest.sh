#!/usr/bin/env bash
# Adds the desktop clients and the launcher to izpack/, then writes one manifest covering them and the resources.
set -euo pipefail

# A build with Android already moved Android's resource archives here.
if [ ! -f izpack/assets.zip ]; then
  mv forge-installer/target/assets.zip forge-installer/target/cardsfolder.zip izpack/
fi
mv forge-installer/target/forge-clients.zip izpack/
cp forge-launcher/target/forge-launcher-*-jar-with-dependencies.jar izpack/forge-launcher.jar

tarball=$(basename izpack/*.tar.bz2 .tar.bz2)
java -cp izpack/forge-launcher.jar forge.update.ManifestGenerator izpack/assets.manifest.gz "${tarball#forge-installer-}" \
  izpack/assets.zip izpack/forge-clients.zip res/cardsfolder/cardsfolder.zip=izpack/cardsfolder.zip
