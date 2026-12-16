# Install OpenC01Z 0.6.1

You can update a BTF-LIGHTING C01Z with a Tuya ZTU module over Zigbee using Zigbee2MQTT and Python 3.9 or later. My controller appeared as `TS0501B` / `_TZ3210_agjx0pxt` on factory firmware 101.

**Optional backup.** If you want to restore the factory firmware with a programmer later, [back up your board](HARDWARE.md#capture-the-original-board) before the first update. This requires soldering. The OTA update itself is wireless.

## Prepare the image

1. [Download the kit](https://github.com/Flumeded/OpenC01Z/releases/download/v0.6.1/c01z-0.6.1-kit.zip) and extract it.
2. Copy the controller’s IEEE address from its device page in Zigbee2MQTT.
3. Run this command inside the extracted folder, replacing the example address with yours.

```sh
python3 prepare.py --ieee 0x0011223344556677
```

The script prints the path to your controller’s `.zigbee` file.

## Install with Zigbee2MQTT

1. Install the kit’s `c01z.mjs` as an [external converter](https://www.zigbee2mqtt.io/advanced/more/external_converters.html).
2. On the [OTA page](https://www.zigbee2mqtt.io/guide/usage/ota_updates.html), select the controller and upload the generated `.zigbee` file.
3. Keep the controller powered until the update and restart finish.

<details>
<summary>Use an MQTT request instead</summary>

Copy the personalized image to a path visible to the Zigbee2MQTT service. Place this index alongside it, adjusting the path and address.

```json
[{
  "manufacturerCode": 4417,
  "imageType": 54179,
  "fileVersion": 116,
  "fileSize": 163118,
  "url": "/data/ota/c01z-0.6.1-end-device-0011223344556677.zigbee"
}]
```

Publish the following payload to `zigbee2mqtt/bridge/request/device/ota_update/check`. Once the response confirms the intended local source and an available update, send the same payload to `zigbee2mqtt/bridge/request/device/ota_update/update`.

```json
{"id":"0x0011223344556677","url":"/data/ota/c01z-index.json"}
```

</details>

## After restart

When the device page shows **OpenC01Z-0.6.1**, installation is complete.

[Optional settings and diagnostics](docs/USAGE.md) · [Troubleshooting](docs/USAGE.md#after-an-update)
