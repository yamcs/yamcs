package org.yamcs.mdb;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FileWriter;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yamcs.ConfigurationException;

public class XtceLoaderXIncludeTest {

    @TempDir
    Path dir;

    @Test
    public void testIncludedFileChangeInvalidatesCache() throws Exception {
        Path main = dir.resolve("main.xml");
        Path tm = dir.resolve("tm.xml");
        Files.writeString(main, """
                <SpaceSystem name="Main" xmlns="http://www.omg.org/spec/XTCE/20180204"
                    xmlns:xi="http://www.w3.org/2001/XInclude">
                  <xi:include href="tm.xml"/>
                </SpaceSystem>
                """);
        Files.writeString(tm, """
                <TelemetryMetaData xmlns="http://www.omg.org/spec/XTCE/20180204"/>
                """);
        Files.setLastModifiedTime(tm, FileTime.fromMillis(1_000_000));

        XtceLoader loader = new XtceLoader(main.toString());
        loader.loadList();
        assertThrows(ConfigurationException.class, loader::getWriter);

        Path consistencyFile = dir.resolve("consistency_date");
        try (FileWriter fw = new FileWriter(consistencyFile.toFile())) {
            loader.writeConsistencyDate(fw);
        }

        assertFalse(needsUpdate(main, consistencyFile));
        Files.setLastModifiedTime(tm, FileTime.fromMillis(2_000_000));
        assertTrue(needsUpdate(main, consistencyFile));
    }

    private static boolean needsUpdate(Path main, Path consistencyFile) throws Exception {
        try (RandomAccessFile raf = new RandomAccessFile(consistencyFile.toFile(), "r")) {
            return new XtceLoader(main.toString()).needsUpdate(raf);
        }
    }
}
