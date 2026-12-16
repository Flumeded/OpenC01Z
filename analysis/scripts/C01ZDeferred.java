// Check the stock callback kept in r8 and the callback absent from the original index.
// @category C01Z
import ghidra.app.emulator.EmulatorHelper;

public class C01ZDeferred extends C01ZEndpointFixture {
    @Override public void run() throws Exception {
        cpu = new EmulatorHelper(currentProgram);
        try {
            int descriptor = 0x880400, message = 0x880600;
            write(descriptor, 4, message);
            write(descriptor + 8, 1, 1);
            cpu.writeRegister("r4", descriptor);
            callUntil(0x559c2, 0x1618);
            equal("loop callback loaded via r8", reg("r0"), 0x50529);
            equal("loop supplied message", reg("r1"), message);

            equal("previously unindexed callback returns its argument",
                  call(0x48d10, message), message);
            println("PASS factory deferred callbacks");
        } finally { cpu.dispose(); }
    }
}
