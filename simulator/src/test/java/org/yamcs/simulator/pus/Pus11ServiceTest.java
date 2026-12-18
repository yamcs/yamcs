package org.yamcs.simulator.pus;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ScheduledThreadPoolExecutor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.yamcs.simulator.SimulatorCcsdsPacket;
import org.yamcs.utils.ByteArrayUtils;

public class Pus11ServiceTest {

    static final int TM_TYPE_ACK = 1;
    static final int ACK_START = 3;
    static final int NACK_START = 4;
    static final int ACK_COMPLETION = 7;

    TestSim sim;
    Pus11Service svc;

    @BeforeAll
    static void setupTime() {
        org.yamcs.utils.TimeEncoding.setUp();
    }

    @BeforeEach
    void setup() throws Exception {
        File dir = Files.createTempDirectory("pus11test").toFile();
        dir.deleteOnExit();
        sim = new TestSim(dir);
        svc = new Pus11Service(sim);
        svc.start();
        // the time-based schedule execution function is disabled at start (ECSS 6.11.4.3.1.b)
        svc.executeTc(simpleTc(1, new byte[0]));
        sim.tm.clear();
    }

    @AfterEach
    void teardown() {
        sim.executor.shutdownNow();
    }

    /** Replaces the service under test by one with the given identifier layout, execution function enabled. */
    private void useIds(PusScheduleId subScheduleId, PusScheduleId groupId) throws IOException {
        sim.executor.shutdownNow();
        File dir = Files.createTempDirectory("pus11test").toFile();
        dir.deleteOnExit();
        sim = new TestSim(dir, new Pus11ScheduleConfig(PusTimeEncoding.DEFAULT, subScheduleId, groupId));
        svc = new Pus11Service(sim);
        svc.start();
        svc.executeTc(simpleTc(1, new byte[0]));
        sim.tm.clear();
    }

    /** Releases the first queued activity, as the executor does at its release time. */
    private void releaseFirst() {
        svc.runSchedule(svc.commands.peek().releaseTime);
    }

    // ECSS-E-ST-70-41C §6.11: without sub-schedule and group support, TC[11,4] has neither identifier
    @Test
    void idsDisabledLeavesThemOutOfRequestsAndReports() throws Exception {
        useIds(PusScheduleId.ABSENT, PusScheduleId.ABSENT);
        byte[] time = releaseInMillis(3_600_000);
        svc.executeTc(insertTc(null, null, time));
        assertNull(lastAck(NACK_START));
        assertNotNull(lastAck(ACK_COMPLETION));
        assertEquals(1, svc.commands.size());

        // TM[11,10]: N, then per activity only the release time and the request
        sim.tm.clear();
        svc.executeTc(simpleTc(16, new byte[0]));
        byte[] report = findTm(10);
        byte[] embedded = svc.commands.peek().tc.getBytes();
        ByteBuffer releaseTime = ByteBuffer.allocate(time.length);
        svc.commands.peek().releaseTime.encode(releaseTime, sim.timeEncoding);
        int off = PusTmPacket.DATA_OFFSET;
        assertEquals(1, u8(report, off));
        assertArrayEquals(releaseTime.array(), Arrays.copyOfRange(report, off + 1, off + 1 + time.length));
        assertArrayEquals(embedded, Arrays.copyOfRange(report, off + 1 + time.length,
                off + 1 + time.length + embedded.length));
        assertEquals(off + 1 + time.length + embedded.length + 2, report.length);

        // TM[11,13]: 16 bit count, then per activity the release time and the packed request id
        sim.tm.clear();
        svc.executeTc(simpleTc(17, new byte[0]));
        long entryBits = time.length * 8 + 16 + PusPackedFields.APID_BITS + PusPackedFields.SEQCOUNT_BITS;
        assertEquals(off + PusPackedFields.bytesForBits(16 + entryBits) + 2, findTm(13).length);

        // a filter has no sub-schedule or group list: TC[11,6] "select all" is the window type alone
        svc.executeTc(simpleTc(6, new byte[] { 0 }));
        assertTrue(svc.commands.isEmpty());
    }

    @Test
    void idsDisabledReleasesWithoutSubscheduleOrGroup() throws Exception {
        useIds(PusScheduleId.ABSENT, PusScheduleId.ABSENT);
        svc.executeTc(insertTc(null, null, releaseInMillis(3_600_000)));
        releaseFirst();
        assertEquals(1, sim.released.size());
        assertEquals(17, sim.released.get(0).getType());
    }

    @Test
    void idsDisabledRejectsTheirManagementRequests() throws Exception {
        useIds(PusScheduleId.ABSENT, PusScheduleId.ABSENT);
        for (int subtype : new int[] { 18, 20, 21, 22, 23, 24, 25, 26 }) {
            sim.tm.clear();
            svc.executeTc(simpleTc(subtype, new byte[] { 1, 1, 1 }));
            assertEquals(AbstractPusService.START_ERR_INVALID_PUS_SUBTYPE, ackCode(lastAck(NACK_START)),
                    "subtype " + subtype);
        }
    }

    @Test
    void subScheduleDisabledGroupEnabled() throws Exception {
        useIds(PusScheduleId.ABSENT, PusScheduleId.ONE_BYTE);
        svc.executeTc(createGroupsTc(new int[] { 2 }, new int[] { 1 }));
        // N, group id, release time, request
        svc.executeTc(insertTc(null, 2, releaseInMillis(3_600_000)));
        assertNull(lastAck(NACK_START));
        assertEquals(2, svc.commands.peek().group);

        svc.executeTc(simpleTc(20, new byte[] { 1, 1 }));
        assertEquals(AbstractPusService.START_ERR_INVALID_PUS_SUBTYPE, ackCode(lastAck(NACK_START)));

        releaseFirst();
        assertEquals(1, sim.released.size());
    }

    @Test
    void groupDisabledSubScheduleEnabled() throws Exception {
        useIds(PusScheduleId.ONE_BYTE, PusScheduleId.ABSENT);
        // sub-schedule id, N, release time, request
        svc.executeTc(insertTc(1, null, releaseInMillis(3_600_000)));
        assertNull(lastAck(NACK_START));
        assertEquals(1, svc.commands.peek().subschedule);

        svc.executeTc(createGroupsTc(new int[] { 2 }, new int[] { 1 }));
        assertEquals(AbstractPusService.START_ERR_INVALID_PUS_SUBTYPE, ackCode(lastAck(NACK_START)));

        // the sub-schedule still gates the release
        releaseFirst();
        assertTrue(sim.released.isEmpty());
        svc.executeTc(insertTc(1, null, releaseInMillis(3_600_000)));
        svc.executeTc(simpleTc(20, new byte[] { 1, 1 }));
        releaseFirst();
        assertEquals(1, sim.released.size());
    }

    @Test
    void insertIntoUnknownGroupIsRejected() {
        svc.executeTc(insertTc(1, 5, releaseInMillis(3_600_000)));

        byte[] nack = lastAck(NACK_START);
        assertEquals(AbstractPusService.START_ERR_UNKNOWN_GROUP, ackCode(nack));
        assertNull(lastAck(ACK_START));
        assertTrue(sim.released.isEmpty());
    }

    @Test
    void fullLifecycleReleasesWhenGroupAndSubscheduleEnabled() throws Exception {
        // create group 2 enabled
        svc.executeTc(createGroupsTc(new int[] { 2 }, new int[] { 1 }));
        assertNotNull(lastAck(ACK_COMPLETION));

        svc.executeTc(insertTc(1, 2, releaseInMillis(400)));
        // sub-schedule 1 was auto-created disabled (ECSS 6.11.4.5j.1b) -> enable it
        svc.executeTc(simpleTc(20, new byte[] { 1, 1 }));

        Thread.sleep(900);
        assertEquals(1, sim.released.size());
        assertEquals(17, sim.released.get(0).getType()); // the embedded TC[17,1]
    }

    @Test
    void disabledGroupWithholdsRelease() throws Exception {
        svc.executeTc(createGroupsTc(new int[] { 3 }, new int[] { 0 })); // group 3 disabled
        svc.executeTc(insertTc(1, 3, releaseInMillis(400)));
        svc.executeTc(simpleTc(20, new byte[] { 1, 1 })); // enable sub-schedule 1

        Thread.sleep(900);
        assertTrue(sim.released.isEmpty());
    }

    @Test
    void maxSubschedulesRejected() {
        svc.executeTc(createGroupsTc(new int[] { 0 }, new int[] { 1 }));
        for (int i = 0; i < Pus11Service.MAX_SUBSCHEDULES; i++) {
            svc.executeTc(insertTc(i, 0, releaseInMillis(3_600_000)));
        }
        assertNull(lastAck(NACK_START));

        svc.executeTc(insertTc(Pus11Service.MAX_SUBSCHEDULES, 0, releaseInMillis(3_600_000)));
        assertEquals(AbstractPusService.START_ERR_MAX_SUBSCHEDULES_REACHED, ackCode(lastAck(NACK_START)));
    }

    @Test
    void groupStatusReport() {
        svc.executeTc(createGroupsTc(new int[] { 4, 9 }, new int[] { 1, 0 }));
        sim.tm.clear();
        svc.executeTc(simpleTc(26, new byte[0]));

        byte[] report = null;
        for (byte[] p : sim.tm) {
            if (u8(p, 7) == 11 && u8(p, 8) == 27) {
                report = p;
            }
        }
        assertNotNull(report);
        int off = PusTmPacket.DATA_OFFSET;
        assertEquals(2, ByteArrayUtils.decodeInt(report, off));
        // two (id,status) pairs follow
        int a = u8(report, off + 4);
        int b = u8(report, off + 6);
        assertTrue((a == 4 && b == 9) || (a == 9 && b == 4));
    }

    @Test
    void createDuplicateGroupRejected() {
        svc.executeTc(createGroupsTc(new int[] { 1 }, new int[] { 1 }));
        sim.tm.clear();
        svc.executeTc(createGroupsTc(new int[] { 1 }, new int[] { 1 }));
        assertEquals(AbstractPusService.START_ERR_GROUP_EXISTS, ackCode(lastAck(NACK_START)));
    }

    @Test
    void deleteGroupWithActivitiesRejected() {
        svc.executeTc(createGroupsTc(new int[] { 6 }, new int[] { 1 }));
        svc.executeTc(insertTc(1, 6, releaseInMillis(3_600_000)));
        sim.tm.clear();
        svc.executeTc(deleteGroupsTc(new int[] { 6 }));
        assertEquals(AbstractPusService.START_ERR_GROUP_HAS_ACTIVITIES, ackCode(lastAck(NACK_START)));
    }

    // ---- helpers ----

    private byte[] releaseInMillis(int millis) {
        ByteBuffer bb = ByteBuffer.allocate(sim.timeEncoding.getEncodedLength());
        sim.timeEncoding.now().shiftByMillis(millis).encode(bb, sim.timeEncoding);
        return bb.array();
    }

    private PusTcPacket simpleTc(int subtype, byte[] userData) {
        PusTcPacket p = new PusTcPacket(1, userData.length, 0, 11, subtype);
        p.getUserDataBuffer().put(userData);
        return p;
    }

    /** TC[11,4] with one activity; a null identifier is left out of the request. */
    private PusTcPacket insertTc(Integer subschedule, Integer group, byte[] encodedTime) {
        PusTcPacket inner = new PusTcPacket(1, 1, 0, 17, 1);
        inner.fillChecksum();
        var ud = new ByteArrayOutputStream();
        if (subschedule != null) {
            ud.write(subschedule);
        }
        ud.write(1); // N
        if (group != null) {
            ud.write(group);
        }
        ud.writeBytes(encodedTime);
        ud.writeBytes(inner.getBytes());
        return simpleTc(4, ud.toByteArray());
    }

    /** last TM[11,subtype] */
    private byte[] findTm(int subtype) {
        byte[] found = null;
        for (byte[] p : sim.tm) {
            if (u8(p, 7) == 11 && u8(p, 8) == subtype) {
                found = p;
            }
        }
        assertNotNull(found, "TM[11," + subtype + "]");
        return found;
    }

    private PusTcPacket createGroupsTc(int[] ids, int[] statuses) {
        ByteBuffer ud = ByteBuffer.allocate(1 + ids.length * 2);
        ud.put((byte) ids.length);
        for (int i = 0; i < ids.length; i++) {
            ud.put((byte) ids[i]);
            ud.put((byte) statuses[i]);
        }
        return simpleTc(22, ud.array());
    }

    private PusTcPacket deleteGroupsTc(int[] ids) {
        ByteBuffer ud = ByteBuffer.allocate(1 + ids.length);
        ud.put((byte) ids.length);
        for (int id : ids) {
            ud.put((byte) id);
        }
        return simpleTc(23, ud.array());
    }

    private static int u8(byte[] b, int i) {
        return b[i] & 0xff;
    }

    /** last ack/nack TM packet of the given subtype (type 1) */
    private byte[] lastAck(int subtype) {
        byte[] found = null;
        for (byte[] p : sim.tm) {
            if (u8(p, 7) == TM_TYPE_ACK && u8(p, 8) == subtype) {
                found = p;
            }
        }
        return found;
    }

    private static int ackCode(byte[] nack) {
        return Byte.toUnsignedInt(nack[PusTmPacket.DATA_OFFSET + 4]);
    }

    static class TestSim extends PusSimulator {
        final List<byte[]> tm = new ArrayList<>();
        final List<PusTcPacket> released = new ArrayList<>();

        TestSim(File dir) {
            super(dir);
            executor = new ScheduledThreadPoolExecutor(1);
        }

        TestSim(File dir, Pus11ScheduleConfig scheduleConfig) {
            super(dir, PusTimeEncoding.DEFAULT, PusTimeEncoding.STORAGE, PusPacketConfig.DEFAULT, scheduleConfig);
            executor = new ScheduledThreadPoolExecutor(1);
        }

        @Override
        void transmitRealtimeTM(PusTmPacket packet) {
            packet.fillChecksum();
            tm.add(packet.getBytes().clone());
        }

        @Override
        public void processTc(SimulatorCcsdsPacket tc) {
            released.add((PusTcPacket) tc);
        }
    }
}
