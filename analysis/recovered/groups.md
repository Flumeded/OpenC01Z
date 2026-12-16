# When factory 101 remembers a Zigbee group

The factory application replies to Add Group as soon as it has updated its RAM table. The main loop saves that table later. In a replay of the stock code, restarting between the reply and the save lost the new group. Once the save ran, restarting preserved both membership and the ability to control the light with a group-addressed command.

| Sequence in the replay | Result after restart |
|---|---|
| Add group `0x1111` and run the queued save. Add `0x2222`, receive success and restart before the next save. | The controller listed only `0x1111`. View Group returned `0x8B` for `0x2222`. |
| Add `0x2222` again and let the save finish. Remove `0x1111`, let that save finish and restart. | An On command addressed to `0x1111` left the light engine off. The same command addressed to `0x2222` turned it on. |
| Remove All Groups from endpoint 1, run the queued work and restart. | Get Group Membership returned an empty list and 32 available slots. |

The replay used factory code for group commands, APS endpoint selection, light control and the callback queue. Each restart created a fresh emulated CPU and retained only the simulated nonvolatile records. The radio and physical flash were outside the test. The experiment establishes the order of the reply and save. It does not measure the interval on a powered controller.

## Storage and delivery

The APS table has 32 rows of 28 bytes. An occupied row holds a group ID, eight endpoint slots and an endpoint count. The callback at `0x484E0` writes all 896 bytes to NV namespace 2, item 5. Startup reads that record at `0x4850C`, then recounts its occupied rows. An absent record initializes an empty table. [Per-function evidence](behavior.tsv)

Get Group Membership with an empty filter returned every occupied group. A filter containing one present and one absent ID returned only the present ID. Adding an existing membership returned `0x8A` and kept the same count. For light control, the group receive queue at `0x48BA0` schedules endpoint selection at `0x489C8`. Matching indications proceed to endpoint dispatch at `0x49394` and on to the registered lighting handler. [Replay source](../scripts/C01ZGroups.java)

## Reading group and endpoint lists over Touchlink

Get Group Identifiers on cluster `0x1000` returned each occupied group once. Adding endpoint 242 to a group that already contained endpoint 1 left a three-group reply at three records. Starting at index 1 returned the second and third groups. Starting at index 3 or 4 returned the total of three, a start field of zero and zero records. The endpoint list used the same convention. Index 1 returned only endpoint 242. [Group and endpoint replay](../scripts/C01ZTouchlinkScan.java)

The image also contains routines to request each list and send the light's endpoint information. They produced the expected frames when called directly in the emulator. Their normal application callers remain unidentified. On the receive side, all three information messages reached the callback installed at startup. Its only instruction returned to the dispatcher. [Message and callback replay](../scripts/C01ZTouchlinkScan.java)

## Add Group If Identifying

Factory 101 checks endpoint 1's IdentifyTime when it receives this command. The same group ID was ignored while the timer was zero and added after a one-second Identify. Running the expiry callback closed the window for another ID. A 30-second Identify opened it again, and an explicit zero-second Identify closed it immediately. After the queued writes and a restart, the two groups added during active windows were still present. [Groups replay](../scripts/C01ZGroups.java)

A unicast membership query returned the matching IDs in the order requested, even when they had been added in the opposite order. A group-addressed query sent to a group the endpoint belonged to produced no membership response. [Query replay](../scripts/C01ZGroups.java)

## The deferred callback queue

The listing contains **138 direct calls to the queue function at `0x1618`**. They come from 106 indexed entries and select **73 distinct callbacks**. Three sites post the group save. The catalog lists the call instruction, the literal load, the flash address containing the pointer, and its destination. The destinations come from static analysis. Only selected paths have been executed in the emulator. [Callback catalog](deferred-callbacks.tsv)

One destination, `0x48D10`, is absent from the original function index. Its first instruction returns immediately. A separate replay executed it and checked the callback held in register `r8` at the one posting site that did not load the address directly into `r0`. [Callback replay](../scripts/C01ZDeferred.java)

With the TC32 Ghidra installation from the build guide, run the two replays. The catalog can also be regenerated from the verified assembly listing.

```sh
python3 analysis/scripts/replay_factory.py groups
python3 analysis/scripts/replay_factory.py deferred
python3 analysis/scripts/deferred_callbacks.py
```
