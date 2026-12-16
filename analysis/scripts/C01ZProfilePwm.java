// Replay the light driver with the recovered board profile and native GPIO/PWM register writes.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZProfilePwm extends C01ZPanelInputs {
    private static final int PWM4 = 0x8007a4, PHASE4 = 0x800790;
    private static final int B_LATCH = 0x80058b, B_OUTPUT_DISABLE = 0x80058a;
    private static final int PINS = BUFFER + 0x240;

    @Override protected void startLightEngine() throws Exception {
        resumeUntil(0x12f1c);
        equal("PB4 still GPIO before first write", read(0x80058e, 1) & 16, 16);
        equal("PWM channel 4 enabled", read(0x800780, 1) & 16, 16);
        resumeUntil(0x2bf48);
        equal("PWM hook contains only a return", read(0x2bf48, 2), 0x0770);
        equal("return into the logical PWM writer", reg("lr") & ~1, 0x128a0);
        resumeUntil(0x2bf4c);
        equal("selected hardware PWM channel", reg("r0"), 4);
        equal("first compare", reg("r1"), 0);
        equal("first period", reg("r2"), 48000);
        resumeUntil(0x31940);
        equal("first render selects PB4", reg("r0"), 0x110);
        equal("first render selects PWM4 function", reg("r1"), 24);
        equal("period set before mux", read(PWM4 + 2, 2), 48000);
        equal("zero level before mux", read(PWM4, 2), 0);
        super.startLightEngine();
    }

    private void whiteOutput() throws Exception {
        equal("PWM divider", read(0x800782, 1), 1);
        equal("PB4 switched to peripheral during startup", read(0x80058e, 1) & 16, 0);
        equal("PB4 PWM4 mux", read(0x8005ab, 1) & 3, 1);
        for (int level : new int[]{0, 500, 1000, 0}) {
            write(PHASE4, 2, 1234);
            equal("white vector accepted", call(0x12f1c, 0, 0, 0, level, 0), 0);
            equal("PWM4 compare at " + level, read(PWM4, 2), level * 48);
            equal("PWM4 period", read(PWM4 + 2, 2), 48000);
            equal("PWM4 phase reset", read(PHASE4, 2), 0);
        }
    }

    private void digitalOutputs() throws Exception {
        int[] masks = {16, 32, 64}; // ZT3L logical pins 4, 5, 6 are PB4, PB5, PB6.
        int[] low = {0x12c6c, 0x12c94, 0x12d08};
        int[] high = {0x12c80, 0x12ca8, 0x12d1c};
        write(B_OUTPUT_DISABLE, 1, 255);
        write(B_LATCH, 1, 0x82);
        write(PINS, 4, 0x060504);
        equal("three valid digital outputs", call(0x12cbc, PINS), 0);
        equal("outputs enabled", read(B_OUTPUT_DISABLE, 1) & 0x70, 0);
        equal("first two high and third low", read(B_LATCH, 1), 0xb2);
        for (int i = 0; i < masks.length; i++) {
            int initial = read(B_LATCH, 1);
            call(low[i]);
            equal("clear selected latch", read(B_LATCH, 1), initial & ~masks[i]);
            if (i == 0) equal("first latch low", call(0x12d30), 0);
            call(high[i]);
            equal("set selected latch", read(B_LATCH, 1), initial | masks[i]);
            if (i == 0) equal("first latch high", call(0x12d30), 1);
        }
        call(0x12c4c, 5);
        equal("logical clear", read(B_LATCH, 1) & 32, 0);
        call(0x12c5c, 5);
        equal("logical set", read(B_LATCH, 1) & 32, 32);
        write(PINS, 4, 0xff0504);
        write(B_OUTPUT_DISABLE, 1, 255);
        equal("optional third pin omitted", call(0x12cbc, PINS), 0);
        equal("only first two outputs enabled", read(B_OUTPUT_DISABLE, 1) & 0x70, 64);
        equal("initialize PB6 high", call(0x12bc0, 6, 1), 0);
        equal("configured pin is high", read(B_LATCH, 1) & 64, 64);
        equal("initialize PB6 low", call(0x12bc0, 6, 0), 0);
        equal("configured pin is low", read(B_LATCH, 1) & 64, 0);
        write(PINS, 4, 0x06ff04);
        equal("invalid second pin rejected", call(0x12cbc, PINS), 1);
    }

    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            write(0x80058e, 1, 255);
            write(0x8005ab, 1, 255);
            initialize(false);
            whiteOutput();
            digitalOutputs(); // Shared driver helpers, exercised separately from the saved PWM path.
        } finally { cpu.dispose(); }
        println("PASS factory board PWM and digital outputs");
    }
}
