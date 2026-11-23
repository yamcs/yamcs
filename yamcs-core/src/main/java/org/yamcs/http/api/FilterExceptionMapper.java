package org.yamcs.http.api;

import org.yamcs.api.FilterSyntaxException;
import org.yamcs.http.BadRequestException;
import org.yamcs.utils.parser.Filter;
import org.yamcs.utils.parser.FilterParserConstants;
import org.yamcs.utils.parser.ParseException;
import org.yamcs.utils.parser.Token;
import org.yamcs.utils.parser.TokenMgrError;

/**
 * Maps filter parse failures to a {@link BadRequestException}, with the location of the error as detail.
 */
public class FilterExceptionMapper {

    /**
     * Maps a semantic error (unknown field, incorrect type, ...), keeping the message of the exception.
     */
    public static BadRequestException mapCustomParseException(ParseException e) {
        return toBadRequest(e.getMessage(), e.currentToken);
    }

    /**
     * Maps a syntax error raised by the parser.
     * <p>
     * The reported location is that of the unexpected token. This is the token following the last consumed token,
     * unless that is the end of input. In that case, the last token that is not whitespace is reported (for example
     * the comparator in <code>message = </code>).
     */
    public static BadRequestException mapParseException(ParseException e, String query) {
        var token = e.currentToken;
        if (token != null) {
            if (token.next != null && token.next.kind != FilterParserConstants.EOF) {
                token = token.next;
            } else if (token.kind == FilterParserConstants.WS) {
                var significantToken = Filter.findLastSignificantToken(query);
                if (significantToken != null) {
                    token = significantToken;
                }
            }
        }
        return toBadRequest("Syntax error in filter", token);
    }

    private static BadRequestException toBadRequest(String message, Token token) {
        var exc = new BadRequestException(message);
        if (token != null) {
            exc.setDetail(FilterSyntaxException.newBuilder()
                    .setBeginLine(token.beginLine)
                    .setBeginColumn(token.beginColumn)
                    .setEndLine(token.endLine)
                    .setEndColumn(token.endColumn)
                    .build());
        }
        return exc;
    }

    /**
     * Maps a lexical error raised by the token manager.
     * <p>
     * When the error is caused by reaching the end of the input (for example an unterminated string), the token
     * manager reports a location just past the last character. In that case the last character of the query is
     * reported instead.
     */
    public static BadRequestException mapTokenMgrError(TokenMgrError e, String query) {
        var exc = new BadRequestException("Syntax error in filter");
        if (e.errorLine >= 0 && e.errorColumn >= 0) {
            int line = e.errorLine;
            int column = e.errorColumn;

            var last = lastCharLocation(query);
            if (last != null && (line > last[0] || (line == last[0] && column > last[1]))) {
                line = last[0];
                column = last[1];
            }

            exc.setDetail(FilterSyntaxException.newBuilder()
                    .setBeginLine(line)
                    .setBeginColumn(column)
                    .setEndLine(line)
                    .setEndColumn(column)
                    .build());
        }
        return exc;
    }

    /**
     * Returns the 1-based line and column of the last non-line-terminator character, using the same line counting
     * as the parser (\n, \r or \r\n), or null if there is no such character.
     */
    private static int[] lastCharLocation(String query) {
        int[] result = null;
        int line = 1;
        int column = 0;
        for (int i = 0; i < query.length(); i++) {
            char c = query.charAt(i);
            if (c == '\n') {
                if (i == 0 || query.charAt(i - 1) != '\r') {
                    line++;
                }
                column = 0;
            } else if (c == '\r') {
                line++;
                column = 0;
            } else {
                column++;
                result = new int[] { line, column };
            }
        }
        return result;
    }
}
