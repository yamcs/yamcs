package org.yamcs.obsched;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import org.yamcs.obsched.OnboardSchedulerService.SyncMode;
import org.yamcs.obsched.SyncPlan.SyncStep;
import org.yamcs.utils.TimeEncoding;

/**
 * Result of an interaction with the on-board schedule (read back or sync).
 * <p>
 * Filled in by the {@link OnboardSchedulerService} while the sync runs; not to be modified once it has finished.
 */
public class SyncResult {

    public enum Status {
        RUNNING, SUCCEEDED, FAILED
    }

    public static class Step {
        private final String description;
        private final List<UUID> entryIds;
        private boolean done;
        private String error;

        Step(SyncStep step) {
            this.description = step.getDescription();
            this.entryIds = List.copyOf(step.getEntryIds());
        }

        public String getDescription() {
            return description;
        }

        public List<UUID> getEntryIds() {
            return entryIds;
        }

        public boolean isDone() {
            return done;
        }

        /**
         * @return the reason of the failure of the step, or null
         */
        public String getError() {
            return error;
        }
    }

    /**
     * An item found on board that does not correspond to any ground entry.
     */
    public record ForeignItem(String ref, long releaseTime, String description) {
    }

    private final UUID id = UUID.randomUUID();
    private final SyncMode mode;
    private final long start;
    private final String user;
    private long stop = TimeEncoding.INVALID_INSTANT;
    private Status status = Status.RUNNING;
    private final List<Step> steps = new ArrayList<>();
    private final List<ForeignItem> foreignItems = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();
    private String failureReason;

    SyncResult(SyncMode mode, long start, String user) {
        this.mode = mode;
        this.start = start;
        this.user = user;
    }

    void addStep(SyncStep step) {
        steps.add(new Step(step));
    }

    void stepDone(int idx) {
        steps.get(idx).done = true;
    }

    void stepFailed(int idx, String error) {
        steps.get(idx).error = error;
    }

    void addForeignItems(List<ForeignItem> items) {
        foreignItems.addAll(items);
    }

    void addWarnings(List<String> w) {
        warnings.addAll(w);
    }

    void finish(long stop, String failureReason) {
        this.stop = stop;
        this.failureReason = failureReason;
        this.status = failureReason == null ? Status.SUCCEEDED : Status.FAILED;
    }

    public UUID getId() {
        return id;
    }

    public SyncMode getMode() {
        return mode;
    }

    public long getStart() {
        return start;
    }

    /**
     * @return the end of the sync, or {@link TimeEncoding#INVALID_INSTANT} while it runs
     */
    public long getStop() {
        return stop;
    }

    public String getUser() {
        return user;
    }

    public Status getStatus() {
        return status;
    }

    public List<Step> getSteps() {
        return Collections.unmodifiableList(steps);
    }

    public List<ForeignItem> getForeignItems() {
        return Collections.unmodifiableList(foreignItems);
    }

    public List<String> getWarnings() {
        return Collections.unmodifiableList(warnings);
    }

    public String getFailureReason() {
        return failureReason;
    }
}
