package org.yamcs.algo;

import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;

import org.yamcs.ConfigurationException;
import org.yamcs.YConfiguration;
import org.yamcs.algorithms.AlgorithmExecutionContext;
import org.yamcs.mdb.AbstractDataDecoder;
import org.yamcs.mdb.ContainerDecodingException;
import org.yamcs.mdb.ContainerProcessingContext;
import org.yamcs.parameter.Value;
import org.yamcs.tctm.AbstractPacketPreprocessor.TimeDecoderType;
import org.yamcs.tctm.AbstractPacketPreprocessor.TimeEpochs;
import org.yamcs.tctm.ccsds.time.CucTimeDecoder;
import org.yamcs.time.Instant;
import org.yamcs.time.TimeCorrelationService;
import org.yamcs.utils.BitBuffer;
import org.yamcs.utils.ByteSupplier;
import org.yamcs.utils.TimeEncoding;
import org.yamcs.utils.ValueUtility;
import org.yamcs.xtce.CustomAlgorithm;
import org.yamcs.xtce.DataEncoding;

/**
 * Can be used in BinaryParameterEncoding to decode binary data directly to absolute times
 * <p>
 * Unlike the pure XTCE based decoder, this one can use a time correlation service to convert between an on-board time
 * and Yamcs time.
 * <p>
 * The configuration is given in the algorithm text, for example
 * {@code org.yamcs.algo.TimeBinaryDecoder({type: CUC, epoch: GPS, expectedPField: 0x2E})}. Keys:
 * <ul>
 * <li>{@code type}: the time code. Only {@code CUC}, the CCSDS Unsegmented time Code (CCSDS 301.0-B-4 §3.2), is
 * supported. Default {@code CUC}.</li>
 * <li>{@code epoch}: {@code TAI}, {@code J2000}, {@code UNIX}, {@code GPS}, {@code CUSTOM} or {@code NONE}. The CUC
 * value counts seconds from this epoch. With {@code NONE} (the default), the raw on-board count is returned
 * unchanged.</li>
 * <li>{@code epochUTC}: with {@code CUSTOM}, the epoch as a UTC date, for example {@code 2024-01-01T00:00:00Z}.
 * Required with {@code CUSTOM}.</li>
 * <li>{@code timeIncludesLeapSeconds}: with {@code CUSTOM}, {@code true} (the default) if the count includes the leap
 * seconds since the epoch, {@code false} if it does not.</li>
 * <li>{@code pField} (legacy name {@code implicitPField}): the first octet of an implicit P-field. The packet then
 * carries only the time value. Without this key the P-field is explicit: it precedes the time value in each
 * packet.</li>
 * <li>{@code pFieldCont} (legacy name {@code implicitPFieldCont}): the second octet of an implicit P-field, used when
 * the extension flag (0x80) of {@code pField} is set.</li>
 * <li>{@code expectedPField}: with an explicit P-field only, the first P-field octet (0 to 255) every packet must
 * carry. The time value is decoded with the layout it announces. A packet with another P-field is rejected: the
 * decoder throws an {@link org.yamcs.mdb.XtceProcessingException}, and Yamcs sends a warning event and stops decoding
 * the packet. Without this key the decoder follows the layout that each packet's P-field announces.</li>
 * <li>{@code expectedPFieldCont}: the second octet (0 to 127) of the expected P-field. Required when the extension
 * flag (0x80) of {@code expectedPField} is set, not allowed otherwise.</li>
 * <li>{@code tcoService}: the name of a {@link TimeCorrelationService} of the instance. The raw on-board count is then
 * converted with that service instead of the epoch.</li>
 * </ul>
 * The P-field check uses its own keys rather than {@code pField}. An older Yamcs build ignores keys it does not know,
 * so an MDB written with {@code expectedPField} still decodes the explicit P-field there, only without the check. With
 * {@code pField} an older build would read the P-field octets as part of the time value.
 */
public class TimeBinaryDecoder extends AbstractDataDecoder {

    final CucTimeDecoder timeDecoder;
    final protected TimeEpochs timeEpoch;

    // if timeEpoch is CUSTOM, the following two are used
    // customEpoch is a Yamcs instant if customEpochIncludeLeapSecond = true
    // and is a unix time if customEpochIncludeLeapSecond=false
    protected long customEpoch;
    protected boolean customEpochIncludeLeapSecond;

    final TimeCorrelationService tcoService;
    final AlgorithmExecutionContext ctx;

    // PIXXEL: the P-field that each packet must carry when the P-field is explicit; -1 when it is not checked
    static final String EXPECTED_PFIELD = "expectedPField";
    static final String EXPECTED_PFIELD_CONT = "expectedPFieldCont";
    final int expectedPField;
    final int expectedPFieldCont;

    public TimeBinaryDecoder(CustomAlgorithm alg, AlgorithmExecutionContext ctx, Map<String, Object> conf) {
        this(alg, ctx, conf, TimeBinaryEncoder.findTcoService(ctx, YConfiguration.wrap(conf)));
    }

    TimeBinaryDecoder(CustomAlgorithm alg, AlgorithmExecutionContext ctx, Map<String, Object> conf,
            TimeCorrelationService tcoService) {
        YConfiguration yc = YConfiguration.wrap(conf);
        this.ctx = ctx;
        TimeDecoderType type = yc.getEnum("type", TimeDecoderType.class, TimeDecoderType.CUC);

        // PIXXEL: optional check of an explicit P-field
        expectedPField = yc.containsKey(EXPECTED_PFIELD) ? getOctet(yc, EXPECTED_PFIELD, 0xFF) : -1;
        expectedPFieldCont = yc.containsKey(EXPECTED_PFIELD_CONT) ? getOctet(yc, EXPECTED_PFIELD_CONT, 0x7F) : -1;
        checkExpectedPField(yc);

        timeDecoder = switch (type) {
            case CUC -> {
                if (expectedPField >= 0) {
                    // PIXXEL: after the check, the time value is decoded with the expected layout
                    yield new CucTimeDecoder(expectedPField, expectedPFieldCont);
                }
                int pField = TimeBinaryEncoder.getPField(yc, "pField", "implicitPField", -1);
                int pFieldCont = TimeBinaryEncoder.getPField(yc, "pFieldCont", "implicitPFieldCont", -1);
                yield new CucTimeDecoder(pField, pFieldCont);
            }
            default -> {
                throw new UnsupportedOperationException("unknown time decoder type " + type);
            }
        };
        timeEpoch = yc.getEnum("epoch", TimeEpochs.class, TimeEpochs.NONE);
        if (timeEpoch == TimeEpochs.CUSTOM) {
            customEpochIncludeLeapSecond = yc.getBoolean("timeIncludesLeapSeconds", true);
            String epochs = yc.getString("epochUTC");
            customEpoch = TimeEncoding.parse(epochs);
            if (!customEpochIncludeLeapSecond) {
                customEpoch = TimeEncoding.toUnixMillisec(customEpoch);
            }
        }

        this.tcoService = tcoService;
        if (expectedPField >= 0) {
            checkExpectedLayout();
        }
    }

    private static int getOctet(YConfiguration yc, String key, int max) {
        int value = yc.getInt(key);
        if (value < 0 || value > max) {
            throw new ConfigurationException(key + " must be between 0 and " + max + ", got " + value);
        }
        return value;
    }

    private void checkExpectedPField(YConfiguration yc) {
        if (expectedPField < 0) {
            if (expectedPFieldCont >= 0) {
                throw new ConfigurationException(EXPECTED_PFIELD_CONT + " requires " + EXPECTED_PFIELD);
            }
            return;
        }
        for (String key : List.of("pField", "implicitPField", "pFieldCont", "implicitPFieldCont")) {
            if (yc.containsKey(key)) {
                throw new ConfigurationException(EXPECTED_PFIELD
                        + " checks an explicit P-field and cannot be used with " + key
                        + ", which sets an implicit P-field");
            }
        }
        // CCSDS 301.0-B-4 §3.2.2: the extension flag (0x80) of the first P-field octet announces a second octet
        boolean extended = (expectedPField & 0x80) != 0;
        if (extended && expectedPFieldCont < 0) {
            throw new ConfigurationException(EXPECTED_PFIELD + " " + hex(expectedPField)
                    + " has the extension flag (0x80) set and requires " + EXPECTED_PFIELD_CONT);
        }
        if (!extended && expectedPFieldCont >= 0) {
            throw new ConfigurationException(EXPECTED_PFIELD_CONT + " requires the extension flag (0x80) in "
                    + EXPECTED_PFIELD + ", which is " + hex(expectedPField));
        }
    }

    /**
     * Rejects an expected P-field whose layout {@link CucTimeDecoder} cannot decode: at most 6 basic time octets with
     * an epoch, at most 8 octets in all for the raw count (with {@code tcoService} or the epoch {@code NONE}).
     */
    private void checkExpectedLayout() {
        // CCSDS 301.0-B-4 §3.2.2: octets of basic and fractional time announced by the P-field and its extension
        int basicOctets = 1 + ((expectedPField >> 2) & 3);
        int fractionalOctets = expectedPField & 3;
        if ((expectedPField & 0x80) != 0) {
            basicOctets += (expectedPFieldCont >> 5) & 3;
            fractionalOctets += (expectedPFieldCont >> 2) & 7;
        }
        String layout = EXPECTED_PFIELD + " " + formatPField(expectedPField, expectedPFieldCont) + " announces "
                + basicOctets + " basic and " + fractionalOctets + " fractional time octets";
        if (tcoService != null || timeEpoch == TimeEpochs.NONE) {
            if (basicOctets + fractionalOctets > 8) {
                throw new ConfigurationException(
                        layout + "; at most 8 octets in all are supported with tcoService or the epoch NONE");
            }
        } else if (basicOctets > 6) {
            throw new ConfigurationException(layout + "; at most 6 basic time octets are supported with an epoch");
        }
    }

    /**
     * Reads the P-field of the packet and rejects the packet if it differs from the expected one.
     */
    private void checkPField(ByteSupplier suppl, ContainerProcessingContext pcontext) {
        int received = suppl.getAsByte() & 0xFF;
        if (received != expectedPField) {
            throw new ContainerDecodingException(pcontext, "CUC P-field mismatch: expected "
                    + formatPField(expectedPField, expectedPFieldCont) + ", received " + hex(received));
        }
        // CCSDS 301.0-B-4 §3.2.2: a second P-field octet follows when the extension flag (0x80) is set
        if ((received & 0x80) != 0) {
            int receivedCont = suppl.getAsByte() & 0xFF;
            if (receivedCont != expectedPFieldCont) {
                throw new ContainerDecodingException(pcontext, "CUC P-field mismatch: expected "
                        + formatPField(expectedPField, expectedPFieldCont) + ", received "
                        + formatPField(received, receivedCont));
            }
        }
    }

    private static String formatPField(int pField, int pFieldCont) {
        return pFieldCont < 0 ? hex(pField) : hex(pField) + " " + hex(pFieldCont);
    }

    private static String hex(int octet) {
        return String.format("0x%02X", octet);
    }

    protected long shiftFromEpoch(long t) {
        switch (timeEpoch) {
        case GPS:
            return TimeEncoding.fromGpsMillisec(t);
        case J2000:
            return TimeEncoding.fromJ2000Millisec(t);
        case TAI:
            return TimeEncoding.fromTaiMillisec(t);
        case UNIX:
            return TimeEncoding.fromUnixMillisec(t);
        case CUSTOM:
            if (customEpochIncludeLeapSecond) {
                return customEpoch + t;
            } else {
                return TimeEncoding.fromUnixMillisec(customEpoch + t);
            }
        default:
            throw new IllegalStateException("Unknown epoch " + timeEpoch);
        }
    }

    @Override
    public Value extractRaw(DataEncoding de, ContainerProcessingContext pcontext, BitBuffer buf) {
        ByteOrder previousOrder = buf.getByteOrder();
        buf.setByteOrder(ByteOrder.BIG_ENDIAN);

        // A CUC field can begin between octets in a packed telemetry record.
        ByteSupplier suppl = () -> (byte) buf.getBits(Byte.SIZE);
        try {
            if (expectedPField >= 0) {
                // PIXXEL: a P-field other than the agreed one would shift every field after the time
                checkPField(suppl, pcontext);
            }
            long obt;
            if (tcoService != null) {
                long raw = timeDecoder.decodeRaw(suppl);
                Instant time = tcoService.getHistoricalTime(Instant.get(pcontext.getGenerationTime()), raw);
                if (time == Instant.INVALID_INSTANT) {
                    throw new IllegalStateException("Time correlation coefficients not available");
                }
                obt = time.getMillis();
            } else if (timeEpoch == TimeEpochs.NONE) {
                obt = timeDecoder.decodeRaw(suppl);
            } else {
                obt = shiftFromEpoch(timeDecoder.decode(suppl));
            }
            return ValueUtility.getTimestampValue(obt);
        } finally {
            buf.setByteOrder(previousOrder);
        }
    }
}
