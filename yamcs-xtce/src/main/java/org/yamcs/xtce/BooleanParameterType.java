package org.yamcs.xtce;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class BooleanParameterType extends BooleanDataType implements ParameterType {

    private static final long serialVersionUID = 2L;

    private BooleanAlarm defaultAlarm;
    private List<BooleanContextAlarm> contextAlarmList;

    public BooleanParameterType(Builder builder) {
        super(builder);
        this.defaultAlarm = builder.defaultAlarm;
        this.contextAlarmList = builder.contextAlarmList;

        if (builder.baseType instanceof BooleanParameterType) {
            BooleanParameterType baseType = (BooleanParameterType) builder.baseType;
            if (builder.defaultAlarm == null) {
                this.defaultAlarm = baseType.defaultAlarm;
            }
            if (builder.contextAlarmList == null) {
                this.contextAlarmList = baseType.contextAlarmList;
            }
        }
    }

    /**
     * Creates a shallow copy of the parameter type
     * 
     */
    public BooleanParameterType(BooleanParameterType t) {
        super(t);
        this.defaultAlarm = t.defaultAlarm;
        this.contextAlarmList = t.contextAlarmList;
    }

    public BooleanAlarm getDefaultAlarm() {
        return defaultAlarm;
    }

    public List<BooleanContextAlarm> getContextAlarmList() {
        return contextAlarmList;
    }

    @Override
    public boolean hasAlarm() {
        return defaultAlarm != null || (contextAlarmList != null && !contextAlarmList.isEmpty());
    }

    @Override
    public Set<Parameter> getDependentParameters() {
        Set<Parameter> dependentParameters = new HashSet<>();
        if (defaultAlarm != null) {
            dependentParameters.addAll(defaultAlarm.getConditionParameters());
        }
        if (contextAlarmList != null) {
            for (BooleanContextAlarm bca : contextAlarmList) {
                dependentParameters.addAll(bca.getContextMatch().getDependentParameters());
                dependentParameters.addAll(bca.getConditionParameters());
            }
        }
        return dependentParameters;
    }

    @Override
    public Builder toBuilder() {
        return new Builder(this);
    }

    public static class Builder extends BooleanDataType.Builder<Builder> implements ParameterType.Builder<Builder> {
        private BooleanAlarm defaultAlarm;
        private List<BooleanContextAlarm> contextAlarmList;

        public Builder() {

        }

        public Builder(BooleanParameterType booleanParameterType) {
            super(booleanParameterType);
            this.defaultAlarm = booleanParameterType.defaultAlarm;
            this.contextAlarmList = booleanParameterType.contextAlarmList;
        }

        public void setDefaultAlarm(BooleanAlarm defaultAlarm) {
            this.defaultAlarm = defaultAlarm;
        }

        public void setContextAlarmList(List<BooleanContextAlarm> contextAlarmList) {
            this.contextAlarmList = contextAlarmList;
        }

        @Override
        public BooleanParameterType build() {
            return new BooleanParameterType(this);
        }
    }
}
