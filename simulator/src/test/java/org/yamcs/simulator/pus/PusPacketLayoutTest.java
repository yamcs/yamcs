package org.yamcs.simulator.pus;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yamcs.ConfigurationException;

class PusPacketLayoutTest {
    @Test
    void ordinaryPacketsReserveFourBytesAndExposeOnlyServiceData() {
        var tc = new PusTcPacket(16, 1, 11, 17, 1);
        tc.getUserDataBuffer().put((byte) 42);
        assertArrayEquals(new byte[] { 0, 0, 0, 0, 42 }, Arrays.copyOfRange(tc.getBytes(), 11, 16));
        assertEquals(1, tc.getUserDataBuffer().remaining());
        assertEquals(11, tc.getAckFlags());

        var time = new PusTimeEncoding(46, -1, true, PusTimeEncoding.Epoch.UNIX);
        var tm = new PusTmPacket(16, 1, 17, 2, time);
        assertEquals(23, tm.getUserDataOffset());
        assertArrayEquals(new byte[4], Arrays.copyOfRange(tm.getBytes(), 19, 23));
        assertEquals(1, tm.getUserDataBuffer().remaining());
    }

    @Test
    void tcSpareWidthIsSeparateFromTheTmOne() {
        // three-byte TC spare field, four-byte TM spare field
        var config = new PusPacketConfig(16, 4, 3, true, false, false, false, false, 1);
        var tc = new PusTcPacket(16, 1, 0, 17, 1, config.tcSpareBytes(), config.tcCrc());
        tc.getUserDataBuffer().put((byte) 42);
        byte[] bytes = tc.getBytes();
        // ECSS-E-ST-70-41C TC secondary header: 5 fixed bytes, then the spare field, then the service data
        assertEquals(6 + 5 + 3 + 1, bytes.length);
        assertArrayEquals(new byte[] { 0, 0, 0, 42 }, Arrays.copyOfRange(bytes, 11, 15));

        PusTcPacket parsed = config.wrapTc(bytes);
        assertTrue(parsed.isValid());
        assertEquals(1, parsed.getUserDataBuffer().remaining());
        assertEquals(42, parsed.getUserDataBuffer().get());

        var time = new PusTimeEncoding(46, -1, true, PusTimeEncoding.Epoch.UNIX);
        var tm = new PusTmPacket(16, 1, 17, 2, time, config.tmSpareBytes(), config.tmCrc());
        assertEquals(13 + 6 + 4, tm.getUserDataOffset());
    }

    @Test
    void anyTcSpareWidthFromZeroToSixtyFour() {
        for (int spare : new int[] { 0, 1, 2, 5, 64 }) {
            var config = new PusPacketConfig(16, 0, spare, false, true, true, true, true, 1);
            var tc = new PusTcPacket(16, 1, 0, 17, 1, spare, true);
            tc.getUserDataBuffer().put((byte) 7);
            tc.fillChecksum();
            PusTcPacket parsed = config.wrapTc(tc.getBytes());
            assertTrue(parsed.isValid(), "spare " + spare);
            assertEquals(1, parsed.getUserDataBuffer().remaining(), "spare " + spare);
            assertEquals(7, parsed.getUserDataBuffer().get(0), "spare " + spare);
        }
    }

    @Test
    void outOfRangeSpareWidthsRejected() {
        assertThrows(ConfigurationException.class,
                () -> new PusPacketConfig(16, 4, -1, true, true, true, true, true, 1));
        assertThrows(ConfigurationException.class, () -> new PusPacketConfig(16, 4,
                PusPacketConfig.MAX_TC_SPARE_BYTES + 1, true, true, true, true, true, 1));
        // the paginated reports need a four-byte TM spare field
        assertThrows(ConfigurationException.class,
                () -> new PusPacketConfig(16, 2, 4, true, true, true, true, true, 1));
        // one width for both: a TC-only width is not a valid TM width
        assertThrows(ConfigurationException.class, () -> new PusPacketConfig(16, 2, true, true, true, true));
    }

    @Test
    void embeddedTcsFollowTheTcSpareWidth(@TempDir Path dataDir) {
        var config = new PusPacketConfig(16, 4, 2, true, false, false, false, false, 1);
        var simulator = new PusSimulator(dataDir.toFile(), PusTimeEncoding.DEFAULT, PusTimeEncoding.STORAGE, config,
                new Pus11ScheduleConfig(PusTimeEncoding.DEFAULT));
        var tc = new PusTcPacket(16, 2, 0, 17, 1, 2, false);
        tc.getUserDataBuffer().put(new byte[] { 9, 8 });
        PusTcPacket embedded = simulator.embeddedTc(tc.getBytes());
        assertTrue(embedded.isValid());
        assertEquals(9, embedded.getUserDataBuffer().get(0));
        assertEquals(2, embedded.getUserDataBuffer().remaining());
    }
}
