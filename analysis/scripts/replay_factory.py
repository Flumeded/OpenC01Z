"""Run a C01Z factory machine-code fixture in a temporary Ghidra project."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile

from verify_assembly import assemble

def replay(script, message, *catalogs, boot=False, inputs=(), application_image=None):
    scripts = Path(__file__).resolve().parent
    image = bytearray(0x890000)
    app = assemble("application") if application_image is None else application_image
    if boot:
        loader = assemble("boot")
        image[:len(loader)] = loader
        image[0x8000:0x8000 + len(app)] = app
    else:
        # Mirror the two application ROM mappings and initialized RAM.
        image[:0x1970] = app[:0x1970]
        image[0x9970:0x8000 + len(app)] = app[0x1970:]
        image[0x842400:0x84356c] = app[0x52468:0x535d4]
    headless = Path(os.environ["GHIDRA_INSTALL_DIR"]) / "support/analyzeHeadless"
    with tempfile.TemporaryDirectory() as d:
        work = Path(d)
        source = work / "replay"
        source.write_bytes(image)
        script_args = [work / name for name in catalogs]
        script_args.extend(scripts.parent / "recovered" / name for name in inputs)
        result = subprocess.run([headless, work, "factory", "-import", source, "-loader",
                                 "BinaryLoader", "-processor", "Telink_TC32:LE:16:default",
                                 "-noanalysis", "-scriptPath", scripts, "-postScript",
                                 script, *script_args, "-deleteProject"],
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        if result.returncode or f"{script}> {message}" not in result.stdout:
            raise RuntimeError(result.stdout[-6000:])
        for catalog in catalogs:
            output = (work / catalog).read_bytes()
            if output != (scripts.parent / "recovered" / catalog).read_bytes():
                raise ValueError(f"Factory replay differs from {catalog}")
    print(message)


if __name__ == "__main__":
    cases = {
        "periodic-discovery": ("C01ZPeriodicDiscovery.java", "PASS factory periodic many-to-one discovery"),
        "flash-pages": ("C01ZFlashPages.java", "PASS factory flash page boundaries"),
        "suspend": ("C01ZSuspend.java", "PASS factory suspend and flash wake"),
        "frame-observer": ("C01ZFrameObserver.java", "PASS factory deferred frame observer"),
        "clock-capture": ("C01ZClockCapture.java", "PASS factory clock capture"),
        "radio-retune": ("C01ZRadioRetune.java", "PASS factory radio retune and orphan scan"),
        "radio-startup": ("C01ZRadioStartup.java", "PASS factory oscillator and radio startup"),
        "flash-identity": ("C01ZFlashIdentity.java", "PASS factory flash identity and address selection"),
        "startup-deadline": ("C01ZStartupDeadline.java", "PASS factory seven-day application deadline"),
        "basic-identity": ("C01ZBasicIdentity.java", "PASS factory Basic identity selection"),
        "basic-reset-state": ("C01ZBasicResetState.java", "PASS factory Basic reset countdown and scene"),
        "basic-defaults": ("C01ZBasicDefaults.java", "PASS factory Basic light settings reset"),
        "main-loop": ("C01ZMainLoop.java", "PASS factory application watchdog and idle loop"),
        "saved-returns": ("C01ZSavedReturns.java", "PASS factory saved return addresses"),
        "cycle-window": ("C01ZCycleWindow.java", "PASS factory repeating on/off window"),
        "random-window": ("C01ZRandomWindow.java", "PASS factory randomized lighting window"),
        "vendor-light": ("C01ZVendorLight.java", "PASS factory vendor light reports"),
        "daily-light": ("C01ZDailyLight.java", "PASS factory daily lighting overrides"),
        "light-schedules": ("C01ZLightSchedules.java", "PASS factory local lighting schedules"),
        "time-sync": ("C01ZTimeSync.java", "PASS factory time synchronization and journal timestamps"),
        "zcl-foundation": ("C01ZZclFoundation.java", "PASS factory ZCL attribute requests and reporting readback"),
        "reporting-defaults": ("C01ZReportingDefaults.java", "PASS factory reporting defaults"),
        "attribute-reports": ("C01ZAttributeReports.java", "PASS factory attribute reporting"),
        "network-status": ("C01ZNetworkStatus.java", "PASS factory network status, journal and persisted records"),
        "event-journal": ("C01ZEventJournal.java", "PASS factory event journal and batch confirmation"),
        "application-heap": ("C01ZApplicationHeap.java", "PASS factory application heap and OnOff report lifetime"),
        "diagnostic-buffers": ("C01ZDiagnosticBuffers.java", "PASS factory diagnostic buffers and maintenance"),
        "event-buffers": ("C01ZEventBuffers.java", "PASS factory event buffers and ZCL report allocation"),
        "xy-command": ("C01ZColorCommand.java", "PASS factory XY command and scene temperature"),
        "frame-counter": ("C01ZFrameCounter.java", "PASS factory frame counter restart and bank rollover"),
        "nv-replace": ("C01ZNvReplace.java", "PASS factory NV checkpoint replacement and sector rollover"),
        "ota-checkpoint": ("C01ZOtaCheckpoint.java", "PASS factory OTA checkpoint persistence and resume"),
        "ota-wait": ("C01ZOtaWait.java", "PASS factory OTA server waits and upgrade countdowns"),
        "ota-transfer": ("C01ZOtaTransfer.java", "PASS factory OTA block requests and retry limit"),
        "effect-player": ("C01ZEffects.java", "PASS factory effect playback"),
        "color-math": ("C01ZColorMath.java", "PASS factory RGB calibration and color arithmetic"),
        "color-output": ("C01ZColorOutput.java", "PASS factory color output"),
        "profile-loading": ("C01ZProfileLoading.java", "PASS factory board profile selection and retry"),
        "profile-getters": ("C01ZProfileGetters.java", "PASS factory profile getters"),
        "app-reset": ("C01ZApplicationReset.java", "PASS factory application reset and IRQ"),
        "boot-startup": ("C01ZBootStartup.java", "PASS factory boot startup"),
        "green-power": ("C01ZGreenPower.java", "PASS factory Green Power queue and aliases"),
        "association": ("C01ZAssociation.java", "PASS factory association"),
        "channel-scan": ("C01ZChannelScan.java", "PASS factory channel scan"),
        "radio-timing": ("C01ZRadioTiming.java", "PASS factory radio assessment and deadlines"),
        "radio-rx": ("C01ZRadioReceive.java", "PASS factory radio receive interrupt"),
        "radio-power": ("C01ZRadioPower.java", "PASS factory radio power selection"),
        "routing": ("C01ZRoutingTable.java", "PASS factory routing table"),
        "broadcast-cache": ("C01ZBroadcastCache.java", "PASS factory network broadcast tracking"),
        "broadcast-retries": ("C01ZBroadcastRetries.java", "PASS factory broadcast relay timers"),
        "indirect-data": ("C01ZIndirectData.java", "PASS factory indirect MAC delivery"),
        "beacon-response": ("C01ZBeaconResponse.java", "PASS factory beacon response"),
        "discovery-table": ("C01ZDiscoveryTable.java", "PASS factory discovery table"),
        "mac-attributes": ("C01ZMacAttributes.java", "PASS factory MAC start and attribute readback"),
        "parent-poll": ("C01ZParentPoll.java", "PASS factory parent polling"),
        "neighbor-restore": ("C01ZNeighborRestore.java", "PASS factory saved neighbor restoration"),
        "binding-table": ("C01ZBindingTable.java", "PASS factory binding table and neighbor cleanup"),
        "finding-binding": ("C01ZFindingBinding.java", "PASS factory finding and binding"),
        "end-device-binding": ("C01ZEndDeviceBinding.java", "PASS factory end-device binding"),
        "announcements": ("C01ZAnnouncements.java", "PASS factory announcements", "zdo-requests.tsv"),
        "rejoin": ("C01ZRejoin.java", "PASS factory rejoin"),
        "aps-delivery": ("C01ZApsDelivery.java", "PASS factory APS delivery"),
        "route-status": ("C01ZRouteStatus.java", "PASS factory route status"),
        "link-loss": ("C01ZLinkLoss.java", "PASS factory link loss"),
        "switch-settings": ("C01ZSwitchSettings.java", "PASS factory switch settings"),
        "white-temperature": ("C01ZWhiteTemperature.java", "PASS factory single-white temperature commands"),
        "integer-math": ("C01ZIntegerMath.java", "PASS factory integer and modular arithmetic"),
        "ccm": ("C01ZCcm.java", "PASS factory CCM and Green Power vectors"),
        "number-formats": ("C01ZNumberFormats.java", "PASS factory number formats"),
        "dimmer": ("C01ZDimmer.java", "PASS factory dimmer commands"),
        "low-level-steps": ("C01ZLowLevelSteps.java", "PASS factory low-level steps"),
        "pairing-commands": ("C01ZPairingCommands.java", "PASS factory commands during pairing indication"),
        "pairing-light": ("C01ZPairingLight.java", "PASS factory pairing light"),
        "lighting": ("C01ZLightLevels.java", "PASS factory light levels"),
        "uart": ("C01ZUart.java", "PASS factory UART DMA callback"),
        "gpio-edges": ("C01ZGpioEdges.java", "PASS factory GPIO interrupt slots"),
        "supply-voltage": ("C01ZSupplyVoltage.java", "PASS factory supply voltage and startup threshold"),
        "status-reports": ("C01ZStatusReports.java", "PASS factory status reports and ZLL setting"),
        "light-test": ("C01ZLightTest.java", "PASS factory light test and retained stage"),
        "profile-pwm": ("C01ZProfilePwm.java", "PASS factory board PWM and digital outputs"),
        "serial-light": ("C01ZSerialLightDrivers.java", "PASS factory serial light output"),
        "panel-inputs": ("C01ZPanelInputs.java", "PASS factory panel input scanner"),
        "aps-fragments": ("C01ZApsFragments.java", "PASS factory APS fragment transfer"),
        "touchlink-scan": ("C01ZTouchlinkScan.java", "PASS factory Touchlink scan timing"),
        "commissioning": ("C01ZCommissioning.java", "PASS factory commissioning"),
        "countdown-dimming": ("C01ZCountdownDimming.java", "PASS countdown and dimmer interaction"),
        "countdown": ("C01ZCountdown.java", "PASS factory countdown"),
        "repeat-off": ("C01ZRepeatedOff.java", "PASS factory repeated Off timing"),
        "preselected-power": ("C01ZPreselectedPower.java", "PASS factory preselected level across power loss"),
        "power": ("C01ZPower.java", "PASS factory power-on memory"),
        "primitives": ("C01ZPrimitives.java", "PASS factory protocol primitives"),
        "deferred": ("C01ZDeferred.java", "PASS factory deferred callbacks"),
        "groups": ("C01ZGroups.java", "PASS factory groups"),
        "scene-fade": ("C01ZSceneFade.java", "PASS factory scene fade times"),
        "scene-countdown": ("C01ZSceneCountdown.java", "PASS factory scene countdown"),
        "scenes": ("C01ZScenes.java", "PASS factory scenes"),
        "endpoints": ("C01ZEndpoints.java", "PASS factory endpoints",
                      "endpoint-attributes.tsv", "cluster-handlers.tsv"),
        "timer-deadlines": ("C01ZTimerDeadlines.java", "PASS factory timer deadline windows"),
        "scheduler": ("C01ZScheduler.java", "PASS factory scheduler"),
    }
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("case", choices=cases)
    case = parser.parse_args().case
    inputs = {"profile-getters": ("profile-getters.tsv",),
              "status-reports": ("profile-fields.tsv",),
              "light-test": ("profile-fields.tsv",),
              "profile-pwm": ("profile-fields.tsv",),
              "profile-loading": ("profile-fields.tsv",),
              "repeat-off": ("profile-fields.tsv",),
              "preselected-power": ("profile-fields.tsv",),
              "panel-inputs": ("profile-fields.tsv",)}.get(case, ())
    replay(*cases[case], boot=(case == "boot-startup"), inputs=inputs)
