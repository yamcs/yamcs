package org.yamcs.simulator.pus;

/**
 * ST[11] release time encoding and the presence, wire width and default of the sub-schedule and scheduling group
 * identifiers.
 */
public record Pus11ScheduleConfig(PusTimeEncoding tcTime, PusScheduleId subScheduleId, PusScheduleId groupId) {
    public Pus11ScheduleConfig {
        subScheduleId.check("pus -> pus11 -> subScheduleId");
        groupId.check("pus -> pus11 -> groupId");
    }

    /**
     * Layout of the example MDBs, for tests and embedders: both identifiers present, one byte each. A simulator
     * started from a configuration has them only with {@code enabled: true}.
     */
    public Pus11ScheduleConfig(PusTimeEncoding tcTime) {
        this(tcTime, PusScheduleId.ONE_BYTE, PusScheduleId.ONE_BYTE);
    }
}
