package org.yamcs.tctm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;

import org.junit.jupiter.api.Test;
import org.yamcs.tctm.ccsds.time.CucTimeEncoder;
import org.yamcs.utils.StringConverter;

public class CucTimeEncoderTest {

    @Test
    public void testImplicit() {
        CucTimeEncoder cte = new CucTimeEncoder(0x2E, true);
        byte[] b = new byte[6];
        long expectedTimeMillis = Instant.parse("2018-07-06T11:41:18.284Z").toEpochMilli();
        cte.encode(expectedTimeMillis, b, 0);

        assertEquals("5B3F555E48B4", StringConverter.arrayToHexString(b));
    }

    @Test
    public void testExplicit() {
        CucTimeEncoder cte = new CucTimeEncoder(0x2E, false);
        byte[] b = new byte[7];
        long expectedTimeMillis = Instant.parse("2018-07-06T11:41:18.284Z").toEpochMilli();

        cte.encode(expectedTimeMillis, b, 0);

        assertEquals("2E5B3F555E48B4", StringConverter.arrayToHexString(b));

        long rawTime = 0x5B3F555E48B4L;
        byte[] bRaw = new byte[7];
        cte.encodeRaw(rawTime, bRaw, 0);

        assertEquals("2E5B3F555E48B4", StringConverter.arrayToHexString(bRaw));
    }

    @Test
    public void testExtendedPfield() {
        // pfield1 0xAE = 0x2E with extension bit; pfield2 0x20 (bits 1-2 = 01) adds 1 basic time byte -> 5 basic + 2 fractional
        long t = Instant.parse("2018-07-06T11:41:18.284Z").toEpochMilli();

        CucTimeEncoder implicit = new CucTimeEncoder(0xAE, 0x20, true);
        assertEquals(7, implicit.getEncodedLength());
        byte[] b = new byte[7];
        assertEquals(7, implicit.encode(t, b, 0));
        assertEquals("005B3F555E48B4", StringConverter.arrayToHexString(b));

        CucTimeEncoder explicit = new CucTimeEncoder(0xAE, 0x20, false);
        assertEquals(9, explicit.getEncodedLength());
        byte[] b2 = new byte[9];
        assertEquals(9, explicit.encode(t, b2, 0));
        assertEquals("AE20005B3F555E48B4", StringConverter.arrayToHexString(b2));
    }
}
