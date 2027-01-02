package org.yamcs.xtce;

public class BooleanAlarm extends AlarmType {

    private static final long serialVersionUID = 1L;

    @Override
    public String toString() {
        return "BooleanAlarm(conditions: " + getAlarmConditions() + ", minViolations: " + getMinViolations() + ")";
    }
}
