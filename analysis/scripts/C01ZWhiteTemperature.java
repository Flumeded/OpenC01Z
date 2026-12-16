// Trace Color Control commands against the factory single-white PWM output.
// @category C01Z
public class C01ZWhiteTemperature extends C01ZDimmer {
    private void whitePwmDuringTemperatureCommands() throws Exception {
        fresh();
        indicate(0x11, 4, 127, 0, 0);
        advance(1000);
        expect("white at half brightness", 1, 500, 500, 127);
        cluster = 0x0300;
        int[][] commands = {
            {0x0a, 200, 0, 7, 0},
            {0x4b, 1, 25, 0, 200, 0, 0x90, 1},
            {0x4c, 3, 25, 0, 7, 0, 200, 0, 0x90, 1}
        };
        for (int[] request : commands) {
            indicate(1, request[0], java.util.Arrays.copyOfRange(request, 1, request.length));
            response(0x0b, request[0], 0);
            for (int sample = 0; sample < 200; sample++) {
                advance(5);
                equal("white PWM during temperature command", read(0x8007a4, 2), 24000);
            }
            expect("white level after temperature command", 1, 500, 500, 127);
        }
    }

    private void colorRequestsWhileDark() throws Exception {
        fresh();
        indicate(0x11, 4, 127, 0, 0);
        advance(1000);
        onOff(0);
        advance(1000);
        expect("before color requests", 0, 500, 0, 127);
        cluster = 0x0300;
        int[][] commands = {
            {0, 127, 2, 7, 0, 1, 1},         // Move to Hue.
            {3, 127, 7, 0, 1, 1},            // Move to Saturation.
            {6, 127, 180, 7, 0, 1, 1},       // Move to Hue and Saturation.
            {9, 10, 0, 20, 0, 1, 1}          // Step Color, transition 0x0101.
        };
        for (int[] request : commands) {
            indicate(1, request[0], java.util.Arrays.copyOfRange(request, 1, request.length));
            response(0x0b, request[0], 0);
            for (int sample = 0; sample < 200; sample++) {
                advance(5);
                equal("white output stays dark", read(0x8007a4, 2), 0);
            }
            expect("color request preserved white brightness", 0, 500, 0, 127);
        }
        onOff(1);
        advance(1000);
        expect("On after color requests", 1, 500, 500, 127);
    }

    private void temperatureCommandDuringWhiteFade(boolean stop) throws Exception {
        fresh();
        indicate(0x11, 0, 64, 0, 0);
        advance(700);
        indicate(0x11, 0, 192, 11, 0);
        advance(300);
        expect("white fade before color command", 1, 756, 382, 192);
        cluster = 0x0300;
        int msg = prepareIndication(2, 0x1234, 1, 0x4b, stop ? 0 : 3, 25, 0, 0, 0, 0, 0);
        callUntil(0x3f754, stop ? 0x174cc : 0xf754, msg);
        resumeUntil(RETURN);
        response(0x0b, 0x4b, 0);
        cluster = 8;
        if (stop) {
            expect("temperature Stop captured white fade", 1, 382, 382, 97);
            advance(1500);
            expect("temperature Stop held PWM", 1, 382, 382, 97);
            onOff(0);
            advance(1000);
            expect("Off after temperature Stop", 0, 382, 0, 97);
            onOff(1);
            advance(1000);
            expect("On recalls stopped brightness", 1, 382, 382, 97);
        } else {
            advance(1500);
            expect("temperature Move allowed white fade to finish", 1, 756, 756, 192);
        }
    }

    @Override public void run() throws Exception {
        try {
            whitePwmDuringTemperatureCommands();
            colorRequestsWhileDark();
            temperatureCommandDuringWhiteFade(false);
            temperatureCommandDuringWhiteFade(true);
            println("PASS factory single-white temperature commands");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
