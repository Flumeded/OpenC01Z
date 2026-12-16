// Replay vendor light commands sent to the single-white factory endpoint.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZSwitchSettings extends C01ZZclFixture {
    @Override protected int clusterId() { return 0x0300; }

    private void checkReport(int queueDepth, int attribute, int type, int... expectedValue) throws Exception {
        int queue = read(0x847fc0, 4);
        equal("queued unicast reports", call(0x30ef0, queue), queueDepth);
        int report = call(0x30edc, queue);
        int reportSequence = read(report + 4, 1);
        equal("unicast report delay", read(report, 2), 0);
        outboundFrame = null;
        call(0x260bc, 4); // Run the registered queue service.
        if (outboundFrame == null) throw new IllegalStateException("missing outgoing report");
        equal("report frame control", outboundFrame[0] & 255, 0x18);
        equal("report sequence", outboundFrame[1] & 255, reportSequence);
        equal("report command", outboundFrame[2] & 255, 0x0a);
        equal("report cluster", outboundCluster, clusterId());
        equal("report size", outboundFrame.length, expectedValue.length + 6);
        equal("report attribute low byte", outboundFrame[3] & 255, attribute & 255);
        equal("report attribute high byte", outboundFrame[4] & 255, attribute >>> 8);
        equal("report type", outboundFrame[5] & 255, type);
        for (int i = 0; i < expectedValue.length; i++)
            equal("report value byte " + i, outboundFrame[6 + i] & 255, expectedValue[i]);
        equal("one report consumed", call(0x30ef0, queue), queueDepth - 1);
    }

    private void unsupportedRead(int attribute) throws Exception {
        indicate(0x10, 0, attribute & 255, attribute >>> 8);
        response(1, attribute & 255, attribute >>> 8, 0x86);
    }

    private void switchTimes() throws Exception {
        unsupportedRead(0xf00e);
        indicate(0x11, 0xfb, 0, 0, 2, 0xbc, 0, 1, 0x2c);
        equal("On duration", read(0x842776, 2), 700);
        equal("Off duration", read(0x84277a, 2), 300);
        checkReport(1, 0xf00e, 0x48, 7, 0, 0, 2, 0xbc, 0, 1, 0x2c);
    }

    private void doNotDisturb() throws Exception {
        unsupportedRead(0xf00d);
        for (int value : new int[]{1, 0}) {
            indicate(0x11, 0xfa, value);
            equal("live do-not-disturb flag", read(0x847cac, 1), value);
            checkReport(1, 0xf00d, 0x10, value);
        }
    }

    private void powerOnBrightness() throws Exception {
        unsupportedRead(0xf00c);
        indicate(0x11, 0xf9, 0, 2, 0, 0, 0, 0, 0, 0, 1, 164, 0, 0);
        equal("custom power-on policy", read(0x847cb0, 1), 2);
        equal("custom white level", read(0x847cb8, 2), 420);
        checkReport(1, 0xf00c, 0x48, 12, 0, 2, 0, 0, 0, 0, 0, 0, 1, 164, 0, 0);
    }

    private void replacePendingReport() throws Exception {
        indicate(0x11, 0xfa, 1);
        indicate(0x11, 0xfb, 0, 0, 0, 250, 0, 1, 244);
        equal("second On duration", read(0x842776, 2), 250);
        equal("second Off duration", read(0x84277a, 2), 500);
        indicate(0x11, 0xfa, 0);
        equal("latest do-not-disturb flag", read(0x847cac, 1), 0);
        checkReport(2, 0xf00e, 0x48, 7, 0, 0, 0, 250, 0, 1, 244);
        checkReport(1, 0xf00d, 0x10, 0);
        unsupportedRead(0xf00d);
        unsupportedRead(0xf00e);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            startup("c", 0);
            call(0x250bc);
            callUntil(0x253f6, 0x25400);
            switchTimes();
            doNotDisturb();
            powerOnBrightness();
            replacePendingReport();
            println("PASS factory switch settings");
        } finally { cpu.dispose(); }
    }
}
