// Deliver a normal application-layer indication and check its outgoing ZCL response.
public abstract class C01ZZclFixture extends C01ZNetworkFlashFixture {
    private static final int MESSAGE = 0x881000;
    private int sequence;
    protected abstract int clusterId();
    @Override protected boolean useFactoryNvDriver() { return false; }

    protected void indicate(int frameControl, int command, int... payload) throws Exception {
        indicateTo(2, 0x1234, frameControl, command, payload);
    }

    protected void indicateTo(int addressMode, int destination, int frameControl, int command, int... payload) throws Exception {
        call(0x3f754, prepareIndication(addressMode, destination, frameControl, command, payload));
    }

    protected int prepareIndication(int addressMode, int destination, int frameControl, int command, int... payload) {
        // Normal APS data indication with an inline ZCL frame at offset 0x25.
        write(MESSAGE, 1, addressMode);
        write(MESSAGE + 1, 1, 1);
        write(MESSAGE + 2, 2, destination);
        write(MESSAGE + 5, 1, 1);
        write(MESSAGE + 6, 2, 0x104);
        write(MESSAGE + 8, 2, clusterId());
        write(MESSAGE + 0x1f, 1, 1); // Received normally on the joined network.
        write(MESSAGE + 0x23, 2, payload.length + 3);
        write(MESSAGE + 0x25, 1, frameControl);
        write(MESSAGE + 0x26, 1, ++sequence);
        write(MESSAGE + 0x27, 1, command);
        for (int i = 0; i < payload.length; i++) write(MESSAGE + 0x28 + i, 1, payload[i]);
        outboundFrame = null;
        return MESSAGE;
    }
    protected void response(int command, int... payload) {
        if (outboundFrame == null) throw new IllegalStateException("missing response");
        equal("response cluster", outboundCluster, clusterId());
        equal("response size", outboundFrame.length, payload.length + 3);
        equal("response sequence", outboundFrame[1] & 255, sequence & 255);
        equal("response command", outboundFrame[2] & 255, command);
        for (int i = 0; i < payload.length; i++)
            equal("response byte " + i, outboundFrame[i + 3] & 255, payload[i] & 255);
    }
}
