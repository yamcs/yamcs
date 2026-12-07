package org.yamcs.simulator.pus;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public abstract class AbstractPusService {
    // start errors
    static final int START_ERR_INVALID_PUS_SUBTYPE = 1;
    static final int START_ERR_NOT_IMPLEMENTED = 2;
    // ST[9] start error
    static final int START_ERR_INVALID_RATE_EXPONENT = 4;
    // scheduling (ST[11] time-based / ST[22] position-based) start errors, shared by both services
    static final int START_ERR_MAX_SUBSCHEDULES_REACHED = 3;
    static final int START_ERR_UNKNOWN_GROUP = 4;
    static final int START_ERR_MAX_GROUPS_REACHED = 5;
    static final int START_ERR_GROUP_HAS_ACTIVITIES = 6;
    static final int START_ERR_GROUP_EXISTS = 7;
    // event-action (ST[19]) start errors
    static final int START_ERR_EVENT_ACTION_EXISTS = 8;
    static final int START_ERR_UNKNOWN_EVENT_ACTION = 9;
    static final int START_ERR_EVENT_ACTION_ENABLED = 10;
    static final int START_ERR_MAX_EVENT_ACTIONS_REACHED = 11;
    // parameter management (ST[20]) start errors
    static final int START_ERR_UNKNOWN_PARAMETER = 12;
    static final int START_ERR_INVALID_REQUEST = 13;

    // completion errors
    static final int COMPL_ERR_NOT_IMPLEMENTED = 2;
    static final int COMPL_ERR_INVALID_EVENT_ID = 3;
    static final int COMPL_ERR_SCHEDULE_TIME_IN_THE_PAST = 4;
    static final int COMPL_ERR_SCHEDULE_POSITION_IN_THE_PAST = 5;

    protected final Logger log = LoggerFactory.getLogger(this.getClass());
    protected final PusSimulator pusSimulator;
    protected final int pusType;

    public AbstractPusService(PusSimulator pusSimulator, int pusType) {
        this.pusSimulator = pusSimulator;
        this.pusType = pusType;
    }

    public void start() {

    }
    public abstract void executeTc(PusTcPacket tc);
    
    public PusTmPacket newPacket(int subtype, int userDataLength) {
        return pusSimulator.newPacket(pusType, subtype, userDataLength);
    }

    public void ack_start(PusTcPacket tc) {
        pusSimulator.transmitRealtimeTM(pusSimulator.ack(tc, 3));
    }
    public void nack_start(PusTcPacket tc, int code) {
        pusSimulator.transmitRealtimeTM(pusSimulator.nack(tc, 4, code));
    }

    public void ack_progress(PusTcPacket tc) {
        pusSimulator.transmitRealtimeTM(pusSimulator.ack(tc, 5));
    }
    public void nack_progress(PusTcPacket tc, int code) {
        pusSimulator.transmitRealtimeTM(pusSimulator.nack(tc, 6, code));
    }

    public void nack_start(PusTcPacket tc, int code, byte[] failureData) {
        pusSimulator.transmitRealtimeTM(pusSimulator.nack(tc, 4, code, failureData));
    }

    public void ack_completion(PusTcPacket tc) {
        pusSimulator.transmitRealtimeTM(pusSimulator.ack(tc, 7));
    }
    public void nack_completion(PusTcPacket tc, int code) {
        pusSimulator.transmitRealtimeTM(pusSimulator.nack(tc, 8, code));
    }
}