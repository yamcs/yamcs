package org.yamcs.mdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.yamcs.YConfiguration;
import org.yamcs.utils.TimeEncoding;

import jxl.Workbook;
import jxl.write.Label;
import jxl.write.WritableWorkbook;

/**
 * Loads a spreadsheet where the container inheritance condition refers to a member of an aggregate parameter, and
 * verifies that packets are matched accordingly.
 */
public class SpreadsheetAggregateConditionTest {
    @TempDir
    Path tempDir;

    @BeforeAll
    public static void beforeAll() {
        TimeEncoding.setUp();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/TEST/header/apid==5",
            "/TEST/header.apid==5",
            "header.apid.raw==5",
            "header/version==1;header/apid==5",
            "&(header/version==1;header.apid==5)",
            "&(header/apid==$header/expected)",
    })
    public void testInheritanceCondition(String condition) throws Exception {
        var file = tempDir.resolve("test.xls").toFile();
        writeSpreadsheet(file, condition);
        var mdb = MdbFactory.createInstance(List.of(YConfiguration.wrap(Map.of(
                "type", "sheet",
                "spec", file.getAbsolutePath()))), false, false);

        var value = mdb.getParameter("/TEST/value");
        var extractor = new XtceTmExtractor(mdb);
        extractor.provideAll();

        var match = extractor.processPacket(new byte[] { 1, 5, 5, 42 }, 0, 0, 0,
                mdb.getSequenceContainer("/TEST/base")).getParameterResult().getFirstInserted(value);
        assertNotNull(match);
        assertEquals(42, match.getEngValue().getUint32Value());

        var noMatch = extractor.processPacket(new byte[] { 1, 6, 5, 42 }, 0, 0, 0,
                mdb.getSequenceContainer("/TEST/base")).getParameterResult().getFirstInserted(value);
        assertNull(noMatch);
    }

    private static void writeSpreadsheet(File file, String condition) throws Exception {
        WritableWorkbook workbook = Workbook.createWorkbook(file);
        addSheet(workbook, "General", new String[][] {
                { "format version", "name", "document version" },
                { "7.4", "TEST", "1" } });
        addSheet(workbook, "DataTypes", new String[][] {
                { "type name", "eng type", "raw type", "encoding" },
                { "uint8", "uint32", "uint", "unsigned(8,BE)" },
                { "header_t", "{uint8 version; uint8 apid; uint8 expected;}" } });
        addSheet(workbook, "Parameters", new String[][] {
                { "parameter name", "data type" },
                { "header", "header_t" },
                { "value", "uint8" } });
        addSheet(workbook, "Containers", new String[][] {
                { "container name", "parent", "condition", "entry", "position" },
                { "base" },
                { "", "", "", "header" },
                {},
                { "child", "base", condition },
                { "", "", "", "value" } });
        workbook.write();
        workbook.close();
    }

    private static void addSheet(WritableWorkbook workbook, String name, String[][] rows) throws Exception {
        var sheet = workbook.createSheet(name, workbook.getNumberOfSheets());
        for (int row = 0; row < rows.length; row++) {
            for (int col = 0; col < rows[row].length; col++) {
                sheet.addCell(new Label(col, row, rows[row][col]));
            }
        }
    }
}
