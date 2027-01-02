package org.yamcs.mdb;

import java.util.Iterator;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yamcs.parameter.ParameterValue;
import org.yamcs.alarms.AlarmReporter;
import org.yamcs.alarms.AlarmServer;
import org.yamcs.mdb.MatchCriteriaEvaluator.MatchResult;
import org.yamcs.parameter.LastValueCache;
import org.yamcs.parameter.ParameterProcessorManager;
import org.yamcs.protobuf.Pvalue.MonitoringResult;
import org.yamcs.protobuf.Pvalue.RangeCondition;
import org.yamcs.protobuf.Yamcs.Value.Type;
import org.yamcs.xtce.AlarmConditions;
import org.yamcs.xtce.AlarmLevels;
import org.yamcs.xtce.AlarmRanges;
import org.yamcs.xtce.AlarmType;
import org.yamcs.xtce.BooleanAlarm;
import org.yamcs.xtce.BooleanContextAlarm;
import org.yamcs.xtce.BooleanParameterType;
import org.yamcs.xtce.EnumeratedParameterType;
import org.yamcs.xtce.EnumerationAlarm;
import org.yamcs.xtce.EnumerationAlarm.EnumerationAlarmItem;
import org.yamcs.xtce.util.DoubleRange;
import org.yamcs.xtce.EnumerationContextAlarm;
import org.yamcs.xtce.FloatParameterType;
import org.yamcs.xtce.IntegerParameterType;
import org.yamcs.xtce.MatchCriteria;
import org.yamcs.xtce.NumericAlarm;
import org.yamcs.xtce.NumericContextAlarm;
import org.yamcs.xtce.Parameter;
import org.yamcs.xtce.ParameterType;

/**
 * Part of the TM processing chain. Is called upon by the ParameterRequestManager whenever a new parameter value may
 * need alarms published together with it.
 */
public class ParameterAlarmChecker {

    private AlarmReporter alarmReporter;

    private AlarmServer<Parameter, ParameterValue> alarmServer;

    ParameterProcessorManager ppm;
    Logger log = LoggerFactory.getLogger(this.getClass());

    LastValueCache lastValueCache;
    final ProcessorData pdata;

    public ParameterAlarmChecker(ParameterProcessorManager ppm, ProcessorData pdata) {
        this.ppm = ppm;
        this.lastValueCache = ppm.getLastValueCache();
        this.pdata = pdata;
    }

    /**
     * Called from the ParameterRequestManager when a new parameter has been subscribed Check and subscribe any
     * dependencies required for alarm checking
     */
    public void parameterSubscribed(Parameter p) {
        ParameterType ptype = pdata.getParameterType(p);
        if (ptype == null) {
            log.debug("Parameter {} has no type", p.getName());
            return;
        }
        Set<Parameter> params = ptype.getDependentParameters();
        ppm.subscribeToProviders(params);
    }

    /**
     * Updates the iterator supplied ParameterValues with monitoring (out of limits) information.
     * <p>
     * The method is called once before the algorithms are run and once after the algorithms to also check the new
     * values.
     */
    public void performAlarmChecking(ProcessingContext processingCtx, Iterator<ParameterValue> it) {
        while (it.hasNext()) {
            ParameterValue pval = it.next();
            ParameterType ptype = pdata.getParameterType(pval.getParameter());
            if (ptype != null && ptype.hasAlarm()) {
                performAlarmChecking(processingCtx, pval, ptype);
            } else if (pval.getMonitoringResult() != null) {
                // monitoring result set already - either processed parameters or some service like the
                // TimeCorrelationService
                if (alarmServer != null) {
                    alarmServer.update(pval, 1, false, false);
                }

            } // else do not set the MonitoringResult
        }
    }

    public void enableReporting(AlarmReporter reporter) {
        this.alarmReporter = reporter;
    }

    public void enableServer(AlarmServer<Parameter, ParameterValue> server) {
        this.alarmServer = server;
    }

    /**
     * Updates the ParameterValue with monitoring (out of limits) information
     */
    private void performAlarmChecking(ProcessingContext processingCtx, ParameterValue pv, ParameterType ptype) {
        if (ptype instanceof FloatParameterType) {
            performAlarmCheckingFloat(processingCtx, (FloatParameterType) ptype, pv);
        } else if (ptype instanceof EnumeratedParameterType) {
            performAlarmCheckingEnumerated(processingCtx, (EnumeratedParameterType) ptype, pv);
        } else if (ptype instanceof IntegerParameterType) {
            performAlarmCheckingInteger(processingCtx, (IntegerParameterType) ptype, pv);
        } else if (ptype instanceof BooleanParameterType) {
            performAlarmCheckingBoolean(processingCtx, (BooleanParameterType) ptype, pv);
        }
    }

    private void performAlarmCheckingInteger(ProcessingContext processingCtx,
            IntegerParameterType ipt, ParameterValue pv) {
        long intCalValue = 0;
        if (pv.getEngValue().getType() == Type.SINT32) {
            intCalValue = pv.getEngValue().getSint32Value();
        } else if (pv.getEngValue().getType() == Type.UINT32) {
            intCalValue = 0xFFFFFFFFL & pv.getEngValue().getUint32Value();
        } else if (pv.getEngValue().getType() == Type.SINT64) {
            intCalValue = pv.getEngValue().getSint64Value();
        } else if (pv.getEngValue().getType() == Type.UINT64) {
            intCalValue = pv.getEngValue().getUint64Value();
        } else {
            throw new IllegalStateException("Unexpected integer value");
        }

        // Determine applicable ranges based on context
        boolean mon = false;
        AlarmType alarmType = null;
        AlarmRanges staticAlarmRanges = null;
        int minViolations = 1;
        boolean autoAck = false;
        boolean latching = false;
        if (ipt.getContextAlarmList() != null) {
            for (NumericContextAlarm nca : ipt.getContextAlarmList()) {
                MatchCriteriaEvaluator evaluator = pdata.getEvaluator(nca.getContextMatch());
                if (evaluator.evaluate(processingCtx) == MatchResult.OK) {
                    mon = true;
                    alarmType = nca;
                    staticAlarmRanges = nca.getStaticAlarmRanges();
                    minViolations = nca.getMinViolations();
                    autoAck = nca.isAutoAck();
                    latching = nca.isLatching();
                    break;
                }
            }
        }

        NumericAlarm defaultAlarm = ipt.getDefaultAlarm();
        if (!mon && defaultAlarm != null) {
            alarmType = defaultAlarm;
            staticAlarmRanges = defaultAlarm.getStaticAlarmRanges();
            minViolations = defaultAlarm.getMinViolations();
            autoAck = defaultAlarm.isAutoAck();
            latching = defaultAlarm.isLatching();
        }

        // Set MonitoringResult
        pv.setMonitoringResult(null); // The default is DISABLED, but set it to null, so that below code is more
                                      // readable
        if (staticAlarmRanges != null) {
            checkStaticAlarmRanges(pv, intCalValue, staticAlarmRanges);
        }
        raiseToMatchingCondition(processingCtx, pv, alarmType);

        // Notify when severity changes
        if (alarmReporter != null) {
            alarmReporter.reportNumericParameterEvent(pv, alarmType, minViolations);
        }
        if (alarmServer != null) {
            alarmServer.update(pv, minViolations, autoAck, latching);
        }
    }

    private void performAlarmCheckingFloat(ProcessingContext processingCtx,
            FloatParameterType fpt, ParameterValue pv) {
        double doubleCalValue = 0;
        if (pv.getEngValue().getType() == Type.FLOAT) {
            doubleCalValue = pv.getEngValue().getFloatValue();
        } else if (pv.getEngValue().getType() == Type.DOUBLE) {
            doubleCalValue = pv.getEngValue().getDoubleValue();
        } else {
            throw new IllegalStateException("Unexpected float value");
        }

        // Determine applicable AlarmType based on context
        boolean mon = false;
        AlarmType alarmType = null;
        AlarmRanges staticAlarmRanges = null;

        int minViolations = 1;
        boolean autoAck = false;
        boolean latching = false;
        if (fpt.getContextAlarmList() != null) {
            for (NumericContextAlarm nca : fpt.getContextAlarmList()) {
                MatchCriteriaEvaluator evaluator = pdata.getEvaluator(nca.getContextMatch());
                if (evaluator.evaluate(processingCtx) == MatchResult.OK) {
                    mon = true;
                    alarmType = nca;
                    staticAlarmRanges = nca.getStaticAlarmRanges();
                    minViolations = nca.getMinViolations();
                    autoAck = nca.isAutoAck();
                    latching = nca.isLatching();
                    break;
                }
            }
        }

        NumericAlarm defaultAlarm = fpt.getDefaultAlarm();
        if (!mon && defaultAlarm != null) {
            alarmType = defaultAlarm;
            staticAlarmRanges = defaultAlarm.getStaticAlarmRanges();
            minViolations = defaultAlarm.getMinViolations();
            autoAck = defaultAlarm.isAutoAck();
            latching = defaultAlarm.isLatching();
        }

        // Set MonitoringResult
        pv.setMonitoringResult(null); // The default is DISABLED, but set it to null, so that below code is more
                                      // readable
        if (staticAlarmRanges != null) {
            checkStaticAlarmRanges(pv, doubleCalValue, staticAlarmRanges);
        }
        raiseToMatchingCondition(processingCtx, pv, alarmType);

        // Notify when severity changes
        if (alarmReporter != null) {
            alarmReporter.reportNumericParameterEvent(pv, alarmType, minViolations);
        }
        if (alarmServer != null) {
            alarmServer.update(pv, minViolations, autoAck, latching);
        }
    }

    private void checkRange(ParameterValue pv, MonitoringResult mr, DoubleRange fr, double v) {
        int x = fr.inRange(v);
        if (x < 0) {
            pv.setMonitoringResult(mr);
            pv.setRangeCondition(RangeCondition.LOW);
        } else if (x > 0) {
            pv.setMonitoringResult(mr);
            pv.setRangeCondition(RangeCondition.HIGH);
        }
    }

    /**
     * Verify limits, giving priority to highest severity
     */
    private void checkStaticAlarmRanges(ParameterValue pv, double doubleCalValue, AlarmRanges staticAlarmRanges) {
        pv.setMonitoringResult(null);
        DoubleRange watchRange = staticAlarmRanges.getWatchRange();
        DoubleRange warningRange = staticAlarmRanges.getWarningRange();
        DoubleRange distressRange = staticAlarmRanges.getDistressRange();
        DoubleRange criticalRange = staticAlarmRanges.getCriticalRange();
        DoubleRange severeRange = staticAlarmRanges.getSevereRange();
        if (severeRange != null) {
            checkRange(pv, MonitoringResult.SEVERE, severeRange, doubleCalValue);
        }
        if (pv.getMonitoringResult() == null && criticalRange != null) {
            checkRange(pv, MonitoringResult.CRITICAL, criticalRange, doubleCalValue);
        }
        if (pv.getMonitoringResult() == null && distressRange != null) {
            checkRange(pv, MonitoringResult.DISTRESS, distressRange, doubleCalValue);
        }
        if (pv.getMonitoringResult() == null && warningRange != null) {
            checkRange(pv, MonitoringResult.WARNING, warningRange, doubleCalValue);
        }
        if (pv.getMonitoringResult() == null && watchRange != null) {
            checkRange(pv, MonitoringResult.WATCH, watchRange, doubleCalValue);
        }

        if (pv.getMonitoringResult() == null) {
            pv.setMonitoringResult(MonitoringResult.IN_LIMITS);
        }

        pv.setWatchRange(watchRange);
        pv.setWarningRange(warningRange);
        pv.setDistressRange(distressRange);
        pv.setCriticalRange(criticalRange);
        pv.setSevereRange(severeRange);
    }

    private void performAlarmCheckingEnumerated(ProcessingContext processingCtx,
            EnumeratedParameterType ept, ParameterValue pv) {
        pv.setMonitoringResult(null); // Default is DISABLED, but that doesn't seem fit when we are checking
        String s = pv.getEngValue().getStringValue();

        EnumerationAlarm alarm = ept.getDefaultAlarm();
        int minViolations = (alarm == null) ? 1 : alarm.getMinViolations();
        if (ept.getContextAlarmList() != null) {
            for (EnumerationContextAlarm nca : ept.getContextAlarmList()) {
                MatchCriteriaEvaluator evaluator = pdata.getEvaluator(nca.getContextMatch());
                if (evaluator.evaluate(processingCtx) == MatchResult.OK) {
                    alarm = nca;
                    minViolations = nca.getMinViolations();
                    break;
                }
            }
        }
        boolean autoAck = false;
        boolean latching = false;

        if (alarm != null) {
            AlarmLevels level = alarm.getDefaultAlarmLevel();
            for (EnumerationAlarmItem eai : alarm.getAlarmList()) {
                if (eai.getEnumerationLabel().equals(s)) {
                    level = eai.getAlarmLevel();
                }
            }

            switch (level) {
            case NORMAL:
                pv.setMonitoringResult(MonitoringResult.IN_LIMITS);
                break;
            case WATCH:
                pv.setMonitoringResult(MonitoringResult.WATCH);
                break;
            case WARNING:
                pv.setMonitoringResult(MonitoringResult.WARNING);
                break;
            case DISTRESS:
                pv.setMonitoringResult(MonitoringResult.DISTRESS);
                break;
            case CRITICAL:
                pv.setMonitoringResult(MonitoringResult.CRITICAL);
                break;
            case SEVERE:
                pv.setMonitoringResult(MonitoringResult.SEVERE);
                break;
            }
            raiseToMatchingCondition(processingCtx, pv, alarm);

            if (alarmReporter != null) {
                alarmReporter.reportEnumeratedParameterEvent(pv, alarm, minViolations);
            }
            autoAck = alarm.isAutoAck();
            latching = alarm.isLatching();
        }

        if (alarmServer != null) {
            alarmServer.update(pv, minViolations, autoAck, latching);
        }
    }

    private void performAlarmCheckingBoolean(ProcessingContext processingCtx, BooleanParameterType bpt,
            ParameterValue pv) {
        pv.setMonitoringResult(null);

        BooleanAlarm alarm = bpt.getDefaultAlarm();
        if (bpt.getContextAlarmList() != null) {
            for (BooleanContextAlarm bca : bpt.getContextAlarmList()) {
                MatchCriteriaEvaluator evaluator = pdata.getEvaluator(bca.getContextMatch());
                if (evaluator.evaluate(processingCtx) == MatchResult.OK) {
                    alarm = bca;
                    break;
                }
            }
        }

        int minViolations = 1;
        boolean autoAck = false;
        boolean latching = false;
        if (alarm != null) {
            pv.setMonitoringResult(MonitoringResult.IN_LIMITS);
            raiseToMatchingCondition(processingCtx, pv, alarm);
            minViolations = alarm.getMinViolations();
            autoAck = alarm.isAutoAck();
            latching = alarm.isLatching();
        }

        if (alarmReporter != null) {
            alarmReporter.reportNumericParameterEvent(pv, alarm, minViolations);
        }
        if (alarmServer != null) {
            alarmServer.update(pv, minViolations, autoAck, latching);
        }
    }

    private void raiseToMatchingCondition(ProcessingContext processingCtx, ParameterValue pv, AlarmType alarm) {
        if (alarm == null || alarm.getAlarmConditions() == null) {
            return;
        }
        AlarmConditions conditions = alarm.getAlarmConditions();
        MonitoringResult result = MonitoringResult.IN_LIMITS;
        if (matches(processingCtx, pv.getParameter(), conditions.getSevereAlarm())) {
            result = MonitoringResult.SEVERE;
        } else if (matches(processingCtx, pv.getParameter(), conditions.getCriticalAlarm())) {
            result = MonitoringResult.CRITICAL;
        } else if (matches(processingCtx, pv.getParameter(), conditions.getDistressAlarm())) {
            result = MonitoringResult.DISTRESS;
        } else if (matches(processingCtx, pv.getParameter(), conditions.getWarningAlarm())) {
            result = MonitoringResult.WARNING;
        } else if (matches(processingCtx, pv.getParameter(), conditions.getWatchAlarm())) {
            result = MonitoringResult.WATCH;
        }

        if (pv.getMonitoringResult() == null || result.getNumber() > pv.getMonitoringResult().getNumber()) {
            pv.setMonitoringResult(result);
        }
    }

    private boolean matches(ProcessingContext processingCtx, Parameter p, MatchCriteria criteria) {
        if (criteria == null) {
            return false;
        }
        try {
            return pdata.getEvaluator(criteria).evaluate(processingCtx) == MatchResult.OK;
        } catch (RuntimeException e) {
            log.warn("Cannot evaluate alarm condition {} of parameter {}", criteria, p.getQualifiedName(), e);
            return false;
        }
    }
}
