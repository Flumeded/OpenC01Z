# Rapid starts and the SET switch on factory 101

On the studied configured C01Z the threshold is **four counted starts**. After about five seconds of application runtime the firmware appends zero to its journal at 0xFC000. Removing power before that callback runs lets the next start extend the series. The counter measures application starts. It contains no elapsed time while unpowered and no physical reset-cause field.

| Address | Observation |
|---|---|
| 0xD6C2 | Light initialization invokes 0x18BEC before loading the profile. An initialization flag guards repeat entry. |
| 0x270F8 / 0x272C4 | Find the boundary of the written journal and its erased tail. The search returns −1 for an empty sector and the reader returns zero. |
| 0x18BFC / 0x27280 | For counts 0–19 increment and append a byte. At 20 or above skip the append. A full journal is erased before a subsequent entry. |
| 0x15920 | Timer callback appends zero. Timer 1 uses 5,000 ms and callback pointer 0x15921. The low bit denotes a code address. |
| 0x20B38 / 0x20BE8 | Scheduler converts 16,000 hardware ticks per millisecond and schedules the deadline. |

The original unit had 129 written journal bytes, including the sequence 01 02 03 00. Several causes can reach the same start code. [Instruction listing](application/listings/c01z.asm) · [Timer registrations](timer-calls.tsv)

## Commissioning decision

The profile stores wfcfg=spcl_auto. The table at 0x5A880 maps this to 1 and spcl to 0. The decision uses configuration offset +0x11. The saved payload at `0xF800A` starts with `{rstnum:4,rstcor:c,`. The threshold getter at `0x1DF54` returns four for this profile. Three is its lower limit. The missing `rstaddnum` contributes zero. The independent onofftime field is 800. [Profile descriptors](profile-fields.tsv)

| Input to 0x18C20 | Condition that reaches 0xF9D4 |
|---|---|
| Status other than 2 | count ≥ rstnum + rstaddnum |
| Status 2 in spcl_auto | count < rstnum, so a first start can qualify |
| Status 2 in mode 0 | count ≥ rstnum |

The status path runs from 0x10A80 through 0xE34C, 0x2408C and 0x23228 to 0x361C8, which reads bit zero at offset 0x31. The factory-new interpretation comes from SDK instruction matches and the order of status bits. The comparison SDK uses offset 0x2D. The branch conditions themselves are verified against machine instructions. Timer 8 runs after 1,000 ms. Its handler at 0xDF34 checks an additional state byte before calling 0x2390C. With wfct=10 the configured window is 600,000 ms. An available Zigbee network is required for a successful join.

## What happens at the threshold

In the machine-code replay of the board’s four-start setting, the first three runs lasted 999 ms each and shared one flash journal. On the fourth run the commissioning window was still closed at 999 ms. At 1,001 ms, the joined device queued a local Zigbee network leave request and opened the configured ten-minute window. The network dispatcher built a leave command for network address `0xFFFD`. The MAC received it as a broadcast to `0xFFFF` with the acknowledgement request bit clear.

| Initial condition | Result in the replay |
|---|---|
| One start, then continuous power | The journal still read 1 at 4,999 ms. At 5,001 ms it read 0. The next boot counted as 1. |
| Already joined, three quick restarts after the first start | The fourth start queued primitive `0x82` with ten zero argument bytes. At that point the application had entered its leave-wait phase and the stack still reported joined. |
| Factory-new, first start | With no serial input, the startup UART closed at 300 ms. The one-second timer opened the window at 1,300 ms and scheduled the first network poll 100 ms later. |
| Startup serial callback invoked while the one-second timer is pending | With the auxiliary flag clear, the timer fired and its guard kept the window closed. With the flag set, the callback cancelled the timer and appended two zeros to the journal. |

The replay uses the original scheduler, a synthetic clock and an initially erased journal. It invokes the serial callback directly to isolate its effect. That experiment establishes neither a SET-to-UART connection nor a firmware update over UART. Run `python3 analysis/scripts/replay_factory.py commissioning` from the repository root. [Machine-code replay](../scripts/C01ZCommissioning.java) · [UART startup](sdk-sources.md#when-factory-101-opens-the-serial-port)

### If power drops while the counter sector is being recycled

The commissioning counter uses all 4,096 byte positions before recycling the sector. This separate interruption test sets the threshold to three. The replay filled the last position with count 2, then interrupted the third counted start at three instruction boundaries. Each restart used a fresh CPU and the surviving journal bytes.

| Power cut during the third start | Count on the next boot | One-second commissioning timer on that boot |
| --- | ---: | --- |
| Just before sector erase | 3 | Armed |
| After erase, before writing count 3 | 1 | Inactive |
| After writing count 3 | 4 | Armed |

This covers completed flash operations on the configured profile. A power cut while the flash chip is internally programming or erasing was outside the model. [Rollover replay](../scripts/C01ZCommissioning.java)

## Does the controller need a reply to leave?

With the factory timing defaults, the controller cleared its joined flag **two seconds after a local transmit completion**. The emulator supplied success, channel access failure (`0xE1`) and a synthetic no-ACK result (`0xE9`) in separate runs. All three went through the stock MAC confirmation builder, the network queue and deferred callback `0x37234`. At 1,999 ms the device was still joined. At 2,000 ms callback `0x37640` cleared that bit, performed network cleanup and returned the stack to factory-new state. The synthetic device address survived. The emulator supplied no coordinator reply.

A missing local completion had a different outcome. The replay withheld processing of the posted leave requests and delivered the registered watchdog at four successive deadlines. Each callback posted another leave request and set its next deadline 1,500 ms later. A separate poll and watchdog invocation one millisecond past the ten-minute window still queued a leave while the stack retained its network configuration. This tests the pending-leave branch. It does not establish that a missing completion caused a failure on the kitchen unit.

### What the light application does after leave confirmation

After a local leave without rejoin, the registered application callback restarts commissioning and sets phase 2. If the commissioning watchdog was idle, the next network-state poll ran 200 ms later. If the watchdog was already armed, the callback moved its deadline to 200 ms and the watchdog ran then. The replay serviced the timers one millisecond before each deadline and again when it fell due. [Commissioning replay](../scripts/C01ZCommissioning.java)

A departing child follows a different path. When a known child indicated that it intended to rejoin, the router removed its neighbor entry, kept its other child and remained joined. The application received the departing child's IEEE address and rejoin flag through its registered callback, which returned immediately. An indication for an unknown peer also reached that callback. [Peer leave replay](../scripts/C01ZCommissioning.java)

## Which channels does factory-new pairing scan?

Factory 101 combined its two default masks into `0x07FFF800`. At the first scheduled poll, the commissioning task passed the MAC an active scan on **channels 11 through 26** with duration exponent 3. At 599,999 ms from the start of the window, the unjoined poll still kept it open. At 600,000 ms it cancelled the poll and watchdog, set channel 11 and entered application status 4. The replay used the factory clock code across hardware-counter wraps and invoked the poll at those boundaries. Radio traffic and successful association were outside this test. [Commissioning replay](../scripts/C01ZCommissioning.java)

On first detecting an acquired network inside the open commissioning window, the factory poll takes a different path. The single-white output went dark for 200 ms and then returned at the profile default brightness. [Joining during the pairing pulse](endpoints.md#when-the-network-accepts-the-controller-mid-pulse)

## What a reset command over Zigbee changes

The factory Basic endpoint accepts the standard Reset to Factory Defaults command (`0x00`, empty payload) and a vendor command (`0xF0`). They reach the same light-settings reset. In a replay of both commands, factory 101 cleared all 400 bytes of the saved light-settings image, restored the profile’s do-not-disturb flag and cleared an active 12-second Identify timer. Both commands submitted a Basic attribute report for `0xFFFE` with type `enum8` and value zero.

Immediately after each command returned, the simulated device still had its joined bit set, factory-new bit clear, and its original PAN ID and short address. This check covers synchronous processing on a joined device. The replay recorded different event codes at the journal input, `0x17` for the standard command and `0x18` for the vendor command. [Factory instruction replay](../scripts/C01ZBasicDefaults.java)

Two other kinds of light state survived both Basic commands in the single-white replay.

| State before reset | Observed afterwards |
|---|---|
| Two-second countdown, reset 600 ms after arming | One second remained at 1.8 s. By 2.3 s the output had switched off when it started on, or on when it started off. The same timing and final PWM values occurred without a reset. |
| Stored scene 11 in group 0, brightness 127/254 | The Scenes server still listed the scene. Recall restored brightness 127 and PWM compare 24,000 both immediately after the countdown test and after starting with fresh CPU and RAM. The saved scene table was byte-identical across reset. |

[Countdown and scene replay](../scripts/C01ZBasicResetState.java)

The standard reset also removed a saved weekly dim or wake schedule. When its first brightness step had already run, the transition finished once. It did not start again the next week. [Schedule results](light-levels.md#which-light-schedules-run-locally)

## What is known about SET

The factory light test configures PA7 as an input after the firmware has already selected test mode. Both PA7 levels gave the same entry decision in the replay. This leaves the physical SET connection unresolved. [Test entry and pin configuration](power-on.md#how-startup-enters-the-light-test)

On the original firmware a short press was observed to extinguish the strip temporarily. One side of the switch has ground continuity. The other side has no confirmed destination. The 20 ms input scanner at 0x269F0, the port reader at 0x26890 and the GPIO callback dispatcher at 0x2BE98 exist in the binary. Registration of the physical SET switch with any of them remains unproven. A button press contributes to the boot count only if execution re-enters startup.

The offline test interprets the journal search for 4,097 fill counts and the decision for 756 parameter combinations. External calls on the decision path are stubbed. Button wiring and radio behavior require hardware observations. [Executable test](../scripts/check_reset_paths.py)

### How the firmware handles a registered input

The factory interrupt dispatcher can track 16 GPIO inputs. In the emulator, each slot received a rising edge, armed itself for the falling edge, then received the falling edge and armed itself for the next rise. All 32 transitions reused the same 16 registrations. The application callback has a separate filter. Setting it to 0 delivered only the low transition, 1 delivered only the high transition, and 2 delivered both. The callback received the port and bit number.

The replay uses virtual A and D pins to exercise all 16 stock wrappers. The factory initializer supplies the wrapper addresses. The fixture supplies the pin assignments and a test callback. The physical SET connection on the C01Z is still unidentified. [GPIO replay](../scripts/C01ZGpioEdges.java) · [Indirect call targets](application/indirect-flow.tsv)

Startup also contains an optional pin initializer at `0x2CEDC`. Its helper at `0x12238` supplies port B, bit 1, then returns zero. The replay followed the call from `0x24D0C` back to main. It took the early return and left the encoded-pin field untouched. This startup path therefore provides no evidence that SET uses PB1. [Startup pin replay](../scripts/C01ZGpioEdges.java)

### Does the C01Z startup register SET with the 20 ms scanner?

The scanner had **zero inputs and no application callback** after the one-time light startup in both replays. The fixture supplied the recovered C01Z lighting-profile fields and ran the factory routines with the network's factory-new flag first clear, then set. Both selected the 500 Hz PWM driver on logical white pin 4. At 350 ms the serial listener was closed and the input table was still empty. This covers those startup paths with emulated storage. The PCB connection of SET remains open. [Startup and scanner replay](../scripts/C01ZPanelInputs.java)

To test what a registered button would do, the fixture then assigned a virtual input and connected its interrupt to the stock scanner wake function. An active edge armed the idle scanner for a first check after 10 ms. The first active sample started the hold counter at zero. Later samples added 20 ms each and compared the result with a 50 ms threshold.

| Virtual input sequence | Application callback |
| --- | --- |
| Release after the sample at 40 ms | No press or release notification |
| Held through the samples at 60 and 80 ms | One active notification at each sample |
| Release after the 80 ms sample | One release notification, then the scanner went idle |

Times in the table start at the first active sample. The same sequence passed with active-low and active-high inputs. The scanner itself reports repeated active samples while held. A long-press action would also need a consumer for those notifications. [Timed press replay](../scripts/C01ZPanelInputs.java)

The neighboring output timer drives registered digital indicators. With 40 ms on, 60 ms off and three transitions, the third transition restored the configured final level. A count of `0xFFFF` continued alternating without decrementing. The replay checked the digital output latch with both pin polarities. [Indicator replay](../scripts/C01ZPanelInputs.java)

## Does losing a route start the pairing pulse?

In the factory replay the strip held its brightness through a saved-network rejoin. To test what actually triggers the pairing indication, the fixture then independently set the stack’s factory-new flag. The next commissioning poll opened a ten-minute window. The light saved its profile default and started the pairing pulse. Pre-arming the alternate three-second status timer took a different branch and preserved the brightness through the first 120 ms. The radio-failure replay never set that factory-new flag. [Route repair and rejoining](network-routing.md#rejoining-the-saved-network) · [Light output replay](../scripts/C01ZPairingLight.java)

## When can an expired steering window request a reboot?

At window expiry the application checks its saved-network restore settings. With restore enabled, option byte 2 and a saved PAN of `0x2345`, the expiry handler requested a chip reboot. The missing-record case and the erased PAN marker `0xFFFF` produced no request. With the same valid PAN, clearing the enable flag or changing the option byte to 1 also prevented the request.

The replay observed the write to the reset register. When the emulator continued past that write, the handler armed a 100 ms poll. On physical hardware the reset can intervene before the poll runs. This path requires an expired commissioning window. [Stock expiry replay](../scripts/C01ZTouchlinkScan.java)
