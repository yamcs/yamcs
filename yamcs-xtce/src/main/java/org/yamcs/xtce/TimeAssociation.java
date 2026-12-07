package org.yamcs.xtce;

/**
 * Time association for a sequence entry.
 * <p>
 * XTCE models this as a parameter instance reference plus optional interpolation and offset metadata.
 */
public class TimeAssociation extends ParameterInstanceRef {
    private static final long serialVersionUID = 1L;

    public enum UnitType {
        // PIXXEL: the second name is what XTCE 1.3 calls the unit; both are read
        SI_NANOSECOND("si_nanosecond", "nanoseconds"),
        SI_MICROSECOND("si_microsecond", "microseconds"),
        SI_MILLSECOND("si_millsecond", "milliseconds"),
        SI_SECOND("si_second", "seconds"),
        MINUTE("minute", "minutes"),
        DAY("day", "days"),
        JULIAN_YEAR("julianYear", "years");

        private final String xtceName;
        private final String xtce13Name;

        UnitType(String xtceName, String xtce13Name) {
            this.xtceName = xtceName;
            this.xtce13Name = xtce13Name;
        }

        public String xtceName() {
            return xtceName;
        }

        public static UnitType fromXtceName(String xtceName) {
            for (var unit : values()) {
                if (unit.xtceName.equals(xtceName) || unit.xtce13Name.equals(xtceName)) {
                    return unit;
                }
            }
            throw new IllegalArgumentException("Invalid time association unit '" + xtceName + "'");
        }
    }

    private boolean interpolateTime = true;
    private Double offset;
    private UnitType unit = UnitType.SI_SECOND;

    public TimeAssociation(boolean useCalibratedValue) {
        super(useCalibratedValue);
    }

    public boolean isInterpolateTime() {
        return interpolateTime;
    }

    public void setInterpolateTime(boolean interpolateTime) {
        this.interpolateTime = interpolateTime;
    }

    public Double getOffset() {
        return offset;
    }

    public void setOffset(Double offset) {
        this.offset = offset;
    }

    public UnitType getUnit() {
        return unit;
    }

    public void setUnit(UnitType unit) {
        this.unit = unit;
    }
}
