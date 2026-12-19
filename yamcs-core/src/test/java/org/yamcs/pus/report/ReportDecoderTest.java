package org.yamcs.pus.report;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yamcs.ConfigurationException;
import org.yamcs.YConfiguration;
import org.yamcs.mdb.Mdb;
import org.yamcs.mdb.MdbFactory;
import org.yamcs.protobuf.Yamcs.Value;
import org.yamcs.protobuf.satellite.ReportCell;
import org.yamcs.protobuf.satellite.ReportCommand;
import org.yamcs.protobuf.satellite.ReportRow;
import org.yamcs.protobuf.satellite.ReportStatus;
import org.yamcs.utils.BitBuffer;
import org.yamcs.utils.ByteArrayUtils;
import org.yamcs.utils.TimeEncoding;
import org.yamcs.xtce.AggregateParameterType;
import org.yamcs.xtce.ArrayParameterType;
import org.yamcs.xtce.EnumeratedParameterType;
import org.yamcs.xtce.IntegerDataEncoding;
import org.yamcs.xtce.SequenceContainer;

class ReportDecoderTest {
    private static final long GENERATION = 1000L;
    private static final long RECEPTION = 2000L;
    private static final int SEQUENCE = 7;
    private static final int DATA_OFFSET = 23;
    // The fixture's sub-schedule and group ID members of the TM[11,10] and TM[11,13] rows
    private static final String DETAIL_SUBSCHEDULE_ID = "<Member name=\"subschedule_id\" "
            + "typeRef=\"scheduled_activity_details__el__subschedule_id\" />";
    private static final String DETAIL_GROUP_ID = "<Member name=\"group_id\" "
            + "typeRef=\"scheduled_activity_details__el__group_id\" />";
    private static final String SUMMARY_SUBSCHEDULE_ID = "<Member name=\"subschedule_id\" "
            + "typeRef=\"scheduled_activity_summaries__el__subschedule_id\" />";
    private static final String SUMMARY_GROUP_ID = "<Member name=\"group_id\" "
            + "typeRef=\"scheduled_activity_summaries__el__group_id\" />";
    // The containers of the 17 reports
    private static final List<String> REPORT_CONTAINERS = List.of("time_based_schedule_detail_report",
            "time_based_schedule_summary_report", "time_based_subschedule_status_report",
            "time_based_scheduling_group_status_report", "application_process_storage_control_configuration_report",
            "packet_store_content_summary_report", "packet_store_status_report", "packet_store_configuration_report",
            "housekeeping_report_storage_control_configuration_report",
            "diagnostic_report_storage_control_configuration_report",
            "event_report_blocking_storage_control_configuration_report", "current_tm_node_report", "table_report",
            "event_overlay_config_report", "event_overlays_status_report", "active_tm_config_report",
            "pass_state_report");
    private static Mdb mdb;
    private static SequenceContainer root;
    private static ReportDecoder decoder;

    @BeforeAll
    static void loadMissionTelemetry() throws Exception {
        YConfiguration.setupTest(null);
        TimeEncoding.setUp();
        mdb = loadFixture();
        root = mdb.getSequenceContainer("/SatelliteReportTest/ccsds_space_packet");
        decoder = new ReportDecoder("test", mdb, root, YConfiguration.emptyConfig());
    }

    @Test
    void resolvesDefaultBindingsFromTheMdbRoot() {
        var decoderWithDefaultRoot = new ReportDecoder("test", mdb, null, YConfiguration.emptyConfig());
        assertEquals(root.getSubsystemName() + "/time_based_schedule_detail_report",
                decoderWithDefaultRoot.profile("11-10").containerName());
    }

    @Test
    void resolvesDefaultBindingsFromTheConfiguredSpaceSystems() {
        String home = root.getSubsystemName();
        var sameSystem = new ReportDecoder("test", mdb, root,
                YConfiguration.wrap(Map.of("spaceSystems", List.of(home + "/"))));
        assertEquals(List.of(home), sameSystem.spaceSystems());
        assertEquals(home + "/time_based_schedule_detail_report", sameSystem.profile("11-10").containerName());
        assertEquals(17, sameSystem.profiles().size());
        // With one space system a request belongs to it whatever the command is called.
        assertEquals(sameSystem.profile("11-10"), sameSystem.expectedFor(11, 9, "/other/place/command"));
        assertEquals(home, sameSystem.spaceSystemOf("/other/place/report"));

        var otherSystem = YConfiguration.wrap(Map.of("spaceSystems", List.of("/elsewhere/node")));
        var error = assertThrows(ConfigurationException.class, () -> new ReportDecoder("test", mdb, root, otherSystem));
        assertTrue(error.getMessage().contains("/elsewhere/node"), error.getMessage());
        var nextToHome = YConfiguration.wrap(Map.of("spaceSystems", List.of(home, "/elsewhere/node")));
        error = assertThrows(ConfigurationException.class, () -> new ReportDecoder("test", mdb, root, nextToHome));
        assertTrue(error.getMessage().contains("/elsewhere/node"), error.getMessage());

        for (List<String> invalid : List.of(List.<String> of(), List.of(home, home), List.of("relative/name"))) {
            assertThrows(ConfigurationException.class, () -> new ReportDecoder("test", mdb, root,
                    YConfiguration.wrap(Map.of("spaceSystems", invalid))));
        }
    }

    @Test
    void mapsEveryWireRequestAndExtractsRenderableRows() {
        assertEquals(17, decoder.profiles().size());
        assertNull(decoder.expectedFor(11, 4));
        assertRow(11, 10, new int[] { 9, 11, 16 }, "tc_packet", 1, 8, 2, 8, 3, 8, 0, 48,
                0x1810, 16, 0xc123, 16, 4, 16, 0x20, 8, 15, 8, 22, 8, 0x1234, 16);
        assertRow(11, 13, new int[] { 12, 14, 17 }, "request_id",
                1, 16, 2, 8, 3, 8, 0, 48, 0x1234, 16, 16, 11, 0x123, 14);
        assertRow(11, 19, new int[] { 18 }, "subschedule_id", 1, 32, 3, 8, 1, 8);
        assertRow(11, 27, new int[] { 26 }, "group_id", 1, 32, 4, 8, 1, 8);
        assertRow(15, 6, new int[] { 5 }, "apid_reports",
                4, 8, 1, 8, 16, 11, 1, 8, 3, 8, 1, 8, 25, 8);
        assertRow(15, 13, new int[] { 12 }, "oldest_stored_packet_time",
                1, 8, 4, 8, 0, 48, 0, 48, 0, 48, 75, 8, 15, 8);
        assertRow(15, 19, new int[] { 18 }, "time_range_retrieval_status", 1, 8, 4, 8, 1, 8, 1, 8, 0, 8);
        assertRow(15, 23, new int[] { 22 }, "packet_store_size", 1, 8, 4, 8, 217, 8, 0, 8, 9, 8);
        assertRow(15, 36, new int[] { 35 }, "apid_reports", 4, 8, 1, 8, 16, 11, 1, 8, 25, 8, 7, 8);
        assertRow(15, 38, new int[] { 37 }, "apid_reports", 4, 8, 1, 8, 16, 11, 1, 8, 25, 8, 7, 8);
        assertRow(15, 40, new int[] { 39 }, "apid_reports", 4, 8, 1, 8, 16, 11, 1, 8, 8, 8);
        assertRow(130, 4, new int[] { 3 }, "remaining_time", 0, 8, 0, 48, 0, 8, 60, 16);
        assertRow(130, 8, new int[] { 7 }, "type_reports", 1, 8, 0, 8, 1, 8, 0, 8, 16, 11, 25, 8);
        assertRow(130, 14, new int[] { 13 }, "type_reports",
                1, 8, 22, 8, 1, 1, 60, 16, 1, 8, 0, 8, 16, 11, 25, 8);
        assertRow(130, 16, new int[] { 15 }, "remaining_time", 1, 8, 22, 8, 1, 1, 1, 1, 15, 16);
        assertRow(130, 18, new int[] { 17 }, "source_mask", 1, 8, 0, 8, 16, 11, 25, 8, 0x5, 8, 1, 1, 1, 1, 0, 1);
        assertRow(130, 22, new int[] { 21 }, "slot_reports",
                0, 8, 0, 48, 1, 1, 0, 8, 219, 8, 45, 16, 3, 16, 7, 16, 1, 8, 0, 8, 251, 8, 30, 16, 1, 1);
    }

    @Test
    void preservesStoreCapacityInReceivedBytes() {
        var row = decode(packet(15, 23, 1, 1, 1, 8, 4, 8, 217, 8, 0, 8, 9, 8)).rows().getFirst();
        var size = cell(row, "packet_store_size");
        assertEquals(217, size.getValue().getUint32Value());
        assertEquals("bytes", size.getUnit());
        assertEquals(9, cell(row, "virtual_channel").getValue().getUint32Value());
    }

    @Test
    void retainsFixedPassFieldsWithApplicabilityAndUnsignedEightBitIds() {
        var inactive = decode(packet(130, 22, 1, 1, 0, 8, 0, 48, 0, 1, 0, 8, 219, 8, 45, 16,
                3, 16, 7, 16, 0, 8)).rows().getFirst();
        assertFalse(cell(inactive, "current_slot_applicable").getValue().getBooleanValue());
        assertEquals(219, cell(inactive, "current_slot_id").getValue().getUint32Value());
        assertEquals(45, cell(inactive, "allotted_time").getValue().getUint32Value());
        assertEquals(0, cell(inactive, "slot_reports").getValue().getArrayValueCount());
        var activeWithoutSlots = decode(packet(130, 22, 1, 1, 0, 8, 0, 48, 1, 1, 0, 8, 219, 8, 45, 16,
                3, 16, 7, 16, 0, 8)).rows().getFirst();
        assertFalse(cell(activeWithoutSlots, "current_slot_applicable").getValue().getBooleanValue());

        var active = decode(packet(130, 22, 1, 1, 0, 8, 0, 48, 1, 1, 0, 8, 219, 8, 45, 16,
                3, 16, 7, 16, 1, 8, 0, 8, 251, 8, 30, 16, 1, 1)).rows().getFirst();
        assertTrue(cell(active, "current_slot_applicable").getValue().getBooleanValue());
        assertEquals(219, cell(active, "current_slot_id").getValue().getUint32Value());
        var slots = cell(active, "slot_reports").getValue().getArrayValueList();
        assertEquals(1, slots.size());
        assertEquals(251, aggregateMember(slots.getFirst(), "slot_id").getUint32Value());
        assertEquals(30, aggregateMember(slots.getFirst(), "allotted_time").getUint32Value());
    }

    @Test
    void retainsParentsWithZeroChildrenAndKeepsSuccessiveStoreSegments() {
        var row = decode(packet(15, 6, 1, 1, 4, 8, 2, 8,
                16, 11, 0, 8, 16, 11, 2, 8, 3, 8, 0, 8, 3, 8, 1, 8, 25, 8)).rows().getFirst();
        assertEquals(4, cell(row, "packet_store_id").getValue().getUint32Value());
        var apids = cell(row, "apid_reports").getValue().getArrayValueList();
        assertEquals(2, apids.size());
        assertEquals(0, aggregateMember(apids.getFirst(), "services").getArrayValueCount());
        var services = aggregateMember(apids.getLast(), "services").getArrayValueList();
        assertEquals(2, services.size());
        assertEquals(0, aggregateMember(services.getFirst(), "subservices").getArrayValueCount());
        assertEquals(25, aggregateMember(services.getLast(), "subservices").getArrayValue(0).getUint32Value());

        var rows = decode(packet(15, 23, 1, 1, 2, 8, 4, 8, 217, 8, 0, 8, 9, 8,
                4, 8, 201, 8, 0, 8, 12, 8)).rows();
        assertEquals(List.of(217, 201), rows.stream()
                .map(r -> cell(r, "packet_store_size").getValue().getUint32Value()).toList());
    }

    @Test
    void extractsSameScheduledRequestIdentityFromDetailAndSummary() {
        var detail = decode(packet(11, 10, 1, 1, 1, 8, 2, 8, 3, 8, 0, 48,
                0x1810, 16, 0xc123, 16, 4, 16, 0x20, 8, 15, 8, 22, 8, 0x1234, 16)).rows().getFirst();
        var summary = decode(packet(11, 13, 1, 1, 1, 16, 2, 8, 3, 8, 0, 48,
                0x1234, 16, 16, 11, 0x123, 14)).rows().getFirst();
        var request = detail.getScheduledRequest();
        assertEquals(0x1234, request.getSourceId());
        assertEquals(16, request.getApid());
        assertEquals(0x123, request.getSequenceCount());
        assertTrue(request.hasReleaseTime());
        assertArrayEquals(new byte[] { 0x18, 0x10, (byte) 0xc1, 0x23, 0, 4, 0x20, 15, 22, 0x12, 0x34 },
                request.getPacket().toByteArray());
        assertEquals(request.toBuilder().clearPacket().build(), summary.getScheduledRequest());
    }

    @Test
    void collectsScheduleReportsWithoutSubScheduleAndGroupIds(@TempDir Path dir) throws Exception {
        // ECSS-E-ST-70-41C §6.11: without sub-schedules and scheduling groups the TM[11,10] and TM[11,13] rows carry
        // neither ID, and TM[11,19] and TM[11,27] do not exist.
        var trimmedMdb = loadFixtureWithout(dir,
                List.of(DETAIL_SUBSCHEDULE_ID, DETAIL_GROUP_ID, SUMMARY_SUBSCHEDULE_ID, SUMMARY_GROUP_ID),
                List.of("time_based_subschedule_status_report", "time_based_scheduling_group_status_report"));
        var trimmedRoot = trimmedMdb.getSequenceContainer("/SatelliteReportTest/ccsds_space_packet");
        var trimmed = new ReportDecoder("test", trimmedMdb, trimmedRoot, YConfiguration.emptyConfig());
        assertEquals(15, trimmed.profiles().size());
        assertNull(trimmed.profile("11-19"));
        assertNull(trimmed.profile("11-27"));
        assertNull(trimmed.expectedFor(11, 18));
        assertNull(trimmed.expectedFor(11, 26));
        assertNull(trimmed.decode(packet(11, 19, 1, 1, 1, 32, 3, 8, 1, 8), GENERATION, RECEPTION, SEQUENCE,
                trimmedRoot));

        var detailPage = trimmed.decode(packet(11, 10, 1, 1, 1, 8, 0, 48,
                0x1810, 16, 0xc123, 16, 4, 16, 0x20, 8, 15, 8, 22, 8, 0x1234, 16),
                GENERATION, RECEPTION, SEQUENCE, trimmedRoot);
        assertNull(detailPage.issue());
        var detail = detailPage.rows().getFirst();
        var summaryPage = trimmed.decode(packet(11, 13, 1, 1, 1, 16, 0, 48, 0x1234, 16, 16, 11, 0x123, 14),
                GENERATION, RECEPTION, SEQUENCE, trimmedRoot);
        assertNull(summaryPage.issue());
        var summary = summaryPage.rows().getFirst();
        for (ReportRow row : List.of(detail, summary)) {
            assertFalse(hasCell(row, "subschedule_id"));
            assertFalse(hasCell(row, "group_id"));
        }
        var request = detail.getScheduledRequest();
        assertEquals(0x1234, request.getSourceId());
        assertEquals(16, request.getApid());
        assertEquals(0x123, request.getSequenceCount());
        assertArrayEquals(new byte[] { 0x18, 0x10, (byte) 0xc1, 0x23, 0, 4, 0x20, 15, 22, 0x12, 0x34 },
                request.getPacket().toByteArray());
        assertEquals(request.toBuilder().clearPacket().build(), summary.getScheduledRequest());

        // A container named in the configuration is still required.
        var named = YConfiguration.wrap(Map.of("reportProfiles",
                Map.of("11-19", Map.of("container", "time_based_subschedule_status_report"))));
        var error = assertThrows(ConfigurationException.class,
                () -> new ReportDecoder("test", trimmedMdb, trimmedRoot, named));
        assertTrue(error.getMessage().contains("time_based_subschedule_status_report"), error.getMessage());
    }

    @Test
    void requiresAnOptionalReportThatTheConfigurationAsksFor(@TempDir Path dir) throws Exception {
        // Any reportProfiles or correlation entry for TM[11,19] or TM[11,27] asks for the report. Without its
        // container start-up fails, instead of the entry being dropped. Each entry is valid on the full fixture.
        var trimmedMdb = loadFixtureWithout(dir,
                List.of(DETAIL_SUBSCHEDULE_ID, DETAIL_GROUP_ID, SUMMARY_SUBSCHEDULE_ID, SUMMARY_GROUP_ID),
                List.of("time_based_subschedule_status_report", "time_based_scheduling_group_status_report"));
        var trimmedRoot = trimmedMdb.getSequenceContainer("/SatelliteReportTest/ccsds_space_packet");

        var pageNumber = YConfiguration.wrap(Map.of("reportProfiles",
                Map.of("11-19", Map.of("pageNumberParameter", "spare_s11_page_number"))));
        assertNotNull(new ReportDecoder("test", mdb, root, pageNumber).profile("11-19"));
        var error = assertThrows(ConfigurationException.class,
                () -> new ReportDecoder("test", trimmedMdb, trimmedRoot, pageNumber));
        assertTrue(error.getMessage().contains("/SatelliteReportTest/time_based_subschedule_status_report"),
                error.getMessage());

        // An entry without keys asks for the report too.
        var emptyEntry = YConfiguration.wrap(Map.of("reportProfiles", Map.of("11-19", Map.of())));
        assertNotNull(new ReportDecoder("test", mdb, root, emptyEntry).profile("11-19"));
        error = assertThrows(ConfigurationException.class,
                () -> new ReportDecoder("test", trimmedMdb, trimmedRoot, emptyEntry));
        assertTrue(error.getMessage().contains("/SatelliteReportTest/time_based_subschedule_status_report"),
                error.getMessage());

        var correlation = YConfiguration.wrap(Map.of("correlation", Map.of("11-27", Map.of(
                "telemetryParameter", "/SatelliteReportTest/pus_destination_id", "commandArgument", "request_id"))));
        assertNotNull(new ReportDecoder("test", mdb, root, correlation).profile("11-27"));
        error = assertThrows(ConfigurationException.class,
                () -> new ReportDecoder("test", trimmedMdb, trimmedRoot, correlation));
        assertTrue(error.getMessage().contains("/SatelliteReportTest/time_based_scheduling_group_status_report"),
                error.getMessage());
    }

    @Test
    void collectsScheduleReportsWithSubSchedulesButNoGroups(@TempDir Path dir) throws Exception {
        var trimmedMdb = loadFixtureWithout(dir, List.of(DETAIL_GROUP_ID, SUMMARY_GROUP_ID),
                List.of("time_based_scheduling_group_status_report"));
        var trimmedRoot = trimmedMdb.getSequenceContainer("/SatelliteReportTest/ccsds_space_packet");
        var trimmed = new ReportDecoder("test", trimmedMdb, trimmedRoot, YConfiguration.emptyConfig());
        assertEquals(16, trimmed.profiles().size());
        assertNotNull(trimmed.profile("11-19"));
        assertNull(trimmed.profile("11-27"));

        var detailPage = trimmed.decode(packet(11, 10, 1, 1, 1, 8, 2, 8, 0, 48,
                0x1810, 16, 0xc123, 16, 4, 16, 0x20, 8, 15, 8, 22, 8, 0x1234, 16),
                GENERATION, RECEPTION, SEQUENCE, trimmedRoot);
        assertNull(detailPage.issue());
        var detail = detailPage.rows().getFirst();
        assertEquals(2, cell(detail, "subschedule_id").getValue().getUint32Value());
        assertFalse(hasCell(detail, "group_id"));
        assertEquals(0x1234, detail.getScheduledRequest().getSourceId());

        var status = trimmed.decode(packet(11, 19, 1, 1, 1, 32, 3, 8, 1, 8), GENERATION, RECEPTION, SEQUENCE,
                trimmedRoot);
        assertNull(status.issue());
        assertEquals(3, cell(status.rows().getFirst(), "subschedule_id").getValue().getUint32Value());
    }

    @Test
    void startsWithoutTheReportsAnMdbLeavesOut(@TempDir Path dir) throws Exception {
        // A node implements only the reports it needs (ECSS-E-ST-70-41C §6.15; ST[130] is a mission service).
        var trimmedMdb = loadFixtureWithout(dir, List.of(),
                List.of("packet_store_configuration_report", "current_tm_node_report", "pass_state_report"));
        var trimmedRoot = trimmedMdb.getSequenceContainer("/SatelliteReportTest/ccsds_space_packet");
        var trimmed = new ReportDecoder("test", trimmedMdb, trimmedRoot, YConfiguration.emptyConfig());
        assertEquals(14, trimmed.profiles().size());
        for (String type : List.of("15-23", "130-4", "130-22")) {
            assertNull(trimmed.profile(type), type);
        }
        assertNull(trimmed.expectedFor(15, 22));
        assertNull(trimmed.expectedFor(130, 3));
        assertNull(trimmed.expectedFor(130, 21));
        assertNull(trimmed.decode(packet(15, 23, 1, 1, 1, 8, 4, 8, 217, 8, 0, 8, 9, 8),
                GENERATION, RECEPTION, SEQUENCE, trimmedRoot));
        var status = trimmed.decode(packet(15, 19, 1, 1, 1, 8, 4, 8, 1, 8, 1, 8, 0, 8),
                GENERATION, RECEPTION, SEQUENCE, trimmedRoot);
        assertNull(status.issue());
        assertEquals(trimmed.profile("15-19"), trimmed.expectedFor(15, 18));

        // A reportProfiles or correlation entry asks for its report, so the container is then required. Each entry
        // is valid on the full fixture.
        assertRequiresContainer(trimmedMdb, trimmedRoot, "packet_store_configuration_report",
                Map.of("reportProfiles", Map.of("15-23", Map.of())));
        assertRequiresContainer(trimmedMdb, trimmedRoot, "current_tm_node_report",
                Map.of("reportProfiles", Map.of("130-4", Map.of("payloadParameter", "current_tm_mode_report"))));
        assertRequiresContainer(trimmedMdb, trimmedRoot, "pass_state_report",
                Map.of("correlation", Map.of("130-22", Map.of("telemetryParameter",
                        "/SatelliteReportTest/pus_destination_id", "commandArgument", "request_id"))));
    }

    @Test
    void needsAtLeastOneReportInTheConfiguredSpaceSystems(@TempDir Path dir) throws Exception {
        // A listed space system without reports is logged; the others are collected.
        String home = root.getSubsystemName();
        var withRoot = new ReportDecoder("test", mdb, root,
                YConfiguration.wrap(Map.of("spaceSystems", List.of(home, "/"))));
        assertEquals(List.of(home, "/"), withRoot.spaceSystems());
        assertEquals(17, withRoot.profiles().size());
        assertEquals(home + "/time_based_schedule_detail_report", withRoot.profile("11-10").containerName());
        // The root space system has no reports, so its requests get none, not the reports of the other space system.
        assertNull(withRoot.expectedFor(15, 22, "/request"));
        assertEquals(withRoot.profile("15-23"), withRoot.expectedFor(15, 22, home + "/request"));
        // Next to an empty child space system: a command outside every configured space system, or without a name,
        // still gets the only report there is, and a command of the child gets none.
        String xml = Files.readString(fixturePath());
        int closing = xml.lastIndexOf("</SpaceSystem>");
        var nestedMdb = loadCopy(dir, xml.substring(0, closing) + "<SpaceSystem name=\"empty\"/>\n"
                + xml.substring(closing));
        var nestedRoot = nestedMdb.getSequenceContainer("/SatelliteReportTest/ccsds_space_packet");
        var nested = new ReportDecoder("test", nestedMdb, nestedRoot,
                YConfiguration.wrap(Map.of("spaceSystems", List.of(home, home + "/empty"))));
        assertEquals(17, nested.profiles().size());
        assertEquals(nested.profile("15-23"), nested.expectedFor(15, 22, "/elsewhere/request"));
        assertEquals(nested.profile("15-23"), nested.expectedFor(15, 22, null));
        assertEquals(nested.profile("15-23"), nested.expectedFor(15, 22, home + "/request"));
        assertNull(nested.expectedFor(15, 22, home + "/empty/request"));

        // Without any report the service would collect nothing, which is a configuration mistake.
        var emptyMdb = loadFixtureWithout(dir, List.of(), REPORT_CONTAINERS);
        var emptyRoot = emptyMdb.getSequenceContainer("/SatelliteReportTest/ccsds_space_packet");
        var error = assertThrows(ConfigurationException.class,
                () -> new ReportDecoder("test", emptyMdb, emptyRoot, YConfiguration.emptyConfig()));
        assertTrue(error.getMessage().contains("no report container in [/SatelliteReportTest]"), error.getMessage());
    }

    @Test
    void assemblesAnUnpagedReportFromOnePacket(@TempDir Path dir) throws Exception {
        // The page number and total page count sit in the TM spare field, which the mission defines
        // (ECSS-E-ST-70-41C §7.4.3.1). Without them a report is one packet. The other ST[15] reports keep theirs.
        var unpagedMdb = loadFixtureWithoutEntries(dir, "packet_store_configuration_report",
                List.of("spare_s15_page_number", "spare_s15_total_pages"));
        var unpagedRoot = unpagedMdb.getSequenceContainer("/SatelliteReportTest/ccsds_space_packet");
        var unpaged = new ReportDecoder("test", unpagedMdb, unpagedRoot, YConfiguration.emptyConfig());
        assertEquals(17, unpaged.profiles().size());

        // The spare bytes that held "page 7 of 3" are not read.
        var page = unpaged.decode(packet(15, 23, 7, 3, 1, 8, 4, 8, 217, 8, 0, 8, 9, 8),
                GENERATION, RECEPTION, SEQUENCE, unpagedRoot);
        assertNull(page.issue());
        assertEquals(1, page.pageNumber());
        assertEquals(1, page.totalPages());
        assertEquals(217, cell(page.rows().getFirst(), "packet_store_size").getValue().getUint32Value());

        var attempt = new ReportAssembler.Attempt("15-23", "test", page.profile().containerName(),
                ReportCommand.newBuilder().setId("request").build(), GENERATION, RECEPTION + 100, null);
        attempt.accept(assemblerPage(page));
        var snapshot = attempt.finish(RECEPTION + 200, false);
        assertEquals(ReportStatus.COMPLETE, snapshot.getStatus());
        assertEquals(1, snapshot.getExpectedPages());
        assertEquals(List.of(1), snapshot.getReceivedPagesList());
        assertEquals(List.of(), snapshot.getIssuesList());

        // A repeated packet changes nothing. A second packet with other rows cannot be placed, so the report is
        // not complete.
        attempt.accept(assemblerPage(page));
        assertEquals(ReportStatus.COMPLETE, attempt.finish(RECEPTION + 200, false).getStatus());
        var other = unpaged.decode(packet(15, 23, 0, 0, 1, 8, 5, 8, 100, 8, 0, 8, 9, 8),
                GENERATION, RECEPTION + 1, SEQUENCE + 1, unpagedRoot);
        assertNull(other.issue());
        attempt.accept(assemblerPage(other));
        var conflicted = attempt.finish(RECEPTION + 200, false);
        assertEquals(ReportStatus.PARTIAL, conflicted.getStatus());
        assertEquals(List.of("Conflicting payloads for page 1."), conflicted.getIssuesList());

        // A paged report of the same service still reads its page fields.
        var paged = unpaged.decode(packet(15, 19, 2, 3, 1, 8, 4, 8, 1, 8, 1, 8, 0, 8),
                GENERATION, RECEPTION, SEQUENCE, unpagedRoot);
        assertNull(paged.issue());
        assertEquals(2, paged.pageNumber());
        assertEquals(3, paged.totalPages());

        // Names given in the configuration must exist in the report.
        for (String key : List.of("pageNumberParameter", "totalPagesParameter")) {
            String name = key.startsWith("page") ? "spare_s15_page_number" : "spare_s15_total_pages";
            var named = YConfiguration.wrap(Map.of("reportProfiles", Map.of("15-23", Map.of(key, name))));
            assertNotNull(new ReportDecoder("test", mdb, root, named).profile("15-23"));
            var error = assertThrows(ConfigurationException.class,
                    () -> new ReportDecoder("test", unpagedMdb, unpagedRoot, named));
            assertTrue(error.getMessage().contains("not present in the report container"), error.getMessage());
        }
    }

    @Test
    void rejectsHalfAPairOfPageFields(@TempDir Path dir) throws Exception {
        for (String missing : List.of("spare_s15_page_number", "spare_s15_total_pages")) {
            var halfMdb = loadFixtureWithoutEntries(dir, "packet_store_configuration_report", List.of(missing));
            var halfRoot = halfMdb.getSequenceContainer("/SatelliteReportTest/ccsds_space_packet");
            var error = assertThrows(ConfigurationException.class,
                    () -> new ReportDecoder("test", halfMdb, halfRoot, YConfiguration.emptyConfig()));
            String message = error.getMessage();
            assertTrue(message.contains("/SatelliteReportTest/" + missing + " in "
                    + "/SatelliteReportTest/packet_store_configuration_report"), message);
            assertTrue(message.contains("must both be present or both be absent"), message);
        }
    }

    @Test
    void distinguishesEmptyValidPagesFromMissingPayloadAndInvalidPagination() {
        var empty = decode(packet(11, 27, 1, 1, 0, 32));
        assertEquals(1, empty.pageNumber());
        assertEquals(1, empty.totalPages());
        assertEquals(RECEPTION, empty.receptionTime());
        assertEquals(GENERATION, empty.generationTime());
        assertEquals(SEQUENCE, empty.sequence());
        assertTrue(empty.rows().isEmpty());

        var malformed = decoder.decode(packet(11, 27, 1, 2, 2, 32, 7, 8, 1, 8),
                GENERATION, RECEPTION, SEQUENCE, root);
        assertNotNull(malformed.issue());
        assertTrue(malformed.rows().isEmpty());

        var badNumber = decoder.decode(packet(11, 27, 2, 1, 0, 32),
                GENERATION, RECEPTION, SEQUENCE, root);
        assertNotNull(badNumber.issue());
        assertEquals(2, badNumber.pageNumber());
        assertEquals(1, badNumber.totalPages());

        assertNull(decoder.decode(packet(5, 1, 1, 1), GENERATION, RECEPTION, SEQUENCE, root));

        // The report container for this wire type only matches the flight-software producer.
        var wrongProducer = packet(11, 27, 1, 1, 0, 32);
        ByteArrayUtils.encodeUnsignedShort(0x0811, wrongProducer, 0);
        assertNull(decoder.decode(wrongProducer, GENERATION, RECEPTION, SEQUENCE, root));
    }

    @Test
    void validatesEchoMembershipAndComparesTypedValues() {
        var args = YConfiguration.wrap(Map.of("correlation", Map.of("11-27",
                Map.of("telemetryParameter", "/SatelliteReportTest/pus_destination_id", "commandArgument", "request_id"))));
        var echoDecoder = new ReportDecoder("test", mdb, root, args);
        byte[] packet = packet(11, 27, 1, 1, 0, 32);
        ByteArrayUtils.encodeUnsignedShort(32769, packet, 11);
        var page = echoDecoder.decode(packet, GENERATION, RECEPTION, SEQUENCE, root);
        assertEquals("request_id", page.profile().commandArgument());
        assertEquals(ReportDecoder.canonicalEcho(Value.newBuilder().setType(Value.Type.SINT64)
                .setSint64Value(32769).build()), page.echo());
        assertNotNull(page.echo());
        assertFalse(page.echo().equals(ReportDecoder.canonicalEcho(
                Value.newBuilder().setType(Value.Type.STRING).setStringValue("32769").build())));

        var unrelated = YConfiguration.wrap(Map.of("correlation", Map.of("11-27",
                Map.of("telemetryParameter", "/SatelliteReportTest/subschedule_count", "commandArgument", "request_id"))));
        assertThrows(ConfigurationException.class, () -> new ReportDecoder("test", mdb, root, unrelated));

        var incomplete = YConfiguration.wrap(Map.of("correlation", Map.of("11-27", Map.of())));
        assertThrows(ConfigurationException.class, () -> new ReportDecoder("test", mdb, root, incomplete));
    }


    @Test
    void decodesEnumeratedPacketStoreIdsOfAnyWidth() throws Exception {
        // The ground MDB generator describes a PUS 15 packet store ID as an enumeration of the mission's stores with
        // an unsigned integer encoding: 64 bits for 8 space-padded ASCII characters, or N bits for a number.
        var enumMdb = loadFixture();
        var statusPayload = (AggregateParameterType) enumMdb
                .getParameter("/SatelliteReportTest/packet_store_status_report_data").getParameterType();
        var statusRow = (AggregateParameterType) ((ArrayParameterType) statusPayload.getMember("packet_stores")
                .getType()).getElementType();
        statusRow.getMember("packet_store_id").setDataType(storeIdType(64, 0x484B444154412020L));
        var hkPayload = (AggregateParameterType) enumMdb
                .getParameter("/SatelliteReportTest/housekeeping_report_storage_control_configuration_report_data")
                .getParameterType();
        hkPayload.getMember("packet_store_id").setDataType(storeIdType(12, 0xABC));
        var enumRoot = enumMdb.getSequenceContainer("/SatelliteReportTest/ccsds_space_packet");
        var enumDecoder = new ReportDecoder("test", enumMdb, enumRoot, YConfiguration.emptyConfig());

        // TM[15,19]: N = 2, then "HKDATA  " and three statuses, then "XXXXXXXX", which is no store
        var status = enumDecoder.decode(packet(15, 19, 1, 1, 2, 8,
                0x484B4441, 32, 0x54412020, 32, 1, 8, 0, 8, 0, 8,
                0x58585858, 32, 0x58585858, 32, 0, 8, 0, 8, 0, 8), GENERATION, RECEPTION, SEQUENCE, enumRoot);
        assertNull(status.issue());
        assertEquals(2, status.rows().size());
        var known = cell(status.rows().get(0), "packet_store_id").getValue();
        assertEquals(Value.Type.ENUMERATED, known.getType());
        assertEquals("Housekeeping", known.getStringValue());
        assertEquals(0x484B444154412020L, known.getSint64Value());
        var unknown = cell(status.rows().get(1), "packet_store_id").getValue();
        assertEquals(0x5858585858585858L, unknown.getSint64Value());
        assertEquals("UNDEF", unknown.getStringValue());

        // TM[15,36]: a 12-bit store ID shifts the packed fields after it
        var hk = enumDecoder.decode(packet(15, 36, 1, 1, 0xABC, 12, 1, 8, 16, 11, 1, 8, 25, 8, 7, 8),
                GENERATION, RECEPTION, SEQUENCE, enumRoot);
        assertNull(hk.issue());
        var row = hk.rows().getFirst();
        assertEquals("Housekeeping", cell(row, "packet_store_id").getValue().getStringValue());
        var apids = cell(row, "apid_reports").getValue().getArrayValueList();
        var structure = aggregateMember(apids.getFirst(), "structure_ids").getArrayValue(0);
        assertEquals(25, aggregateMember(structure, "structure_id").getUint32Value());
        assertEquals(7, aggregateMember(structure, "subsampling_rate").getUint32Value());
    }

    /** An enumerated store ID of the given width that names one store, Housekeeping. */
    private static EnumeratedParameterType storeIdType(int bits, long housekeepingStore) {
        var encoding = new IntegerDataEncoding.Builder().setSizeInBits(bits)
                .setEncoding(IntegerDataEncoding.Encoding.UNSIGNED);
        return new EnumeratedParameterType.Builder().setName("packet_store_id_" + bits).setEncoding(encoding)
                .addEnumerationValue(housekeepingStore, "Housekeeping").build();
    }

    @Test
    void validatesCriticalPayloadFieldTypesAtStartup() throws Exception {
        var incompatibleMdb = loadFixture();
        var payload = incompatibleMdb.getParameter("/SatelliteReportTest/pass_state_report");
        var aggregateType = (AggregateParameterType) payload.getParameterType();
        aggregateType.getMember("dump_active_flag").setDataType(aggregateType.getMember("n_count").getType());
        var configuredRoot = incompatibleMdb.getSequenceContainer("/SatelliteReportTest/ccsds_space_packet");
        var exception = assertThrows(ConfigurationException.class,
                () -> new ReportDecoder("test", incompatibleMdb, configuredRoot, YConfiguration.emptyConfig()));
        assertTrue(exception.getMessage().contains("/SatelliteReportTest/pass_state_report.dump_active_flag"));
    }

    private static Mdb loadFixture() throws Exception {
        return loadMdb(fixturePath());
    }

    private static Path fixturePath() throws Exception {
        return Path.of(ReportDecoderTest.class.getResource("/xtce/satellite-report-test.xml").toURI());
    }

    private static Mdb loadMdb(Path spec) throws Exception {
        return MdbFactory.createInstance(
                List.of(YConfiguration.wrap(Map.of("type", "xtce", "spec", spec.toString()))), false, false);
    }

    /** A copy of the fixture without the given lines and without the given report containers. */
    private static Mdb loadFixtureWithout(Path dir, List<String> lines, List<String> containers) throws Exception {
        String xml = Files.readString(fixturePath());
        for (String line : lines) {
            assertTrue(xml.contains(line), line);
            xml = xml.replace(line, "");
        }
        String closing = "</SequenceContainer>";
        for (String container : containers) {
            int start = xml.indexOf("<SequenceContainer name=\"" + container + "\"");
            assertTrue(start >= 0, container);
            int end = xml.indexOf(closing, start) + closing.length();
            xml = xml.substring(0, start) + xml.substring(end);
        }
        return loadCopy(dir, xml);
    }

    /** A copy of the fixture whose report container has no entries for the given parameters. */
    private static Mdb loadFixtureWithoutEntries(Path dir, String container, List<String> parameters)
            throws Exception {
        String xml = Files.readString(fixturePath());
        int start = xml.indexOf("<SequenceContainer name=\"" + container + "\"");
        assertTrue(start >= 0, container);
        int end = xml.indexOf("</SequenceContainer>", start);
        String body = xml.substring(start, end);
        String closing = "</ParameterRefEntry>";
        for (String parameter : parameters) {
            int entry = body.indexOf("<ParameterRefEntry parameterRef=\"" + parameter + "\">");
            assertTrue(entry >= 0, parameter);
            int entryEnd = body.indexOf(closing, entry) + closing.length();
            body = body.substring(0, entry) + body.substring(entryEnd);
        }
        return loadCopy(dir, xml.substring(0, start) + body + xml.substring(end));
    }

    private static Mdb loadCopy(Path dir, String xml) throws Exception {
        Path copy = Files.createTempFile(dir, "satellite-report-test", ".xml");
        Files.writeString(copy, xml);
        return loadMdb(copy);
    }

    private static void assertRequiresContainer(Mdb trimmedMdb, SequenceContainer trimmedRoot, String container,
            Map<String, Object> config) {
        var args = YConfiguration.wrap(config);
        assertNotNull(new ReportDecoder("test", mdb, root, args));
        var error = assertThrows(ConfigurationException.class,
                () -> new ReportDecoder("test", trimmedMdb, trimmedRoot, args));
        assertTrue(error.getMessage().contains("has no MDB container /SatelliteReportTest/" + container),
                error.getMessage());
    }

    private static ReportAssembler.Page assemblerPage(ReportDecoder.DecodedPage page) {
        return new ReportAssembler.Page(page.pageNumber(), page.totalPages(), page.receptionTime(),
                page.generationTime(), 16, page.sequence(), page.rows(), page.issue());
    }

    private static boolean hasCell(ReportRow row, String name) {
        for (ReportCell cell : row.getCellsList()) {
            if (name.equals(cell.getName())) {
                return true;
            }
        }
        return false;
    }

    private static void assertRow(int service, int subtype, int[] requestSubtypes, String cellName, int... contents) {
        var page = decode(packet(service, subtype, 2, 3, contents));
        assertEquals(2, page.pageNumber());
        assertEquals(3, page.totalPages());
        assertEquals(service + "-" + subtype, page.profile().type());
        for (int request : requestSubtypes) {
            assertEquals(page.profile(), decoder.expectedFor(service, request));
        }
        assertEquals(1, page.rows().size(), page.profile().type());
        assertTrue(cell(page.rows().getFirst(), cellName).hasValue());
    }

    private static ReportDecoder.DecodedPage decode(byte[] packet) {
        var page = decoder.decode(packet, GENERATION, RECEPTION, SEQUENCE, root);
        assertNotNull(page);
        assertNull(page.issue(), () -> page.profile().type() + " " + page.issue());
        return page;
    }

    private static ReportCell cell(ReportRow row, String name) {
        return row.getCellsList().stream().filter(c -> name.equals(c.getName())).findFirst().orElseThrow();
    }

    private static Value aggregateMember(Value value, String name) {
        var aggregate = value.getAggregateValue();
        return aggregate.getValue(aggregate.getNameList().indexOf(name));
    }

    // CCSDS primary header followed by the mission's PUS TM header and report payload.
    private static byte[] packet(int service, int subtype, int pageNumber, int totalPages, int... wireFieldWidths) {
        byte[] bytes = new byte[1024];
        ByteArrayUtils.encodeUnsignedShort(0x0810, bytes, 0);
        ByteArrayUtils.encodeUnsignedShort(0xc007, bytes, 2);
        bytes[6] = 0x20;
        bytes[7] = (byte) service;
        bytes[8] = (byte) subtype;
        ByteArrayUtils.encodeUnsignedShort(pageNumber, bytes, 19);
        ByteArrayUtils.encodeUnsignedShort(totalPages, bytes, 21);
        var payload = new BitBuffer(bytes);
        payload.setPosition(DATA_OFFSET * 8);
        for (int i = 0; i < wireFieldWidths.length; i += 2) {
            payload.putBits(wireFieldWidths[i], wireFieldWidths[i + 1]);
        }
        int packetLength = (payload.getPosition() + 7) / 8;
        ByteArrayUtils.encodeUnsignedShort(packetLength - 7, bytes, 4);
        return Arrays.copyOf(bytes, packetLength);
    }
}
