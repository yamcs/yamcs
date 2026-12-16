package org.yamcs.obsched;

/**
 * What the ground wants for a schedule entry.
 */
public enum EntryIntent {
    /** the entry has to be on board */
    PLANNED,
    /** deleted on the ground, waiting for a sync to be removed from the on-board schedule */
    DELETE_PENDING,
    /** deleted on the ground and, if it was ever uploaded, on board */
    DELETED
}
