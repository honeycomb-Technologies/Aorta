package org.aorta.node;

public final class NodeStatusSnapshot {
    public final NodeLifecycleState state;
    public final NodeNetwork activeNetwork;
    public final int metricsPort;
    public final boolean synced;
    public final long epoch;
    public final long blockHeight;
    public final long slot;
    public final int peers;
    public final String tipHash;
    public final String statusMessage;
    public final String lastError;
    public final long updatedUnixMs;

    public NodeStatusSnapshot(
            NodeLifecycleState state,
            NodeNetwork activeNetwork,
            int metricsPort,
            boolean synced,
            long epoch,
            long blockHeight,
            long slot,
            int peers,
            String tipHash,
            String statusMessage,
            String lastError,
            long updatedUnixMs) {
        this.state = state;
        this.activeNetwork = activeNetwork;
        this.metricsPort = metricsPort;
        this.synced = synced;
        this.epoch = epoch;
        this.blockHeight = blockHeight;
        this.slot = slot;
        this.peers = peers;
        this.tipHash = tipHash != null ? tipHash : "";
        this.statusMessage = statusMessage != null ? statusMessage : "";
        this.lastError = lastError != null ? lastError : "";
        this.updatedUnixMs = updatedUnixMs;
    }

    public static NodeStatusSnapshot idle(NodeNetwork selected) {
        return new NodeStatusSnapshot(
                NodeLifecycleState.STOPPED,
                selected,
                selected.metricsPort,
                false,
                0L,
                0L,
                0L,
                0,
                "",
                "Node stopped",
                "",
                System.currentTimeMillis());
    }
}
