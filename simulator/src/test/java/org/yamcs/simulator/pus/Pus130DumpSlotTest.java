package org.yamcs.simulator.pus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yamcs.simulator.pus.PusPacketStoreIds.IdType;
import org.yamcs.simulator.pus.PusPacketStoreIds.Store;
import org.yamcs.utils.BitBuffer;

/**
 * Which ST[15] packet store an ST[130] packet-store dump slot of TC[130,20] dumps, see
 * {@link PusPacketStoreIds#storeForDumpSlot}. A dumped store has its open retrieval in progress in TM[15,19].
 */
class Pus130DumpSlotTest {
    private static final int APID = 16;
    // "HKDATA" and "EVENTS" as 8 ASCII characters padded with spaces, read big-endian
    private static final long HKDATA = 0x484B444154412020L;
    private static final long EVENTS = 0x4556454E54532020L;
    private static final PusPacketStoreIds TEXT_STORES = new PusPacketStoreIds(IdType.TEXT, 8,
            List.of(new Store("Housekeeping", HKDATA), new Store("Events", EVENTS)));
    private static final int PACKET_STORE_SLOT = 0;
    // The pass lasts 600 s; a dump step is due well before its end.
    private static final int PASS_SECONDS = 600;
    private static final long DUMP_STEP_MAX_MILLIS = 60_000;

    private final List<PusTmPacket> sent = new ArrayList<>();
    private final List<ScheduledTask> scheduled = new ArrayList<>();
    private PusSimulator simulator;

    @AfterEach
    void stopExecutor() {
        if (simulator != null && simulator.executor != null) {
            simulator.executor.shutdownNow();
        }
    }

    @Test
    void slotNamesTheNthListedStore(@TempDir Path dataDir) {
        start(dataDir, TEXT_STORES);
        createStores(HKDATA, EVENTS);

        startPass(1, 2);
        runDumpSteps();
        assertEquals(List.of(HKDATA), openRetrievals());
        // TM[130,22] reports the slot ID, not the store ID
        assertEquals(1, activeSlot());

        // slot 1 has nothing to dump, so the next step moves on to slot 2
        runDumpSteps();
        assertEquals(List.of(EVENTS), openRetrievals());
        assertEquals(2, activeSlot());

        runDumpSteps();
        assertEquals(List.of(), openRetrievals());
    }

    @Test
    void slotZeroAndSlotsPastTheLastStoreAreRejected(@TempDir Path dataDir) {
        start(dataDir, TEXT_STORES);
        createStores(HKDATA, EVENTS);
        assertRejected(0);
        assertRejected(3);
        assertRejected(255);
        // the stores exist: their slots are accepted
        startPass(2, 1);
    }

    @Test
    void slotOfAListedStoreThatWasNotCreatedIsRejected(@TempDir Path dataDir) {
        start(dataDir, TEXT_STORES);
        createStores(HKDATA);
        assertRejected(2);
        startPass(1);
        runDumpSteps();
        assertEquals(List.of(HKDATA), openRetrievals());
    }

    @Test
    void withoutAListSlotNamesTheStoreWithItsId(@TempDir Path dataDir) {
        start(dataDir, PusPacketStoreIds.DEFAULT);
        // created in this order, but slot 1 is store 1, not the first store
        createStores(7, 1);
        assertRejected(0);
        assertRejected(3);

        startPass(1, 7);
        runDumpSteps();
        assertEquals(List.of(1L), openRetrievals());
        assertEquals(1, activeSlot());
        runDumpSteps();
        assertEquals(List.of(7L), openRetrievals());
        assertEquals(7, activeSlot());
    }

    private void start(Path dataDir, PusPacketStoreIds storeIds) {
        var time = PusTimeEncoding.DEFAULT;
        simulator = new PusSimulator(dataDir.toFile(), time, PusTimeEncoding.STORAGE, PusPacketConfig.DEFAULT,
                new Pus11ScheduleConfig(time), Pus22ScheduleConfig.DEFAULT, storeIds, false) {
            @Override
            void transmitRealtimeTM(PusTmPacket packet) {
                sent.add(packet);
            }
        };
        // Nothing runs on its own: the test runs the dump steps. ST[15] retrieval ticks and the LOS timer never run.
        simulator.executor = new ScheduledThreadPoolExecutor(1) {
            @Override
            public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
                scheduled.add(new ScheduledTask(command, unit.toMillis(delay)));
                return super.schedule(() -> {
                }, 1, TimeUnit.DAYS);
            }

            @Override
            public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period,
                    TimeUnit unit) {
                return super.schedule(() -> {
                }, 1, TimeUnit.DAYS);
            }
        };
    }

    /** TC[15,20] creates these stores: N, then for each the store ID, size, type and VC. */
    private void createStores(long... storeIds) {
        int idBits = simulator.packetStoreIds.bits();
        List<Long> fields = new ArrayList<>(List.of((long) storeIds.length, 8L));
        for (long storeId : storeIds) {
            fields.addAll(List.of(storeId, (long) idBits, 5L, 8L, 0L, 8L, 0L, 8L));
        }
        sent.clear();
        simulator.pus15Service.executeTc(tc(15, 20, fields));
        assertEquals(1, count(1, 7), "TC[15,20] completed");
    }

    /**
     * TC[130,20] starts an automatic pass of {@link #PASS_SECONDS} with X = Y = 0 and one packet-store slot of 60 s
     * per slot ID; it is accepted.
     */
    private void startPass(int... slotIds) {
        sent.clear();
        simulator.pus130Service.executeTc(automaticPass(slotIds));
        assertEquals(1, count(1, 3), "TC[130,20] accepted");
        assertEquals(0, count(1, 4), "TC[130,20] rejected");
    }

    /** TC[130,20] naming this slot fails its start with the invalid-request code. */
    private void assertRejected(int slotId) {
        sent.clear();
        simulator.pus130Service.executeTc(automaticPass(slotId));
        assertEquals(0, count(1, 3), "TC[130,20] accepted");
        PusTmPacket failure = only(1, 4);
        // TM[1,4]: request ID, then the failure code
        assertEquals(Pus130Service.START_ERR_INVALID_REQUEST, failure.getUserDataBuffer().get(4) & 0xFF);
    }

    /** TC[130,20]: duration, X, Y, N, then for each slot its type, ID and allotted seconds. */
    private static PusTcPacket automaticPass(int... slotIds) {
        List<Long> fields = new ArrayList<>(List.of((long) PASS_SECONDS, 16L, 0L, 16L, 0L, 16L,
                (long) slotIds.length, 8L));
        for (int slotId : slotIds) {
            fields.addAll(List.of((long) PACKET_STORE_SLOT, 8L, (long) slotId, 8L, 60L, 16L));
        }
        return tc(130, 20, fields);
    }

    /** Runs the dump steps that are due: every scheduled task but the LOS timer at the end of the pass. */
    private void runDumpSteps() {
        List<Runnable> due = new ArrayList<>();
        Iterator<ScheduledTask> it = scheduled.iterator();
        while (it.hasNext()) {
            ScheduledTask task = it.next();
            if (task.delayMillis() < DUMP_STEP_MAX_MILLIS) {
                due.add(task.command());
                it.remove();
            }
        }
        assertTrue(!due.isEmpty(), "no dump step scheduled");
        for (Runnable step : due) {
            step.run();
        }
    }

    /** IDs of the stores whose open retrieval is in progress, from TM[15,19] (TC[15,18]). */
    private List<Long> openRetrievals() {
        sent.clear();
        simulator.pus15Service.executeTc(tc(15, 18, List.of()));
        BitBuffer status = PusPackedFields.readBuffer(only(15, 19).getUserDataBuffer());
        int count = (int) status.getBits(8);
        List<Long> open = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            long storeId = status.getBits(simulator.packetStoreIds.bits());
            status.getBits(8); // storage status
            boolean openRetrieval = status.getBits(8) == 1;
            status.getBits(8); // by-time-range retrieval status
            if (openRetrieval) {
                open.add(storeId);
            }
        }
        return open;
    }

    /** ID of the slot being dumped, from TM[130,22] (TC[130,21]). */
    private int activeSlot() {
        sent.clear();
        simulator.pus130Service.executeTc(tc(130, 21, List.of()));
        ByteBuffer report = only(130, 22).getUserDataBuffer();
        // mode, LOS time, then the packed fields: dump active (1 bit), slot type, slot ID
        report.position(report.position() + 1 + simulator.timeEncoding.getEncodedLength());
        BitBuffer fields = PusPackedFields.readBuffer(report);
        assertEquals(1, fields.getBits(1), "dump active");
        assertEquals(PACKET_STORE_SLOT, fields.getBits(8), "slot type");
        return (int) fields.getBits(8);
    }

    /**
     * A TC[service,subtype] whose application data is the given fields packed without padding, as pairs of value and
     * width in bits.
     */
    private static PusTcPacket tc(int service, int subtype, List<Long> valuesAndWidths) {
        long bits = 0;
        for (int i = 1; i < valuesAndWidths.size(); i += 2) {
            bits += valuesAndWidths.get(i);
        }
        var tc = new PusTcPacket(APID, PusPackedFields.bytesForBits(bits), 0, service, subtype);
        BitBuffer data = PusPackedFields.bitBuffer(tc.getUserDataBuffer());
        for (int i = 0; i < valuesAndWidths.size(); i += 2) {
            data.putBits(valuesAndWidths.get(i), valuesAndWidths.get(i + 1).intValue());
        }
        return tc;
    }

    private int count(int type, int subtype) {
        int count = 0;
        for (PusTmPacket packet : sent) {
            if (packet.getType() == type && packet.getSubtype() == subtype) {
                count++;
            }
        }
        return count;
    }

    /** The one TM[type,subtype] sent since the last command. */
    private PusTmPacket only(int type, int subtype) {
        List<PusTmPacket> found = new ArrayList<>();
        for (PusTmPacket packet : sent) {
            if (packet.getType() == type && packet.getSubtype() == subtype) {
                found.add(packet);
            }
        }
        assertEquals(1, found.size(), "TM[" + type + "," + subtype + "] sent");
        return found.get(0);
    }

    private record ScheduledTask(Runnable command, long delayMillis) {
    }
}
