# The five factory bootloader states

The factory reset path calls 0x6638. At 0x667C it reads a 12-byte record from flash at 0xF7000. The reference capture contains twelve FF bytes. Bytes 0–3 hold a checksum, 4–7 hold the source address, and byte 8 selects a state. The checksum equals the source plus the state modulo 2³². An erased record, a mismatched checksum or a state greater than four selects state zero. The writer at 0x6614 uses the same arithmetic.

| State | Entry | Behavior |
|---:|---|---|
| 0 | 0x67A6 | Read the application at 0x8000 in 256-byte pages. If the marker byte at offset 8 equals 0x4B, copy the first 0x5000 bytes into RAM at 0x840000 and perform a hardware-register write. The other path reaches 0xA000 via 0x6830. |
| 1 | 0x675E | Read the first staged page. An erased page selects state 0. Otherwise read the length at offsets 24–27, round up to a page and select state 2 in RAM. |
| 2 | 0x671A | Compute the destination sector count from the rounded length, process the area starting at 0x8000 and select state 3. |
| 3 | 0x66C2 | Persist the state, write the saved first page and copy the remaining pages. Select state 4. |
| 4 | 0x67EC | Persist state 4 and select state 0 in RAM. |

The dispatcher at 0x66C0 uses a five-entry table at 0x6978. The OTA client has its own reception and validation steps before this loader runs. All 34 mapped loader entries have documented roles. Some driver-like routines identified by their prologues have no proven caller. [Jump tables](switches.tsv) · [TC32 assembly](boot/boot.s) · [Role evidence](behavior.tsv) · [Direct calls](boot/calls.tsv)

## How a completed OTA reaches the bootloader

On a successful OTA completion, the stock application marked the staged image, cleared the active image marker, and recorded event 3 in the journal. It then wrote a 12-byte boot record selecting state 1 and the staged image at `0x70000`, with checksum `0x70001`, before requesting a reboot. The replay observed both marker submissions and all 12 boot-record bytes on a simulated SPI port. [Application replay](../scripts/C01ZFlashPages.java)

In a separate replay, the loader accepted the same record fields and copied synthetic images of 256, 257 and 4,097 bytes into emulated flash. The 4,097-byte image required two sector erases and 17 page writes. The destination bytes, page padding and unused sector tail matched the expected values. The loader persisted states 3 and 4, then selected state 0. With a mismatched record checksum or a fully erased first staged page it selected the existing application address instead. These runs stop before executing the selected application. [Bootloader replay](../scripts/C01ZBootStartup.java)

The flash status timer used by this path runs for five seconds. The factory scheduler kept it armed at 4,999 ms and dispatched slot 32 at 5,000 ms. The callback restored the three block-protection bits while preserving the other status bits, and skipped the write when all three were already set. [Timer replay](../scripts/C01ZFlashPages.java)

## What executes after reset

The reset vector enables timer 2 and the watchdog with a control word of `0x816E40`. The dispatcher at `0x6638` then runs the 23 four-byte records at `0x69A4`. The interpreter issues 15 digital byte stores and eight analog writes. None of the records requests a delay. Clock mode 4 writes `0x20` to `0x800066`. Before the first flash read, the dispatcher reprograms the watchdog capture using `(3000 × RAM[0x847294]) >> 18` with a 32-bit product. The multiplier at physical power-on is unknown. [Reset and interpreter listing](boot/listings/c01z.asm)

With an erased boot record, the replay took two paths:

| First application page | Result |
|---|---|
| Factory 101, byte 8 equal to `0x4B` | Read 80 consecutive pages starting at `0x8000`. All 20,480 bytes matched in RAM at `0x840000`, followed by a write of `0x88` to `0x800602`. |
| Same image with byte 8 cleared in emulator memory | Read one page and branched to `0xA000`. The first word of destination RAM retained its initial value. |

The replay starts at the reset vector and stops at the handoff register write or the fallback branch target. It uses the assembled listings for flash reads, models an immediately ready analog bus and skips two processor-mode instructions without emulator semantics. It does not simulate the hardware response to the final register write. Reproduce with `python3 analysis/scripts/replay_factory.py boot-startup`. [Replay source](../scripts/C01ZBootStartup.java)

## Which flash size does factory 101 accept?

The original board reported JEDEC ID `C8 60 14` during its wired backup. Factory application 101 reads the same three-byte ID using SPI command `0x9F` during startup. Its capacity check uses the third byte. With this image’s initialized addresses, `0x14` (1 MiB) continued past the check; both `0x13` (512 KiB) and `0x15` (2 MiB) entered the instruction loop at `0x2C132`. Changing the first two ID bytes while keeping `0x14` gave the same result at this check. [Factory replay](../scripts/C01ZFlashIdentity.java)

| Layout on entry | Capacity byte | Result at the stock check |
|---|---|---|
| Shipped MAC sector `0xFF000`, configuration sector `0xFE000` | `0x14` | Startup continues with both addresses unchanged. |
| Same shipped layout | `0x12`, `0x13`, `0x15`, `0xFF` | Execution stays in the mismatch loop. |
| Alternate MAC sector `0x76000`, supplied in the emulator | `0x13` | Both addresses remain unchanged. |
| Same alternate layout | `0x14` | The routine selects `0xFF000` for the MAC sector and `0xFE000` for factory configuration. |

These addresses are the SDK’s device-address and calibration sectors. The Tuya light profile lives separately at `0xF8000`. Telink’s comparison implementation also handles larger layouts; factory 101 has a narrower check. Run `python3 analysis/scripts/replay_factory.py flash-identity` to exercise the stock instructions with a modeled SPI peripheral. [Telink hardware startup](https://github.com/telink-semi/telink_zigbee_sdk/blob/7cf1d6dbac6497505d649bd03342efe81f1a8212/tl_zigbee_sdk/proj/drivers/drv_hw.c) · [SDK sector definitions](https://github.com/telink-semi/telink_zigbee_sdk/blob/7cf1d6dbac6497505d649bd03342efe81f1a8212/tl_zigbee_sdk/proj/drivers/drv_nv_cfg.h) · [Board profile](pwm-routing.md#which-profile-does-stock-use-at-startup)

## Where do the startup clock and radio settings come from?

Factory 101 calibrates the 32 kHz RC oscillator at startup. The call at `0x24BF8` reaches Telink’s `rc_32k_cal` and waits for bit 6 of analog register `0xCF`. It copies the hardware results from `0xC9` and `0xCA` into manual trim registers `0x32` and `0x31`. In the replay, two different hardware results produced two different trim values. [Telink clock driver](https://github.com/telink-semi/telink_zigbee_sdk/blob/7cf1d6dbac6497505d649bd03342efe81f1a8212/tl_zigbee_sdk/platform/chip_8258/clock.c)

The later call at `0x24CD2` selects Zigbee 250 kbit/s (mode 8). The replay traced 34 digital register writes in order. Seven settings came from a table in the executable and 27 from initialized RAM. The routine then enabled RX and TX DMA, preserving the other enable bits. Neither this call nor the 32 kHz calibration read the per-board sector at `0xFE000`. This replay covers these two startup calls and uses simulated peripheral inputs. Run it with `python3 analysis/scripts/replay_factory.py radio-startup`. [Factory startup replay](../scripts/C01ZRadioStartup.java)

## Does the running light use a watchdog?

Factory 101 requests a **6,000 ms hardware watchdog** in application startup. The stored clock selector is 4. Executing that branch set the system clock field to 48 MHz. The watchdog setup then cleared timer 2, wrote a capture value of 1,098 and enabled timer 2 and the watchdog. Given that clock and the register’s 2¹⁸-tick resolution, the nominal interval is 5.996544 seconds. This calculation uses the programmed values; the replay did not measure a physical reset. [Application replay](../scripts/C01ZMainLoop.java)

Each pass through the main loop pumps Zigbee work and then writes 8 to the watchdog status register at `0x800623` before processing timers. Two idle passes both fed the watchdog. If interrupts were disabled at the end of the pass, the loop re-enabled them and counted diagnostic key `0xFFFFFF01`. A running main loop can therefore keep feeding the watchdog while a Zigbee report goes undelivered. [Report delivery replay](light-levels.md#can-a-report-fail-before-radio-transmission)

A timer allocation failure with the pool full reached the exception handler installed by application startup. The handler disables interrupts and loops at `0x24DD4`. Execution stays there and misses the main loop’s next watchdog feed. The replay stops at that loop. A subsequent hardware watchdog reset and its timing have not been measured on the board. [Timer failure replay](../scripts/C01ZTimerDeadlines.java)

## Application reset and RAM initialization

At the application reset vector, factory 101 presets the watchdog, requests an IRQ stack at `0x843770` and a supervisor stack at `0x84E300`, clears 256 bytes of instruction-cache tags and sends the flash wake command `0xAB`. It then reads analog register `0x7E`. Replaying the reset with values `0x00` and `0x80` reached the same application main entry. Both runs cleared BSS from `0x843570` through the word at `0x84DAD0` and copied 4,460 bytes of initialized data from `0x5A468` to `0x842400`. The four-byte gap before BSS retained its test pattern. [Factory reset and IRQ replay](../scripts/C01ZApplicationReset.java)

Two requests write different bits to power control at `0x80006F`. Suspend writes `0x81`. Software reboot writes `0x20`. Factory code registers a 1,000 ms reboot callback in framework timer slot 23. In the replay the timer reached the reboot register write, and canceling slot 23 before expiry suppressed it. The emulator observes the register writes and models privileged processor status. The electrical connection to SET remains open. [Timer registration](timer-calls.tsv) · [SET research](reset-and-set.md)

## How does the light classify its saved network at startup?

The factory-new flag takes precedence and yields class 2. With the flag clear, the ordinary classes are 0 and 1, selected by the byte at `0x847FEA`. If all eight bytes of the stored peer address at `0x8479FE` are `FF`, the light returns class 3 instead. Changing only the last byte restored the ordinary class. This test examined the local boot classifier without a radio exchange. [Status replay](../scripts/C01ZNetworkStatus.java)
