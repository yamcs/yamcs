package org.yamcs.mdb;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.yamcs.ConfigurationException;
import org.yamcs.ProcessorConfig;
import org.yamcs.YConfiguration;
import org.yamcs.parameter.AggregateValue;
import org.yamcs.parameter.ArrayValue;
import org.yamcs.parameter.ContainerParameterValue;
import org.yamcs.parameter.ContainerParameterValue.MemberLocation;
import org.yamcs.parameter.ParameterValue;
import org.yamcs.parameter.ParameterValueList;
import org.yamcs.protobuf.Yamcs.Value.Type;
import org.yamcs.utils.TimeEncoding;
import org.yamcs.xtce.Parameter;
import org.yamcs.xtce.SequenceContainer;

public class ArrayTmTest {
    static Mdb mdb;
    long now = TimeEncoding.getWallclockTime();
    XtceTmExtractor extractor;
    static ProcessorData pdata;

    @BeforeAll
    public static void beforeClass() throws ConfigurationException {
        YConfiguration.setupTest(null);
        mdb = MdbFactory.createInstanceByConfig("ArrayTmTest");
        pdata = new ProcessorData("test", mdb, new ProcessorConfig());
    }

    @BeforeEach
    public void before() {
        extractor = new XtceTmExtractor(mdb);
        extractor.provideAll();
    }

    @Test
    public void testEmptyArray() {
        ByteBuffer bb = ByteBuffer.allocate(8);
        bb.putInt(0);
        ContainerProcessingResult cpr = processPacket(bb.array(), mdb.getSequenceContainer("/ArrayTmTest/packet1"));

        ParameterValueList pvl = cpr.getParameterResult();
        assertEquals(2, pvl.size());
        ParameterValue pv = pvl.getFirstInserted(param("n"));
        assertEquals(0, pv.getEngValue().getUint32Value());

        pv = pvl.getFirstInserted(param("array1"));
        ArrayValue ev = (ArrayValue) pv.getEngValue();
        assertArrayEquals(new int[] { 0 }, ev.getDimensions());
        assertEquals(Type.UINT32, ev.getElementType());

        ArrayValue rv = (ArrayValue) pv.getRawValue();
        assertArrayEquals(new int[] { 0 }, rv.getDimensions());
        assertEquals(Type.UINT32, rv.getElementType());
    }

    @Test
    public void testEmptyArray2() {
        ByteBuffer bb = ByteBuffer.allocate(8);
        bb.putInt(0);
        ContainerProcessingResult cpr = processPacket(bb.array(), mdb.getSequenceContainer("/ArrayTmTest/packet2"));

        ParameterValueList pvl = cpr.getParameterResult();
        assertEquals(2, pvl.size());
        ParameterValue pv = pvl.getFirstInserted(param("n"));
        assertEquals(0, pv.getEngValue().getUint32Value());

        pv = pvl.getFirstInserted(param("array2"));
        ArrayValue ev = (ArrayValue) pv.getEngValue();
        assertArrayEquals(new int[] { 0 }, ev.getDimensions());
        assertEquals(Type.DOUBLE, ev.getElementType());

        ArrayValue rv = (ArrayValue) pv.getRawValue();
        assertArrayEquals(new int[] { 0 }, rv.getDimensions());
        assertEquals(Type.UINT32, rv.getElementType());
    }

    @Test
    public void testEmptyArray3() {
        ByteBuffer bb = ByteBuffer.allocate(8);
        bb.putInt(0);
        ContainerProcessingResult cpr = processPacket(bb.array(), mdb.getSequenceContainer("/ArrayTmTest/packet3"));

        ParameterValueList pvl = cpr.getParameterResult();
        assertEquals(2, pvl.size());
        ParameterValue pv = pvl.getFirstInserted(param("n"));
        assertEquals(0, pv.getEngValue().getUint32Value());

        pv = pvl.getFirstInserted(param("array3"));
        ArrayValue ev = (ArrayValue) pv.getEngValue();
        assertArrayEquals(new int[] { 0 }, ev.getDimensions());
        assertEquals(Type.AGGREGATE, ev.getElementType());

        ArrayValue rv = (ArrayValue) pv.getRawValue();
        assertArrayEquals(new int[] { 0 }, rv.getDimensions());
        assertEquals(Type.AGGREGATE, rv.getElementType());
    }

    @Test
    public void testEmptyArray4() {
        ByteBuffer bb = ByteBuffer.allocate(8);
        bb.putInt(0);
        ContainerProcessingResult cpr = processPacket(bb.array(), mdb.getSequenceContainer("/ArrayTmTest/packet4"));

        ParameterValueList pvl = cpr.getParameterResult();
        assertEquals(2, pvl.size());
        ParameterValue pv = pvl.getFirstInserted(param("n"));
        assertEquals(0, pv.getEngValue().getUint32Value());

        pv = pvl.getFirstInserted(param("array4"));
        ArrayValue ev = (ArrayValue) pv.getEngValue();
        assertArrayEquals(new int[] { 0 }, ev.getDimensions());
        assertEquals(Type.AGGREGATE, ev.getElementType());

        ArrayValue rv = (ArrayValue) pv.getRawValue();
        assertArrayEquals(new int[] { 0 }, rv.getDimensions());
        assertEquals(Type.AGGREGATE, rv.getElementType());
    }

    @Test
    public void test1ElementArray() {
        ByteBuffer bb = ByteBuffer.allocate(8);
        bb.putInt(1);
        bb.putInt(5);
        ContainerProcessingResult cpr = processPacket(bb.array(), mdb.getSequenceContainer("/ArrayTmTest/packet1"));

        ParameterValueList pvl = cpr.getParameterResult();
        assertEquals(2, pvl.size());
        ParameterValue pv = pvl.getFirstInserted(param("array1"));
        ArrayValue ev = (ArrayValue) pv.getEngValue();
        assertArrayEquals(new int[] { 1 }, ev.getDimensions());
        assertEquals(5, ev.getElementValue(0).getUint32Value());
    }

    @Test
    public void test1ElementArray4() {
        ByteBuffer bb = ByteBuffer.allocate(12);
        bb.putInt(1);
        bb.putInt(5);
        bb.putInt(3);
        ContainerProcessingResult cpr = processPacket(bb.array(), mdb.getSequenceContainer("/ArrayTmTest/packet4"));

        ParameterValueList pvl = cpr.getParameterResult();
        assertEquals(2, pvl.size());
        ParameterValue pv = pvl.getFirstInserted(param("array4"));
        ArrayValue ev = (ArrayValue) pv.getEngValue();
        assertArrayEquals(new int[] { 1 }, ev.getDimensions());
        AggregateValue aggrv = (AggregateValue) ev.getElementValue(0);

        assertEquals(5, aggrv.getMemberValue("m1").getUint32Value());
        assertEquals("trei", aggrv.getMemberValue("m2").getStringValue());
    }

    @Test
    public void testMemberLocations() {
        ByteBuffer bb = ByteBuffer.allocate(20);
        bb.putInt(2);
        bb.putInt(5);
        bb.putInt(6);
        bb.putInt(7);
        bb.putInt(8);
        var sc = mdb.getSequenceContainer("/ArrayTmTest/packet3");

        var pv = (ContainerParameterValue) processPacket(bb.array(), sc).getParameterResult()
                .getFirstInserted(param("array3"));
        assertTrue(pv.getMemberLocations().isEmpty());

        extractor.getOptions().setRecordMemberLocations(true);
        pv = (ContainerParameterValue) processPacket(bb.array(), sc).getParameterResult()
                .getFirstInserted(param("array3"));
        assertEquals(32, pv.getAbsoluteBitOffset());
        assertEquals(128, pv.getBitSize());
        assertEquals(List.of(
                new MemberLocation("[0]", 32, 64),
                new MemberLocation("[0].m1", 32, 32),
                new MemberLocation("[0].m2", 64, 32),
                new MemberLocation("[1]", 96, 64),
                new MemberLocation("[1].m1", 96, 32),
                new MemberLocation("[1].m2", 128, 32)), pv.getMemberLocations());
    }

    private Parameter param(String name) {
        return mdb.getParameter("/ArrayTmTest/" + name);
    }

    private ContainerProcessingResult processPacket(byte[] buf, SequenceContainer sc) {
        return extractor.processPacket(buf, now, now, 0, sc);
    }
}
