package org.yamcs.simulator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.yamcs.ConfigurationException;
import org.yamcs.ValidationException;
import org.yamcs.YConfiguration;
import org.yamcs.simulator.pus.PusPacketStoreIds;
import org.yamcs.simulator.pus.PusPacketStoreIds.IdType;
import org.yamcs.simulator.pus.PusPacketStoreIds.Store;
import org.yamcs.simulator.pus.PusScheduleId;
import org.yamcs.simulator.pus.PusTimeEncoding;

import com.beust.jcommander.JCommander;

/** How the {@code pus} block of the simulator service configuration reaches the simulator process. */
class SimulatorCommanderTest {

    /** The simulator process arguments built from a {@code pus} block. */
    private static SimulatorArgs argsFor(Map<String, Object> pus) throws Exception {
        var commander = new SimulatorCommander();
        var config = commander.getSpec().validate(YConfiguration.wrap(Map.of("type", "pus", "pus", pus)));
        commander.init(null, "simulator", config);
        List<String> command = commander.getConfig().getList("command");
        var parsed = new SimulatorArgs();
        JCommander.newBuilder().addObject(parsed).build()
                .parse(command.subList(2, command.size()).toArray(String[]::new));
        return parsed;
    }

    /** A pus11 and a pus22 block whose sub-schedule and group id blocks are both {@code id}. */
    private static Map<String, Object> scheduleBlocks(Map<String, Object> id) {
        var ids = Map.of("subScheduleId", id, "groupId", id);
        return Map.of("pus11", ids, "pus22", ids);
    }

    @Test
    void idsEnabledTrue() throws Exception {
        var args = argsFor(scheduleBlocks(Map.of("enabled", true, "bytes", 2, "default", 3)));
        var expected = new PusScheduleId(true, 2, 3);
        var pus11 = SimulatorCommander.pus11ScheduleConfig(args, PusTimeEncoding.DEFAULT);
        assertEquals(expected, pus11.subScheduleId());
        assertEquals(expected, pus11.groupId());
        var pus22 = SimulatorCommander.pus22ScheduleConfig(args);
        assertEquals(expected, pus22.subScheduleId());
        assertEquals(expected, pus22.groupId());
    }

    @Test
    void idsEnabledFalse() throws Exception {
        var args = argsFor(scheduleBlocks(Map.of("enabled", false, "bytes", 2, "default", 3)));
        assertAllAbsent(args);
    }

    @Test
    void idsEnabledMissing() throws Exception {
        // the block alone, with a width and a default, switches nothing on
        var args = argsFor(scheduleBlocks(Map.of("bytes", 2, "default", 3)));
        assertAllAbsent(args);
        // and neither does a pus11 or pus22 block without the id blocks
        assertAllAbsent(argsFor(Map.of("pus11", Map.of("wrapperCrc", false), "pus22", Map.of())));
    }

    private static void assertAllAbsent(SimulatorArgs args) {
        var pus11 = SimulatorCommander.pus11ScheduleConfig(args, PusTimeEncoding.DEFAULT);
        var pus22 = SimulatorCommander.pus22ScheduleConfig(args);
        assertFalse(pus11.subScheduleId().enabled());
        assertFalse(pus11.groupId().enabled());
        assertFalse(pus22.subScheduleId().enabled());
        assertFalse(pus22.groupId().enabled());
        assertEquals(0, pus11.subScheduleId().width());
        assertEquals(0, pus22.groupId().width());
    }

    @Test
    void withoutScheduleBlocksTheIdsAreAbsent() throws Exception {
        // like the ground command postprocessor without its pus11 and pus22 blocks
        assertAllAbsent(argsFor(Map.of("apid", 16)));
    }

    @Test
    void misspeltSwitchRejected() {
        assertThrows(ValidationException.class,
                () -> argsFor(Map.of("pus11", Map.of("groupId", Map.of("enable", true)))));
    }

    @Test
    void spareBytesSetsTheTmAndTheTcWidth() throws Exception {
        var config = SimulatorCommander.pusPacketConfig(argsFor(Map.of("spareBytes", 0)));
        assertEquals(0, config.tmSpareBytes());
        assertEquals(0, config.tcSpareBytes());

        config = SimulatorCommander.pusPacketConfig(argsFor(Map.of("apid", 16)));
        assertEquals(4, config.tmSpareBytes());
        assertEquals(4, config.tcSpareBytes());
    }

    @Test
    void tmAndTcSpareWidthsOverrideSpareBytes() throws Exception {
        var config = SimulatorCommander.pusPacketConfig(argsFor(Map.of("spareBytes", 4, "tcSpareBytes", 6)));
        assertEquals(4, config.tmSpareBytes());
        assertEquals(6, config.tcSpareBytes());

        config = SimulatorCommander.pusPacketConfig(argsFor(Map.of("spareBytes", 2, "tmSpareBytes", 0)));
        assertEquals(0, config.tmSpareBytes());
        assertEquals(2, config.tcSpareBytes());
    }

    @Test
    void outOfRangeTcSpareWidthStopsTheInstance() throws Exception {
        assertRejected("pus -> tcSpareBytes", Map.of("tcSpareBytes", 65));
        assertRejected("pus -> tcSpareBytes", Map.of("tcSpareBytes", -1));
        assertEquals(64, SimulatorCommander.pusPacketConfig(argsFor(Map.of("tcSpareBytes", 64))).tcSpareBytes());
        // spareBytes gives the TC width when tcSpareBytes is not set
        assertRejected("pus -> spareBytes", Map.of("spareBytes", 65, "tmSpareBytes", 4));

        // the simulator process checks its own arguments as well
        var args = new SimulatorArgs();
        JCommander.newBuilder().addObject(args).build().parse("--pus-tc-spare-bytes", "65");
        assertThrows(ConfigurationException.class, () -> SimulatorCommander.pusPacketConfig(args));
    }

    @Test
    void spareBytesThatOnlyFitsTheTcStopsTheInstance() throws Exception {
        // spareBytes 8, meant for an 8-byte TC spare, also sets the TM spare width, which must be 0 or 4
        assertRejected("pus -> tmSpareBytes", Map.of("spareBytes", 8));
        assertRejected("pus -> tmSpareBytes", Map.of("spareBytes", 8, "tcSpareBytes", 8));
        // with the TM width set apart, the same spareBytes is the TC width
        var config = SimulatorCommander.pusPacketConfig(argsFor(Map.of("spareBytes", 8, "tmSpareBytes", 4)));
        assertEquals(4, config.tmSpareBytes());
        assertEquals(8, config.tcSpareBytes());
    }

    @Test
    void spareBytesOverriddenTwiceIsStillChecked() throws Exception {
        // both widths are set apart, so spareBytes is unused, but a value no width could take is a mistake
        assertRejected("pus -> spareBytes", Map.of("spareBytes", 65, "tmSpareBytes", 4, "tcSpareBytes", 8));
        assertRejected("pus -> spareBytes", Map.of("spareBytes", -1, "tmSpareBytes", 4, "tcSpareBytes", 8));
        // a value that fits only the TC passes, as it would as the TC width
        var config = SimulatorCommander.pusPacketConfig(
                argsFor(Map.of("spareBytes", 8, "tmSpareBytes", 0, "tcSpareBytes", 2)));
        assertEquals(0, config.tmSpareBytes());
        assertEquals(2, config.tcSpareBytes());
    }

    @Test
    void outOfRangeTmSpareWidthStopsTheInstance() {
        assertRejected("pus -> tmSpareBytes", Map.of("tmSpareBytes", 2));
        assertRejected("pus -> tmSpareBytes", Map.of("spareBytes", 0, "tmSpareBytes", 8));
    }

    @Test
    void invalidScheduleIdWidthOrDefaultStopsTheInstance() throws Exception {
        assertRejected("pus -> pus22 -> groupId -> bytes",
                Map.of("pus22", Map.of("groupId", Map.of("enabled", true, "bytes", 9))));
        assertRejected("pus -> pus11 -> groupId -> bytes",
                Map.of("pus11", Map.of("groupId", Map.of("enabled", true, "bytes", 0))));
        assertRejected("pus -> pus11 -> subScheduleId -> default",
                Map.of("pus11", Map.of("subScheduleId", Map.of("enabled", true, "bytes", 1, "default", 256))));
        assertRejected("pus -> pus22 -> subScheduleId -> default",
                Map.of("pus22", Map.of("subScheduleId", Map.of("enabled", true, "default", -1))));

        // the largest values that fit pass
        var args = argsFor(Map.of("pus11", Map.of("subScheduleId", Map.of("enabled", true, "bytes", 1, "default", 255)),
                "pus22", Map.of("groupId", Map.of("enabled", true, "bytes", 8, "default", Long.MAX_VALUE))));
        assertEquals(new PusScheduleId(true, 1, 255),
                SimulatorCommander.pus11ScheduleConfig(args, PusTimeEncoding.DEFAULT).subScheduleId());
        assertEquals(new PusScheduleId(true, 8, Long.MAX_VALUE),
                SimulatorCommander.pus22ScheduleConfig(args).groupId());
        // a disabled identifier is not on the wire, so its width is not checked
        assertAllAbsent(argsFor(scheduleBlocks(Map.of("enabled", false, "bytes", 9, "default", -1))));
    }

    /** Starting the service with this {@code pus} block fails with an error that names {@code key}. */
    private static void assertRejected(String key, Map<String, Object> pus) {
        var error = assertThrows(ConfigurationException.class, () -> argsFor(pus));
        assertTrue(error.getMessage().contains(key), error.getMessage());
    }

    /** A packetStores block with these stores, given as label and id pairs. */
    private static Map<String, Object> packetStores(String type, int size, Object... labelsAndIds) {
        List<Map<String, Object>> stores = new ArrayList<>();
        for (int i = 0; i < labelsAndIds.length; i += 2) {
            stores.add(Map.of("label", labelsAndIds[i], "id", labelsAndIds[i + 1]));
        }
        return Map.of("packetStores", Map.of("idType", type, "idSize", size, "stores", stores));
    }

    @Test
    void textPacketStoresReachTheSimulator() throws Exception {
        var args = argsFor(packetStores("TEXT", 8, "Housekeeping", "HKDATA", "Events", "EVENTS",
                "Other, store", "A,B"));
        var expected = new PusPacketStoreIds(IdType.TEXT, 8, List.of(
                new Store("Housekeeping", 0x484B444154412020L),
                new Store("Events", 0x4556454E54532020L),
                // a comma is not a list separator on the simulator's command line
                new Store("Other, store", 0x412C422020202020L)));
        assertEquals(expected, SimulatorCommander.pusPacketStoreIds(args));
    }

    @Test
    void uintPacketStoresTakeNumbers() throws Exception {
        var args = argsFor(packetStores("UINT", 12, "A", 4095, "B", "0x001"));
        assertEquals(new PusPacketStoreIds(IdType.UINT, 12, List.of(new Store("A", 4095), new Store("B", 1))),
                SimulatorCommander.pusPacketStoreIds(args));

        // the list is optional: any 16-bit ID can then be created
        args = argsFor(Map.of("packetStores", Map.of("idType", "UINT", "idSize", 16)));
        assertEquals(new PusPacketStoreIds(IdType.UINT, 16, List.of()), SimulatorCommander.pusPacketStoreIds(args));
    }

    @Test
    void withoutPacketStoresTheOneByteDefaultApplies() throws Exception {
        assertEquals(PusPacketStoreIds.DEFAULT, SimulatorCommander.pusPacketStoreIds(argsFor(Map.of("apid", 16))));
    }

    @Test
    void invalidPacketStoresStopTheInstance() {
        // an unquoted YAML number is not a text ID
        assertThrows(ConfigurationException.class, () -> argsFor(packetStores("TEXT", 8, "A", 123)));
        assertThrows(ConfigurationException.class, () -> argsFor(packetStores("TEXT", 4, "A", "HKDATA")));
        assertThrows(ConfigurationException.class, () -> argsFor(packetStores("UINT", 8, "A", 256)));
        assertThrows(ConfigurationException.class, () -> argsFor(packetStores("UINT", 8, "A", true)));
        assertThrows(ConfigurationException.class, () -> argsFor(packetStores("UINT", 8, "A=B", 1)));
        assertThrows(ValidationException.class, () -> argsFor(packetStores("STRING", 8)));
        assertThrows(ValidationException.class,
                () -> argsFor(Map.of("packetStores", Map.of("idType", "TEXT"))));
    }
}
