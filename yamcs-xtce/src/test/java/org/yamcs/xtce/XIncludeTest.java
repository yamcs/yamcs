package org.yamcs.xtce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;

import javax.xml.stream.XMLStreamException;

import org.junit.jupiter.api.Test;
import org.yamcs.xtce.xml.XtceLoadException;
import org.yamcs.xtce.xml.XtceStaxReader;

public class XIncludeTest {

    static final String DIR = "src/test/resources/xinclude/";

    @Test
    public void testIncludes() throws Exception {
        try (var reader = new XtceStaxReader(DIR + "main.xml")) {
            SpaceSystem ss = reader.readXmlDocument();
            assertEquals("Main", ss.getName());

            // tm.xml is spliced into Main, not added as a subsystem
            assertNotNull(ss.getParameter("in"));
            assertNotNull(ss.getParameter("out"));
            assertEquals(1, ss.getSubSystems().size());

            // sub/child.xml includes ../types.xml (relative to itself)
            SpaceSystem child = ss.getSubsystem("Child");
            Parameter temperature = child.getParameter("temperature");
            assertNotNull(temperature);
            assertTrue(temperature.getParameterType() instanceof FloatParameterType);

            String js = Files.readString(Paths.get(DIR, "double.js"));
            CustomAlgorithm algo = (CustomAlgorithm) ss.getAlgorithm("double");
            assertEquals(js.strip(), algo.getAlgorithmText().strip());

            Set<Path> included = reader.getIncludedFiles();
            assertEquals(4, included.size());
            assertTrue(included.contains(Paths.get(DIR, "types.xml").toAbsolutePath().normalize()));
        }
    }

    @Test
    public void testNoIncludes() throws Exception {
        try (var reader = new XtceStaxReader("src/test/resources/BogusSAT-1.xml")) {
            reader.readXmlDocument();
            assertTrue(reader.getIncludedFiles().isEmpty());
        }
    }

    @Test
    public void testFallback() throws Exception {
        try (var reader = new XtceStaxReader(DIR + "fallback.xml")) {
            SpaceSystem ss = reader.readXmlDocument();
            assertTrue(ss.getParameterType("float_t") instanceof FloatParameterType);
            Parameter p = ss.getParameter("fromFallback");
            assertNotNull(p);
            assertTrue(p.getParameterType() instanceof FloatParameterType);

            CustomAlgorithm algo = (CustomAlgorithm) ss.getAlgorithm("algo");
            assertEquals("// no code", algo.getAlgorithmText().strip());
        }
    }

    @Test
    public void testTwoFallbacks() {
        var e = assertError("two-fallbacks.xml");
        assertTrue(e.getMessage().contains("more than one xi:fallback"), e.getMessage());
    }

    @Test
    public void testMissingFile() {
        var e = assertError("missing.xml");
        assertTrue(e.getMessage().contains("file not found"), e.getMessage());
        assertTrue(e.getMessage().contains("does-not-exist.xml"), e.getMessage());
    }

    @Test
    public void testCycle() {
        var e = assertError("cycle-a.xml");
        assertTrue(e.getMessage().contains("recursive inclusion"), e.getMessage());
    }

    @Test
    public void testXpointer() {
        var e = assertError("xpointer.xml");
        assertTrue(e.getMessage().contains("xpointer"), e.getMessage());
    }

    @Test
    public void testRemote() {
        var e = assertError("remote.xml");
        assertTrue(e.getMessage().contains("only local files"), e.getMessage());
    }

    @Test
    public void testErrorLocationInIncludedFile() throws Exception {
        try (var reader = new XtceStaxReader(DIR + "error-main.xml")) {
            var e = assertThrows(XtceLoadException.class, reader::readXmlDocument);
            assertTrue(e.getFileName().endsWith("error-included.xml"), e.getFileName());
            assertEquals(5, e.getLocation().getLineNumber());
        }
    }

    private XMLStreamException assertError(String file) {
        return assertThrows(XMLStreamException.class, () -> {
            try (var reader = new XtceStaxReader(DIR + file)) {
                reader.readXmlDocument();
            }
        });
    }
}
