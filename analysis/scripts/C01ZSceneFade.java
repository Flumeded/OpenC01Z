// Compare the stored scene transition and the optional Recall transition at PWM.
// @category C01Z
public class C01ZSceneFade extends C01ZDimmer {
    private static final int PWM = 0x8007a4;
    private int[] trace(int storedTime, int recallTime) throws Exception {
        fresh();
        cluster = 5;
        indicate(0x11, 0x40, 0, 0, 15, storedTime, 0, 0, 6, 0, 1, 1, 8, 0, 1, 127);
        response(0x40, 0, 0, 0, 15);
        indicate(0x11, 0x41, 0, 0, 15);
        equal("Enhanced View command", outboundFrame[2] & 255, 0x41);
        equal("Enhanced View status", outboundFrame[3] & 255, 0);
        equal("saved transition low byte", outboundFrame[7] & 255, storedTime);
        equal("saved transition high byte", outboundFrame[8] & 255, 0);
        cluster = 8;
        indicate(0x11, 4, 192, 0, 0);
        advance(800);
        equal("initial PWM compare", read(PWM, 2), 36288);
        cluster = 5;
        if (recallTime < 0) indicate(0x11, 5, 0, 0, 15);
        else indicate(0x11, 5, 0, 0, 15, recallTime, 0);
        int[] samples = new int[201];
        for (int n = 0; n < samples.length; n++) {
            samples[n] = read(PWM, 2);
            if (n + 1 < samples.length) advance(5);
        }
        int first = 0, settled = 0;
        for (int n = 1; n < samples.length; n++) {
            if (samples[n] != samples[n-1]) {
                if (first == 0) first = n * 5;
                settled = n * 5;
            }
        }
        println("Scene transition stored=" + storedTime + " override=" + recallTime
            + " first=" + first + " final change=" + settled + " final PWM=" + samples[200]);
        equal("first change on 5 ms sampling grid", first, 35);
        equal("last change on 5 ms sampling grid", settled, 290);
        equal("final PWM compare", samples[200], 24000);
        return samples;
    }
    @Override public void run() throws Exception {
        try {
            int[] baseline = trace(0, -1);
            for (int[] times : new int[][]{{30,-1},{30,0},{0,30},{30,30}}) {
                int[] actual = trace(times[0], times[1]);
                for (int i = 0; i < actual.length; i++) equal("PWM at " + i * 5 + " ms", actual[i], baseline[i]);
            }
            println("PASS factory scene fade times");
        } finally { if (cpu != null) cpu.dispose(); }
    }
}
