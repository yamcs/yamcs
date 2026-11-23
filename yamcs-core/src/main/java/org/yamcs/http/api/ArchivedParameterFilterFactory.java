package org.yamcs.http.api;

import org.yamcs.utils.parser.IncorrectTypeException;
import org.yamcs.utils.parser.ParseException;
import org.yamcs.utils.parser.TokenMgrError;
import org.yamcs.utils.parser.UnknownFieldException;

public class ArchivedParameterFilterFactory {

    public static ArchivedParameterFilter create(String query) {
        try {
            return new ArchivedParameterFilter(query);
        } catch (UnknownFieldException | IncorrectTypeException e) {
            throw FilterExceptionMapper.mapCustomParseException(e);
        } catch (ParseException e) {
            throw FilterExceptionMapper.mapParseException(e, query);
        } catch (TokenMgrError e) {
            throw FilterExceptionMapper.mapTokenMgrError(e, query);
        }
    }
}
