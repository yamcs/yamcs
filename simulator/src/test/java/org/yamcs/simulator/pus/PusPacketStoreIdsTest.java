package org.yamcs.simulator.pus;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.OptionalLong;

import org.junit.jupiter.api.Test;
import org.yamcs.ConfigurationException;
import org.yamcs.simulator.pus.PusPacketStoreIds.IdType;
import org.yamcs.simulator.pus.PusPacketStoreIds.Store;
import org.yamcs.utils.BitBuffer;

class PusPacketStoreIdsTest {

    @Test
    void textIdIsTheSpacePaddedAsciiReadBigEndian() {
        var ids = PusPacketStoreIds.parse("TEXT", 8, List.of("Housekeeping=HKDATA", "Events=EVENTS"));
        assertEquals(IdType.TEXT, ids.type());
        assertEquals(64, ids.bits());
        assertEquals(List.of(new Store("Housekeeping", 0x484B444154412020L),
                new Store("Events", 0x4556454E54532020L)), ids.stores());

        byte[] wire = new byte[8];
        ids.write(new BitBuffer(wire), ids.stores().get(0).id());
        assertArrayEquals(new byte[] { 0x48, 0x4B, 0x44, 0x41, 0x54, 0x41, 0x20, 0x20 }, wire);
        assertEquals(0x484B444154412020L, ids.read(new BitBuffer(wire)));
        assertEquals("'HKDATA' (Housekeeping)", ids.describe(0x484B444154412020L));

        // fewer characters: "AB" in a 3-character ID is 41 42 20
        var shortIds = PusPacketStoreIds.parse("text", 3, List.of("A=AB"));
        assertEquals(24, shortIds.bits());
        assertEquals(0x414220L, shortIds.stores().get(0).id());
    }

    @Test
    void uintIdIsAnUnsignedNumberOfItsBits() {
        var ids = PusPacketStoreIds.parse("UINT", 12, List.of("A=4095", "B=0x001"));
        assertEquals(12, ids.bits());
        assertEquals(List.of(new Store("A", 4095), new Store("B", 1)), ids.stores());
        assertTrue(ids.isMissionStore(4095));
        assertFalse(ids.isMissionStore(2));
        assertEquals("4095 (A)", ids.describe(4095));

        var wide = PusPacketStoreIds.parse("UINT", 64, List.of("Max=18446744073709551615"));
        assertEquals(-1L, wide.stores().get(0).id());
        assertEquals("18446744073709551615 (Max)", wide.describe(-1L));
    }

    @Test
    void defaultIsOneByteNumbersWithoutAList() {
        var ids = PusPacketStoreIds.DEFAULT;
        assertEquals(IdType.UINT, ids.type());
        assertEquals(8, ids.bits());
        assertTrue(ids.isMissionStore(0));
        assertTrue(ids.isMissionStore(255));
        assertEquals("100", ids.describe(100));
    }

    @Test
    void dumpSlotNamesTheNthListedStore() {
        var text = PusPacketStoreIds.parse("TEXT", 8, List.of("Housekeeping=HKDATA", "Events=EVENTS"));
        // slot 1 is the first store in configuration order, slot 2 the second
        assertEquals(OptionalLong.of(0x484B444154412020L), text.storeForDumpSlot(1));
        assertEquals(OptionalLong.of(0x4556454E54532020L), text.storeForDumpSlot(2));
        assertEquals(OptionalLong.empty(), text.storeForDumpSlot(0));
        assertEquals(OptionalLong.empty(), text.storeForDumpSlot(3));

        // with a list of numbers too, the slot is a position, not an ID
        var uint = PusPacketStoreIds.parse("UINT", 12, List.of("A=4095", "B=1"));
        assertEquals(OptionalLong.of(4095), uint.storeForDumpSlot(1));
        assertEquals(OptionalLong.of(1), uint.storeForDumpSlot(2));
        assertEquals(OptionalLong.empty(), uint.storeForDumpSlot(255));
    }

    @Test
    void withoutAListDumpSlotNamesTheStoreWithItsId() {
        var ids = PusPacketStoreIds.DEFAULT;
        assertEquals(OptionalLong.of(0), ids.storeForDumpSlot(0));
        assertEquals(OptionalLong.of(7), ids.storeForDumpSlot(7));
        assertEquals(OptionalLong.of(255), ids.storeForDumpSlot(255));

        // a slot ID wider than the store ID names no store
        var narrow = new PusPacketStoreIds(IdType.UINT, 4, List.of());
        assertEquals(OptionalLong.of(15), narrow.storeForDumpSlot(15));
        assertEquals(OptionalLong.empty(), narrow.storeForDumpSlot(16));
    }

    @Test
    void labelAndIdMayContainOtherCharacters() {
        var ids = PusPacketStoreIds.parse("TEXT", 8, List.of(PusPacketStoreIds.entry("Store, A", "A=B,C")));
        assertEquals("Store, A", ids.stores().get(0).label());
        assertEquals("'A=B,C' (Store, A)", ids.describe(ids.stores().get(0).id()));
        assertThrows(ConfigurationException.class, () -> PusPacketStoreIds.entry("A=B", "C"));
    }

    @Test
    void rejectsIdsThatDoNotFitTheTypeAndSize() {
        List<Runnable> invalid = List.of(
                () -> PusPacketStoreIds.parse("TEXT", 0, List.of()),
                () -> PusPacketStoreIds.parse("TEXT", 9, List.of()),
                () -> PusPacketStoreIds.parse("UINT", 0, List.of()),
                () -> PusPacketStoreIds.parse("UINT", 65, List.of()),
                () -> PusPacketStoreIds.parse("STRING", 8, List.of()),
                // too long, empty, all spaces, not printable ASCII
                () -> PusPacketStoreIds.parse("TEXT", 4, List.of("A=HKDATA")),
                () -> PusPacketStoreIds.parse("TEXT", 4, List.of("A=")),
                () -> PusPacketStoreIds.parse("TEXT", 4, List.of("A=  ")),
                () -> PusPacketStoreIds.parse("TEXT", 4, List.of("A=é")),
                // too large, negative, not a number
                () -> PusPacketStoreIds.parse("UINT", 8, List.of("A=256")),
                () -> PusPacketStoreIds.parse("UINT", 8, List.of("A=-1")),
                () -> PusPacketStoreIds.parse("UINT", 8, List.of("A=HK")),
                // duplicate label or ID: "HK" and "HK " are the same 4-character ID
                () -> PusPacketStoreIds.parse("UINT", 8, List.of("A=1", "A=2")),
                () -> PusPacketStoreIds.parse("TEXT", 4, List.of("A=HK", "B=HK ")),
                // missing label separator, blank label
                () -> PusPacketStoreIds.parse("UINT", 8, List.of("A")),
                () -> PusPacketStoreIds.parse("UINT", 8, List.of(" =1")));
        for (Runnable config : invalid) {
            assertThrows(ConfigurationException.class, config::run);
        }
    }
}
