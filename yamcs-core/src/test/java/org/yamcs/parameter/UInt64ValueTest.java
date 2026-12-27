package org.yamcs.parameter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

public class UInt64ValueTest {

    @Test
    public void testToLong() {
        assertEquals(0, new UInt64Value(0).toLong());
        assertEquals(5, new UInt64Value(5).toLong());
        assertEquals(Long.MAX_VALUE, new UInt64Value(Long.MAX_VALUE).toLong());
    }

    @Test
    public void testToLongTooLarge() {
        // 2^63 and 2^64 - 1 do not fit into a signed long
        assertThrows(UnsupportedOperationException.class, () -> new UInt64Value(Long.MIN_VALUE).toLong());
        assertThrows(UnsupportedOperationException.class, () -> new UInt64Value(-1).toLong());
    }
}
