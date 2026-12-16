# What the strip remembers after a power cut

Factory 101 saves brightness and OnOff together, then applies a separate power-on policy. The single-white board profile has `pmemory=1`, `notdisturb=0` and `defbright=100`. With those settings and a valid saved state of **off at 33.5%**, the light engine started **on at 33.5%**. These results come from executing the stock application on an emulated TC32. [Board profile](profile-fields.tsv) · [Replay](../scripts/C01ZPower.java)

| Starting state | Power-on settings | Result |
|---|---|---|
| No saved light state | Single-white profile, default brightness 100% | The engine initialized on at 100% |
| Saved off at 33.5% | Remember brightness | On at 33.5% |
| Same saved state | Use profile default | On at 100% |
| Same saved state | Custom startup brightness set to 42% | On at 42% |
| Same saved state | Remember brightness, do-not-disturb enabled | Off at 33.5% on the first restart |
| Same saved state | Second quiet-mode restart while its persisted counter was set | On at 33.5% |
| Saved light state with a damaged checksum | Single-white profile, default brightness 100% | Profile installation fell back to on at 100% |

## How the power-on policy applies the saved level

After loading a snapshot saved off at 335/1000 brightness, the power-on policy passed an **on** record at **335/1000** to the shared light-state function at `0x18D5C`. It requested attribute reports and left the immediate-output and deferred-save flags clear. The power-on policy, daily schedule and dim schedule all call this function. [Power-on replay](../scripts/C01ZPower.java)

On the white-mode path, an on record accepts brightness **10–1,000** and white temperature **0–1,000**, both in internal units. The function copies OnOff before validating the two values. In the replay, an out-of-range brightness or temperature returned an error and left both previous values intact, but the OnOff byte in RAM had already changed. This observation concerns the internal state record, not a radio command or measured output.

For an off record, the report flag also controls which values are remembered in RAM. With the flag clear, the previous brightness and white temperature survived. With it set, the function copied both from the incoming record. Requesting a deferred save in that call scheduled a snapshot five seconds later. [Record tests](../scripts/C01ZPower.java)

## When a brightness change reaches storage

The light attribute update and scene recall paths request a save after three seconds. They share timer slot 4. In the replay, the engine requested a save at level 127/1000, then requested another at 335/1000 two seconds later. At the first deadline the store was empty. At five seconds it held 335. A power cut during the pending interval can therefore lose the latest change. Saving the light state is enabled by remember mode or do-not-disturb. [Scheduler](light-levels.md) · [Scenes](scenes.md)

The callback at `0x18CD0` invokes `0x18C64`, which packs a 236-byte light snapshot. NV namespace 9, item `0xC0` holds a 252-byte record. Bytes 0 and 1 contain the additive checksum and data length. For a light snapshot, byte 4 contains the marker `0x5A`, byte 5 holds OnOff and bytes 7–8 hold the little-endian white level. Profile installation at `0x169B8` checks this record before loading the saved fields.

### A brightness command received while the strip is off

On the recovered board profile, a plain Zigbee Move to Level with `ExecuteIfOff` changed the next brightness without lighting the strip. The replay first sent level 80/254, switched off and waited for the stock firmware to save. It then requested 160/254 while off. Both commands passed through the endpoint; no test code called the save routine.

| Power cut | Level in flash (out of 1,000) | White PWM after restart |
|---|---:|---:|
| 5 ms after the new command | 315 | 15,120 / 48,000 (31.5%) |
| 15 ms after the command, when the 5 ms polling loop first observed the save | 630 | 30,240 / 48,000 (63%) |

Both flash records still said **off**. The normal power-on policy lit the strip at the recorded brightness. A subsequent Off and On reproduced the same duty. The replay created a fresh TC32 CPU and RAM for each restart and retained the emulated flash. These are PWM register readings. [Power-cut replay](../scripts/C01ZPreselectedPower.java)

### If power fails during a brightness fade

Factory 101 accepted a four-second Move to Level with On/Off from Zigbee level 64 to 224. The target changed immediately to 88.2%. Halfway through the fade, PWM was at 55.6%, while flash still held the starting level of 25.2%. Four seconds after the command, PWM was at 87% and the previous level was still in flash.

| When power was cut in the replay | PWM duty before the cut | PWM duty after startup |
|---|---:|---:|
| 2 s into the upward fade | 55.6% | 25.2% |
| 4.5 s after the command, fade complete | 88.2% | 88.2% |
| Reverse fade stopped at 57.3%, power cut 2.9 s after Stop | 57.3% | 88.2% |
| Same stopped fade, power cut 3.0 s after Stop | 57.3% | 57.3% |

Stop copied the applied brightness to the target immediately. The stored snapshot caught up three seconds later in this run. Each restart used fresh CPU and RAM state plus the flash captured at the specified time. Percentages are PWM duty on the recovered white profile. The emulator serviced the scheduler every 5 ms. [Power-cut replay](../scripts/C01ZPreselectedPower.java)

## Why two quick power cycles can turn the light on

The power-on routine at `0x1A1D0` reads a separate 16-byte policy following the marker at offset `0x9E` in sector `0xF9000`. In quiet mode, a restart from off schedules a 50 ms callback. The callback persists the restart counter, clears it in RAM and schedules another write five seconds later. A second restart between those writes found the counter and turned the engine on. Delivering both callbacks before restarting preserved off. This counter controls light output. Commissioning has a separate boot counter. [Commissioning and SET](reset-and-set.md)

Completing a new join can replace the remembered level. With power memory enabled, the commissioning callback replaced the previous 394/1,000 with the profile default 1,000/1,000 in the same snapshot record. [Join replay](endpoints.md#when-the-network-accepts-the-controller-mid-pulse)

The stock status-8 handler uses two brightness presets in sequence. Starting from a saved **off at 33.5%**, it loaded the normal default of 100% and saved that level. It then selected `rstbr=76` for the active commissioning output. The white channel target became 760/1,000. A fresh application instance using the same saved record loaded 100% again. [Power and commissioning replay](../scripts/C01ZPower.java)

Run `python3 analysis/scripts/replay_factory.py power` with the TC32 processor installed in Ghidra and `GHIDRA_INSTALL_DIR` set. The fixture starts at profile installation with an initialized output backend, creates fresh CPU and RAM state for each restart, and retains synthetic nonvolatile storage. It drives the snapshot test with the stock scheduler. For the quiet-mode tests it checks the requested deadlines and calls the callbacks in order. The results describe light-engine state before any later commissioning override. [Address index](function-index.tsv)

## Factory light test

Factory 101 has a production-test routine with its own eight-byte record. The replay entered the routine through its caller at `0x10BF8` using the saved single-white C01Z profile. At each simulated restart it created fresh CPU and RAM state, retained flash and entered the test again. The output readings came from the white PWM register. [Machine-code replay](../scripts/C01ZLightTest.java)

| Saved stage on test entry | White channel behavior |
|---|---|
| No record, or stage 2 | The first 100 callbacks produced full duty and the next 100 produced zero. Each callback requests 10 ms. At tick 12,000 the firmware saves stage 3. |
| Stage 3 | The firmware repeats the introductory channel sequence five times, then checks the hold every 500 ms. The C01Z profile specifies one minute of white and zero minutes for the other channels. At the end it saves stage 4. |
| Stage 4 | The firmware starts a brightness ramp with a 10 ms callback. The white PWM duty changed during the first eleven callbacks. |

The record holds the stage at byte 0, completed minutes at bytes 2–3 and a test-entry counter at byte 4. It shares a storage item with the 236-byte light snapshot. Writing test progress preserved all 236 snapshot bytes. Rewriting the snapshot preserved the test stage, minutes and entry count. It sampled the first 201 stage-2 callbacks individually and advanced the longer counters to their transition boundaries.

With the white hold extended to two minutes in the emulator, the first minute saved stage 3 with one minute elapsed. After a simulated power cut, test entry repeated the introduction, loaded the saved minute and finished stage 4 after one further minute of callback time.

The saved profile sets `prodagain=0`. Enabling that option in the emulator made three test entries before the five-second clear timer restart the sequence at stage 2. The commissioning boot counter has its own storage and behavior. [Factory profile](profile-fields.tsv) · [Commissioning boot counter](reset-and-set.md)

### How startup enters the light test

When the normal 300 ms UART listening window closed on a factory-new replay, the scheduler called the startup continuation at `0x24E78`. A separate test isolated the decision made by the same window-close handler. With the serial test request clear, it left the test timer idle. With that request set, it armed timer 21 immediately. The scheduler then entered the production test. Driving the emulated PA7 input low or high gave the same decision in both cases. The test supplied the serial state directly. [Normal startup](../scripts/C01ZCommissioning.java) · [Test entry](../scripts/C01ZLightTest.java)

After setting the production-test flag, the firmware switched PA7 to GPIO input, disabled its output and requested the nominal 10 kΩ pull-up. The panel scanner still had zero registered inputs. The same routine changed the radio channel from 20 to 11 in the replay. These observations describe the test routine; the switch wiring on the C01Z board remains unverified.

## Minimum voltage at startup

Factory 101 waits for a **2,200 mV module-supply reading** before continuing through application startup. In the TC32 replay, successive readings of 2,000 and 2,199 mV each caused another measurement. Exactly 2,200 mV let startup proceed. The flash program and sector-erase wrappers make the same comparison. The replay stopped both wrappers after the voltage check, before any storage operation. [Voltage replay](../scripts/C01ZSupplyVoltage.java)

The ADC driver drives PC5 high and measures it against ground. It requests a 1.2 V reference, 1/8 input scaling, 14-bit resolution and a six-cycle sample window. It collects eight samples, counts negative samples as zero, sorts the results and averages the middle four. The conversion to millivolts multiplies that average by a calibration word and discards the lowest ten bits. A calibration word of either zero or `0xFFFF` selects 1,175. With that fallback, middle samples of 1,917 produced 2,199 mV and triggered a retry. At 1,918 they produced 2,200 mV and startup continued, even with large outliers at both ends. With all eight FIFO entries missing, the per-sample waits expired and the result was zero.

**Can Zigbee report a supply dip?** The single-white endpoint has neither Battery Voltage nor Battery Percentage Remaining in the Power Configuration cluster. The generic firmware includes helpers for those attributes, but a read of either on the C01Z endpoint failed. The replay establishes a startup condition. Diagnosing a power dip on a physical controller requires a measurement at the time of the fault. [Endpoint table](endpoint-attributes.tsv)

The clock initializer checks bit 0 of analog register `0x7F` before loading hardware calibration. For an accepted calibration word, the ADC coefficient is `1015 + 5 × (word & 63)`. With identical synthetic samples of 2,048, a coefficient of 1,015 produced 2,030 mV and startup requested another reading. A coefficient of 1,330 produced 2,660 mV and startup continued. Both runs used the same 2,200 mV threshold. The hardware calibration word on the kitchen controller remains unknown. [Calibration replay](../scripts/C01ZSupplyVoltage.java)

Startup also uses the ADC to initialize the stack random-number generator. It collects four batches of 16 samples using a 64-byte FIFO, stops the FIFO after each batch, and combines the four 16-bit results into two 32-bit words. The later supply-voltage check takes eight samples. [Startup sampling replay](../scripts/C01ZSupplyVoltage.java)

The periodic status handler also tries both battery attributes. With the recovered C01Z endpoint it skipped the battery report. When the emulator supplied both attributes, the handler built a report containing their values and selected a three-second queue timeout. Its completion callback passed the status to application event 3. [Battery report replay](../scripts/C01ZSupplyVoltage.java)

The application event table contains five rows with subscriber pointers initially zero. With an observer installed in the emulator, events 0 and 1 delivered both attribute and cached readings in one record. For example, the supplied attribute pair gave 3,100 mV and 75%, while the cached pair gave 3,000 mV and 70%. Event 2 mapped input values 0, 1, 2 and 3 to 0, 0, 2 and 1 respectively. Inputs 4 and 240 produced no notification. Events 3 and 4 forwarded the status byte unchanged. The fixture supplies the optional subscriber and battery attributes. [Event record replay](../scripts/C01ZSupplyVoltage.java)

The ADC has a separate mode for reading an external analog voltage. Its pin table maps PB0–PB7 to inputs 1–8 and PC4–PC5 to inputs 9–10. The replay exercised all ten selections. Each disabled the pad's digital input and output, cleared the output latch and selected ground as the negative ADC input. The C01Z startup voltage check instead selects supply mode and drives PC5 high. [ADC replay](../scripts/C01ZSupplyVoltage.java)

## What the suspend routine preserves

The application routine at `0x874` puts flash into deep power-down, saves one word of RAM, replaces it with two no-op instructions and requests processor suspend. When execution resumes, it restores that word before releasing flash from power-down. The replay checked the six analog writes in order, two RAM bank selections, and the neighboring word. The emulator observed the suspend request and continued execution. The wake source and the conditions under which the running light calls this routine are still unknown. [Suspend replay](../scripts/C01ZSuspend.java)

A separate test followed the settings driver through the original page-read and page-program routines. A five-byte transfer starting two bytes before a 256-byte page boundary produced two SPI transactions of two and three bytes in both directions. The program path polled for ready after each page. The test supplied synthetic SPI data and a 3.3 V supply reading. [Flash page replay](../scripts/C01ZFlashPages.java)
