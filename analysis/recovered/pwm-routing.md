# Factory 101 light-output routing

The saved light profile selects `ZT3L`, logical `c_pin=4` and `pwmhz=500`. The ZTU label identifies the physical module. The profile name selects a software pin map. [Profile fields](profile-fields.tsv)

| Stage | Factory evidence |
| --- | --- |
| Select the pin map | Startup at `0xd6ea` calls `0x12b88`. It tests 19 names using the NUL-terminated equality function at `0x1f390`. On a match it saves the selector at `0x842774`. The row at `0x58704` selects `0x15` for ZT3L. |
| Translate a logical pin | The getters at `0x12a1c` and `0x12acc` select the same four-byte records and return the port and bit respectively. The ZT3L entry at `0x58540` maps pin 4 to port B, bit 4. |
| Select PWM | `0x26594` encodes the port and bit as `(port << 8) + (1 << bit)`. Initialization at `0x12694` uses this key to search 22 eight-byte records beginning at `0x5840c`. The PB4 row selects mux 24 and PWM channel 4. |
| Set the clock | `0x125e0` starts with 48 MHz. It halves the clock until the requested frequency produces a period at most 65,533, then writes the divider minus one at `0x800782`. For the stored 500 Hz setting the resulting period is 48,000 ticks and the divider register is 1. |
| Update the output | At `0x128b0` the logical-channel writer calls `0x2bf4c`. This zeroes the phase and writes a 32-bit word with the period in the upper half and compare value in the lower half. For channel 4 that word goes to `0x8007a4`. |

### Which profile does stock use at startup?

Factory 101 reads the board profile from sector `0xF8000`. If that sector is erased or its marked record has zero payload bytes, the loader returns 2. The output driver then fails to initialize. Although the application contains a template at `0x5A898`, startup clears its RAM copy before reading the sector. The next initialization attempt retries the read. Once a profile loads successfully, subsequent calls reuse it until restart. [Factory machine-code replay](../scripts/C01ZProfileLoading.java)

| Settings supplied to the loader | Channel mode | Logical white pin | PWM frequency | Rapid-start threshold |
|---|---|---:|---:|---:|
| Reconstructed C01Z board record | Single white | 4 | 500 Hz | 4 |
| Application template explicitly supplied as the board record | Two white channels | 9 | 1,000 Hz | 3 |

The factory profile writer erases the sector, writes the text, then writes a ten-byte header containing the marker, CRC-32 and text length. It reads the record back before returning the checksum. A cold restart between the text and header writes left the loader with no usable profile. This window occurs during replacement of the board configuration. Ordinary brightness changes use the separate [light-state snapshot](power-on.md#when-a-brightness-change-reaches-storage).

To check that a completed write reaches the output, the replay changed only `pwmhz` from 500 to 400, saved the profile and started with fresh CPU and RAM. A Zigbee level of 160/254 produced a PWM compare of 37,800 against a period of 60,000 ticks. The same command on the original profile gave 30,240 against 48,000 ticks. Both correspond to 63% duty. [Profile save and startup replay](../scripts/C01ZProfileLoading.java)

The commissioning color field `rstcor:c` also matters during ordinary light control. Removing just that field from the emulated board record left the output driver installed, but the light engine failed to initialize. Endpoint 1 returned a successful Zigbee response to a request for brightness 160/254 in both runs. With the field present the white PWM compare reached 30,240/48,000. With it missing the compare stayed at zero. The original board record contains the field. Run `python3 analysis/scripts/replay_factory.py profile-loading` to repeat the comparison.

### When does PB4 start carrying PWM?

With the saved C01Z profile, startup enables PWM channel 4 while PB4 still belongs to GPIO. The first white-level write sets the timer period and compare value, then calls the pad-function selector at `0x31940` with pin `0x0110` (PB4) and function 24 (PWM4). The first write at zero took this path during light-engine startup. PB4 was already in PWM mode when startup returned.

| White level sent to the driver | PWM4 compare | PWM4 period |
| ---: | ---: | ---: |
| 0 | 0 | 48,000 |
| 500 | 24,000 | 48,000 |
| 1,000 | 48,000 | 48,000 |
| 0 again | 0 | 48,000 |

The replay starts from the recovered board settings and runs the stock driver against emulated registers. Each write resets the channel phase to zero. The levels above are native driver units. No strip brightness or pin voltage was measured. [Board PWM replay](../scripts/C01ZProfilePwm.java)

### Which GPIO helpers do the other light drivers use?

The shared digital driver initializer at `0x12cbc` accepts two required logical pins and an optional third. With PB4, PB5 and PB6 assigned in that order, it enabled all three outputs, drove the first two high and left the third low. With the third entry set to `0xff`, it enabled only the first two. Putting `0xff` in the second entry returned an error. The same replay checks all six individual set/clear helpers and reads back the first latch. The C01Z white-channel profile uses the PWM path above. [Digital output cases](../scripts/C01ZProfilePwm.java)

The firmware also has logical-pin functions for digital output. The read path at `0x12c08 → 0x268b8` samples the output latch at `0x800583 + 8 × port`. The write path at `0x12c28 → 0x268e0` updates the same latch. A physical SET press cannot be inferred from this read alone. The separate input scanner is described in the [SET notebook](reset-and-set.md).

The [decoded pin tables](pwm-pin-map.tsv) cover 72 records across four banks. An empty PWM column means that the encoded value has no matching row in this firmware's PWM table. Rows for other module profiles are firmware data and have not been tested on those boards.

To reproduce the table from the factory application, run `python3 analysis/scripts/check_pwm_map.py` from the repository root. The script checks the image hash, decodes the PC-relative loads for both pin getters and reads the loop bounds from the instructions.

## How often does stock change brightness?

The factory light engine has four update callbacks that request a new timer after **5 ms**. That is the requested scheduling delay. It does not measure the interval between physical changes in strip brightness, which also depends on the selected mode, current level, target and scheduler load.

At `0x14e8c` the firmware selects slot zero's first callback with a zero delay. The eight entries at `0x58784` dispatch as follows:

| Mode value | Initial callback | Self-registration site |
| --- | --- | --- |
| 0 | `0x16384` | `0x1639e` |
| 1, 2, 4, 5 | `0x18068` | `0x1807c` |
| 3 | Returns directly | — |
| 6 | `0x16014` | `0x16030` |
| 7 | `0x15934` | `0x15948` |

If the byte at `0x843c64` equals one, the dispatcher forces mode 7. The numerical modes here are internal mode values; mapping each one to a Zigbee command requires tracing its callers.

In the mode-zero path, `0x154bc` computes the largest absolute difference across five 16-bit level pairs in RAM. One vector starts at `0x847c68`, the other at `0x847c74`. It calls `0x1edd8` for the unsigned magnitude of each signed difference, then `0x1edb8` for the maximum. This accounts for all five inputs even though the installed strip has one output channel. The timer number, delay, callback pointer, table destinations and five channel pairs can be checked directly against the application image with `python3 analysis/scripts/check_light_timers.py`.

## Which profile settings affect brightness?

Factory 101 stores **default brightness** and **minimum operating brightness** in separate fields. The reset brightness getter (`rstbr`) and default brightness getter (`defbright`) return a percentage between 10 and 100. With 1 in either field, the getter returned 10 and left the stored byte at 1. The minimum operating brightness getter (`brightmin`) returned 1 for the same input. A 1% minimum and a 10% floor on the configured default can therefore coexist. [Getter map](profile-getters.tsv) · [Level commands and PWM measurements](light-levels.md)

The replay checks 61 getters against the field names, widths and RAM addresses in the factory descriptor table. It also checks what each returns before the profile loads. For example, `pwmhz` returns the full 32-bit value when loaded and `0xFFFFFFFF` otherwise. The pairing duration getter writes a minimum of 6 back into the profile. The default brightness getter only clamps the return value. [Profile replay](../scripts/C01ZProfileGetters.java)

## How does the shared firmware handle RGB?

The installed C01Z profile selects a single white channel. The factory application also contains an RGB pipeline, which we ran in the emulator with an RGB profile selected.

| Stage | Observed behavior |
|---|---|
| HSV conversion | Hue 30°, full saturation and full value produced RGB levels 1000, 500, 0. Hue 420° produced 1000, 0, 0. Values above 359° take the hue-zero path. |
| Channel curves | Red, green and blue use separate 256-byte tables. At input byte 128 the tables returned 108, 57 and 61 respectively. Setting the bypass flag returned 128 on all three. The white-channel selectors passed their original 0–1000 level through. |
| Combined output limit | With the RGB profile, curves bypassed, `colorpfun=1` and `colormaxp=100`, the input triplet 1000, 700, 300 became **500, 350, 150**. Disabling the limiter or selecting the single-white profile preserved the input triplet. |

The limit applies to the sum of the requested channel levels. The firmware scales the components proportionally and rounds each one separately. This is a software limit on output values. Physical current was outside the replay. [Factory color replay](../scripts/C01ZColorOutput.java)

Run `python3 analysis/scripts/replay_factory.py profile-getters` and `python3 analysis/scripts/replay_factory.py color-output` with the TC32 Ghidra processor installed.

### How do multichannel and hue fades advance?

The shared light engine has separate callbacks for channel fades and hue changes. In a 100 ms five-channel fade from `[100, 0, 20, 0, 60]` to `[0, 100, 40, 80, 60]`, callback 10 produced `[50, 50, 30, 40, 60]`. The timer requested five-millisecond steps and stopped on callback 21. In hue mode, a transition from 350° to 10° crossed zero. Reversing the direction from 10° to 350° crossed zero the other way. Each took 20 callbacks including completion. These measurements are from the shared engine in the emulator. The kitchen board has a single white PWM output. [Transition replay](../scripts/C01ZColorMath.java)

### Which way does Move to Hue travel?

On the shared RGB profile, the stock firmware chooses a direction using a 360-unit circle while the target is still a Zigbee hue byte (0–254). Only then does it convert the target to degrees. Starting at 0° with the strip already on in color mode, this can swap the shortest and longest paths. The firmware still arrives at the requested color.

| Requested hue | Direction requested | Target in degrees | Arc traveled by the stock timer |
| ---: | --- | ---: | --- |
| 150 | Shortest | 213° | Increasing, 213° |
| 150 | Longest | 213° | Decreasing, 147° |
| 200 | Shortest | 283° | Decreasing, 77° |

The replay follows the incoming command through the direction comparison at `0xDD18`, inspects the converted target at `0x171A8`, and records the applied hue as the stock scheduler runs. Hue and saturation use separate units. A saturation of 127 produces an internal target of 500/1,000. The combined command with hue 64 and saturation 254 produces targets of 91° and 1,000/1,000. [Factory color replay](../scripts/C01ZColorCommand.java)

A relative step of 25 from hue 245 reached 16 in the increasing direction. A downward step of 25 from hue 4 reached 233. Both values were observed at the internal setter and in a subsequent attribute read. [Step Hue replay](../scripts/C01ZColorCommand.java)

Continuous Move Hue has a separate quirk. Starting at 0°, an upward rate of 10 reached about 10° after one second of movement. A downward rate of 100 reached about 260°. Sending Move Hue with Stop mode and rate zero returned success both times, but the timer remained armed and the color continued moving over the next 200 ms. Sending the same Stop mode with rate one disarmed the timer, copied the applied hue to the light state and held that hue for the next 200 ms of scheduler time. [Stop replay](../scripts/C01ZColorCommand.java)

The single-white C01Z profile acknowledged Move to Hue, Move Hue, Move to Saturation, and Move to Hue and Saturation with a success response in the replay. Its hue, saturation and transition mode stayed unchanged. [Endpoint attributes](endpoint-attributes.tsv) · [Profile comparison](../scripts/C01ZColorCommand.java)

### Can an acknowledged color command leave the old hue in place?

The shared RGB profile tracks a sequence number for **Move to Hue and Saturation**. After accepting transaction 200, it accepted another 200 carrying a different hue. It acknowledged transactions 199 and 101 but kept the old hue. Transaction 100 applied. The check uses one marker across source addresses: the request numbered 199 came from a second sender.

When the incoming light-command sequence dropped by more than 100 relative to the preceding command, the dispatcher cleared the marker. Even an On command on another cluster reset it in the replay (250 → 3). The next color command, numbered 4, applied. Each tested color command returned success. The single-white profile and its ordinary dimming commands are covered separately. [RGB sequence replay](../scripts/C01ZColorCommand.java) · [Single-white Step and Toggle](light-levels.md#what-if-two-light-commands-have-the-same-zcl-transaction-number)

### Color commands while the light is off

On the shared RGB profile the nine Color Control commands numbered `0x00` through `0x08` passed their trailing mask and override to the same option check. For each command, `01 00` skipped the setter and `01 01` reached it. Each returned success and left OnOff at zero. For Move to Saturation, the latter request also changed the readable attribute to the requested 127.

**Step Color (`0x09`) handles the payload differently.** With six bytes, the firmware reads the two transition-time bytes a second time as mask and override. With eight bytes, it passes zero for both and uses the stored Options value. The tests began with the RGB light off at known xy coordinates.

| Stored Options | Requested transition | Trailing mask / override | Result for a step of (+10, +20) |
|---|---:|---|---|
| 0 | 0.7 s | 01 / 01 | Ignored |
| 1 | 0.7 s | 01 / 01 | Applied |
| 0 | 25.7 s (`01 01` on the wire) | Omitted | Applied |
| 1 | 0.1 s (`01 00` on the wire) | Omitted | Ignored |

The accepted requests delivered the original transition time and both coordinate increments to the setter. All four returned success. [Color command replay](../scripts/C01ZColorCommand.java)

On the single-white C01Z, the tested hue, saturation, combined hue/saturation and xy step requests left the dark output at zero across one second of sampling per command. An ordinary On then recalled the previous 50% white brightness. [White PWM replay](../scripts/C01ZWhiteTemperature.java)

### How the factory builds RGB curves

With a custom profile, the firmware schedules the first table update after one second. Each callback computes one input level for all three channels, then requests another callback five milliseconds later. After input 255 it stops. With all six coefficients set to 100, it bypasses the curves entirely. The installed single-white profile sends its brightness through the white output path.

For a byte input `i`, the generated value follows `255 × weight × (i / 255)^(1 / gamma)`, with gamma and weight expressed as fractions of 100. We replayed gamma settings of 50, 100 and 200 and weights of 100, 50 and 80 for red, green and blue respectively. All 768 output bytes landed within one count of the independently rounded result.

At gamma 1 and weight 0.5, the curve generator adds 0.5 in double precision before converting to an integer. Inputs 1, 3, 5, 127, 253 and 255 produced bytes 1, 2, 3, 64, 127 and 128. The replay checked the accumulator on both sides of the addition. [Curve rounding replay](../scripts/C01ZNumberFormats.java)

The default color matrix places red at xy (0.70, 0.30), green at (0.11, 0.82), blue at (0.12, 0.08) and white at (0.33, 0.33). All four values converted back to RGB within one byte count per channel in the emulator. The reverse conversion rejected xy (0, 0). Run `python3 analysis/scripts/replay_factory.py color-math` to reproduce these checks. [Factory replay](../scripts/C01ZColorMath.java)

### Which coordinates does a color command report?

On the RGB profile, the registered Zigbee endpoint can report the requested xy coordinates even when the light engine uses a different pair. These values came from the same emulated Move to Color command, followed by a stack attribute read and a read of the factory light state.

| Requested and reported xy | Light engine xy |
|---|---|
| (0, 20000) | (7865, 20000) |
| (46080, 26214) | (45874, 19659) |
| (20000, 60000) | (20000, 53737) |
| (46080, 12000) | (45874, 12000) |

With the light off and default options, the command left the target unchanged. Setting the command’s ExecuteIfOff mask and override to one changed the coordinates while the light stayed off. A coordinate above `0xFEFF` or a repeat of the stored pair left the transition time unchanged. The single-white C01Z profile skips this color path.

Move Color chooses a preset destination from the signs of the two movement rates. With rates of +100 and +200 and a starting position of (19000, 21000), it requested (7208, 53738). The engine used (7865, 53737). The transition was 1636 tenths of a second, the longer of the two axis travel times after integer division. A subsequent zero-rate command left that target and duration in place.

On the tunable-white profile, Move to Color Temperature accepts a range of 153–500 mireds. In the replay, a request for 153 immediately followed by 500 set the engine’s target back to warm while the attribute still read 153. No output timer ran between those two commands. The warm target already matched the applied level used for the firmware’s comparison.

The factory scene decoder also estimates temperature from the x coordinate. At x = 23265 it returned about 222 mireds for both y = 5000 and y = 25000. At x = 19700 it returned 153 mireds. Just below the lower end of the interpolation table, at x = 19600, it returned 125 mireds directly. These values describe the scene decoder before later conversion into the internal white-level scale. [Factory command replay](../scripts/C01ZColorCommand.java)


### How does a temperature command choose its transition time?

The tunable-white profile uses the reported temperature as the starting point. Move Color Temperature (`0x4B`) calculates the distance to the selected limit in mireds, multiplies by ten and divides by the rate in mireds per second. It drops the fractional tenth. Step Color Temperature (`0x4C`) applies the requested step within the limits and passes the supplied duration to the engine.

| Command starting at 326 mireds | Target | Duration passed to the engine |
|---|---:|---:|
| Move up at 25 mireds/s, maximum 400 | 400 | 2.9 s |
| Move down at 25 mireds/s, minimum 200 | 200 | 5.0 s |
| Move down at rate zero, minimum zero | 153 | 0.1 s |
| Step up by 100 over 0.7 s, maximum 400 | 400 | 0.7 s |
| Step down by 200 over 0.7 s, minimum 200 | 200 | 0.7 s |

In the zero-rate Move, the firmware substituted 1,000 mireds/s. A separate Move with mode zero stopped an active transition at its applied temperature. While the light was off, Move to Color Temperature, Move and Step all honored the command’s ExecuteIfOff override. Setting it changed the temperature target and left the light off. [Tunable-white replay](../scripts/C01ZColorCommand.java) · [Stop on the single-white C01Z](light-levels.md#can-a-color-temperature-command-interrupt-a-brightness-fade)

## How do the serial output drivers encode brightness?

The kitchen C01Z selects output mode 0 and drives its white strip with PWM on PB4. Factory 101 also contains eight serial output modes. The replay selects each mode with a synthetic profile and samples the emulated data output on every rising clock edge. Each mode receives the same four requests in order: RGB, the same RGB again, white only, then all channels off. [Replay](../scripts/C01ZSerialLightDrivers.java)

| Output mode | Channel data seen in the replay |
|---|---|
| 1 | Six zero bytes and `01` precede three 8-bit RGB values in the RGB-only profile. White-only and off both send zero RGB. |
| 2 | Five 8-bit slots. The bank byte is `00` for RGB and `80` for white only. |
| 3, 4 | Five 8-bit slots follow the same three header bytes in both tested configurations. |
| 5 | Each 10-bit value occupies two bytes, low five bits first. A level of 500 out of 1000 produces `1F 0F`. |
| 6 | The first frame includes the five configured drive settings. Repeating the same brightness shortens the payload from 17 to 11 bytes. |
| 7, 8 | Each 10-bit value occupies two bytes, high byte first. A level of 500 produces `01 FF`. |

These traces establish the bytes driven by the stock program. Identifying the external driver chips or measuring their electrical response would require a board populated for one of these modes.
