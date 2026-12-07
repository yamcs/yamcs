package org.yamcs.mdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import javax.xml.XMLConstants;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.SchemaFactory;

import org.junit.jupiter.api.Test;
import org.yamcs.YConfiguration;
import org.yamcs.xtce.Algorithm;
import org.yamcs.xtce.AggregateMemberInstanceRef;
import org.yamcs.xtce.ArrayParameterType;
import org.yamcs.xtce.BinaryDataEncoding;
import org.yamcs.xtce.BinaryParameterType;
import org.yamcs.xtce.Container;
import org.yamcs.xtce.DynamicIntegerValue;
import org.yamcs.xtce.MetaCommand;
import org.yamcs.xtce.Parameter;
import org.yamcs.xtce.SequenceContainer;
import org.yamcs.xtce.SequenceEntry;
import org.yamcs.xtce.SpaceSystem;
import org.yamcs.xtce.xml.XtceAliasSet;

public class XtceAssemblerTest {
    String name;
    Field field;

    static void writeMdb(Mdb mdb, String filename, String topSS, Predicate<String> filter) throws IOException {
        String xml = new XtceAssembler().toXtce(mdb, topSS, filter);
        File f = new File(filename);

        try (FileWriter fw = new FileWriter(f)) {
            fw.write(xml);
        }
    }

    @Test
    public void test1() throws Exception {
        verify("src/test/resources/xtce/BogusSAT-2.xml");
    }

    @Test
    public void test2() throws Exception {
        verify("src/test/resources/xtce/ref-xtce.xml");
    }

    @Test
    public void testArrays() throws Exception {
        verify("src/test/resources/xtce/array-tm.xml");
    }

    @Test
    public void testAggregateMemberArrayDimensions() throws Exception {
        verify("src/test/resources/xtce/array-in-array-tm.xml");
        verify("src/test/resources/xtce/aggregate-member-ancillary.xml");
    }

    @Test
    public void testAggregateMemberDimensionsAreSchemaValid() throws Exception {
        File fixture = new File("src/test/resources/xtce/aggregate-member-ancillary.xml");
        var schema = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
                .newSchema(new File("../yamcs-xtce/SpaceSystemV1.2.xsd"));
        schema.newValidator().validate(new StreamSource(fixture));
        Mdb mdb = MdbFactory.createInstance(List.of(YConfiguration.wrap(
                Map.of("type", "xtce", "spec", fixture.getPath()))), false, false);
        String xml = new XtceAssembler().toXtce(mdb, "/AggregateMemberAncillaryTest", x -> true);
        assertFalse(xml.contains("yamcs:aggregateMember"));
        assertTrue(xml.contains("Yamcs:AggregateMember"));
        schema.newValidator().validate(new StreamSource(new StringReader(xml)));
    }

    // Protect legacy import compatibility until the planned deprecation of the attribute reader.
    // New fixtures use ancillary data; only this migration test deliberately constructs the old attribute.
    @Test
    public void testLegacyAggregateMemberAttributeExportsAsAncillaryData() throws Exception {
        String xml = Files.readString(new File("src/test/resources/xtce/aggregate-member-ancillary.xml").toPath())
                .replace("<AncillaryData name=\"Yamcs:AggregateMember\">count</AncillaryData>", "")
                .replace("parameterRef=\"count\"", "parameterRef=\"count\" "
                        + "xmlns:yamcs=\"http://yamcs.org/schema/xtce\" yamcs:aggregateMember=\"true\"");
        File legacy = File.createTempFile("legacy-aggregate-member", ".xml");
        try {
            Files.writeString(legacy.toPath(), xml);
            Mdb mdb = MdbFactory.createInstance(List.of(YConfiguration.wrap(
                    Map.of("type", "xtce", "spec", legacy.getPath()))), false, false);
            var type = (ArrayParameterType) mdb.getParameterType("/AggregateMemberAncillaryTest/values_type");
            var size = (DynamicIntegerValue) type.getSize().get(0);
            assertInstanceOf(AggregateMemberInstanceRef.class, size.getDynamicInstanceRef());
            String exported = new XtceAssembler().toXtce(mdb, "/AggregateMemberAncillaryTest", x -> true);
            assertFalse(exported.contains("yamcs:aggregateMember"));
            assertTrue(exported.contains("Yamcs:AggregateMember"));
            SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
                    .newSchema(new File("../yamcs-xtce/SpaceSystemV1.2.xsd"))
                    .newValidator().validate(new StreamSource(new StringReader(exported)));
        } finally {
            legacy.delete();
        }
    }

    @Test
    public void testDynamicBinaryAndTimeArgument() throws Exception {
        verify("src/test/resources/xtce/binary-time-export.xml");
    }

    @Test
    public void testDynamicBinaryExport() throws Exception {
        Mdb mdb = MdbFactory.createInstance(Arrays.asList(YConfiguration.wrap(
                Map.of("type", "xtce", "spec", "src/test/resources/xtce/binary-time-export.xml"))), false, false);
        String xml = new XtceAssembler().toXtce(mdb, "/BinaryTimeExport", x -> true);

        assertTrue(xml.contains("<ParameterInstanceRef parameterRef=\"length\""), xml);
        assertTrue(xml.contains("<LinearAdjustment intercept=\"-48\" slope=\"8\""), xml);
        assertTrue(xml.contains("<ArgumentInstanceRef argumentRef=\"length\""), xml);
        assertTrue(xml.contains("<Encoding offset=\"10.0\""), xml);
    }

    @Test
    public void testLeadingSizeBinaryExport() throws Exception {
        Mdb mdb = MdbFactory.createInstance(Arrays.asList(YConfiguration.wrap(
                Map.of("type", "xtce", "spec", "src/test/resources/xtce/binary-time-export.xml"))), false, false);

        // XTCE files cannot describe a binary leading size, the spreadsheet loaders can
        SpaceSystem ss = mdb.getSpaceSystem("/BinaryTimeExport");
        Parameter p = mdb.getParameter("/BinaryTimeExport/data");
        BinaryParameterType oldType = (BinaryParameterType) p.getParameterType();
        BinaryParameterType newType = oldType.toBuilder()
                .setEncoding(new BinaryDataEncoding.Builder()
                        .setType(BinaryDataEncoding.Type.LEADING_SIZE)
                        .setSizeInBitsOfSizeTag(8))
                .build();
        ss.removeParameterType(oldType);
        ss.addParameterType(newType);
        p.setParameterType(newType);

        String xml = new XtceAssembler().toXtce(mdb, "/BinaryTimeExport", x -> true);
        assertTrue(xml.contains("org.yamcs.algo.LeadingSizeBinaryDecoder(8)"), xml);
        assertTrue(xml.contains("org.yamcs.algo.LeadingSizeBinaryEncoder(8)"), xml);

        File f = File.createTempFile("leading-size", ".xml");
        try (FileWriter fw = new FileWriter(f, StandardCharsets.UTF_8)) {
            fw.write(xml);
        }
        try {
            Mdb mdb2 = MdbFactory.createInstance(Arrays.asList(YConfiguration.wrap(
                    Map.of("type", "xtce", "spec", f.getAbsolutePath()))), false, false);
            BinaryDataEncoding encoding = (BinaryDataEncoding) ((BinaryParameterType) mdb2
                    .getParameter("/BinaryTimeExport/data").getParameterType()).getEncoding();
            assertNull(encoding.getDynamicSize());
            assertEquals("LeadingSizeBinaryDecoder", encoding.getFromBinaryTransformAlgorithm().getName());
            assertEquals("LeadingSizeBinaryEncoder", encoding.getToBinaryTransformAlgorithm().getName());
        } finally {
            f.delete();
        }
    }

    @Test
    public void testDimensionListIsSchemaValid() throws Exception {
        Mdb mdb = MdbFactory.createInstance(Arrays.asList(YConfiguration.wrap(
                Map.of("type", "xtce", "spec", "src/test/resources/xtce/array-tm.xml"))), false, false);
        String xml = new XtceAssembler().toXtce(mdb, "/ArrayTmTest", x -> true);

        SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
                .newSchema(new File("../yamcs-xtce/SpaceSystemV1.2.xsd"))
                .newValidator()
                .validate(new StreamSource(new StringReader(xml)));
    }

    private void verify(String filename) throws Exception {
        Map<String, Object> m1 = new HashMap<>();
        m1.put("type", "xtce");
        m1.put("spec", filename);

        List<YConfiguration> mdbConfigs1 = Arrays.asList(YConfiguration.wrap(m1));
        Mdb mdb1 = MdbFactory.createInstance(mdbConfigs1, false, false);

        String xml = new XtceAssembler().toXtce(mdb1);
        File f = File.createTempFile("test1", ".xml");

        try (FileWriter fw = new FileWriter(f, StandardCharsets.UTF_8)) {
            fw.write(xml);
        }

        Map<String, Object> m2 = new HashMap<>();
        m2.put("type", "xtce");
        m2.put("spec", f.getAbsolutePath());
        List<YConfiguration> mdbConfigs2 = Arrays.asList(YConfiguration.wrap(m2));
        Mdb mdb2 = MdbFactory.createInstance(mdbConfigs2, false, false);
        f.delete();

        compareDatabases(mdb1, mdb2);
    }

    private void compareDatabases(Mdb mdb1, Mdb mdb2) throws Exception {
        for (SpaceSystem ss1 : mdb1.getSpaceSystems()) {
            if (ss1.getName().startsWith(Mdb.YAMCS_SPACESYSTEM_NAME)) {
                continue;
            }
            SpaceSystem ss2 = mdb2.getSpaceSystem(ss1.getQualifiedName());
            assertNotNull(ss2, "Cannot find " + ss1.getQualifiedName() + " in db2");
            compareSpaceSystems(ss1, ss2);
        }
    }

    private void compareSpaceSystems(SpaceSystem ss1, SpaceSystem ss2) throws Exception {
        for (Parameter p1 : ss1.getParameters()) {
            Parameter p2 = ss2.getParameter(p1.getName());
            assertNotNull(p2, "Cannot find " + p1.getQualifiedName() + " in ss2");
            name = p1.getQualifiedName();
            compareObjects(p1, p2);
        }

        for (SequenceContainer sc1 : ss1.getSequenceContainers()) {
            SequenceContainer sc2 = ss2.getSequenceContainer(sc1.getName());
            assertNotNull(sc2, "Cannot find " + sc1.getQualifiedName() + " in ss2");
            compareContainer(sc1, sc2);
        }

        for (MetaCommand mc1 : ss1.getMetaCommands()) {
            MetaCommand mc2 = ss2.getMetaCommand(mc1.getName());
            name = mc1.getQualifiedName();
            assertNotNull(mc2, "Cannot find " + mc1.getQualifiedName() + " in ss2");
            compareObjects(mc1, mc2);
            compareContainer(mc1.getCommandContainer(), mc2.getCommandContainer());
        }

        for (Algorithm algo1 : ss1.getAlgorithms()) {
            Algorithm algo2 = ss2.getAlgorithm(algo1.getName());
            assertNotNull(algo2, "Cannot find " + algo1.getQualifiedName() + " in ss2");
            compareObjects(algo1, algo2);
        }
    }

    private void compareContainer(Container sc1, Container sc2) throws Exception {
        assertEquals(sc1.getEntryList().size(), sc2.getEntryList().size(),
                name + ": " + sc1.getQualifiedName() + " has a different number of entries");
        for (int i = 0; i < sc1.getEntryList().size(); i++) {
            SequenceEntry se1 = sc1.getEntryList().get(i);
            SequenceEntry se2 = sc2.getEntryList().get(i);
            name = sc1.getName() + " " + se1 + "\n";
            compareObjects(se1, se2);
        }

        if (sc1.getBaseContainer() != null) {
            assertEquals(sc1.getBaseContainer().getQualifiedName(), sc2.getBaseContainer().getQualifiedName());
            if (sc1.getRestrictionCriteria() != null) {
                compareObjects(sc1.getRestrictionCriteria(), sc2.getRestrictionCriteria());
            }
        }
        compareLists(sc1.getAncillaryData(), sc2.getAncillaryData());
    }

    private void compareLists(List<?> l1, List<?> l2) throws Exception {
        if (l1 == null) {
            assertNull(l2);
            return;
        } else {
            assertNotNull(l2);
        }

        assertEquals(l1.size(), l2.size(), name);
        for (int i = 0; i < l1.size(); i++) {
            if (l1.get(i) instanceof String) {
                // e.g. the required attributes of a command verifier
                assertEquals(l1.get(i), l2.get(i), name);
            } else {
                compareObjects(l1.get(i), l2.get(i));
            }
        }
    }

    private void compareMaps(Map<?, ?> m1, Map<?, ?> m2) throws Exception {
        if (m1 == null) {
            assertNull(m2);
            return;
        } else {
            assertNotNull(m2);
        }

        for (Map.Entry<?, ?> me : m1.entrySet()) {
            Object v1 = me.getValue();
            Object v2 = m2.get(me.getKey());
            if (v1 == null && v2 != null) {
                fail(name + " value for key " + me.getKey() + " should be null");
            }
            if (v1 != null && v2 == null) {
                fail(name + " value for key " + me.getKey() + " should not be null");
            }
            compareObjects(v1, v2);
        }
    }

    private void compareAliases(XtceAliasSet set1, XtceAliasSet set2) {
        assertTrue(set1.getAliases().equals(set2.getAliases()));
    }

    @SuppressWarnings("rawtypes")
    private void compareObjects(Object o1, Object o2) throws Exception {
        Class c1 = o1.getClass();
        Class c2 = o2.getClass();
        while (true) {
            assertEquals(c1, c2);
            Field[] fa = c1.getDeclaredFields();
            for (Field f : fa) {
                field = f;
                f.setAccessible(true);
                Object o1c = f.get(o1);
                Object o2c = f.get(o2);
                if (o1c == null) {
                    assertNull(o2c, name + " " + o1 + " field: " + f.getName());
                } else if (o2c == null) {
                    fail(name + " " + o2 + " field: " + f.getName() + " is null, expected " + o1c);
                } else if (o1c instanceof List<?>) {
                    assertTrue(o2c instanceof List);
                    name = name + ": " + f.getName();
                    compareLists((List<?>) o1c, (List<?>) o2c);
                } else if (o1c instanceof Map<?, ?>) {
                    assertTrue(o2c instanceof Map);
                    name = name + ": " + f.getName();
                    compareMaps((Map<?, ?>) o1c, (Map<?, ?>) o2c);
                } else if (o1c instanceof Comparable<?>) {
                    assertEquals(o1c, o2c, name + " " + o1 + " field: " + f.getName());
                } else if (o1c instanceof ByteOrder) {
                    assertEquals(o1c, o2c, name + " " + o1 + " field: " + f.getName());
                } else if (o1c instanceof XtceAliasSet) {
                    compareAliases((XtceAliasSet) o1c, (XtceAliasSet) o2c);
                } else if (o1c instanceof MetaCommand || o1c instanceof Container || o1c instanceof Parameter) {
                    // these are already compared above
                } else if (o1c instanceof org.slf4j.jul.JDK14LoggerAdapter) {
                    // ignore
                } else {
                    compareObjects(o1c, o2c);
                }

            }
            c1 = c1.getSuperclass();
            c2 = c2.getSuperclass();
            if (c1 == null) {
                break;
            }
        }
    }

}
