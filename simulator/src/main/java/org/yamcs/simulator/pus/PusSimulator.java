package org.yamcs.simulator.pus;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yamcs.cfdp.pdu.CfdpPacket;
import org.yamcs.simulator.AbstractSimulator;
import org.yamcs.simulator.cfdp.CfdpCcsdsPacket;
import org.yamcs.simulator.cfdp.CfdpReceiver;
import org.yamcs.simulator.cfdp.CfdpSender;
import org.yamcs.simulator.DHSHandler;
import org.yamcs.simulator.EpsLvpduHandler;
import org.yamcs.simulator.FlightDataHandler;
import org.yamcs.simulator.PowerHandler;
import org.yamcs.simulator.RCSHandler;
import org.yamcs.simulator.SimulatorCcsdsPacket;
import org.yamcs.simulator.TcpTmTcLink;
import org.yamcs.simulator.UdpTmFrameLink;

/**
 * PUS (Packet Utilisation Standard) simulator.
 * 
 * Supports services:
 * <ul>
 * <li>ST[01] - request verification</li>
 * <li>ST[02] - device access</li>
 * <li>ST[03] - housekeeping</li>
 * <li>ST[05] - event reporting</li>
 * <li>ST[06] - memory management - TODO</li>
 * <li>ST[09] - time management - only sending the time packet</li>
 * <li>ST[11] - time based schedule</li>
 * <li>ST[12] - on-board monitoring - parameter monitoring subservice</li>
 * <li>ST[13] - large packet transfer - not supported, CFDP is used instead</li>
 * <li>ST[14] - real-time forwarding control</li>
 * <li>ST[15] - on-board storage and retrieval - storage, selection, copy and retrieval, see Pus15Service</li>
 * <li>ST[17] - test</li>
 * <li>ST[19] - event-action</li>
 * <li>ST[20] - on-board parameter management (not the parameter definitions)</li>
 * <li>ST[21] - request sequencing</li>
 * <li>ST[22] - position based schedule</li>
 * <li>ST[23] - file management - TODO</li>
 * 
 * <li>
 * 
 * </ul>
 * 
 */
public class PusSimulator extends AbstractSimulator {
    static final int MAIN_APID = PusPacketConfig.DEFAULT.apid();

    static final int PUS_TYPE_ACK = 1;
    static final int PUS_TYPE_HK = 3;
    static final int PUS_TYPE_EVENT = 5;

    static final int PUS_SUBTYPE_ACK_ACCEPTANCE = 1;
    static final int PUS_SUBTYPE_NACK_ACCEPTANCE = 2;
    static final int PUS_SUBTYPE_ACK_START = 3;
    static final int PUS_SUBTYPE_NACK_START = 4;
    static final int PUS_SUBTYPE_ACK_COMPLETION = 7;
    static final int PUS_SUBTYPE_NACK_COMPLETION = 8;

    static final int START_FAILURE_INVALID_VOLTAGE_NUM = 100;
    private static final Logger log = LoggerFactory.getLogger(PusSimulator.class);

    final Random random = new Random();

    ScheduledThreadPoolExecutor executor;
    TcpTmTcLink tmLink;
    UdpTmFrameLink tmFrameLink;
    final PusTimeEncoding timeEncoding;
    final PusTimeEncoding storageTimeEncoding;
    final PusPacketConfig packetConfig;
    final Pus11ScheduleConfig scheduleConfig;
    final Pus22ScheduleConfig positionScheduleConfig;
    final PusPacketStoreIds packetStoreIds;
    final int apid;

    FlightDataHandler flightDataHandler;
    DHSHandler dhsHandler;
    PowerHandler powerDataHandler;
    RCSHandler rcsHandler;
    EpsLvpduHandler epslvpduHandler;
    CfdpReceiver cfdpReceiver;
    Pus2Service pus2Service;
    Pus3Service pus3Service;
    private volatile CfdpSender cfdpSender;
    Pus5Service pus5Service;
    Pus9Service pus9Service;
    Pus11Service pus11Service;
    Pus12Service pus12Service;
    Pus14Service pus14Service;
    Pus15Service pus15Service;
    Pus17Service pus17Service;
    Pus19Service pus19Service;
    Pus20Service pus20Service;
    Pus21Service pus21Service;
    Pus22Service pus22Service;
    final Pus128Service pus128Service;
    final Pus130Service pus130Service;

    protected BlockingQueue<PusTcPacket> pendingCommands = new ArrayBlockingQueue<>(100);

    @Override
    public void setCfdpSender(CfdpSender cfdpSender) {
        this.cfdpSender = cfdpSender;
    }

    public PusSimulator(File dataDir) {
        this(dataDir, PusTimeEncoding.DEFAULT);
    }

    public PusSimulator(File dataDir, PusTimeEncoding timeEncoding) {
        this(dataDir, timeEncoding, PusTimeEncoding.STORAGE);
    }

    public PusSimulator(File dataDir, PusTimeEncoding timeEncoding, PusTimeEncoding storageTimeEncoding) {
        this(dataDir, timeEncoding, storageTimeEncoding, PusPacketConfig.DEFAULT, new Pus11ScheduleConfig(timeEncoding));
    }

    public PusSimulator(File dataDir, PusTimeEncoding timeEncoding, PusTimeEncoding storageTimeEncoding,
            PusPacketConfig packetConfig, Pus11ScheduleConfig scheduleConfig) {
        this(dataDir, timeEncoding, storageTimeEncoding, packetConfig, scheduleConfig, true);
    }

    public PusSimulator(File dataDir, PusTimeEncoding timeEncoding, PusTimeEncoding storageTimeEncoding,
            PusPacketConfig packetConfig, Pus11ScheduleConfig scheduleConfig, boolean demoHousekeeping) {
        this(dataDir, timeEncoding, storageTimeEncoding, packetConfig, scheduleConfig, Pus22ScheduleConfig.DEFAULT,
                demoHousekeeping);
    }

    public PusSimulator(File dataDir, PusTimeEncoding timeEncoding, PusTimeEncoding storageTimeEncoding,
            PusPacketConfig packetConfig, Pus11ScheduleConfig scheduleConfig,
            Pus22ScheduleConfig positionScheduleConfig, boolean demoHousekeeping) {
        this(dataDir, timeEncoding, storageTimeEncoding, packetConfig, scheduleConfig, positionScheduleConfig,
                PusPacketStoreIds.DEFAULT, demoHousekeeping);
    }

    /**
     * @param packetStoreIds
     *            type, size and stores of the ST[15] packet store ID
     */
    public PusSimulator(File dataDir, PusTimeEncoding timeEncoding, PusTimeEncoding storageTimeEncoding,
            PusPacketConfig packetConfig, Pus11ScheduleConfig scheduleConfig,
            Pus22ScheduleConfig positionScheduleConfig, PusPacketStoreIds packetStoreIds, boolean demoHousekeeping) {
        this.timeEncoding = timeEncoding;
        this.storageTimeEncoding = storageTimeEncoding;
        this.packetConfig = packetConfig;
        this.scheduleConfig = scheduleConfig;
        this.positionScheduleConfig = positionScheduleConfig;
        this.packetStoreIds = packetStoreIds;
        this.apid = packetConfig.apid();
        powerDataHandler = new PowerHandler();
        rcsHandler = new RCSHandler();
        epslvpduHandler = new EpsLvpduHandler();
        flightDataHandler = new FlightDataHandler();
        dhsHandler = new DHSHandler();
        cfdpReceiver = new CfdpReceiver(this, dataDir);
        pus2Service = new Pus2Service(this);
        pus3Service = new Pus3Service(this, flightDataHandler, powerDataHandler,
                dhsHandler, rcsHandler, epslvpduHandler, demoHousekeeping);
        pus5Service = new Pus5Service(this);
        pus9Service = new Pus9Service(this);
        pus11Service = new Pus11Service(this);
        pus12Service = new Pus12Service(this);
        pus14Service = new Pus14Service(this);
        pus15Service = new Pus15Service(this);
        pus17Service = new Pus17Service(this);
        pus19Service = new Pus19Service(this);
        pus20Service = new Pus20Service(this);
        pus21Service = new Pus21Service(this);
        pus22Service = new Pus22Service(this);
        pus128Service = new Pus128Service(this);
        pus130Service = new Pus130Service(this);
    }

    @Override
    protected void doStart() {
        executor = new ScheduledThreadPoolExecutor(1);
        // executor.scheduleAtFixedRate(() -> sendCfdp(), 0, 1000, TimeUnit.MILLISECONDS);
        executor.scheduleAtFixedRate(() -> executePendingCommands(), 0, 200, TimeUnit.MILLISECONDS);

        pus3Service.start();
        pus5Service.start();
        pus9Service.start();
        pus11Service.start();
        pus12Service.start();
        pus22Service.start();
    }

    void transmitRealtimeTM(PusTmPacket packet) {
        packet.fillChecksum();
        // ST[15] storage is independent of ST[14] real-time forwarding: a packet can be stored
        // on-board even if it's not forwarded live, so the store hook runs unconditionally.
        if (pus130Service.allowStore(packet)) {
            pus15Service.submitToStores(packet);
        }
        if (!pus130Service.allowForward(packet) || !pus14Service.shouldForward(packet)) {
            return; // blocked by ST[14] forwarding control configuration
        }
        sendPacket(packet);
    }

    /**
     * Re-transmits a packet previously captured by ST[15] packet-store retrieval (open retrieval /
     * BTR). Bypasses {@link #transmitRealtimeTM} entirely -- the bytes are already checksummed and
     * ST[14]'s forwarding gate must not re-block a dump that ground explicitly requested.
     */
    void sendStoredPacket(byte[] rawPacket) {
        sendStoredPacket(rawPacket, 0);
    }

    void sendStoredPacket(byte[] rawPacket, int virtualChannel) {
        if (tmLink != null) {
            tmLink.sendPacket(rawPacket);
        }
        if (tmFrameLink != null) {
            tmFrameLink.queuePacket(virtualChannel, rawPacket);
        }
    }

    private void sendPacket(SimulatorCcsdsPacket packet) {
        sendStoredPacket(packet.getBytes());
    }

    @Override
    protected void doStop() {
        executor.shutdownNow();
    }

    @Override
    public void transmitCfdp(CfdpPacket packet) {
        // TODO Auto-generated method stub

    }

    @Override
    public void processTc(SimulatorCcsdsPacket tc) {
        if (tc instanceof PusTcPacket pustc) {
            enqueueTc(pustc);
        } else {
            if (tc.getAPID() == CfdpCcsdsPacket.APID) {
                try {
                    byte b0 = tc.getUserDataBuffer().get();
                    if ((b0 & 0x08) == 0) { // towards receiver
                        cfdpReceiver.processCfdp(tc.getUserDataBuffer());
                    } else {// towards sender
                        if (cfdpSender != null) {
                            cfdpSender.processCfdp(tc.getUserDataBuffer());
                        } else {
                            log.warn("Received CFDP packet for sender but have no sender");
                        }
                    }
                } catch (Exception e) {
                    log.error("Error processing CFDP packet", e);
                }
            }
        }
    }

    boolean enqueueTc(PusTcPacket tc) {
        if (!tc.isValid()) {
            log.warn("Discarding PUS TC with an invalid header, length or checksum");
            return false;
        }
        if (!pendingCommands.offer(tc)) {
            log.warn("Discarding PUS TC because the simulator command queue is full");
            return false;
        }
        return true;
    }

    private void switchBatteryOn(PusTcPacket commandPacket) {
        int batNum = commandPacket.getUserDataBuffer().get(0);
        if (batNum < 1 || batNum > 3) {
            log.info("CMD: BATERRY ON {}, sending NACK start", batNum);
            transmitRealtimeTM(nack(commandPacket, 4, START_FAILURE_INVALID_VOLTAGE_NUM));
            return;
        }
        if (batNum != 2) {
            log.info("CMD: BATERRY ON {} ACK start", batNum);
            transmitRealtimeTM(ack(commandPacket, 3));
        } else {
            log.info("CMD: BATERRY ON {}, skip ACK start", batNum);
        }

        executor.schedule(() -> {
            if (batNum == 3) {
                int returnCode = random.nextInt(5);
                log.info("CMD: BATERRY ON {}, sending failure completion with code {}", batNum, returnCode);
                transmitRealtimeTM(nack(commandPacket, 8, returnCode));
            } else {
                powerDataHandler.setBatteryOn(batNum);
                transmitRealtimeTM(ack(commandPacket, 7));
            }
        }, 1500, TimeUnit.MILLISECONDS);
    }

    private void switchBatteryOff(PusTcPacket commandPacket) {
        transmitRealtimeTM(ack(commandPacket, 3));
        int batNum = commandPacket.getUserDataBuffer().get(0);
        log.info("CMD: BATERRY OFF {}", batNum);
        executor.schedule(() -> {
            powerDataHandler.setBatteryOff(batNum);
            transmitRealtimeTM(ack(commandPacket, 7));
        }, 500, TimeUnit.MILLISECONDS);
    }

    private void executePendingCommands() {
        PusTcPacket commandPacket;
        while ((commandPacket = pendingCommands.poll()) != null) {
            try {
                transmitRealtimeTM(ack(commandPacket, PUS_SUBTYPE_ACK_ACCEPTANCE));
                log.info("Received PUS TC : {} (now: {})", commandPacket, timeEncoding.now());
                switch (commandPacket.getType()) {
                case 2 -> pus2Service.executeTc(commandPacket);
                case 3 -> pus3Service.executeTc(commandPacket);
                case 5 -> pus5Service.executeTc(commandPacket);
                case 9 -> pus9Service.executeTc(commandPacket);
                case 11 -> pus11Service.executeTc(commandPacket);
                case 12 -> pus12Service.executeTc(commandPacket);
                case 14 -> pus14Service.executeTc(commandPacket);
                case 15 -> pus15Service.executeTc(commandPacket);
                case 17 -> pus17Service.executeTc(commandPacket);
                case 19 -> pus19Service.executeTc(commandPacket);
                case 20 -> pus20Service.executeTc(commandPacket);
                case 21 -> pus21Service.executeTc(commandPacket);
                case 22 -> pus22Service.executeTc(commandPacket);
                case 128 -> pus128Service.executeTc(commandPacket);
                case 130 -> pus130Service.executeTc(commandPacket);
                case 131 -> {
                    if (commandPacket.getSubtype() == 4) {
                        transmitRealtimeTM(ack(commandPacket, PUS_SUBTYPE_ACK_START));
                        transmitRealtimeTM(ack(commandPacket, PUS_SUBTYPE_ACK_COMPLETION));
                    } else {
                        transmitRealtimeTM(nack(commandPacket, PUS_SUBTYPE_NACK_START,
                                AbstractPusService.START_ERR_INVALID_PUS_SUBTYPE));
                    }
                }
                case 25 -> {
                    switch (commandPacket.getSubtype()) {
                    case 1 -> switchBatteryOn(commandPacket);
                    case 2 -> switchBatteryOff(commandPacket);
                    default -> log.error("Invalid command  subtype {}", commandPacket.getSubtype());
                    }
                }
                default -> log.warn("Unknown command type {}", commandPacket.getType());
                }
            } catch (Exception e) {
                log.warn("Error executing command", e);
            }
        }
    }

    PusTmPacket newPacket(int type, int subtype, int userDataLength) {
        return newPacketForApid(apid, type, subtype, userDataLength);
    }

    PusTmPacket newPacketForApid(int packetApid, int type, int subtype, int userDataLength) {
        var packet = new PusTmPacket(packetApid, userDataLength, type, subtype, timeEncoding,
                packetConfig.tmSpareBytes(), packetConfig.tmCrc());
        if (type == 11 || type == 15 || type == 130) {
            packet.setPage(1, 1);
        }
        return packet;
    }

    public void configureMdbTelemetry(PusMdbTelemetry telemetry, int housekeepingPeriodMillis, int eventPeriodMillis) {
        if (state() != State.NEW) {
            throw new IllegalStateException("Configure PUS telemetry before starting the simulator");
        }
        if (housekeepingPeriodMillis < 1 || eventPeriodMillis < 1) {
            throw new IllegalArgumentException("PUS telemetry periods must be positive");
        }
        int dataOffset = 13 + timeEncoding.getEncodedLength() + packetConfig.tmSpareBytes();
        if (telemetry.sourceDataOffset() != dataOffset) {
            throw new IllegalArgumentException("The PUS MDB puts source data at byte " + telemetry.sourceDataOffset()
                    + ", but the simulator packet profile uses byte " + dataOffset);
        }
        pus3Service.configureMdbReports(telemetry.housekeeping(), housekeepingPeriodMillis);
        pus5Service.configureMdbEvents(telemetry.events(), eventPeriodMillis);
    }

    PusTcPacket embeddedTc(byte[] packet) {
        return new PusTcPacket(packet, packetConfig.tcSpareBytes(), packetConfig.embeddedTcCrc());
    }

    protected PusTmPacket ack(PusTcPacket commandPacket, int subtype) {
        PusTmPacket ackPacket = newPacket(PUS_TYPE_ACK, subtype, 4);

        ByteBuffer bb = ackPacket.getUserDataBuffer();
        bb.put(commandPacket.getBytes(), 0, 4);
        return ackPacket;
    }

    public PusTmPacket nack(PusTcPacket commandPacket, int subtype, int code) {
        return nack(commandPacket, subtype, code, new byte[0]);
    }

    /**
     * Failure verification report with failure data (the data of the failure notice) after the one-byte failure code
     */
    public PusTmPacket nack(PusTcPacket commandPacket, int subtype, int code, byte[] failureData) {
        PusTmPacket ackPacket = newPacket(PUS_TYPE_ACK, subtype, 5 + failureData.length);

        ByteBuffer bb = ackPacket.getUserDataBuffer();
        bb.put(commandPacket.getBytes(), 0, 4);
        bb.put((byte) code);
        bb.put(failureData);
        return ackPacket;
    }

    @Override
    protected void setTmLink(TcpTmTcLink tmLink) {
        this.tmLink = tmLink;
    }

    @Override
    public void setTmFrameLink(UdpTmFrameLink tmFrameLink) {
        this.tmFrameLink = tmFrameLink;
    }

    @Override
    protected void setTm2Link(TcpTmTcLink tm2Link) {
        // ignore only send packets on tmlink
    }

    @Override
    protected void setLosLink(TcpTmTcLink losLink) {
        // ignore only send packets on tmlink
    }

    @Override
    public int maxTmDataSize() {
        return 1500;
    }
}
