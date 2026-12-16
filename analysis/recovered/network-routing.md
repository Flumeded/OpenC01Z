# Factory 101 routing table

The C01Z starts with room for **48 routes**. Each entry occupies eight bytes. A route marked active can stay in the table after its age reaches 255. The periodic routine saturates that counter. Allocation uses the counter when it needs to replace a route. These tests describe the factory router's local decisions. Identifying the cause of a missed kitchen command would also require observations from the network during the failure.

## When a next hop stops acknowledging packets

A router running factory 101 can recover a route through a different neighbor. The trigger we reproduced was a run of failed **outgoing** unicast transmissions. Switching off a lamp does not itself deliver that event to every router.

| Input to the factory router | Result in the emulator |
|---|---|
| One MAC beacon-loss indication | The handler released the message. All four protocol queues and the deferred queue ended empty. |
| Three consecutive MAC data confirmations with status `NO_ACK` for an ordinary active route | The route stayed active. A successful confirmation cleared the accumulated failures. |
| A fourth consecutive `NO_ACK` | The route became inactive. The router prepared network status reason `0x02` for the frame originator. |
| A new data request for the destination, with route discovery enabled | The router held a copy of the new payload and built a route request for broadcast address `0xFFFC`. With discovery disabled it returned route error `0xD1` to the sender. |
| A matching route reply delivered by a different neighbor | The router installed that neighbor as the next hop, marked the route active and passed the held payload back to the send routine. Its destination and both payload bytes matched the original request. |
| No route reply | After the initial request, the router prepared four retries 254 ms apart with the same request ID. At ten seconds it marked the route failed, released the discovery entry and reported discovery failure `0xD0` for the held packet. |

The factory compares the **previous** failure count with its initial threshold of 3. That is why it takes four failed MAC confirmations in this case. Each confirmation reports the outcome of a MAC transmission. The count does not correspond directly to four user commands. For a many-to-one route, the same replay produced network status `0x0C`. For a source-routed frame it produced `0x0B` and left the ordinary route active.

The replay uses the original code, a synthetic route table and an emulated clock. It supplies MAC results and a decoded route reply. The first reply test follows the held packet to selection of the replacement next hop. The retry-after-timeout test below also checks the queued MAC frames and passes synthetic MAC completions back to APS. These timings describe the factory router with its event loop serviced on time. Diagnosing a missed command in the kitchen requires knowing which sender and next hop actually lost contact. [Replay](../scripts/C01ZLinkLoss.java)

### Can the next send recover after discovery times out?

Yes. At ten seconds, the factory stack posted a separate discovery-failure confirmation for each of three waiting packets. A fourth packet for the same destination immediately started a new broadcast search with the next request ID and a fresh ten-second timeout. The emulated clock stayed at the same value between failure and the new search.

A matching reply from a different relay released the fourth packet. The fifth packet used the learned route immediately. Both MAC frames named the new relay as destination. Supplying a successful radio completion for each returned success to APS with the correct packet handle. The replay modeled an empty transmit queue for this last step. This establishes recovery for an outgoing packet with route discovery enabled. Radio delivery of an incoming coordinator command is a separate measurement. [Factory recovery replay](../scripts/C01ZLinkLoss.java)

### When the destination itself is a silent neighbor

Factory 101 continued sending directly to a neighboring coordinator (short address `0x0000`) or router after **12 consecutive unacknowledged unicasts**. Direct forwarding used the outgoing cost last advertised by the neighbor. With the factory threshold of 5, costs 1 through 4 qualified. The measured LQI started at 128, halved on each failure from the fourth onward and reached zero on the eleventh. At that point the strip omitted the peer from its Link Status report but still sent the twelfth unicast directly to it. Each synthetic radio completion returned a no-ACK result to the local sender. [Executable replay](../scripts/C01ZRouteStatus.java)

A second route entry for the same destination pointed through a different relay. The direct hop took precedence. The fourth failure inactivated that second route even though none of those four frames had used its relay. What happened next depended on whether that route was still usable when the neighbor aged out.

| Before five silent Link Status periods elapsed | Next outgoing unicast after expiry |
|---|---|
| Three direct transmissions failed; the alternate route was still active | Selected the alternate relay. |
| Twelve failed; the alternate route was inactive | Started broadcast route discovery for the destination. |
| Twelve failed; no route to that destination was stored | Started broadcast route discovery for the destination. |

The replay inspected the actual destination in each MAC transmit-ring entry. It then advanced the stock timer from neighbor age zero through five 15-second periods with no new report. Direct eligibility ended just after 75 seconds on that clock. The time since a real outage depends on the neighbor’s starting age and later traffic. These are outgoing decisions made by a factory C01Z. Incoming kitchen commands also depend on the coordinator’s and other routers’ forwarding decisions.

### Receiving a route failure from another router

A status report naming a remote router did not by itself make the receiving C01Z start discovery. With an active route to a non-neighbor, the next unicast still used the stored hop. The replay delivered decoded reports to the stock receive handler at `0x4F4AC` and followed the local callback to completion. [Receive and forwarding cases](../scripts/C01ZRouteStatus.java)

| Report | What the factory receiver did |
|---|---|
| Reason 1 or 2 (link failure) | Inactivated an active route for the affected address when it was the receiver’s own address or its end-device child. A remote router or unknown remote address kept its route. Another route through the same relay stayed active in all cases. |
| Reason 0 (legacy no route), 9 (parent link failure), 11 (source-route failure) or 12 (many-to-one failure) | Delivered the local status, freed the buffer and queued no rejoin or route discovery. The active routes under test kept their state. |
| A many-to-one failure in transit | With remaining radius and a stored route, forwarded the four-byte status via its relay. Without a stored route, skipped the incoming and previously excluded relays and used a third router if available. With no eligible router or no remaining radius, released the report. |

Run `python3 analysis/scripts/replay_factory.py route-status` to reproduce the direct transmissions, timer expiry and status handling.

### When APS knows only the peer’s IEEE address

Factory 101 queued an OnOff attribute report addressed to a peer’s 64-bit IEEE address. With no short address on file, it held the report and broadcast one Zigbee Device Object (ZDO) network-address request to the routers and coordinator at `0xFFFC`. The replay exercised three outcomes.

| Peer response | What happened to the report |
|---|---|
| Success with a short address | Factory 101 sent the held report to that address with its original payload, handle and APS counter. A simulated peer ACK completed it. A second report to the same IEEE address went directly to the cached short address. |
| No response | The report stayed pending through eight one-second maintenance ticks. On the ninth, APS returned `0xA9` (no short address). All three delivery retries were still available on the eighth tick. |
| ZDO error `0x81` | ZDO released its response callback immediately. The address map stayed empty, and APS returned the same `0xA9` on the ninth tick. |

The address map also followed a peer to a new short address without allocating a second permanent entry. When a temporary entry already held the new address, the update merged the two and kept the peer’s original slot. The replay used an emulated clock and peer. The kitchen incident would need a trace showing that an outgoing message entered this lookup. [Factory APS replay](../scripts/C01ZApsDelivery.java)

**A late reply can help the next report.** A reply immediately after the eighth maintenance tick still released the original report. By the tenth tick the application had already received the failure. The reply then populated the address map, and the next report reached the network layer directly. The expired report stayed dropped. Replacing the original ZDO response callback before the late reply gave the same result. Factory 101 updates the map before looking up the callback. [Timing and callback replay](../scripts/C01ZApsDelivery.java)

**Which devices answer the lookup?** When the factory controller received an address query for itself or an end-device child, it scheduled its response for 200 ms later. This held for both directions of lookup (IEEE to short and short to IEEE). It stayed silent on broadcasts asking about an unknown device or a neighboring router. A unicast query for an unknown device received status `0x81`. The replay checked the original sequence, returned addresses and destination at the APS send boundary. [Address query replay](../scripts/C01ZAnnouncements.java)

### Which delivery failures does APS retry?

Factory 101 keeps an outstanding unfragmented unicast until the network layer returns a result. If the caller requests an APS acknowledgement, there is a second wait for the receiving device. In the replay the firmware retained one copy of the outgoing ZCL report. Retransmissions kept its payload, handle, ZCL sequence and APS counter. [Factory APS replay](../scripts/C01ZApsDelivery.java)

| Outcome | Observed sender behavior |
|---|---|
| APS acknowledgement requested; local no-ACK (`0xE9`) or route error (`0xD1`) | Immediately resubmitted on each of the first three failures. A fourth failure reached the application with its original status. |
| APS acknowledgement requested; local delivery succeeded but no peer acknowledgement arrived | Resubmitted on the third one-second maintenance tick after confirmation. Four attempts with no peer response ended with APS no-ACK (`0xA7`). A matching acknowledgement on the second attempt completed successfully. |
| Route discovery failed (`0xD0`) or the MAC transaction expired (`0xF0`) | Completed on the first such confirmation, even with the APS retry budget still available. |
| No APS acknowledgement requested | Network success completed the transaction. A local no-ACK was reported immediately. Any later application-level repeat is a separate send. |

With no route and no reply to discovery, the network layer held a real APS submission for ten seconds. The APS retry budget stayed at three throughout that wait, and the network's final discovery failure passed through to the application. In a separate ACK-timeout replay, submitting on a maintenance boundary gave attempts at 0, 3, 6 and 9 seconds and final failure at 12 seconds. Submitting 900 ms into the first interval shortened the first wait to 2.1 seconds. These timings use a synthetic clock and promptly serviced stock timers. Both fresh and restored factory startup enabled the network route-discovery option. [Startup replay](../scripts/C01ZRejoin.java) · [Which acknowledgement the light requests for its own report](light-levels.md#can-the-strip-turn-off-without-its-state-report-reaching-the-coordinator)

Run `python3 analysis/scripts/replay_factory.py aps-delivery` to reproduce the endpoint reports, network results and peer acknowledgement cases.

## How the destination answers a route request

A factory C01Z that received a discovery request for its own short address replied through the neighbor that delivered the request. A second neighbor offering an equally costly path for the same originator and request ID received no reply. A third neighbor offered a cheaper path; the C01Z updated the reverse hop and sent a new reply there. A new request ID started a separate discovery and received a reply even at the higher cost. [Factory route-request replay](../scripts/C01ZLinkLoss.java)

| Incoming request | Accumulated cost including the last hop | Factory action |
| --- | ---: | --- |
| First copy | 5 | Recorded the first neighbor and replied |
| Same ID, second neighbor | 5 | Kept the first neighbor and released the duplicate |
| Same ID, third neighbor | 3 | Replaced the reverse hop and replied to the third neighbor |
| New ID, fourth neighbor | 5 | Created a separate record and replied to the fourth neighbor |

The outgoing eight-byte Route Reply preserved the request ID, originator and responder addresses. Its cost field was **1** in all three replies. The accumulated cost used to compare incoming paths was stored separately.

With no saved neighbor measurement and bidirectional-cost checking disabled, the receive handler assigned cost **7** at LQI 0–45, **5** at 46–69, **3** at 70–94, **2** at 95–118, and **1** at 119–255. The replay checked both ends of each range. Factory 101 accepted a maximum link cost of 7. With bidirectional checking enabled and no neighbor record, an ordinary request arriving at LQI 140 received cost 7. These measurements describe the router's processing of an already received request; a radio still has to deliver the frame.

## What expires when a neighbor goes quiet

In the factory replay, the strip learned a route through a neighboring router. After five missed Link Status periods the strip stopped advertising that neighbor. **Its next outgoing unicast still went to the same neighbor**, even with route discovery enabled on the data request. The send routine received the original destination, the old next hop and the original payload. This is a local transmit decision. Establishing which hop a coordinator used for an incoming kitchen command would require a radio trace. [Factory replay](../scripts/C01ZLinkLoss.java)

| Event | What factory 101 did |
|---|---|
| A known router sent a Link Status report naming the strip | Reset the neighbor’s age, replaced its stored LQI with the current measurement and recorded the cost the router reported for the strip. A partial list omitting the strip preserved that cost. A complete single-frame list omitting it cleared the cost. |
| No further reports arrived | With the fresh-network settings and an initial age of zero, the neighbor retained its costs through the fourth period (60 seconds). At the fifth deadline, just after 75 seconds on the supplied clock, the strip cleared the measurements. The address still resolved and the learned route remained active. |
| The router reported again after expiry | One report naming the strip restored both directional costs. The neighbor appeared in the strip’s next list of advertised costs. |

Fresh factory startup selected a 15-second Link Status period, symmetric link costs and an age limit of five periods. In a separate startup with a synthetic saved network, the strip retained the supplied period of 23 seconds and the disabled symmetric-cost setting but replaced the saved age limit of nine with five. The one-second maintenance task adds a 5–132 ms delay when the period counter reaches zero. The clock in this replay started at the beginning of a full period. [Startup replay](../scripts/C01ZRejoin.java)

For an ordinary Route Request from a known neighbor, the strip averages the incoming LQI with the saved value, rounding down. With symmetric costs enabled it takes the higher of the resulting local cost and the neighbor’s reported cost. In the replay, local cost 2 and reported cost 5 gave 5. Local cost 2 and reported cost 1 gave 2. A missing reported cost gave 7 even with a smoothed LQI of 132.

## Rejoining the saved network

Factory 101 kept its joined flag and saved network throughout all seven route-repair cases above. Starting an explicit rejoin at `0x372D4` cleared the joined flag and queued a scan for the saved extended PAN ID. The application still reported status 5. The strip held its previous PWM duty of 39.4%. [Route repair replay](../scripts/C01ZLinkLoss.java) · [Light output replay](../scripts/C01ZPairingLight.java)

| Beacons supplied during the channel-15 scan | Factory decision |
|---|---|
| A different extended PAN, plus one eligible router on the saved network | Ignored the foreign beacon and addressed a NWK Rejoin Request to the eligible router, even with permit joining closed. |
| The same beacons plus the former parent | Chose the former parent at depth 5 with quality byte 15 over the alternative at depth 1 with quality byte 48. |
| No beacons | Returned `0xC3` locally and retained the network configuration. No coordinator response was involved. |

These replays stop at the outgoing rejoin request or the local failure confirmation. They establish parent selection. They do not measure radio delivery or elapsed time until the strip can receive a light command again.

### How the application handles pairing results

The replay supplied each of the 18 defined results to the stock commissioning dispatcher. For **parent lost** and **rejoin failed**, the registered light-application callback returned immediately. The stack can still act after the callback returns. [Commissioning replay](../scripts/C01ZFindingBinding.java)

| Result delivered to the application | Observed action |
|---|---|
| Success during network steering | Arms application timer slot 2 for 1 ms. |
| No network found, or Trust Center key exchange failed | Reinitializes commissioning with the existing endpoint, settings and callback table, then arms the same timer. |
| Successful Touchlink | Requests channel-dependent radio power, sets application status 11 and persists the network-inhibit flag. |
| Touchlink scan got no response | Clears the application byte at `0x847F12` and returns through an empty hook. |
| Network formation complete | Requests channel 11. |

A separate routine at `0x4836C` can request a rejoin on exactly one channel. With saved channels 11, 15 and 26, the MAC received an active-scan request for just that channel each time. The replay entered the routine directly. What invokes it in normal operation remains open, including whether switching off a nearby router ever reaches it. [Saved-channel replay](../scripts/C01ZRejoin.java)

### How the stack selects network key material

The factory stack checks for a configured key in the active slot. A populated alternate slot alone left that check false. Sequence lookup checks both slots, starting with the active one. Equal sequence numbers select the active slot, and an unknown sequence returns no match. The replay used synthetic slot contents throughout. [Slot selection replay](../scripts/C01ZFrameCounter.java)

Startup configured slot zero. Selecting the initial active slot preserved the live outgoing frame counter in both positions. A later change of network-key sequence used a separate routine and reset the live counter on rollover from 255 to 0. [Startup and sequence rollover](../scripts/C01ZFrameCounter.java)

A pending trust-center link-key transaction retained a single 36-byte buffer from the factory event pool. With a 50 ms fixture timeout, the buffer was still allocated one clock tick before expiry and was released when the timer fired. Explicit cancellation released it immediately and cleared the timer. The original indication remained in its separate deferred queue. [Buffer lifetime replay](../scripts/C01ZEventBuffers.java)

The deferred rejoin handler at `0x4DDC4` retries once per event-queue pass while the stack is busy. Two passes at the same simulated clock value each left one callback pending. On the first idle pass it started an active scan on the saved channel and stopped reposting. The replay also traced one caller. When a requested network-key sequence matched neither stored slot, the selector queued this handler if bit 4 of its network flags was clear. With that bit set, it queued nothing. Whether loss of a nearby router invokes the same handler remains open. [Rejoin replay](../scripts/C01ZRejoin.java)

### How many saved peer records survive a restart?

Three successful saves for distinct synthetic peers raised the live link-key record count to three. An address-list request reported that total but returned only the third address. Individual lookups found only that peer. The factory NV writer forces replacement for this record type. A fresh emulator using the same flash recounted one, and deleting that peer left zero after the next restart. These counts describe the link-key record store. Neighbor and routing tables are tracked separately. [Persistence replay](../scripts/C01ZFrameCounter.java)

### Outgoing frame counter after a power cycle

Factory 101 keeps a separate journal for its outgoing Zigbee frame counter. On a simulated restart with a previously commissioned network, the application restored a checkpoint of 9,216, advanced it to 10,240, and saved that value before it requested router startup. A newer journal entry took precedence over the count in the general security-state record. At initialization with an empty journal the count started at zero. [Restart replay](../scripts/C01ZFrameCounter.java)

During normal operation, the event pump checked the counter at multiples of 1,024. With the device joined and commissioning idle, the check advanced 10,240 to 10,241 and saved it once. The same check left an off-boundary count unchanged. Filling a synthetic journal bank and running the original rollover writer preserved the latest count across another restart. [Checkpoint and bank rollover replay](../scripts/C01ZFrameCounter.java)

### What factory startup actually enables

With a saved network record, factory 101 first asks the MAC to **start the router on the stored PAN**. In the replay the local joined bit was clear before the MAC replied. A successful MAC start set it without any beacon or reply from the coordinator. A simulated MAC start failure (`0xE1`) left the bit clear and kept the saved network. The application received startup status 1 and the stack retained the original error at `0x8478F0`. On success the application received status 0. A local joined bit alone therefore cannot establish that commands can reach the strip.

On the factory-new branch, the stack copies the local PAN ID and short address into its network state. With commissioning mode bit 3 enabled, the startup helper also tunes to the configured channel and enables reception. With that bit clear, the replay retained channel 20 and left the radio off. The test started both branches with the radio off and channel 16 configured. [Radio replay](../scripts/C01ZRadioRetune.java)

Both startup branches clear all four settings for the device-object rejoin timer. The test set each to a distinct nonzero value using the factory setters, booted the stack with either an empty flash record or a synthetic saved network, and checked the values before and after the initializer at `0x36818`. All four were still zero when the application finished network setup. The instruction listing contains no direct branch to those four setters, and the stock application binary contains no 32-bit pointer to them in either address form.

| Retry setting | Factory setter | At end of startup | Positive-control setting |
|---|---|---:|---:|
| Interval | `0x36C30` | 0 | 2 s |
| Attempts per burst | `0x36C60` | 0 | 2 |
| Initial backoff | `0x36C78` | 0 | 3 s |
| Maximum backoff | `0x36C90` | 0 | 5 s |

An empty scan with the startup defaults left the retry timer unarmed. In a separate run using the positive-control settings, retries occurred at seconds 2, 4, 9, 11, 16, 18, 25 and 27. The first retried channel 15. The others scanned channels 11–26. The router's [route discovery after missed acknowledgements](#when-a-next-hop-stops-acknowledging-packets) has its own retry mechanism.

Run `python3 analysis/scripts/replay_factory.py rejoin` to repeat the experiments. The replay supplies the single-white profile, peripheral completion and local MAC status. The stock code reads the network record, issues the router-start request and dispatches the result. [Rejoin replay](../scripts/C01ZRejoin.java) · [Protocol identifiers](primitive-handlers.tsv)

The explicit route-discovery API queues a copy of the caller’s five-byte request. For a remote destination, the stock router built a route request addressed to `0xFFFC` with the requested radius. A request for the controller’s own address returned success locally. Disabled discovery and a reserved broadcast destination returned status `0xC2` with reasons 4 and 12 respectively. The deferred completion handler released the request buffer in all four cases. [Explicit discovery replay](../scripts/C01ZRouteStatus.java)

## Which neighbors survive a restart?

The replay saved a parent and an end-device child, added an ordinary router in RAM, then started a fresh emulator with only the previous flash contents. Factory 101 restored the parent and child, including their addresses, relationships and depths. The ordinary router was absent.

| After restart | Observed behavior |
|---|---|
| Parent address | The stack could look up the saved parent immediately. Its LQI and outgoing cost both started at zero. The outgoing Link Status list was empty until a fresh report arrived from the parent. |
| Parent changes | Saving a new parent removed the earlier parent record. Saving with no current parent removed the saved parent and preserved the child. |
| Child changes address | The same IEEE address at a new short address replaced the old mapping. Reusing a short address for another IEEE address also replaced the old record. Saving the same pair again preserved the original depth. |
| Child leaves | Deleting by IEEE address and matching relationship removed the child across restarts. A request using a different relationship left it intact. |

A join result can also cause the stack to reload these records while the controller remains powered. In the two tested join states, a pending result reached its deadline at **five seconds**. Factory 101 rebuilt the address map and neighbor table, reported status `0xF3` and returned to idle. The unsaved router vanished from both tables. Processing a successful MAC reset confirmation also reloaded saved neighbors, but the unsaved router’s address mapping remained. Five seconds measures this specific pending join result. The delay after a mains-powered router goes silent depends on the route and neighbor handling described above. [Neighbor restoration replay](../scripts/C01ZNeighborRestore.java)

Factory routine `0x54374` removes both confirmed and provisional end-device children from the live neighbor and address tables. In the emulator, the parent, a router child and an unrelated end device all survived. The network flash remained byte-for-byte identical, and the saved child returned on cold boot. The replay called the routine directly. Its trigger in normal operation is still unknown. [Neighbor table replay](../scripts/C01ZNeighborRestore.java)

### When a child polls the controller

After a cold boot the factory router can forward directly to its saved end-device child while the outgoing link cost is still zero. Its saved parent becomes eligible once the cost is positive and below the configured limit. A cost exactly at the limit still excludes the parent.

A short-address poll from the child reloaded its remaining timeout from 3 to 10 with exponent 0, and from 3 to 240 with exponent 2. Both polls set the activity byte at neighbor offset `0x21`. Clearing the joined flag, setting bit 1 at `0x847E7A`, or supplying an extended-address poll left the timeout at 3. All four paths released the poll buffer. The optional poll callback runs before those checks. The replay followed the factory-installed callback to `0x4C750` even with the joined flag clear. [Poll replay](../scripts/C01ZNeighborRestore.java)

When an APS key transport was pending, the registered poll hook matched a restored child by short address, advanced its cursor past that neighbor and submitted the command for that child. The hook stayed registered after the match. A poll with no matching neighbor in the rest of the list cleared the cursor and unregistered the hook. The replay stopped at APS submission. [Child poll replay](../scripts/C01ZNeighborRestore.java)

A registered end-device child can negotiate how long the router keeps its neighbor entry. Factory 101 accepted all 15 timeout codes with configuration zero. Code 0 selected ten seconds. Codes 1 through 14 doubled from two minutes through 16,384 minutes. An ordinary poll renewed a negotiated two-minute interval. After a cold boot with the neighbor saved and the default set to ten seconds, the restored child used ten seconds again. [Timeout replay](../scripts/C01ZNeighborRestore.java)

When a joined router received a short-address poll from a child missing from its neighbor table, it prepared a directed Leave command with the rejoin flag set. It tracked one missing address at a time. A different missing child left that slot unchanged. The next poll from the original child cleared the slot, and a later poll could trigger the response again. A known child polling in between renewed its own ten-second interval normally. The replay captured the router’s output locally. Whether a physical child receives the command and completes rejoin remains untested. [Missing-child replay](../scripts/C01ZNeighborRestore.java)

### Which neighbors can the child timers remove?

Factory 101 gives a provisional child **five seconds** to become a confirmed child. One clock tick before the deadline the replay found the child in both cases. At expiry the callback removed the provisional row. A child promoted before the same deadline kept its row. The saved parent remained available in both runs. [Neighbor replay](../scripts/C01ZNeighborRestore.java)

Confirmed end-device children have a separate countdown. In the replay a successful local MAC confirmation with internal handle `0xCE` enabled the one-second sweep. A restored child with a ten-second timeout and no subsequent poll disappeared on the tenth tick and stayed absent after a cold boot. The sweep disabled itself on the eleventh tick. The parent retained its countdown and address throughout, even with its remaining count set to one. [Child aging replay](../scripts/C01ZNeighborRestore.java)

### When the stack polls its parent

With idle reception disabled, the stack can poll its parent for buffered data. In the 500 ms case the timer produced an NLME Sync request, then a MAC Data Request addressed to the saved parent. With the factory default of idle reception enabled, the same request to enable periodic polling left the timer unarmed.

| Local radio result for a normal parent poll | What reached the application |
|---|---|
| ACK, Frame Pending clear | Poll confirmation `0xEB` (no data). |
| ACK, Frame Pending set | Immediate poll confirmation `0x20`. The MAC kept a receive window open for 176.128 ms, then queued the transmit continuation. |
| No ACK | Poll confirmation `0xE9` and a local network status event with reason 9 and the parent’s short address. |

The replay supplied the radio result to the stock transmit ring and followed the original packet through both confirmation queues. Only the no-ACK case produced reason 9. For all three statuses the registered lighting application callback at `0x231B0` returned on its first instruction. The network layer had already queued the link-failure event before that callback ran. [Parent polling replay](../scripts/C01ZParentPoll.java)

The timer uses milliseconds. The replay verified a 30-second preset, a 90-second request counted as two 45-second ticks, and a 125-second request that polled at 120 seconds. Setting the interval to zero cancelled the timer. These measurements cover the parent polling path in the stock stack. [Parent polling replay](../scripts/C01ZParentPoll.java)

## What peers learn after a restart

On an ordinary restart with a saved network, a local MAC start success arms a **Parent_annce** countdown. A simulated start failure left it at zero. Neither startup case sent a device announcement before the commissioning callback returned. A successful first join or a successful explicit rejoin takes a different path through `0x36D78` and sends **Device_annce** immediately. The distinction matters when diagnosing stale routes.

| Message | What the factory controller sent | What a receiving factory controller did in the replay |
|---|---|---|
| Device announcement, `0x0013` | A 12-byte ZDO payload to `0xFFFD` carrying the transaction number, the controller’s short and extended addresses, and its capability byte. | Cleared the route to the announced address and a second route using that address as its next hop. An unrelated route stayed active. |
| Parent announcement, `0x001F` | After 10–19 one-second ticks, broadcast up to ten child addresses to `0xFFFC`. With no eligible end-device children, it sent nothing. A synthetic 21-child list produced batches of ten, ten and one, with a new delay between batches. | Compared the list with its own children after a delay of 1.00–2.55 seconds in 50 ms increments. One shared child produced a unicast `0x801F` reply listing that child. No overlap produced no reply. |

When a second emulated parent processed the resulting `0x801F` reply, it removed the named child from its active neighbor list and kept the other child. The test used the first parent’s actual reply bytes. [Response replay](../scripts/C01ZAnnouncements.java)

The 10–19 ticks describe an announcement timer. They do not measure reconnection time. The emulator supplied synthetic neighbor records and a clock and captured the frames at the transport boundary. [Announcement replay](../scripts/C01ZAnnouncements.java) · [Router startup replay](../scripts/C01ZRejoin.java)

The local status producer at `0x4D440` also feeds a RAM diagnostic counter before queuing the device-object indication. The observer installed by factory startup receives a copy of the 16-bit peer address and reason byte. Two indications for the same address and reason incremented one counter twice. Changing either field selected a different counter. With no observer registered the original packet still reached the deferred handler. This was tested at the local status entry for reasons `0x11` and `0x12`. [Status replay](../scripts/C01ZNetworkStatus.java)

### Which network diagnostics can a coordinator request?

Factory 101 answers the standard **Mgmt_Lqi** neighbor-table request. In a replay with three active neighbors and an unused slot between them, a request starting at index 0 returned two entries. Index 2 returned the third, and index 3 returned an empty page with a total of three. Each 22-byte entry included the neighbor’s addresses, relationship, depth and link quality. These values describe the controller’s local view at the time of the request.

An energy-scan request for channels 11 and 20 armed a 200 ms timer. On expiry the MAC received both channels and the requested scan duration. The saved count went from three to two. A request with count zero still queued the first scan and left the count at zero. [Scan replay](../scripts/C01ZAnnouncements.java)

The standard **Mgmt_Rtg** routing-table request (`0x0032`) has an empty handler slot. The endpoint-zero dispatcher released a valid request without sending a response. An empty result from a topology tool therefore cannot establish that the stock C01Z has no routes. The replay checked all 22 slots and the 15 distinct handler targets in the device-object request table. Run `python3 analysis/scripts/replay_factory.py announcements` to repeat it. [Request table](zdo-requests.tsv) · [Factory route storage](#selecting-a-next-hop)

### Does factory 101 record a short-address change?

Yes. The first observed short address becomes the baseline. Changing it from `0x2345` to `0x4567` produced event `0x16` once. Sampling the same address again added nothing. A record holds a four-byte timestamp in seconds followed by its one-byte code. The journal has 20 slots. With distinct timestamps, event 21 replaced the oldest.

The factory sender reported the journal on the Basic cluster, attribute `0xFFDF`, as a ZCL character string containing the raw five-byte records. It sent up to 12 records per batch in slot order. With persistence enabled, a failed completion left the batch in NV record `0x0B/0x02`. The next explicit flush reproduced it. A successful completion committed the removal and queued the next eight. The replay captured the encoded frame at the APS boundary and supplied the completion result locally. [Event journal replay](../scripts/C01ZEventJournal.java)

### Which Basic read turns on periodic reporting?

The factory endpoint recognized one Zigbee Basic **Read Attributes** request containing all six IDs: ZCL version (`0x0000`), application version (`0x0001`), manufacturer (`0x0004`), model (`0x0005`), power source (`0x0007`) and `0xFFFE`. Two different orderings worked. Sending the first five and then reading the sixth separately left the ready bit clear and the stopped timer idle.

On the complete request, the endpoint persisted the ready bit in NV record 11/1 and recorded the completion time in milliseconds since boot. It armed an idle status timer for 10 to under 15 seconds. Repeating the request one second later refreshed the timestamp and preserved the timer deadline. [Basic interview replay](../scripts/C01ZEventJournal.java)

Joining a different PAN preserved the ready bit when the interview timestamp was nonzero. Opening a new commissioning window cleared that timestamp. A subsequent change of PAN then cleared the ready bit in both RAM and flash. These are application reporting settings. A change of next hop within the same PAN is a separate routing event. [PAN change replay](../scripts/C01ZNetworkStatus.java)

### When does the controller upload the journal?

On a configured, ready device, the single-white application's normal reporting timer sends a Basic status report on endpoint 1. The captured frame held three one-byte values: application version 101, attribute `0xFFE2` set to `0x35`, and `0xFFE4` set to zero. The timer set its next deadline 150–180 seconds later (upper bound exclusive). A factory-new device and a saved-network device with the ready bit clear each skipped that report in the replay.

The controller waited up to three seconds for the status report to complete. With no response, all 20 pending journal entries remained available. A matching successful ZCL Default Response to the next status report triggered an upload on Basic attribute `0xFFDF`. When that first journal batch also timed out, the controller retained it. The next successful status exchange sent the same 12 entries again. Confirming those advanced to the remaining eight. Confirming the last eight drained the saved journal.

A missing journal report during a radio outage is therefore ambiguous: events may already be stored while the preceding status exchange remains unanswered. This replay used the factory scheduler and generated coordinator replies at the APS receive boundary. [Executable status and journal exchange](../scripts/C01ZEventJournal.java)

At startup the factory firmware marks the report with `0xFFE4 = 1` and waits one second for a reply. Ten consecutive timeouts exhausted its retry counter. After the first timeout the next report was due in 14 to under 24 seconds. After the ninth it was due in 6 to under 16 seconds. After the tenth the normal 150–180 second interval resumed, but the report still carried the startup marker.

A successful reply cleared the marker and scheduled the journal for 60 to under 120 seconds later. The replay saw the original event `0x16` in that upload and verified its removal from storage after acknowledgment. These timers govern status and journal uploads. They do not measure how long a light command or route change takes. [Startup retry replay](../scripts/C01ZEventJournal.java)

### What happens to pending reports on a new join?

Entering application status 5 cleared both outbound queues. In the single-white replay the priority queue held an Off report and the regular queue held a journal batch awaiting acknowledgment. The saved journal survived. The join handler built 16 fresh outbound entries. Their OnOff report carried **On**, consistent with the commissioning light callback restoring the profile default. This test exercised a new join. The saved-network route-repair test covers a different transition. [Join indication](endpoints.md#when-the-network-accepts-the-controller-mid-pulse) · [Queue replay](../scripts/C01ZEventJournal.java)

A later journal upload carried the original timestamp and event under a new transaction sequence. A late reply using the old sequence left the new upload pending. The matching reply committed it. A separate attempt to upload while factory-new returned status 4 to the journal callback and kept the event in NV.

The persisted journal can also **repeat an event across two successful uploads**. In the replay the controller sent event `0x16` at uptime 1 s. While that frame awaited acknowledgment, it recorded event `0x03` at 2 s. After the first acknowledgment the next frame contained both entries, including the original `0x16` with the same timestamp. Acknowledging the combined batch drained the journal. Two appearances in a coordinator log can therefore refer to one occurrence on the controller. [Overlapping event and upload replay](../scripts/C01ZEventJournal.java)

### Can coordinator traffic postpone a status report?

An addressed On followed by Off changed the endpoint’s OnOff attribute to 1 and then 0 during command processing. Both commands preserved the periodic status deadline. A subsequent Read Attributes request returned the new value, 0.

The factory code also has an optional path for coordinator traffic. Its enable byte at `0x847FE2` was zero after endpoint setup and a successful status exchange in the single-white replay. With this byte explicitly set to one, a Read Attributes request from address zero scheduled the next status report for 400 to under 500 seconds later. The same request from another short address left the deadline alone. A second coordinator read 110 seconds later moved the deadline again. At expiry the endpoint sent its normal Basic status report. Its coordinator acknowledgment also postponed the next report. The configured base period remained 150 seconds throughout. Whether a production configuration enables this option is unresolved. [Status timer and OnOff replay](../scripts/C01ZEventJournal.java)

### What clock does a journal entry use?

Before time synchronization, the first entry in the replay had timestamp 1, one second after boot. After a successful Zigbee Time-cluster read of **LocalTime** (attribute `0x0007`), new entries used the supplied count of seconds since 1 January 2000. For a supplied time of 1 March 2000 at 12:34:56, the next entry one second later recorded 12:34:57. The earlier entry still held 1. An unsupported-attribute response left the clock alone. A journal can therefore contain uptime and local wall-clock timestamps in the same batch. [Factory time and journal replay](../scripts/C01ZTimeSync.java)

Joined status 5 scheduled the first time read 5–7 seconds later. The request carried a three-second timeout. With the single-channel fixture's initialized interval, the next deadline fell between 60 minutes and 63 minutes 20 seconds. The same clock drives local light schedules. A factory-compiled daily action for 12:35:00, synchronized four seconds beforehand, armed a timer for 4.5 seconds later and reached the first light callback at `0xE114`. [Scheduler replay](../scripts/C01ZTimeSync.java)

The schedule comparator measured 48 hours from noon on February 28 to noon on March 1 in 2000 and 2024, and 24 hours in 2100. Reversing either date pair returned the invalid-interval value. The comparator also accepted an explicitly supplied February 29, 2100 as equal to March 1. That last case exercised the calendar helper directly. [Date comparison replay](../scripts/C01ZTimeSync.java)

### What can produce journal event 0x0D after a week?

The same startup initializer prepared a commissioning descriptor from the synthetic board record before arming the deadline. On the factory-new branch, BDB initialization retained the application’s descriptor pointer. [Full initializer replay](../scripts/C01ZStartupDeadline.java)

Two different saved records are involved. The commissioning loader returns `0x10` for an erased install-code record and leaves both outputs intact. With a synthetic provisioned record, the standalone loader derived the same 16 bytes as normal application initialization. A separate check reads the signed board record. With that record erased, it returned false and left the seven-day deadline armed. The underlying ECDSA routine accepted a known secp160r1 signature and rejected it when only the digest changed. [Commissioning replay](../scripts/C01ZStartupDeadline.java) · [Signature replay](../scripts/C01ZIntegerMath.java)

Startup arms a one-time check for 604,800,000 ms (seven days) on the application’s uptime clock. One millisecond before expiry, the check was still pending. Advancing and then turning back the Zigbee LocalTime clock left the deadline in place. At expiry, with an erased synthetic product record, the factory poll appended event `0x0D` and saved it in the persistent journal. Its timestamp reflected the corrected LocalTime. Polling at the two-week mark left the journal at one entry.

The emulated light was on immediately before and after the check. It accepted an addressed Off command afterwards, and a separate OnOff attribute read returned off. This establishes one source of the journal code and its effect in that replay. Whether the installed controller ever logged it during a delivery failure remains unknown. The replay starts at the timer setup after peripheral initialization and advances the stock clock against a simulated hardware counter. [Seven-day deadline replay](../scripts/C01ZStartupDeadline.java)

### What does the journal show when network configuration is lost?

With a previously joined controller, the normal factory-new transition recorded `0x13` (application status 8). The light callback then reopened commissioning and recorded `0x12` (status 9). With the alternate-loss flag armed, the same change in stack state produced status 10, kept the window closed and added neither code. A separate replay of status 6 recorded `0x11` once. Repeating the same status added no second row. These are application transitions. The journal alone cannot establish that a particular router missed a packet. [Join and loss replay](../scripts/C01ZPairingLight.java)

The status-8 handler invalidated the saved PAN ID and cleared group and scene state in RAM and NV. Status 10 additionally invalidated records across seven network namespaces. The journal in namespace 11 remained readable. On joining, the factory compares the saved and current **16-bit PAN ID**. With table restoration enabled and the same PAN ID, it reloaded groups, scenes and reporting settings, even after the short address changed. The stored identity still contained the old short address. A different PAN ID replaced that identity and cleared the group and scene tables. [Network status and persistence replay](../scripts/C01ZNetworkStatus.java)

## Selecting a next hop

The caller passes a pointer to a 16-bit destination to `0x57448`. The function finds the first entry for that destination and returns a pointer to the entry if it can be used. A missing destination or a next hop of `0xFFFE` returns null.

| State of the matching entry | Result |
| --- | --- |
| 0, active | Returns the entry |
| 1, discovery underway | Returns null |
| 2, discovery failed | Returns null |
| 3, inactive | Returns null |
| 4, validation underway | Marks the entry active and returns it |

For this lookup, promotion from state 4 is a local table update. The routine sends no packet. When two entries contain the same destination and the first is inactive, the lookup returns null even if the second is active. The replay constructed that duplicate explicitly. Whether normal operation creates duplicates is open.

## Aging and replacement

Offset 0 holds the destination, offset 2 the next hop, offset 4 the state, offset 5 the flags, and offset 7 the age counter. The SDK names byte 6 `residCost`. Each periodic pass increments the age of an active route unless its many-to-one flag is set or the counter already equals 255. The factory schedules this work once per second while the stack timer is active. An ordinary active route starting at age zero reaches 255 after 255 on-time passes and remains eligible for lookup. This counter does not set a reconnection deadline. [SDK entry definition](https://github.com/telink-semi/telink_zigbee_sdk/blob/7cf1d6dbac6497505d649bd03342efe81f1a8212/tl_zigbee_sdk/stack/zigbee/nwk/includes/nwk.h)

The allocator at `0x57334` scans in table order. A configured size of zero returns null. Otherwise it chooses a slot in the following order.

1. Take the first route marked discovery failed or inactive.
2. If all slots are occupied, look up each entry's **destination** in the neighbor table. Take the first slot whose neighbor exists and whose outgoing metric is nonzero and below the configured threshold. Factory 101 initializes the threshold to 5.
3. If none qualify, replace the entry with the largest age counter. The first one wins a tie.

The allocator clears the chosen entry, writes the new destination, and sets its state to discovery underway. Its next hop starts at `0xFFFE`. Deletion at `0x574C8` clears every route whose destination **or next hop** matches the supplied address. A single deletion can therefore remove several destinations.

The timer initializer at `0x36648` schedules a 1,000,000-microsecond interval. Its callback walks nine functions and calls the route-aging routine fifth. Returning zero tells the event pump to schedule the next pass one interval after the time it serviced this one. In the emulator an ordinary route stayed at age 17 one tick before the first deadline, reached 18 at one second and 19 at two seconds. The clock was supplied by the fixture. The replay ran the scheduler and all nine callbacks.

## From network discovery to a radio scan

On factory-new startup, network steering requests all 16 channels, scan duration exponent 3 and two discovery attempts. Queue 3 delivers the request to `0x51BB8`, which forwards its buffer to the MAC. The replay ran the factory scan and retry timers together with the steering callback installed by `0x30930`. It supplied an on-time clock, successful local transmit completions and no incoming beacons. [Commissioning startup](../scripts/C01ZCommissioning.java) · [Channel scan replay](../scripts/C01ZChannelScan.java)

| Requested channels | First scan restores the home channel | Second attempt starts | Beacon requests queued |
|---|---:|---:|---:|
| 11–26 (factory-new default) | 2,350.08 ms | 2,273 ms, rejected as busy (`0xFC`) | 16 across one sweep |
| 15 only (control) | 276.48 ms | 338 ms, accepted | 2 across two sweeps |

The MAC tunes channels in ascending order and queues a broadcast beacon request on each when its transmit buffer is available. At exponent 3 each dwell lasts 138.24 ms. The MAC timer spends one extra dwell on the last channel before restoring the original channel. The discovery scheduler counts mask bits for channels 11 through 25, omitting channel 26, then adds 200 ms. With the default mask the retry arrives **77.08 ms before the MAC is ready**. The firmware consumes that attempt, releases its buffer and finishes discovery with no candidate (`0xCA`). This timing applies to network discovery during commissioning. It does not establish why a joined kitchen strip missed a command.

The light startup routine copies a 36-byte application configuration. Its scan duration byte at offset 32 is 3. The commissioning initializer reads that byte into its network settings. With one channel selected, the discovery budget was 338 ms. Changing only the stored selector to 1 before commissioning reduced the budget to 246 ms. [Configuration and scan replay](../scripts/C01ZChannelScan.java)

The receiver also changes behavior during a scan. An addressed MAC data frame produced a data indication while idle. Delivering the same bytes at the same receive boundary during an active scan released the buffer without an indication. A foreign-network beacon could make the MAC report scan success while network selection still found no matching candidate. Adding a matching router beacon in the rejoin replay caused the network layer to retune and stage a rejoin request for that router. These tests exercise software receive and transmit queues with synthetic frames. [Replay the receive cases](../scripts/C01ZChannelScan.java)

The four protocol queues contain 37 entries. The emulator checked all 35 handler selections and both null entries. The factory stores a one-byte primitive ID followed by an unaligned four-byte pointer. The SDK stores its pointers in aligned eight-byte rows. The catalog matches by queue and primitive ID. Thirty factory selections have a named counterpart in the SDK dispatch tables. [Factory and SDK handlers](primitive-handlers.tsv) · [Emulator cases](../scripts/C01ZPrimitives.java)

### What does a management energy scan report?

The replay requested channels 11 and 20, supplied RSSI readings of −60 and −40 dBm, and let the factory MAC sample both channels. It returned to its original channel 15 before the management reply. The reply to the requester on cluster `0x8038` carried the original sequence, the requested channel mask and energy values 117 and 168 in that order. A separate MAC failure confirmation produced an empty sample list and preserved the error status. [Request, sampler and reply replay](../scripts/C01ZAnnouncements.java)

The reply also carries two 16-bit fields for total transmissions and failures. Across one direct send that missed its ACK and a subsequent successful send, the per-neighbor failure streak went from 0 to 1 to 0. The management fields stayed at their seeded values of 55 and 3. Separate radio replays also retained those values after a busy channel, transmit timeout, ACK timeout and matching ACK. An unchanged management failure count therefore cannot rule out a missed ACK on that link. [Direct-delivery replay](../scripts/C01ZRouteStatus.java) · [Radio timing replay](../scripts/C01ZRadioTiming.java)

### When a channel change survives restart

The stock channel-shift routine retunes the radio first and queues a save of the 192-byte network record. In a replay starting on channel 20, the radio had already tuned to 15 when the emulated controller restarted. Factory startup loaded channel 20 if the save was still queued, or 15 if it had run. With two shifts queued before either save, the first callback stored the latest channel. All 16 channels from 11 through 26 updated the tuning register. [Channel and restart replay](../scripts/C01ZChannelScan.java)

The management network-update handler uses a timer. A request to switch from channel 20 to 15 set the network update ID immediately. The radio remained on 20 one timer tick before the 46.08 ms deadline. Servicing the timer at the deadline retuned the radio, cleared the total and failed transmission counters, and queued the network save. These timings come from the emulated 16 MHz clock. [Channel update replay](../scripts/C01ZChannelScan.java)

### Can the orphan rejoin path report success without a parent?

Yes. In factory 101, network join method 1 starts a MAC orphan scan. When the MAC reports an accepted realignment, the network handler at `0x5328C` checks whether it can store the coordinator’s address. It then tries to insert the parent into the neighbor table. At `0x53354` it sets the join status to zero regardless of the insertion result. The emulator ran the original join request, scan timer and network confirmation handler. It signaled acceptance at the MAC routine normally called after realignment. [Orphan rejoin replay](../scripts/C01ZRadioRetune.java)

| Condition in the replay | Join confirmation | Parent lookup |
|---|---|---|
| Accepted, empty tables or one neighbor slot available | Success | Returned the coordinator’s short address |
| Accepted, all 26 neighbor slots held children, address map had space | **Success** | **No parent** (`0xFFFE`), all children retained |
| Accepted, coordinator absent from a full address map | `0xC4` | No parent |
| Two-channel scan with no realignment | `0xEA` | No parent |

With the factory response-wait setting of 32, each orphan scan timer interval lasted 491.52 ms. An accepted result on the first channel completed at the next timer callback. Without a result the two-channel scan returned to its home channel after three intervals (1,474.56 ms). Selecting the current channel again rewrote the tuning registers and reapplied the saved transceiver mode. A previous RX state explicitly restored RX at scan completion. A previous TX or off state left the mode reached during the scan in place. The full-table case is a synthetic boundary test. The kitchen incident has no corresponding capture of join method or table occupancy. [Replay](../scripts/C01ZRadioRetune.java)

### Does the active rejoin path have the same failure?

Yes. The configured retry timer and the local leave-with-rejoin handler both request method 2, an active scan. In the replay, a router on channel 15 advertised capacity, the controller selected it, and the router returned a valid rejoin response. The result depended on the controller’s own neighbor table. Each case started without a parent and kept 16 children, the limit in the factory defaults. The other rows held ordinary neighbors. [Active rejoin replay](../scripts/C01ZDiscoveryTable.java)

| Receiver before rejoin | Did the new parent get a neighbor entry? | Local result |
|---|---|---|
| 25 occupied slots | Yes, in the last slot | Joined |
| 26 occupied, one ordinary neighbor replaceable | Yes, by replacing that neighbor | Joined |
| 26 occupied, all ten ordinary neighbors protected by routing-table flag `0x02` | No. Parent lookup returned `0xFFFE`. | **Joined** |

At `0x531F0` the active rejoin handler continued after parent insertion returned zero. It saved the selected router’s short address, cleared discovery results and issued a successful network confirmation. With an established network context the device-object handler set the joined bit before handing success to commissioning. The test used simulated neighbor and route entries and a decoded radio response. It establishes a firmware failure condition. The kitchen controller’s table contents at the time of its delay are unknown.

For the orphan scan, the replay followed the result one layer further. With commissioning idle, the light application received the same success code and armed the same network-status poll (timer slot 2) whether parent insertion succeeded or failed. Two genuine failures followed a different path. An empty scan (`0xEA`) and a full address map (`0xC4`) both became `0x90` in the device-object result, then `0x0B` at the application callback. Neither armed the poll in this fixture. [Application callback replay](../scripts/C01ZRadioRetune.java)

### Which beacons survive a crowded scan?

The factory discovery table holds six entries. The stack identifies a sender by its extended PAN ID and the source address from its beacon. A repeated short or IEEE address within the same PAN updates the existing row, even if the new depth or LQI is worse. The same address in a different extended PAN can occupy another row.

When all six rows are occupied, the stack compares the new beacon’s advertised depth with each row in order. It replaces the **first** row with a strictly greater depth. If no such row exists, the six entries stay in place. In the replay a beacon with LQI 16 displaced one with LQI 101 by advertising a smaller depth. Another at LQI 244 and equal depth failed to enter. Parent selection works on the entries that survived this step. [Discovery replay](../scripts/C01ZDiscoveryTable.java)

### How soon does rejoin try the next candidate?

A saved-network scan heard two routers on the same extended PAN. The former parent advertised depth 5 and LQI 24. An alternate advertised depth 1 and LQI 145. The scan-completion handler marked the former parent eligible again and sent it the first rejoin request.

With the factory MAC settings, **655.36 ms elapsed from local transmit confirmation to queuing the next candidate** when the first parent sent no Zigbee rejoin response. The timer counted four intervals of 163.84 ms. The next callback sent the rejoin request to the alternate. A successful response from that router cancelled the wait timer, installed it as the new parent and returned the newly assigned short address in the join confirmation. With idle reception enabled, the light sent no intermediate polls. In a separate replay with idle reception disabled, it polled the first parent at each of the first three ticks.

In a second scan, the former parent and five shallower routers with no available capacity filled the table. A deeper router with available capacity and LQI 245 was heard and dropped. When the former parent stayed silent, the next selection reported `0xC3` (no suitable network).

The timing starts after discovery and the first transmission. Detecting that a router has gone silent and entering rejoin are earlier steps. These tests used local MAC completion events and an emulated clock. [Rejoin response replay](../scripts/C01ZDiscoveryTable.java)

An explicit refusal shortens this part of recovery. When the former parent returned status 1 before the first timer tick, factory 101 cancelled the wait and queued selection of the other router immediately. The next request went to that router using the existing scan results. An acceptance installed it as parent. In a second run it returned status 2, exhausting the two candidates. The stack reported `0xC3` and kept its old local short address. [Refusal replay](../scripts/C01ZDiscoveryTable.java)

### When the C01Z acts as the parent

A child requested its existing short address. The factory router admitted it and encoded a four-byte Rejoin Response containing command 7, the requested address and status 0. A successful local transmit confirmation queued a child-join indication with the child's IEEE address, short address and join method 2. A failed confirmation released the buffer and left that queue empty. Acceptance and notification occur at different points. The replay supplied the local transmission outcome in each case. [Router replay](../scripts/C01ZDiscoveryTable.java)

### How does a router answer a beacon request?

In the stock router path, a received MAC Beacon Request starts a three-attempt budget. Each attempt schedules the response after a delay in 1 ms steps from 1 to 128 ms. The outgoing 26-byte frame includes the source PAN and short address, extended PAN, depth, capacity flags and network update ID. A successful local transmission ended the sequence. Three successive local channel-access failures exhausted the budget. [Beacon response replay](../scripts/C01ZBeaconResponse.java)

### Can a MAC receive filter discard a light command?

Ordinary data frames bypass the three optional discovery filters in factory 101. In the emulator, all three filters returned zero whenever called. A data frame still reached queue 1 as a MAC data indication (`0x42`), with its payload intact. The factory MAC initializer left the filter table empty. [MAC startup replay](../scripts/C01ZRadioTiming.java) · [Receive replay](../scripts/C01ZBeaconResponse.java)

The setter at `0x45588` stores a table pointer at `0x847968`. With a test table installed, the two dispatchers selected the following slots. An empty table or slot produced the same delivery as a nonzero result. The callback addresses used in this replay were supplied by the fixture. [Receive replay](../scripts/C01ZBeaconResponse.java)

| Incoming frame | Slot and callback argument | Zero result | Nonzero result |
|---|---|---|---|
| Beacon request | 0, original MAC frame | Released the request | Scheduled a beacon response |
| Beacon | 1, original MAC frame | Released the beacon | Queued beacon indication `0x4C` |
| Association request | 2, prepared indication | Released the request | Queued association indication `0x47` |

### How does the stack choose a channel when forming a network?

For a multichannel formation request, the factory stack runs an energy scan followed by an active scan. On channels 11–25 it removes a channel when its energy value exceeds 60. A value of 60 stayed eligible and 61 was excluded. Channel 26 remained eligible even at 200. If no channel survives, the stack returns formation status `0xC4`.

The active scan chose the first eligible channel with no observed beacon. When all eligible channels were occupied, it preferred fewer observed entries, then lower measured energy. In a tie on both, the later channel won. When the configured PAN ID was already in use on the chosen channel, the tested MAC Start request used the next PAN ID. This formation procedure was exercised offline. The kitchen light normally joins an existing network. [Formation replay](../scripts/C01ZDiscoveryTable.java)

### Choosing a parent during first-time pairing

With two routers on channel 15 advertising the same network, the factory light counted both beacons at the MAC. Only routers advertising **permit joining** entered its discovery table. Two closed routers produced discovery status `0xCA` and no association transmission. REA shows that `0x5245C` considers entries in table order. A later eligible router replaces the current choice if **either** its link quality is higher **or** its advertised network depth is smaller. An exact tie kept the first entry. This explains why the selected router can have a weaker signal. [Factory association replay](../scripts/C01ZAssociation.java)

| Second open router compared with the first | Destination of the first association request |
|---|---|
| Stronger signal, same depth or deeper | Second router |
| Weaker signal, shallower | Second router |
| Weaker signal, deeper | First router |
| Same signal and depth | First router |

The replay followed the chosen address into the MAC transmit ring. A local no-ACK result caused the light to issue an association request to the remaining open router. When both attempts failed, the network layer reported join failure (`0xC4`). With just one open router, its first no-ACK exhausted the candidates.

After an acknowledged association request, the controller waited **200 ms**, then sent the parent a MAC data request to collect its response. With stock MAC defaults, that poll started a **176.128 ms** response timer. A synthetic success response supplied short address `0x6677`; the MAC installed the address, confirmed success and canceled the timer. With no response, the original request completed with MAC status `0xEB` at expiry. This internal poll uses a separate packet. An empty ACK, an ACK with data pending, and a missed ACK all released that packet and kept the association timer running. If no association response followed, all three completed with `0xEB` at the original deadline. [Executable cases](../scripts/C01ZAssociation.java)

On successful first association the callback at `0x31310` cleared the four free network-address and group-address range limits, then the network layer installed the chosen parent. A separate replay started with a saved parent already present. The handler released a successful association confirmation and preserved the parent, local address and range setting. This checks the MAC association path specifically. [First association](../scripts/C01ZAssociation.java) · [Existing parent](../scripts/C01ZNeighborRestore.java)

### Starting the MAC and announcing a changed channel

A MAC start request with an unassigned short address returned `0xEC`. With a short address installed, the same request set the PAN, channel, beacon order and superframe order. Invalid orders returned `0xE8` and preserved the previous settings. A start requesting coordinator realignment first queued a broadcast announcing the new PAN and channel. Only successful transmit confirmation applied the change locally. In the individual orphan-response path, the frame carried the child’s extended destination and assigned short address. Successful transmission generated a communication-status indication, while a missed ACK released the reply.

The replay also checked every MAC attribute descriptor from `0x40` through `0x5F` against seeded bytes and the returned length. The separate current-channel query, attribute zero, left the length output untouched. Reset restored the unassigned short address, cleared association permit and recalculated the 11,008-symbol receive wait. [MAC startup and attribute replay](../scripts/C01ZMacAttributes.java)

## Frames held for a polling child

Factory 101 has a six-entry MAC queue shared across destinations. A sender selects it with the indirect-delivery option. In the replay, the same request with that option clear went straight to the radio transmit ring. The comparison matters when diagnosing a slow light response because this queue holds outgoing frames for a polling child. It does not time incoming brightness commands for the dimmer.

| Original code exercised in the emulator | Result |
|---|---|
| Submit six indirect frames for different short and extended addresses, then a seventh | The first six stayed queued. The seventh returned transaction overflow (`0xF1`). Short addresses matched on two bytes and extended addresses on all eight. |
| Queue two frames at time zero without a child poll | The stock one-second callback counted down both records. The first expired on the eighth pass and the second on the ninth. Each returned transaction expired (`0xF0`). The default persistence field was 500 and the additional delay byte was zero in the fixture. |
| Poll a child with two pending frames | The oldest frame entered the transmit ring with its Frame Pending bit set. A local no-ACK result kept it for the next poll. After a successful retry, the second frame was delivered with that bit clear. |
| Queue an association response for a child | A matching extended-address poll delivered the assigned short address. A response left uncollected expired. Both paths reported the two extended addresses with delivery status 0 or expiry status `0xF0`. |
| Hold a transmit completion past the first frame’s deadline | The first record entered expired-in-flight state. On two successive passes the timer returned before aging the following record. Injecting a late success still produced expiry for the first frame. The following one resumed aging after its predecessor was removed. |

The test runs the stock queue, one-second scheduler and transmit-completion code with a synthetic hardware clock. It supplies polling requests and local radio results. It does not establish that this queue filled on a live controller. [Executable replay](../scripts/C01ZIndirectData.java)

### Received MAC command dispatch

The dispatcher at `0x468A0` reads the command byte and looks up a packed five-byte row starting at `0x5A2A4`. Each destination below was observed at the indirect branch at `0x46930`. State 5 accepted only the association response. With ordinary receive state, command 5 (PAN ID conflict) had no handler in this table and the dispatcher released the message.

| Command | Handler |
|---|---|
| 1 · Association request | `0x46750` |
| 2 · Association response | `0x467C4` |
| 3 · Disassociation notification | `0x459A4` |
| 4 · Data request (child poll) | `0x467BC` |
| 6 · Orphan notification | `0x46728` |
| 7 · Beacon request | `0x46870` |
| 8 · Coordinator realignment | `0x4667C` |

For an explicit request to leave its parent, the MAC checked the PAN and parent address before sending. A different PAN or a different parent produced an immediate invalid-parameter result in both address formats. A matching request waited for transmit completion. When the parent missed the ACK, the MAC returned the failure with its stored PAN and parent addresses intact. The replay stopped at the MAC confirmation. [Local departure replay](../scripts/C01ZMacAttributes.java)

Local disassociation completion takes a separate path. The transmit-result dispatcher sends handle `0xE2` to `0x45890`. Both success and no-ACK produced confirmation `0x4A` on queue 1, with the original buffer and the local delivery status at offset `0x0B`. [Local confirmation replay](../scripts/C01ZIndirectData.java)

## Radio transmit power

Factory 101 set transmit power code **0x3F** during single-white application and Zigbee stack startup in the emulator. The same code remained after the simulated MAC accepted or rejected a saved-network startup. The pinned Telink header labels this code **+10.46 dBm**. The register trace establishes the software setting. Output at the antenna was not measured. [SDK power codes](https://github.com/telink-semi/telink_zigbee_sdk/blob/7cf1d6dbac6497505d649bd03342efe81f1a8212/tl_zigbee_sdk/platform/chip_8258/lib/include/rf_drv.h) · [Startup replay](../scripts/C01ZRejoin.java)

The application also reads an optional flash record starting at `0xFB0C4`. Both original captures of the studied controller lacked the required marker. Each case below used a synthetic record and executed the stock instructions down to the radio registers.

| Input | Observed register behavior |
|---|---|
| Missing marker or unsupported record type | Preserved the previous power setting. |
| Valid type 2 or 4, minimum mode | Selected the lowest of all 16 comma-separated values. A negative value in the fifteenth slot determined the outcome. |
| Valid record, per-channel mode | Channels **11–16** selected the corresponding first six values. Channels **17–26** returned before reading the record and preserved the previous setting. |
| Internal override flag set | Applied index 30 (code `0xA9`) regardless of the configured request passed through this wrapper. |

The power setter (88 bytes), receive-buffer setup (40 bytes) and 60-byte power table match the pinned B85 radio driver archive after linking. The executable replay checks all 256 index inputs, including the code-zero fallback above index 59. Run `python3 analysis/scripts/check_factory_runtime.py` for the byte comparison and `python3 analysis/scripts/replay_factory.py radio-power` for the register traces. [Radio replay](../scripts/C01ZRadioPower.java)

The factory radio diagnostic can save and read back this configuration. The replay supplied a country, a mode and a synthetic 16-channel list. Mode 2 accepted the list with the BLE field set to zero. Mode 4 required both a Zigbee list and a nonzero BLE field. Mode 1 accepted the BLE field alone and reported `"1"` for the Zigbee field. Rejected updates left the previous record readable. [Radio configuration replay](../scripts/C01ZRadioPower.java)

After a fresh emulated startup with the saved flash block, the per-channel selector applied the channel 15 value again. For channel 20 it kept the previous register value. The readback had contained the full 16-entry list in both cases. The replay measured register codes. RF output power and range require measurements on hardware.

## Reproducing the findings

The linker reproduces 73 complete function sections (5,432 bytes) from 28 objects in the pinned router SDK. These cover next-hop selection, route discovery, link status, rejoining, address maps, MAC buffering, APS transmit allocation and six Green Power routines. Local RAM symbols are placed using their original SDK BSS sections. The byte count covers linked code sections, including any literal pools and padding. The map records the factory sites used to check addresses. A suffix such as `+4` on a data reference identifies a field offset in bytes. An ampersand marks a reference that stores a tagged function pointer. The allocator was identified and exercised separately. [Link map](network-link-map.tsv) · [Per-function evidence](behavior.tsv)

Run the first command with the TC32 toolchain and SDK installed. The second also needs Ghidra 12.2 with the supplied TC32 processor and `GHIDRA_INSTALL_DIR` set. [Build guide](../../BUILD.md)

```sh
python3 analysis/scripts/check_factory_network.py
python3 analysis/scripts/replay_routing_table.py
```

The replay executes the original factory instructions against synthetic RAM entries. It exercises all five route states, an unknown next hop, duplicate destinations, aging, deletion, allocation and reset. For full-table allocation, the fixture supplies neighbor lookup results so the threshold and tie cases are reproducible. No radio or clock is simulated. [Replay cases](../scripts/C01ZRoutingTable.java)

To regenerate the protocol table, run `python3 analysis/scripts/primitive_handlers.py` with the pinned SDK and pyelftools installed. Run `python3 analysis/scripts/replay_factory.py primitives` with the TC32 Ghidra setup to replay the queue selections, the scan handoff and two route-aging deadlines.

Run `python3 analysis/scripts/replay_factory.py link-loss` to repeat the MAC failure, discovery, alternate-hop and timeout cases. Run `python3 analysis/scripts/replay_factory.py indirect-data` for MAC command dispatch, buffered delivery and expiry.

## How long does the router remember a broadcast?

Factory 101 tracks up to 12 Zigbee network broadcasts. A record is keyed by the original sender’s 16-bit network address and 8-bit sequence number. In the replay, the first frame received for destination `0xFFFF` created a record. A second copy took the duplicate branch and was released before application delivery. The same thing happened when a different neighbor relayed that copy. The router remembered both relays in one record. Changing either part of the key let the frame past the duplicate check.

The factory initializer loads a 5,000 ms broadcast delivery window. New records start with six maintenance ticks, calculated as `floor(milliseconds / 1000) + 1`. With the stock timer dispatcher running once per second, the sixth tick freed the record and an identical key was accepted again. A record still holding a packet reference stayed active at zero until a later cleanup found the reference cleared. Filling all 12 slots left the existing records intact. These observations cover NWK broadcasts processed by the factory receive handler. [Machine-code replay](../scripts/C01ZBroadcastCache.java)

The lighting application can shorten that window. A group-addressed Off command and broadcasts to `0xFFFC` or `0xFFFF` each set it to 2,000 ms. Records created afterward expired on the third maintenance tick. Records created before the command kept their six ticks. A subsequent unicast Off left the shorter window in place. This measures how long the router remembers a broadcast for duplicate detection. Parent selection and the time it takes the strip to turn off are separate measurements. [Application-to-cache replay](../scripts/C01ZBroadcastCache.java)

## When does a broadcast get sent again?

The factory router gives its neighbors 500 ms to relay a broadcast. Hearing the same network frame from a neighbor counts as a passive acknowledgment. A replay started at the stock network send routine with a data frame addressed to `0xFFFC`, one coordinator and one router. It followed the initial send and each retry to the MAC data request.

| Relays recorded before the timer fired | MAC broadcast requests |
|---|---|
| Both neighbors | One at startup. The first timeout released the retained packet. |
| One of the two neighbors throughout | Three, at 0, 500 and 1,000 ms. The third timeout at 1,500 ms released the packet. |

Each retry carried the original network source and sequence. None requested an individual MAC acknowledgment. The timing assumes the main loop services the timers on time. The replay stopped at the MAC boundary, so the count measures transmit requests.

End devices were excluded from the relay check for destinations `0xFFFC`, `0xFFFD` and `0xFFFF`. An all-device broadcast (`0xFFFF`) also has a separate delivery path for sleeping children. With one always-listening child and one sleeping child, the child timer visited one every 19,230 µs. It skipped the first and submitted one indirect MAC request to the second child’s short address, preserving `0xFFFF` in the network header. [Factory replay](../scripts/C01ZBroadcastRetries.java)

## From the radio interrupt to the MAC queue

Factory 101 increments the byte at `0x847DA2` as soon as it services a radio RX interrupt. A local unicast, a broadcast, a frame for another PAN and an empty DMA record all incremented that counter. To distinguish them, the replay followed the interrupt through the address filter and packet-buffer allocator to the deferred MAC queue.

| Input in the stock instruction replay | Result |
|---|---|
| Local short address, or broadcast PAN and short address | Installed a fresh DMA buffer and queued callback `0x46EA4` with the completed packet. The packet retained the timestamp, RSSI of −70 dBm and 11 MAC bytes after excluding the two-byte FCS. |
| Different destination PAN | Address filter returned reason 5. The existing DMA buffer was cleared for reuse. |
| Local PAN, different destination short address | Address filter returned reason 6. Both address-filter cases left the DMA-envelope rejection counter unchanged. |
| Local short address, packet pool fully occupied | Address filter accepted the frame. The pool-exhaustion and DMA-replacement counters at `0x847D96` and `0x847D9A` each advanced. The frame never reached the MAC queue. |
| Empty DMA record | The early rejection counter at `0x847D54` advanced. |

These are observations from synthetic frames and controlled pool occupancy. The historical kitchen outage has no corresponding counter capture. [Receive replay](../scripts/C01ZRadioReceive.java) · [Interrupt ordering and empty-record case](../scripts/C01ZApplicationReset.java)

### Does reception resume when a buffer becomes available?

Yes, in the stock interrupt replay. All 36 packet buffers were occupied when a local data frame arrived. The frame was dropped. Releasing one buffer left the MAC queue empty. The next three frames, each with a new sequence number, reached the MAC data-indication queue. Returning each completed buffer made room for the next DMA transfer. The receive interrupt counter advanced four times and the replacement-failure counter advanced once. The test ran in one emulated session with no reinitialization. [Buffer recovery replay](../scripts/C01ZRadioReceive.java)

## How many times does the radio try a frame?

With the factory MAC defaults and a quiet channel, a unicast requesting an acknowledgment produced **four radio DMA sends**. All four used the same sequence number. After each simulated TX-complete interrupt the controller allowed 2 ms for the ACK. A matching ACK completed the send successfully. An ACK with a different sequence left the timer armed. Four missing ACKs produced MAC status `0xE9`. This is one hop. Higher layers have their own retry rules. [Radio timing replay](../scripts/C01ZRadioTiming.java) · [APS retry rules](#which-delivery-failures-does-aps-retry)

| What the stock transmitter observed | Result in the replay |
|---|---|
| Busy channel on every assessment | Four assessments, separated by backoff timers. Zero radio sends. Status `0xE1`. |
| Clear channel, no radio TX-complete interrupt | One DMA send. The 10 ms transmit timer expired, the radio returned to receive mode and reported `0x1D`. |
| Clear channel, TX complete, matching ACK | One DMA send. The ACK canceled the 2 ms timer and advanced the transmit ring. |

The factory configuration sets the clear-channel threshold to −60 dBm. The firmware averages signed RSSI samples using integer division. In the replay −60 dBm qualified as clear, while −59 dBm was busy. Sampling continued at 2,048 elapsed clock ticks (128 µs) and stopped when the count exceeded that value. The transmit and ACK timers also require the clock to pass their deadlines. The replay exercised both sides of the deadline across a 32-bit clock wrap.

The stock endpoint changes the clear-channel threshold after an outgoing transmission confirmation. Three consecutive channel-access failures (status `0xE1`) moved it from −60 to −50, −40 and −30 dBm. A fourth left it at −30. Three successes moved it back to −60. The same −55 dBm samples were classified as busy at the initial setting, clear after the first failure, and busy again after recovery. Statuses `0xA9` (no short address) and `0xE9` (no MAC acknowledgment) left the threshold at −30 in this replay. [Radio confirmation replay](../scripts/C01ZRadioTiming.java)

A successful read of the Basic ApplicationVersion attribute recorded the current uptime. A subsequent synthetic channel-access failure at endpoint 1 consumed that marker and armed the application status timer for one second later. Reading ModelIdentifier alone left the marker clear. [Basic read and confirmation replay](../scripts/C01ZBasicDefaults.java)

The radio's energy scan uses a separate scale. A mean of −106 dBm returned 0, −60 dBm returned 117 and −6 dBm returned 255. Ending the scan before its poll callback sampled the radio also returned 255. A maximum reading alone therefore cannot distinguish the no-sample case. [Factory sampler and timer tests](../scripts/C01ZRadioTiming.java)

## What survives neighbor removal

When a known child announced its departure with rejoin intent, the receiver notified the application and removed that child. A second child remained present and the strip stayed joined. An unknown sender queued no indication. Loss of power gives a peer no opportunity to send this announcement. [Leave indication replay](../scripts/C01ZCommissioning.java)

Factory 101 keeps a Zigbee neighbor record, an address mapping and an application binding separately. Replaying two removal paths with the same synthetic peer showed when that distinction matters.

| Event in the factory stack | Result |
|---|---|
| Recycle a neighbor row | A peer with an On/Off or Level Control binding kept its IEEE-to-short-address mapping. Both clusters still resolved to its endpoint. An unbound child lost its mapping when its neighbor row was recycled. |
| Process a device update with status 2 (device left) | The callback removed both cluster bindings to the peer, its neighbor row and its address mapping. A group binding for the same On/Off cluster survived. |
| Clear the full binding table | Both IEEE and group destinations disappeared. Reading the stored table through the factory flash driver returned an empty record. |

On a device-left update, the stack passed the departing IEEE address and a zero rejoin flag to the registered application callback. The callback immediately returned. The stack then removed the peer’s bindings and neighbor row. [Departure replay](../scripts/C01ZBindingTable.java)

The factory neighbor table has 26 slots. With space available, the insertion routine accepted a parent at LQI 68. It rejected a child at 68 and admitted it at 69. Receiving an updated record for that child changed its LQI in place. These observations cover neighbor-table admission. A successful join and radio delivery also depend on other stages of the stack.

With all 26 slots occupied by a parent and children, a new router at LQI 220 could not displace any of them. The replay then replaced one child with an ordinary neighbor at LQI 130 and zero outgoing cost. Candidates at 129 and 130 were refused. A candidate at 131 took the slot. Setting bit `0x02` on the existing neighbor’s routing-table entry protected it even from a candidate at 220.

These results come from stock machine code running with synthetic addresses and emulated flash. Determining which path the kitchen controller took during the outage would require an event trace from that incident. [Executable replay](../scripts/C01ZBindingTable.java)

## Which bindings survive a restart?

Factory 101 acknowledged five Bind requests in the emulator. Four had reached flash before the simulated power cut. On restart, On/Off still resolved to the first peer and a group, and Level Control still resolved to both peers. The fifth binding, for Scenes, had worked in RAM and disappeared on restart. The replay cut power after the Bind response and before the queued save ran. It establishes the order of events, but gives no wall-clock duration for that interval. [Restart replay](../scripts/C01ZBindingTable.java)

The controller reads the binding table from nonvolatile namespace 2, item 6. Separate ten-byte records in namespace 1, item 3 associate an eight-byte IEEE address with a two-byte mask identifying its destination slots. The two synthetic peers had masks `0x0001` and `0x0004`. After restart, the controller restored both bindings even when unrelated devices occupied the old address-map slots. A peer already present in the address map kept its new slot. [Record layout and lookup checks](../scripts/C01ZBindingTable.java)

## Touchlink discovery timing

When Touchlink needs to start or join a network, factory 101 checks whether the controller already belongs to one. In the emulator, a configured controller first requested a local leave with both options clear. After leave confirmation, operation 0 resumed the start path and operation 1 resumed the join path. A factory-new controller went directly to the corresponding operation. [Leave and commissioning replay](../scripts/C01ZTouchlinkScan.java)

When choosing a channel for network start, the controller counts discovery records on each allowed channel. It picks the channel with the fewest records and breaks ties in favor of the lower channel number. With channels 11 and 20 enabled, two records on 11 and one on 20 selected channel 20. One record on each selected channel 11. [Channel selection replay](../scripts/C01ZDiscoveryTable.java)

For Network Start, the target copied the request sequence and active transaction ID into a 17-byte response. It included the extended PAN ID, network update ID, channel and short PAN ID. A successful response scheduled the next step 100 ms later. A failure entered the commissioning finish handler. An empty request slot or a zero pending transaction produced no frame. [Network Start replay](../scripts/C01ZTouchlinkScan.java)

A Touchlink target receiving a join request with channel zero returned failure. With channel 20 it sent a success response and scheduled the network transition 100 ms later. Both node types stored the requested PAN ID and local short address. The router requested router startup. The end-device branch requested a rejoin on the assigned channel alone. These branches run during Touchlink setup. Ordinary reconnection after a router loses power follows a separate path. [Target response and join replay](../scripts/C01ZTouchlinkScan.java) · [Ordinary rejoin](#how-soon-does-rejoin-try-the-next-candidate)

When stock firmware ran as a Touchlink initiator in the emulator, its first Scan Request was due after 5 ms. The stock timer then drove 24 requests. Each channel change and request reached the APS send boundary. The requested waits added up to 925 ms, so the no-peer continuation was due 930 ms after the scan started.

| Channels in transmission order | Requests per channel | Wait after each request |
|---|---:|---:|
| 11, 15, 20, 25 | 3 | 50 ms |
| 12, 13, 14, 16, 17, 18 | 1 | 25 ms |
| 19 | 1 | 50 ms |
| 21, 22, 23, 24, 26 | 1 | 25 ms |

With no peer, the completion routine recorded result 2, restored the previous channel and cancelled its separate eight-second timeout. The timeout callback recorded result 5 when exercised separately. These timings apply to Touchlink commissioning. Ordinary rejoin uses its own scan and response timers. [Touchlink replay](../scripts/C01ZTouchlinkScan.java) · [Ordinary rejoin](#how-soon-does-rejoin-try-the-next-candidate)

On the target side, a Scan Request at the configured signal threshold produced a Scan Response with the original sequence number and transaction ID. One LQI point below the threshold, the target sent no response. Even the weaker request rescheduled the application steering poll when its window and Touchlink polling policy were enabled. The factory light initializer sets that delay to 6,500 ms. In the replay, another indication 120 ms later moved the poll deadline from 6,500 to 6,620 ms. [Target and timer replay](../scripts/C01ZTouchlinkScan.java)

### Which channels does the subsequent network discovery request use?

On active-scan completion, the Touchlink callback counted discovered networks on each eligible channel. With channels 11, 15 and 20 enabled and no networks reported, it picked 11. With two networks on 11 and one on 20 it picked 15, even with another network on excluded channel 26. When 15 and 20 tied for fewest, it picked 15. These cases exercise Touchlink channel selection during commissioning. [Scan confirmation replay](../scripts/C01ZTouchlinkScan.java)

The stock Touchlink selector has two stages. With its pending bit clear, the first call set the bit and queued no scan. Once pending, a call specifying channel 11, 18 or 26 produced a MAC active-scan request for just that channel. Specifying channel zero at this stage selected channels **11, 15, 20 and 25**, with scan duration exponent 3.

There are two distinct ways the code handles zero. The channel selector substitutes that fixed four-channel mask. Its lower-level helper, when called directly with a zero *mask*, uses the configured primary mask. Changing the primary mask to channel 20 and the duration exponent to 4 through the stock configuration accessors produced exactly those values at the MAC. The replay checked the requested scan at the MAC entry. Ordinary factory-new network steering has its own all-channel test. [Touchlink replay](../scripts/C01ZTouchlinkScan.java) · [Steering replay](../scripts/C01ZCommissioning.java)

## APS fragment size and delivery

Factory 101 initializes APS fragmentation with a 64-byte payload per block, one outstanding block per window and a 100 ms delay between windows. The replay passed frames produced by the stock sender to a fresh stock receiver with its original packet and event-buffer allocators. The sizes below count the application payload before APS headers.

| Payload | Stock sender | Stock receiver |
|---|---|---|
| 64 bytes | One frame with an ordinary APS header | Delivered all 64 bytes to the registered endpoint’s ZCL queue |
| 65, 127 or 128 bytes | Two blocks | Acknowledged both and passed the byte-identical payload to the endpoint’s ZCL queue |
| 129 bytes | Three blocks of 64, 64 and 1 bytes | Declined the first block and queued no acknowledgement |

The receiver reserves 37 bytes for metadata plus the declared block count times the first block’s payload length. Two full-size blocks need 165 bytes and fit. Three need 229 bytes, even when the last block contains just one byte. The largest available event buffer in this firmware was 172 bytes. The 128-byte boundary applies to transfers using the factory sender’s 64-byte blocks.

A peer acknowledgement marking the first block missing made the sender retransmit it with the same counter and data. After a positive acknowledgement, the next block became eligible at exactly 100 ms. On the receive side, an unfinished two-block message held its buffer through two 2-second timer callbacks and released it on the third. [Factory sender and receiver replay](../scripts/C01ZApsFragments.java)

### Which repeats reach the application?

Two identical acknowledged Read Attributes requests from one known peer generated two APS acknowledgements and one endpoint delivery. A second known peer could use the same APS counter independently. When the first peer sent counters 41, 42 and 41, all three reached the endpoint queue. The receiver remembers the most recent counter for each peer.

The counter history expires after three one-second maintenance ticks. A duplicate arriving after two ticks restored the lifetime to three. An APS acknowledgement can therefore confirm receipt of a retry even when the application receives only the first copy. [Duplicate-history replay](../scripts/C01ZApsFragments.java)

## Can a bound report reach one recipient when another misses it?

Yes. In the factory 101 replay, one OnOff report targeted two bound endpoints. The stock scheduler submitted the first copy after 1 ms and the second 100 ms later. Both carried the same report and application handle. Each application confirmation carried the destination IEEE address and a separate status.

| Network results supplied to the replay | What the endpoint recorded |
|---|---|
| First recipient returned `0xE9`, second returned success | Both copies were submitted. The counter for `0xE9` increased by one. |
| Both recipients returned `0xE9` | Both confirmations reached the endpoint. The same counter increased by two. |
| No bindings existed for the report | The local confirmation returned `0xA8` without a network submission. |

The failure counter records the status code. The destination address is available in the confirmation before the callback updates the counter. A count of two by itself cannot distinguish two failures at one recipient from one failure at each of two recipients. This replay exercised outbound reporting with synthetic network results. [Factory delivery replay](../scripts/C01ZApsDelivery.java)

## When does the controller give up during network steering?

A successful steering result starts a **200 ms** timer. With all eight stored peer-address bytes set to `FF`, its callback posted event 5 and the commissioning loop requested a 180-second permit at `0xFFFC`. Changing one address byte selected event 6. That event armed a second timer, and the coordinator check began **1.2 seconds after the successful steering result**. The replay drove the factory timers with a synthetic 16 MHz clock. [Steering result replay](../scripts/C01ZFindingBinding.java)

Factory 101 checks the coordinator during the Trust Center link-key stage of commissioning. In the replay, steering event 6 scheduled a Node Descriptor request to network address `0x0000` one second later. The request asked about the coordinator itself. With no reply, the controller repeated it at 6, 11 and 16 seconds. At 21 seconds, with the stack still marked joined, it queued a request to leave its own network with both rejoin and remove-children flags clear. When the replay subsequently cleared the joined bit, the commissioning callback reported status `0x0A` (Trust Center link-key exchange failure). These times run from the steering event. They do not establish how quickly an already commissioned router will recover when a ceiling light loses power. [Factory commissioning replay](../scripts/C01ZAnnouncements.java)

A successful revision-20 coordinator reply canceled the retry timer. A descriptor error left retries running. Revision 21 took the link-key request branch; when the fixture returned `0xA3`, the firmware completed that check and canceled the timer. The application watchdog could also force an active check to its final attempt immediately. That path reached the same leave request after only the first descriptor query. [Factory response and watchdog replay](../scripts/C01ZAnnouncements.java)

## Which peer did Touchlink select during commissioning?

In two factory 101 replays, the second compatible scan response won whether its local RSSI was −75 dBm after −50 dBm or −50 dBm after −75 dBm. The scan handler compared each new signed RSSI against a byte in the retained record. That byte stayed zero after both negative readings. A third response with a synthetic reading of zero left the selected peer in place. When the scan ended, the controller used the second peer’s response ID and channel. This selection occurred during Touchlink commissioning. The ordinary route-recovery tests above exercise a different handler. [Factory scan replay](../scripts/C01ZTouchlinkScan.java)

The selected peer’s subdevice count determined the next command. One advertised subdevice led directly to a three-second Identify request. A simulated peer with seven subdevices received Device Information requests starting at indices 0 and 5. Its second page covered the two remaining records, after which the controller sent Identify. The exchange kept the same transaction ID throughout. [Factory paging replay](../scripts/C01ZTouchlinkScan.java)

## What reaches the factory radio frame observer?

The observer registered by the commissioning code has one 128-byte buffer and uses framework timer slot 19 for delivery. In the replay, two samples arrived before the one-millisecond deadline. The handler received one snapshot containing the second payload and its signal measurements. An input length of 126 produced a 124-byte payload. An input length of 127 left the timer idle.

The replay followed the event pump to the registered handler at `0x20DAC` and checked the stack copy there. Unregistering the observer returned its allocation to the stock heap. This establishes what the observer can report during commissioning. Ordinary Zigbee light command delivery uses a separate path. [Frame observer replay](../scripts/C01ZFrameObserver.java)

In production-test mode 7, only samples matching the configured 12-byte prefix incremented the diagnostic receive count. The quality calculation added its two inputs in an eight-bit register before dividing by two. Measured quality values of 161 and 163 therefore yielded **34**, while the signed signal changed from −50 to −49. This wraparound is specific to that diagnostic calculation. With four simulated sends and two matches, the result path stored 50% loss and reported a count of two. It capped six matches at four and stored 0% loss. The replay supplied the sent count locally. [Measurement replay](../scripts/C01ZFrameObserver.java)

## Does factory 101 log every On/Off command?

The two receive hooks installed after successful startup leave no command receipt of their own. The replay followed a local On/Off payload from the decoded network indication through APS and ZCL, then read back the changed OnOff attribute. The network hook at `0x30C9C` and the APS hook at `0x30C98` each returned in one instruction. The network indication still carried the originator, destination, previous hop and link quality. A stack option controlled whether it retained an additional four-byte field. Those values were available in the event buffer during delivery.

The radio measurement above has a different scope. It counts matching diagnostic probes, and the light startup path releases its capture buffer. Neither that count nor either receive hook can establish that a particular kitchen command arrived. [Command delivery replay](../scripts/C01ZApsFragments.java)

## Does the strip periodically ask all routers to discover a path?

At application handoff on a factory-new boot, the many-to-one discovery period was **120 seconds** and its timer handle was zero. A boot with a saved network record containing a three-second period restored that value and also reached handoff with no timer armed. The interval alone does not establish when a running strip starts discovery. [Startup replay](../scripts/C01ZRejoin.java)

An explicit many-to-one discovery request sent one broadcast immediately and installed a one-second timer. With the 120-second period, the next requests reached the forwarding routine at 120 and 240 seconds of virtual time. With the three-second period, they reached it at three and six seconds. Successive requests reused the discovery record but carried fresh request IDs, including a wrap from 255 to zero. Setting the period to zero released the timer at the next tick. A separate callback for relaying a cached request retained the same ID across three retries, requested a 254 ms delay after each, then freed the packet. These tests capture the serialized requests before transmission. [Discovery and relay replay](../scripts/C01ZPeriodicDiscovery.java)

## How does the strip follow a source route?

With two relays listed, the factory receiver accepted a frame naming the strip as the current relay. The forwarding routine moved the cursor back one entry and selected that relay. At the last relay it selected the final destination. When the destination was already a direct child, it selected the child immediately and left the cursor in place. A frame naming a different current relay returned status `0xC1` in the receive check. The replay used synthetic neighbor and route tables. [Source-route replay](../scripts/C01ZRouteStatus.java)

The stock header builder reproduced all 32 combinations of multicast, source routing, extended addresses and the auxiliary security flag. A second builder submitted a synthetic Link Status command with the expected addresses and body in all four extended-address modes. Its factory caller remains unknown. [Header replay](../scripts/C01ZRouteStatus.java)

## What happens to several commands waiting for the same route?

After the old route became inactive, three network data requests carrying distinct payloads and application handles arrived before the route reply. The stock controller held all three under one destination and discovery ID. A matching reply from a different neighbor released all three packets to the send routine in submission order. Each kept its original payload and used the newly learned next hop. In a separate run with no reply, the ten-second discovery expiry passed each of the three original packets to the failure handler with status `0xD0`. The successful case was observed at the network-to-MAC handoff. [Reply and timeout replay](../scripts/C01ZLinkLoss.java)

The pending table also has a separate aging routine. With two entries allocated one sweep apart, the routine freed each packet on its 60th sweep. The test called this routine directly. During the separate discovery-timeout replay, the pending slot’s lifetime still read 60 at nine seconds while the discovery record had counted down to one. The ten-second discovery deadline released the packet. The normal invocation interval of the separate sweep remains unknown. [Pending table replay](../scripts/C01ZBroadcastRetries.java)

### What does a route record contain?

A record generated for a local source carried an empty relay list. When the source was elsewhere, the packet already contained the local address as its first relay. In the receive path the firmware appended the local address after the existing relay before forwarding. It consumed the record when the destination was local, the configured relay limit was reached, or the remaining radius was zero. A separate discovery-expiry path generated network status reason 10 for a state-4 route with no matching waiting packet. [Route record and status replay](../scripts/C01ZRouteStatus.java)

### Which devices receive the permit request after network formation?

After a successful network formation, the factory called the registered application result handler with status 13 and queued event 8. That event requested a 180-second joining window locally and sent the corresponding management request to routers at broadcast address `0xFFFC`. In the same replay a request addressed solely to a peer produced one outbound unicast and left the local permit queue empty. The experiment observed requests at the network stack boundary. [Formation and permit replay](../scripts/C01ZFindingBinding.java)

### When does a finite permit-join window close?

The management handler queued the requested duration locally before checking for an application observer. Factory 101 leaves that callback slot empty. Inserting a test observer in the emulator delivered the same duration to it. [Factory callback table](../scripts/C01ZRejoin.java) · [Permit request replay](../scripts/C01ZDiscoveryTable.java)

For a requested duration of two seconds, the stock one-second timer kept both permit flags set at the first and second ticks and cleared them at the third. Replacing a finite window with duration 255 canceled its timer and kept joining open until an explicit close. An unjoined controller refused the request with status `0xC2`. These observations concern the router's local permit state. [Permit-join replay](../scripts/C01ZDiscoveryTable.java)


## What happens when two devices use the same short address?

Factory 101 compares the announced 16-bit address with the IEEE address it has on record. A controller that hears its own short address announced by a different device picks an unused address and announces the change under its original IEEE. It also queues a Network Status broadcast about the **old** address. The replay followed that report to the network send routine one timer tick after checking it was still pending. A stored child received a successful rejoin response addressed to its old address and assigning it a new one. In that case the router kept its own address. [Factory address replay](../scripts/C01ZRouteStatus.java)

The router keeps one pending address-conflict report. Two successive conflicts involving peer routers left one timer for the second address. Receiving a report about the first address left that timer running. Receiving one about the second canceled it. The address selector rejected zero, the router's current address, a known neighbor and reserved addresses. It accepted an unused candidate at the upper boundary of `0xFFF7`. [Selection and timer replay](../scripts/C01ZRouteStatus.java)

The stock Green Power proxy also observes device announcements. In a replay with one proxy entry, it updated the stored short address of a sink whose IEEE matched. When that short address overlapped the configured proxy alias, it sent a conflict report and scheduled an alias announcement. A matching alias announcement canceled the timer. Otherwise expiry announced the alias with an all-ones IEEE address and zero capabilities. These observations come from factory machine code with synthetic device identities. [Green Power announcement replay](../scripts/C01ZRouteStatus.java)

## Who chooses a replacement PAN ID?

A factory router reports a conflict to its configured network manager. In a replay it heard the same neighboring PAN twice, then a beacon from its own network. A fourth beacon used its own short PAN ID with a different extended PAN ID. The router submitted a 14-byte Network Report (command 9) addressed to the manager. It listed each of the two observed short IDs once. The router kept its update sequence at 7. [Beacon and report replay](../scripts/C01ZCommissioning.java)

When the local address matched the network manager address, the factory selected a replacement itself. Given a report from another router, it checked both that report and its own list of observed IDs. Replaying known random draws showed it rejected zero and every ID in either list, then offered the first unused ID to the application in a Network Update (command 10) with sequence 8. A second report during the pending update left that sequence unchanged. These runs used synthetic IDs and ended at the application or NWK handoff. [Manager replay](../scripts/C01ZCommissioning.java)

A router receiving a broadcast Network Update with radius remaining schedules a delayed relay before applying the new PAN locally. With all 20 timer slots occupied, the same valid update was discarded. The old pending PAN remained in place and the matching broadcast-tracking entry was freed. The replay establishes this failure path in factory 101. Whether the kitchen device ever reached it is unknown. [Broadcast update replay](../scripts/C01ZBroadcastRetries.java)

## How does a network ID change reach the MAC?

A short PAN ID conflict requires the same short ID and either an all-zero or a different extended PAN ID. Receiving a network update follows a separate check. The factory accepted a decoded update for its own extended PAN, retained the proposed short PAN and started one timer. A second proposal left the first pending. An update for another extended PAN or with the tested unsupported option produced no restart request.

With the delivery interval set to 40 ms in the emulator, the MAC queue was empty one clock tick before expiry. At the deadline it contained one start request for the new PAN on the original channel, with beacon and superframe orders both 15. The test ends at that queue. The 40 ms measures the delay to that request. [PAN update replay](../scripts/C01ZCommissioning.java)

## What does application status 6 establish during Touchlink?

Factory 101 waits **three seconds** after registering the decoded Network Start result. On success it sets application status 6, restores the receive-when-idle setting and submits a join request for the single channel in the result. Replays with channels 15 and 25 each queued the matching channel mask. A failure result ended commissioning with reason 2 and left the join queue empty.

A busy network stack returned `0x8B` at the same submission point. The timer callback released the result and left status 6 in place. The join queue stayed empty. Status 6 therefore establishes that the application processed the successful local result. Confirming that a join began requires evidence from the network stack. [Factory timer replay](../scripts/C01ZTouchlinkScan.java)

## Which saved records remain readable during commissioning?

During one phase of a commissioning poll, the NV reader returned status 3 for seeded records in namespaces 1, 2 and 7. The destination buffers stayed untouched. Namespace 9 still returned its original value, and a comparison of the emulated network flash before and after those reads found identical bytes. At the next tested phase the poll cleared the filter, selected channel 11 and the previously hidden records became readable again.

A separate one-shot branch invalidated namespace 7, item 8. Its neighbor, item 9, kept its original value. The replay exercised both paths with synthetic records. [Commissioning storage replay](../scripts/C01ZNetworkStatus.java)
