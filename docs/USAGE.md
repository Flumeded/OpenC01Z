# Using OpenC01Z

The strip works with the default settings. Open its device page in Zigbee2MQTT to change how it behaves.

[Brightness](#day-and-night-brightness) · [Countdown](#countdown) · [Connectivity](#connect-directly-to-the-coordinator) · [Troubleshooting](#after-an-update) · [Diagnostics](#diagnostics)

## Day and night brightness

Enable **Day night brightness** to choose the starting level by local time.

| Time | Brightness on a plain On or Toggle to On |
| --- | --- |
| Midnight to 07:00 | 30% |
| 07:00 to midnight | 70% |

If you turn the brightness up to 100% while cooking, it stays there until you change it or switch the strip off. The next plain On uses the preset again. Scenes and commands that specify brightness use their own levels. In Home Assistant, omit the brightness field to use the preset.

This option defaults to off and survives a power cut. The controller gets local time from the coordinator every 15 minutes. Until the first reply it uses 30% and retries every minute. If the schedule is off by an hour, check the coordinator host’s time zone.

## Light behavior

| Setting | What it does |
| --- | --- |
| Power-on behavior | The strip starts off by default when power returns. A cold start takes about two seconds. |
| Night minimum | Sets the PWM duty at the lowest nonzero brightness, from 0.1% to 10%. |
| PWM frequency | Selects 500, 1000 or 2000 Hz. |

The brightness percentages represent Zigbee levels. At level 111 the default curve produces about 22% PWM duty. With day/night brightness disabled, normal light commands use the configured Zigbee2MQTT transition.

The controller supports eight groups and eight scenes shared across those groups. Off With Effect supports the three Delayed All Off variants and Dying Light. Recall Global Scene restores the saved light state until the next reboot.

## Countdown

Set **Countdown** in seconds to switch the strip once. For example, set it to `600` while the strip is on to turn it off in ten minutes. If the strip is off when the timer expires, it turns on. The timer runs locally even when the coordinator is offline.

- Set 1–86,400 seconds to start or replace a timer. Refresh the value to see the seconds remaining.
- Zero, ordinary On, Off or Toggle commands and a power cut cancel the timer.
- Move to Level with On/Off cancels it when the target is zero or the command turns on a dark strip.
- Scenes, Identify, continuous Move and Off With Effect keep the timer running.

## Connect directly to the coordinator

OpenC01Z runs as a powered Zigbee end device. By default it can connect through a nearby router. If that router frequently loses power and the coordinator is within direct radio range, enable **Coordinator only**.

A successful trial shows **Coordinator only** enabled and **Parent address** equal to `0`. The setting survives a reboot. If the three-minute trial expires, automatic parent selection resumes. Reconnecting may take a little longer. Disable the option while connected to allow a router again.

## After an update

If the device page still shows the old model, make sure the kit’s converter is installed, then retry the interview and reconfigure the device in Zigbee2MQTT. The Basic cluster keeps the identifiers `C01Z-Dev` and `Local` for compatibility. For OpenC01Z 0.6.1, the OTA cluster on endpoint 1 reports `currentFileVersion` **116**.

If the controller stays offline after a normal power cycle, see [wired recovery](../HARDWARE.md#restore-the-factory-application-over-the-wire).

## Diagnostics

### Read the last outage

Refresh **Last outage** to see the last lighting command the controller received, its PWM output, the parent address and whether the link recovered. Times are milliseconds since boot. The PWM compare value divided by the period gives the programmed duty cycle. The enable flag tells you whether that output was active.

The controller saves the start of an outage and its confirmed recovery. It combines repeated incidents within ten minutes to limit flash writes. After a failed report or reconnection, the strip reports its current state and brightness. It cannot replay a command it never received.

### Decode a trace

From the extracted kit, replace `HEX` with the value of **Command trace**.

```sh
python3 decode_log.py --timeline HEX
```

For a direct connection trial, read cluster `0xfc10`, attribute `0x0010` on endpoint 1. Pass that hex value to the decoder before the next trial or reboot.

```sh
python3 decode_log.py --parent-trial HEX
```

The trace includes coordinator beacons, signal quality, rejoin status and probe count. A direct trial can accept a beacon below the usual LQI threshold of 69. The controller saves the setting only after a secure rejoin and a matching coordinator reply.
