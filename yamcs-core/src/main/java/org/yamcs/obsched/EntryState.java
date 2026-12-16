package org.yamcs.obsched;

/**
 * What is known about the on-board copy of a schedule entry.
 */
public enum EntryState {
    /** not in the on-board schedule */
    NOT_ONBOARD,
    /** upload command sent, not yet confirmed */
    UPLOAD_PENDING,
    /** in the on-board schedule, waiting for its release time */
    ONBOARD,
    /** released from the on-board schedule */
    RELEASED,
    /** execution started on board */
    STARTED,
    /** execution completed successfully on board */
    COMPLETED,
    /** failed on board (release, start or completion failure) */
    FAILED,
    /** never got on board before its release time */
    MISSED,
    /** on board but not released (e.g. disabled sub-schedule) */
    SKIPPED,
    /** should have been released, but there is no information about what happened */
    UNKNOWN
}
