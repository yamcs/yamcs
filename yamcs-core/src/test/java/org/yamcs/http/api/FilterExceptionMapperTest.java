package org.yamcs.http.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.yamcs.api.FilterSyntaxException;
import org.yamcs.http.BadRequestException;

public class FilterExceptionMapperTest {

    private static FilterSyntaxException parseError(String query) {
        var e = assertThrows(BadRequestException.class, () -> EventFilterFactory.create(query));
        return (FilterSyntaxException) e.getDetail();
    }

    @Test
    public void testSyntaxErrorPointsAtUnexpectedToken() {
        var detail = parseError("message = (");
        assertEquals(1, detail.getBeginLine());
        assertEquals(11, detail.getBeginColumn());
        assertEquals(11, detail.getEndColumn());
    }

    @Test
    public void testSyntaxErrorAtEndOfInputPointsAtLastToken() {
        var detail = parseError("message =");
        assertEquals(1, detail.getBeginLine());
        assertEquals(9, detail.getBeginColumn());
        assertEquals(9, detail.getEndColumn());
    }

    @Test
    public void testSyntaxErrorBeforeTrailingWhitespacePointsAtLastToken() {
        var detail = parseError("message = \n ");
        assertEquals(1, detail.getBeginLine());
        assertEquals(9, detail.getBeginColumn());
        assertEquals(9, detail.getEndColumn());

        detail = parseError("message = \"a\" AND ");
        assertEquals(1, detail.getBeginLine());
        assertEquals(15, detail.getBeginColumn());
        assertEquals(17, detail.getEndColumn());
    }

    @Test
    public void testTabsCountAsOneColumn() {
        assertEquals(parseError("message  = ("), parseError("message\t\t= ("));
    }

    @Test
    public void testUnterminatedStringPointsAtLastChar() {
        var detail = parseError("message = \"abc");
        assertEquals(1, detail.getBeginLine());
        assertEquals(14, detail.getBeginColumn());
        assertEquals(1, detail.getEndLine());
        assertEquals(14, detail.getEndColumn());
    }

    @Test
    public void testUnterminatedStringOnLaterLine() {
        var detail = parseError("message = \"a\"\r\nand source = \"xy");
        assertEquals(2, detail.getBeginLine());
        assertEquals(16, detail.getBeginColumn());
    }
}
