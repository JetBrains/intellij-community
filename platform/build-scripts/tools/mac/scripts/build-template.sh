#!/bin/bash
# Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

set -euo pipefail

# %templates% should be replaced with default values or overridden via environment variables
export SOURCE_DATE_EPOCH="${SOURCE_DATE_EPOCH:-%buildDateInSeconds%}"
staple="${STAPLE:-%staple%}"
appName="${APP_NAME:-%appName%}"
contentSigned="${CONTENT_SIGNED:-%contentSigned%}"
dmgFormat="${DMG_FORMAT:-%dmgFormat%}"
explodedSitDir='exploded'
cleanUpExploded='true'

# Writes the software bill of materials of the .dmg "$1" with the tool, the options and the inputs in the directory "$2".
# `dmg_sbom` of `community/build/ide_published_file_rules.bzl` gives the directory.
function writeSbom() {
  dmg="$1"
  sbomDir="$2"
  tool="./sbom-$(uname -m)"
  options=()
  while IFS= read -r option; do
    options+=("$option")
  done <"$sbomDir/options"
  (
    cd "$sbomDir"
    # A TeamCity artifact loses the executable bit.
    chmod +x "$tool"
    "$tool" "${options[@]}" --artifact="../$dmg" --output="../$dmg.spdx.json"
  )
}

function buildDmg() {
  sit="$1"
  dmgName="${sit%".sit"}"
  dmg="$dmgName.dmg"
  buildDir="$dmgName"
  mkdir -p "$buildDir/$explodedSitDir"
  for buildFile in *; do
    name="${buildFile##*.}"
    if [[ -f $buildFile && "$name" != "sit" && "$name" != "dmg" ]]; then
      cp "$buildFile" "$buildDir"
    fi
  done
  echo "Extracting $sit.."
  unzip -q -o "$sit" -d "$buildDir/$explodedSitDir"
  (
    cd "$buildDir"
    trap 'cd .. && rm -rf "$buildDir"' EXIT
    # set -e doesn't have any effect in here
    bash ./staple.sh $explodedSitDir "$staple" &&
      DMG_FORMAT="$dmgFormat" bash ./makedmg.sh "$dmgName" "$appName" "$dmg" $explodedSitDir $cleanUpExploded "$contentSigned" &&
      mv "$dmg" "../$dmg"
  )
}

for sit in *.sit; do
  if [ ! -e "$sit" ]; then
    echo "No .sit found"
    exit 0
  fi
  buildDmg "$sit"
  if [[ -d "${sit%".sit"}.sbom" ]]; then
    writeSbom "${sit%".sit"}.dmg" "${sit%".sit"}.sbom"
  fi
done
