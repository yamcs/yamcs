package org.yamcs.obsched;

import static org.yamcs.yarch.query.Query.createStream;
import static org.yamcs.yarch.query.Query.createTable;
import static org.yamcs.yarch.query.Query.selectStream;
import static org.yamcs.yarch.query.Query.upsertIntoTable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.yamcs.InitException;
import org.yamcs.logging.Log;
import org.yamcs.obsched.protobuf.HistoryRecordData;
import org.yamcs.obsched.protobuf.HistoryRecordList;
import org.yamcs.obsched.protobuf.UploadData;
import org.yamcs.obsched.protobuf.UploadList;
import org.yamcs.utils.parser.ParseException;
import org.yamcs.yarch.DataType;
import org.yamcs.yarch.Stream;
import org.yamcs.yarch.Tuple;
import org.yamcs.yarch.TupleDefinition;
import org.yamcs.yarch.YarchDatabase;
import org.yamcs.yarch.YarchDatabaseInstance;
import org.yamcs.yarch.streamsql.StreamSqlException;
import org.yamcs.yarch.streamsql.StreamSqlResult;

import com.google.protobuf.Struct;

/**
 * Persists the schedule entries of all the on-board schedulers of an instance.
 * <p>
 * The primary key starts with the release time, so that reading the entries of a time interval only reads that part
 * of the table, however many entries have accumulated over the years. Entries are looked up by id through a
 * secondary index.
 * <p>
 * Entries are never removed from the table: deleted entries are kept with intent DELETED for the record. The only
 * rows removed are the ones left behind when the release time of an entry changes (the release time is part of the
 * key).
 */
public class ScheduleEntryDb {

    public static final String TABLE_NAME = "onboard_schedule";
    static final String CNAME_RELEASE_TIME = "release_time";
    static final String CNAME_ID = "id";
    static final String CNAME_SCHEDULER = "scheduler";
    static final String CNAME_COMMAND = "command";
    static final String CNAME_ARGS = "args";
    static final String CNAME_OPTIONS = "options";
    static final String CNAME_DESCRIPTION = "description";
    static final String CNAME_TAGS = "tags";
    static final String CNAME_REVISION = "revision";
    static final String CNAME_UPLOADED_REVISION = "uploaded_revision";
    static final String CNAME_INTENT = "intent";
    static final String CNAME_STATE = "state";
    static final String CNAME_REF = "ref";
    static final String CNAME_STATE_MESSAGE = "state_message";
    static final String CNAME_CREATED = "created";
    static final String CNAME_CREATED_BY = "created_by";
    static final String CNAME_MODIFIED = "modified";
    static final String CNAME_MODIFIED_BY = "modified_by";
    static final String CNAME_UPLOADS = "uploads";
    static final String CNAME_HISTORY = "history";

    private static final TupleDefinition TDEF = new TupleDefinition();
    static {
        TDEF.addColumn(CNAME_RELEASE_TIME, DataType.TIMESTAMP);
        TDEF.addColumn(CNAME_ID, DataType.UUID);
        TDEF.addColumn(CNAME_SCHEDULER, DataType.STRING);
        TDEF.addColumn(CNAME_COMMAND, DataType.STRING);
        TDEF.addColumn(CNAME_ARGS, DataType.protobuf(Struct.class));
        TDEF.addColumn(CNAME_OPTIONS, DataType.protobuf(Struct.class));
        TDEF.addColumn(CNAME_DESCRIPTION, DataType.STRING);
        TDEF.addColumn(CNAME_TAGS, DataType.array(DataType.STRING));
        TDEF.addColumn(CNAME_REVISION, DataType.INT);
        TDEF.addColumn(CNAME_UPLOADED_REVISION, DataType.INT);
        TDEF.addColumn(CNAME_INTENT, DataType.ENUM);
        TDEF.addColumn(CNAME_STATE, DataType.ENUM);
        TDEF.addColumn(CNAME_REF, DataType.STRING);
        TDEF.addColumn(CNAME_STATE_MESSAGE, DataType.STRING);
        TDEF.addColumn(CNAME_CREATED, DataType.TIMESTAMP);
        TDEF.addColumn(CNAME_CREATED_BY, DataType.STRING);
        TDEF.addColumn(CNAME_MODIFIED, DataType.TIMESTAMP);
        TDEF.addColumn(CNAME_MODIFIED_BY, DataType.STRING);
        TDEF.addColumn(CNAME_UPLOADS, DataType.protobuf(UploadList.class));
        TDEF.addColumn(CNAME_HISTORY, DataType.protobuf(HistoryRecordList.class));
    }

    private final Log log;
    private final YarchDatabaseInstance ydb;
    private final Stream tableStream;

    public ScheduleEntryDb(String yamcsInstance) throws InitException {
        log = new Log(ScheduleEntryDb.class, yamcsInstance);
        ydb = YarchDatabase.getInstance(yamcsInstance);
        try {
            var streamName = TABLE_NAME + "_in";
            synchronized (ScheduleEntryDb.class) {
                if (ydb.getTable(TABLE_NAME) == null) {
                    var q = createTable(TABLE_NAME, TDEF).primaryKey(CNAME_RELEASE_TIME, CNAME_ID).index(CNAME_ID);
                    ydb.execute(q.toStatement());
                }
                if (ydb.getStream(streamName) == null) {
                    ydb.execute(createStream(streamName, TDEF).toStatement());
                    ydb.execute(upsertIntoTable(TABLE_NAME).query(selectStream(streamName).toSQL()).toStatement());
                }
            }
            tableStream = ydb.getStream(streamName);
        } catch (StreamSqlException | ParseException e) {
            throw new InitException(e);
        }
    }

    /**
     * Loads the entries of a scheduler with the release time in [start, stop), including the deleted ones, sorted by
     * release time.
     *
     * @param start
     *            first release time, or {@link Long#MIN_VALUE} for no limit
     * @param stop
     *            release time limit (exclusive), or {@link Long#MAX_VALUE} for no limit
     */
    public List<ScheduleEntry> load(String scheduler, long start, long stop) {
        var sql = new StringBuilder("select * from " + TABLE_NAME + " where " + CNAME_SCHEDULER + " = ?");
        var args = new ArrayList<Object>();
        args.add(scheduler);
        if (start != Long.MIN_VALUE) {
            sql.append(" and " + CNAME_RELEASE_TIME + " >= ?");
            args.add(start);
        }
        if (stop != Long.MAX_VALUE) {
            sql.append(" and " + CNAME_RELEASE_TIME + " < ?");
            args.add(stop);
        }
        return query(sql.toString(), args.toArray());
    }

    /**
     * @return the entry with the given id, or null if there is none in this scheduler
     */
    public ScheduleEntry getById(String scheduler, UUID id) {
        var result = query("select * from " + TABLE_NAME + " where " + CNAME_ID + " = ?", id);
        for (var e : result) {
            if (e.getScheduler().equals(scheduler)) {
                return e;
            }
        }
        return null;
    }

    private List<ScheduleEntry> query(String sql, Object... args) {
        var result = new ArrayList<ScheduleEntry>();
        StreamSqlResult r = ydb.executeUnchecked(sql, args);
        try {
            while (r.hasNext()) {
                Tuple t = r.next();
                try {
                    result.add(fromTuple(t));
                } catch (Exception e) {
                    log.error("Cannot decode schedule entry from tuple {}", t, e);
                }
            }
        } finally {
            r.close();
        }
        return result;
    }

    public void save(ScheduleEntry entry) {
        tableStream.emitTuple(toTuple(entry));
    }

    /**
     * Removes the row of an entry stored with a release time that is no longer its own. To be called after the
     * entry has been saved with its new release time.
     */
    public void removeStale(UUID id, long oldReleaseTime) {
        ydb.executeUnchecked("delete from " + TABLE_NAME + " where " + CNAME_RELEASE_TIME + " = ? and "
                + CNAME_ID + " = ?", oldReleaseTime, id).close();
    }

    static Tuple toTuple(ScheduleEntry e) {
        var uploads = UploadList.newBuilder();
        for (var u : e.getUploads()) {
            var ub = UploadData.newBuilder()
                    .setCommandId(u.commandId())
                    .setTime(u.time())
                    .setRevision(u.revision());
            if (u.ref() != null) {
                ub.setRef(u.ref());
            }
            uploads.addUploads(ub);
        }
        var history = HistoryRecordList.newBuilder();
        for (var h : e.getHistory()) {
            var hb = HistoryRecordData.newBuilder()
                    .setTime(h.time())
                    .setReceptionTime(h.receptionTime())
                    .setSource(h.source().name());
            if (h.state() != null) {
                hb.setState(h.state().name());
            }
            if (h.message() != null) {
                hb.setMessage(h.message());
            }
            history.addRecords(hb);
        }
        return new Tuple(TDEF, new Object[] {
                e.getReleaseTime(),
                e.getId(),
                e.getScheduler(),
                e.getCommand(),
                e.getArgs(),
                e.getOptions(),
                e.getDescription(),
                new ArrayList<>(e.getTags()),
                e.getRevision(),
                e.getUploadedRevision(),
                e.getIntent().name(),
                e.getState().name(),
                e.getRef(),
                e.getStateMessage(),
                e.getCreated() == 0 ? null : e.getCreated(),
                e.getCreatedBy(),
                e.getModified() == 0 ? null : e.getModified(),
                e.getModifiedBy(),
                uploads.build(),
                history.build() });
    }

    static ScheduleEntry fromTuple(Tuple t) {
        var e = new ScheduleEntry(t.getColumn(CNAME_ID), t.getColumn(CNAME_SCHEDULER));
        e.setReleaseTime(t.getTimestampColumn(CNAME_RELEASE_TIME));
        e.setCommand(t.getColumn(CNAME_COMMAND));
        Struct args = t.getColumn(CNAME_ARGS);
        if (args != null) {
            e.setArgs(args);
        }
        Struct options = t.getColumn(CNAME_OPTIONS);
        if (options != null) {
            e.setOptions(options);
        }
        e.setDescription(t.getColumn(CNAME_DESCRIPTION));
        List<String> tags = t.getColumn(CNAME_TAGS);
        if (tags != null) {
            e.setTags(tags);
        }
        e.setRevision(t.getIntColumn(CNAME_REVISION));
        e.setUploadedRevision(t.getIntColumn(CNAME_UPLOADED_REVISION));
        e.setIntent(EntryIntent.valueOf(t.getColumn(CNAME_INTENT)));
        e.setState(EntryState.valueOf(t.getColumn(CNAME_STATE)), t.getColumn(CNAME_STATE_MESSAGE));
        e.setRef(t.getColumn(CNAME_REF));
        Long created = t.getColumn(CNAME_CREATED);
        e.setCreated(created == null ? 0 : created, t.getColumn(CNAME_CREATED_BY));
        Long modified = t.getColumn(CNAME_MODIFIED);
        e.setModified(modified == null ? 0 : modified, t.getColumn(CNAME_MODIFIED_BY));

        UploadList uploads = t.getColumn(CNAME_UPLOADS);
        if (uploads != null) {
            var list = new ArrayList<Upload>();
            for (var u : uploads.getUploadsList()) {
                list.add(new Upload(u.getCommandId(), u.hasRef() ? u.getRef() : null, u.getTime(),
                        u.getRevision()));
            }
            e.setUploads(list);
        }
        HistoryRecordList history = t.getColumn(CNAME_HISTORY);
        if (history != null) {
            var list = new ArrayList<HistoryRecord>();
            for (var h : history.getRecordsList()) {
                list.add(new HistoryRecord(h.getTime(), h.getReceptionTime(), RecordSource.valueOf(h.getSource()),
                        h.hasState() ? EntryState.valueOf(h.getState()) : null,
                        h.hasMessage() ? h.getMessage() : null));
            }
            e.setHistory(list);
        }
        return e;
    }
}
