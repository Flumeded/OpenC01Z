# Factory brightness commands and PWM

On the single-channel C01Z profile, requested Zigbee brightness levels 1 and 2 both produce a PWM compare of **480 out of 48,000**. Level 3 produces 576. All three can subsequently read back as `CurrentLevel = 1`. The factory application calculates the PWM value and the Zigbee attribute separately.

| Zigbee level requested | Stored target (0–1,000) | PWM compare (period 48,000) | CurrentLevel written by command | CurrentLevel on refresh |
| ---: | ---: | ---: | ---: | ---: |
| 1 | 10 | 480 | 1 | 1 |
| 2 | 10 | 480 | 2 | 1 |
| 3 | 12 | 576 | 3 | 1 |
| 4 | 16 | 768 | 4 | 4 |
| 127 | 500 | 24,000 | 127 | 127 |
| 254 | 1,000 | 48,000 | 254 | 254 |

Each row was replayed from the original level handler through its scheduled apply callback to the PWM register, then through the attribute-refresh branch using the same state. The fixture uses the saved profile's 1–100% brightness range, 500 Hz PWM and single white channel. The output state starts on, the previous on-state latch is clear, and the power-on fade duration is zero so the callback takes the immediate path. The compare counts describe the register setting. Physical light output also depends on the strip and driver. [Replay fixture](../scripts/C01ZLightLevels.java) · [Pin and clock mapping](pwm-routing.md)

An ascending sweep of all 254 positive Zigbee levels produced **253 distinct steady PWM values**. Levels 1 and 2 shared the 1% minimum. Every level from 3 through 254 increased the compare register. For this profile the measured compare was `48 × max(10, round(1000 × level / 254))`. In this sweep, sending level 2 immediately after level 1 also left the command readback at 1 because the internal target was unchanged. [Absolute level sweep](../scripts/C01ZLowLevelSteps.java)

### Rebuilding the conversion routines from C

Eight adjacent routines at `0xDB04` through `0xDD17` convert Zigbee hue, saturation, brightness and color temperature. The reconstructed C uses single precision for the scale operation and double precision when adding 0.5 before truncation. Compiling it with the TC32 toolchain reproduces four complete factory sections, including the literal pools.

| Conversion | Factory section reproduced byte for byte |
|---|---|
| Degrees to Zigbee hue | 56 bytes |
| Internal saturation to Zigbee saturation | 56 bytes |
| Internal brightness to Zigbee CurrentLevel | 52 bytes |
| Internal white temperature to mireds | 88 bytes |

The other four routines produced different instruction sequences. All eight passed the same return-value tests in the original ROM and a temporary image containing the compiled C. The replay covers every 8-bit input, the normal internal ranges of 0–360 and 0–1,000, and selected out-of-range inputs. The command and PWM checks also passed with the compiled C in place. [Reconstructed C](application/light_conversions.c) · [Verification command](../../BUILD.md#regenerate-the-reverse-engineering-exports)

The next two routines extend the reconstructed block through `0xDD83`.

| Entry | Factory behavior | C comparison |
|---|---|---|
| `0xDD18` | Measures directed hue distance. From 0° to 360° the forward distance is 360° and the reverse distance is 0°. Identical endpoints give zero in either direction. | Return values checked from every starting degree against six destinations per start, in both directions and with a second nonzero direction value. |
| `0xDD58` | Selects report mode and delay. Request 1 sets mode 1 and adds a bounded random value (0–29,999) to 36,000. Other requests set mode 2 with zero delay. | All 44 bytes match, including both literal constants. Replay checks the bound passed to the random helper and both result fields. |

Three subsequent callbacks compile byte for byte. The effect-sync timer (`0xDD84`, 40 bytes) sets both flags and rearms itself for 30 seconds. The send-result callback (`0xDDAC`, 40 bytes) selects the row from byte 31 of the queued frame for statuses 0 and 6, leaves the retry flag alone for status 4, and sets it for the remaining 253 status values. The light-state timer (`0xDDD4`, 8 bytes) calls the ordinary apply routine. The fourth routine, the countdown reporter at `0xDDDC`, passes descriptor and delay-boundary tests. Its compiled image differs in the order of three register moves. [Reconstructed callbacks](application/light_callbacks.c) · [Replay](../scripts/C01ZLightLevels.java) · [Countdown reports](countdown.md#when-does-a-countdown-command-queue-a-report)

## What does a zero Tuya brightness command do?

On a single-white C01Z starting **Off**, Tuya Level Control command `0xF0` with value zero switched the factory light state to **On** at the saved white brightness. The outgoing brightness report contained zero. A Zigbee Read Attributes request still returned zero after the PWM register had changed.

| Saved brightness | Requested value (0–1,000) | Reported value | PWM duty | Value read after Level Control Stop |
| ---: | ---: | ---: | ---: | ---: |
| 50% | 400 | 400 | 40% | 400 |
| 50% | 0 | 0 | 50% | 500 |
| 25% | 0 | 0 | 25% | 250 |

The replay delivered each command to endpoint 1, checked the OnOff and brightness reports, and ran the stock scheduler for 101 ms with the power-on fade set to zero. A standard Level Control Stop then refreshed the brightness attribute from the applied state. The PWM compare stayed at the same value across Stop. These measurements are from emulated factory code. Whether an automation uses this path depends on which Zigbee command it sends. [Replay](../scripts/C01ZVendorLight.java)

The two Tuya Color Control commands also depend on the installed light profile. With `0xE0` (white temperature), both white profiles turned on and reported the requested value of 300. On single white, the engine retained 1,000 and a factory attribute refresh restored that value to readback. On tunable white, the engine and readback both held 300. With `0xE1` (hue, saturation and value), single white returned success, stayed off and queued no HSV report. The RGB profile turned on, applied all three values and reported them as three little-endian words. [Command and report replay](../scripts/C01ZVendorLight.java)

### How do the configured brightness limits affect PWM?

The recovered kitchen profile allows 1–100%. To isolate the two places where the firmware uses these limits, the replay also supplied a 20–80% white range. A maximum Zigbee command wrote 254 to CurrentLevel immediately. The setter capped the stored target at 800/1,000. The renderer then mapped that target into the configured range, producing **67.8% PWM duty**. Refreshing CurrentLevel from storage returned 203. Independently passing a stored target of 1,000 straight to the renderer produced 80% duty.

| Zigbee level requested | Stored target | PWM duty with the 20–80% range | Refreshed CurrentLevel |
|---:|---:|---:|---:|
| 1 | 10 | 20.0% | 1 |
| 127 | 500 | 49.6% | 127 |
| 254 | 800 | 67.8% | 203 |

The renderer turns stored levels 0–9 fully off, jumps to the configured minimum at 10, and caps the input at 1,000. Between those limits it computes a slope from the configured range. It multiplies the span in thousandths by the binary64 reciprocal of 990, multiplies that result by `stored_level - 10`, adds the minimum in thousandths, then truncates. Operation order matters. With a 1–9% range and stored level 604, the factory returns 57/1,000 duty (2,736 of 48,000 PWM ticks). Exact integer interpolation would give 58/1,000.

The machine-code replay checks all 1,001 stored levels against the white target vector and PWM register for each of three ranges (factory 1–100%, synthetic 20–80% and 1–9%). It also checks stored values 1,001 and 65,535 for upper saturation. The altered limits were supplied in emulator RAM. [Brightness replay](../scripts/C01ZLightLevels.java)

## Dimming from a switch

The factory light treats **Move**, **Step** and **Stop** differently. Move starts continuous dimming. Step adds or subtracts from the endpoint’s reported `CurrentLevel`. Stop copies the brightness actually reached back to the target and updates the attribute.

| Received command | Observed on the single-white endpoint |
|---|---|
| Step up by 25 while fading toward level 127 | The new destination was 152 even though the strip had only reached 60/1,000 internally. A further step beyond the maximum saturated at level 254. |
| Move down at rate 64 | A Zigbee attribute read immediately returned level 1. At that moment the PWM compare register still held 6,384/48,000. |
| Stop 300 ms into that move | The target and applied level became 61/1,000. A Zigbee read returned 15 and PWM stayed at 2,928/48,000 for the next 150 ms. Stop with On/Off also captured the instantaneous level in an upward move. |
| Move down to the minimum | Ordinary Move left the strip on at 480/48,000. Move with On/Off ended with the strip off and PWM at zero. Step with On/Off past the bottom also turned it off. |

### What if two light commands have the same ZCL transaction number?

Starting at level 60, two delivered Step Up commands of size 10 with transaction number 180 took CurrentLevel to 70 and then 80. A third step with number 179 took it to 90. Two Toggle commands with number 178 switched the output off and back on. The white PWM compare reached zero and then returned to 16,992/48,000. All five commands returned success.

The replay supplied each frame to the ZCL receive path. This tests commands that reached the endpoint. A repeated radio transmission must also pass the lower Zigbee layers before the light handler sees it. [Step and Toggle replay](../scripts/C01ZLowLevelSteps.java)

### Why a one-level Step can leave the strip at minimum

Starting at Zigbee level 1, five successive Step Up commands of size 1 each returned success. Every subsequent read still returned level 1, and white PWM stayed at 480/48,000. Sending Stop between steps gave the same result. The instruction replay followed Step as it read CurrentLevel and requested level 2, which maps to the same internal value of 10 as level 1. When 10 is already applied, the setter returns before the command writes a new CurrentLevel. The next Step therefore starts from 1 again. [Factory instruction replay](../scripts/C01ZLowLevelSteps.java)

| Starting CurrentLevel | Command | CurrentLevel after settling | White PWM |
|---:|---|---:|---:|
| 1 | Step up by 1 | 1 | 480 |
| 1 | Step up by 2 | 3 | 576 |
| 3 | Step down by 1 | 2 | 480 |
| 2 | Step down by 1 | 2 | 480 |
| 2 | Step up by 1 | 3 | 576 |

When a downward step left CurrentLevel at 2, ordinary Zigbee Off and On preserved that value. The next one-level increase reached 3. [Switch cycle replay](../scripts/C01ZLowLevelSteps.java)

Above that floor, requests can accumulate before the strip changes brightness. A step from 1 to 3 followed immediately by three one-level steps produced readbacks of 3, 4, 5 and 6 while PWM still held at 480. After the scheduler ran, PWM settled at 1,152/48,000. The replay used the stock single-white profile and emulated registers. [Step and readback tests](../scripts/C01ZLowLevelSteps.java)

### Can a color-temperature command interrupt a brightness fade?

Yes. On the single-white C01Z, **Move Color Temperature with mode Stop** (`0x4B`, mode `0`) reached the same routine that stops the brightness fade. The replay sent a normal Level Control command to fade from level 64 to 192 over 1.1 seconds. At 300 ms the applied output was 382/1,000, while CurrentLevel already read 192.

| Color Control command delivered at 300 ms | CurrentLevel after settling | Final white PWM compare |
|---|---:|---:|
| Move Color Temperature, cooling at 25 mireds/s | 192 | 36,288 / 48,000 |
| Move Color Temperature, Stop | 97 | 18,336 / 48,000 |

Stop copied the instantaneous brightness into the target. The PWM register still held that value 1.5 seconds later. An ordinary Off followed by On recalled level 97 and the same PWM duty. On an already steady strip at half brightness, Move to Color Temperature, Move Color Temperature and Step Color Temperature each returned success and left PWM at 24,000 throughout one second of five-millisecond samples. These observations apply to commands received by the emulated factory endpoint. [Single-white replay](../scripts/C01ZWhiteTemperature.java)

### A one-second transition takes a different path

For Move to Level, the application changes a requested transition time of exactly 10 tenths to zero before calling the brightness setter. In the replay, values 7, 9, 11, 15 and `0xFFFF` all reached the setter unchanged with the in-flight adjustment at zero. The zero argument still produced a fade on the configured single-white engine.

Starting at Zigbee level 64 and requesting 192 gave the following applied brightness values. Each replay began with the same settled state and timer cadence.

| Requested transition | Internal argument, tenths | Applied at 300 ms, out of 1,000 | Applied at 700 ms | Settled |
|---|---:|---:|---:|---:|
| 0.9 s | 9 | 411 | 629 | 756 |
| 1.0 s | 0 | 537 | 756 | 756 |
| 1.1 s | 11 | 382 | 561 | 756 |

### How long does a plain On or Off take?

The C01Z profile sets `onofftime` to 800 ms. A full-brightness switch took about 0.83 seconds in the factory replay. At half brightness it took about 0.43 seconds. Both directions used the saved brightness.

| Starting or recalled Zigbee level | Off to darkness | On to saved level | PWM changes in each direction |
| --- | ---: | ---: | ---: |
| 127 (50%) | 425 ms | 430 ms | 79 |
| 254 (100%) | 825 ms | 830 ms | 159 |

Times run from the endpoint command to the last change in the PWM compare register. The fixture advances the factory scheduler in 5 ms increments. The first change appeared after 35 ms for Off and 40 ms for On. Radio delivery and the LED strip’s electrical response are outside this measurement.

The firmware also stores separate On and Off times. With an empty settings sector, profile mode 0 supplied 800 ms for both, and mode 1 supplied zero. Applying a seven-byte record with 700 ms On and 300 ms Off changed both values immediately. Restarting the emulator after 4,995 ms restored the defaults. Restarting after 5,010 ms restored 700 and 300, even with profile mode 1 selected. The fixture kept the emulated flash sector across restarts and recreated the CPU and RAM. [Factory dimmer replay](../scripts/C01ZDimmer.java)

### Does a second Off restart the fade?

Each delivered plain Off sets OnOff to zero and schedules the output update 30 ms from that command. A second Off received before the fade starts moves the deadline. Once dimming has started, the existing fade can keep advancing while the next update waits. [Factory command and PWM replay](../scripts/C01ZRepeatedOff.java)

| Off commands delivered to endpoint 1, relative to the first | First drop in white PWM | First zero |
|---|---:|---:|
| Once at 0 ms | 35 ms | 600 ms |
| At 0 and 20 ms | 55 ms | 620 ms |
| At 0 and 200 ms | 35 ms | 605 ms |
| Every 20 ms from 0 through 200 ms (11 commands) | 235 ms | 800 ms |

The emulated strip started at level 178/254, with a PWM compare of 33,648/48,000. Every command got a success response and the OnOff attribute already read Off. At the mid-fade repeat the compare had fallen to 23,424. All four runs reached zero in 111 downward steps. Times use a 5 ms sampling interval and begin at application delivery. The test sends separate commands with fresh transaction numbers.

### When OnOff and PWM disagree

Factory 101 can acknowledge **On** and return **On** to a subsequent Zigbee read while the PWM compare remains zero. The replay reproduced this on the single-white profile when an Off/On reversal coincided with the end of the preceding On fade.

| Factory-code replay at 50% brightness | OnOff read | Brightness recorded as applied | PWM compare over the next five seconds |
| --- | --- | ---: | ---: |
| Reversal at fade completion | On | 500/1,000 | 0/48,000 |
| Same commands, reversal starts one 5 ms scheduler tick later | On | 500/1,000 | 24,000/48,000 |

Both runs had 15 ms between Off and On, and both commands received a successful ZCL Default Response. In the first run, the earlier fade's completion callback saw the new Off state. At `0x18318` it passed five zero outputs to the output driver while the stored white brightness remained 500. The subsequent On left the compare at zero. Repeating plain On also left it at zero for another second. An explicit Move to Level with On/Off at level 254 restored 48,000/48,000. These times describe the emulator's scheduler; the kitchen incident has no matching command and PWM trace.

Even with a normally completing fade, the default response and a subsequent OnOff read reflected the command before the output moved. Servicing the unicast report queue at the same emulated time also emitted an OnOff attribute report of zero while the compare still held 24,000. With default responses disabled, a delivered unicast On still brought the output up. A delivered group Off produced no immediate default response and faded the output down. A plain Move to Level while off returned success even though the default level options left the target unchanged. [Factory endpoint and PWM replay](../scripts/C01ZDimmer.java)

Ordinary On and Off also worked with repeated, decreasing and wrapped ZCL transaction numbers. Seven unicasts alternated between coordinator and peer senders with sequences 200, 199, 199, 80, 79, 255 and 0. Each reached the OnOff handler, returned success with the supplied sequence, and changed the OnOff attribute. After each 500 ms interval the PWM compare alternated between 0 and 24,000 (half duty). This replay starts with an APS indication already delivered to the endpoint. [OnOff transaction replay](../scripts/C01ZDimmer.java)

### Can the strip turn off without its state report reaching the coordinator?

Yes. In the factory-code replay, an incoming unicast Off reached the single-white endpoint and turned the light engine off. The controller queued a priority OnOff attribute report to coordinator address `0x0000`. It removed the report from the application queue as soon as it handed it to Zigbee. The report requested neither an APS acknowledgement nor a ZCL Default Response. A simulated network no-ACK result (`0xE9`) reached the sender. No repeat was queued during the next 1.2 seconds, and the controller still read Off locally. A missing report can therefore leave a coordinator with an old state even after a delivered command. The kitchen incident has no trace establishing whether its command or its return report went missing. [Executable replay](../scripts/C01ZApsDelivery.java)

The regular reporting path behaves differently. In the same firmware, the regular OnOff report sender requested a ZCL Default Response and retained the report for one second. With the stock timer serviced at its deadlines, the first test report went out at 1 and 801 ms. A second report queued two seconds later went out at 1, 201, 401, 601 and 801 ms relative to its enqueue time. Each repeat carried the same ZCL transaction sequence and a new APS counter. Local network success and local no-ACK produced the same schedule. A matching Default Response from the coordinator at 100 ms retired either report after its first transmission. [APS delivery and retry rules](network-routing.md#which-delivery-failures-does-aps-retry)

### Can a report fail before radio transmission?

Yes. The factory ZCL encoder requests temporary event storage for its header and payload. The replay first delivered an Off command, which changed the local state and queued a priority report. It then reserved all 32 event buffers before servicing the send timer. On its first send, the encoder returned `0x89` before posting anything to APS. The application removed the report. After all blocks were released, neither the priority queue nor the deferred send queue received a retry over the next 1.2 seconds. A separate encoder test released just one 16-byte block and successfully sent a **new** report to the simulated APS boundary. The kitchen controller’s buffer use at the time of its missed commands is unknown. [Off command replay](../scripts/C01ZApsDelivery.java) · [Buffer allocation replay](../scripts/C01ZEventBuffers.java)

| Usable bytes per event buffer | Number of buffers |
|---:|---:|
| 16 | 8 |
| 52 | 12 |
| 172 | 12 |

A small allocation takes the first available block that fits and can spill into either larger pool. The firmware has a separate set of 36 Zigbee packet buffers. During two consecutive report allocation failures, RAM counters for keys `0xFFFCFF02` (no fitting event block available) and `0xFFFCFE89` (ZCL encoder allocation failed) each advanced twice. A later successful send preserved the counts. These observations come from executing the factory code with in-memory buffers. [Role index](behavior.tsv)

A report can also disappear one step earlier. The stock endpoint applied a unicast Off even when the application heap had no room for its 148-byte report record. Both the queue and the captured output stayed empty. Releasing storage left the queue empty until a new report was requested. In the successful run the same report occupied 156 bytes including its header, all returned at dispatch. The stock application starts with 6,136 allocatable bytes in this heap. The replay imposed the memory pressure locally. [Application heap and Off report replay](../scripts/C01ZApplicationHeap.java)

### Which light schedules run locally?

Factory 101 accepts five vendor scheduling commands on the Color Control cluster (`0x0300`) of the single-white endpoint. The controller can run these from its local clock after receiving Zigbee LocalTime. In the replay, schedules loaded from saved flash after a fresh boot. [Clock source](network-routing.md#what-clock-does-a-journal-entry-use) · [Factory schedule replay](../scripts/C01ZLightSchedules.java)

**When multiple ramps start together.** With all four dim and all four wake rows due Monday at 08:00, the factory recorded all eight occurrences. Starting from Off selected the fourth wake row and finished at its 50% target. Starting from On selected the fourth dim row and finished Off. Each eligible callback cancels the earlier ramp before arming its own. Recompiling the eight callbacks reproduced the complete 456-byte factory block at `0xDF84–0xE14B`. [Reconstructed C](application/light_schedules.c) · [Simultaneous schedule replay](../scripts/C01ZLightSchedules.java)

| Command | What the factory controller does |
|---|---|
| `0xF4` | Stores up to four dimming schedules and reports the configuration on `0xF007`. An enabled row starts only while the strip is on. A five-minute white ramp from 80% ended with the strip off. |
| `0xF5` | Stores up to four wake schedules and reports on `0xF008`. An enabled row starts only while the strip is off. It starts early enough to reach the requested level at the configured time. A five-minute ramp reached 80%. A two-unit hold kept it on for ten more minutes, then switched it off. |
| `0xF6` | Stores a separate daily profile with up to six timed phases and reports on `0xF009`. Enabling it cleared the enable flags in both other schedule tables. The disabled rows survived a reboot after the pending settings saves ran. |
| `0xF7` | Chooses random start and end minutes inside a configured window. Reports the requested window on `0xF00A`. |
| `0xF8` | Stores up to four rows that alternate the light on and off within a local time window. Each row sets the on and off durations and the light preset. Reports the requested settings on `0xF00B`. |

**Repeating on/off window.** A Monday 08:00–08:10 row with two minutes on, three minutes off and a 70% white preset turned on at 08:00. The firmware requested its first phase check one second later and subsequent checks every ten seconds. Replaying that cadence switched the light off at 08:02:01 and on at 08:05:01. At 08:10 it restored the initial OnOff state. The stored brightness stayed at 70% even when the strip had started at 42%. A manual dimmer command during the window cancelled the phase timer and preserved the new brightness through 08:10. The weekly row stayed enabled. A one-shot row disabled itself at the scheduled end and stayed disabled after saving and rebooting. [Cycle replay](../scripts/C01ZCycleWindow.java)

**Restart during a cycle.** After a power cut in the off phase, the replay restored the weekly row. Its first local-time update at 08:03 left the phase timer inactive. It skipped the 08:05 on phase and resumed the following Monday at 08:00. A settings report can also precede persistence. When a Tuesday edit appeared in the outgoing configuration report and the CPU restarted before the deferred save, the previous Monday rule returned. The previous rule was still in flash at 4,999 ms. After the stock scheduler ran through 5,010 ms, the Tuesday rule survived a reboot. [Restart and settings tests](../scripts/C01ZCycleWindow.java)

**A backward clock correction can end a phase.** The phase callback uses the absolute difference between the current local time and the phase start. For a two-minute on phase started at 08:00, moving the clock back to 07:58:01 left it on. At 07:58:00 the callback switched it off. [Clock correction replay](../scripts/C01ZCycleWindow.java)

**Interrupting a weekly action.** A manual brightness change stopped a dim ramp, a wake ramp, or the ten-minute hold after a wake. In all three replays the strip accepted the new brightness. The Monday row stayed enabled, skipped Tuesday, and ran again the following Monday when the strip was in the required on/off state. [Weekly action replay](../scripts/C01ZLightSchedules.java)

A standard Basic reset during a weekly dim or wake ramp clears the programmed row. If the first brightness step has already run, the active ramp still finishes. In separate replays, the dim ramp reached its final target of 10/1000 and turned off, and the wake ramp reached 800/1000 and stayed on. Neither ramp started the following Monday. Each row had survived a reboot before the reset; after the reset, restarting and loading both tables produced no compiled schedules. [Schedule replay](../scripts/C01ZLightSchedules.java)

**After a clock correction.** With a Monday 08:00 row and no previous occurrence, a first clock reading of 08:00:04 started the action. At 08:00:05 it skipped the action and remembered the occurrence. Moving the clock back one second then left the lamp alone. Once the action had run, moving the clock back through 08:00 on the same Monday did not run it again. Moving forward to 09:00 the following Monday did run it an hour late. These cases were tested through the stock time-response handler. [Clock correction replay](../scripts/C01ZLightSchedules.java)

**Across midnight.** A wake scheduled to finish Monday at 00:02 with a five-minute ramp compiled to **Monday 23:57**. The firmware subtracted five minutes and wrapped the hour, but kept the Monday weekday bit. The replay skipped Sunday evening and accepted Monday evening, one day later than the intended start. A row with a zero weekday mask was eligible on every day until its first successful start, when the controller disabled it and saved the change. [Weekday and one-shot cases](../scripts/C01ZLightSchedules.java)

**A 75-minute wake ramp.** A Monday finish time of 08:45 produced a start record with hour 6 and minute 90. The factory calendar arithmetic treated that as 07:30 and the ramp started on time. Moving the finish to 01:45 produced hour 255 and minute 90 because the schedule compiler subtracted two from the one-byte hour. The evaluator treats 255 as an unspecified hour. At the intended 00:30 start, the row was still idle. Both configurations went through the normal vendor command and clock update paths in the emulator. [Wake lead-time replay](../scripts/C01ZLightSchedules.java)

**Two phases at the same time.** The daily profile sorts its nine-byte phase records by hour and minute before saving. For phases at 20:30, 06:15 and 20:30, with different settings on the two evening rows, the saved order was 06:15, 20:30, 20:30. Both evening records contained the settings from the first 20:30 row. [Daily profile replay](../scripts/C01ZLightSchedules.java)

### Random on/off windows

For a requested Monday 08:00–10:00 window, the factory code chooses an on time between 08:02 and 08:29 and an off time between 09:30 and 09:57. A 30-minute window uses narrower ranges. Changing the random seed changed the chosen start in the replay. With a Monday 23:59–Tuesday 01:59 window, both actions fell on Tuesday and the controller ran them on that day.

The controller reports the requested times and saves them after a five-second delay. Midnight leaves the selected minutes alone. Startup reloads the requested times and runs the selection code again. A row with a zero weekday mask disabled itself after use. A Monday row stayed enabled after a restart.

The scheduler checks for an exact minute. Jumping the clock from one minute before the chosen start to one minute after left the light off. In a separate occurrence, jumping past the chosen end left it on. Tuesday’s matching minute did nothing to the Monday row. Servicing the following Monday’s end switched it off.

A manual brightness command during an active window took priority for the rest of that occurrence. The strip stayed at the requested brightness through the scheduled off minute. Two overlapping Monday rows also interacted. The first switched the strip to 70%. The second row’s 40% start passed while the first was active. The first row then switched the strip off during the second window. The replay exercises endpoint 1 on the single-white profile and advances the factory scheduler against a supplied clock. [Factory window replay](../scripts/C01ZRandomWindow.java)

### What happens to the daily profile after a manual command?

With a daily profile set to 20% at 08:00 and 80% at 10:00, mode 0 produced 50% at 09:00 and again at 21:00 as the level fell toward the next morning’s setting. With mode 15 the controller kept the previous 80% until the 08:00 boundary, then lowered it in fifteen four-percentage-point steps. The first callback was due after one second and subsequent ones at one-minute intervals.

A manual brightness command at 23:58 cancelled the active ramp and scheduled evaluations on an enabled weekday. The minute counter started at two. The firmware released the override on the third tick, then scheduled an evaluation ten seconds later. A manual change at the same time on an excluded weekday left the profile running.

The stock OnOff handler also pauses the profile for *On with Recall Global Scene* and *On with Timed Off*. Both commands left the light in its previous state whether it started on or off. The application returned “unhandled”, but the cluster wrapper sent a successful Zigbee Default Response. This establishes one way an acknowledged command can leave the strip unchanged. The replay does not establish the cause of the intermittent kitchen failures. [Factory instruction replay](../scripts/C01ZDailyLight.java)

### Does a manual brightness override survive a restart?

The daily profile survived a fresh application startup from the same emulated settings sector. Its manual override and minutes-to-midnight counter cleared. Before time synchronization the clock read January 2000. The evaluator kept the output level and requested a one-second retry, then replaced it with a ten-second retry before returning. With a Monday-only profile it left the level alone when synchronized to Tuesday and applied 50% when synchronized to 09:00 the next Monday. This checks the schedule’s output after startup. Power-on brightness is handled separately. [Cold-start replay](../scripts/C01ZDailyLight.java) · [Power-on behavior](power-on.md)

Editing the profile during a manual override also cleared the override immediately. One pending minute callback ran once more and removed its timer. With the replacement profile enabled, the next evaluation applied its new brightness. With it disabled, the controller left evaluation stopped, including after the next startup. [Profile replacement replay](../scripts/C01ZDailyLight.java)

### Which reports does a new single-channel controller configure?

Factory 101 returned these three rules on endpoint 1 before the coordinator sent any Configure Reporting command. Intervals are in seconds.

| Attribute | Minimum | Maximum | Reportable change |
|---|---:|---:|---|
| OnOff | 1 | 65,534 (18 h 12 min 14 s) | A Boolean state change |
| CurrentLevel | 1 | 65,534 | 1 raw level unit |
| Basic ApplicationVersion | 1 | 150 | 0 |

The coordinator can replace a rule. A CurrentLevel override of 2 s / 5 s / 10 units survived a fresh emulator boot carrying only the saved flash sectors. Running the factory reporting-reset routine restored 1 s / 65,534 s / 1 unit. All values were read back through the endpoint. The same executable also declares extra color reports for its other channel profiles. [Factory defaults replay](../scripts/C01ZReportingDefaults.java)

### When does a brightness change produce an automatic Zigbee report?

Factory 101 accepted a Configure Reporting request for CurrentLevel on endpoint 1, cluster `0x0008`. Read Reporting Configuration returned the requested minimum of 2 seconds, maximum of 5 seconds and change threshold of 10 raw level units. Starting the reporting timer also required a binding for that endpoint and cluster.

| Previous report | CurrentLevel | Result in the factory replay |
|---|---|---|
| 50 | 60 | No report at the minimum interval. A change of exactly 10 was suppressed. |
| 50 | 61 | Sent 61 after the minimum interval elapsed. |
| 61 | 50 | Sent 50 after the minimum interval elapsed. The same rule applied to decreases. |
| 61 | 61 | Sent 61 again at the five-second maximum. |

With the stock scheduler driving the clock, the first report carried 50 at two seconds. The next carried 61 at five seconds. The unchanged level was reported again at ten seconds. A separate OnOff configuration with both intervals zero sent once per Boolean change while bound. Removing the OnOff binding stopped those reports and preserved the Level binding.

The sender updates its cached brightness **before** it allocates the outgoing report. With a change threshold of 3, a previous report of 50, and all event buffers temporarily occupied, the cache advanced to 80 while no frame reached APS. After buffers were released, values 80 and 83 stayed silent. A change to 84 produced the next report. This run used a zero maximum interval. It shows how the coordinator can retain a stale brightness after a local allocation failure. [Factory reporting replay](../scripts/C01ZAttributeReports.java)

### What happens when a reporting binding is restored?

With the two-second minimum, five-second maximum and ten-unit threshold above, the stock scheduler reported level 50 at two seconds. The replay then removed the level binding. At four seconds the endpoint returned 80 to a Read Attributes request. The attempted automatic report had restarted both interval counters, but the last reported value was still 50. Restoring the binding left the earlier levels unreported.

| Level after restoring the binding | Next automatic report |
|---|---|
| 90 | At six seconds, when the new minimum interval elapsed |
| 52 | At nine seconds, when the new maximum interval elapsed |

These times are measured from scheduler startup. This experiment explicitly removed a binding from the endpoint. Losing power to a mesh router is a separate event. [Factory scheduler and ZCL replay](../scripts/C01ZAttributeReports.java)

### Selecting brightness while off

Factory 101 defaults the Level Control `Options` attribute (`0x000F`) to zero on this profile. A plain Move to Level while off left the saved brightness unchanged. With `ExecuteIfOff` enabled, asking for level 192 updated the target to 756/1,000 while PWM stayed at zero. A subsequent ordinary On brought PWM to 36,288/48,000. This setting can therefore account for a difference between a button that sends plain On and an automation that explicitly sets the level.

The replay exercised both ways to set the option. A per-command mask and override of `01 01` enabled it for one request. Writing `01` to the Options attribute enabled subsequent ordinary requests. A per-command override of `01 00` then suppressed an individual request. Move to Level with On/Off directly turned the strip on at the requested nonzero level.

Factory 101 checks **whole option bytes** when deciding whether to change a saved level while off. It uses the command override only when the mask equals `0x01`. In that case only override `0x01` enables the change. With any other mask it checks whether the stored Options byte is nonzero.

| Stored Options | Command mask / override (hex) | Observed Move to Level while off |
|---|---|---|
| 00 | 03 / 01 | Ignored |
| 00 | 01 / 03 | Ignored |
| 00 | 01 / 01 | Applied |
| 02 | 00 / 00 or 03 / 00 | Applied |
| 02 | 01 / 00 or 01 / 03 | Ignored |
| 03 | 01 / 01 | Applied |

Each request received success. An attribute read showed which requests changed the saved level. PWM stayed at zero and the following On recalled the last accepted level (160/254, compare 30,240/48,000). [Option-byte replay](../scripts/C01ZLowLevelSteps.java)

The fixture feeds all eight Level Control commands to the registered factory endpoint and advances its event loop in 5 ms increments. It reads the Zigbee attribute, light-engine state and PWM register independently. Times refer to this emulated clock. To reproduce, run `python3 analysis/scripts/replay_factory.py dimmer` with the same Ghidra setup as the lighting replay. [Dimmer replay](../scripts/C01ZDimmer.java)

## Command, apply and refresh

1. The level handler at `0xEED4` converts the request with `0xDBFC`. This rounds the requested level times 1,000/254 and caps it at 1,000. The handler raises a result below 10 to 10. The setter at `0x16F94` writes the primary target and its mirror at state offsets 2 and 24.
2. For a changed level, the handler writes the incoming level to the CurrentLevel attribute and schedules slot 10 with zero delay. Callback `0xDDD4` invokes `0x17548`. The immediate white-output path builds a five-channel vector at `0x847C68`. Its fourth value drives the strip. The native PWM path accepts every integer from 0 to 1,000 and writes 48 compare ticks per unit. It rejects a vector with any channel above 1,000 before updating the register.
3. During refresh, `0xE74C` selects state offset 2 in mode zero and offset 24 otherwise. It rounds that value times 0.254. If the resulting byte is 0, 1, 2 or 3, the refresh writes 1 to endpoint 1, cluster `0x0008`, attribute `0x0000`. This is where requests 2 and 3 lose their original values in the attribute.

## Fade increments

The mode-zero transition callback requests another timer after 5 ms. For a synthetic change of 100 internal units over 100 ms, the factory routine at `0x14D48` selects six units per callback. The rising sequence starts at 6, 12, 18 and ends at 90, 96, 100 on callback 17. The falling case reaches zero in the same number of callbacks. A change of 10 units over 100 ms uses one unit per callback. The replay checked the PWM register after each step. Actual timing on a loaded controller depends on when its scheduler runs the callback.

## When a timer fires

Logical fade slot 0 maps to framework slot 35. Immediate output slot 10 maps to slot 45. All 64 framework slots share one wake event from a pool of 24. Arming a light timer writes an absolute millisecond deadline and schedules a wake one microsecond later. The event pump reads the 16 MHz tick counter. If the slot is still early, the dispatcher returns the remaining delay in microseconds. A due callback runs with its slot already inactive, so it can rearm itself.

In the factory-code replay, two light timers armed at tick 0 with a 5 ms delay shared a wake at tick 16. That wake moved the next deadline to tick 80,016. At that tick slot 45 ran. Slot 35 ran one microsecond later. The following wake freed the event. Cancellation keeps the callback pointer, and the framework's rearm function changes a zero delay to one millisecond. The replay also checks rollover of both the hardware tick register and the software millisecond counter.

**With the startup exception handler installed, a full timer pool can stop the main loop.** In the replay all 24 event nodes were occupied and the framework had no existing wake. Arming a light timer marked the slot active. The failed wake allocation recorded source line `0x115` and event `0x14`, then called the handler installed during application initialization. It disabled interrupts and branched to itself. The timer call never returned. The same handler receives diagnostics for a null schedule or unlink request. [Factory startup and deadline replay](../scripts/C01ZTimerDeadlines.java)

With the handler unregistered, the same allocation failure returned null and the light timer reported success. Freeing a node left the slot pending until another timer woke the dispatcher. That earlier result applies to the isolated scheduler. No live trace places the kitchen controller in either path. [Isolated scheduler replay](../scripts/C01ZScheduler.java)

To repeat the queue tests, run `python3 analysis/scripts/replay_factory.py scheduler` with the Ghidra setup below. The fixture supplies clock ticks and integer-divider results. Slot selection, event allocation, dispatch, cancellation and the callback body use the recovered TC32 instructions. [Scheduler fixture](../scripts/C01ZScheduler.java)

## Other output configurations

Factory 101 contains nine output-driver selectors. The replay checked the initializer and the values passed to each rendering function with five distinct input levels. Only selector zero was followed to the C01Z PWM register.

| Selector | Initializer | Render function | Values passed to render |
| --- | --- | --- | --- |
| 0 | `0x1492C` | `0x149C8` | Five 0–1,000 levels |
| 1 | `0x13C64` | `0x13D44` | First three scaled to 0–255, last two unchanged |
| 2 | `0x14038` | `0x140BC` | Five 0–255 levels |
| 3, 4 | `0x14248` | `0x1432C` | Five 0–255 levels |
| 5 | `0x1327C` | `0x13340` | Five 0–1,023 levels |
| 6 | `0x136C0` | `0x137BC` | Five 0–1,023 levels |
| 7, 8 | `0x14618` | `0x146D8` | Five 0–1,023 levels |

Run `python3 analysis/scripts/replay_factory.py lighting` with the TC32 processor installed in Ghidra 12.2 and `GHIDRA_INSTALL_DIR` set. The replay executes the factory arithmetic and register-write instructions. It supplies integer-divider peripheral results, captures reporting calls, and runs the immediate output callback through the original event pump. The separate fade-increment test invokes each fade step directly. The conversion checks also cover the supported hue, saturation and color-temperature ranges in the shared application. [Build guide](../../BUILD.md)

## What happens when a timer runs late?

The stock software-event pump compares the current 32-bit hardware tick with each due tick. At the C01Z clock rate of 16 MHz, a callback is eligible from its deadline through **one tick short of 30 seconds overdue**. In the TC32 replay, a 200 µs event scheduled across a clock rollover fired at its wrapped deadline. When serviced one second late, a repeating callback ran once and scheduled its next interval from the service time. It did not replay the missed intervals. [Timer replay](../scripts/C01ZTimerDeadlines.java)

At **exactly 30 seconds overdue**, the same event stayed queued. In an isolated queue, later polls at 31, 100, 200 and 268 seconds after the deadline still skipped it. The callback became eligible again when the hardware counter returned to its original due value, 268.435456 seconds after the missed deadline. A pending light callback also recovered sooner when another framework timer was armed. That registration replaced the stale wake, and the next pump reached the original light callback one microsecond later. The test deliberately withheld service for 30 seconds. Whether the kitchen controller ever experienced such a gap is unknown.

The MAC also uses a separate hardware compare timer. In the replay, event 2 in MAC state 1 advanced the attempt counter and armed timer 3 for 200 µs. The normal interrupt reached callback `0x32D00` with the stored MAC context. With the interrupt withheld, the main-loop poll still waited at exactly one second past the deadline and reached the same callback one **hardware tick** later. This verifies dispatch on both paths. Packet delivery over the air was outside the replay. [Timer and MAC dispatch targets](application/indirect-flow.tsv)

### The separate 32-slot dispatcher

The application also contains a 32-slot dispatcher at `0x244`. With two overdue slots in the replay, it serviced the older deadline and returned. A second poll ran the repeating callback and scheduled its next deadline from the time of service. An empty table returned −1. With a deadline 32 hardware ticks ahead it returned 2, and with 15 ticks left it returned 50. Each return value was also written to RAM. This replay enters the dispatcher directly. Its caller in normal operation is still unknown. [Timer replay](../scripts/C01ZTimerDeadlines.java)
