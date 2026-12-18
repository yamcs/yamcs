package org.yamcs.simulator.pus;

import org.yamcs.ConfigurationException;

/**
 * Packet-layer settings shared by the simulator's transport and PUS services.
 *
 * @param tmSpareBytes
 *            width of the spare field of the TM secondary header: 0 or 4. The paginated ST[11], ST[15] and ST[130]
 *            reports carry their page number and page count in a four-byte spare field.
 * @param tcSpareBytes
 *            width of the spare field of the TC secondary header, 0 to {@link #MAX_TC_SPARE_BYTES}. It applies to
 *            every TC the simulator parses, top-level or embedded.
 */
public record PusPacketConfig(int apid, int tmSpareBytes, int tcSpareBytes, boolean tmCrc, boolean tcCrc,
        boolean pus11Crc, boolean pus22Crc, boolean embeddedTcCrc, int packetStoreSizeUnitBytes) {
    public static final int DEFAULT_PACKET_STORE_SIZE_UNIT_BYTES = 1024;
    /** Same bound as the ground command postprocessor's {@code spareBytes}. */
    public static final int MAX_TC_SPARE_BYTES = 64;
    public static final PusPacketConfig DEFAULT = new PusPacketConfig(1, 4, true, true, true, true);

    public PusPacketConfig {
        if (apid < 1 || apid >= 0x7ff) {
            throw new ConfigurationException("PUS APID must be in [1, 2046]");
        }
        checkTmSpareBytes("PUS tmSpareBytes", tmSpareBytes);
        checkTcSpareBytes("PUS tcSpareBytes", tcSpareBytes);
        if (packetStoreSizeUnitBytes < 1) {
            throw new ConfigurationException("PUS packetStoreSizeUnitBytes must be positive");
        }
    }

    /**
     * Checks the width of the TM secondary header spare field: 0 or 4 bytes.
     * <p>
     * ECSS-E-ST-70-41C §7.4.3.1: the TM spare field is optional and its width is set by the mission. The simulator
     * allows only 0 or 4 because its paginated reports carry their page number and page count there.
     *
     * @param key
     *            the setting, named in the error message, for example "pus -> tmSpareBytes"
     */
    public static void checkTmSpareBytes(String key, int tmSpareBytes) {
        if (tmSpareBytes != 0 && tmSpareBytes != 4) {
            throw new ConfigurationException(key + " must be 0 or 4, got " + tmSpareBytes
                    + ": the paginated reports use a four-byte TM spare field");
        }
    }

    /**
     * Checks the width of the TC secondary header spare field: 0 to {@link #MAX_TC_SPARE_BYTES} bytes.
     *
     * @param key
     *            the setting, named in the error message, for example "pus -> tcSpareBytes"
     */
    public static void checkTcSpareBytes(String key, int tcSpareBytes) {
        // ECSS-E-ST-70-41C §7.4.4.1: the TC spare field is optional and its width is set by the mission
        if (tcSpareBytes < 0 || tcSpareBytes > MAX_TC_SPARE_BYTES) {
            throw new ConfigurationException(key + " must be 0 to " + MAX_TC_SPARE_BYTES + ", got " + tcSpareBytes);
        }
    }

    /** Same spare width for TM and TC. */
    public PusPacketConfig(int apid, int spareBytes, boolean tmCrc, boolean tcCrc, boolean pus11Crc,
            boolean pus22Crc, boolean embeddedTcCrc, int packetStoreSizeUnitBytes) {
        this(apid, spareBytes, spareBytes, tmCrc, tcCrc, pus11Crc, pus22Crc, embeddedTcCrc,
                packetStoreSizeUnitBytes);
    }

    /** Same spare width for TM and TC. */
    public PusPacketConfig(int apid, int spareBytes, boolean tmCrc, boolean tcCrc, boolean pus11Crc,
            boolean pus22Crc, boolean embeddedTcCrc) {
        this(apid, spareBytes, tmCrc, tcCrc, pus11Crc, pus22Crc, embeddedTcCrc, DEFAULT_PACKET_STORE_SIZE_UNIT_BYTES);
    }

    /** Same spare width for TM and TC. */
    public PusPacketConfig(int apid, int spareBytes, boolean tmCrc, boolean tcCrc, boolean pus11Crc,
            boolean embeddedTcCrc) {
        this(apid, spareBytes, tmCrc, tcCrc, pus11Crc, tcCrc, embeddedTcCrc);
    }

    public PusTcPacket wrapTc(byte[] packet) {
        boolean crc = tcCrc;
        if (packet.length >= 11 && packet[8] == 4) {
            if (packet[7] == 11) {
                crc = pus11Crc;
            } else if (packet[7] == 22) {
                crc = pus22Crc;
            }
        }
        return new PusTcPacket(packet, tcSpareBytes, crc);
    }
}
