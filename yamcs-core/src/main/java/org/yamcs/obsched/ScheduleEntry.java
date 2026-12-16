package org.yamcs.obsched;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.yamcs.utils.TimeEncoding;

import com.google.protobuf.Struct;

/**
 * Ground model of one time-tagged command of an on-board schedule.
 * <p>
 * An entry has two independent state axes: the {@link EntryIntent} (what the ground wants) and the {@link EntryState}
 * (what is known about the on-board copy).
 * <p>
 * Instances are not thread safe; the {@link OnboardSchedulerService} accesses them from its own executor only and
 * hands out copies.
 */
public class ScheduleEntry {

    /**
     * Order of the "forward" states. Status reports can only move an entry to a higher rank, so that late or out of order
     * telemetry (e.g. from dumps) does not regress the state.
     */
    static int rank(EntryState state) {
        return switch (state) {
        case NOT_ONBOARD, MISSED -> 0;
        case UPLOAD_PENDING -> 1;
        case ONBOARD, UNKNOWN -> 2;
        case SKIPPED -> 3;
        case RELEASED -> 4;
        case STARTED -> 5;
        case COMPLETED, FAILED -> 6;
        };
    }

    private final UUID id;
    private final String scheduler;
    private String command;
    private Struct args = Struct.getDefaultInstance();
    private long releaseTime;
    private Struct options = Struct.getDefaultInstance();
    private String description;
    private List<String> tags = new ArrayList<>();
    private int revision = 1;
    private int uploadedRevision = 0;
    private EntryIntent intent = EntryIntent.PLANNED;
    private EntryState state = EntryState.NOT_ONBOARD;
    private String ref;
    private String stateMessage;
    private long created;
    private String createdBy;
    private long modified;
    private String modifiedBy;
    private List<Upload> uploads = new ArrayList<>();
    private List<HistoryRecord> history = new ArrayList<>();

    public ScheduleEntry(UUID id, String scheduler) {
        this.id = id;
        this.scheduler = scheduler;
    }

    private ScheduleEntry(ScheduleEntry e) {
        this.id = e.id;
        this.scheduler = e.scheduler;
        this.command = e.command;
        this.args = e.args;
        this.releaseTime = e.releaseTime;
        this.options = e.options;
        this.description = e.description;
        this.tags = new ArrayList<>(e.tags);
        this.revision = e.revision;
        this.uploadedRevision = e.uploadedRevision;
        this.intent = e.intent;
        this.state = e.state;
        this.ref = e.ref;
        this.stateMessage = e.stateMessage;
        this.created = e.created;
        this.createdBy = e.createdBy;
        this.modified = e.modified;
        this.modifiedBy = e.modifiedBy;
        this.uploads = new ArrayList<>(e.uploads);
        this.history = new ArrayList<>(e.history);
    }

    public ScheduleEntry copy() {
        return new ScheduleEntry(this);
    }

    /**
     * Checks whether a status report about the given ref can be about this entry.
     * <p>
     * Refs are made of on-board counters that wrap or restart (e.g. the PUS sequence count after a reboot), so a ref
     * may later identify an unrelated command. A report about the execution of the entry (release and later) is only
     * accepted if it is not older than the upload of the copy with that ref, and if it is close to the release time:
     * from {@code tolerance} before to {@code window} after it. Later reports are accepted only while the entry is
     * executing (released or started), for long running commands. Other reports (e.g. the confirmation of the insert)
     * are not about the execution and are always accepted.
     */
    public boolean isPlausibleReport(String ref, long time, EntryState reportedState, long tolerance, long window) {
        if (!isExecutionState(reportedState)) {
            return true;
        }
        for (var u : uploads) {
            if (ref.equals(u.ref()) && time < u.time() - tolerance) {
                return false;
            }
        }
        if (time < releaseTime - tolerance) {
            return false;
        }
        if (time <= releaseTime + window) {
            return true;
        }
        return reportedState != EntryState.RELEASED
                && (state == EntryState.RELEASED || state == EntryState.STARTED);
    }

    private static boolean isExecutionState(EntryState s) {
        return s == EntryState.RELEASED || s == EntryState.STARTED || s == EntryState.COMPLETED
                || s == EntryState.FAILED || s == EntryState.SKIPPED;
    }

    /**
     * Applies a state reported for the entry, if it moves the entry forward. The report is always recorded in the history.
     *
     * @return true if the state changed
     */
    boolean applyStatus(long time, long receptionTime, RecordSource source, EntryState newState, String message) {
        addRecord(time, receptionTime, source, newState, message);
        if (newState == null || newState == state) {
            return false;
        }
        if (rank(newState) > rank(state) || state == EntryState.UNKNOWN && rank(newState) >= rank(state)) {
            state = newState;
            stateMessage = message;
            return true;
        }
        return false;
    }

    /**
     * Sets the state unconditionally (used by reconciliation and by the ground actions), recording it in the history.
     */
    void forceState(long time, RecordSource source, EntryState newState, String message) {
        addRecord(time, time, source, newState, message);
        state = newState;
        stateMessage = message;
    }

    void addRecord(long time, long receptionTime, RecordSource source, EntryState newState, String message) {
        history.add(new HistoryRecord(time, receptionTime, source, newState, message));
    }

    void addUpload(String commandId, long time) {
        uploads.add(new Upload(commandId, null, time, revision));
    }

    /**
     * Sets the on-board reference of the latest upload.
     */
    void setUploadRef(String commandId, String ref) {
        for (int i = uploads.size() - 1; i >= 0; i--) {
            var u = uploads.get(i);
            if (u.commandId().equals(commandId)) {
                uploads.set(i, u.withRef(ref));
                if (i == uploads.size() - 1) {
                    this.ref = ref;
                }
                return;
            }
        }
    }

    /**
     * @return true if the given reference designates one of the uploaded copies of this entry
     */
    public boolean hasRef(String ref) {
        for (var u : uploads) {
            if (ref.equals(u.ref())) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return the command history id of the upload with the given ref, or null
     */
    String getUploadCommandId(String ref) {
        for (int i = uploads.size() - 1; i >= 0; i--) {
            var u = uploads.get(i);
            if (ref.equals(u.ref())) {
                return u.commandId();
            }
        }
        return null;
    }

    /**
     * @return the latest upload or null
     */
    Upload getLatestUpload() {
        return uploads.isEmpty() ? null : uploads.get(uploads.size() - 1);
    }

    /**
     * @return true if the entry has been released or has reached a later state; such entries cannot be edited or
     *         deleted anymore
     */
    public boolean isReleased() {
        return rank(state) >= rank(EntryState.RELEASED) || state == EntryState.SKIPPED;
    }

    /**
     * @return true if a copy of the entry is (or may be) in the on-board schedule
     */
    public boolean isOnboard() {
        return state == EntryState.ONBOARD || state == EntryState.UPLOAD_PENDING;
    }

    public UUID getId() {
        return id;
    }

    public String getScheduler() {
        return scheduler;
    }

    public String getCommand() {
        return command;
    }

    public void setCommand(String command) {
        this.command = command;
    }

    public Struct getArgs() {
        return args;
    }

    public void setArgs(Struct args) {
        this.args = args;
    }

    public long getReleaseTime() {
        return releaseTime;
    }

    public void setReleaseTime(long releaseTime) {
        this.releaseTime = releaseTime;
    }

    public Struct getOptions() {
        return options;
    }

    public void setOptions(Struct options) {
        this.options = options;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public List<String> getTags() {
        return Collections.unmodifiableList(tags);
    }

    public void setTags(List<String> tags) {
        this.tags = new ArrayList<>(tags);
    }

    public int getRevision() {
        return revision;
    }

    void incrementRevision() {
        revision++;
    }

    void setRevision(int revision) {
        this.revision = revision;
    }

    public int getUploadedRevision() {
        return uploadedRevision;
    }

    void setUploadedRevision(int uploadedRevision) {
        this.uploadedRevision = uploadedRevision;
    }

    /**
     * @return true if the on-board copy (if any) is older than the current revision
     */
    public boolean isModifiedSinceUpload() {
        return uploadedRevision != revision;
    }

    public EntryIntent getIntent() {
        return intent;
    }

    void setIntent(EntryIntent intent) {
        this.intent = intent;
    }

    public EntryState getState() {
        return state;
    }

    public String getRef() {
        return ref;
    }

    void setRef(String ref) {
        this.ref = ref;
    }

    public String getStateMessage() {
        return stateMessage;
    }

    /**
     * Sets the state without recording it in the history (used when loading the entry).
     */
    void setState(EntryState state, String stateMessage) {
        this.state = state;
        this.stateMessage = stateMessage;
    }

    public long getCreated() {
        return created;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public long getModified() {
        return modified;
    }

    public String getModifiedBy() {
        return modifiedBy;
    }

    void setCreated(long created, String createdBy) {
        this.created = created;
        this.createdBy = createdBy;
        this.modified = created;
        this.modifiedBy = createdBy;
    }

    void setModified(long modified, String modifiedBy) {
        this.modified = modified;
        this.modifiedBy = modifiedBy;
    }

    public List<Upload> getUploads() {
        return Collections.unmodifiableList(uploads);
    }

    void setUploads(List<Upload> uploads) {
        this.uploads = new ArrayList<>(uploads);
    }

    public List<HistoryRecord> getHistory() {
        return Collections.unmodifiableList(history);
    }

    void setHistory(List<HistoryRecord> history) {
        this.history = new ArrayList<>(history);
    }

    @Override
    public String toString() {
        return "ScheduleEntry[" + id + " " + command + " @" + TimeEncoding.toString(releaseTime) + " " + intent + "/"
                + state + (ref == null ? "" : " ref=" + ref) + "]";
    }
}
