// Run the stock nonvolatile record driver against erased, emulated flash sectors.
import java.util.Arrays;

public abstract class C01ZNetworkFlashFixture extends C01ZEndpointFixture {
    protected static final int NETWORK_FLASH = 0xd8000, NETWORK_END = 0xf6000;

    protected void initializeErasedNetworkFlash() {
        byte[] erased = new byte[NETWORK_END - NETWORK_FLASH];
        Arrays.fill(erased, (byte)0xff);
        cpu.writeMemory(toAddr(NETWORK_FLASH), erased);
    }

    @Override protected boolean useFactoryNvDriver() { return true; }
    @Override protected byte[] readFlash(int address, int size) {
        if (address >= NETWORK_FLASH && address <= NETWORK_END - size)
            return cpu.readMemory(toAddr(address), size);
        if (address == 0xff000 && size == 8)
            return new byte[]{2, 0, 0, 0, 0, 0, 0, 2}; // Synthetic device address.
        // Factory-new status lookup reads an empty auxiliary record on this fixture.
        if (address == 0xfb000) {
            byte[] record = new byte[size];
            Arrays.fill(record, (byte)0xff);
            return record;
        }
        return super.readFlash(address, size);
    }
    @Override protected void eraseFlashSector(int address) {
        if (address >= NETWORK_FLASH && address < NETWORK_END) {
            equal("aligned network sector", address & 4095, 0);
            byte[] sector = new byte[4096];
            Arrays.fill(sector, (byte)0xff);
            cpu.writeMemory(toAddr(address), sector);
            return;
        }
        super.eraseFlashSector(address);
    }
    @Override protected void programFlash(int address, byte[] bytes) {
        if (address >= NETWORK_FLASH && address <= NETWORK_END - bytes.length) {
            for (int i = 0; i < bytes.length; i++)
                write(address + i, 1, read(address + i, 1) & bytes[i]);
            return;
        }
        super.programFlash(address, bytes);
    }
}
