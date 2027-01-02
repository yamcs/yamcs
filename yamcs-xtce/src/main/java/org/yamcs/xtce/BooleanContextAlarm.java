package org.yamcs.xtce;

public class BooleanContextAlarm extends BooleanAlarm {

    private static final long serialVersionUID = 1L;

    private MatchCriteria contextMatch;

    public MatchCriteria getContextMatch() {
        return contextMatch;
    }

    public void setContextMatch(MatchCriteria contextMatch) {
        this.contextMatch = contextMatch;
    }

    @Override
    public String toString() {
        return "BooleanContextAlarm(contextMatch: " + contextMatch + ", conditions: " + getAlarmConditions()
                + ", minViolations: " + getMinViolations() + ")";
    }
}
