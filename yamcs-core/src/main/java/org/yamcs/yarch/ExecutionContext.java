package org.yamcs.yarch;

import java.util.HashMap;
import java.util.Map;

import org.rocksdb.Snapshot;
import org.yamcs.logging.Log;
import org.yamcs.yarch.rocksdb.Tablespace;
import org.yamcs.yarch.rocksdb.YRDB;

/**
 * Keeps track of attributes associated with an execution context of a query: tablespace, database and snapshots
 * <p>
 * The context has to be closed to release the snapshots (otherwise they are kept by RocksDB forever).
 * <p>
 * The context may be closed from a different thread than the ones using the snapshots; the snapshots are released
 * only when no user holds them anymore (see {@link #acquireSnapshot(YRDB)}).
 */
public class ExecutionContext implements AutoCloseable {
    final YarchDatabaseInstance db;
    Tablespace tablespace;
    Map<YRDB, Snapshot> snapshots;
    private volatile boolean closed = false;
    // number of users (e.g. table walkers) currently referencing the snapshots
    private int snapshotUsers = 0;
    final static Log log = new Log(ExecutionContext.class);
    // used to keep a stack trace when created. to remove
    Exception e;

    public ExecutionContext(YarchDatabaseInstance db) {
        this.db = db;
        e = new Exception();
    }

    public YarchDatabaseInstance getDb() {
        return db;
    }

    public void setTablespace(Tablespace tablespace) {
        if (this.tablespace != null && this.tablespace != tablespace) {
            throw new IllegalStateException("Multiple tablespaces not supported");
        }
        this.tablespace = tablespace;
    }

    public Tablespace getTablespace() {
        return tablespace;
    }

    /**
     * Returns the snapshot associated with the given database, creating it if it does not exist yet, and registers
     * the caller as a user of the context snapshots.
     * <p>
     * Each successful call has to be paired with a call to {@link #releaseSnapshot()} once the snapshot (and any
     * iterator or read options referencing it) is not used anymore. The snapshots are not released while there are
     * users, even if the context is closed in the meanwhile by another thread.
     *
     * @return the snapshot or null if the context has been closed
     */
    public synchronized Snapshot acquireSnapshot(YRDB rdb) {
        if (closed) {
            return null;
        }
        if (snapshots == null) {
            snapshots = new HashMap<>();
        }
        var snapshot = snapshots.computeIfAbsent(rdb, x -> rdb.getSnapshot());
        snapshotUsers++;
        return snapshot;
    }

    /**
     * Unregisters a user of the snapshots acquired with {@link #acquireSnapshot(YRDB)}.
     * <p>
     * If the context has been closed and this was the last user, the snapshots are released.
     */
    public synchronized void releaseSnapshot() {
        if (snapshotUsers <= 0) {
            throw new IllegalStateException("releaseSnapshot called without a matching acquireSnapshot");
        }
        snapshotUsers--;
        if (closed && snapshotUsers == 0) {
            releaseSnapshots();
        }
    }

    public boolean isClosed() {
        return closed;
    }

    /**
     * Closes the context.
     * <p>
     * The snapshots are released immediately if they are not in use, otherwise when the last user calls
     * {@link #releaseSnapshot()}.
     */
    @Override
    public synchronized void close() {
        closed = true;
        if (snapshotUsers == 0) {
            releaseSnapshots();
        }
    }

    private void releaseSnapshots() {
        if (snapshots != null) {
            for (Map.Entry<YRDB, Snapshot> me : snapshots.entrySet()) {
                me.getKey().releaseSnapshot(me.getValue());
                me.getValue().close();
            }
        }
        snapshots = null;
    }

    public synchronized void addSnapshot(YRDB rdb, Snapshot snapshot) {
        if (closed) {
            throw new IllegalStateException("ExecutionContext is closed");
        }

        if (snapshots == null) {
            snapshots = new HashMap<>();
        }
        if (snapshots.containsKey(rdb)) {
            throw new IllegalStateException("Already have a snapshot for this database");
        }
        snapshots.put(rdb, snapshot);
    }

    @Override
    public void finalize() {
        if (!closed && snapshots != null) {
            log.error("ExecutionContext " + this + " not closed", e);
        }
    }
}
