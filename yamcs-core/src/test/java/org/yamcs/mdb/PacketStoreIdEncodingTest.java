package org.yamcs.mdb;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yamcs.ErrorInCommand;
import org.yamcs.ProcessorConfig;
import org.yamcs.YConfiguration;
import org.yamcs.utils.TimeEncoding;

/**
 * Commands carrying PUS 15 packet store IDs described, as by the ground MDB generator, as enumerated arguments with an
 * unsigned integer encoding: 64 bits for a text ID of 8 characters, N bits for a numeric one. ECSS-E-ST-70-41C §6.15
 * leaves the packet store ID type to the mission.
 */
class PacketStoreIdEncodingTest {
    private static Mdb mdb;
    private static MetaCommandProcessor processor;

    @BeforeAll
    static void loadMdb() throws Exception {
        YConfiguration.setupTest(null);
        TimeEncoding.setUp();
        var spec = Path.of(PacketStoreIdEncodingTest.class.getResource("/xtce/packet-store-id-test.xml").toURI());
        mdb = MdbFactory.createInstance(List.of(YConfiguration.wrap(Map.of("type", "xtce", "spec", spec.toString()))),
                false, false);
        processor = new MetaCommandProcessor(new ProcessorData("test", mdb, new ProcessorConfig()));
    }

    @Test
    void textStoreLabelsAreWrittenAsTheirSpacePaddedAscii() throws ErrorInCommand {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("n_count", 2);
        args.put("packet_store_ids", List.of("Housekeeping", "Events"));
        byte[] binary = build("enable_storage_function_of_packet_stores", args);
        assertArrayEquals(new byte[] { 2, 'H', 'K', 'D', 'A', 'T', 'A', ' ', ' ', 'E', 'V', 'E', 'N', 'T', 'S', ' ',
                ' ' }, binary);
    }

    @Test
    void numericStoreLabelsAreWrittenOnTheirBits() throws ErrorInCommand {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("packet_store_id", "Housekeeping");
        args.put("virtual_channel", 3);
        // 0xABC on 12 bits, then 3 on 8 bits: AB C0 3(0)
        assertArrayEquals(new byte[] { (byte) 0xAB, (byte) 0xC0, 0x30 },
                build("change_packet_store_virtual_channel", args));
    }

    @Test
    void unknownStoreLabelIsRejected() {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("n_count", 1);
        args.put("packet_store_ids", List.of("Other_Store"));
        assertThrows(ErrorInCommand.class, () -> build("enable_storage_function_of_packet_stores", args));
    }

    private static byte[] build(String command, Map<String, Object> args) throws ErrorInCommand {
        var metaCommand = mdb.getMetaCommand("/PacketStoreIdTest/" + command);
        return processor.buildCommand(metaCommand, args, 0).getCmdPacket();
    }
}
