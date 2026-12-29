package org.aorta.node;

public enum NodeNetwork {
    PREVIEW("preview", "Preview", 2L, 19120, 1024L * 1024L * 1024L, "740 MB", 14L * 24L * 3600L * 1000L),
    PREPROD("preprod", "Preprod", 1L, 19121, 2L * 1024L * 1024L * 1024L, "1.2 GB", 10L * 24L * 3600L * 1000L),
    MAINNET("mainnet", "Mainnet", 764824073L, 19122, 4L * 1024L * 1024L * 1024L, "2.4 GB", 5L * 24L * 3600L * 1000L);

    public final String slug;
    public final String displayName;
    public final long networkMagic;
    public final int metricsPort;
    public final long minFreeBytes;
    public final String approxDiskLabel;
    public final long mithrilFastForwardAgeMs;

    NodeNetwork(
            String slug,
            String displayName,
            long networkMagic,
            int metricsPort,
            long minFreeBytes,
            String approxDiskLabel,
            long mithrilFastForwardAgeMs) {
        this.slug = slug;
        this.displayName = displayName;
        this.networkMagic = networkMagic;
        this.metricsPort = metricsPort;
        this.minFreeBytes = minFreeBytes;
        this.approxDiskLabel = approxDiskLabel;
        this.mithrilFastForwardAgeMs = mithrilFastForwardAgeMs;
    }

    public static NodeNetwork fromSlug(String slug) {
        if (slug != null) {
            for (NodeNetwork net : values()) {
                if (net.slug.equals(slug)) {
                    return net;
                }
            }
        }
        return PREVIEW;
    }
}
