package org.yamcs.simulator.pus;

import java.nio.ByteBuffer;

import org.yamcs.ConfigurationException;
import org.yamcs.utils.BitBuffer;

/**
 * Presence, wire width and default value of a schedule identifier of ST[11] or ST[22]: the sub-schedule ID or the
 * scheduling group ID.
 * <p>
 * ECSS-E-ST-70-41C §6.11 (time-based) and §6.22 (position-based scheduling): the sub-schedule ID is part of the
 * schedule requests and reports only when the scheduling subservice supports sub-schedules, the group ID only when it
 * supports scheduling groups. A disabled identifier is absent from the packets the simulator parses and from the
 * reports it produces, and the requests that manage it are rejected.
 *
 * @param enabled
 *            whether the identifier exists on the wire
 * @param bytes
 *            width in bytes (1 to 8) when enabled
 * @param defaultValue
 *            configured default; validated against the width like the ground wrapper builder does
 */
public record PusScheduleId(boolean enabled, int bytes, long defaultValue) {
    /** The layout of the example MDBs: present, one byte. */
    public static final PusScheduleId ONE_BYTE = new PusScheduleId(true, 1, 0);
    /** Not supported: absent from every packet. */
    public static final PusScheduleId ABSENT = new PusScheduleId(false, 1, 0);
    /** Value stored for an activity when the identifier is absent; never compared. */
    public static final long NO_VALUE = -1;

    /**
     * Checks the width and default of an enabled identifier.
     *
     * @param key
     *            the identifier's configuration block, named in the error message, for example
     *            "pus -> pus11 -> subScheduleId"
     */
    public void check(String key) {
        if (!enabled) {
            return;
        }
        if (bytes < 1 || bytes > 8) {
            throw new ConfigurationException(key + " -> bytes must be 1 to 8, got " + bytes);
        }
        if (defaultValue < 0 || (bytes < 8 && defaultValue >= (1L << (bytes * 8)))) {
            throw new ConfigurationException(key + " -> default must fit in " + bytes + " bytes, got "
                    + defaultValue);
        }
    }

    /** Number of bytes the identifier takes in a packet: 0 when it is absent. */
    public int width() {
        return enabled ? bytes : 0;
    }

    /** Reads the identifier, or returns {@link #NO_VALUE} without reading anything when it is absent. */
    long read(ByteBuffer data) {
        if (!enabled) {
            return NO_VALUE;
        }
        long value = 0;
        for (int i = 0; i < bytes; i++) {
            value = (value << 8) | Byte.toUnsignedInt(data.get());
        }
        return value;
    }

    /** Writes the identifier big-endian; writes nothing when it is absent. */
    void write(ByteBuffer data, long value) {
        if (!enabled) {
            return;
        }
        for (int i = bytes - 1; i >= 0; i--) {
            data.put((byte) (value >>> (i * 8)));
        }
    }

    /** Writes the identifier into packed service data; writes nothing when it is absent. */
    void write(BitBuffer bits, long value) {
        if (enabled) {
            bits.putBits(value, bytes * 8);
        }
    }
}
