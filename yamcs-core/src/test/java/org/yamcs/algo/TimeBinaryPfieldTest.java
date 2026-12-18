package org.yamcs.algo;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yamcs.ConfigurationException;
import org.yamcs.mdb.ContainerProcessingContext;
import org.yamcs.mdb.ContainerProcessingResult;
import org.yamcs.mdb.XtceProcessingException;
import org.yamcs.parameter.Value;
import org.yamcs.time.Instant;
import org.yamcs.time.TimeCorrelationService;
import org.yamcs.utils.BitBuffer;
import org.yamcs.utils.TimeEncoding;
import org.yamcs.utils.ValueUtility;

/**
 * CUC time fields with the P-field implicit (agreed in advance) or explicit (carried before the time value), as
 * ECSS-E-ST-70-41C §7.3.10 Table 7-10 allows. The configurations are the ones an MDB generator writes: the decoder
 * without {@code pField} reads the P-field from the packet, and with {@code expectedPField} rejects a packet whose
 * P-field differs; the encoder always has {@code pField} and writes it unless {@code implicitPField} is true.
 */
class TimeBinaryPfieldTest {
    static final long GENERATION_TIME = 2_000_000L;
    static final long TCO_ORIGIN = 1_000_000L;
    static long time;

    @BeforeAll
    static void setUp() {
        TimeEncoding.setUp();
        time = TimeEncoding.parse("2026-12-18T10:00:00.123Z");
    }

    @Test
    void implicitPfield() {
        byte[] data = encode(Map.of("type", "CUC", "epoch", "GPS", "pField", 0x2E, "implicitPField", true));
        assertEquals(6, data.length);
        assertEquals(time, decode(Map.of("type", "CUC", "epoch", "GPS", "pField", 0x2E), data));
    }

    @Test
    void explicitPfield() {
        byte[] data = encode(Map.of("type", "CUC", "epoch", "GPS", "pField", 0x2E, "implicitPField", false));
        // CCSDS 301.0-B-4 §3.2.2: the P-field octet, then 4 coarse and 2 fine octets
        assertEquals(7, data.length);
        assertEquals(0x2E, data[0] & 0xFF);
        byte[] implicit = encode(Map.of("type", "CUC", "epoch", "GPS", "pField", 0x2E, "implicitPField", true));
        assertArrayEquals(implicit, Arrays.copyOfRange(data, 1, 7));
        assertEquals(time, decode(Map.of("type", "CUC", "epoch", "GPS"), data));
    }

    @Test
    void explicitExtendedPfield() {
        // 0xAE: extension, 4 coarse and 2 fine octets; 0x20: one more coarse octet
        byte[] data = encode(Map.of("type", "CUC", "epoch", "GPS", "pField", 0xAE, "pFieldCont", 0x20,
                "implicitPField", false));
        assertEquals(9, data.length);
        assertEquals(0xAE, data[0] & 0xFF);
        assertEquals(0x20, data[1] & 0xFF);
        assertEquals(time, decode(Map.of("type", "CUC", "epoch", "GPS"), data));
    }

    @Test
    void explicitPfieldCustomEpoch() {
        Map<String, Object> epoch = Map.of("epoch", "CUSTOM", "epochUTC", "2024-01-01T00:00:00Z",
                "timeIncludesLeapSeconds", true);
        byte[] data = encode(with(epoch, Map.of("type", "CUC", "pField", 0x2E, "implicitPField", false)));
        assertEquals(7, data.length);
        long seconds = ((data[1] & 0xFFL) << 24) | ((data[2] & 0xFFL) << 16) | ((data[3] & 0xFFL) << 8)
                | (data[4] & 0xFFL);
        assertEquals((time - TimeEncoding.parse("2024-01-01T00:00:00Z")) / 1000, seconds);
        assertEquals(time, decode(with(epoch, Map.of("type", "CUC")), data));
    }

    @Test
    void explicitPfieldMatchingExpected() {
        byte[] data = encode(Map.of("type", "CUC", "epoch", "GPS", "pField", 0x2E, "implicitPField", false));
        assertEquals(time, decode(Map.of("type", "CUC", "epoch", "GPS", "expectedPField", 0x2E), data));
    }

    @Test
    void explicitPfieldMismatchIsRejected() {
        byte[] data = encode(Map.of("type", "CUC", "epoch", "GPS", "pField", 0x2E, "implicitPField", false));
        // CCSDS 301.0-B-4 §3.2.2: 0x2F announces 3 fine octets instead of 2, so every later field would shift
        data[0] = 0x2F;
        var e = assertThrows(XtceProcessingException.class,
                () -> decode(Map.of("type", "CUC", "epoch", "GPS", "expectedPField", 0x2E), data));
        assertTrue(e.getMessage().contains("expected 0x2E, received 0x2F"), e.getMessage());
    }

    @Test
    void explicitExtendedPfieldMatchingExpected() {
        // 0xAE: extension, 4 coarse and 2 fine octets; 0x20: one more coarse octet
        byte[] data = encode(Map.of("type", "CUC", "epoch", "GPS", "pField", 0xAE, "pFieldCont", 0x20,
                "implicitPField", false));
        assertEquals(time, decode(extendedExpected(), data));
    }

    @Test
    void explicitExtendedPfieldMismatchOnSecondOctet() {
        byte[] data = encode(Map.of("type", "CUC", "epoch", "GPS", "pField", 0xAE, "pFieldCont", 0x20,
                "implicitPField", false));
        // 0x40: two more coarse octets instead of one
        data[1] = 0x40;
        var e = assertThrows(XtceProcessingException.class, () -> decode(extendedExpected(), data));
        assertTrue(e.getMessage().contains("expected 0xAE 0x20, received 0xAE 0x40"), e.getMessage());
    }

    @Test
    void explicitPfieldWithoutTheExpectedExtension() {
        byte[] data = encode(Map.of("type", "CUC", "epoch", "GPS", "pField", 0x2E, "implicitPField", false));
        var e = assertThrows(XtceProcessingException.class, () -> decode(extendedExpected(), data));
        assertTrue(e.getMessage().contains("expected 0xAE 0x20, received 0x2E"), e.getMessage());
    }

    @Test
    void timeCorrelationChecksThePfield() {
        var tco = new RecordingTco();
        var decoder = new TimeBinaryDecoder(null, null, Map.of("type", "CUC", "expectedPField", 0x2E), tco);
        // CCSDS 301.0-B-4 §3.2.2: the P-field octet, then 4 coarse and 2 fine octets of the raw on-board count
        byte[] data = { 0x2E, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04 };
        var buffer = new BitBuffer(data);

        Value value = decoder.extractRaw(null, processingContext(), buffer);

        assertEquals(0x0102_0304L, tco.lastObt);
        assertEquals(TCO_ORIGIN + 0x0102_0304L, value.getTimestampValue());
        assertEquals(data.length * 8, buffer.getPosition());

        tco.lastObt = -1;
        data[0] = 0x2F;
        var e = assertThrows(XtceProcessingException.class,
                () -> decoder.extractRaw(null, processingContext(), new BitBuffer(data)));
        assertTrue(e.getMessage().contains("expected 0x2E, received 0x2F"), e.getMessage());
        assertEquals(-1L, tco.lastObt);
    }

    @Test
    void timeCorrelationChecksTheExtendedPfield() {
        var tco = new RecordingTco();
        var config = Map.<String, Object> of("type", "CUC", "expectedPField", 0xAE, "expectedPFieldCont", 0x20);
        var decoder = new TimeBinaryDecoder(null, null, config, tco);
        // two P-field octets, then 5 coarse and 2 fine octets of the raw on-board count
        byte[] data = { (byte) 0xAE, 0x20, 0x00, 0x00, 0x00, 0x01, 0x02, 0x03, 0x04 };
        var buffer = new BitBuffer(data);

        Value value = decoder.extractRaw(null, processingContext(), buffer);

        assertEquals(0x0102_0304L, tco.lastObt);
        assertEquals(TCO_ORIGIN + 0x0102_0304L, value.getTimestampValue());
        assertEquals(data.length * 8, buffer.getPosition());

        tco.lastObt = -1;
        data[1] = 0x40;
        var e = assertThrows(XtceProcessingException.class,
                () -> decoder.extractRaw(null, processingContext(), new BitBuffer(data)));
        assertTrue(e.getMessage().contains("expected 0xAE 0x20, received 0xAE 0x40"), e.getMessage());
        assertEquals(-1L, tco.lastObt);
    }

    @Test
    void timeCorrelationChecksThePfieldAtAnUnalignedPosition() {
        var tco = new RecordingTco();
        var decoder = new TimeBinaryDecoder(null, null, Map.of("type", "CUC", "expectedPField", 0x2E), tco);
        var buffer = new BitBuffer(new byte[8]);
        buffer.putBits(1, 1);
        // CCSDS 301.0-B-4 §3.2.2: the P-field octet, then 4 coarse and 2 fine octets of the raw on-board count
        buffer.putBits(0x2E, 8);
        buffer.putBits(0x0102_0304L, 48);
        buffer.setPosition(1);
        buffer.setByteOrder(ByteOrder.LITTLE_ENDIAN);

        Value value = decoder.extractRaw(null, processingContext(), buffer);

        assertEquals(0x0102_0304L, tco.lastObt);
        assertEquals(TCO_ORIGIN + 0x0102_0304L, value.getTimestampValue());
        assertEquals(57, buffer.getPosition());
        assertEquals(ByteOrder.LITTLE_ENDIAN, buffer.getByteOrder());
    }

    @Test
    void expectedPfieldConfigurationErrors() {
        assertConfigurationError("cannot be used with pField,", Map.of("expectedPField", 0x2E, "pField", 0x2E));
        assertConfigurationError("cannot be used with implicitPField,",
                Map.of("expectedPField", 0x2E, "implicitPField", 0x2E));
        assertConfigurationError("cannot be used with pFieldCont,",
                Map.of("expectedPField", 0xAE, "expectedPFieldCont", 0x20, "pFieldCont", 0x20));
        assertConfigurationError("cannot be used with implicitPFieldCont,",
                Map.of("expectedPField", 0xAE, "expectedPFieldCont", 0x20, "implicitPFieldCont", 0x20));
        assertConfigurationError("expectedPFieldCont requires expectedPField", Map.of("expectedPFieldCont", 0x20));
        assertConfigurationError("requires expectedPFieldCont", Map.of("expectedPField", 0xAE));
        assertConfigurationError("expectedPFieldCont requires the extension flag",
                Map.of("expectedPField", 0x2E, "expectedPFieldCont", 0x20));
        assertConfigurationError("expectedPField must be between 0 and 255", Map.of("expectedPField", 0x100));
        assertConfigurationError("expectedPField must be between 0 and 255", Map.of("expectedPField", -1));
        assertConfigurationError("expectedPFieldCont must be between 0 and 127",
                Map.of("expectedPField", 0xAE, "expectedPFieldCont", 0x80));
    }

    @Test
    void expectedPfieldLayoutLimits() {
        // 0xAE 0x60: 4 + 3 coarse octets, more than CucTimeDecoder.decode() takes
        assertConfigurationError("at most 6 basic time octets",
                Map.of("epoch", "GPS", "expectedPField", 0xAE, "expectedPFieldCont", 0x60));
        // 0xAF 0x40: 4 + 2 coarse and 3 fine octets, more than CucTimeDecoder.decodeRaw() takes
        assertConfigurationError("at most 8 octets in all",
                Map.of("epoch", "NONE", "expectedPField", 0xAF, "expectedPFieldCont", 0x40));
        // the same layout is fine with an epoch: 6 coarse octets
        new TimeBinaryDecoder(null, null, Map.of("epoch", "GPS", "expectedPField", 0xAF, "expectedPFieldCont", 0x40));
    }

    private static Map<String, Object> extendedExpected() {
        return Map.of("type", "CUC", "epoch", "GPS", "expectedPField", 0xAE, "expectedPFieldCont", 0x20);
    }

    private static void assertConfigurationError(String expectedText, Map<String, Object> config) {
        var e = assertThrows(ConfigurationException.class, () -> new TimeBinaryDecoder(null, null, config));
        assertTrue(e.getMessage().contains(expectedText), e.getMessage());
    }

    private static ContainerProcessingContext processingContext() {
        var result = new ContainerProcessingResult(GENERATION_TIME, GENERATION_TIME, 0, null);
        return new ContainerProcessingContext(null, new BitBuffer(new byte[0]), result, null, null, true);
    }

    /**
     * Time correlation with a fixed origin, recording the on-board count it was asked to convert.
     */
    private static class RecordingTco extends TimeCorrelationService {
        long lastObt = -1;

        @Override
        public Instant getHistoricalTime(Instant obi, long obt) {
            lastObt = obt;
            return Instant.get(TCO_ORIGIN + obt);
        }
    }

    private static Map<String, Object> with(Map<String, Object> a, Map<String, Object> b) {
        var map = new HashMap<String, Object>(a);
        map.putAll(b);
        return map;
    }

    private static byte[] encode(Map<String, Object> config) {
        var encoder = new TimeBinaryEncoder(null, null, config);
        var buffer = new BitBuffer(new byte[16]);
        encoder.encodeRaw(null, ValueUtility.getTimestampValue(time), buffer, null);
        return Arrays.copyOf(buffer.array(), buffer.getPosition() / 8);
    }

    private static long decode(Map<String, Object> config, byte[] data) {
        var decoder = new TimeBinaryDecoder(null, null, config);
        var buffer = new BitBuffer(data);
        Value value = decoder.extractRaw(null, null, buffer);
        assertEquals(data.length * 8, buffer.getPosition());
        return value.getTimestampValue();
    }
}
