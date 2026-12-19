package org.yamcs.simulator.pus;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yamcs.FileBasedConfigurationResolver;
import org.yamcs.InitException;
import org.yamcs.ValidationException;
import org.yamcs.YConfiguration;
import org.yamcs.mdb.MdbFactory;
import org.yamcs.mdb.XtceTmExtractor;
import org.yamcs.parameter.ArrayValue;
import org.yamcs.simulator.SimulatorArgs;
import org.yamcs.simulator.SimulatorCommander;
import org.yamcs.utils.TimeEncoding;

import com.beust.jcommander.JCommander;

class PusMdbTelemetryTest {
    @TempDir
    Path directory;

    @Test
    void emitsMdbDefinedApidsAndPreservesPackedAndAbsoluteOffsets() throws IOException {
        TimeEncoding.setUp();
        Path file = directory.resolve("flight.xml");
        Files.writeString(file, FLIGHT_MDB);

        var telemetry = PusMdbTelemetry.load(xtce(file));
        assertEquals(25, telemetry.sourceDataOffset());
        assertEquals(1, telemetry.housekeeping().size());
        assertEquals(1, telemetry.events().size());
        var hk = telemetry.housekeeping().getFirst();
        assertEquals(19, hk.apid());
        assertEquals(3, hk.service());
        assertEquals(25, hk.subtype());
        assertEquals(42, hk.id());
        assertArrayEquals(new byte[] { 42, (byte) 0xA0, 0, 1, 0 }, hk.data());
        hk.data()[0] = 0;
        assertEquals(42, hk.data()[0]);
        var event = telemetry.events().getFirst();
        assertEquals(19, event.apid());
        assertEquals(5, event.service());
        assertEquals(2, event.subtype());
        assertEquals(7, event.id());
        assertArrayEquals(new byte[] { 7, 0x3F, (byte) 0x80, 0, 0, 1, 1 }, event.data());

        var mdb = MdbFactory.createInstance(xtce(file), false, false);
        var extractor = new XtceTmExtractor(mdb);
        extractor.provideAll();
        var packet = new PusTmPacket(hk.apid(), hk.data().length, hk.service(), hk.subtype());
        packet.getUserDataBuffer().put(hk.data());
        long now = TimeEncoding.getWallclockTime();
        var result = extractor.processPacket(packet.getBytes(), now, now, 0);
        var sample = result.getParameterResult().getFirstInserted(mdb.getParameter("/Flight/sample"));
        assertNotNull(sample);
        assertEquals(1, sample.getEngValue().toLong());

        packet = new PusTmPacket(event.apid(), event.data().length, event.service(), event.subtype());
        packet.getUserDataBuffer().put(event.data());
        result = extractor.processPacket(packet.getBytes(), now, now, 1);
        var counters = result.getParameterResult().getFirstInserted(mdb.getParameter("/Flight/counters"));
        assertNotNull(counters);
        var values = (ArrayValue) counters.getEngValue();
        assertArrayEquals(new int[] { 2 }, values.getDimensions());
        assertEquals(1, values.getElementValue(0).toLong());
        assertEquals(1, values.getElementValue(1).toLong());
    }

    @Test
    void forwardsTheLoaderTreeVerbatimToTheSimulatorProcess() throws Exception {
        var first = directory.resolve("flight.xml").toString();
        var second = directory.resolve("payload, engineering: \"v2\".xml").toString();
        var parsed = commandFor(Map.of("mdb", List.of(Map.of("type", "xtce", "spec", first,
                "subLoaders", List.of(Map.of("type", "xtce", "spec", second))))));

        var loaders = SimulatorCommander.decodeMdbLoaders(parsed.pusTelemetryMdbLoaders);
        assertEquals(1, loaders.size());
        assertEquals(first, loaders.getFirst().getString("spec"));
        var subLoaders = loaders.getFirst().getConfigList("subLoaders");
        assertEquals(1, subLoaders.size());
        assertEquals(second, subLoaders.getFirst().getString("spec"));
    }

    @Test
    void resolvesReportDefinitionsAcrossSiblingLoaders() throws IOException {
        Path flight = directory.resolve("flight.xml");
        Path payload = directory.resolve("payload.xml");
        writeFlightAndPayload();

        var telemetry = PusMdbTelemetry.load(xtce(flight, payload));
        assertEquals(List.of(42, 44), telemetry.housekeeping().stream().map(PusMdbTelemetry.Report::id).toList());
        assertArrayEquals(new byte[] { 44, 1, 0 }, telemetry.housekeeping().getLast().data());
        assertEquals(1, telemetry.events().size());
    }

    @Test
    void loadsTheMdbSpecLoaderTreeFromMdbYaml() throws Exception {
        TimeEncoding.setUp();
        writeFlightAndPayload();
        Files.createDirectories(directory.resolve("etc"));
        Files.writeString(directory.resolve("etc/mdb.yaml"), """
                Flight:
                  - type: xtce
                    spec: "%s"
                    subLoaders:
                      - type: xtce
                        spec: "%s"
                """.formatted(directory.resolve("flight.xml"), directory.resolve("payload.xml")));

        var previousResolver = YConfiguration.getResolver();
        try {
            YConfiguration.setResolver(new FileBasedConfigurationResolver(directory.resolve("etc")));
            YConfiguration.clearConfigs();
            var parsed = commandFor(Map.of("mdbSpec", "Flight"));

            var telemetry = PusMdbTelemetry.load(SimulatorCommander.decodeMdbLoaders(parsed.pusTelemetryMdbLoaders));
            assertEquals(List.of(42, 44), housekeepingIds(telemetry));
            assertEquals(1, telemetry.events().size());

            var unknown = new SimulatorCommander().getSpec()
                    .validate(YConfiguration.wrap(Map.of("pus", Map.of("telemetry", Map.of("mdbSpec", "Ground")))));
            var error = assertThrows(InitException.class, () -> new SimulatorCommander().init(null, "simulator", unknown));
            assertTrue(error.getMessage().contains("'Ground' is not defined in mdb.yaml"), error.getMessage());
        } finally {
            YConfiguration.setResolver(previousResolver);
            YConfiguration.clearConfigs();
        }
    }

    @Test
    void loadsAnInlineMdbLoaderTree() throws Exception {
        TimeEncoding.setUp();
        writeFlightAndPayload();
        var parsed = commandFor(Map.of("mdb", List.of(Map.of("type", "xtce",
                "spec", directory.resolve("flight.xml").toString(),
                "subLoaders", List.of(Map.of("type", "xtce", "spec", directory.resolve("payload.xml").toString()))))));

        var telemetry = PusMdbTelemetry.load(SimulatorCommander.decodeMdbLoaders(parsed.pusTelemetryMdbLoaders));
        assertEquals(List.of(42, 44), housekeepingIds(telemetry));
    }

    @Test
    void acceptsReportsUnderANodeThatAllowsAnyOfItsApids() throws IOException {
        TimeEncoding.setUp();
        Path file = directory.resolve("node.xml");
        Files.writeString(file, NODE_MDB);

        var telemetry = PusMdbTelemetry.load(xtce(file));

        var apidsById = new TreeMap<Integer, Integer>();
        for (var report : telemetry.housekeeping()) {
            apidsById.put(report.id(), report.apid());
        }
        assertEquals(Map.of(42, 19, 46, 20), apidsById, "both node APIDs are accepted; STRANGER's report is not");
        assertEquals(1, telemetry.events().size());
        assertEquals(25, telemetry.sourceDataOffset());
    }

    /**
     * ECSS-E-ST-70-41C §7.4.3.1a: every PUS TM packet but the time report has a secondary header, so the MDB
     * restricts the PUS packet to a set secondary-header flag. The simulator always sets it on ST[03] and ST[05].
     */
    @Test
    void reproducesTheSecondaryHeaderFlagOfThePusPacket() throws IOException {
        TimeEncoding.setUp();
        Path file = directory.resolve("pus.xml");
        Files.writeString(file, PUS_MDB);

        var telemetry = PusMdbTelemetry.load(xtce(file));

        assertEquals(List.of(42, 48), housekeepingIds(telemetry),
                "the raw flag 1 is accepted; NotPresent (structure 49) is never sent");
        assertEquals(1, telemetry.events().size());
        assertEquals(7, telemetry.events().getFirst().id());
        assertEquals(25, telemetry.sourceDataOffset());
        var hk = telemetry.housekeeping().stream().filter(report -> report.id() == 42).findFirst().orElseThrow();
        assertArrayEquals(new byte[] { 42, (byte) 0xA0, 0, 1, 0 }, hk.data());

        // Yamcs decodes the simulator's packet through the same condition.
        var mdb = MdbFactory.createInstance(xtce(file), false, false);
        var extractor = new XtceTmExtractor(mdb);
        extractor.provideAll();
        var packet = new PusTmPacket(hk.apid(), hk.data().length, hk.service(), hk.subtype());
        packet.getUserDataBuffer().put(hk.data());
        long now = TimeEncoding.getWallclockTime();
        var result = extractor.processPacket(packet.getBytes(), now, now, 0);
        var sample = result.getParameterResult().getFirstInserted(mdb.getParameter("/Flight/sample"));
        assertNotNull(sample);
        assertEquals(1, sample.getEngValue().toLong());
    }

    /** The Yamcs example and test MDBs name the flag SecHdrFlag. The simulator reads that name the same way. */
    @Test
    void reproducesTheSecondaryHeaderFlagNamedSecHdrFlag() throws IOException {
        TimeEncoding.setUp();
        Path file = directory.resolve("pus.xml");
        Files.writeString(file, PUS_MDB.replace("secondary_header", "SecHdrFlag"));

        var telemetry = PusMdbTelemetry.load(xtce(file));

        assertEquals(List.of(42, 48), housekeepingIds(telemetry));
        assertEquals(1, telemetry.events().size());
    }

    /**
     * A secondary-header value that the simulator cannot read skips only the report that compares it, with a
     * warning that names the report and the reason. The other reports still load.
     */
    @Test
    void skipsOnlyTheReportWhoseSecondaryHeaderValueCannotBeRead() throws IOException {
        TimeEncoding.setUp();
        Path file = directory.resolve("pus.xml");
        Files.writeString(file, UNREADABLE_FLAG_MDB);

        var warnings = new ArrayList<String>();
        var formatter = new SimpleFormatter();
        var handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    warnings.add(formatter.formatMessage(record));
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        // The simulator logs through slf4j-jdk14, so its warnings reach the java.util.logging logger of the class.
        var logger = Logger.getLogger(PusMdbTelemetry.class.getName());
        logger.addHandler(handler);
        PusMdbTelemetry telemetry;
        try {
            telemetry = PusMdbTelemetry.load(xtce(file));
        } finally {
            logger.removeHandler(handler);
        }

        assertEquals(List.of(42, 48), housekeepingIds(telemetry), "only structures 50 to 53 are skipped, and 49");
        assertEquals(1, telemetry.events().size());
        assertWarned(warnings, "/Flight/unknownLabelHk", "unknown boolean selector value Maybe");
        assertWarned(warnings, "/Flight/rawTextHk", "unknown boolean selector value Maybe");
        assertWarned(warnings, "/Flight/unencodedFlagHk", "raw boolean selector without an encoding");
        assertWarned(warnings, "/Flight/textFlagHk", "unsupported boolean selector value 1");
    }

    private static void assertWarned(List<String> warnings, String container, String reason) {
        for (var warning : warnings) {
            if (warning.contains("container " + container + ": ") && warning.contains(reason)) {
                return;
            }
        }
        fail("no warning that " + container + " was skipped because of '" + reason + "': " + warnings);
    }

    /** Sorted: a subloaded Payload container is named /Flight/Payload/..., which orders before /Flight/hk. */
    private static List<Integer> housekeepingIds(PusMdbTelemetry telemetry) {
        return telemetry.housekeeping().stream().map(PusMdbTelemetry.Report::id).sorted().toList();
    }

    private SimulatorArgs commandFor(Map<String, Object> telemetry) throws Exception {
        var commander = new SimulatorCommander();
        var config = commander.getSpec().validate(YConfiguration.wrap(Map.of("pus", Map.of("telemetry", telemetry))));
        commander.init(null, "simulator", config);
        List<String> command = commander.getConfig().getList("command");
        var parsed = new SimulatorArgs();
        JCommander.newBuilder().addObject(parsed).build().parse(command.subList(2, command.size()).toArray(String[]::new));
        return parsed;
    }

    /** Sibling top-level XTCE loaders, one per file. */
    private static List<YConfiguration> xtce(Path... files) {
        return Stream.of(files).map(file -> YConfiguration.wrap(Map.of("type", "xtce", "spec", file.toString())))
                .toList();
    }

    private void writeFlightAndPayload() throws IOException {
        Files.writeString(directory.resolve("flight.xml"), FLIGHT_MDB);
        Files.writeString(directory.resolve("payload.xml"), PAYLOAD_MDB);
    }

    @Test
    void rejectsMissingAmbiguousOrEmptyMdbSources() throws Exception {
        var commander = new SimulatorCommander();
        var spec = commander.getSpec();
        var both = YConfiguration.wrap(Map.of("pus", Map.of("telemetry",
                Map.of("mdbSpec", "Flight", "mdb", List.of(Map.of("type", "xtce", "spec", "flight.xml"))))));
        assertThrows(ValidationException.class, () -> spec.validate(both));
        var neither = YConfiguration.wrap(Map.of("pus", Map.of("telemetry", Map.of("housekeepingPeriodMillis", 200))));
        assertThrows(ValidationException.class, () -> spec.validate(neither));

        var emptyTree = spec.validate(YConfiguration.wrap(Map.of("pus", Map.of("telemetry", Map.of("mdb", List.of())))));
        assertThrows(InitException.class, () -> commander.init(null, "simulator", emptyTree));
    }

    private static final String PAYLOAD_MDB = """
            <SpaceSystem name="Payload" xmlns="http://www.omg.org/spec/XTCE/20180204">
              <TelemetryMetaData>
                <ContainerSet>
                  <SequenceContainer name="payloadHousekeeping">
                    <EntryList><ParameterRefEntry parameterRef="/Flight/sample"/></EntryList>
                    <BaseContainer containerRef="/Flight/hk"><RestrictionCriteria><ComparisonList>
                      <Comparison parameterRef="/Flight/ccsds_packet_id/apid" value="FLIGHT"/>
                      <Comparison parameterRef="/Flight/structure_id" value="44"/>
                    </ComparisonList></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                </ContainerSet>
              </TelemetryMetaData>
            </SpaceSystem>
            """;

    private static final String FLIGHT_MDB = """
            <SpaceSystem name="Flight" xmlns="http://www.omg.org/spec/XTCE/20180204">
              <TelemetryMetaData>
                <ParameterTypeSet>
                  <IntegerParameterType name="byte" signed="false">
                    <IntegerDataEncoding sizeInBits="8" encoding="unsigned"/>
                  </IntegerParameterType>
                  <EnumeratedParameterType name="Apid">
                    <IntegerDataEncoding sizeInBits="11" encoding="unsigned"/>
                    <EnumerationList><Enumeration value="19" label="FLIGHT"/></EnumerationList>
                  </EnumeratedParameterType>
                  <AggregateParameterType name="PacketId"><MemberList>
                    <Member name="apid" typeRef="Apid"/>
                  </MemberList></AggregateParameterType>
                  <EnumeratedParameterType name="Status">
                    <IntegerDataEncoding sizeInBits="3" encoding="unsigned"/>
                    <EnumerationList><Enumeration value="5" label="READY"/></EnumerationList>
                  </EnumeratedParameterType>
                  <IntegerParameterType name="word" signed="false">
                    <IntegerDataEncoding sizeInBits="16" encoding="unsigned" byteOrder="leastSignificantByteFirst"/>
                  </IntegerParameterType>
                  <FloatParameterType name="float">
                    <FloatDataEncoding sizeInBits="32" encoding="IEEE754_1985"/>
                  </FloatParameterType>
                  <ArrayParameterType name="counters" arrayTypeRef="byte">
                    <DimensionList><Dimension>
                      <StartingIndex><FixedValue>0</FixedValue></StartingIndex>
                      <EndingIndex><FixedValue>1</FixedValue></EndingIndex>
                    </Dimension></DimensionList>
                  </ArrayParameterType>
                  <BinaryParameterType name="variable"><BinaryDataEncoding/></BinaryParameterType>
                </ParameterTypeSet>
                <ParameterSet>
                  <Parameter name="ccsds_packet_id" parameterTypeRef="PacketId"/>
                  <Parameter name="pus_service_type" parameterTypeRef="byte"/>
                  <Parameter name="pus_subservice_type" parameterTypeRef="byte"/>
                  <Parameter name="structure_id" parameterTypeRef="byte"/>
                  <Parameter name="event_id" parameterTypeRef="byte"/>
                  <Parameter name="status" parameterTypeRef="Status"/>
                  <Parameter name="sample" parameterTypeRef="word"/>
                  <Parameter name="eventSample" parameterTypeRef="float"/>
                  <Parameter name="counters" parameterTypeRef="counters"/>
                  <Parameter name="unsupported" parameterTypeRef="variable"/>
                </ParameterSet>
                <ContainerSet>
                  <SequenceContainer name="root"><EntryList>
                    <ParameterRefEntry parameterRef="ccsds_packet_id"><LocationInContainerInBits referenceLocation="containerStart"><FixedValue>5</FixedValue></LocationInContainerInBits></ParameterRefEntry>
                    <ParameterRefEntry parameterRef="pus_service_type"><LocationInContainerInBits referenceLocation="containerStart"><FixedValue>56</FixedValue></LocationInContainerInBits></ParameterRefEntry>
                    <ParameterRefEntry parameterRef="pus_subservice_type"/>
                  </EntryList></SequenceContainer>
                  <SequenceContainer name="hk" abstract="true">
                    <EntryList><ParameterRefEntry parameterRef="structure_id"><LocationInContainerInBits referenceLocation="containerStart"><FixedValue>200</FixedValue></LocationInContainerInBits></ParameterRefEntry></EntryList>
                    <BaseContainer containerRef="root"><RestrictionCriteria><ComparisonList>
                      <Comparison parameterRef="pus_service_type" value="3"/>
                      <Comparison parameterRef="pus_subservice_type" value="25"/>
                    </ComparisonList></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                  <SequenceContainer name="event" abstract="true">
                    <EntryList><ParameterRefEntry parameterRef="event_id"><LocationInContainerInBits referenceLocation="containerStart"><FixedValue>200</FixedValue></LocationInContainerInBits></ParameterRefEntry></EntryList>
                    <BaseContainer containerRef="root"><RestrictionCriteria><ComparisonList>
                      <Comparison parameterRef="pus_service_type" value="5"/>
                      <Comparison parameterRef="pus_subservice_type" value="2"/>
                    </ComparisonList></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                  <SequenceContainer name="housekeeping">
                    <EntryList>
                      <ParameterRefEntry parameterRef="status"/>
                      <ParameterRefEntry parameterRef="sample"><LocationInContainerInBits referenceLocation="containerStart"><FixedValue>224</FixedValue></LocationInContainerInBits></ParameterRefEntry>
                    </EntryList>
                    <BaseContainer containerRef="hk"><RestrictionCriteria><BooleanExpression><ANDedConditions>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/apid"/><ComparisonOperator>==</ComparisonOperator><Value>FLIGHT</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="structure_id"/><ComparisonOperator>==</ComparisonOperator><Value>42</Value></Condition>
                    </ANDedConditions></BooleanExpression></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                  <SequenceContainer name="typedEvent">
                    <EntryList><ParameterRefEntry parameterRef="eventSample"/><ArrayParameterRefEntry parameterRef="counters"/></EntryList>
                    <BaseContainer containerRef="event"><RestrictionCriteria><ComparisonList>
                      <Comparison parameterRef="ccsds_packet_id/apid" value="FLIGHT"/>
                      <Comparison parameterRef="event_id" value="7"/>
                    </ComparisonList></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                  <SequenceContainer name="unsupportedHk">
                    <EntryList><ParameterRefEntry parameterRef="unsupported"/></EntryList>
                    <BaseContainer containerRef="hk"><RestrictionCriteria><ComparisonList>
                      <Comparison parameterRef="ccsds_packet_id/apid" value="FLIGHT"/>
                      <Comparison parameterRef="structure_id" value="43"/>
                    </ComparisonList></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                </ContainerSet>
              </TelemetryMetaData>
            </SpaceSystem>
            """;

    /**
     * FLIGHT_MDB with a node level, as the mission MDB generator writes it: the typed report bases inherit from
     * node_space_packet, which accepts a packet on any of the node's APIDs (FLIGHT or OTHER).
     */
    private static final String NODE_MDB = FLIGHT_MDB
            .replace("""
                    <EnumerationList><Enumeration value="19" label="FLIGHT"/></EnumerationList>""", """
                    <EnumerationList>
                      <Enumeration value="19" label="FLIGHT"/>
                      <Enumeration value="20" label="OTHER"/>
                      <Enumeration value="21" label="STRANGER"/>
                    </EnumerationList>""")
            .replace("""
                    <BaseContainer containerRef="root">""", """
                    <BaseContainer containerRef="node_space_packet">""")
            .replace("""
                  <SequenceContainer name="hk" abstract="true">""", """
                  <SequenceContainer name="node_space_packet" abstract="true">
                    <EntryList/>
                    <BaseContainer containerRef="root"><RestrictionCriteria><BooleanExpression><ORedConditions>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/apid"/><ComparisonOperator>==</ComparisonOperator><Value>FLIGHT</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/apid"/><ComparisonOperator>==</ComparisonOperator><Value>OTHER</Value></Condition>
                    </ORedConditions></BooleanExpression></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                  <SequenceContainer name="hk" abstract="true">""")
            .replace("""
                </ContainerSet>""", """
                  <SequenceContainer name="otherHk">
                    <EntryList><ParameterRefEntry parameterRef="sample"/></EntryList>
                    <BaseContainer containerRef="hk"><RestrictionCriteria><ComparisonList>
                      <Comparison parameterRef="ccsds_packet_id/apid" value="OTHER"/>
                      <Comparison parameterRef="structure_id" value="46"/>
                    </ComparisonList></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                  <SequenceContainer name="strangerHk">
                    <EntryList><ParameterRefEntry parameterRef="sample"/></EntryList>
                    <BaseContainer containerRef="hk"><RestrictionCriteria><ComparisonList>
                      <Comparison parameterRef="ccsds_packet_id/apid" value="STRANGER"/>
                      <Comparison parameterRef="structure_id" value="47"/>
                    </ComparisonList></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                </ContainerSet>""");

    /**
     * FLIGHT_MDB with the PUS header as pymdb writes it: the packet ID has the secondary-header flag, the time
     * report requires the time APID and no secondary header, and the PUS packet requires a secondary header.
     * Two more reports compare the flag by its raw value (structure 48) and require it absent (structure 49).
     */
    private static final String PUS_MDB = FLIGHT_MDB
            .replace("""
                    <EnumerationList><Enumeration value="19" label="FLIGHT"/></EnumerationList>""", """
                    <EnumerationList>
                      <Enumeration value="0" label="TIME"/>
                      <Enumeration value="19" label="FLIGHT"/>
                    </EnumerationList>""")
            .replace("""
                    <AggregateParameterType name="PacketId"><MemberList>""", """
                    <BooleanParameterType name="SecondaryHeader" zeroStringValue="NotPresent" oneStringValue="Present">
                      <IntegerDataEncoding sizeInBits="1" encoding="unsigned"/>
                    </BooleanParameterType>
                    <AggregateParameterType name="PacketId"><MemberList>
                      <Member name="secondary_header" typeRef="SecondaryHeader"/>""")
            // The packet ID now starts with the flag at bit 4 (CCSDS 133.0-B-2), so the APID stays at bit 5.
            .replace("<FixedValue>5</FixedValue>", "<FixedValue>4</FixedValue>")
            .replace("""
                    <BaseContainer containerRef="root">""", """
                    <BaseContainer containerRef="pus_space_packet">""")
            .replace("""
                  <SequenceContainer name="hk" abstract="true">""", """
                  <SequenceContainer name="pus_time_packet">
                    <EntryList/>
                    <BaseContainer containerRef="root"><RestrictionCriteria><BooleanExpression><ANDedConditions>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/apid" useCalibratedValue="true"/><ComparisonOperator>==</ComparisonOperator><Value>TIME</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/secondary_header" useCalibratedValue="true"/><ComparisonOperator>==</ComparisonOperator><Value>NotPresent</Value></Condition>
                    </ANDedConditions></BooleanExpression></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                  <SequenceContainer name="pus_space_packet" abstract="true">
                    <EntryList/>
                    <BaseContainer containerRef="root"><RestrictionCriteria><BooleanExpression>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/secondary_header" useCalibratedValue="true"/><ComparisonOperator>==</ComparisonOperator><Value>Present</Value></Condition>
                    </BooleanExpression></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                  <SequenceContainer name="hk" abstract="true">""")
            .replace("""
                </ContainerSet>""", """
                  <SequenceContainer name="rawFlagHk">
                    <EntryList><ParameterRefEntry parameterRef="sample"/></EntryList>
                    <BaseContainer containerRef="hk"><RestrictionCriteria><BooleanExpression><ANDedConditions>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/apid"/><ComparisonOperator>==</ComparisonOperator><Value>FLIGHT</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="structure_id"/><ComparisonOperator>==</ComparisonOperator><Value>48</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/secondary_header" useCalibratedValue="false"/><ComparisonOperator>==</ComparisonOperator><Value>1</Value></Condition>
                    </ANDedConditions></BooleanExpression></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                  <SequenceContainer name="headerlessHk">
                    <EntryList><ParameterRefEntry parameterRef="sample"/></EntryList>
                    <BaseContainer containerRef="hk"><RestrictionCriteria><ComparisonList>
                      <Comparison parameterRef="ccsds_packet_id/apid" value="FLIGHT"/>
                      <Comparison parameterRef="structure_id" value="49"/>
                      <Comparison parameterRef="ccsds_packet_id/secondary_header" value="NotPresent"/>
                    </ComparisonList></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                </ContainerSet>""");

    /**
     * PUS_MDB with four reports whose secondary-header value the simulator cannot read: an unknown label (structure
     * 50), a raw value that is not a number (51), a raw value of a flag without an encoding (52), and a raw value
     * that the flag's string encoding reads as text (53). The flags of 52 and 53 are parameters of their own. The
     * values are Conditions: the Yamcs XTCE reader checks the value of a Comparison when it loads the MDB, but not
     * the value of a Condition.
     */
    private static final String UNREADABLE_FLAG_MDB = PUS_MDB
            .replace("""
                    </ParameterTypeSet>""", """
                      <BooleanParameterType name="UnencodedFlag" zeroStringValue="NotPresent" oneStringValue="Present"/>
                      <BooleanParameterType name="TextFlag" zeroStringValue="NotPresent" oneStringValue="Present">
                        <StringDataEncoding><SizeInBits><Fixed><FixedValue>8</FixedValue></Fixed></SizeInBits></StringDataEncoding>
                      </BooleanParameterType>
                    </ParameterTypeSet>""")
            .replace("""
                    </ParameterSet>""", """
                      <Parameter name="secondary_header" parameterTypeRef="UnencodedFlag"/>
                      <Parameter name="SecHdrFlag" parameterTypeRef="TextFlag"/>
                    </ParameterSet>""")
            .replace("""
                </ContainerSet>""", """
                  <SequenceContainer name="unknownLabelHk">
                    <EntryList><ParameterRefEntry parameterRef="sample"/></EntryList>
                    <BaseContainer containerRef="hk"><RestrictionCriteria><BooleanExpression><ANDedConditions>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/apid"/><ComparisonOperator>==</ComparisonOperator><Value>FLIGHT</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="structure_id"/><ComparisonOperator>==</ComparisonOperator><Value>50</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/secondary_header" useCalibratedValue="true"/><ComparisonOperator>==</ComparisonOperator><Value>Maybe</Value></Condition>
                    </ANDedConditions></BooleanExpression></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                  <SequenceContainer name="rawTextHk">
                    <EntryList><ParameterRefEntry parameterRef="sample"/></EntryList>
                    <BaseContainer containerRef="hk"><RestrictionCriteria><BooleanExpression><ANDedConditions>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/apid"/><ComparisonOperator>==</ComparisonOperator><Value>FLIGHT</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="structure_id"/><ComparisonOperator>==</ComparisonOperator><Value>51</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/secondary_header" useCalibratedValue="false"/><ComparisonOperator>==</ComparisonOperator><Value>Maybe</Value></Condition>
                    </ANDedConditions></BooleanExpression></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                  <SequenceContainer name="unencodedFlagHk">
                    <EntryList><ParameterRefEntry parameterRef="sample"/></EntryList>
                    <BaseContainer containerRef="hk"><RestrictionCriteria><BooleanExpression><ANDedConditions>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/apid"/><ComparisonOperator>==</ComparisonOperator><Value>FLIGHT</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="structure_id"/><ComparisonOperator>==</ComparisonOperator><Value>52</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="secondary_header" useCalibratedValue="false"/><ComparisonOperator>==</ComparisonOperator><Value>1</Value></Condition>
                    </ANDedConditions></BooleanExpression></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                  <SequenceContainer name="textFlagHk">
                    <EntryList><ParameterRefEntry parameterRef="sample"/></EntryList>
                    <BaseContainer containerRef="hk"><RestrictionCriteria><BooleanExpression><ANDedConditions>
                      <Condition><ParameterInstanceRef parameterRef="ccsds_packet_id/apid"/><ComparisonOperator>==</ComparisonOperator><Value>FLIGHT</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="structure_id"/><ComparisonOperator>==</ComparisonOperator><Value>53</Value></Condition>
                      <Condition><ParameterInstanceRef parameterRef="SecHdrFlag" useCalibratedValue="false"/><ComparisonOperator>==</ComparisonOperator><Value>1</Value></Condition>
                    </ANDedConditions></BooleanExpression></RestrictionCriteria></BaseContainer>
                  </SequenceContainer>
                </ContainerSet>""");
}
