# OpenC01Z

OpenC01Z is open-source custom firmware for the **BTF-LIGHTING C01Z** LED strip controller. You can [install OpenC01Z](INSTALL.md) and roll back to the factory firmware over Zigbee OTA.

I built OpenC01Z after running into reliability issues with the stock firmware. I’ve tested it on my C01Z and use it daily in my smart home.

**[Download the 0.6.1 kit](https://github.com/Flumeded/OpenC01Z/releases/download/v0.6.1/c01z-0.6.1-kit.zip)** · [Install over Zigbee](INSTALL.md) · [Usage](docs/USAGE.md) · [Wired recovery](HARDWARE.md) · [Reverse engineering](analysis/README.md)

## Features

OpenC01Z works much like the stock firmware, with a few tweaks. The strip dims further, with finer steps at low brightness, and can turn on at 30% at night and 70% during the day. You can connect it directly to the Zigbee coordinator to bypass lights that get switched off at the wall. If the strip stops responding, Zigbee2MQTT shows which commands reached the controller and how the output changed.

## Install

My C01Z has a Tuya ZTU module marked `2.01.03.00300`. On factory firmware 101 it appeared in Zigbee2MQTT as `TS0501B` / `_TZ3210_agjx0pxt`.

**Optional factory backup.** Before the first update, disconnect power and solder the leads from a CH340G programmer to the ZTU module. Use the programmer to save two matching full-flash reads from your board. Keep both files private for wired recovery. [Back up your board](HARDWARE.md#capture-the-original-board)

Extract the kit, install the included `c01z.mjs` converter and run `python3 prepare.py --ieee YOUR_IEEE`. Upload the generated `.zigbee` file in Zigbee2MQTT. Once the controller restarts and shows **OpenC01Z-0.6.1**, you’re done.

## Recovery

**If the controller stays offline**, the CH340G can restore the factory application from your pre-upgrade captures. Disconnect the strip and the controller’s normal power supply before attaching the programmer. The restore guide walks through checking the backup, matching it to the board and verifying the write before reconnecting the light.

[Restore factory 101](HARDWARE.md#restore-the-factory-application-over-the-wire) · [Connections by module pad](HARDWARE.md#locate-the-four-pads)

![CH340G SWire connections. TXD through 1 kΩ and RXD meet at SWS (4). RTS goes to RST (18), ground to GND (13), and regulated 3.3 V to VCC (14).](docs/assets/ch340g-ztu-wiring.png)

## Reverse engineering

I ran the stock firmware through [REA](https://github.com/morluto/rea) to check [feature parity](analysis/feature-parity.md) for everyday controls like dimming, fades, scenes and timers. The [research notes](analysis/README.md) include pseudocode for [100% of the 2,405 documented functions and callbacks](analysis/recovered/README.md#coverage).

[Build OpenC01Z and reproduce the analysis](BUILD.md)

## License

Original OpenC01Z code is licensed under [0BSD](LICENSE). See [third-party licenses and sources](docs/THIRD_PARTY.md) for the Telink SDK, recovery tools and factory research.
