#!/bin/sh
set -eu
umask 077
dir=$(cd "$(dirname "$0")/.." && pwd)
rea="$dir/../tools/c01z-rea/node_modules/.bin/rea"
out=${1:-$dir}
for image in boot application; do
    REA_GHIDRA_LANGUAGE_ID=Telink_TC32:LE:16:default "$rea" decompile-all "$out/$image/$image.elf" --provider ghidra --output "$out/$image/rea-functions" --json > "$out/$image/rea-export.json"
done
