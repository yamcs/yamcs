package org.yamcs.xtce;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.ByteOrder;
import java.util.List;

import javax.xml.stream.XMLStreamException;

import org.junit.jupiter.api.Test;
import org.yamcs.xtce.xml.XtceStaxReader;

public class TestBaseType {
    @Test
    public void test1() throws IllegalArgumentException, IllegalAccessException, XMLStreamException, IOException {
        try (XtceStaxReader reader = new XtceStaxReader("src/test/resources/basetype.xml")) {
            SpaceSystem ss = reader.readXmlDocument();

            FloatParameterType ptype = (FloatParameterType) ss.getParameterType("latitude_t");
            FloatDataEncoding encoding = (FloatDataEncoding) ptype.getEncoding();
            assertEquals(64, encoding.getSizeInBits());

            FloatArgumentType atype = (FloatArgumentType) ss.getArgumentType("temperature_t");
            encoding = (FloatDataEncoding) atype.getEncoding();
            assertEquals(64, encoding.getSizeInBits());

            ptype = (FloatParameterType) ss.getParameterType("latitude_rad_t");
            encoding = (FloatDataEncoding) ptype.getEncoding();
            assertEquals(64, encoding.getSizeInBits());
            assertEquals(ByteOrder.BIG_ENDIAN, encoding.byteOrder);

            PolynomialCalibrator calib = (PolynomialCalibrator) encoding.getDefaultCalibrator();
            assertArrayEquals(new double[] { 0, 0.01745329251994329576 }, calib.getCoefficients(), 1e-6);

            ptype = (FloatParameterType) ss.getParameterType("test_lsb");
            encoding = (FloatDataEncoding) ptype.getEncoding();
            assertEquals(64, encoding.getSizeInBits());
            assertEquals(ByteOrder.LITTLE_ENDIAN, encoding.byteOrder);

            calib = (PolynomialCalibrator) encoding.getDefaultCalibrator();
            assertArrayEquals(new double[] { 0, 0.01745329251994329576 }, calib.getCoefficients(), 1e-6);
        }
    }

    @Test
    public void testUnitSetInheritance() throws XMLStreamException, IOException {
        try (XtceStaxReader reader = new XtceStaxReader("src/test/resources/basetype.xml")) {
            SpaceSystem ss = reader.readXmlDocument();

            assertEquals(List.of("degrees"), units((BaseDataType) ss.getParameterType("latitude_inherited_t")));
            assertEquals(List.of("arcmin"), units((BaseDataType) ss.getParameterType("latitude_overridden_t")));
            assertEquals(List.of("degC"), units((BaseDataType) ss.getArgumentType("temperature_inherited_t")));
            assertEquals(List.of("K"), units((BaseDataType) ss.getArgumentType("temperature_overridden_t")));
        }
    }

    private static List<String> units(BaseDataType type) {
        return type.getUnitSet().stream().map(UnitType::getUnit).toList();
    }
}
