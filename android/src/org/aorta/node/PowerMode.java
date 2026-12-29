package org.aorta.node;

public enum PowerMode {
    BURST(
            "burst",
            "5G Burst",
            "eco",
            true,
            "Sync tip then close all sockets · 30m OS job · Near-zero 5G idle",
            4000L,
            15000L),
    ECO(
            "eco",
            "Eco",
            "eco",
            false,
            "3 peers · Continuous sync · Wake lock only while syncing",
            8000L,
            30000L),
    BALANCED(
            "balanced",
            "Balanced",
            "balanced",
            false,
            "6 peers · Continuous sync · CPU wake lock · 5s/15s polls",
            5000L,
            15000L),
    PERFORMANCE(
            "performance",
            "Performance",
            "performance",
            false,
            "32 peers · Continuous sync · CPU + Wi-Fi high-perf locks · 2s polls",
            2000L,
            10000L);

    public final String slug;
    public final String displayName;
    public final String nativeProfileSlug;
    public final boolean isBurst;
    public final String summary;
    public final long uiPollMs;
    public final long bgScreenOnPollMs;

    PowerMode(
            String slug,
            String displayName,
            String nativeProfileSlug,
            boolean isBurst,
            String summary,
            long uiPollMs,
            long bgScreenOnPollMs) {
        this.slug = slug;
        this.displayName = displayName;
        this.nativeProfileSlug = nativeProfileSlug;
        this.isBurst = isBurst;
        this.summary = summary;
        this.uiPollMs = uiPollMs;
        this.bgScreenOnPollMs = bgScreenOnPollMs;
    }

    public static PowerMode fromSlug(String slug) {
        if (slug != null) {
            for (PowerMode mode : values()) {
                if (mode.slug.equals(slug)) {
                    return mode;
                }
            }
        }
        return BURST;
    }
}
