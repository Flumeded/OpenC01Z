// Follow a running countdown and a saved scene across a stock Basic reset.
// @category C01Z
import java.util.Arrays;

public class C01ZBasicResetState extends C01ZDimmer {
    private static final int SCENE = 11, SCENE_RECORD = 0x824;

    private void sceneMembership() throws Exception {
        cluster = 5;
        indicate(0x11, 6, 0, 0);
        response(6, 0, 31, 0, 0, 1, SCENE);
    }

    private void recallSavedLevel() throws Exception {
        sceneMembership();
        indicate(0x11, 5, 0, 0, SCENE);
        advance(1200);
        equal("scene OnOff", stackAttribute(6, 0, 1), 1);
        equal("scene brightness", stackAttribute(8, 0, 1), 127);
        equal("scene PWM", read(0x8007a4, 2), 24000);
    }

    private void trial(int command, boolean startsOn) throws Exception {
        nv.clear();
        fresh();
        indicate(0x11, 4, 127, 0, 0);
        advance(800);
        cluster = 5;
        indicate(0x11, 4, 0, 0, SCENE);
        response(4, 0, 0, 0, SCENE);
        sceneMembership();
        byte[] saved = nv.get(SCENE_RECORD).clone();

        cluster = 8;
        indicate(0x11, 4, 192, 0, 0);
        advance(800);
        if (!startsOn) { onOff(0); advance(800); }
        cluster = 6;
        indicate(0x11, 0xf0, 2, 0, 0, 0);
        advance(600);
        if (command >= 0) {
            cluster = 0;
            int frame = prepareIndication(2, 0x1234, 0x11, command);
            callUntil(0x3f754, 0x10b3c, frame);
            resumeUntil(RETURN);
        }
        equal("countdown at 600 ms", read(0x847c18, 4), 2);
        equal("OnOff at 600 ms", stackAttribute(6, 0, 1), startsOn ? 1 : 0);
        if (!Arrays.equals(saved, nv.get(SCENE_RECORD)))
            throw new IllegalStateException("saved scene table changed");
        sceneMembership();
        advance(1200);
        equal("countdown at 1800 ms", read(0x847c18, 4), 1);
        equal("OnOff before expiry", stackAttribute(6, 0, 1), startsOn ? 1 : 0);
        advance(500);
        equal("countdown at 2300 ms", read(0x847c18, 4), 0);
        equal("OnOff after expiry", stackAttribute(6, 0, 1), startsOn ? 0 : 1);
        advance(800);
        equal("PWM after expiry", read(0x8007a4, 2), startsOn ? 0 : 36288);
        recallSavedLevel();
        fresh(); // New CPU and RAM, retaining the saved scene table.
        recallSavedLevel();
    }

    @Override public void run() throws Exception {
        try {
            for (int command : new int[]{-1, 0, 0xf0}) {
                trial(command, true);
                trial(command, false);
            }
            println("PASS factory Basic reset countdown and scene");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
