"""Relink the SDK runtime at its factory 101 addresses and compare complete sections."""
from pathlib import Path
import argparse
import os
import platform
import struct
import subprocess
import tempfile

from verify_assembly import assemble

ROOT = Path(__file__).resolve().parents[2]
DEPS = ROOT / "firmware/.deps"
SDK = ROOT / "firmware/telink_zigbee_sdk"
MEMBERS = """
adddf3 addsf3 divdf3 divsf3 eqdf2 eqsf2 extendsfdf2 fixdfsi fixsfsi fixunsdfsi
fixunssfsi floatsidf floatsisf floatunsidf floatunsisf gedf2 gesf2 ledf2 lesf2
muldf3 mulsf3 subdf3 subsf3 tc32 truncdfsf2
""".split()
TEXT_ADDRESS = 0xA918
TABLE_ADDRESS = 0x57D5C
FACTORY_OFFSET = 0x8000


def check_light_conversions(run, work, image):
    from replay_factory import replay

    conversions = [
        (0xdb04, "zigbee_hue_to_degrees"),
        (0xdb48, "zigbee_saturation_to_internal"),
        (0xdb8c, "degrees_to_zigbee_hue"),
        (0xdbc4, "internal_saturation_to_zigbee"),
        (0xdbfc, "zigbee_level_to_internal"),
        (0xdc40, "internal_level_to_zigbee"),
        (0xdc74, "mireds_to_white_temperature_level"),
        (0xdcc0, "white_temperature_level_to_mireds"),
        (0xdd18, "directed_hue_distance"),
        (0xdd58, "select_light_report_mode_and_delay"),
        (0xdd84, "arm_periodic_effect_step_sync"),
        (0xddac, "handle_effect_step_send_result"),
        (0xddd4, "apply_light_state_timer"),
        (0xdddc, "queue_countdown_attribute_report"),
    ]
    end = 0xde54
    boundaries = [address for address, _ in conversions[1:]] + [end]
    helpers = {
        "bounded_stack_random": 0x299f0,
        "arm_light_timer": 0x14b14, "jump_to_effect_row": 0x17dac,
        "apply_stored_light_state": 0x17548, "factory_memset": 0x2d00c,
        "filter_application_send_queues": 0x25738, "enqueue_application_transmission": 0x25910,
        "__adddf3": 0xa918, "__extendsfdf2": 0xbbe0, "__fixunsdfsi": 0xbd2c,
        "__floatsisf": 0xbe60, "__floatunsisf": 0xbf88, "__mulsf3": 0xc8b4, "__subsf3": 0xd180,
    }
    layout = [f"{name} = {address | 1:#x};" for name, address in helpers.items()]
    layout.extend(["effect_sync_active = 0x843772;", "effect_sync_pending = 0x843773;"])
    layout.append("SECTIONS {")
    for (addr, name), limit in zip(conversions, boundaries):
        layout.append(f".{name} {addr:#x} : {{ KEEP(*(.text.{name})) }}")
        # The hue function ends at 0xdd55. A halfword aligns the following routine.
        size = 0x3e if name == "directed_hue_distance" else limit - addr
        layout.append(f'ASSERT(SIZEOF(.{name}) == {size}, "{name} section size")')
    layout.append("/DISCARD/ : { *(*) } }")
    (work / "conversions.ld").write_text("\n".join(layout))
    source = ROOT / "analysis/recovered/application/light_conversions.c"
    run("gcc", "-Os", "-std=gnu99", "-ffunction-sections", "-c", source, "-o", "conversions.o")
    callbacks = source.with_name("light_callbacks.c")
    run("gcc", "-O2", "-std=gnu99", "-ffunction-sections", "-c", callbacks, "-o", "callbacks.o")
    run("ld", "-T", "conversions.ld", "-o", "conversions.elf", "conversions.o", "callbacks.o")
    run("objcopy", "-O", "binary", "conversions.elf", "conversions.bin")
    rebuilt = (work / "conversions.bin").read_bytes()
    start = conversions[0][0]
    if len(rebuilt) != end - start:
        raise ValueError("reconstructed conversion span differs from the factory layout")

    exact = set()
    for (addr, name), limit in zip(conversions, boundaries):
        if rebuilt[addr-start:limit-start] == image[addr-FACTORY_OFFSET:limit-FACTORY_OFFSET]:
            exact.add(name)
    required = {"degrees_to_zigbee_hue", "internal_saturation_to_zigbee",
                "internal_level_to_zigbee", "white_temperature_level_to_mireds",
                "select_light_report_mode_and_delay", "arm_periodic_effect_step_sync",
                "handle_effect_step_send_result", "apply_light_state_timer"}
    if not required.issubset(exact):
        raise ValueError(f"factory byte matches lost: {sorted(required - exact)}")
    print(f"{len(exact)} exact lighting sections: {', '.join(sorted(exact))}", flush=True)
    candidate = bytearray(image)
    candidate[start-FACTORY_OFFSET:end-FACTORY_OFFSET] = rebuilt
    for label, application in (("original ROM", image), ("reconstructed C", candidate)):
        print(f"Checking lighting replay against {label}", flush=True)
        replay("C01ZLightLevels.java", "PASS factory light levels", application_image=application)
        replay("C01ZCountdown.java", "PASS factory countdown", application_image=application)


def check_light_schedules(run, work, image):
    from replay_factory import replay

    rows = [(0xdf84, "wake_row_3"), (0xdfc0, "wake_row_2"), (0xdff8, "wake_row_1"),
            (0xe030, "wake_row_0"), (0xe068, "dim_row_3"), (0xe0a4, "dim_row_2"),
            (0xe0dc, "dim_row_1"), (0xe114, "dim_row_0")]
    end = 0xe14c
    helpers = {
        "read_light_onoff_state": 0x16bac, "cancel_scheduled_dim_ramp": 0x1c4c8,
        "cancel_scheduled_wake_hold_and_ramp": 0x1cc10, "cancel_scheduled_wake_hold": 0x1cb94,
        "start_dim_schedule_row": 0x1c454, "start_wake_schedule_row": 0x1cba0,
    }
    layout = [f"{name} = {address | 1:#x};" for name, address in helpers.items()]
    layout += ["dim_schedule = 0x843e6c;", "wake_schedule = 0x843f08;", "SECTIONS {"]
    limits = [address for address, _ in rows[1:]] + [end]
    for (address, name), limit in zip(rows, limits):
        layout.append(f".{name} {address:#x} : {{ KEEP(*(.text.{name})) }}")
        layout.append(f'ASSERT(SIZEOF(.{name}) == {limit - address}, "{name} section size")')
    layout.append("/DISCARD/ : { *(*) } }")
    (work / "rows.ld").write_text("\n".join(layout))
    source = ROOT / "analysis/recovered/application/light_schedules.c"
    run("gcc", "-O2", "-std=gnu99", "-ffunction-sections", "-c", source, "-o", "rows.o")
    run("ld", "-T", "rows.ld", "-o", "rows.elf", "rows.o")
    run("objcopy", "-O", "binary", "rows.elf", "rows.bin")
    rebuilt = (work / "rows.bin").read_bytes()
    start = rows[0][0]
    if len(rebuilt) != end - start:
        raise ValueError("schedule callback block length differs from factory")
    for (address, name), limit in zip(rows, limits):
        if rebuilt[address-start:limit-start] != image[address-FACTORY_OFFSET:limit-FACTORY_OFFSET]:
            raise ValueError(f"{name} differs from factory at {address:#x}")
    print(f"{len(rows)} exact schedule callbacks ({len(rebuilt)} bytes)", flush=True)
    replay("C01ZLightSchedules.java", "PASS factory local lighting schedules")


def check(light_conversions=False, light_schedules=False):
    archive = SDK / "tl_zigbee_sdk/platform/tc32/libsoft-fp.a"
    image = assemble("application")
    runner = []
    env = os.environ.copy()
    if platform.system() == "Darwin":
        runner = [DEPS / "blink", "-jm"]
        env.update(LD_BIND_NOW="1", BLINK_OVERLAYS=str(DEPS / "linux") + ":",
                   MALLOC_MMAP_THRESHOLD_="0")
    with tempfile.TemporaryDirectory() as tmp:
        work = Path(tmp)

        def run(tool, *args, capture=False):
            return subprocess.run([*runner, DEPS / "tc32/bin" / ("tc32-elf-" + tool), *args],
                           cwd=work, env=env, check=True, stdout=subprocess.PIPE if capture else None, text=True)

        if light_conversions:
            check_light_conversions(run, work, image)
            return
        if light_schedules:
            check_light_schedules(run, work, image)
            return

        objects = [member + ".o" for member in MEMBERS]
        run("ar", "x", archive, *objects)
        # Tagged TC32 entry points for the external unsigned division routines.
        (work / "layout.ld").write_text(
            "__udivsi3 = 0x997d; __umodsi3 = 0x9979;\n"
            f"SECTIONS {{ .text {TEXT_ADDRESS:#x} : {{ *(.text) }}\n"
            f".rodata {TABLE_ADDRESS:#x} : {{ *(.rodata) }} }}\n")
        run("ld", "-T", "layout.ld", "-o", "runtime.elf", *objects)
        for section, address, end in ((".text", TEXT_ADDRESS, 0xD684),
                                      (".rodata", TABLE_ADDRESS, 0x57E5C)):
            run("objcopy", "-j", section, "-O", "binary", "runtime.elf", "section.bin")
            actual = (work / "section.bin").read_bytes()
            expected = image[address - FACTORY_OFFSET:end - FACTORY_OFFSET]
            if len(actual) != end - address or actual != expected:
                raise ValueError(f"{section} at {address:#x} differs from the verified listing")
            print(f"{section} {address:#x}..{end:#x} matches ({len(actual):,} bytes)")

        symbol_table = run("objdump", "-t", "runtime.elf", capture=True).stdout
        runtime_functions = []
        for line in symbol_table.splitlines():
            fields = line.split()
            if len(fields) == 6 and fields[2:4] == ["F", ".text"]:
                runtime_functions.append(int(fields[0], 16) & ~1)
        if not runtime_functions:
            raise ValueError("no function symbols in the verified runtime text")
        print(f"{len(set(runtime_functions))} distinct runtime entries across {len(runtime_functions)} function symbols")

        # Recreate the power wrapper's four immediate errno assignments at their
        # factory call sites. Keep the separate linker veneer comparison explicit.
        (work / "errno.c").write_text(
            "#include <errno.h>\n"
            "void domain(void) { errno = EDOM; }\n"
            "void range(void) { errno = ERANGE; }\n")
        run("gcc", "-Os", "-ffunction-sections", "-c", "errno.c", "-o", "errno.o")
        veneer = 0x366a8
        for name, call_pc in (("domain", 0x9cc8), ("domain", 0x9cd2),
                              ("range", 0x9d4a), ("range", 0x9da2)):
            (work / "errno.ld").write_text(
                f"__errno = {veneer | 1:#x};\n"
                f"SECTIONS {{ .probe {call_pc - 2:#x} : SUBALIGN(2) "
                f"{{ *(.text.{name}) }} /DISCARD/ : {{ *(*) }} }}\n")
            run("ld", "-T", "errno.ld", "errno.o", "-o", "errno.elf")
            run("objcopy", "-j", ".probe", "-O", "binary", "errno.elf", "errno.bin")
            body = (work / "errno.bin").read_bytes()
            offset = call_pc - FACTORY_OFFSET
            if len(body) != 12 or body[2:10] != image[offset:offset + 8]:
                raise ValueError(f"errno assignment at {call_pc:#x} differs")
        # GNU BFD's historical elf32_arm_stub_long_branch_v4t_thumb_arm layout.
        # Its fourth word is a relocated literal, distinct from the instructions.
        offset = veneer - FACTORY_OFFSET
        if struct.unpack_from("<HHII", image, offset) != (0x4778, 0x46c0, 0xe51ff004, 0x847a84):
            raise ValueError("math error veneer or its destination differs")
        print("Four errno call/store sequences and the 12-byte branch veneer match")

        radio = SDK / "tl_zigbee_sdk/platform/lib/libdrivers_b85.a"
        run("ar", "x", radio, "rf_drv.o", "pm.o")
        (work / "wake.ld").write_text(
            "analog_read = 0x658d; analog_write = 0x65cd;\n"
            "SECTIONS { .wake 0x6524 : { *(.text.cpu_set_gpio_wakeup) }\n"
            "/DISCARD/ : { *(*) } }\n")
        run("ld", "-T", "wake.ld", "-o", "wake.elf", "pm.o")
        run("objcopy", "-j", ".wake", "-O", "binary", "wake.elf", "wake.bin")
        boot = assemble("boot")
        if (work / "wake.bin").read_bytes() != boot[0x6524:0x658c]:
            raise ValueError("boot GPIO wake section differs from the linked SDK driver")
        print("Boot GPIO wake configuration matches the SDK driver (104 bytes)")
        (work / "radio.ld").write_text(
            "g_RFRxPingpongEn = 0x84d2dc;\n"
            "SECTIONS { .power 0x321a0 : { *(.text.rf_set_power_level) }\n"
            ".rx 0x32214 : { *(.text.rf_rx_cfg) }\n"
            ".levels 0x5a200 : { *(.rodata.rf_power_Level_list) }\n"
            "/DISCARD/ : { *(*) } }\n")
        run("ld", "-T", "radio.ld", "-o", "radio.elf", "rf_drv.o")
        for section, address, size in ((".power", 0x321a0, 88), (".rx", 0x32214, 40),
                                       (".levels", 0x5a200, 60)):
            run("objcopy", "-j", section, "-O", "binary", "radio.elf", "section.bin")
            start = address - FACTORY_OFFSET
            if (work / "section.bin").read_bytes() != image[start:start + size]:
                raise ValueError(f"RF driver {section} differs from the verified listing")
        print("RF power setter, RX setup and all 60 power indices match (188 bytes)")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--light-conversions", action="store_true", help="Compile and replay reconstructed lighting routines")
    group.add_argument("--light-schedules", action="store_true", help="Compile and replay reconstructed wake and dim callbacks")
    args = parser.parse_args()
    check(args.light_conversions, args.light_schedules)
