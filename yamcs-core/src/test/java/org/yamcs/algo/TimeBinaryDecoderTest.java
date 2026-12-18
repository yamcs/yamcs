package org.yamcs.algo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteOrder;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.yamcs.mdb.XtceProcessingException;
import org.yamcs.utils.BitBuffer;
import org.yamcs.utils.TimeEncoding;

class TimeBinaryDecoderTest {
    @Test
    void decodesCucAtAnUnalignedPosition() {
        TimeEncoding.setUp();
        var decoder = new TimeBinaryDecoder(null, null, Map.of("pField", 46, "epoch", "UNIX"));
        var buffer = new BitBuffer(new byte[7]);
        buffer.putBits(1, 1);
        buffer.putBits(42, 32);
        buffer.putBits(0x8000, 16);
        buffer.setPosition(1);
        buffer.setByteOrder(ByteOrder.LITTLE_ENDIAN);

        var value = decoder.extractRaw(null, null, buffer);

        assertEquals(42500L, TimeEncoding.toUnixMillisec(value.getTimestampValue()));
        assertEquals(49, buffer.getPosition());
        assertEquals(ByteOrder.LITTLE_ENDIAN, buffer.getByteOrder());
    }

    @Test
    void checksAnExplicitPfieldAtAnUnalignedPosition() {
        TimeEncoding.setUp();
        var decoder = new TimeBinaryDecoder(null, null, Map.of("expectedPField", 0x2E, "epoch", "UNIX"));
        var buffer = new BitBuffer(new byte[8]);
        buffer.putBits(1, 1);
        // CCSDS 301.0-B-4 §3.2.2: the P-field octet, then 4 coarse and 2 fine octets
        buffer.putBits(0x2E, 8);
        buffer.putBits(42, 32);
        buffer.putBits(0x8000, 16);
        buffer.setPosition(1);
        buffer.setByteOrder(ByteOrder.LITTLE_ENDIAN);

        var value = decoder.extractRaw(null, null, buffer);

        assertEquals(42500L, TimeEncoding.toUnixMillisec(value.getTimestampValue()));
        assertEquals(57, buffer.getPosition());
        assertEquals(ByteOrder.LITTLE_ENDIAN, buffer.getByteOrder());
    }

    @Test
    void restoresTheByteOrderWhenThePfieldIsRejected() {
        var decoder = new TimeBinaryDecoder(null, null, Map.of("expectedPField", 0x2E, "epoch", "UNIX"));
        var buffer = new BitBuffer(new byte[] { 0x2F, 0, 0, 0, 0, 0, 0, 0 });
        buffer.setByteOrder(ByteOrder.LITTLE_ENDIAN);

        assertThrows(XtceProcessingException.class, () -> decoder.extractRaw(null, null, buffer));

        assertEquals(ByteOrder.LITTLE_ENDIAN, buffer.getByteOrder());
        assertEquals(8, buffer.getPosition());
    }
}
