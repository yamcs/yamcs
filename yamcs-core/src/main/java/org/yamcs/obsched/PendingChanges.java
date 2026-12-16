package org.yamcs.obsched;

import java.util.List;

import org.yamcs.obsched.SyncPlan.SyncStep;

/**
 * What the next sync would do, computed from the ground model only.
 *
 * @param time
 *            when the changes were computed
 */
public record PendingChanges(long time, List<SyncStep> steps, List<String> warnings) {
}
