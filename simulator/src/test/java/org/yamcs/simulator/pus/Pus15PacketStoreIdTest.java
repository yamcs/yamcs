package org.yamcs.simulator.pus;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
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
 * The ST[15] packet store ID in every TC[15,x] the simulator parses and every TM[15,x] it produces, with the type and
 * size the ground MDB gives it. ECSS-E-ST-70-41C §6.15: the packet store ID is mission-defined; the ground MDB
 * describes it as an enumeration of the mission's stores, see {@link PusPacketStoreIds}.
 */
class Pus15PacketStoreIdTest {
    private static final int APID = 16;
    // "HKDATA" and "EVENTS" as 8 ASCII characters padded with spaces, read big-endian
    private static final long HKDATA = 0x484B444154412020L;
    private static final long EVENTS = 0x4556454E54532020L;
    private static final PusPacketStoreIds TEXT_8 = new PusPacketStoreIds(IdType.TEXT, 8,
            List.of(new Store("Housekeeping", HKDATA), new Store("Events", EVENTS)));
    private static final PusPacketStoreIds UINT_12 = new PusPacketStoreIds(IdType.UINT, 12,
            List.of(new Store("Housekeeping", 0xABC), new Store("Events", 0x001)));

    private final List<PusTmPacket> sent = new ArrayList<>();
    private final List<byte[]> replayed = new ArrayList<>();
    private final List<Runnable> retrievalTicks = new ArrayList<>();
    private PusSimulator simulator;

    @AfterEach
    void stopExecutor() {
        if (simulator != null && simulator.executor != null) {
            simulator.executor.shutdownNow();
        }
    }

    @Test
    void textIdsAreSpacePaddedAsciiInTcsAndReports(@TempDir Path dataDir) {
        var service = service(dataDir, TEXT_8);
        // TC[15,20]: N, then store ID, size, type, VC
        service.executeTc(tc(20, 1, 8, HKDATA, 64, 5, 8, 1, 8, 2, 8));
        assertCompleted();

        service.executeTc(tc(22));
        // TM[15,23]: N, then store ID, size, type, VC. The ID is the 8 ASCII bytes of "HKDATA  ".
        assertArrayEquals(new byte[] { 1, 0x48, 0x4B, 0x44, 0x41, 0x54, 0x41, 0x20, 0x20, 5, 1, 2 },
                report(23));

        service.executeTc(tc(1, 1, 8, HKDATA, 64));
        assertCompleted();
        service.executeTc(tc(18));
        // TM[15,19]: N, then store ID, storage, open retrieval and by-time-range retrieval status
        assertArrayEquals(new byte[] { 1, 0x48, 0x4B, 0x44, 0x41, 0x54, 0x41, 0x20, 0x20, 1, 0, 0 }, report(19));

        service.executeTc(tc(5, HKDATA, 64));
        // TM[15,6]: store ID, then N1 = 0 for an empty application-process selection
        assertArrayEquals(new byte[] { 0x48, 0x4B, 0x44, 0x41, 0x54, 0x41, 0x20, 0x20, 0 }, report(6));

        service.executeTc(tc(12, 1, 8, HKDATA, 64));
        byte[] summary = report(13);
        assertEquals(1, summary[0]);
        assertArrayEquals(new byte[] { 0x48, 0x4B, 0x44, 0x41, 0x54, 0x41, 0x20, 0x20 },
                Arrays.copyOfRange(summary, 1, 9));
        assertEquals(1 + 8 + 3 * PusTimeEncoding.STORAGE.getEncodedLength() + 2, summary.length);
    }

    @Test
    void textIdThatIsNotAConfiguredStoreIsRejected(@TempDir Path dataDir) {
        var service = service(dataDir, TEXT_8);
        long other = 0x4F54484552202020L; // "OTHER   "
        service.executeTc(tc(20, 1, 8, other, 64, 5, 8, 0, 8, 0, 8));
        assertFailed(Pus15Service.COMPL_ERR_STORE_NOT_FOUND);
        service.executeTc(tc(22));
        assertArrayEquals(new byte[] { 0 }, report(23));

        // a configured store that has not been created is unknown too
        service.executeTc(tc(1, 1, 8, EVENTS, 64));
        assertFailed(Pus15Service.COMPL_ERR_STORE_NOT_FOUND);
        service.executeTc(tc(5, EVENTS, 64));
        assertFailed(Pus15Service.COMPL_ERR_STORE_NOT_FOUND);
    }

    @Test
    void twelveBitIdsShiftTheFieldsAfterThem(@TempDir Path dataDir) {
        var service = service(dataDir, UINT_12);
        // TC[15,20]: N(8) store ID(12) size(8) type(8) VC(8) = 44 bits
        service.executeTc(tc(20, 1, 8, 0xABC, 12, 5, 8, 1, 8, 2, 8));
        assertCompleted();

        service.executeTc(tc(22));
        // TM[15,23]: 01 | ABC | 05 | 01 | 02, packed: 01 AB C0 50 10 2(0)
        assertArrayEquals(new byte[] { 0x01, (byte) 0xAB, (byte) 0xC0, 0x50, 0x10, 0x20 }, report(23));

        service.executeTc(tc(35, 0xABC, 12));
        // TM[15,36]: store ID(12) N1(8) = 0
        assertArrayEquals(new byte[] { (byte) 0xAB, (byte) 0xC0, 0x00 }, report(36));

        // 0x123 fits in 12 bits but is not a configured store
        service.executeTc(tc(20, 1, 8, 0x123, 12, 5, 8, 1, 8, 2, 8));
        assertFailed(Pus15Service.COMPL_ERR_STORE_NOT_FOUND);
        service.executeTc(tc(28, 0x001, 12, 3, 8));
        assertFailed(Pus15Service.COMPL_ERR_STORE_NOT_FOUND);

        // TC[15,28] change VC: store ID(12) VC(8)
        service.executeTc(tc(28, 0xABC, 12, 3, 8));
        assertCompleted();
        service.executeTc(tc(22));
        assertArrayEquals(new byte[] { 0x01, (byte) 0xAB, (byte) 0xC0, 0x50, 0x10, 0x30 }, report(23));
    }

    @Test
    void byTimeRangeRetrievalReadsTheTimesAfterATwelveBitId(@TempDir Path dataDir) {
        var service = service(dataDir, UINT_12);
        service.executeTc(tc(20, 1, 8, 0xABC, 12, 100, 8, 0, 8, 0, 8));
        assertCompleted();
        // TC[15,3]: store ID(12) N1(8) APID(11) N2(8) = 0, all report types of the APID
        service.executeTc(tc(3, 0xABC, 12, 1, 8, APID, 11, 0, 8));
        assertCompleted();
        service.executeTc(tc(1, 1, 8, 0xABC, 12));
        assertCompleted();
        var stored = new PusTmPacket(APID, 10, 17, 2);
        service.submitToStores(stored);

        // TC[15,9]: N(8), then store ID(12) priority(8) start and end time, which start 4 bits into a byte
        long end = System.currentTimeMillis() + 3_600_000;
        service.executeTc(tc(9, 1, 8, 0xABC, 12, 0, 8, storageTime(0), 48, storageTime(end), 48));
        assertCompleted();
        assertEquals(1, retrievalTicks.size());
        retrievalTicks.get(0).run();
        assertEquals(1, replayed.size());
        assertArrayEquals(stored.getBytes(), replayed.get(0));

        // the window ends before the packet was stored: nothing to retrieve
        service.executeTc(tc(9, 1, 8, 0xABC, 12, 0, 8, storageTime(0), 48, storageTime(1000), 48));
        assertFailed(Pus15Service.COMPL_ERR_BTR_ALREADY_ACTIVE);
        retrievalTicks.get(0).run();
        service.executeTc(tc(9, 1, 8, 0xABC, 12, 0, 8, storageTime(0), 48, storageTime(1000), 48));
        assertCompleted();
        assertEquals(1, replayed.size());
    }

    @Test
    void withoutConfigurationAnyOneByteIdCanBeCreated(@TempDir Path dataDir) {
        var service = service(dataDir, PusPacketStoreIds.DEFAULT);
        service.executeTc(tc(20, 2, 8, 7, 8, 5, 8, 0, 8, 0, 8, 250, 8, 5, 8, 1, 8, 1, 8));
        assertCompleted();
        service.executeTc(tc(22));
        assertArrayEquals(new byte[] { 2, 7, 5, 0, 0, (byte) 250, 5, 1, 1 }, report(23));

        service.executeTc(tc(1, 1, 8, 9, 8));
        assertFailed(Pus15Service.COMPL_ERR_STORE_NOT_FOUND);
    }

    private Pus15Service service(Path dataDir, PusPacketStoreIds storeIds) {
        var time = PusTimeEncoding.DEFAULT;
        simulator = new PusSimulator(dataDir.toFile(), time, PusTimeEncoding.STORAGE, PusPacketConfig.DEFAULT,
                new Pus11ScheduleConfig(time), Pus22ScheduleConfig.DEFAULT, storeIds, true) {
            @Override
            void transmitRealtimeTM(PusTmPacket packet) {
                sent.add(packet);
            }

            @Override
            void sendStoredPacket(byte[] rawPacket, int virtualChannel) {
                replayed.add(rawPacket);
            }
        };
        // Retrieval steps run when the test calls them, not on a timer.
        simulator.executor = new ScheduledThreadPoolExecutor(1) {
            @Override
            public ScheduledFuture<?> scheduleAtFixedRate(Runnable command, long initialDelay, long period,
                    TimeUnit unit) {
                retrievalTicks.add(command);
                return schedule(() -> {
                }, 1, TimeUnit.DAYS);
            }
        };
        return simulator.pus15Service;
    }

    /**
     * A TC[15,subtype] whose application data is the given fields packed without padding, as pairs of value and width
     * in bits.
     */
    private static PusTcPacket tc(int subtype, long... valuesAndWidths) {
        long bits = 0;
        for (int i = 1; i < valuesAndWidths.length; i += 2) {
            bits += valuesAndWidths[i];
        }
        var tc = new PusTcPacket(APID, PusPackedFields.bytesForBits(bits), 0, 15, subtype);
        BitBuffer data = PusPackedFields.bitBuffer(tc.getUserDataBuffer());
        for (int i = 0; i < valuesAndWidths.length; i += 2) {
            data.putBits(valuesAndWidths[i], (int) valuesAndWidths[i + 1]);
        }
        return tc;
    }

    /** A storage time as the 48-bit field of the simulator's storage time encoding. */
    private static long storageTime(long millis) {
        ByteBuffer encoded = ByteBuffer.allocate(PusTimeEncoding.STORAGE.getEncodedLength());
        PusTimeEncoding.STORAGE.encode(new PusTime(millis), encoded);
        long value = 0;
        for (byte b : encoded.array()) {
            value = (value << 8) | (b & 0xFF);
        }
        return value;
    }

    /** Application data of the one TM[15,subtype] the last TC produced; the TC completed. */
    private byte[] report(int subtype) {
        List<PusTmPacket> reports = new ArrayList<>();
        for (PusTmPacket packet : sent) {
            if (packet.getType() == 15) {
                reports.add(packet);
            }
        }
        assertEquals(1, reports.size(), "ST[15] reports sent");
        assertEquals(subtype, reports.get(0).getSubtype());
        assertCompleted();
        ByteBuffer data = reports.get(0).getUserDataBuffer();
        byte[] bytes = new byte[data.remaining()];
        data.get(bytes);
        return bytes;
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

    /** The last TC completed: one TM[1,7] and no TM[1,8]. */
    private void assertCompleted() {
        assertEquals(0, count(1, 8), "completion failures");
        assertEquals(1, count(1, 7), "completion reports");
        sent.clear();
    }

    /** The last TC failed its completion with this code: TM[1,8] with the failure code after the request ID. */
    private void assertFailed(int code) {
        assertEquals(0, count(1, 7), "completion reports");
        PusTmPacket failure = null;
        for (PusTmPacket packet : sent) {
            if (packet.getType() == 1 && packet.getSubtype() == 8) {
                failure = packet;
            }
        }
        assertTrue(failure != null, "no completion failure");
        assertEquals(code, failure.getUserDataBuffer().get(4) & 0xFF);
        sent.clear();
    }
}
