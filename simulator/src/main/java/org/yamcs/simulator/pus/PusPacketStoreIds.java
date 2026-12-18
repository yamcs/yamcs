package org.yamcs.simulator.pus;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;

import org.yamcs.ConfigurationException;
import org.yamcs.utils.BitBuffer;

/**
 * Type, size and stores of the ST[15] packet store identifier.
 * <p>
 * ECSS-E-ST-70-41C §6.15: each packet store is named by a packet store identifier; its type and size are set by the
 * mission. The ground MDB generator describes every packet store identifier as an enumeration of the mission's stores
 * with an unsigned integer encoding, of one of two types:
 * <ul>
 * <li>{@link IdType#TEXT} of N characters (1 to 8): N ASCII bytes, the store's text padded on the right with spaces
 * (0x20). The enumeration value is the big-endian integer of those bytes: "HKDATA" with N = 8 is
 * {@code 48 4B 44 41 54 41 20 20}.</li>
 * <li>{@link IdType#UINT} of N bits (1 to 64): an unsigned big-endian integer.</li>
 * </ul>
 * The simulator keeps a store identifier as that unsigned integer, so the bits it reads from a TC are the bits it
 * writes back in a report. Text is limited to 8 characters because the ground enumeration values are 64-bit integers.
 * <p>
 * With stores listed, only their identifiers name a mission store: creating any other is rejected like naming an
 * unknown store. Without stores, any identifier of the type and size can be created. {@link #DEFAULT} is the built-in
 * layout of the example MDBs: one-byte numbers and no list.
 *
 * @param type
 *            text or unsigned integer
 * @param size
 *            characters for {@link IdType#TEXT}, bits for {@link IdType#UINT}
 * @param stores
 *            the mission's stores, in configuration order; may be empty
 */
public record PusPacketStoreIds(IdType type, int size, List<Store> stores) {

    public enum IdType {
        TEXT,
        UINT
    }

    /**
     * A mission store.
     *
     * @param label
     *            its label in the ground enumeration
     * @param id
     *            its identifier as an unsigned integer: for text, the padded ASCII bytes read big-endian
     */
    public record Store(String label, long id) {
    }

    public static final int MAX_TEXT_CHARACTERS = 8;
    public static final int MAX_UINT_BITS = 64;
    /** Built-in layout: one-byte numbers, any of which can be created. */
    public static final PusPacketStoreIds DEFAULT = new PusPacketStoreIds(IdType.UINT, 8, List.of());

    private static final char LABEL_SEPARATOR = '=';

    public PusPacketStoreIds {
        if (type == null) {
            throw new ConfigurationException("PUS packet store ID type must be TEXT or UINT");
        }
        if (type == IdType.TEXT && (size < 1 || size > MAX_TEXT_CHARACTERS)) {
            throw new ConfigurationException("PUS packet store ID size must be 1 to " + MAX_TEXT_CHARACTERS
                    + " characters for TEXT, got " + size);
        }
        if (type == IdType.UINT && (size < 1 || size > MAX_UINT_BITS)) {
            throw new ConfigurationException("PUS packet store ID size must be 1 to " + MAX_UINT_BITS
                    + " bits for UINT, got " + size);
        }
        stores = List.copyOf(stores);
        List<String> labels = new ArrayList<>();
        List<Long> ids = new ArrayList<>();
        for (Store store : stores) {
            String label = store.label();
            if (label == null || label.isBlank() || label.indexOf(LABEL_SEPARATOR) >= 0) {
                throw new ConfigurationException("PUS packet store label '" + label
                        + "' must be non-blank and must not contain '" + LABEL_SEPARATOR + "'");
            }
            if (labels.contains(label)) {
                throw new ConfigurationException("PUS packet store label '" + label + "' is used twice");
            }
            if (ids.contains(store.id())) {
                throw new ConfigurationException("PUS packet stores '" + labelOf(stores, store.id()) + "' and '"
                        + label + "' have the same ID");
            }
            if (!fits(store.id(), type == IdType.TEXT ? size * 8 : size)) {
                throw new ConfigurationException("PUS packet store '" + label + "' ID does not fit in " + size
                        + (type == IdType.TEXT ? " characters" : " bits"));
            }
            labels.add(label);
            ids.add(store.id());
        }
    }

    /**
     * Reads the type, size and stores as the simulator's command line carries them.
     *
     * @param type
     *            {@code TEXT} or {@code UINT}, any case
     * @param entries
     *            one {@code LABEL=ID} per store, see {@link #entry(String, String)}
     */
    public static PusPacketStoreIds parse(String type, int size, List<String> entries) {
        IdType idType;
        try {
            idType = IdType.valueOf(type.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException("PUS packet store ID type must be TEXT or UINT, got '" + type + "'");
        }
        List<Store> stores = new ArrayList<>();
        for (String entry : entries) {
            int separator = entry.indexOf(LABEL_SEPARATOR);
            if (separator < 0) {
                throw new ConfigurationException("PUS packet store '" + entry + "' must be given as LABEL"
                        + LABEL_SEPARATOR + "ID");
            }
            String label = entry.substring(0, separator);
            String id = entry.substring(separator + 1);
            stores.add(new Store(label, parseId(idType, size, label, id)));
        }
        return new PusPacketStoreIds(idType, size, stores);
    }

    /**
     * One store for the command line: {@code LABEL=ID}. The label must not contain {@code =}; the ID may.
     */
    public static String entry(String label, String id) {
        if (label.indexOf(LABEL_SEPARATOR) >= 0) {
            throw new ConfigurationException("PUS packet store label '" + label + "' must not contain '"
                    + LABEL_SEPARATOR + "'");
        }
        return label + LABEL_SEPARATOR + id;
    }

    /**
     * The unsigned integer of a configured store ID.
     *
     * @param label
     *            store label, for the error messages
     * @param id
     *            for TEXT, 1 to {@code size} printable ASCII characters, not all spaces; for UINT, a decimal or
     *            {@code 0x}-prefixed hexadecimal number
     */
    static long parseId(IdType type, int size, String label, String id) {
        if (type == IdType.TEXT) {
            return textId(size, label, id);
        }
        try {
            if (id.startsWith("0x") || id.startsWith("0X")) {
                return Long.parseUnsignedLong(id.substring(2), 16);
            }
            return Long.parseUnsignedLong(id);
        } catch (NumberFormatException e) {
            throw new ConfigurationException("PUS packet store '" + label + "' ID '" + id
                    + "' is not an unsigned integer");
        }
    }

    private static long textId(int size, String label, String text) {
        if (text.isEmpty() || text.length() > size || text.isBlank()) {
            throw new ConfigurationException("PUS packet store '" + label + "' ID '" + text + "' must be 1 to "
                    + size + " characters, not all spaces");
        }
        long value = 0;
        for (int i = 0; i < size; i++) {
            char c = ' ';
            if (i < text.length()) {
                c = text.charAt(i);
            }
            if (c < 0x20 || c > 0x7E) {
                throw new ConfigurationException("PUS packet store '" + label + "' ID '" + text
                        + "' must be printable ASCII");
            }
            value = (value << 8) | c;
        }
        return value;
    }

    private static boolean fits(long value, int bits) {
        return bits >= 64 || Long.compareUnsigned(value, 1L << bits) < 0;
    }

    private static String labelOf(List<Store> stores, long id) {
        for (Store store : stores) {
            if (store.id() == id) {
                return store.label();
            }
        }
        return null;
    }

    /** Width of the identifier on the wire. */
    public int bits() {
        return type == IdType.TEXT ? size * 8 : size;
    }

    /** Reads an identifier at the current bit position, which need not be byte aligned. */
    long read(BitBuffer data) {
        return data.getBits(bits());
    }

    /** Writes an identifier, big-endian, at the current bit position. */
    void write(BitBuffer data, long id) {
        data.putBits(id, bits());
    }

    /** Whether a store with this identifier may exist: always without a list of stores. */
    boolean isMissionStore(long id) {
        return stores.isEmpty() || labelOf(stores, id) != null;
    }

    /**
     * The identifier of the packet store that an ST[130] packet-store dump slot names. The slot ID is an 8-bit
     * number, so it cannot carry a text store identifier.
     * <ul>
     * <li>With stores listed, slot N names the N-th listed store, counted from 1 in configuration order. Slot 0 and a
     * slot past the last store name no store.</li>
     * <li>Without a list, slot N names the store whose identifier is N, as with the one-byte identifiers of the
     * example MDBs. For {@link IdType#TEXT} that is the text whose integer value is N, so no store of two or more
     * printable characters can be named: list the stores to dump them by position.</li>
     * </ul>
     * Whether the store exists is for the caller to check.
     * <p>
     * FIXME: this slot-to-store mapping is provisional. Slot N names the N-th configured store (1-based) until the
     * mission defines how an 8-bit slot ID names a packet store.
     *
     * @return the store identifier, or empty when the slot names no store
     */
    OptionalLong storeForDumpSlot(int slotId) {
        if (stores.isEmpty()) {
            if (slotId < 0 || !fits(slotId, bits())) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(slotId);
        }
        if (slotId < 1 || slotId > stores.size()) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(stores.get(slotId - 1).id());
    }

    /** The identifier for log messages: the text or the number, with the store's label when it has one. */
    String describe(long id) {
        StringBuilder sb = new StringBuilder();
        if (type == IdType.TEXT) {
            sb.append('\'');
            StringBuilder text = new StringBuilder();
            for (int i = size - 1; i >= 0; i--) {
                int c = (int) (id >>> (i * 8)) & 0xFF;
                if (c >= 0x20 && c <= 0x7E) {
                    text.append((char) c);
                } else {
                    text.append(String.format("\\x%02X", c));
                }
            }
            sb.append(text.toString().stripTrailing()).append('\'');
        } else {
            sb.append(Long.toUnsignedString(id));
        }
        String label = labelOf(stores, id);
        if (label != null) {
            sb.append(" (").append(label).append(')');
        }
        return sb.toString();
    }
}
