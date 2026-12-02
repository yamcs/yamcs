package org.yamcs.algo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.yamcs.ConfigurationException;
import org.yamcs.mdb.CommandEncodingException;
import org.yamcs.utils.BitBuffer;
import org.yamcs.utils.TimeEncoding;
import org.yamcs.utils.ValueUtility;

public class TimeBinaryEncodingTest {
    // 4 bytes basic time, no fractional time
    static final int PFIELD = 0x1C;

    static final String UTC = "2026-12-02T08:41:02.000Z";
    // UTC as seconds from each epoch. TAI-UTC is 37 seconds, GPS-UTC is 18 seconds.
    static final long UNIX_SEC = 1796200862L;
    static final long GPS_SEC = UNIX_SEC - 315964800L + 18;
    static final long TAI_SEC = UNIX_SEC + 378691200L + 37;

    @BeforeAll
    public static void beforeAll() {
        TimeEncoding.setUp();
    }

    @Test
    public void testUnix() {
        verify(Map.of("epoch", "UNIX"), UTC, UNIX_SEC);
    }

    @Test
    public void testGps() {
        verify(Map.of("epoch", "GPS"), UTC, GPS_SEC);
    }

    @Test
    public void testTai() {
        verify(Map.of("epoch", "TAI"), UTC, TAI_SEC);
    }

    @Test
    public void testDefaultEpochIsGps() {
        verify(Map.of(), UTC, GPS_SEC);
    }

    @Test
    public void testJ2000() {
        // the J2000 epoch is 2000-01-01T11:58:55.816 UTC, 5 leap seconds have been added since
        verify(Map.of("epoch", "J2000"), "2026-12-02T11:58:55.816Z", 9832 * 86400L + 5);
    }

    @ParameterizedTest
    @CsvSource({ "true, 86410", "false, 86409" })
    public void testCustom(boolean includesLeapSeconds, long expected) {
        // there is a leap second at the end of 2016-12-31
        verify(Map.of("epoch", "CUSTOM", "epochUTC", "2016-12-31T00:00:00Z",
                "timeIncludesLeapSeconds", includesLeapSeconds), "2017-01-01T00:00:09Z", expected);
    }

    @Test
    public void testFractionalTimeWithPfield() {
        // 4 bytes basic time, 3 bytes fractional time, as used in the PUS example
        var encoder = new TimeBinaryEncoder(null, null,
                Map.of("epoch", "UNIX", "pfield", 0x2F, "implicitPfield", false));
        BitBuffer buf = new BitBuffer(new byte[8]);
        encoder.encodeRaw(null, ValueUtility.getTimestampValue(TimeEncoding.parse("2026-12-02T08:41:02.500Z")), buf,
                null);
        assertEquals(64, buf.getPosition());
        buf.setPosition(0);
        assertEquals(0x2F, buf.getBits(8));
        assertEquals(UNIX_SEC, buf.getBits(32));
        assertEquals(0x800000, buf.getBits(24));
    }

    @Test
    public void testTimeBeforeEpoch() {
        var encoder = new TimeBinaryEncoder(null, null, Map.of("epoch", "GPS", "pfield", PFIELD));
        var value = ValueUtility.getTimestampValue(TimeEncoding.parse("1980-01-05T00:00:00Z"));
        assertThrows(CommandEncodingException.class,
                () -> encoder.encodeRaw(null, value, new BitBuffer(new byte[4]), null));
    }

    @Test
    public void testNoneRequiresTcoService() {
        assertThrows(ConfigurationException.class,
                () -> new TimeBinaryEncoder(null, null, Map.of("epoch", "NONE", "pfield", PFIELD)));
        assertThrows(ConfigurationException.class,
                () -> new TimeBinaryDecoder(null, null, Map.of("epoch", "NONE")));
    }

    private void verify(Map<String, Object> epochConf, String utc, long expectedSeconds) {
        long instant = TimeEncoding.parse(utc);

        Map<String, Object> encoderConf = new HashMap<>(epochConf);
        encoderConf.put("pfield", PFIELD);
        BitBuffer buf = new BitBuffer(new byte[4]);
        new TimeBinaryEncoder(null, null, encoderConf).encodeRaw(null, ValueUtility.getTimestampValue(instant), buf,
                null);
        assertEquals(32, buf.getPosition());
        buf.setPosition(0);
        assertEquals(expectedSeconds, buf.getBits(32));

        Map<String, Object> decoderConf = new HashMap<>(epochConf);
        decoderConf.put("implicitPField", PFIELD);
        buf = new BitBuffer(new byte[4]);
        buf.putBits(expectedSeconds, 32);
        buf.setPosition(0);
        var value = new TimeBinaryDecoder(null, null, decoderConf).extractRaw(null, null, buf);
        assertEquals(instant, value.getTimestampValue());
    }
}
