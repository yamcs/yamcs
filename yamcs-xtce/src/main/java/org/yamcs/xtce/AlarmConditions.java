package org.yamcs.xtce;

import java.io.Serializable;
import java.util.HashSet;
import java.util.Set;

/**
 * If several criteria match, the highest level applies.
 */
public class AlarmConditions implements Serializable {

    private static final long serialVersionUID = 1L;

    private MatchCriteria watchAlarm;
    private MatchCriteria warningAlarm;
    private MatchCriteria distressAlarm;
    private MatchCriteria criticalAlarm;
    private MatchCriteria severeAlarm;

    public MatchCriteria getWatchAlarm() {
        return watchAlarm;
    }

    public void setWatchAlarm(MatchCriteria watchAlarm) {
        this.watchAlarm = watchAlarm;
    }

    public MatchCriteria getWarningAlarm() {
        return warningAlarm;
    }

    public void setWarningAlarm(MatchCriteria warningAlarm) {
        this.warningAlarm = warningAlarm;
    }

    public MatchCriteria getDistressAlarm() {
        return distressAlarm;
    }

    public void setDistressAlarm(MatchCriteria distressAlarm) {
        this.distressAlarm = distressAlarm;
    }

    public MatchCriteria getCriticalAlarm() {
        return criticalAlarm;
    }

    public void setCriticalAlarm(MatchCriteria criticalAlarm) {
        this.criticalAlarm = criticalAlarm;
    }

    public MatchCriteria getSevereAlarm() {
        return severeAlarm;
    }

    public void setSevereAlarm(MatchCriteria severeAlarm) {
        this.severeAlarm = severeAlarm;
    }

    public Set<Parameter> getDependentParameters() {
        Set<Parameter> dependentParameters = new HashSet<>();
        for (MatchCriteria mc : new MatchCriteria[] { watchAlarm, warningAlarm, distressAlarm, criticalAlarm,
                severeAlarm }) {
            if (mc != null) {
                dependentParameters.addAll(mc.getDependentParameters());
            }
        }
        return dependentParameters;
    }

    @Override
    public String toString() {
        return "AlarmConditions(watch: " + watchAlarm + ", warning: " + warningAlarm + ", distress: " + distressAlarm
                + ", critical: " + criticalAlarm + ", severe: " + severeAlarm + ")";
    }
}
