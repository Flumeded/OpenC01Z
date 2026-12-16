# Factory 101 and OpenC01Z

This comparison covers the single-channel BTF-LIGHTING C01Z running OpenC01Z 0.6.1. The factory links point to recovered code and replays. The [verification record](verification-0.6.1.md) separates tests on a computer from observations on the kitchen controller.

## What changes on the strip?

| Feature | Factory 101 | OpenC01Z |
| --- | --- | --- |
| [Brightness](recovered/light-levels.md) | Level 111 produces about 44% PWM duty. | The default curve gives about 22% at 111. Set the minimum duty from 0.1% to 10%. Brightness percentages refer to Zigbee levels. |
| [Fades](recovered/light-levels.md#does-a-second-off-restart-the-fade) | Supports fades, Move, Step and Stop. | A 700 ms fade produced 140 PWM steps in each direction in host tests. Repeating Off mid-fade preserves the brightness for the next On. |
| [Time of day](recovered/light-levels.md#which-light-schedules-run-locally) | Local schedules can start ramps at specific times. | An optional preset sets plain On to 30% from midnight to 07:00 and 70% otherwise. Before time sync it uses 30%. Explicit brightness lasts for that cycle. Crossing a time boundary leaves the strip alone. |
| [Countdown](recovered/countdown.md) | Tuya command `0xF0` on cluster `0x0006` starts a local timer. | Set **Countdown** in Zigbee2MQTT to toggle once after 1–86,400 seconds. Zero, ordinary On, Off or Toggle, and power loss cancel it. The converter uses cluster `0xFC10`, command 6 and attribute 19. |
| [Scenes](recovered/scenes.md#copy-scene) | One Copy Scene replay duplicated the source ID despite a success response. | Eight scenes shared across eight groups. Copy keeps both IDs distinct. Recalling a dim scene from Off goes straight to its target without applying the daytime preset first. |
| [Off effects](recovered/light-levels.md) | A Global Scene Recall replay returned success with no output change. | All three Delayed All Off variants and Dying Light are supported. Recall Global Scene restores the saved light state during the same boot. |
| [Power restoration](recovered/power-on.md) | Startup policy and the last saved change determine the output. | Defaults to Off and the previous level. Configure startup behavior separately from the day/night preset. |
| [Pairing](recovered/reset-and-set.md) | The recovered profile counts four starts. | Three rapid cold starts request pairing. Five seconds powered clears the pending count. The physical SET wiring remains unresolved. |
| [Connectivity](recovered/network-routing.md) | Operates as a Zigbee router. | Operates as a powered end device. Choose automatic parent selection or try the coordinator directly. A failed three-minute trial returns to automatic selection. After recovery the strip reports its state. |

## Left out of this build

- Tuya’s built-in [lighting schedules](recovered/light-levels.md#which-light-schedules-run-locally) and [uploaded effects](recovered/effects.md).
- Zigbee routing, dedicated remote support and RGB or tunable white output.

[Research index](README.md) · [Controls and diagnostics](../docs/USAGE.md#light-behavior) · [Host tests](../firmware/tests/) · [Open hardware checks](verification-0.6.1.md#hardware-acceptance)
