package org.yamcs.obsched;

import java.util.List;
import java.util.UUID;

/**
 * Builds schedule entries in a given state, for the tests of the adapters.
 */
public class TestEntries {

    public static ScheduleEntry entry(EntryState state, EntryIntent intent, String ref, long releaseTime,
            int revision, int uploadedRevision) {
        var e = new ScheduleEntry(UUID.randomUUID(), "obsched");
        e.setCommand("/PUS17/ARE_YOU_ALIVE");
        e.setReleaseTime(releaseTime);
        e.setRevision(revision);
        e.setUploadedRevision(uploadedRevision);
        e.setIntent(intent);
        e.setState(state, null);
        if (ref != null) {
            e.setRef(ref);
            e.setUploads(List.of(new Upload("1-x-1", ref, 0, uploadedRevision)));
        }
        return e;
    }
}
