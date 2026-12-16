# Rebuilding parts of factory 101 from C

The pinned Telink SDK reproduces **107 factory application functions** from 26 C files. The comparison covers 12,180 bytes of linked code sections and 1,328 bytes of initialized data. The linker places each section at its factory address and resolves its references before the byte comparison. The source paths and addresses are in the [linker map](sdk-source-map.tsv).

| Rebuilt from source | What matched |
|---|---|
| Zigbee Cluster Library | Attribute reads and writes, type classification and the 236-byte type-width table |
| Lighting clusters | Request and response encoders for Groups, Identify and Scenes, and the helper that removes a stored scene |
| Green Power | Ten command encoders plus proxy table initialization, entry serialization and sink list management |
| Zigbee OTA | Ten upgrade message encoders, file identity comparison, deferred block sending and the Upgrade End retry wrapper |
| Radio | Transmit power selection, link quality conversion and energy-scan setup |
| Commissioning | The 16-byte factory-new reset wrapper calls NV cleanup, stack reset and BDB restart in that order. The reporting-rule installer, BDB attribute getter and setter, Identify endpoint queue and simple descriptor timeout also match |
| Touchlink | Device-information paging, discovery cleanup, start/join timeout and timer cancellation, and leave request and confirmation |
| Peripheral drivers | Analog reads and writes, ADC settings, GPIO pull resistors, timer modes and several UART functions |
| Common routines | String operations, CRC update and its 1,024-byte table, and the SDK exception reporter |

The Touchlink AES input builder and its string constants reproduced all 92 bytes at their factory addresses. The surrounding send and receive routines have counterparts in the same SDK file. Both factory routines include an additional state update, so the exact-match total includes only the input builder. [Source map](sdk-source-map.tsv)

All six Touchlink routines listed in the table match after linking, including their references to the stock timer, task queue and shared state. The device-information handler queues the next page while records remain, then queues Identify. The timeout handler clears its timer and passes status 6 to the completion handler. The comparison uses the factory addresses of three file-local callees. The map records these as `local_call` and gives the defining C file in the section column. [Source map](sdk-source-map.tsv) · [Touchlink replay](../scripts/C01ZTouchlinkScan.java)

The exception reporter writes the source line and event number into two RAM fields at `0x8477DC`, then invokes an optional callback. A subsequent report overwrites those two fields. This identifies what the scheduler recorded in the earlier event-pool test. It does not identify the cause of a missed Zigbee command. [Scheduler results](light-levels.md)

The map distinguishes full function matches from addresses required to link them. For example, a call to `ev_buf_allocate` establishes a destination. That alone says nothing about the rest of the allocator. Compiled cluster code also exists for profiles other than the single-white endpoint. The endpoint catalog records which clusters the board actually registers. [Endpoint catalog](endpoints.md)

The stock AES encrypt and decrypt drivers matched the register operations in the pinned SDK. The emulator checked the operation bit, 16 key-register writes and the order of the four input and output words using synthetic data. The SDK compiled to longer functions in both cases. The two-byte ZCL command discovery decoder compiled to the stock length but differed in bytes. The rebuild totals above cover exact matches only. [Peripheral replay](../scripts/C01ZRadioStartup.java) · [Command decoder replay](../scripts/C01ZZclFoundation.java)

The factory AES-MMO and HMAC-MMO routines matched independent digests on synthetic messages. The replay supplied the AES block operation and executed the factory padding and chaining instructions. [Digest vectors](../scripts/C01ZNumberFormats.java)

The factory CCM code reproduced six independent ciphertext and integrity-tag vectors. The Green Power receiver accepted all four combinations of address format and payload protection in the replay. Changing one tag bit made it reject each frame. [CCM and Green Power vectors](../scripts/C01ZCcm.java)

## How the factory OTA client retries a block

The C01Z requests up to 64 bytes at a time. For a 150-byte test image, the factory client requested 64 bytes at offset 0, 64 at offset 64, 22 at offset 128 and one at offset 149. A repeat at offset 64 kept the offset and advanced the ZCL sequence number.

The client honors the minimum block period. A supplied value of 25 ms scheduled the next request after 25 ms. With a zero period it sent the request immediately and armed a two-second response timer. For the first nine consecutive timeouts the factory callback queued another attempt. On the tenth it requested an Upgrade End message with abort status `0x95`. The replay captured outgoing frames before radio transmission. [Factory OTA replay](../scripts/C01ZOtaTransfer.java)

## How the factory OTA client handles server waits

A server can pace a download using the two timestamps in its block response. With the request time three seconds ahead, the factory client cleared its retry counter and waited three one-second ticks before requesting another block. With equal timestamps it adopted the supplied minimum block period (25 ms in the replay) and kept its retry count.

| Upgrade End response | What factory 101 did |
|---|---|
| Server asked it to wait indefinitely (`0xFFFFFFFF`) | Entered the waiting state and set a one-hour timer. A second indefinite response while already waiting preserved the elapsed count. |
| Upgrade time was three seconds in the future | Entered countdown and called completion with success on the third one-second tick. |
| Upgrade time was due or already past | Called completion with success immediately. |
| No reply to Upgrade End | Scheduled up to four more requests. The interval was two seconds in the download-complete state and one hour in the waiting state. On the fifth expiration it called completion with success. |

When the server aborted a block transfer, the application cleared its transfer flag and requested a new OTA query in **30 minutes**. The scheduler armed its minute timer only when its enable byte was set and its busy flag clear. A second request for a different interval left the active 30-minute interval in place. On tick 30 an unknown server address triggered Zigbee Match Descriptor discovery for cluster `0x0019`. In the replay a reply naming endpoint 3 at `0x1234` produced a Query Next Image addressed there. With a cached IEEE address the client requested the server’s current network address.

The replay feeds OTA payloads into the cluster handler registered by factory startup and executes the original code through its timer and outgoing APS boundaries. It also follows the successful application callback as far as its upgrade handoff. Elapsed ticks, server replies and network state are supplied by the emulator. [Factory replay](../scripts/C01ZOtaWait.java)

## What survives an interrupted OTA download

Factory 101 stores the pending image header and download progress as separate records. The checkpoint task runs after an accepted block. It writes progress every `floor(image size / 7040) + 1` calls, or immediately when it sees the download-complete state. For the 341,538-byte test envelope the interval was 49 accepted blocks.

The replay fed the original client a standard 56-byte Zigbee OTA header in three fragments, followed by the six-byte element header and the first 6,080 bytes of the stock application. It restarted the emulated controller with retained flash and offered the same image again.

| Flash retained at restart | File offset restored at startup | First block requested |
|---|---:|---:|
| Pending header only | 62 | 0 |
| First checkpoint | 2,942 | 0 |
| Second checkpoint, with one more 64-byte block already received | 6,078 | 6,078 |

The client checks that the saved offset exceeds 4,096 before taking the resume path. At 6,078 it accepted the repeated block, advanced back to 6,142 and preserved the staged bytes. The envelope and server responses were supplied by the test. [Factory checkpoint replay](../scripts/C01ZOtaCheckpoint.java)

A separate replay reopened the factory storage driver after each completed flash operation during checkpoint replacement. All five snapshots of an ordinary replacement returned either the old or the new checkpoint and preserved the header. During a sector switch, one of eleven intermediate or final snapshots returned “record not found” for both records. The final snapshot returned the new checkpoint and the original header. These observations cover the emulator’s flash-operation boundaries. [Factory storage replay](../scripts/C01ZNvReplace.java)

## Bootloader analog registers

The same compiler also reproduces 192 bytes in the separate factory boot image. The 128 bytes starting at `0x658C` contain `analog_read` and `analog_write`. Each saves the interrupt state, performs one register transaction, waits for the analog bus, and restores the interrupt state. The 64-byte section at `0x6938` matches `sub_wr_ana`, including both linked calls. REA shows the same argument order as the SDK: register address, field value, high bit, low bit. [Boot source map](sdk-boot-source-map.tsv)

This gives a specific purpose to the sequence at `0x6014`. It follows the SDK’s 24 MHz RC oscillator calibration: set bit 7 of analog register `0x30`, start calibration, wait for bit 7 of `0xCF`, copy the result from `0xCB` to `0x33`, then clear the mode bit and finish. The factory routine returns after the last register write. The SDK version also saves the result in a variable. The factory listing has no known caller for this sequence, so its presence does not establish when the board calibrates. [SDK clock driver](https://github.com/telink-semi/telink_zigbee_sdk/blob/7cf1d6dbac6497505d649bd03342efe81f1a8212/tl_zigbee_sdk/platform/chip_8258/clock.c#L288-L306) · [Factory calls](boot/calls.tsv)

## UART callback missing from the original listing

The complete 12-byte UART driver initializer matched. Its send pointer is `0x3255D`, which selects TC32 code at `0x3255C`. A fresh Ghidra import recovered 38 instruction bytes from `0x3255C` through `0x32581`. The original listing classified this range as data or unclassified. The caller at `0x2C0D4` reaches it through the register branch at `0x2C0E8`. The SDK reproduces the calling function byte for byte. The callback itself differs from the SDK implementation.

| Emulated factory UART state | Callback result |
|---|---|
| Transmitter busy | Returned 0 and preserved the DMA address and ready bits |
| Transmitter ready | Returned 1, wrote the low 16 bits of the packet address and set the UART TX ready bit |
| Four-byte transmit request, followed by a completion interrupt | The driver prefixed the payload with its four-byte length, queued the buffer, then cleared the pending pointer and marked TX done |

A 129-byte send exercised both waits in the driver. The first 128-byte chunk stayed in one buffer through three busy responses. Setting the peripheral ready bit let that same buffer start. The sender then waited for the transmit-complete handler before submitting the last byte. It returned with the final byte still pending. The factory instructions poll these two conditions without a software deadline inside the send routine. [Factory driver listing](application/listings/c01z.asm) · [Busy-to-ready replay](../scripts/C01ZUart.java)

The DMA size and channel-enable registers retained their initial test values in both callback cases. The emulator used the original initialized pointer, executed the factory instructions, and supplied the peripheral register values and completion interrupt. This verifies the software path offline. [UART replay](../scripts/C01ZUart.java)

## When factory 101 opens the serial port

The factory **application** has a short serial listening window during factory-new startup. On the path tested, it requests **115,200 baud** and selects **PB1 and PB7** for the C01Z's stored light profile. The already-joined branch skips serial initialization. This is evidence for a framed application protocol. A firmware installation over those two pins remains unverified. [Factory bootloader](boot-states.md) · [Profile selector](pwm-routing.md)

| Factory-code replay | Observation |
|---|---|
| Enter the startup routine at `0x22850` | With the factory-new bit clear, the port stayed closed. With that bit set and startup flag 0x01 present, initialization was also skipped. With the factory-new bit set and the startup flags clear, the routine opened the port and armed a 300 ms close timer. |
| Deliver the two sync bytes to the receive buffer | The interrupt handler paused RX DMA and kept TX DMA running. It armed timer slot 14 for 1 ms. The deferred callback passed both bytes to the parser and then re-enabled RX DMA. |
| Leave the frame unfinished and advance the clock | By 120 ms the parser had returned to its initial state. The port was still open at 290 ms. By 310 ms the startup timer had closed the port, released its buffer and disabled both DMA directions. |
| Send a one-byte payload through the factory frame encoder | The eight bytes queued for transmission contained the `55 AA` header, two one-byte fields, a two-byte big-endian length, the payload and an eight-bit sum of the preceding bytes. |

With no incoming traffic, expiry of the 300 ms listener also allowed the factory-new device to arm its one-second commissioning timer. In the replay the pairing window opened at 1,300 ms. [Pairing timeline](reset-and-set.md#what-happens-at-the-threshold)

The startup clock selector sets the system clock to 48 MHz. On opening the listener, the firmware selects **PB1 for TX and PB7 for RX**, disables parity and selects one stop bit. The clock divider register holds 25 and the bit-width field holds 15, giving 48,000,000 / (26 × 16) ≈ **115,385 baud** for a nominal 115,200. Closing the listener hands both pins back to GPIO. These are register values from the factory-code replay. [UART replay](../scripts/C01ZUart.java)

Endpoint setup and UART startup both refresh the same 28-byte pin configuration from ROM. The saved C01Z profile uses selector `0x15`. The replay followed its TX and RX values to the pin multiplexer and exercised the other two tables by changing the selector in emulated RAM.

| Module selector | TX passed to mux | RX passed to mux |
|---|---|---|
| `0x15` (C01Z default table) | PB1 | PB7 |
| `3` | PA3 | PA4 |
| `6` | Port 5, bit 5 | Port 5, bit 2 |

A previously joined device can skip the 300 ms UART window. The replay followed its startup branch at `0x22906` directly to commissioning at `0x24E78`, with the listener still closed. A separate bypass controlled by startup flag bit 0 reached the same continuation through `0x22904`. [Startup replay](../scripts/C01ZUart.java)

The setup routine installs two indirect callbacks. The UART interrupt reaches `0x26E54` through `0x2C034`. Timer 14 reaches `0x227F0` through `0x26E50`. A fresh REA decompilation of `0x227F0` shows that it passes the payload and length to the shared parser at `0x2249C` with transport ID zero. The replay executed the callbacks from their installed pointers. It supplied the DMA data and peripheral clock in the emulator. Physical signaling on the module pads has not been measured in this experiment. [Replay](../scripts/C01ZUart.java) · [Control-flow table](application/indirect-flow.tsv)

### What happens to a partial serial frame?

The parser remembers which input supplied the bytes. The two sync bytes delivered in separate calls on input 1 advanced the parser exactly as they did on input 3. Delivering the first byte on the UART and the second on input 1 left the parser waiting for a new frame. Switching sources kept the buffer allocation. Closing the factory-new listener released the parser buffer as well as the UART receive buffer. [Input and window replay](../scripts/C01ZUart.java)

A complete firmware-version query went from the emulated UART receive buffer through the factory command table to the version handler at `0x2152C`. Given the fixture name `led` and version byte 101, the firmware queued a UART reply containing `led` and `1.2.5`. The same indirect branch then reached the startup callback at `0x10BC4`, which set the commissioning guard. This replay began with the parser session active and no commissioning action pending. A separate replay called the session-end handler from its ROM table and observed the buffer release, success reply and alternate status timer. Both used emulated input. [Version and cleanup replay](../scripts/C01ZUart.java)


### How does factory 101 display its version?

The diagnostic code splits the version byte into three fields of 2, 2 and 4 bits. **Decimal 101** (`0x65`) therefore appears as **`1.2.5`**. With a synthetic device descriptor, the ordinary serial response contained `firmName` and `firmVer`. The replay verified each payload byte and the checksum in the emulated UART transmit buffer. A second response format used `N` and `V` for the same values.

The profile CRC response prints the value already stored in the profile header as uppercase hexadecimal. A synthetic stored value of `0x00012345` produced `"12345"`. An empty header produced `{"ret":false}`. The address response renders the controller’s IEEE address as sixteen lowercase hexadecimal digits, most significant byte first. [Diagnostic replay](../scripts/C01ZNumberFormats.java)

The PID response comes from the Basic cluster's Manufacturer Name. With a manufacturer string of `LAMP_testunit` and a configured prefix of `LAMP_`, the diagnostic returned `{"PID":"testunit"}`. With no prefix configured it returned the full string. An empty suffix produced `{"ret":false}`. These were synthetic names in a factory-code replay. [Diagnostic response replay](../scripts/C01ZNumberFormats.java)

The factory product-ID setter accepts either `PID` or `pid`. With the test prefix `LAMP_` and ID `desk0002`, the Basic cluster reported `LAMP_desk0002`, while the factory settings record stored `desk0002`. Starting the single-white identity initializer with fresh RAM, that saved record and an empty Basic name produced `_TZ3210_desk0002`. The prefix therefore comes from the active configuration. [Settings replay](../scripts/C01ZRadioPower.java)

The application also has a single-byte status output. A status change from 2 to 3 passed the byte `0x03` to the SDK character-output hook. The hook's destination pointer was zero in the startup replay. With a test observer installed, a change to status 5 delivered exactly `0x05`; repeating the same status skipped the output call. A USB–UART connection alone therefore provides no evidence of a readable status log from this path. [Status replay](../scripts/C01ZNetworkStatus.java)

### Can a USB–UART cable replace the programmer?

For a working C01Z on factory 101, the [Zigbee OTA installation](../../INSTALL.md) needs no wired adapter. The stock UART listener described above runs inside the light application. The [five recovered bootloader states](boot-states.md) handle booting and installing an image already staged in flash. A recovery upload using just module TX and RX has not been demonstrated.

The [wired recovery guide](../../HARDWARE.md) uses a CH340G to speak SWire on the SWS pad. The [upstream direct reader](https://github.com/pvvx/TlsrComSwireWriter#readme) excludes FTDI adapters, including the FT232RL. A [separate RAM-loader tool](https://github.com/pvvx/TlsrComProg825x) uses SWire to start a small program before transferring data over UART. It needs different wiring and has not been tested on this C01Z.

## Reproduce

Run the first command with the SDK submodule and compiler from the build guide. The second needs Ghidra with the TC32 processor and `GHIDRA_INSTALL_DIR` set. [Build guide](../../BUILD.md)

```sh
python3 analysis/scripts/check_factory_sources.py
python3 analysis/scripts/replay_factory.py uart
```

## What does a successful factory diagnostic acknowledgement establish?

Nine selector values used by the production diagnostics reached the same application callback on the C01Z. With the optional test flag clear, each set the commissioning guard and returned the same positive acknowledgement. Six selectors carried no data. Three forwarded the request payload and length. A positive reply in this path confirms that the callback ran. The replay observed no separate measurement for any of the nine selectors. [Diagnostic acknowledgement replay](../scripts/C01ZNumberFormats.java)

The production result handler acknowledged values 0, 1 and 2. Only 1 set the persisted result flag. Both 1 and 2 scheduled the factory reboot callback after one second. A zero result left the timer disarmed. [Result replay](../scripts/C01ZRadioPower.java)

A separate diagnostic transport startup path optionally scheduled three empty probe frames. Each attempt requested its next timer callback after 500–799 ms. The fourth callback disarmed the timer. With the probe option clear, the transport opened without scheduling that timer. The replay captured the frames at the transport boundary. [Probe timer replay](../scripts/C01ZDiagnosticBuffers.java)

The diagnostic send queue gives each frame a 16-bit ID. In the factory replay, a seven-byte probe with acknowledgements disabled reached radio DMA once. With acknowledgements enabled and no reply, it reached DMA ten times with identical bytes. The next maintenance call released the queue. A reply from the same peer with the same ID retired it after the first send. Changing either the address or the ID left the probe queued. These counts apply to the production diagnostic transport. [Send queue replay](../scripts/C01ZDiagnosticBuffers.java)

## Flash identity on factory 101

The startup capacity check and the flash unique-ID reader use different parts of the JEDEC response. The latter chooses its command from the vendor and type bytes. For example, vendor/type `C8 60` selected command `0x4B`, while `1C 31` selected `0x5A` at address `0x80`. With an unsupported combination the reader returned zero and left the UID buffer untouched. With a supported combination it copied 16 bytes, rejected the pattern `51 01` repeated eight times, and accepted a one-byte change in the supplied sample. These are synthetic responses executed against the factory reader. [Flash identity replay](../scripts/C01ZFlashIdentity.java)

### The math error call at 0x366A8

Four error branches in the factory power function store 33 or 34 through a pointer returned in `r0`. Compiling `errno = EDOM` and `errno = ERANGE` with the bundled TC32 compiler and linking to the observed target reproduced all eight bytes of the call and store sequence at each of the four sites. A fifth caller stores its previously selected error value through the same pointer. [Reproducible comparison](../scripts/check_factory_runtime.py)

The target has the exact instruction bytes of the GNU BFD ARMv4T Thumb-to-ARM long-branch veneer, followed by the destination word `0x847A84`. REA’s TC32 decompiler follows those bytes into the separate APS counter at `0x366B8`; the counter also has its own call from the APS send path. The destination lies in RAM cleared during application reset. The byte match identifies the veneer and the caller’s expected interface. Whether it can return an error pointer on a physical C01Z remains unverified. [Binutils 2.21 veneer definition](https://chromium.googlesource.com/chromiumos/third_party/binutils/+/a473a507a2f1ee9f0d9d737968ea4bc679fb6900/binutils/binutils-2.21/bfd/elf32-arm.c#2092) · [Factory reset replay](../scripts/C01ZApplicationReset.java)
