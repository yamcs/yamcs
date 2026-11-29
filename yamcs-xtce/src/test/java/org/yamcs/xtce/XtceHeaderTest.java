package org.yamcs.xtce;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;

import javax.xml.stream.XMLStreamException;

import org.junit.jupiter.api.Test;
import org.yamcs.xtce.xml.XtceStaxReader;

/**
 * The header of a space system: AuthorSet and NoteSet are read next to HistorySet (XTCE 1.2 section "HeaderType").
 */
public class XtceHeaderTest {

    @Test
    public void authorsAndNotesAreKeptAsWritten() throws XMLStreamException, IOException {
        try (XtceStaxReader reader = new XtceStaxReader("src/test/resources/header-changelog.xml")) {
            SpaceSystem ss = reader.readXmlDocument();
            Header header = ss.getHeader();

            assertEquals("v2", header.getVersion());
            assertEquals("2026-11-28", header.getDate());
            // Blank entries are dropped, surrounding whitespace is not part of a name
            assertEquals(List.of("asha", "ravi"), header.getAuthorList());

            List<String> notes = header.getNoteList();
            assertEquals(2, notes.size());
            // Entities are decoded and the text is not cut at the first of them
            assertTrue(notes.get(0).startsWith("MDB-Change/1 {\"release\":\"v2\""), notes.get(0));
            assertTrue(notes.get(0).endsWith("\"new\":\"Main bus; a <b> & c\"}]}"), notes.get(0));
            assertEquals("Thermal limits reviewed against ICD issue 4", notes.get(1));

            assertEquals(2, header.getHistoryList().size());
            assertEquals("ravi", header.getHistoryList().get(1).getAuthor().trim());
        }
    }

    @Test
    public void aSubsystemHasItsOwnHeader() throws XMLStreamException, IOException {
        try (XtceStaxReader reader = new XtceStaxReader("src/test/resources/header-changelog.xml")) {
            SpaceSystem eps = reader.readXmlDocument().getSubsystem("EPS");
            assertEquals(List.of("Only about EPS"), eps.getHeader().getNoteList());
            assertTrue(eps.getHeader().getAuthorList().isEmpty());
            assertTrue(eps.getHeader().getHistoryList().isEmpty());
        }
    }

    @Test
    public void timeAssociationUnitsOfBothXtceVersionsAreRead() {
        // XTCE 1.2 TimeAssociationUnitType and its XTCE 1.3 renaming
        assertEquals(TimeAssociation.UnitType.SI_MILLSECOND, TimeAssociation.UnitType.fromXtceName("si_millsecond"));
        assertEquals(TimeAssociation.UnitType.SI_MILLSECOND, TimeAssociation.UnitType.fromXtceName("milliseconds"));
        assertEquals(TimeAssociation.UnitType.JULIAN_YEAR, TimeAssociation.UnitType.fromXtceName("years"));
        assertThrows(IllegalArgumentException.class, () -> TimeAssociation.UnitType.fromXtceName("fortnights"));
    }
}
