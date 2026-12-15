package org.yamcs.yarch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.rocksdb.RocksDBException;
import org.yamcs.yarch.rocksdb.RdbStorageEngine;
import org.yamcs.yarch.rocksdb.YRDB;

public class ExecutionContextTest extends YarchTestCase {

    private long numSnapshots(YRDB rdb) throws RocksDBException {
        return rdb.getDb().getLongProperty("rocksdb.num-snapshots");
    }

    @Test
    public void testSnapshotKeptWhileInUse() throws Exception {
        var tablespace = RdbStorageEngine.getInstance().getTablespace(ydb);
        YRDB rdb = tablespace.getRdb();
        try {
            var ctx = new ExecutionContext(ydb);
            var s1 = ctx.acquireSnapshot(rdb);
            var s2 = ctx.acquireSnapshot(rdb);
            assertNotNull(s1);
            assertSame(s1, s2);
            assertEquals(1, numSnapshots(rdb));

            // closing while in use does not release the snapshot
            ctx.close();
            assertTrue(ctx.isClosed());
            assertEquals(1, numSnapshots(rdb));
            assertNull(ctx.acquireSnapshot(rdb));

            ctx.releaseSnapshot();
            assertEquals(1, numSnapshots(rdb));

            // the last user releases it
            ctx.releaseSnapshot();
            assertEquals(0, numSnapshots(rdb));
        } finally {
            tablespace.dispose(rdb);
        }
    }

    @Test
    public void testSnapshotReleasedOnCloseWhenUnused() throws Exception {
        var tablespace = RdbStorageEngine.getInstance().getTablespace(ydb);
        YRDB rdb = tablespace.getRdb();
        try {
            var ctx = new ExecutionContext(ydb);
            assertNotNull(ctx.acquireSnapshot(rdb));
            ctx.releaseSnapshot();
            assertEquals(1, numSnapshots(rdb));
            ctx.close();
            assertEquals(0, numSnapshots(rdb));
        } finally {
            tablespace.dispose(rdb);
        }
    }

    /**
     * Closes merged table streams from the merge thread while the table walkers are creating iterators over
     * time and value partitioned tables. Before the fix, this could release the snapshot while still in use by the
     * walker, crashing the JVM in RocksDB.newIterator.
     * <p>
     * The data spans many monthly partitions (each in its own RocksDB database), so the walkers go through many
     * intervals; with all the data in a single time partition the race window is too small to be hit.
     */
    @Test
    public void testCloseWhileWalking() throws Exception {
        for (String tbl : new String[] { "tm1", "tm2" }) {
            ydb.execute("create table " + tbl + "(gentime timestamp, part enum, seq int, packet binary,"
                    + " primary key(gentime, seq)) partition by time_and_value(gentime('YYYY/MM'), part)");
            ydb.execute("create stream " + tbl + "_in(gentime timestamp, part enum, seq int, packet binary)");
            ydb.execute("insert into " + tbl + " select * from " + tbl + "_in");
            Stream s = ydb.getStream(tbl + "_in");
            for (int i = 0; i < 720; i++) {
                s.emitTuple(new Tuple(s.getDefinition(),
                        new Object[] { 86400_000L * i, "p" + (i % 20), i, new byte[100] }));
            }
            execute("close stream " + tbl + "_in");
        }

        for (int k = 0; k < 100; k++) {
            String sname = "out" + k;
            ydb.execute("create stream " + sname + " as merge (select * from tm1), (select * from tm2) using gentime");
            Stream s = ydb.getStream(sname);
            CountDownLatch closed = new CountDownLatch(1);
            s.addSubscriber(new StreamSubscriber() {
                @Override
                public void onTuple(Stream stream, Tuple tuple) {
                    stream.close();
                }

                @Override
                public void streamClosed(Stream stream) {
                    closed.countDown();
                }
            });
            s.start();
            assertTrue(closed.await(10, TimeUnit.SECONDS));
        }
    }
}
