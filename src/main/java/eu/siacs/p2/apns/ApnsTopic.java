package eu.siacs.p2.apns;

/** The APNS topic (bundle id) and environment a single push should be delivered with. */
public final class ApnsTopic {

    private final String bundleId;
    private final boolean sandbox;

    ApnsTopic(final String bundleId, final boolean sandbox) {
        this.bundleId = bundleId;
        this.sandbox = sandbox;
    }

    public String bundleId() {
        return bundleId;
    }

    public boolean sandbox() {
        return sandbox;
    }

    @Override
    public String toString() {
        return bundleId + (sandbox ? " (sandbox)" : " (production)");
    }
}
