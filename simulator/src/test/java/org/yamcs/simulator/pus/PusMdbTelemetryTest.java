package org.yamcs.simulator.pus;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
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
     * FLIGHT_MDB with a node level, as Hermes generates it: the typed report bases inherit from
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
}
