# The factory light countdown

On endpoint 1, command `0xF0` in the OnOff cluster (`0x0006`) starts a timer. The payload is a four-byte little-endian duration in seconds. At expiry the strip changes state in either direction. A countdown started with the strip off can turn it on.

| Input to the factory application | Observed result |
|---|---|
| Start a 62-second countdown | A Zigbee read of attribute `0xF000` returned 62 when the engine had 61 seconds left. It returned 60 at the next minute boundary. |
| Replace a running countdown | The first tick followed the replacement command. Crossing the old timer deadline did not shorten the new interval. |
| Send zero, Off, On or Toggle | Each cancelled the pending timer. The ordinary lighting command took effect and the old deadline produced no further change. |
| Request 86,401 seconds with 86,400 already running | The engine kept 86,400 seconds. The Zigbee attribute read back 86,401 because the command handler also copies the request into the attribute. |
| Write two seconds to `0xF000` with standard Write Attributes while idle | The write returned success and a later read returned two. The engine stayed idle through the deadline and the light stayed on. |
| Suspend event dispatch for 2.5 seconds | The next countdown callback deducted one second. The remaining ticks and expiry moved later. |

The timer setter at `0x1800C` accepts up to 86,400 seconds. Each wake at `0x18CFC` decrements the live counter and re-arms timer 5. The application refreshes the attribute when the countdown starts, at whole-minute boundaries and at zero. The expiry path also updates OnOff and requests a state save. [REA pseudocode by address](rea-functions.zip) · [Role evidence](behavior.tsv)

## When does a countdown command queue a report?

The factory handles the countdown and its outgoing report separately. At `0xE908` the command handler selects the report delay and passes its low 16 bits to the reporter at `0xDDDC`. The reporter accepts delays up to 34,999. It removes an older pending entry with tag `0x6A` and submits a 128-byte descriptor containing cluster 6, unsigned 32-bit attribute `0xF000`, and the requested seconds. The command then passes those seconds to the timer setter even if it skipped the report.

| Selected delay | Delay received by reporter | Countdown report |
|---:|---:|---|
| 0 | 0 | Queued |
| 36,000 through 65,535 | 36,000 through 65,535 | Skipped |
| 65,536 through 65,999 | 0 through 463 | Queued |

In the endpoint replay, a coordinator unicast selected zero delay. A coordinator group command selected the randomized mode, whose 30,000 possible delays start at 36,000. Only its last 464 values wrap into the accepted range. With a selected delay of 65,535, a group command still set the live timer and its attribute to 70 seconds. At 65,536 and 65,999, it also queued a report with delay 0 and 463 respectively. The replay checks queue admission; radio delivery was not measured. [Endpoint command replay](../scripts/C01ZCountdown.java) · [Descriptor and boundary checks](../scripts/C01ZLightLevels.java)

## Does changing brightness cancel a countdown?

Two commands that turn on a dark strip have different results. With a three-second countdown already running, **Move to Level with On/Off** at level 192 turned the strip on, then the timer turned it off. **Move with On/Off** in the upward direction cancelled the timer upon receipt. The strip was still on after the original deadline.

| Starting state | Level Control command | Countdown result |
|---|---|---|
| On | Move to Level 192, with or without On/Off | Reached expiry and turned the light off |
| Off | Move to Level 192 with On/Off, or Step up 32 with On/Off | Turned the light on, then expiry turned it off |
| Off | Continuous Move up with On/Off at rate 200 | Cancelled immediately and stayed on |
| On | Continuous Move up with On/Off or Move down without On/Off, at rate 200 | Reached expiry and turned the light off |
| On | Move to Level zero with On/Off, or continuous Move down with On/Off at rate 200 | Still armed on receipt. By 1.5 seconds the light was off and the countdown had cleared. The old deadline left it off |
| On | Stop with On/Off while the dimmer was idle | Left the countdown running through expiry |

The replay delivered each command to endpoint 1 in a fresh single-white setup. It sampled the live counter and the light engine on receipt, at 1.5 seconds and at 3.5 seconds. The REA decompilation at `0xF120` shows the immediate cancel on an upward Move with On/Off when the engine was off. The transition callback at `0xE804` also calls the timer setter with zero. [Replay assertions](../scripts/C01ZCountdownDimming.java)

The [startup status batch](endpoints.md#when-the-strip-reports-its-state-after-startup) can report zero while a countdown is running. A direct read still returned the live value in the replay.

Calling a saved scene can also leave the timer active. After expiry the scene can still report itself valid while the light is in the opposite state. [Scene recall and the countdown](scenes.md#what-happens-to-a-running-countdown)

A Zigbee Basic settings reset during an active countdown left the original deadline in force for both starting light states. [Reset replay](reset-and-set.md#what-a-reset-command-over-zigbee-changes)

## Does the countdown survive a power cut?

The single-white profile restored its saved brightness and lost the running countdown in a cold-start replay. With three seconds remaining, the factory save routine wrote the light state at 371/1000 brightness. After replacing the emulated CPU and RAM while retaining both nonvolatile stores, startup restored 371/1000. The countdown was zero, and the light stayed on through 4.1 seconds of event dispatch. The test uses the factory save and startup routines with synthetic storage. [Power-cycle replay](../scripts/C01ZPower.java)

## Finding the attribute

For the single-white profile, extended Discover Attributes returned `0x0000`, `0xFFFD`, then `0xF000`. A regular discovery request limited to two records returned the first two and marked the list incomplete. Continuing from `0xFFFE` returned an empty, complete page. A client that pages from the last ID plus one can therefore miss the countdown attribute on this firmware. [Endpoint attribute table](endpoint-attributes.tsv)

## Reproduce

With the TC32 Ghidra installation from the [build guide](../../BUILD.md), run:

```sh
python3 analysis/scripts/replay_factory.py countdown
python3 analysis/scripts/replay_factory.py countdown-dimming
python3 analysis/scripts/replay_factory.py power
python3 analysis/scripts/replay_factory.py endpoints
```

The countdown replay delivers APS indications to the factory receive function at `0x3F754`, advances the emulated clock and captures response bytes at the APS transmit boundary. It runs the factory startup instructions that install the general-command callback at `0x24F4C`. The output observations are the engine state and the Zigbee attributes in the emulator. Radio transmission, current through the strip and physical timing were outside this test. [Replay code](../scripts/C01ZCountdown.java)

The endpoints replay records the handler pointers immediately after the endpoint registration routine at `0x1FC3C` for five light profiles. The receive dispatcher can reach five distinct cluster handlers from those registrations. It can also call the general-command hook. [Handler table](cluster-handlers.tsv) · [Resolved register branches](application/indirect-flow.tsv)
