#!/bin/sh
set -eu
umask 077
dir=$(cd "$(dirname "$0")/.." && pwd)
out="$dir/recovered"
: "${GHIDRA_INSTALL_DIR:?Set to Ghidra with the processor from recovered/processor}"
# The existing historical REA/Ghidra project stays separate.
mkdir -p "$out/ghidra"
work=$(mktemp -d)
trap 'rm -f "$work/boot" "$work/application"; rmdir "$work"' EXIT
(cd "$dir/scripts" && python3 - "$work" <<'PYTHON'
from pathlib import Path
import sys
from verify_assembly import assemble

for name in ("boot", "application"):
    (Path(sys.argv[1]) / name).write_bytes(assemble(name))
PYTHON
)
for image in boot application; do
    mkdir -p "$out/$image/pseudocode" "$out/$image/listings"
    set -- -postScript C01ZTimers.java "$out/$image/dormant-entries.tsv" -postScript C01ZSwitches.java "$out/switches.tsv" -postScript C01ZNames.java "$out/behavior.tsv"
    if [ "$image" = application ]; then
        set -- -postScript C01ZTimers.java "$out/indirect-entries.tsv" "$@"
    fi
    "$GHIDRA_INSTALL_DIR/support/analyzeHeadless" "$out/ghidra" C01Z-expanded \
        -import "$work/$image" -overwrite -loader BinaryLoader -processor Telink_TC32:LE:16:default \
        -scriptPath "$dir/scripts" -preScript C01ZSetup.java "$dir/$image/seeds.tsv" "$@" \
        -postScript C01ZExport.java "$out/$image" -postScript C01ZBodies.java "$out/$image" > "$out/$image/ghidra.log" 2>&1
    test -s "$out/$image/body-ranges.tsv"
    if rg -q 'REPORT SCRIPT ERROR|Failed to compile script' "$out/$image/ghidra.log"; then exit 1; fi
done
