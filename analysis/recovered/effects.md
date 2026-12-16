# Lighting effects on factory 101

The single-white profile can play a sequence of white brightness levels locally. We ran the factory Zigbee receive path, timers and PWM code in a TC32 emulator. In a two-step effect, the PB4 compare register alternated between 48,000 and zero with a period register of 48,000. The first level lasted 500 ms and the second lasted 1,500 ms. The first level then repeated without another Zigbee command.

## Loading and starting an effect

These are vendor commands on endpoint 1, Color Control cluster `0x0300`.

| Command | Observed behavior |
|---|---|
| `0xF1` with effect data | Stores the sequence and sets the mode attribute `0xF000` to 2. Starting in ordinary white mode, the internal mode remained 0 and the row timer stayed idle. |
| `0xF0` with value 2 | Selects effect mode in the engine. The first row runs through the light-output callback, scheduled after 30 ms. |
| `0xF2` with 21 ASCII characters | Applies a live frame. A leading ASCII `0` changed full white to zero immediately. A leading `1` produced intermediate PWM values on the way to half brightness. |
| `0xF3` with a sender address and row index | While playing an effect, a peer's command jumped to that row immediately. A command containing the controller's own short address left the row unchanged. |

A live frame can receive a successful Zigbee default response while the PWM stays unchanged. With sequence 200 showing full white, a dark frame with sequence 199 from a different sender left the strip at full white. Sequence 80 also left it there. Sequence 79 switched it off, and a second frame with sequence 79 switched it back to full white. The live-frame check compares against the last accepted sequence. It skips a lower sequence when the difference is 1 through 120. [Live-frame replay](../scripts/C01ZEffects.java)

The factory dispatcher also checks the lamp’s OnOff state for six vendor commands from peers. Temperature, HSV, mode selection, effect upload, live frame and effect sync all reached their handlers’ entry paths while On. The same group and broadcast frames exited before those paths while Off. On the tunable-white profile, the same group temperature request (300 internal units) turned an Off lamp on when the coordinator sent it. From a peer, the lamp stayed off at its previous setting of 1000. [Delivery replay](../scripts/C01ZEffects.java) · [Coordinator comparison](../scripts/C01ZVendorLight.java)

The effect payload starts with an effect ID and a byte containing one mode bit per row, followed by one to eight 8-byte rows. Each row supplies two timing fields, the other mode bit, hue, saturation, color brightness, white brightness and white temperature. Internally the player uses a two-character hex ID and 26 hex characters per row. The replay exercised the full eight-row format as well as a two-row sequence.

| Row mode | Timing on the single-white profile |
|---|---|
| Immediate, 1 | Writes the PWM level and schedules the next row after `10500 − 100 × first timing field` milliseconds. Fields of 100 and 90 produced 500 ms and 1,500 ms. |
| Gradual, 2 | Schedules the next row after `11000 − 100 × first timing field` milliseconds. With a field of 100 the PWM rose monotonically, passed roughly half brightness midway and exceeded 97% before the second row. |
| Static, 0 | Starts the transition to the row's target. When started from an idle player, it leaves the next-row timer inactive. |

## Reading an uploaded effect back

Immediately after upload, the factory effect attribute `0xF003` contained the original bytes. After the firmware refreshed its attributes from engine state, the same attribute had the original length but different row data. The stored text stayed intact and playback still worked.

The reverse converter at `0x1F3C8` tries to scan the hex row with `%02x` and `%04x`. The scanner linked into factory 101 at `0x2819C` recognizes `%d` and literal characters. The converter can return success even though the row did not round-trip. A difference in this attribute after refresh is therefore insufficient to diagnose a failed upload.

## Keeping lights on the same step

The player starts its synchronization timer after a randomized delay of 10 to under 60 seconds. When armed, it checks every 30 seconds. With a group address in `0xF004`, a row update prepares a group command containing the local short address and current row index. A peer step restarts the local synchronization timer with a longer delay of 120 to under 130 seconds. These timers serve lighting effects.

Run `python3 analysis/scripts/replay_factory.py effect-player` with the TC32 Ghidra processor to reproduce the observations. [Replay source](../scripts/C01ZEffects.java)
