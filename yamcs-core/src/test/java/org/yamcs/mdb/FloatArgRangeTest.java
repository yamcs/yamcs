package org.yamcs.mdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.yamcs.ErrorInCommand;
import org.yamcs.ProcessorConfig;
import org.yamcs.YConfiguration;
import org.yamcs.utils.StringConverter;
import org.yamcs.utils.ValueUtility;
import org.yamcs.xtce.Argument;
import org.yamcs.xtce.FloatArgumentType;
import org.yamcs.xtce.MetaCommand;

/**
 * A 32-bit float argument with a valid range ending at 0.2 must accept 0.2 (issue #622).
 */
public class FloatArgRangeTest {

    private Mdb mdb;
    private MetaCommandProcessor metaCommandProcessor;

    @BeforeEach
    public void setup() {
        YConfiguration.setupTest(null);
        mdb = MdbFactory.createInstanceByConfig("FloatArgRangeTest");
        metaCommandProcessor = new MetaCommandProcessor(new ProcessorData("test", mdb, new ProcessorConfig()));
    }

    @Test
    public void testFloat32UpperBound() throws ErrorInCommand {
        MetaCommand mc = mdb.getMetaCommand("/FloatArgRangeTest/cmd32");
        String expected = StringConverter.arrayToHexString(floatBytes(0.2f));

        assertEquals(expected, build(mc, Map.of()));
        assertEquals(expected, build(mc, Map.of("speed", "0.2")));
        assertEquals(expected, build(mc, Map.of("speed", 0.2)));
        assertThrows(ErrorInCommand.class, () -> build(mc, Map.of("speed", "0.2001")));
        assertThrows(ErrorInCommand.class, () -> build(mc, Map.of("speed", "-0.0001")));
    }

    @Test
    public void testFloat64UpperBound() throws ErrorInCommand {
        MetaCommand mc = mdb.getMetaCommand("/FloatArgRangeTest/cmd64");
        build(mc, Map.of());
        build(mc, Map.of("speed", "0.2"));
        assertThrows(ErrorInCommand.class, () -> build(mc, Map.of("speed", "0.20000000298023224")));
    }

    @Test
    public void testInitialValueToString() {
        Argument arg = mdb.getMetaCommand("/FloatArgRangeTest/cmd32").getArgument("speed");
        assertEquals("0.2", arg.getArgumentType().toString(arg.getInitialValue()));

        arg = mdb.getMetaCommand("/FloatArgRangeTest/cmd64").getArgument("speed");
        assertEquals("0.2", arg.getArgumentType().toString(arg.getInitialValue()));
    }

    @Test
    public void testFloat32ValueRangeCheck() {
        var range = ((FloatArgumentType) mdb.getMetaCommand("/FloatArgRangeTest/cmd32")
                .getArgument("speed").getArgumentType()).getValidRange();
        assertTrue(ValidRangeChecker.checkFloatRange(range, ValueUtility.getFloatValue(0.2f)));
        assertFalse(ValidRangeChecker.checkFloatRange(range, ValueUtility.getFloatValue(Math.nextUp(0.2f))));
        assertFalse(ValidRangeChecker.checkFloatRange(range, ValueUtility.getDoubleValue(0.2f)));
    }

    private String build(MetaCommand mc, Map<String, Object> args) throws ErrorInCommand {
        byte[] b = metaCommandProcessor.buildCommand(mc, new HashMap<>(args), 0).getCmdPacket();
        return StringConverter.arrayToHexString(b);
    }

    private static byte[] floatBytes(float f) {
        return java.nio.ByteBuffer.allocate(4).putFloat(f).array();
    }
}
