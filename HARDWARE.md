# OpenC01Z wiring and factory recovery

Use a CH340G with 3.3 V logic, an RTS pin and a 1 kΩ resistor to back up your C01Z before updating it, or to restore it from that backup.

[Connect the programmer](#locate-the-four-pads) · [Capture and verify a backup](#capture-the-original-board) · [Restore factory 101](#restore-the-factory-application-over-the-wire)

## Locate the four pads

Disconnect the controller’s normal power supply and LED strip. Solder the programmer leads as shown with USB disconnected.

![CH340G to ZTU electrical connections. The junction dot joins RXD to the module side of the TXD resistor.](docs/assets/ch340g-ztu-wiring.png)

| CH340G / supply | ZTU module pad |
|---|---|
| TXD through approximately 1 kΩ | **4 · SWS** |
| RXD directly | **4 · SWS**, joined to TXD on the module side of the resistor |
| RTS | **18 · RST**, active low |
| GND and supply return | **13 · GND** |
| Regulated 3.3 V from the programmer or an external supply | **14 · VCC** |

The programmer can power the board if its regulated 3.3 V output can supply the in-circuit load.

## Capture the original board

Extract the kit into a private folder, then open a terminal there. Create and activate a Python environment for the programmer.

**Windows (Command Prompt)**

```bat
py -3 -m venv .venv
.venv\Scripts\activate.bat
```

**Linux or macOS**

```sh
python3 -m venv .venv
. .venv/bin/activate
```

Plug in the CH340G, install pySerial, and find its port in the list (USB ID `1A86:7523`).

```sh
python -m pip install pyserial==3.5
python -m serial.tools.list_ports -v
```

Replace `PORT` with the listed name, such as `COM3`, `/dev/ttyUSB0`, or `/dev/cu.usbserial-1234`. The command saves two verified 1 MiB reads under `backups/`. Keep that folder private.

```sh
python service/backup_c01z.py PORT --activation-ms 150
```

## Restore the factory application over the wire

Wired restore requires two pre-upgrade reads from the controller you are repairing. The tool checks its identity against the backup before writing.

1. Disconnect normal power and the LED strip, then connect the programmer as shown above.
2. Use the Python environment above. Replace `BACKUP` with the folder containing `read-1.bin` and `read-2.bin`, and `PORT` with the listed adapter port. Run these commands in order. The first checks the files, the second checks the connected board, and the third restores and verifies the factory application.

```sh
python service/restore_stock.py "BACKUP"
python service/restore_stock.py "BACKUP" --port PORT
python service/restore_stock.py "BACKUP" --port PORT --apply
```

3. Wait for `Stock application verified`, then disconnect USB and the programming leads before reconnecting the strip and normal power. In Zigbee2MQTT, look for `TS0501B` and test turning the strip on and off. You may need to pair it again.

If USB disconnects during the write, leave normal power off, reconnect USB and repeat the commands with the same backup folder. Keep `restore-status.txt` in that folder so the tool can restore flash protection.

The backup was exercised on hardware using macOS. Windows and Linux still need hardware verification.
