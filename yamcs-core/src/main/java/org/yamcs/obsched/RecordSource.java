package org.yamcs.obsched;

/**
 * Where the information in a {@link HistoryRecord} comes from.
 */
public enum RecordSource {
    /** a ground action (create, edit, upload command sent, ...) */
    GROUND,
    /** telemetry received in realtime */
    REALTIME,
    /** telemetry recorded on board and dumped */
    DUMP,
    /** read back of the on-board schedule */
    READBACK
}
