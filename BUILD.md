# Build and verify OpenC01Z

Run commands from the repository root. The release kit needs Python 3.9+. Source builds also need Git, tar, and the Telink TC32 toolchain. Host tests use a native C compiler.

Clone the repository with its pinned Telink SDK submodule, then fetch the TC32 compiler.

```sh
git clone --recurse-submodules https://github.com/Flumeded/OpenC01Z.git
cd OpenC01Z
python3 firmware/build.py fetch-deps
```

For an existing clone, `git submodule update --init` checks out the recorded SDK revision in `firmware/telink_zigbee_sdk/`. The `fetch-deps` command also runs this step and verifies the compiler archive before installing it under `firmware/.deps/tc32/`. [Compiler archive](https://github.com/pvvx/TLSRPGM/blob/39b41c61f1c69794d71f7c268bb50837e2dd067c/sources/UART2SWire/tools/linux/tc32_gcc_v2.0.tar.bz2)

The compiler runs directly on Linux x86-64 with compatible libc and zlib. For macOS on Apple silicon, add these two dependencies to run it through Blink.

| Path under firmware/.deps | Required input |
|---|---|
| blink | ARM64 build of f006a4fc6f9b8de9272504fdff0dbbe5ce5dc580, built with GNU Make 4.4.1. [Blink](https://github.com/jart/blink/tree/f006a4fc6f9b8de9272504fdff0dbbe5ce5dc580) |
| linux | Debian bullseye amd64 libc6 2.31-13+deb11u11 and zlib1g 1.2.11.dfsg-2+deb11u2. The lib64/ld-linux-x86-64.so.2 link points to ../lib/x86_64-linux-gnu/ld-2.31.so. |

Each build uses an SDK archive at the pinned revision.

```sh
python3 firmware/build.py c01z --public-role end-device --parent-policy --link-recovery --parent-trace --direct-lqi --out firmware/out/release-0.6.1/end-device
python3 firmware/public/bundle.py
python3 firmware/tests/run_diag.py
python3 firmware/tests/run_light.py --public-role end-device --parent-policy --link-recovery --parent-trace --direct-lqi --ota-image firmware/out/release-0.6.1/end-device/c01z.bin
python3 analysis/scripts/check_reset_paths.py
python3 analysis/scripts/check_factory_ota.py --image-116 firmware/out/release-0.6.1/end-device/c01z.bin
python3 analysis/scripts/verify_assembly.py
python3 service/test_restore.py
```

The end-device kit is written to `firmware/out/release-0.6.1/`. Its OTA file version is 116.

The build checks Telink CRC, load address, RAM bounds, Zigbee endpoints, OTA support and diagnostic attributes. The bundler checks network role descriptors and embeds a manifest. The application-only recovery test runs entirely in memory.

## Regenerate the reverse-engineering exports

Set up the TC32 toolchain above. Install the supplied processor module under analysis/recovered/processor/Telink_TC32 into Ghidra 12.2, set GHIDRA_INSTALL_DIR and install ripgrep. The following commands regenerate working analysis artifacts; use a separate checkout to compare them with the saved results. The REA adapter targets 7.0.0.

```sh
sh analysis/scripts/run-recovered.sh
python3 analysis/scripts/elf_analysis.py analysis/recovered
npm install --prefix tools/c01z-rea rea-agents@7.0.0
python3 analysis/scripts/rea_tc32.py
sh analysis/scripts/rea-export.sh analysis/recovered
```

To include the 14 supplemental callback bodies in the REA export, add `--callback-map analysis/recovered/application/additional-callbacks.tsv` to the `elf_analysis.py` command above.

To compile the fourteen reconstructed lighting routines, compare their linked sections with the factory bytes and replay both images, use the same TC32 toolchain and Ghidra installation.

```sh
python3 analysis/scripts/check_factory_runtime.py --light-conversions
```

The schedule check compares all eight dim and wake callbacks byte for byte, then runs the factory schedule replay.

```sh
python3 analysis/scripts/check_factory_runtime.py --light-schedules
```

The analysis scripts assemble the TC32 listings in temporary storage and check each result against its recorded SHA-256 digest. Register-derived targets and inferred function names can change with analysis tooling.
