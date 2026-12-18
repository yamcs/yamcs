package org.yamcs.simulator.pus;

/** Presence, wire width and default of the ST[22] sub-schedule and scheduling group identifiers. */
public record Pus22ScheduleConfig(PusScheduleId subScheduleId, PusScheduleId groupId) {
    /**
     * Layout of the example MDBs, for tests and embedders: both identifiers present, one byte each. A simulator
     * started from a configuration has them only with {@code enabled: true}.
     */
    public static final Pus22ScheduleConfig DEFAULT = new Pus22ScheduleConfig(PusScheduleId.ONE_BYTE,
            PusScheduleId.ONE_BYTE);

    public Pus22ScheduleConfig {
        subScheduleId.check("pus -> pus22 -> subScheduleId");
        groupId.check("pus -> pus22 -> groupId");
    }
}
