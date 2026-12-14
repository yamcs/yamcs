package org.yamcs.obsched;

/**
 * One upload of a schedule entry to the on-board schedule.
 *
 * @param commandId
 *            command history identifier of the upload command
 * @param ref
 *            on-board reference of the uploaded copy (adapter specific), null until known
 * @param time
 *            when the upload was sent
 * @param revision
 *            entry revision that was uploaded
 */
public record Upload(String commandId, String ref, long time, int revision) {

    Upload withRef(String ref) {
        return new Upload(commandId, ref, time, revision);
    }
}
