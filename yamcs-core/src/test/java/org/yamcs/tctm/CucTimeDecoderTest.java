package org.yamcs.tctm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.yamcs.tctm.ccsds.time.CucTimeDecoder;
import org.yamcs.utils.ByteSupplier;
import org.yamcs.utils.StringConverter;

public class CucTimeDecoderTest {

    @Test
    public void testImplicit() {
        CucTimeDecoder ctd = new CucTimeDecoder(0x2E);
        // byte[] b = StringConverter.hexStringToArray("5B3F555E48B4");
        byte[] b = StringConverter.hexStringToArray("5B3F555E48B4");
        long t = ctd.decode(b, 0);
        assertEquals("2018-07-06T11:41:18.284Z", Instant.ofEpochMilli(t).toString());
    }

    @Test
    public void testExplicit() {
        CucTimeDecoder ctd = new CucTimeDecoder(-1);
        // byte[] b = StringConverter.hexStringToArray("5B3F555E48B4");
        byte[] b = StringConverter.hexStringToArray("2E5B3F555E48B4");
        long t = ctd.decode(b, 0);
        assertEquals("2018-07-06T11:41:18.284Z", Instant.ofEpochMilli(t).toString());

        long rt = ctd.decodeRaw(b, 0);
        assertEquals(0x5B3F555E48B4l, rt);
    }

    @Test
    public void testDecodeConsumesAllFractionalBytesEvenWhenClampingPrecision() {
        // pfield, 4 basic time bytes, 3 fractional time bytes, then a sentinel byte that must remain unread
        byte[] buf = { 0x2F, 0, 0, 0, 10, 1, 2, 3, (byte) 0xAA };
        CucTimeDecoder ctd = new CucTimeDecoder(-1);
        int[] pos = { 0 };
        ByteSupplier supplier = () -> buf[pos[0]++];

        ctd.decode(supplier);

        assertEquals(8, pos[0]);
    }

    @Test
    public void testImplicitExtendedPfield() {
        // pfield1 0xAE = 0x2E with extension bit: 4 basic + 2 fractional; pfield2 0x20 (bits 1-2 = 01) adds 1 basic byte
        CucTimeDecoder ctd = new CucTimeDecoder(0xAE, 0x20);
        byte[] b = StringConverter.hexStringToArray("005B3F555E48B4");
        long t = ctd.decode(b, 0);
        assertEquals("2018-07-06T11:41:18.284Z", Instant.ofEpochMilli(t).toString());
        assertEquals(0x5B3F555E48B4L, ctd.decodeRaw(b, 0));

        // must match the explicit P-field path
        CucTimeDecoder explicit = new CucTimeDecoder(-1);
        assertEquals(t, explicit.decode(StringConverter.hexStringToArray("AE20005B3F555E48B4"), 0));
    }
}
