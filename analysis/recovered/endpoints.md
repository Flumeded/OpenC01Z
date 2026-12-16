# Factory 101 endpoints and OTA identity

On the single-white C01Z, reading OTA cluster attribute `0x0008` returns image type `0xFFFF`. The same firmware sends image type **`0xD3A3`** in its Query Next Image request. Both results come from running the original instructions with the stock client configuration. They agree with the owner's observations on the controller.

## Where the two values come from

The factory endpoint builder at `0x1FDDC` creates the application's cluster and attribute records. During stack registration, `0x1FC3C` routes cluster `0x0019` through the OTA client initializer at `0x250DC`. The client registers a separate SDK attribute table through the descriptor at `0x59F34`. Reading image type through the stack getter returned a two-byte `0xFFFF`. The current file version attribute returned 101.

To request an update, `0x2E84C` takes the image type and manufacturer from the client configuration at `0x843364` and the current file version from `0x84343C`. The request encoder and ZCL header builder then produce the following frame at the APS interface. The replay set the transaction sequence to `0x2A`.

| Frame bytes | Field |
|---|---|
| `01 2A 01` | Cluster-specific client-to-server frame, transaction sequence, Query Next Image command |
| `00` | Field control, hardware version omitted |
| `41 11` | Manufacturer `0x1141` |
| `A3 D3` | Image type `0xD3A3` |
| `65 00 00 00` | Current file version 101 |

## Where the controller gets its Zigbee model and manufacturer

The factory application contains five Zigbee model names. On endpoint 1, startup first writes `TS0505B` to the Basic Model Identifier attribute (`0x0005`). Later the light profile selects the model. The emulated endpoint returned these values to Basic cluster reads.

| Light profile | Model Identifier |
|---|---|
| Single white (`c`, the C01Z profile) | `TS0501B` |
| Tunable white (`cw`) | `TS0502B` |
| RGB (`rgb`) | `TS0503B` |
| RGB + white (`rgbc`) | `TS0504B` |
| RGB + tunable white (`rgbcw`) | `TS0505B` |

Manufacturer Name (`0x0004`) is selected separately. If the attribute is empty, the initializer combines `_TZ3210_` with the product suffix from flash. With an erased product record it uses the built-in suffix `4diksdlb`. Both archived reads of the studied C01Z contain `agjx0pxt` at offset `0xFB000`. Supplying those eight public product characters in a synthetic record reproduced `_TZ3210_agjx0pxt`.

An existing manufacturer name takes precedence. After the first boot saved that name, a fresh CPU with the saved Zigbee attributes retained it even when supplied a different product suffix. The factory initializer skipped the product-record read on that boot. The replay reads each string through the Basic endpoint, including the initial model at the intermediate startup stage. It does not establish that a coordinator can interview the real board during that stage. [Factory identity replay](../scripts/C01ZBasicIdentity.java)

## What the light exposes

The board configuration specifies `cmod=c`. The same application recognizes four other strings. The table counts attribute rows in the factory application's endpoint records after initialization. Some clusters, including OTA, use a separate table when registered with the Zigbee stack. [Full attribute list by mode](endpoint-attributes.tsv)

| Channel profile | Endpoint 1 device ID | Endpoint 1 attribute rows | Endpoint 242 attribute rows |
|---|---|---:|---:|
| `c` | `0x0101` | 50 | 6 |
| `cw` | `0x010C` | 59 | 6 |
| `rgb` | `0x0102` | 60 | 6 |
| `rgbc` | `0x010D` | 62 | 6 |
| `rgbcw` | `0x010D` | 62 | 6 |

Endpoint 1 has profile `0x0104`, nine input clusters and two output clusters, OTA and Time. Endpoint 242 has profile `0xA1E0`, device ID `0x0061` and one output cluster, Green Power. The factory builds each endpoint in a 24-byte record and stores its cluster list and attribute values in a four-kilobyte arena.

## Green Power transmit queue

Factory 101 holds **one pending Green Power transmission**. This queue serves Green Power devices on the stack that registers endpoint 242. The strip receives ordinary On/Off and Level Control commands on endpoint 1.

| Source-ID request in the factory replay | Pending entry | Local confirmation |
| --- | --- | --- |
| Add for device A, handle 0x11 | A, handle 0x11 | Added, handle 0x11 |
| Replace for A, handle 0x22 | A, handle 0x22 | Replaced, **old** handle 0x11 |
| Add for device B, handle 0x33 | A, handle 0x22 | Queue full, handle 0x33 |
| Remove A | Empty | Removed, handle 0x22 |

Initialization registered a callback table at `0x843560`. All four confirmations followed its first pointer to `0x354F8`. The replay also checked that the stack released the replaced, rejected and removed buffers. It used synthetic identifiers and stopped short of transmitting any radio traffic.

Six complete Green Power sections, including queue replacement and alias calculation, match the linked Telink router library. With the synthetic source ID `0x11223344`, the original alias routine returned `0x3344`. With `0x12340000`, it returned `0x1234`. Run `python3 analysis/scripts/replay_factory.py green-power` to repeat the checks. [Replay](../scripts/C01ZGreenPower.java) · [Linked section map](network-link-map.tsv)

Once the pending request matched a device, its timer waited **20 ms** before submitting the frame to the MAC. The matcher accepted a four-byte Source ID or an eight-byte address. For the eight-byte address, the endpoint also had to match unless the lookup specified all endpoints. In the replay, changing only the endpoint left the request queued. [Queue and MAC replay](../scripts/C01ZGreenPower.java)

With the proxy commissioning window open, a separate forwarding timer sent a Commissioning Notification. The same synthetic indication took 101 ms with the received quality field set to zero and 37 ms with it set to one. Both reached the outgoing Zigbee transport with a newly allocated ZCL sequence number. [Commissioning notification replay](../scripts/C01ZGreenPower.java)

### When does the Green Power proxy switch channels?

In the isolated proxy replay, a Channel Configuration response reached the transmit queue only while commissioning was open and the temporary master address matched the controller. The radio moved from channel 20 to the requested transmit channel 15. A matching MAC completion returned it to 20 immediately. Without that completion it returned after five seconds. A second channel request during the dwell changed the return channel while preserving the original deadline and transmit channel. [Proxy response replay](../scripts/C01ZGreenPower.java) · [Channel timing replay](../scripts/C01ZRadioRetune.java)

The stack tracks four incoming indications alongside the single outgoing request. A fifth indication allocation returned zero while all four slots were occupied. For a non-forwarded indication, the proxy kept the buffer for two seconds, then released it and made that slot available again. [Indication replay](../scripts/C01ZGreenPower.java)

An ordinary Green Power On command with a four-byte Source ID and a Move Up command with an eight-byte MAC source address both reached the stock proxy. The latter retained its source endpoint and one-byte rate through four deferred callbacks. With an empty proxy table and commissioning closed, neither command produced an outgoing ZCL notification. Both packet buffers were released after two seconds. [Receive replay](../scripts/C01ZGreenPower.java)

The stock startup installed the proxy’s source-lookup handler at `0x3510C` with both empty and saved network settings. It left the separate application observer table empty in both cases. In the emulator, supplying that table exposed two optional hooks. One received 1 when commissioning opened and 0 on explicit closure or expiry. The other could decline a Green Power Channel Request during commissioning. [Startup replay](../scripts/C01ZRejoin.java) · [Observer replay](../scripts/C01ZGreenPower.java)

### Which handler gets Green Power table requests?

Factory 101 registers endpoint 242, cluster `0x0021`, twice during startup. The light application registers its generic handler first. The dedicated Green Power registration then returns `0x8A` (duplicate). Booting with either an empty or a saved network record leaves the generic handler installed. [Startup replay](../scripts/C01ZRejoin.java)

The same **Proxy Table Request** for index 3 produced two different outcomes in the emulator. The defaults below apply to the single-white C01Z.

| Registration order | Result |
|---|---|
| Factory order | The generic light handler received the request. No proxy-table reply reached the outgoing Zigbee transport. |
| Dedicated handler registered by itself | The proxy sent a success response with zero entries and start index 3. Its response used the local sequence counter. |

With the dedicated handler installed, the factory decoder recognized four client-to-server commands on endpoint 242. Notification and Commissioning Notification accepted both Source ID and extended-address inputs. Sink Commissioning Mode decoded its two manager addresses. Pairing Configuration decoded a group, alias and endpoint list. All four reached the same proxy callback, which returned unsupported-command status (`0x81`). The outgoing default response carried that status and the original command ID. [Factory replay](../scripts/C01ZGreenPower.java)

In the dedicated Pairing handler, adding the same group again updated its alias in place. After adding a second group, a fresh emulator restored both groups and their aliases from simulated flash. Removing one group preserved the other. Removing the last group cleared the proxy entry, including after a second restart. A three-second commissioning window expired on the third one-second tick. Closing it after the first tick canceled the timer. These tests exercise the proxy implementation independently of the startup registration conflict. The kitchen strip’s On/Off and brightness commands use endpoint 1. [Green Power replay](../scripts/C01ZGreenPower.java)

## Switch and power-on settings

Factory 101 accepts three vendor commands on endpoint 1, Color Control cluster `0x0300`, even on the single-white board. Each command updated a setting and produced a ZCL Report Attributes frame in the replay. Reading the same three attribute IDs through the standard Read Attributes command returned `0x86` (unsupported attribute).

| Command | Setting | Result in the factory replay | Outgoing report |
| --- | --- | --- | --- |
| `0xF9` | Power-on policy | A 12-byte custom policy selected 42% startup brightness. | `0xF00C`, type `0x48`, count byte followed by the record |
| `0xFA` | Do-not-disturb after power loss | Values 1 and 0 enabled and disabled the live flag. | `0xF00D`, type `0x10`, one Boolean byte |
| `0xFB` | Plain On and Off fade times | A seven-byte record set 700 ms On and 300 ms Off. Bytes 2–3 and 5–6 hold the respective durations in big-endian order, counting from byte zero. | `0xF00E`, type `0x48`, count byte followed by the record |

The queue keeps the latest pending report for each setting. The fixture enabled do-not-disturb, changed the fade times, then disabled do-not-disturb before running the send queue. The application emitted two reports in order, first the fade times and then do-not-disturb off. A coordinator collecting reports would miss the intermediate enabled state in this sequence.

Run `python3 analysis/scripts/replay_factory.py switch-settings` to repeat the test. It delivers ordinary unicast commands to the registered endpoint and captures the outgoing frames where the application hands them to APS. [Replay](../scripts/C01ZSwitchSettings.java) · [Fade timing and persistence](light-levels.md#how-long-does-a-plain-on-or-off-take) · [Power-on behavior](power-on.md)

## Which values survive initialization

The factory and stack read the same CurrentLevel on endpoint 1. Writing 70 through the factory setter made 70 immediately readable through the stack. Writing Current Scene 7 through the stack also updated an indexed nonvolatile record. With fresh RAM and the saved records, the endpoint builder restored Current Scene to 7 and initialized CurrentLevel to its descriptor default of 1. The light engine can subsequently set CurrentLevel from its own state. This test ends before that stage.

Run `python3 analysis/scripts/replay_factory.py endpoints` with the TC32 Ghidra processor and `GHIDRA_INSTALL_DIR` configured. The replay supplies the channel-mode string, temporary heap and nonvolatile record storage. It executes factory registration, attribute reads and writes, and outgoing query encoding. It also compares every generated attribute row with the checked-in catalog. The catalog contains attribute definitions only. [Replay source](../scripts/C01ZEndpoints.java)

## Identify and the pairing light

Factory 101 advertises Identify (cluster `0x0003`) on endpoint 1. During startup the call at `0x109A0` enables its server. Replaying this call before endpoint registration adds the Identify handler to all five profile tables. Skipping it in an emulator leaves the advertised cluster in the endpoint descriptor but omits its command handler. [Registered handlers](cluster-handlers.tsv)

The registrar passes two Identify attributes to the stock server on endpoint 1, IdentifyTime and ClusterRevision. It then offers the same table to a second registration hook. That slot was empty in the single-white startup replay and added no handler. A separate emulator check installed a stand-in to verify the arguments that optional hook would receive. [Endpoint registration replay](../scripts/C01ZEndpoints.java)

On the single-white profile, **Identify changes the white PWM output**. The startup code installs a separate lighting observer for cluster 3 at `0x109A8`. Both Identify and Trigger Effect reach `0xDF6C`, which starts light timer 2 after 5 ms if the effect is idle. Identify Query leaves it idle. [Observer registration replay](../scripts/C01ZEndpoints.java)

**Even a zero-second Identify or a Stop Effect request started a light pulse when the effect was idle.** The replay started each command at level 100 and sampled white PWM every 5 ms for four seconds. All nine commands produced the same 361 brightness changes in the same order, reached 48,000 and 4,800 counts, and returned to 18,912. With a 30-second request, Identify Query still reported time remaining after the light had settled. [Single-white replay](../scripts/C01ZDimmer.java)

| Request | IdentifyTime immediately after delivery | Largest timing shift from the one-second Identify trace |
|---|---:|---:|
| Identify for 0 seconds | 0 s | 5 ms |
| Identify for 1 or 30 seconds | Requested duration | 0 ms |
| Trigger Effect with Blink, Breathe, Okay, Channel Change, Finish or Stop | 0 s | 10 ms |

Starting at Zigbee level 100 (PWM 18,912/48,000), a three-second Identify drove PWM to 48,000 within the first second. A Blink request during the active effect was followed by a low of 4,800. By the three-second sample the output had returned to 18,912, where it stayed for five more seconds. The Identify Query still returned one second at the three-second sample and stopped responding after expiry. The replay sampled the hardware register every 5 ms and ended with the original On state and CurrentLevel. [Identify command replay](../scripts/C01ZDimmer.java)

Touchlink Identify Request (cluster `0x1000`, command 6) has its own duration handler at `0x1219C`. In a stock-code replay, one second armed two 500 ms ramp phases, three seconds armed six, and zero cancelled the active timer. The request handler translates the default duration `0xFFFF` to five seconds. Calling the light routine directly with the same sentinel also produced ten phases. The replay exercised the light routine on an emulated single-white profile. [Duration replay](../scripts/C01ZPairingLight.java)

Touchlink also forwards the duration to the destination endpoint. With endpoint 1, the indirect call at `0x40E14` reached `0x1F95C` and set IdentifyTime to 30. Asking for 12 seconds on the Green Power endpoint left the value on endpoint 1 at 30. A separate sender at `0x40E18` encoded a two-byte duration in both standard and manufacturer-specific Identify frames. The replay called that sender directly and captured the frames before radio transmission. [Endpoint replay](../scripts/C01ZEndpoints.java)

The visible pairing pulse comes from the network-status callback. On entry to status 3, `0x19510` selects the indicator using the board profile. This unit has `wfct=10`, `pairt=15`, `remdmode=1` and `rstbr=76`. That gives a ten-minute commissioning window and a fifteen-second light indication. The table shows the first two seconds of white PWM.

| Time from first PWM sample | 0 s | 0.25 s | 0.5 s | 0.75 s | 1 s | 1.5 s | 2 s |
|---|---:|---:|---:|---:|---:|---:|---:|
| Compare, period 48,000 | 36,480 | 23,568 | 6,576 | 1,152 | 480 | 6,576 | 36,480 |

The timer takes 100 steps per second, reverses direction each second and stops after 15 half-cycles. At 19 seconds, with no further network-status events, PWM had reached the configured default of 48,000/48,000. The previous target of 394/1,000 was still in RAM. These values are from executing the stock instructions with the recovered white-channel profile and an emulated clock. [Board settings](profile-fields.tsv) · [Pairing replay](../scripts/C01ZPairingLight.java)

### A command can succeed while the pairing indication controls PWM

The stock endpoint accepted an Off command 0.5 seconds into its normal 15-second pairing indication and returned a successful Zigbee default response. At 17 seconds a separate Read Attributes request returned **Off**, while the white PWM register held **48,000/48,000**. The same test starting from 39.4% brightness with the indication idle ended at zero duty. The replay delivered incoming APS indications and decoded the outgoing ZCL responses. It used an emulated radio boundary and PWM registers. [Command replay](../scripts/C01ZPairingCommands.java)

| Command | Attribute read after indication | White PWM after indication | Same command sent again |
| --- | --- | ---: | ---: |
| Off | OnOff = 0 | 48,000 / 48,000 | 0 / 48,000 |
| Move to Level with On/Off, level 64 | CurrentLevel = 64 | 48,000 / 48,000 | 48,000 / 48,000 |

The ramp completion path at `0x15384` loads the profile default and passes it to the output conversion routine. In a six-second replay with a 42% profile default, the Off attribute stayed clear while PWM settled at 20,160/48,000. A repeated level 64 reached `0x16FFE` with both the requested internal level and the stored comparison value equal to 252. The setter returned 1 without starting a new transition. Changing the request to 65 produced 12,288/48,000, and returning to 64 then produced 12,096/48,000. This explains how an acknowledged command and the PWM output can disagree **during commissioning**. The original intermittent failures during ordinary network use have not been linked to this path. [Command and register checks](../scripts/C01ZPairingCommands.java)

### Alternate pairing indication

With the reminder mode changed from the board's saved 1 to 0, the stock firmware drove a square wave. A configured duration below six seconds became six. With a 20-minute commissioning window, a duration of 605 seconds stayed at 605, while 606 selected the full 1,200 seconds. A shorter one-minute window capped a 120-second indication at 60 seconds. In a six-second replay, PWM alternated between zero and 36,480/48,000 every 250 ms, then returned to the white profile default. With this mode, repeating level 64 after expiry restored the requested duty. On the shared RGB paths, the bright half selected red, green, blue or all three according to the pairing color. Stopping used the normal profile color and level. Those RGB cases checked the arguments to the channel writer. [Alternate-mode replay](../scripts/C01ZPairingCommands.java)

### When the network accepts the controller mid-pulse

The first commissioning poll that sees an acquired network closes the open window and selects status 5. In the replay, the strip had previously been on at level 100/254. The poll ran half a second into its pairing pulse, immediately drove white PWM to zero, and scheduled a callback for 200 ms later. PWM stayed at zero through 199 ms. At 200 ms the callback applied the profile default of 100% brightness.

That brightness persisted. The factory NV driver read back 394/1,000 before the join and 1,000/1,000 afterwards from light snapshot item `9:0xC0`. The Zigbee CurrentLevel attribute became 254. The join path also set IdentifyTime to 180 seconds. Both network status 2 and status 5 reached this countdown with the Identify registration bit set and profile kind zero. Clearing the bit or selecting kind 2 left IdentifyTime at zero in the replay. [Transition checks](../scripts/C01ZNetworkStatus.java) Two seconds later it read 178 while the white PWM remained at full brightness.

After a new Move to Level request for 100, the white output settled at 18,912/48,000 again. A second poll with the commissioning window already closed preserved that output and its target. The replay supplied the joined state, channel 15 and synthetic network identifiers. Factory instructions handled the poll, timers, attribute updates and record storage. [Replay](../scripts/C01ZPairingLight.java) · [Power-on memory](power-on.md)

Run the two replays with `python3 analysis/scripts/replay_factory.py dimmer` and `python3 analysis/scripts/replay_factory.py pairing-light`.

## When the strip reports its state after startup

On startup with a saved network, factory 101 schedules a light-state report for **15.000 to 16.999 seconds later**. The delay comes from a 15,000 ms base plus a remainder below 2,000. A factory-new startup skips that timer. When the timer fires, the firmware checks the factory-new flag again and reads the cached network class. A device with a saved network and class 0 queued its current light reports. Classes 1 and 2 each left the queue unchanged. A factory-new device also skipped reporting when given a stale class-0 cache. These results cover the application queue before radio transmission. [Stock report replay](../scripts/C01ZStatusReports.java)

The class comes from three fields. A factory-new flag or a nonzero byte at `0x847FEA` selects class 2. Otherwise bit 1 at `0x847FF0` selects class 0 when set and class 1 when clear. The application caches the result at `0x842439`. The factory light test has a separate flag at `0x8437A6`. The replay entered the test with class 0, then serviced the report timer. It still reached the normal state-report routine.

The startup batch also queues the do-not-disturb flag (Color Control attribute `0xF00D`) after 1,000 ms and the 12-byte power-on policy (`0xF00C`) after 1,500 ms. These are queue delays. With a custom power-on level of 420, the submitted policy contained `01 A4` in its brightness field.

The countdown report in the same batch can be stale. In the replay, a newly armed 62-second countdown already had a report queued. Servicing startup timer 3 replaced that report with zero, while the live counter and its readable On/Off attribute both still held 62. A zero in this startup report therefore cannot establish that the countdown expired. [Factory replay](../scripts/C01ZStatusReports.java)

### What the vendor status value reports

The same status routine reports the profile's signed `zllvalue` in Tuya data point `0x51`. The saved C01Z profile contains −50. The application subtracts 10 and converts the result to an eight-bit link-quality threshold. The stock conversion maps −110 to 0, −15 to 255 and −60 to 134. The receiver setting matches the shape of the Telink SDK's `touchlink_lqiThresholdSet` setter, with a different field offset in factory 101. [Profile fields](profile-fields.tsv) · [Threshold and payload replay](../scripts/C01ZStatusReports.java)

A live change exposed a difference between the active setting and the reported one. With a temporary value of −70 the active threshold became 80. The next full status report still encoded −50 from the profile and left the active threshold at 80. A coordinator reading this report alone cannot verify the active threshold.

## How two endpoints set up a binding

The stock Zigbee stack holds the first End Device Bind request for 20 seconds. If another endpoint requests binding in that window, the stack checks for a shared application profile and matches each endpoint’s output clusters against the other’s input clusters. A profile mismatch or an empty match list produces status `0x86` for both endpoints. If the second endpoint never arrives, the first gets `0x85` when the timer expires.

A success reply means the endpoints are compatible. To change their binding tables, the stack then sends an Unbind request for the first matching cluster. If that entry exists, the request removes it and the stack removes the remaining matches. If the endpoint replies `NO_ENTRY` (`0x88`), the stack sends Bind requests for all matches. This concerns which endpoint receives commands for a cluster. It does not establish which radio route a packet takes.

The offline REA/Ghidra replay exercised both outcomes with On/Off in one direction and Level Control in the other. It checked the addressed frames and responses through the last callback. Whether the production C01Z takes this role during ordinary pairing remains unverified. [Executable replay](../scripts/C01ZEndDeviceBinding.java)

## What does factory 101 advertise during interview?

A Node Descriptor request returned router, MAC capabilities `0x8E`, manufacturer `0x1141` and stack compliance revision 21. A Power Descriptor request returned `0xC110`. The replay sent each request through the stock ZDO dispatcher and read the serialized reply at the APS send boundary.

| Endpoint | Profile | Device | Input clusters | Output clusters |
|---|---|---|---:|---:|
| 1 | Home Automation (`0x0104`) | Dimmable Light (`0x0101`) | 9 | 2 |
| 242 | Green Power (`0xA1E0`) | Proxy Basic (`0x0061`) | 0 | 1 |

A Simple Descriptor request for unused endpoint 2 returned status `0x83`. Requesting endpoint 0 returned `0x82`. Both replies carried zero descriptor bytes. [Factory interview replay](../scripts/C01ZAnnouncements.java)

The Power Descriptor reply reads a two-byte value from RAM. Calling the setter at `0x366F0` with `0x4221` changed the next reply from the stock `0xC110` to `0x4221`, even after the input buffer was overwritten. A separate helper at `0x366DC` zeroed all 16 endpoint rows when called directly. The registration count remained one, and lookup of the previously registered proxy endpoint failed. Neither replay establishes that stock startup calls either helper. [Factory interview replay](../scripts/C01ZAnnouncements.java)

## Reading back a brightness reporting rule

In a factory 101 emulator replay, endpoint 1 accepted a rule for CurrentLevel with a 3-second minimum, a 300-second maximum and a change of 7 brightness units. One Read Reporting Configuration request asked for both CurrentLevel and an unknown attribute. The reply returned the complete level rule followed by status `0x86` for the unknown ID. Each result kept its own attribute ID.

The stock endpoint emitted a four-byte Configure Reporting success record. Its client decoder also accepted a single success byte and produced an empty list of per-attribute results. The replay exercised the client encoders directly and delivered their payloads to the stock server. This establishes the wire format; it does not establish when the kitchen controller initiates those requests on its own. [Factory reporting replay](../scripts/C01ZZclFoundation.java)

Factory 101 contains a two-byte decoder consistent with the SDK’s Discover Commands request. In the emulator, the decoder copied the starting command and count into its own buffer. Sending Discover Commands Received or Generated to endpoint 1 on the Level Control cluster produced a Default Response with failure status `0x01` in both cases. [Command discovery replay](../scripts/C01ZZclFoundation.java)

## What counts as a successful Find and Bind?

Factory 101 contains both Zigbee Find and Bind roles. The replay invoked the compiled entry point directly. A user action that starts this procedure on a stock C01Z has yet to be identified.

| Initiator scenario | Application result | Observed behavior |
|---|---|---|
| No devices in the candidate queue | `0x06` | Endpoint 1 broadcast an Identify Query. The five-second response window expired. |
| Two candidates in the queue, neither answered | Success | The controller sent each endpoint a Simple Descriptor request, five seconds apart, and finished when the queue was empty. |
| One candidate advertised Level Control, Scenes and On/Off | Success | With only On/Off and Level Control selected for matching, the controller requested the peer’s IEEE address. Both matching clusters resolved to endpoint 8 in the resulting binding table. Scenes had no destination. |

In the target role, commissioning asked the application to identify for 180 seconds. The C01Z callback returned immediately and left the endpoint’s IdentifyTime at zero. The first five-second poll then completed the operation. When the replay held IdentifyTime above zero, the 37th poll completed it at 185 seconds. This callback is separate from the endpoint handler for incoming Zigbee Identify commands. [Factory Find and Bind replay](../scripts/C01ZFindingBinding.java)

### How many peers can wait for Find and Bind?

The initiator queue held four short-address and endpoint pairs. The firmware declined a fifth while the queue was full. After the first peer was dequeued, the fifth was accepted, and all five Simple Descriptor requests came out in arrival order with the original endpoints. The target role declined the same input. This replay supplied candidates at the queue entry in emulation. [Candidate queue replay](../scripts/C01ZFindingBinding.java)

When the initiator received an Identify Query Response through the registered light endpoint, the timeout in the response became the controller’s own IdentifyTime. Peers reporting 12 and 30 seconds produced local countdowns of 12 and 30 seconds. In both runs the candidate queue stayed empty and the five-second discovery window returned result `0x06`. The replay used the matching sequence number from the outgoing query and delivered the response at the APS boundary. [Identify response replay](../scripts/C01ZFindingBinding.java)

## Which endpoints does Touchlink report?

On the factory single-white profile, Device Information returned one matching endpoint, the light on endpoint 1. Requests starting at index 1 or 2 returned zero records and preserved the requested index. The separate Get Endpoint List utility returned both registered endpoints, including the Green Power proxy on 242.

In the replay, the profile interoperability setting changed the light's Device Information record from profile `0xC05E`, device `0x0100` to profile `0x0104`, device `0x0101`. Both records described endpoint 1. [Factory device-information replay](../scripts/C01ZTouchlinkScan.java)

### How does an inter-PAN frame reach an endpoint?

In the emulator, a Touchlink Device Information request with an extended source address and an Identify Query with a short source address both reached the delivery queue for endpoint 1. The receiver saved the source PAN, stripped the two-byte network stub and five-byte APS header, and preserved the ZCL payload. A cluster absent from the endpoint tables released the receive buffer without queuing a delivery. This replay stops at endpoint selection. [Receive replay](../scripts/C01ZTouchlinkScan.java)

On transmit, the stack prepended the network stub to a private APS buffer copy. An extended destination retained its IEEE address and requested a MAC ACK. Short mode produced the broadcast address `0xFFFF` with the ACK request clear. Both modes could consume a previously saved PAN once when its selection flag was set. [Transmit replay](../scripts/C01ZTouchlinkScan.java)

## What does the Basic status report contain?

On the single-white profile the report builder queued three one-byte unsigned integers. Attribute `0x0001` came from the endpoint’s Application Version, `0xFFE2` was fixed at `0x35`, and `0xFFE4` carried the runtime flag at `0x845CD4`. With that flag set to 1 the builder selected a 1,000 ms queue interval. With it clear the interval was 3,000 ms and the completion callback also changed. The optional string provider returns zero in this image, so neither form includes `0xFFE5`. [Report builder replay](../scripts/C01ZNetworkStatus.java)
