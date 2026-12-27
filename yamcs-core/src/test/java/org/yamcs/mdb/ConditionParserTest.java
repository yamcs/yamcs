package org.yamcs.mdb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.yamcs.xtce.ANDedConditions;
import org.yamcs.xtce.AggregateParameterType;
import org.yamcs.xtce.ArrayParameterType;
import org.yamcs.xtce.Condition;
import org.yamcs.xtce.IntegerDataEncoding;
import org.yamcs.xtce.IntegerParameterType;
import org.yamcs.xtce.Member;
import org.yamcs.xtce.Parameter;
import org.yamcs.xtce.ParameterOrArgumentRef;
import org.yamcs.xtce.ParameterType;
import org.yamcs.xtce.PathElement;
import org.yamcs.xtce.util.ParameterReference;

public class ConditionParserTest {
    private static final IntegerParameterType INT_TYPE = new IntegerParameterType.Builder().setName("uint8")
            .setEncoding(new IntegerDataEncoding.Builder().setSizeInBits(8)).build();

    private final Map<String, ParameterReference> refs = new HashMap<>();
    private final ConditionParser parser = new ConditionParser(
            name -> refs.computeIfAbsent(name, ParameterReference::new));

    @Test
    public void testComparisonOnAggregateMember() throws Exception {
        for (String name : new String[] { "/MDB/header/apid", "/MDB/header.apid" }) {
            var comparison = parser.toComparison(name + "==1");
            refs.get(name).resolved(header(), path("apid"));
            verifyRef("/MDB/header", "apid", comparison.getRef());
        }
    }

    @Test
    public void testComparisonOnRawAggregateMember() throws Exception {
        var comparison = parser.toComparison("/MDB/header.apid.raw==1");
        refs.get("/MDB/header.apid").resolved(header(), path("apid"));
        verifyRef("/MDB/header", "apid", comparison.getRef());
        assertFalse(comparison.getRef().useCalibratedValue());
    }

    @Test
    public void testComparisonOnArrayElement() throws Exception {
        var comparison = parser.toComparison("/MDB/array[2]==1");
        refs.get("/MDB/array[2]").resolved(array(), path("[2]"));
        verifyRef("/MDB/array", "[2]", comparison.getRef());
    }

    @Test
    public void testComparisonOnPlainParameter() throws Exception {
        var comparison = parser.toComparison("/MDB/plain.raw==1");
        refs.get("/MDB/plain").resolved(parameter("plain", INT_TYPE), null);
        assertNull(comparison.getRef().getMemberPath());
        assertFalse(comparison.getRef().useCalibratedValue());
    }

    @Test
    public void testComparisonOnWholeAggregate() throws Exception {
        parser.toComparison("/MDB/header==1");
        var ref = refs.get("/MDB/header");
        assertThrows(IllegalArgumentException.class, () -> ref.resolved(header(), null));
    }

    @Test
    public void testConditionOnAggregateMember() throws Exception {
        var condition = parseCondition("/MDB/header/apid==1");
        refs.get("/MDB/header/apid").resolved(header(), path("apid"));
        verifyRef("/MDB/header", "apid", condition.getLeftRef());
    }

    @Test
    public void testConditionBetweenMembers() throws Exception {
        var condition = parseCondition("/MDB/header/apid==$/MDB/array[2]");
        refs.get("/MDB/header/apid").resolved(header(), path("apid"));
        refs.get("/MDB/array[2]").resolved(array(), path("[2]"));
        verifyRef("/MDB/header", "apid", condition.getLeftRef());
        verifyRef("/MDB/array", "[2]", condition.getRightRef());
    }

    @Test
    public void testInvalidValueForMember() throws Exception {
        parser.toComparison("/MDB/header/apid==abc");
        parseCondition("/MDB/header.apid==abc");
        for (var ref : refs.values()) {
            assertThrows(IllegalArgumentException.class, () -> ref.resolved(header(), path("apid")));
        }
    }

    private Condition parseCondition(String expression) throws Exception {
        var and = (ANDedConditions) parser.parseBooleanExpression(expression);
        return (Condition) and.getExpressionList().get(0);
    }

    private static void verifyRef(String parameter, String path, ParameterOrArgumentRef ref) {
        assertEquals(parameter, ref.getName());
        assertEquals(path, PathElement.pathToString(ref.getMemberPath()));
    }

    private static PathElement[] path(String element) {
        return new PathElement[] { PathElement.fromString(element) };
    }

    private static Parameter header() {
        return parameter("header", new AggregateParameterType.Builder().setName("header_t")
                .addMember(new Member("apid", INT_TYPE)).build());
    }

    private static Parameter array() {
        return parameter("array", new ArrayParameterType.Builder().setName("array_t")
                .setNumberOfDimensions(1).setElementType(INT_TYPE).build());
    }

    private static Parameter parameter(String name, ParameterType type) {
        var p = new Parameter(name);
        p.setQualifiedName("/MDB/" + name);
        p.setParameterType(type);
        return p;
    }
}
