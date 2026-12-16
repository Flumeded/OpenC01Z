# OpenC01Z reverse engineering

What does the factory C01Z do when it receives a command? These notes follow factory firmware 101 from the incoming Zigbee frame to the PWM output, then compare that behavior with OpenC01Z.

**[Compare features](feature-parity.md)** · [Read the engineering notebook](recovered/README.md) · [See the hardware results](verification-0.6.1.md#hardware-acceptance)

## Findings worth a look

| Question | What the factory code did in replay |
| --- | --- |
| [Can a strip report On and stay dark?](recovered/light-levels.md#when-onoff-and-pwm-disagree) | In one sequence the OnOff attribute changed while the PWM output stayed off. |
| [Where did my copied scene go?](recovered/scenes.md#copy-scene) | Copying scene 11 to 33 returned success. The table held two copies of 11 and no 33. |
| [Does the timer need a hub?](recovered/countdown.md) | The controller counted down locally. The command used to dim the strip determined whether the timer survived. |
| [What happens when a neighbor stops answering?](recovered/network-routing.md#when-the-destination-itself-is-a-silent-neighbor) | After 12 unacknowledged sends the router still chose the silent neighbor, even with an alternate route in its table. |

These replays explain individual factory behaviors. The cause of the intermittent missed commands in the kitchen remains open.

## Explore the evidence

- **Lighting** · [Levels and fades](recovered/light-levels.md) · [PWM pins](recovered/pwm-routing.md) · [Groups](recovered/groups.md) · [Scenes](recovered/scenes.md) · [Effects](recovered/effects.md)
- **Power and pairing** · [Startup state](recovered/power-on.md) · [Rapid restarts and SET](recovered/reset-and-set.md) · [Bootloader and OTA](recovered/boot-states.md) · [Flash map](flash-map.tsv)
- **Zigbee** · [Endpoints](recovered/endpoints.md) · [Command handlers](recovered/cluster-handlers.tsv) · [Routing and rejoin](recovered/network-routing.md) · [SDK matches](recovered/network-link-map.tsv)
- **OpenC01Z** · [Design review](firmware-review.md) · [Feature comparison](feature-parity.md) · [Verification record](verification-0.6.1.md)

## How much was recovered?

The bootloader and application assembly listings both rebuild to the original bytes. The [function index](recovered/function-index.tsv) covers 2,391 entries. REA located [14 additional callbacks](recovered/application/additional-callbacks.tsv), for **2,405 documented entries**.

Of those, **229 routines** have independent byte-for-byte matches. Compiling SDK and reconstructed C accounts for 126, and relinking SDK objects accounts for 103. The remaining entries have varying degrees of evidence, from replayed behavior to inferred labels. The [coverage notes](recovered/README.md#coverage) explain the limits of the pseudocode.

[REA exports](recovered/rea-functions.zip) · [Behavior index](recovered/behavior.tsv) · [SDK source matches](recovered/sdk-sources.md) · [Replay scripts](scripts/) · [Reproduce the analysis](../BUILD.md#regenerate-the-reverse-engineering-exports)
