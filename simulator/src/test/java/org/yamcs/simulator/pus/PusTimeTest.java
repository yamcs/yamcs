package org.yamcs.simulator.pus;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

public class PusTimeTest {
    static final long HALF_SECOND = (PusTime.MAX_FRACTIONAL_PART + 1) / 2;

    @Test
    void shiftByMillis() {
        var t = new PusTime(100, HALF_SECOND);
        assertEquals(new PusTime(100, HALF_SECOND + HALF_SECOND / 5), t.shiftByMillis(100));
        assertEquals(new PusTime(102, 0), t.shiftByMillis(1500));
        assertEquals(new PusTime(110, HALF_SECOND), t.shiftByMillis(10_000));
        assertEquals(new PusTime(99, 0), t.shiftByMillis(-1500));
        assertEquals(new PusTime(98, HALF_SECOND), t.shiftByMillis(-2000));
    }
}
