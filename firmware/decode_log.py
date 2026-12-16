"""Decode the hex payload of OpenC01Z attribute 0xfc10/0x0008, oldest event first."""
import argparse


def decode(payload):
    if len(payload) > 32 or len(payload) % 4:
        raise ValueError("expected up to eight 4-byte events")
    names = {6: "On/Off", 8: "Level Control"}
    result = []
    for offset in range(0, len(payload), 4):
        kind, cluster, detail, seq = payload[offset:offset + 4]
        name = names.get(cluster, f"cluster=0x{cluster:02x}")
        if kind == 1:
            result.append(f"{name}: received command 0x{detail:02x}, ZCL TSN={seq}")
        elif kind == 2:
            result.append(f"{name}: report request, status 0x{detail:02x}")
        elif kind == 3:
            status = {0: "SUCCESS", 0xa7: "NO_ACK", 0xa8: "NO_BOUND_DEVICE"}.get(detail, "")
            result.append(f"{name}: APS confirmation, status 0x{detail:02x} {status}, APS counter={seq}")
        elif kind == 4:
            result.append(f"NWK event, status 0x{detail:02x}")
        elif kind == 5:
            result.append(f"ZTU pad {cluster}, level {detail}, edge count {seq}")
        elif kind == 6:
            meanings = {0: "sequence cleared", 1: "first start", 2: "second start",
                        3: "commissioning requested", 4: "powered restart, sequence interrupted", 255: "counter read or write failed"}
            result.append(meanings.get(cluster, f"counter state {cluster}"))
        elif kind in (7, 8):
            stage = "transition started" if kind == 7 else "output settled"
            result.append(f"PWM, {stage}, enabled={cluster}, compare={detail | (seq << 8)}")
        elif kind == 10:
            operations = {1: "probe timed out", 2: "probe submission failed", 3: "route discovery requested",
                          4: "secure rejoin requested", 5: "two-way service verified"}
            field = "misses" if cluster in (1, 5) else "SDK status"
            result.append(f"{operations.get(cluster, 'unknown link event')}, {field}={detail}, ZDO TSN={seq}")
        elif kind == 9:
            result.append(f"commissioning or rejoin state, status 0x{detail:02x}")
        else:
            raise ValueError(f"unknown event type 0x{kind:02x}")
    return result


def decode_timeline(payload):
    if len(payload) > 48 or len(payload) % 8:
        raise ValueError("expected up to six 8-byte events")
    return [f"{int.from_bytes(payload[i:i+4], 'little')} ms  {decode(payload[i+4:i+8])[0]}"
            for i in range(0, len(payload), 8)]


def decode_parent_trial(payload):
    if len(payload) not in (12, 15):
        raise ValueError("expected the 12- or 15-byte QA parent trial attribute (without length prefix)")
    (outcome, seen, routers, other, lqi, flags, insert_status, requests,
     request_status, confirms, confirm_status, probes) = payload[:12]
    outcomes = {0: "never started", 1: "running", 2: "expired", 3: "cancelled", 4: "verified"}
    if outcome not in outcomes:
        raise ValueError("unknown parent trial outcome")
    result = [f"Trial {outcomes[outcome]}",
              f"Candidates observed: coordinator {seen}, other short addresses {routers}, other address modes {other}"]
    if seen:
        result.append(f"Last coordinator candidate: LQI {lqi}, potential parent {bool(flags & 1)}, "
                      f"end-device capacity {bool(flags & 2)}, permit joining {bool(flags & 4)}, "
                      f"SDK table result 0x{insert_status:02x}")
    if len(payload) == 15 and seen:
        result.append(f"Coordinator LQI range {payload[12]}–{payload[13]}, below normal threshold {payload[14]}")
    result.append(f"Rejoin timer submissions: {requests}" +
                  (f", last SDK status 0x{request_status:02x}" if requests else ""))
    result.append(f"Rejoin confirmations: {confirms}" +
                  (f", last stack status 0x{confirm_status:02x}" if confirms else ""))
    result.append(f"Probe requests accepted with parent 0: {probes}")
    return result


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("hex", help="hex octet string value without its length prefix")
    formats = parser.add_mutually_exclusive_group()
    formats.add_argument("--parent-trial", action="store_true", help="0x0010 parent trial evidence (QA build)")
    formats.add_argument("--timeline", action="store_true", help="0x000B timeline with time since boot")
    args = parser.parse_args()
    try:
        decoder = decode_parent_trial if args.parent_trial else decode_timeline if args.timeline else decode
        print("\n".join(decoder(bytes.fromhex(args.hex))) or "Empty log")
    except ValueError as exc:
        parser.error(str(exc))
