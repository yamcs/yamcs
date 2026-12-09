package org.yamcs.xtce;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;

import org.junit.jupiter.api.Test;
import org.yamcs.xtce.xml.XtceStaxReader;

public class HistoryTest {

    @Test
    public void testVersionCompare() {
        History h1 = new History("0.1 Draft", "01-05-2020", "abc", null);
        History h2 = new History("0.2", "01-05-2020", "abc", null);
        History h3 = new History("0.9", "01-05-2020", "abc", null);
        History h4 = new History("0.10", "01-05-2020", "abc", null);
        History h5 = new History("0.10.2", "01-05-2020", "abc", null);

        History[] arr = new History[] { h3, h5, h1, h2, h4 };
        Arrays.sort(arr);
        assertEquals(h1.getVersion(), arr[0].getVersion());
        assertEquals(h2.getVersion(), arr[1].getVersion());
        assertEquals(h3.getVersion(), arr[2].getVersion());
        assertEquals(h4.getVersion(), arr[3].getVersion());
        assertEquals(h5.getVersion(), arr[4].getVersion());
    }

    @Test
    public void testSortWithoutVersion() {
        History h1 = new History("b");
        History h2 = new History("a");
        History h3 = new History("0.1", "01-05-2020", "abc", null);

        History[] arr = new History[] { h3, h1, h2 };
        Arrays.sort(arr);
        assertArrayEquals(new History[] { h1, h2, h3 }, arr);
    }

    @Test
    public void testReadXtce() throws Exception {
        try (var reader = new XtceStaxReader("src/test/resources/history.xml")) {
            Header header = reader.readXmlDocument().getHeader();
            assertEquals("1.2", header.getVersion());
            assertEquals("2026-12-04", header.getDate());

            var history = header.getHistoryList();
            assertEquals(2, history.size());
            assertEquals("1.2; 2026-12-04; see https://example.com/?a=1&b=2", history.get(0).getMessage());
            assertEquals("Initial version", history.get(1).getMessage());
            assertNull(history.get(0).getVersion());
            assertNull(history.get(0).getDate());
            assertNull(history.get(0).getAuthor());
        }
    }

    @Test
    public void testInvalidVersion() {
        assertThrows(IllegalArgumentException.class, () -> {
            // don't accept non-standard versions, our comparator can't deal with it
            new History("v0.8", "01-05-2020", "abc", null);
        });
    }
}
