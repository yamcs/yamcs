package org.yamcs.obsched;

/**
 * One record of the state history of a schedule entry.
 *
 * @param time
 *            when the event happened (on-board generation time for telemetry)
 * @param receptionTime
 *            when the information was received by Yamcs
 * @param state
 *            state implied by the record, or null for records that do not imply a state
 * @param message
 *            optional detail
 */
public record HistoryRecord(long time, long receptionTime, RecordSource source, EntryState state, String message) {
}
