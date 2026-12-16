# Scenes on factory 101

The single-white C01Z stores **32 scenes**. The key is the endpoint, group ID and scene ID. Group zero worked for Store, Recall, View and Remove without any group configuration. The checks below ran the factory command handler registered for cluster `0x0005` on endpoint 1.

## Store and recall

With the light engine on and its internal level at 700/1000, Store Scene saved a 17-byte snapshot. After restarting the emulator with fresh RAM and the saved nonvolatile records, Get Scene Membership listed scene 11 and 31 free slots. Recall restored the internal level to 700, set Zigbee CurrentLevel to 178/254 and marked scene 11 valid. The light engine scheduled its output callback after 30 ms. With the single-channel PB4 output configured, the original scheduler and light engine drove the emulated PWM compare to 33,600 ticks in a 48,000-tick period. The 30 ms is the requested callback delay. Physical fade duration was not measured.

The table starts at `0x848534`. Each record has a one-byte occupancy flag, a one-byte endpoint and 57 bytes of scene data. Store, replacement and removal save the entire 1,888-byte table to NV namespace 8, item `0x24`. With all 32 slots occupied, a new scene returned `0x89` (insufficient space). Replacing an existing scene succeeded and kept the count at 32.

## Add and view

Add Scene accepts Zigbee extension fields. In the replay, Enhanced Add supplied OnOff = 1, CurrentLevel = 127 and a transition of 17 tenths of a second. The controller converted the extensions into a ten-byte light record with internal level 500. Recall restored 500 and reported CurrentLevel 127.

View Scene returned 1 for the whole-second transition. Enhanced View returned 17 in tenths. The View response contained the ten normalized extension bytes from storage. Received extension sets and snapshots captured by Store have different representations in this firmware. [Light-level conversion](light-levels.md)

### Does the saved transition control the fade?

For an already-lit strip changing from level 192 to 127, five Enhanced Add / Recall combinations produced the same 201 PWM samples over one second. Enhanced View correctly returned the stored transition, including **30 tenths (3 seconds)**. With zero or 30 stored, and with the Recall override omitted, zero or 30 in the combinations below, the first visible change in the emulated PWM register was at 35 ms and the last at 290 ms on a 5 ms sampling grid. The final compare value was 24,000/48,000 in every case.

| Stored transition (tenths) | Recall override values tested |
|---|---|
| 0 | Omitted, 30 |
| 30 | Omitted, 0, 30 |

This measures the single-white application and dimmer configuration used by the replay. [PWM comparison](../scripts/C01ZSceneFade.java)

## What happens to a running countdown?

Recalling a scene can turn the strip on or off **without cancelling its original countdown**. The replay started a two-second timer, recalled a scene 600 ms later and inspected the light both before and after the original deadline. Store Scene snapshots and scenes supplied through Enhanced Add behaved alike.

| Scene recalled from the opposite state | Before expiry | After expiry and fade |
|---|---|---|
| On at 127/254 | On, PWM 24,000/48,000 | Off, PWM zero |
| Off, with brightness 127 in the scene | Off, PWM zero. The previously active level of 192/254 stayed in memory | On again at 192/254, PWM 36,288/48,000 |

In all four trials, the scene ID and `SceneValid = 1` remained readable after the countdown had reversed the output. A scene-valid flag alone therefore cannot confirm the current output. [Replay assertions](../scripts/C01ZSceneCountdown.java)

The report and read paths can also disagree. The REA decompilation of the scene callback at `0x11F68` leads to the OnOff helper at `0xE848`. A change of state requests a countdown report containing zero. The report delay is a 16-bit sum of 36,000 and a random draw from 0 through 29,999. At draws 0 and 29,535 the delay exceeded the report helper's limit. At 29,536 and 29,999 the sum wrapped to 0 and 463. The replay inspected a zero-second report at the submission call in those latter cases. An immediate Zigbee Read Attributes returned **two seconds**, and the countdown expired. This checks what the controller submits locally. Radio delivery of that report was outside the replay.

The stored group-zero scene also survived both forms of Basic settings reset. After a fresh boot the Scenes server still listed it and recall reproduced the saved brightness at the PWM output. [Reset replay](reset-and-set.md#what-a-reset-command-over-zigbee-changes)

## Copy Scene

A single-scene copy between two existing groups returned success but preserved the source key in the new slot. Both groups already had a scene on endpoint 1. The requested destination scene ID was unused.

| After copying scene 11 from group 0x0101 to scene 33 in group 0x0202 | Factory result |
|---|---|
| Copy Scene response | Success |
| Scene Count | Increased from 2 to 3 |
| Source group membership | 11, 11 |
| Destination group membership | 12 |
| Lookup of destination scene 33 | Missing |

At `0x414B8`, the factory selects or allocates a destination slot, then copies 57 bytes from the source, including its group and scene ID. The replay covered the single-copy command. This finding concerns scene storage and does not establish the cause of intermittent Zigbee delivery failures.

## A scene can survive a restart before its group is saved

A unicast Store Scene for a new group creates the group and captures the current light level. The factory replied success with scene 9 already saved. Its APS group membership still had a pending save. Two emulator runs used the same light level and the same Store Scene command, then restarted at different points.

| After restart | Restart immediately after the reply | Restart after the queued save |
|---|---|---|
| Scene Count | 1 | 1 |
| Get Scene Membership for group `0x1234` | Invalid Value (`0x85`) | Success, scene 9 |
| Unicast Recall Scene for group `0x1234`, scene 9 | CurrentLevel returned to 178/254 | CurrentLevel returned to 178/254 |
| Remove a different, absent scene in that group | Invalid Value (`0x85`) | Not Found (`0x8B`) |

Recall left the missing group membership unchanged. Sending Add Scene for the same group and scene ID made the scene visible to the membership query again. The replay used a simulated nonvolatile record store and checked the brightness attribute and internal light level. It did not measure the interval between the two saves on hardware. [Scene replay](../scripts/C01ZScenes.java)

## Reproduce

With the TC32 processor installed in Ghidra and `GHIDRA_INSTALL_DIR` set, run the three checks from the repository root.

```sh
python3 analysis/scripts/replay_factory.py scenes
python3 analysis/scripts/replay_factory.py scene-fade
python3 analysis/scripts/replay_factory.py scene-countdown
```

The fixture passes normal commands into the registered handler and captures outgoing replies at the APS send boundary. It runs the factory scene table, attribute registration, callbacks, scheduler and PWM instructions. RAM models the peripheral registers, and a record map stands in for physical flash storage. [Replay source](../scripts/C01ZScenes.java) · [Endpoint registration](endpoints.md)
