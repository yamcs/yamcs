package org.yamcs.obsched;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.yamcs.yarch.YarchTestCase;

import com.google.protobuf.Struct;
import com.google.protobuf.Value;

public class ScheduleEntryDbTest extends YarchTestCase {

    private ScheduleEntry entry(String scheduler, long releaseTime) {
        var e = new ScheduleEntry(UUID.randomUUID(), scheduler);
        e.setCommand("/PUS17/ARE_YOU_ALIVE");
        e.setReleaseTime(releaseTime);
        return e;
    }

    @Test
    public void loadsByTimeRangeAndScheduler() throws Exception {
        var db = new ScheduleEntryDb(instance);
        var e1 = entry("a", 1000);
        var e2 = entry("a", 2000);
        var e3 = entry("a", 3000);
        var other = entry("b", 2000);
        for (var e : new ScheduleEntry[] { e3, e1, other, e2 }) {
            db.save(e);
        }

        var all = db.load("a", Long.MIN_VALUE, Long.MAX_VALUE);
        assertEquals(3, all.size());
        assertEquals(e1.getId(), all.get(0).getId()); // sorted by release time

        var range = db.load("a", 2000, 3000);
        assertEquals(1, range.size());
        assertEquals(e2.getId(), range.get(0).getId());

        assertEquals(2, db.load("a", 2000, Long.MAX_VALUE).size());
        assertEquals(1, db.load("b", Long.MIN_VALUE, Long.MAX_VALUE).size());
    }

    @Test
    public void roundTrip() throws Exception {
        var db = new ScheduleEntryDb(instance);
        var e = entry("a", 1000);
        e.setArgs(Struct.newBuilder().putFields("x", Value.newBuilder().setNumberValue(3).build()).build());
        e.setOptions(Struct.newBuilder().putFields("groupId", Value.newBuilder().setNumberValue(2).build()).build());
        e.setDescription("test");
        e.setTags(List.of("t1", "t2"));
        e.setCreated(100, "alice");
        e.setModified(200, "bob");
        e.incrementRevision();
        e.addRecord(300, 310, RecordSource.GROUND, EntryState.NOT_ONBOARD, "Created");
        e.addUpload("1-x-1", 400);
        e.setUploadRef("1-x-1", "1/12");
        e.setUploadedRevision(2);
        e.forceState(500, RecordSource.REALTIME, EntryState.ONBOARD, "Inserted");
        e.addRecord(600, 600, RecordSource.READBACK, null, null);
        e.setIntent(EntryIntent.DELETE_PENDING);
        db.save(e);

        var r = db.getById("a", e.getId());
        assertEquals(e.getReleaseTime(), r.getReleaseTime());
        assertEquals(e.getCommand(), r.getCommand());
        assertEquals(e.getArgs(), r.getArgs());
        assertEquals(e.getOptions(), r.getOptions());
        assertEquals("test", r.getDescription());
        assertEquals(List.of("t1", "t2"), r.getTags());
        assertEquals(2, r.getRevision());
        assertEquals(2, r.getUploadedRevision());
        assertEquals(EntryIntent.DELETE_PENDING, r.getIntent());
        assertEquals(EntryState.ONBOARD, r.getState());
        assertEquals("Inserted", r.getStateMessage());
        assertEquals("1/12", r.getRef());
        assertEquals(100, r.getCreated());
        assertEquals("alice", r.getCreatedBy());
        assertEquals(200, r.getModified());
        assertEquals("bob", r.getModifiedBy());
        assertEquals(e.getUploads(), r.getUploads());
        assertEquals(e.getHistory(), r.getHistory());
    }

    @Test
    public void emptyEntryRoundTrip() throws Exception {
        var db = new ScheduleEntryDb(instance);
        var e = entry("a", 1000);
        db.save(e);
        var r = db.getById("a", e.getId());
        assertNull(r.getDescription());
        assertNull(r.getRef());
        assertEquals(0, r.getCreated());
        assertEquals(List.of(), r.getTags());
        assertEquals(List.of(), r.getUploads());
        assertEquals(EntryState.NOT_ONBOARD, r.getState());
    }

    @Test
    public void getById() throws Exception {
        var db = new ScheduleEntryDb(instance);
        var e = entry("a", 1000);
        db.save(e);
        assertNotNull(db.getById("a", e.getId()));
        assertNull(db.getById("b", e.getId()));
        assertNull(db.getById("a", UUID.randomUUID()));
    }

    @Test
    public void changedReleaseTimeLeavesOneRow() throws Exception {
        var db = new ScheduleEntryDb(instance);
        var e = entry("a", 1000);
        db.save(e);
        e.setReleaseTime(5000);
        db.save(e);
        db.removeStale(e.getId(), 1000);

        var all = db.load("a", Long.MIN_VALUE, Long.MAX_VALUE);
        assertEquals(1, all.size());
        assertEquals(5000, all.get(0).getReleaseTime());
        var byId = db.getById("a", e.getId());
        assertEquals(5000, byId.getReleaseTime());
    }
}
