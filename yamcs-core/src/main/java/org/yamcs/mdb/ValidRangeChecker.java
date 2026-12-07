package org.yamcs.mdb;

import org.yamcs.parameter.UInt64Value;
import org.yamcs.parameter.Value;
import org.yamcs.xtce.FloatValidRange;
import org.yamcs.xtce.IntegerValidRange;

public class ValidRangeChecker {

    /**
     * checks that x is in the range and returns true if it is and false if it's not
     * 
     * @param fvr
     * @param x
     * @return
     */
    public static boolean checkFloatRange(FloatValidRange fvr, double x) {
        return fvr.inRange(x) == 0;
    }

    /**
     * Same as {@link #checkFloatRange(FloatValidRange, double)} but for 32-bit values: the range limits are rounded to
     * single precision before comparing, so that a limit such as 0.2 includes the float value parsed from "0.2".
     */
    public static boolean checkFloat32Range(FloatValidRange fvr, float x) {
        float min = (float) fvr.getMin();
        float max = (float) fvr.getMax();
        if (!Float.isNaN(min) && (fvr.isMinInclusive() ? x < min : x <= min)) {
            return false;
        }
        if (!Float.isNaN(max) && (fvr.isMaxInclusive() ? x > max : x >= max)) {
            return false;
        }
        return true;
    }

    /**
     * checks that x is in the range and returns true if it is and false if it's not
     * 
     * @param vr
     *            - range to check against
     * @param x
     * @return
     */
    public static boolean checkIntegerRange(IntegerValidRange vr, long x) {
        return (x >= vr.getMinInclusive() && x <= vr.getMaxInclusive());
    }

    public static boolean checkUnsignedIntegerRange(IntegerValidRange vr, long x) {
        return (Long.compareUnsigned(x, vr.getMinInclusive()) >= 0
                && Long.compareUnsigned(x, vr.getMaxInclusive()) <= 0);
    }

    /**
     * Checks if the value is within range. If the value is not of numeric type returns false.
     */
    public static boolean checkFloatRange(FloatValidRange fvr, Value v) {
        switch (v.getType()) {
        case SINT32:
            return checkFloatRange(fvr, v.getSint32Value());
        case SINT64:
            return checkFloatRange(fvr, v.getSint64Value());
        case UINT32:
            return checkFloatRange(fvr, v.getUint32Value() & 0xFFFFFFFFL);
        case UINT64:
            return checkFloatRange(fvr, UInt64Value.unsignedAsDouble(v.getUint64Value()));
        case FLOAT:
            return checkFloat32Range(fvr, v.getFloatValue());
        case DOUBLE:
            return checkFloatRange(fvr, v.getDoubleValue());
        default:
            return false;
        }
    }

    /**
     * Checks if the value is within range. If the value is not of numeric type returns false.
     */
    public static boolean checkIntegerRange(IntegerValidRange ivr, Value v) {
        switch (v.getType()) {
        case SINT32:
            return checkIntegerRange(ivr, v.getSint32Value());
        case SINT64:
            return checkIntegerRange(ivr, v.getSint64Value());
        case UINT32:
            return checkUnsignedIntegerRange(ivr, v.getUint32Value() & 0xFFFFFFFFL);
        case UINT64:
            return checkUnsignedIntegerRange(ivr, v.getUint64Value());
        case FLOAT:
            return checkIntegerRange(ivr, (long)v.getFloatValue());
        case DOUBLE:
            return checkIntegerRange(ivr, (long)v.getDoubleValue());
        default:
            return false;
        }
    }
}
