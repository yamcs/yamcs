package org.yamcs.simulator.cfdp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.File;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class CfdpReceiverTest {

    @TempDir
    Path tmp;

    @Test
    public void testResolveInDataDir() throws Exception {
        File dataDir = tmp.resolve("data").toFile();
        dataDir.mkdirs();
        CfdpReceiver receiver = new CfdpReceiver(null, dataDir);
        File root = dataDir.getCanonicalFile();

        assertEquals(new File(root, "a.txt"), receiver.resolveInDataDir("a.txt"));
        assertEquals(new File(root, "a.txt"), receiver.resolveInDataDir("/a.txt"));
        assertEquals(new File(root, "sub/a.txt"), receiver.resolveInDataDir("sub/../sub/a.txt"));
        assertEquals(root, receiver.resolveInDataDir("/"));

        assertNull(receiver.resolveInDataDir(".."));
        assertNull(receiver.resolveInDataDir("../outside.txt"));
        assertNull(receiver.resolveInDataDir("../../../../../../etc/passwd"));
        assertNull(receiver.resolveInDataDir("../data-sibling/a.txt"));
    }

    @Test
    public void testSanitize() {
        CfdpReceiver receiver = new CfdpReceiver(null, tmp.toFile());
        assertEquals(".._.._x.py", receiver.sanitize("../../x.py"));
        assertEquals(".._etc_x.py", receiver.sanitize("..\\etc\\x.py"));
    }
}
