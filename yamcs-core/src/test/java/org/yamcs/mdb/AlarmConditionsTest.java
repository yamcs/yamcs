package org.yamcs.mdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.yamcs.protobuf.Pvalue.MonitoringResult.CRITICAL;
import static org.yamcs.protobuf.Pvalue.MonitoringResult.DISTRESS;
import static org.yamcs.protobuf.Pvalue.MonitoringResult.IN_LIMITS;
import static org.yamcs.protobuf.Pvalue.MonitoringResult.SEVERE;
import static org.yamcs.protobuf.Pvalue.MonitoringResult.WARNING;
import static org.yamcs.protobuf.Pvalue.MonitoringResult.WATCH;

import java.io.File;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;

import javax.xml.XMLConstants;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.SchemaFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yamcs.Processor;
import org.yamcs.ProcessorConfig;
import org.yamcs.YConfiguration;
import org.yamcs.alarms.AlarmReporter;
import org.yamcs.events.EventProducerFactory;
import org.yamcs.parameter.LastValueCache;
import org.yamcs.parameter.ParameterProcessorManager;
import org.yamcs.parameter.ParameterRequestManager;
import org.yamcs.parameter.ParameterValue;
import org.yamcs.parameter.ParameterValueList;
import org.yamcs.protobuf.Event.EventSeverity;
import org.yamcs.protobuf.Pvalue.MonitoringResult;
import org.yamcs.protobuf.Pvalue.RangeCondition;
import org.yamcs.utils.TimeEncoding;
import org.yamcs.xtce.BooleanParameterType;
import org.yamcs.xtce.NumericAlarm;
import org.yamcs.xtce.Parameter;
import org.yamcs.xtce.util.DoubleRange;
import org.yamcs.yarch.protobuf.Db.Event;

public class AlarmConditionsTest {

    private static final String FILE = "src/test/resources/xtce/alarm-conditions.xml";

    @TempDir
    Path tempDir;

    private Mdb mdb;
    private ParameterAlarmChecker checker;
    private ProcessorData pdata;
    private LastValueCache lastValueCache;
    private XtceTmExtractor extractor;

    @BeforeEach
    public void before() throws Exception {
        YConfiguration.setupTest(null);
        init(FILE);
    }

    @AfterEach
    public void after() {
        EventProducerFactory.setMockup(false);
    }

    private void init(String file) throws Exception {
        mdb = MdbFactory.createInstance(
                List.of(YConfiguration.wrap(Map.of("type", "xtce", "spec", file))), false, false);
        ParameterProcessorManager ppm = mock(ParameterProcessorManager.class);
        pdata = new ProcessorData("test", mdb, new ProcessorConfig());
        lastValueCache = pdata.getLastValueCache();
        when(ppm.getLastValueCache()).thenReturn(lastValueCache);
        checker = new ParameterAlarmChecker(ppm, pdata);
        extractor = new XtceTmExtractor(mdb, pdata);
        extractor.provideAll();
    }

    private Parameter param(String name) {
        return mdb.getParameter("/AlarmConditions/" + name);
    }

    private ParameterValueList process(int mode, int flag, int version, int state, float temp) {
        byte[] buf = ByteBuffer.allocate(8).put((byte) mode).put((byte) flag).put((byte) version).put((byte) state)
                .putFloat(temp).array();
        return process(buf, "packet");
    }

    private ParameterValueList process(byte[] buf, String container) {
        long now = TimeEncoding.getWallclockTime();
        ContainerProcessingResult cpr = extractor.processPacket(buf, now, now, 0,
                mdb.getSequenceContainer("/AlarmConditions/" + container));
        checker.performAlarmChecking(cpr, cpr.getTmParams().iterator());
        lastValueCache.addAll(cpr.getTmParams());
        return cpr.getTmParams();
    }

    private String replaceInFile(String target, String replacement) throws Exception {
        String xml = Files.readString(Path.of(FILE));
        assertTrue(xml.contains(target));
        Path file = tempDir.resolve("modified.xml");
        Files.writeString(file, xml.replace(target, replacement));
        return file.toString();
    }

    private void assertResult(MonitoringResult expected, ParameterValueList pvlist, String name) {
        assertEquals(expected, pvlist.getFirstInserted(param(name)).getMonitoringResult(), name);
    }

    @Test
    public void testBoolean() {
        assertResult(IN_LIMITS, process(0, 1, 7, 1, 20), "flag");
        assertResult(WARNING, process(0, 0, 7, 1, 20), "flag");
        assertResult(CRITICAL, process(3, 0, 7, 1, 20), "flag");
        assertResult(WATCH, process(9, 1, 7, 1, 20), "flag");
        assertResult(IN_LIMITS, process(9, 0, 7, 1, 20), "flag");
    }

    @Test
    public void testBooleanRawValue() {
        assertResult(IN_LIMITS, process(new byte[] { 0, 1 }, "packet2"), "payload");
        assertResult(WARNING, process(new byte[] { 0, 0 }, "packet2"), "payload");
    }

    @Test
    public void testConditionOnEarlierPacket() {
        ParameterValueList pvlist = process(0, 1, 7, 1, 60);
        assertResult(WARNING, pvlist, "temp");

        process(new byte[] { 1, 1 }, "packet2");
        assertResult(SEVERE, process(0, 1, 7, 1, 20), "temp");
        pvlist = process(0, 1, 7, 1, 60);
        assertResult(SEVERE, pvlist, "temp");
        assertEquals(RangeCondition.HIGH, pvlist.getFirstInserted(param("temp")).getRangeCondition());
    }

    @Test
    public void testOverrideKeepsConditions() {
        NumericAlarm alarm = new NumericAlarm();
        alarm.getStaticAlarmRanges().addWarningRange(new DoubleRange(0, 100));
        pdata.setDefaultNumericAlarm(param("temp"), alarm);

        assertResult(IN_LIMITS, process(0, 1, 7, 1, 60), "temp");
        assertResult(WATCH, process(3, 1, 7, 1, 60), "temp");
        assertResult(WARNING, process(3, 1, 7, 1, 160), "temp");
    }

    @Test
    public void testOverrideAfterRemovalKeepsConditions() {
        pdata.removeDefaultAlarm(param("temp"));
        pdata.setDefaultNumericAlarm(param("temp"), new NumericAlarm());

        assertResult(WATCH, process(3, 1, 7, 1, 60), "temp");
    }

    @Test
    public void testConditionThatCannotBeEvaluated() throws Exception {
        init(replaceInFile("<Comparison parameterRef=\"version\" comparisonOperator=\"!=\" value=\"7\"/>",
                "<BooleanExpression><Condition><ParameterInstanceRef parameterRef=\"version\"/>"
                        + "<ComparisonOperator>==</ComparisonOperator><Value>abc</Value></Condition></BooleanExpression>"));

        ParameterValueList pvlist = process(0, 0, 8, 1, 20);
        assertResult(IN_LIMITS, pvlist, "version");
        assertResult(WARNING, pvlist, "flag");
    }

    @Test
    public void testInvalidBooleanValue() throws Exception {
        String file = replaceInFile("value=\"0\" useCalibratedValue=\"false\"", "value=\"0\"");
        Exception e = assertThrows(Exception.class, () -> init(file));
        assertTrue(e.getMessage().contains("Invalid boolean value '0', should be 'True' or 'False'"), e.getMessage());
    }

    @Test
    public void testInteger() {
        assertResult(IN_LIMITS, process(0, 1, 7, 1, 20), "version");
        ParameterValueList pvlist = process(0, 1, 8, 1, 20);
        assertResult(SEVERE, pvlist, "version");
        assertNull(pvlist.getFirstInserted(param("version")).getRangeCondition());
        assertNull(pvlist.getFirstInserted(param("mode")).getMonitoringResult());
    }

    @Test
    public void testEnumerated() {
        assertResult(IN_LIMITS, process(0, 1, 7, 1, 20), "state");
        assertResult(WARNING, process(0, 1, 7, 0, 20), "state");
        assertResult(DISTRESS, process(3, 1, 7, 1, 20), "state");
        assertResult(DISTRESS, process(3, 1, 7, 0, 20), "state");
        assertResult(WATCH, process(9, 1, 7, 1, 20), "state");
        assertResult(SEVERE, process(9, 1, 7, 0, 20), "state");
    }

    @Test
    public void testFloatWithRangesAndConditions() {
        assertResult(IN_LIMITS, process(0, 1, 7, 1, 20), "temp");
        assertResult(WATCH, process(3, 1, 7, 1, 20), "temp");
        ParameterValueList pvlist = process(3, 1, 7, 1, 60);
        assertResult(WARNING, pvlist, "temp");
        assertEquals(RangeCondition.HIGH, pvlist.getFirstInserted(param("temp")).getRangeCondition());
    }

    @Test
    public void testDependentParameters() {
        assertEquals(Set.of(param("flag"), param("mode")), param("flag").getParameterType().getDependentParameters());
        assertEquals(Set.of(param("version")), param("version").getParameterType().getDependentParameters());
        assertEquals(Set.of(param("state"), param("mode")), param("state").getParameterType().getDependentParameters());
        assertEquals(Set.of(param("mode"), param("other")), param("temp").getParameterType().getDependentParameters());
    }

    @Test
    public void testExport() throws Exception {
        String xml = new XtceAssembler().toXtce(mdb, "/AlarmConditions", x -> true);
        SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI)
                .newSchema(new File("../yamcs-xtce/SpaceSystemV1.2.xsd"))
                .newValidator()
                .validate(new StreamSource(new StringReader(xml)));
        Path file = tempDir.resolve("export.xml");
        Files.writeString(file, xml);
        init(file.toString());
        BooleanParameterType flagType = (BooleanParameterType) param("flag").getParameterType();
        assertEquals(2, flagType.getDefaultAlarm().getMinViolations());

        testBoolean();
        testInteger();
        testEnumerated();
        testFloatWithRangesAndConditions();
        testDependentParameters();
    }

    @Test
    public void testEvents() throws Exception {
        EventProducerFactory.setMockup(true);
        Queue<Event> events = EventProducerFactory.getMockupQueue();
        Processor processor = mock(Processor.class);
        when(processor.getParameterRequestManager()).thenReturn(mock(ParameterRequestManager.class));
        AlarmReporter reporter = new AlarmReporter();
        reporter.init(processor, YConfiguration.emptyConfig(), null);
        checker.enableReporting(reporter);

        process(0, 1, 8, 1, 20);
        assertEquals(1, events.size());
        Event event = events.poll();
        assertEquals(EventSeverity.SEVERE, event.getSeverity());
        assertTrue(event.getMessage().contains("/AlarmConditions/version is in alarm"), event.getMessage());

        // minViolations is 2 for the flag
        process(0, 0, 8, 1, 20);
        assertEquals(0, events.size());
        process(0, 0, 8, 1, 20);
        assertEquals(EventSeverity.WARNING, events.poll().getSeverity());
        process(0, 1, 7, 1, 20);
        assertEquals(2, events.size());
    }
}
