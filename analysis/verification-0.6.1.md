# OpenC01Z 0.6.1 verification

Target: BTF-LIGHTING C01Z, single-white end device, OTA file version 116. This record covers the host tests and kitchen hardware results. The kitchen unit completed a 0.6.0-to-0.6.1 Zigbee OTA on 10 December 2026.

| Test | Result |
|---|---|
| Restore brightness after a fade to Off | From 178, send a 700 ms fade to zero, repeat the Off request during the fade, then send plain On. The host received 178 with the preset disabled and 76 with the night preset. On, Off and Toggle half-way through a fade from 178 also restored 178. An intentional level 1 survived plain Off/On. |
| Standard dimming | The existing fade produced 140 rising and 140 falling PWM steps in 700 ms. The host exercised reversal, continuous Move, Step to the upper bound and Stop. |
| Scenes | Store and recall preserved On and level. A one-second recall from Off to level 5 with a daylight preset of 178 stayed within the target PWM range. A reordered field list restored an Off scene. A truncated list made no change. Copy Scene preserved both source and destination after reloading a simulated table. With all eight slots occupied, replacing an existing destination passed and allocating a ninth failed. The same overwrite test reproduced the original SDK failure before the fix. |
| Effects | Delayed All Off faded from 111; global scene recall restored On at 111. An unsupported effect returned an error. All four defined variants were exercised, including the two-stage 0.8 + 12 s and 0.5 + 1 s effects. The host also interrupted an effect with a new brightness command. |
| Local countdown | With the coordinator offline, expiry switched On to Off and Off to On once each. The host checked replacement, cancellation, the 24-hour limit, clock rollover and a zero-seconds report after reconnection. Plain Off cancelled the countdown, while completion of an Off effect preserved it. A power cycle clears a pending countdown by design. |
| Converter | With zigbee-herdsman-converters 26.108.1, bare On and Toggle used the device preset when enabled. With presets disabled they preserved the configured 700 ms transition. Only the 0.6.1 fingerprint exposed Countdown. |
| Network and recovery | Host suites exercised lost parents, locally refused probes, reply matching, delayed retries, coordinator-only fallback and report replay. Four wired restore simulator tests passed. |

## OTA and linked application

The receiver test fed the production OTA handler the released application using a synthetic destination address and simulated flash. It interrupted the download halfway, restarted the transfer, compared every copied byte and checked that unrelated flash stayed intact. Corrupt images, a mismatched destination and a failed boot-record write were also exercised. An independent run of the factory 101 header parser accepted manufacturer `0x1141`, image type `0xD3A3` and file version 116, and rejected a bad magic value.

Both TC32 assembly listings passed their SHA-256 checks.

The TC32 disassembly confirms that `app_task` calls both `c01z_fade_poll` and `c01z_diag_poll`. The latter calls `c01z_service_poll`. The coordinator probe response handler calls `c01z_service_reply`. These checks cover the linked code used in the OTA package.

## Release files

| File | Bytes | SHA-256 |
|---|---:|---|
| End-device application | 163,044 | `372f078c80a2ba1c6d3ca918d26a95580e3a7a94c917f2a03e183a07ebf55288` |
| [Installation kit ZIP](https://github.com/Flumeded/OpenC01Z/releases/tag/v0.6.1) | 271,234 | `68871e4ab885a4d72a288f566efe2fdc7d9d161c711d0a8726c2b8d510edf193` |

The destination-specific kitchen OTA is 163,118 bytes. Its application payload matched the release binary byte for byte. Every kit entry matched its manifest. The kit includes [0BSD](../LICENSE) and [third-party notices](../docs/THIRD_PARTY.md) in separate files.

## Independent review, 10 December 2026

Rejudge returned **PASS FOR BENCH** for the fade and Move interruption paths, countdown, scene effects, and the periodic and link-reply hooks. A separate review returned **PASS FOR BENCH** for the Copy Scene capacity fix. The release build applies `lighting.patch` to a clean SDK archive. In the resulting ELF the single-copy capacity check loads destination scene ID at offset 6 before looking up the entry. The host suite also overwrote an existing scene at capacity and copied a whole group while preserving each scene ID.

Follow-up tests pin two raw Level Control commands received while Off. Move to Level with On/Off cancels the countdown. Continuous Move with On/Off preserves it. Ordinary Off cancels it, while completing Off With Effect leaves it pending. All four application hooks are now build assertions. The final ELF passed all four, and removing the link-reply reference from a copy of the disassembly failed the assertion.

## Hardware acceptance

| OTA path | Evidence |
|---|---|
| Factory 101 ↔ file version 109 | Completed over Zigbee with the router build. |
| File version 115 → 116 | Completed over Zigbee on the installed controller. |
| Factory 101 → 116 | Factory header parser passed offline. A direct radio transfer remains open. |

Zigbee2MQTT 2.14.4 delivered the kitchen OTA from file version 115 to 116 in 14 minutes 22 seconds. A fresh read from endpoint 1 returned Basic software build ID `0.6.1`. The reboot left the strip Off at level 51. The live converter initially decoded the new countdown attribute by number only. Registering the current cluster definition on countdown access let the installed coordinator read `remainingSeconds = 0` by name. This converter-only fix is included in the kit above.

The coordinator-only kitchen wall-switch test closed on 13 December. Across eight outages with the strip initially on and the ceiling lamp unavailable for at least five seconds, Home Assistant recorded eight transitions to Off. The automation triggered 5.004–5.007 seconds after the lamp became unavailable. HA recorded the strip as Off 55–76 ms after the trigger. A separate 0.9-second interruption ended before the trigger. These are recorder timestamps. A fresh read on 13 December confirmed coordinator-only enabled and parent address zero. The historical parent address was unavailable for the individual cycles.

Open hardware checks for wider release include failover from a known router in automatic-parent mode, countdown expiry with the coordinator offline, scene recall after a power cut and visible fades near minimum brightness. The direct factory-101-to-116 radio transfer and interrupted radio retry also remain open on this image.
