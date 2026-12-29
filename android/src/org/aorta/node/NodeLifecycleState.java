package org.aorta.node;

public enum NodeLifecycleState {
    STOPPED("Stopped"),
    PROVISIONING("Provisioning"),
    BOOTSTRAPPING_MITHRIL("Bootstrapping Mithril"),
    STARTING_RUNTIME("Starting"),
    RUNNING("Running"),
    SLEEPING_BURST("Radio Asleep"),
    STOPPING("Stopping"),
    ERROR("Error");

    public final String label;

    NodeLifecycleState(String label) {
        this.label = label;
    }

    public boolean isActive() {
        return this == PROVISIONING
                || this == BOOTSTRAPPING_MITHRIL
                || this == STARTING_RUNTIME
                || this == RUNNING
                || this == SLEEPING_BURST
                || this == STOPPING;
    }
}
