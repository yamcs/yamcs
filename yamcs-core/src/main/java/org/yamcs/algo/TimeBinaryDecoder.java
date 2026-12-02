package org.yamcs.algo;

import java.util.Map;

import org.yamcs.ConfigurationException;
import org.yamcs.YConfiguration;
import org.yamcs.YamcsServer;
import org.yamcs.algorithms.AlgorithmExecutionContext;
import org.yamcs.mdb.AbstractDataDecoder;
import org.yamcs.mdb.ContainerProcessingContext;
import org.yamcs.parameter.Value;
import org.yamcs.tctm.AbstractPacketPreprocessor.TimeDecoderType;
import org.yamcs.tctm.ccsds.time.CucTimeDecoder;
import org.yamcs.time.Instant;
import org.yamcs.time.TimeCorrelationService;
import org.yamcs.time.TimeEpochConverter;
import org.yamcs.time.TimeEpochConverter.Epoch;
import org.yamcs.utils.BitBuffer;
import org.yamcs.utils.ByteSupplier;
import org.yamcs.utils.ValueUtility;
import org.yamcs.xtce.CustomAlgorithm;
import org.yamcs.xtce.DataEncoding;

/**
 * Can be used in BinaryParameterEncoding to decode binary data directly to absolute times
 * <p>
 * Unlike the pure XTCE based decoder, this one can use a time correlation service to convert between an on-board time
 * and Yamcs time.
 * <p>
 * If the {@code tcoService} option is not set, the binary time is relative to the epoch given by the {@code epoch}
 * option: GPS (default), TAI, J2000, UNIX or CUSTOM (together with {@code epochUTC} and
 * {@code timeIncludesLeapSeconds}). If the {@code tcoService} option is set, the epoch is not used.
 */
public class TimeBinaryDecoder extends AbstractDataDecoder {

    final CucTimeDecoder timeDecoder;
    final protected Epoch timeEpoch;
    // null if the tcoService is used
    final TimeEpochConverter epochConverter;
    final TimeCorrelationService tcoService;
    final AlgorithmExecutionContext ctx;

    public TimeBinaryDecoder(CustomAlgorithm alg, AlgorithmExecutionContext ctx, Map<String, Object> conf) {
        YConfiguration yc = YConfiguration.wrap(conf);
        this.ctx = ctx;
        TimeDecoderType type = yc.getEnum("type", TimeDecoderType.class, TimeDecoderType.CUC);

        timeDecoder = switch (type) {
        case CUC -> {
            int implicitPField = yc.getInt("implicitPField", -1);
            int implicitPFieldCont = yc.getInt("implicitPFieldCont", -1);
            yield new CucTimeDecoder(implicitPField, implicitPFieldCont);
        }
        default -> {
            throw new UnsupportedOperationException("unknown time decoder type " + type);
        }
        };
        timeEpoch = yc.getEnum("epoch", Epoch.class, Epoch.GPS);
        if (yc.containsKey("tcoService")) {
            String tcoServiceName = yc.getString("tcoService");
            String yamcsInstance = ctx.getProcessorData().getYamcsInstance();
            tcoService = YamcsServer.getServer().getInstance(yamcsInstance)
                    .getService(TimeCorrelationService.class, tcoServiceName);
            if (tcoService == null) {
                throw new ConfigurationException(
                        "Cannot find a time correlation service with name " + tcoServiceName);
            }
            epochConverter = null;
        } else {
            if (timeEpoch == Epoch.NONE) {
                throw new ConfigurationException("'epoch: NONE' requires a time correlation service, "
                        + "set with the 'tcoService' option");
            }
            tcoService = null;
            epochConverter = TimeEpochConverter.fromConfig(yc);
        }
    }

    @Override
    public Value extractRaw(DataEncoding de, ContainerProcessingContext pcontext, BitBuffer buf) {
        var suppl = new ByteSupplier() {
            @Override
            public byte getAsByte() {
                return buf.getByte();
            }
        };

        long t;
        if (tcoService != null) {
            long obt = timeDecoder.decodeRaw(suppl);
            long genTime = pcontext.getGenerationTime();
            t = tcoService.getHistoricalTime(Instant.get(genTime), obt).getMillis();
        } else {
            t = epochConverter.toInstant(timeDecoder.decode(suppl));
        }

        return ValueUtility.getTimestampValue(t);
    }
}
