package org.yamcs.simulator.pus;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import org.yamcs.utils.BitBuffer;

/**
 * ST[15] On-Board Storage and Retrieval simulator service. See pus_analysis/pus15.md and
 * pus_simulator_architecture.md for the full design rationale.
 *
 * <p>
 * Implements packet store lifecycle and retrieval together with the Packet Selection subservice
 * (TC[15,3-5]/TM[15,6] and TC[15,29-39]/TM[15,36/38/40]). Application-process identifiers in
 * packet-selection application and source data are packed 11-bit values.
 *
 * <p>
 * <b>Packet store identifiers:</b> every store ID in the TCs and reports has the type and size of
 * {@link PusPacketStoreIds} (one-byte numbers by default, text or an N-bit number when configured) and is read and
 * written at bit level, so a store ID that is not a whole number of bytes shifts the fields after it. Stores live in
 * memory only, keyed by that ID; there is no persisted store content. No store exists at start: TC[15,20] creates
 * them, and with a configured list of stores only those can be created.
 * <p>
 * <b>Storage filtering default:</b> an empty application-process storage-control configuration
 * blocks all reports, as required by ECSS-E-ST-70-41C. A storage-enabled packet store therefore
 * remains empty until configured with TC[15,3].
 *
 * <p>
 * <b>Threading:</b> all background retrieval work runs on {@link PusSimulator#executor}, the same
 * single-thread scheduled executor used by every other periodic service (Pus3Service HK
 * generation, Pus12Service monitoring, etc.) -- there is no concurrent access to
 * {@link PacketStore} state, so no additional synchronization is needed.
 */
public class Pus15Service extends AbstractPusService {

    // completion errors (see AbstractPusService for the shared ones)
    static final int COMPL_ERR_STORE_NOT_FOUND = 5;
    static final int COMPL_ERR_STORE_ALREADY_EXISTS = 6;
    static final int COMPL_ERR_STORE_ACTIVE = 7;
    static final int COMPL_ERR_MAX_STORES_EXCEEDED = 8;
    static final int COMPL_ERR_BTR_ALREADY_ACTIVE = 9;
    static final int COMPL_ERR_NOT_SUSPENDED = 10;
    static final int COMPL_ERR_ACTIVE_RETRIEVAL = 11;
    static final int COMPL_ERR_REPORT_TOO_LARGE = 12;
    static final int COMPL_ERR_APID_NOT_IN_CONFIG = 13;
    static final int COMPL_ERR_SERVICE_NOT_IN_CONFIG = 14;
    static final int COMPL_ERR_IDENTIFIER_NOT_IN_CONFIG = 15;
    static final int COMPL_ERR_WILDCARD_CONFLICT = 16;

    static final int COMPL_ERR_INVALID_DATA = 17;
    static final int STORE_TYPE_CIRCULAR = 0;
    static final int STORE_TYPE_BOUNDED = 1;

    static final int MAX_STORES = 64;
    static final long OPEN_RETRIEVAL_POLL_MS = 500;
    static final long BTR_STEP_DELAY_MS = 100;

    private final PusTimeEncoding storageTime;
    private final long sizeUnitBytes;
    private final PusPacketStoreIds storeIds;
    private ScheduledFuture<?> retrievalTask;
    private int retrievalTicks;

    // keyed by the store ID as an unsigned integer, see PusPacketStoreIds
    private final Map<Long, PacketStore> stores = new LinkedHashMap<>();

    Pus15Service(PusSimulator pusSimulator) {
        super(pusSimulator, 15);
        storageTime = pusSimulator.storageTimeEncoding;
        sizeUnitBytes = pusSimulator.packetConfig.packetStoreSizeUnitBytes();
        storeIds = pusSimulator.packetStoreIds;
    }

    @Override
    public void executeTc(PusTcPacket tc) {
        try {
            dispatch(tc);
        } catch (IllegalArgumentException | IndexOutOfBoundsException | java.nio.BufferUnderflowException e) {
            log.warn("ST15: invalid TC[15,{}] data: {}", tc.getSubtype(), e.toString());
            nack_completion(tc, COMPL_ERR_INVALID_DATA);
        }
    }

    private void dispatch(PusTcPacket tc) {
        switch (tc.getSubtype()) {
        // TC[15,1] enable storage function of packet stores
        case 1 -> setStorageEnabled(tc, true);
        // TC[15,2] disable storage function of packet stores
        case 2 -> setStorageEnabled(tc, false);
        // TC[15,3-5] application-process storage-control configuration
        case 3 -> addApplicationReportTypes(tc);
        case 4 -> deleteApplicationReportTypes(tc);
        case 5 -> reportApplicationConfig(tc);
        // TC[15,9] start by-time-range retrieval
        case 9 -> startBtr(tc);
        // TC[15,11] delete content of packet stores up to specified time
        case 11 -> deleteContent(tc);
        // TC[15,12] summary-report content of packet stores -> TM[15,13]
        case 12 -> reportSummary(tc);
        // TC[15,14] change open retrieval start time tag
        case 14 -> changeOpenRetrievalStartTime(tc);
        // TC[15,15] resume open retrieval
        case 15 -> resumeOpenRetrieval(tc);
        // TC[15,16] suspend open retrieval
        case 16 -> suspendOpenRetrieval(tc);
        // TC[15,17] abort by-time-range retrieval
        case 17 -> abortBtr(tc);
        // TC[15,18] report status of each packet store -> TM[15,19]
        case 18 -> reportStatus(tc);
        // TC[15,20] create packet stores
        case 20 -> createStores(tc);
        // TC[15,21] delete packet stores
        case 21 -> deleteStores(tc);
        // TC[15,22] report configuration of each packet store -> TM[15,23]
        case 22 -> reportConfig(tc);
        case 24 -> copyPackets(tc);
        case 26 -> changeStoreType(tc, STORE_TYPE_CIRCULAR);
        case 27 -> changeStoreType(tc, STORE_TYPE_BOUNDED);
        // TC[15,25] resize packet stores
        case 25 -> resizeStores(tc);
        // TC[15,28] change virtual channel used by a packet store
        case 28 -> changeVc(tc);
        // TC[15,29-40] HK, diagnostic and event packet-selection configurations
        case 29 -> addIdentifierConfig(tc, ConfigKind.HK);
        case 30 -> deleteIdentifierConfig(tc, ConfigKind.HK);
        case 31 -> addIdentifierConfig(tc, ConfigKind.DIAGNOSTIC);
        case 32 -> deleteIdentifierConfig(tc, ConfigKind.DIAGNOSTIC);
        case 33 -> deleteIdentifierConfig(tc, ConfigKind.EVENT);
        case 34 -> addIdentifierConfig(tc, ConfigKind.EVENT);
        case 35 -> reportIdentifierConfig(tc, ConfigKind.HK, 36);
        case 37 -> reportIdentifierConfig(tc, ConfigKind.DIAGNOSTIC, 38);
        case 39 -> reportIdentifierConfig(tc, ConfigKind.EVENT, 40);
        default -> {
            log.warn("Unknown ST[15] subtype {}, sending NACK start", tc.getSubtype());
            nack_start(tc, START_ERR_INVALID_PUS_SUBTYPE);
        }
        }
    }

    /**
     * Called by {@link PusSimulator#transmitRealtimeTM} for every outgoing TM packet.
     */
    public void submitToStores(PusTmPacket pkt) {
        if (stores.isEmpty()) {
            return;
        }
        byte[] raw = pkt.getBytes();
        long ts = storageTime.now().millis();
        for (PacketStore s : stores.values()) {
            if (s.storageEnabled && shouldStore(s, pkt)) {
                s.append(raw, ts);
            }
        }
    }

    private boolean shouldStore(PacketStore store, PusTmPacket pkt) {
        AppProcessSelection app = store.appProcessConfig.get(pkt.getAPID());
        if (app == null) {
            return false;
        }
        if (!app.services.isEmpty()) {
            Set<Integer> subtypes = app.services.get(pkt.getType());
            if (subtypes == null || (!subtypes.isEmpty() && !subtypes.contains(pkt.getSubtype()))) {
                return false;
            }
        }

        if (pkt.getType() == PusSimulator.PUS_TYPE_HK && pkt.getSubtype() == 25) {
            return identifierAllowed(store.hkConfig, pkt.getAPID(), Pus3Service.reportStructureId(pkt));
        }
        if (pkt.getType() == PusSimulator.PUS_TYPE_HK && pkt.getSubtype() == 26) {
            return identifierAllowed(store.diagnosticConfig, pkt.getAPID(), Pus3Service.reportStructureId(pkt));
        }
        if (pkt.getType() == PusSimulator.PUS_TYPE_EVENT
                && pkt.getSubtype() >= 1 && pkt.getSubtype() <= 4) {
            Set<Integer> blocked = store.eventBlockingConfig.get(pkt.getAPID());
            if (blocked == null) {
                return true;
            }
            if (blocked.isEmpty()) {
                return false;
            }
            int eventId = pkt.getUserDataBuffer().get(0) & 0xFF;
            return !blocked.contains(eventId);
        }
        return true;
    }

    private static boolean identifierAllowed(Map<Integer, PusStructureSelection> config, int apid, int identifier) {
        PusStructureSelection selection = config.get(apid);
        return selection != null && selection.accepts(identifier);
    }

    // ---- TC[15,3-5] / TM[15,6]: application-process packet selection ----

    private void addApplicationReportTypes(PusTcPacket tc) {
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        PacketStore store = resolveStore(tc, storeIds.read(bits));
        if (store == null) {
            return;
        }
        int n1 = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
        for (int i = 0; i < n1; i++) {
            int apid = PusPackedFields.readUnsigned(bits, PusPackedFields.APID_BITS);
            int n2 = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
            AppProcessSelection selection = store.appProcessConfig.get(apid);
            if (n2 == 0) {
                store.appProcessConfig.put(apid, new AppProcessSelection());
                continue;
            }
            if (selection != null && selection.services.isEmpty()) {
                log.warn("ST15: APID {} already allows all service types in store {}", apid, describe(store));
                nack_completion(tc, COMPL_ERR_WILDCARD_CONFLICT);
                return;
            }
            if (selection == null) {
                selection = new AppProcessSelection();
                store.appProcessConfig.put(apid, selection);
            }
            for (int j = 0; j < n2; j++) {
                int service = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
                int n3 = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
                Set<Integer> subtypes = selection.services.get(service);
                if (n3 == 0) {
                    selection.services.put(service, new LinkedHashSet<>());
                    continue;
                }
                if (subtypes != null && subtypes.isEmpty()) {
                    log.warn("ST15: APID {} service {} already allows all subtypes in store {}",
                            apid, service, describe(store));
                    nack_completion(tc, COMPL_ERR_WILDCARD_CONFLICT);
                    return;
                }
                if (subtypes == null) {
                    subtypes = new LinkedHashSet<>();
                    selection.services.put(service, subtypes);
                }
                for (int k = 0; k < n3; k++) {
                    subtypes.add(PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS));
                }
            }
        }
        ack_completion(tc);
    }

    private void deleteApplicationReportTypes(PusTcPacket tc) {
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        PacketStore store = resolveStore(tc, storeIds.read(bits));
        if (store == null) {
            return;
        }
        int n1 = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
        if (n1 == 0) {
            store.appProcessConfig.clear();
            ack_completion(tc);
            return;
        }
        for (int i = 0; i < n1; i++) {
            int apid = PusPackedFields.readUnsigned(bits, PusPackedFields.APID_BITS);
            int n2 = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
            AppProcessSelection selection = store.appProcessConfig.get(apid);
            if (selection == null) {
                log.warn("ST15: APID {} not in application configuration for store {}", apid, describe(store));
                nack_completion(tc, COMPL_ERR_APID_NOT_IN_CONFIG);
                return;
            }
            if (n2 == 0) {
                store.appProcessConfig.remove(apid);
                continue;
            }
            if (selection.services.isEmpty()) {
                nack_completion(tc, COMPL_ERR_SERVICE_NOT_IN_CONFIG);
                return;
            }
            for (int j = 0; j < n2; j++) {
                int service = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
                int n3 = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
                Set<Integer> subtypes = selection.services.get(service);
                if (subtypes == null) {
                    log.warn("ST15: service {} not configured for APID {} in store {}",
                            service, apid, describe(store));
                    nack_completion(tc, COMPL_ERR_SERVICE_NOT_IN_CONFIG);
                    return;
                }
                if (n3 == 0) {
                    selection.services.remove(service);
                    continue;
                }
                if (subtypes.isEmpty()) {
                    nack_completion(tc, COMPL_ERR_IDENTIFIER_NOT_IN_CONFIG);
                    return;
                }
                for (int k = 0; k < n3; k++) {
                    int subtype = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
                    if (!subtypes.remove(subtype)) {
                        log.warn("ST15: subtype {} not configured for APID {} service {} in store {}",
                                subtype, apid, service, describe(store));
                        nack_completion(tc, COMPL_ERR_IDENTIFIER_NOT_IN_CONFIG);
                        return;
                    }
                }
                if (subtypes.isEmpty()) {
                    selection.services.remove(service);
                }
            }
            if (selection.services.isEmpty()) {
                store.appProcessConfig.remove(apid);
            }
        }
        ack_completion(tc);
    }

    private void reportApplicationConfig(PusTcPacket tc) {
        ack_start(tc);
        PacketStore store = resolveStore(tc, storeIds.read(PusPackedFields.readBuffer(payload(tc))));
        if (store == null) {
            return;
        }
        int maxRowBits = pusSimulator.maxTmDataSize() * 8 - packedReportHeaderBits();
        List<ReportRow> rows = new ArrayList<>();
        for (var app : store.appProcessConfig.entrySet()) {
            int apid = app.getKey();
            List<ServiceTypes> services = new ArrayList<>();
            int bits = 19;
            for (var service : app.getValue().services.entrySet()) {
                List<Integer> subtypes = List.copyOf(service.getValue());
                int perService = Math.min(255, (maxRowBits - 35) / 8);
                if (perService < 1) {
                    reportTooLarge(tc, 6, 43);
                    return;
                }
                int from = 0;
                do {
                    int end = Math.min(from + perService, subtypes.size());
                    int serviceBits = 16 + (end - from) * 8;
                    if (services.size() == 255 || bits + serviceBits > maxRowBits || from != 0) {
                        addApplicationRow(rows, apid, services, bits);
                        services = new ArrayList<>();
                        bits = 19;
                    }
                    services.add(new ServiceTypes(service.getKey(), subtypes.subList(from, end)));
                    bits += serviceBits;
                    from = end;
                } while (from < subtypes.size());
            }
            addApplicationRow(rows, apid, services, bits);
        }
        sendPackedReport(tc, 6, store.storeId, rows);
    }

    private record ServiceTypes(int service, List<Integer> subtypes) {
    }

    private static void addApplicationRow(List<ReportRow> rows, int apid, List<ServiceTypes> services, int bits) {
        rows.add(new ReportRow(apid, bits, out -> {
            out.putBits(apid, 11);
            out.putBits(services.size(), 8);
            for (var service : services) {
                out.putBits(service.service(), 8);
                out.putBits(service.subtypes().size(), 8);
                for (int subtype : service.subtypes()) {
                    out.putBits(subtype, 8);
                }
            }
        }));
    }

    private record ReportRow(int apid, int bits, Consumer<BitBuffer> encode) {
    }

    /** Store ID and N1 count that start every page of TM[15,6/36/38/40]. */
    private int packedReportHeaderBits() {
        return storeIds.bits() + PusPackedFields.OCTET_BITS;
    }

    private void sendPackedReport(PusTcPacket tc, int subtype, long storeId, List<ReportRow> rows) {
        List<PusTmPacket> pages = new ArrayList<>();
        int maxBits = pusSimulator.maxTmDataSize() * 8;
        int start = 0;
        do {
            int size = packedReportHeaderBits();
            int end = start;
            int previousApid = -1;
            while (end < rows.size() && end - start < 255 && size + rows.get(end).bits() <= maxBits
                    && rows.get(end).apid() != previousApid) {
                previousApid = rows.get(end).apid();
                size += rows.get(end++).bits();
            }
            if (end == start && end < rows.size()) {
                reportTooLarge(tc, subtype, size + rows.get(end).bits());
                return;
            }
            PusTmPacket packet = newPacket(subtype, PusPackedFields.bytesForBits(size));
            BitBuffer out = PusPackedFields.bitBuffer(packet.getUserDataBuffer());
            storeIds.write(out, storeId);
            out.putBits(end - start, 8);
            for (var row : rows.subList(start, end)) {
                row.encode().accept(out);
            }
            pages.add(packet);
            start = end;
        } while (start < rows.size());
        sendPages(pages);
        ack_completion(tc);
    }

    private void sendPages(List<PusTmPacket> pages) {
        for (int i = 0; i < pages.size(); i++) {
            PusTmPacket packet = pages.get(i);
            packet.setPage(i + 1, pages.size());
            pusSimulator.transmitRealtimeTM(packet);
        }
    }

    // ---- TC[15,29-40]: HK, diagnostic and event identifier configurations ----

    private void addIdentifierConfig(PusTcPacket tc, ConfigKind kind) {
        if (kind != ConfigKind.EVENT) {
            updateStructureConfig(tc, kind, true);
            return;
        }
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        PacketStore store = resolveStore(tc, storeIds.read(bits));
        if (store == null) {
            return;
        }
        Map<Integer, Set<Integer>> config = identifierConfig(store, kind);
        int n1 = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
        for (int i = 0; i < n1; i++) {
            int apid = PusPackedFields.readUnsigned(bits, PusPackedFields.APID_BITS);
            int n2 = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
            if (n2 == 0) {
                config.put(apid, new LinkedHashSet<>());
                continue;
            }
            Set<Integer> identifiers = config.get(apid);
            if (identifiers != null && identifiers.isEmpty()) {
                log.warn("ST15: {} configuration for APID {} already has wildcard semantics in store {}",
                        kind, apid, describe(store));
                nack_completion(tc, COMPL_ERR_WILDCARD_CONFLICT);
                return;
            }
            if (identifiers == null) {
                identifiers = new LinkedHashSet<>();
                config.put(apid, identifiers);
            }
            for (int j = 0; j < n2; j++) {
                identifiers.add(PusPackedFields.readUnsigned(bits, identifierBits(kind)));
            }
        }
        ack_completion(tc);
    }

    private void deleteIdentifierConfig(PusTcPacket tc, ConfigKind kind) {
        if (kind != ConfigKind.EVENT) {
            updateStructureConfig(tc, kind, false);
            return;
        }
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        PacketStore store = resolveStore(tc, storeIds.read(bits));
        if (store == null) {
            return;
        }
        Map<Integer, Set<Integer>> config = identifierConfig(store, kind);
        int n1 = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
        if (n1 == 0) {
            config.clear();
            ack_completion(tc);
            return;
        }
        for (int i = 0; i < n1; i++) {
            int apid = PusPackedFields.readUnsigned(bits, PusPackedFields.APID_BITS);
            int n2 = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
            Set<Integer> identifiers = config.get(apid);
            if (identifiers == null) {
                log.warn("ST15: APID {} not in {} configuration for store {}", apid, kind, describe(store));
                nack_completion(tc, COMPL_ERR_APID_NOT_IN_CONFIG);
                return;
            }
            if (n2 == 0) {
                config.remove(apid);
                continue;
            }
            if (identifiers.isEmpty()) {
                nack_completion(tc, COMPL_ERR_IDENTIFIER_NOT_IN_CONFIG);
                return;
            }
            for (int j = 0; j < n2; j++) {
                int identifier = PusPackedFields.readUnsigned(bits, identifierBits(kind));
                if (!identifiers.remove(identifier)) {
                    log.warn("ST15: identifier {} not in {} configuration for APID {} store {}",
                            identifier, kind, apid, describe(store));
                    nack_completion(tc, COMPL_ERR_IDENTIFIER_NOT_IN_CONFIG);
                    return;
                }
            }
            if (identifiers.isEmpty()) {
                config.remove(apid);
            }
        }
        ack_completion(tc);
    }

    private void reportIdentifierConfig(PusTcPacket tc, ConfigKind kind, int tmSubtype) {
        if (kind != ConfigKind.EVENT) {
            reportStructureConfig(tc, kind, tmSubtype);
            return;
        }
        ack_start(tc);
        PacketStore store = resolveStore(tc, storeIds.read(PusPackedFields.readBuffer(payload(tc))));
        if (store == null) {
            return;
        }
        Map<Integer, Set<Integer>> config = identifierConfig(store, kind);
        int idBits = identifierBits(kind);
        List<ReportRow> rows = new ArrayList<>();
        for (var entry : config.entrySet()) {
            int apid = entry.getKey();
            List<Integer> identifiers = List.copyOf(entry.getValue());
            for (int from = 0; from == 0 || from < identifiers.size(); from += 255) {
                List<Integer> chunk = identifiers.subList(from, Math.min(from + 255, identifiers.size()));
                rows.add(new ReportRow(apid, 19 + chunk.size() * idBits, out -> {
                    out.putBits(apid, 11);
                    out.putBits(chunk.size(), 8);
                    for (int identifier : chunk) {
                        out.putBits(identifier, idBits);
                    }
                }));
            }
        }
        sendPackedReport(tc, tmSubtype, store.storeId, rows);
    }

    private void reportTooLarge(PusTcPacket tc, int tmSubtype, long bitSize) {
        log.warn("ST15: TM[15,{}] cannot be represented atomically ({} bits)", tmSubtype, bitSize);
        nack_completion(tc, COMPL_ERR_REPORT_TOO_LARGE);
    }

    /**
     * The store a TC names, or {@code null} after a NACK completion with {@link #COMPL_ERR_STORE_NOT_FOUND}: the
     * rejection of every TC[15,x] naming a store that does not exist.
     */
    private PacketStore resolveStore(PusTcPacket tc, long storeId) {
        PacketStore store = stores.get(storeId);
        if (store == null) {
            log.warn("ST15: store {} not found", storeIds.describe(storeId));
            nack_completion(tc, COMPL_ERR_STORE_NOT_FOUND);
        }
        return store;
    }

    private String describe(PacketStore store) {
        return storeIds.describe(store.storeId);
    }

    /**
     * Reads a storage time. It follows a store ID or a packed field, so it need not start on a byte boundary.
     */
    private long readStorageTime(BitBuffer bits) {
        byte[] encoded = new byte[storageTime.getEncodedLength()];
        for (int i = 0; i < encoded.length; i++) {
            encoded[i] = (byte) bits.getBits(PusPackedFields.OCTET_BITS);
        }
        return storageTime.read(ByteBuffer.wrap(encoded)).millis();
    }

    private void writeStorageTime(BitBuffer bits, long millis) {
        ByteBuffer encoded = ByteBuffer.allocate(storageTime.getEncodedLength());
        storageTime.encode(new PusTime(millis), encoded);
        PusPackedFields.putBytes(bits, encoded.array());
    }

    private int storageTimeBits() {
        return storageTime.getEncodedLength() * PusPackedFields.OCTET_BITS;
    }

    private static Map<Integer, Set<Integer>> identifierConfig(PacketStore store, ConfigKind kind) {
        return switch (kind) {
        case HK, DIAGNOSTIC -> throw new IllegalArgumentException("Use structure configuration");
        case EVENT -> store.eventBlockingConfig;
        };
    }

    private static int identifierBits(ConfigKind kind) {
        return switch (kind) {
        case HK, DIAGNOSTIC -> PusPackedFields.STRUCTURE_ID_BITS;
        case EVENT -> PusPackedFields.EVENT_DEFINITION_ID_BITS;
        };
    }

    // ---- TC[15,1/2]: enable/disable storage ----

    private void setStorageEnabled(PusTcPacket tc, boolean enabled) {
        ack_start(tc);
        List<PacketStore> targets = resolveTargets(tc, PusPackedFields.readBuffer(payload(tc)), false);
        if (targets == null) {
            return;
        }
        for (PacketStore s : targets) {
            s.storageEnabled = enabled;
        }
        log.info("ST15: {} storage on {} store(s)", enabled ? "enabled" : "disabled", targets.size());
        ack_completion(tc);
    }

    // ---- TC[15,9]/[15,17]: by-time-range retrieval ----

    private void startBtr(PusTcPacket tc) {
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        int n = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
        List<PacketStore> targets = new ArrayList<>(n);
        List<long[]> windows = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            long id = storeIds.read(bits);
            int priority = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
            long start = readStorageTime(bits);
            long end = readStorageTime(bits);
            if (start > end) {
                nack_completion(tc, COMPL_ERR_INVALID_DATA);
                return;
            }
            PacketStore s = resolveStore(tc, id);
            if (s == null) {
                return;
            }
            if (s.btrEnabled) {
                log.warn("ST15: store {} already has an active BTR", describe(s));
                nack_completion(tc, COMPL_ERR_BTR_ALREADY_ACTIVE);
                return;
            }
            targets.add(s);
            windows.add(new long[] { start, end, priority });
        }
        for (int i = 0; i < targets.size(); i++) {
            PacketStore s = targets.get(i);
            long[] w = windows.get(i);
            s.btrEnabled = true;
            List<StoredPacket> toSend = new ArrayList<>();
            for (StoredPacket p : s.packets) {
                if (p.timestamp >= w[0] && p.timestamp <= w[1]) {
                    toSend.add(p);
                }
            }
            log.info("ST15: starting BTR on store {}, {} packet(s) in window [{},{}]",
                    describe(s), toSend.size(), w[0], w[1]);
            s.btrPriority = (int) w[2];
            s.btrPackets.clear();
            s.btrPackets.addAll(toSend);
            ensureRetrievalTask();
        }
        ack_completion(tc);
    }

    /** One executor owns all state; higher numeric priorities are sent first each tick. */
    private void ensureRetrievalTask() {
        if (retrievalTask == null) {
            retrievalTask = pusSimulator.executor.scheduleAtFixedRate(this::retrievalTick,
                    BTR_STEP_DELAY_MS, BTR_STEP_DELAY_MS, TimeUnit.MILLISECONDS);
        }
    }

    private void retrievalTick() {
        boolean openTick = ++retrievalTicks % (OPEN_RETRIEVAL_POLL_MS / BTR_STEP_DELAY_MS) == 0;
        List<Retrieval> ready = new ArrayList<>();
        for (PacketStore store : stores.values()) {
            if (store.btrEnabled) {
                StoredPacket packet = store.btrPackets.pollFirst();
                if (packet != null) {
                    ready.add(new Retrieval(store, packet, store.btrPriority, false));
                } else {
                    store.btrEnabled = false;
                }
            }
            if (openTick && store.openRetrievalInProgress) {
                StoredPacket packet = nextOpenPacket(store);
                if (packet != null) {
                    ready.add(new Retrieval(store, packet, store.openPriority, true));
                }
            }
        }
        ready.sort(Comparator.comparingInt(Retrieval::priority).reversed());
        for (Retrieval retrieval : ready) {
            pusSimulator.sendStoredPacket(retrieval.packet.raw, retrieval.store.vcId);
            if (retrieval.open) {
                retrieval.store.openRetrievalLastSentSeq = retrieval.packet.seq;
                retrieval.store.openRetrievalStartTime = retrieval.packet.timestamp;
            }
        }
        if (stores.values().stream().noneMatch(s -> s.openRetrievalInProgress || s.btrEnabled)) {
            retrievalTask.cancel(false);
            retrievalTask = null;
        }
    }

    private record Retrieval(PacketStore store, StoredPacket packet, int priority, boolean open) {
    }

    private static StoredPacket nextOpenPacket(PacketStore store) {
        for (StoredPacket packet : store.packets) {
            if (packet.seq > store.openRetrievalLastSentSeq && packet.timestamp >= store.openRetrievalMinimumTime) {
                return packet;
            }
        }
        return null;
    }

    /**
     * Managed retrieval for the ST[130] packet-store dump slots, by store ID. The store a slot ID names is given by
     * {@link PusPacketStoreIds#storeForDumpSlot}.
     */
    boolean hasStore(long storeId) {
        return stores.containsKey(storeId);
    }

    boolean beginManagedRetrieval(long storeId, Object owner) {
        PacketStore store = stores.get(storeId);
        if (store == null || store.openRetrievalInProgress) {
            return false;
        }
        store.openRetrievalOwner = owner;
        store.openRetrievalInProgress = true;
        ensureRetrievalTask();
        return true;
    }

    boolean managedRetrievalPending(long storeId, Object owner) {
        PacketStore store = stores.get(storeId);
        return store != null && store.openRetrievalOwner == owner && nextOpenPacket(store) != null;
    }

    void endManagedRetrieval(long storeId, Object owner) {
        PacketStore store = stores.get(storeId);
        if (store != null && store.openRetrievalOwner == owner) {
            stopOpenRetrieval(store);
        }
    }

    private void abortBtr(PusTcPacket tc) {
        ack_start(tc);
        List<PacketStore> targets = resolveTargets(tc, PusPackedFields.readBuffer(payload(tc)), false);
        if (targets == null) {
            return;
        }
        for (PacketStore s : targets) {
            s.btrEnabled = false;
            s.btrPackets.clear();
        }
        ack_completion(tc);
    }

    // ---- TC[15,11]: delete content up to a time limit ----

    private void deleteContent(PusTcPacket tc) {
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        long timeLimit = readStorageTime(bits);
        List<PacketStore> targets = resolveTargets(tc, bits, false);
        if (targets == null) {
            return;
        }
        for (PacketStore s : targets) {
            if (s.openRetrievalInProgress || s.btrEnabled) {
                log.warn("ST15: store {} has active retrieval, rejecting content delete", describe(s));
                nack_completion(tc, COMPL_ERR_ACTIVE_RETRIEVAL);
                return;
            }
        }
        for (PacketStore s : targets) {
            Iterator<StoredPacket> it = s.packets.iterator();
            while (it.hasNext()) {
                StoredPacket p = it.next();
                if (p.timestamp <= timeLimit) {
                    s.usedBytes -= p.raw.length;
                    it.remove();
                }
            }
        }
        ack_completion(tc);
    }

    // ---- TC[15,12]/TM[15,13]: summary report ----

    private void reportSummary(PusTcPacket tc) {
        ack_start(tc);
        List<PacketStore> targets = resolveTargets(tc, PusPackedFields.readBuffer(payload(tc)), false);
        if (targets == null) {
            return;
        }
        sendSummaryReport(targets);
        ack_completion(tc);
    }

    private void sendSummaryReport(List<PacketStore> targets) {
        // store_id, oldest, newest and open retrieval start times, two fill percentages
        int entryBits = storeIds.bits() + 3 * storageTimeBits() + 2 * PusPackedFields.OCTET_BITS;
        sendStoreReport(13, targets, entryBits, (out, s) -> {
            long oldest = s.packets.stream().mapToLong(p -> p.timestamp).min().orElse(0);
            long newest = s.packets.stream().mapToLong(p -> p.timestamp).max().orElse(0);
            long bytesFromCursor = 0;
            for (StoredPacket p : s.packets) {
                if (p.seq > s.openRetrievalLastSentSeq && p.timestamp >= s.openRetrievalMinimumTime) {
                    bytesFromCursor += p.raw.length;
                }
            }
            storeIds.write(out, s.storeId);
            writeStorageTime(out, oldest);
            writeStorageTime(out, newest);
            writeStorageTime(out, s.openRetrievalStartTime);
            out.putBits(fillPct(s.usedBytes, s.sizeBytes), PusPackedFields.OCTET_BITS);
            out.putBits(fillPct(bytesFromCursor, s.sizeBytes), PusPackedFields.OCTET_BITS);
        });
    }

    /**
     * Sends N(8 bits) followed by N entries of {@code entryBits} each, packed, in as many pages as needed.
     */
    private void sendStoreReport(int subtype, List<PacketStore> stores, int entryBits,
            BiConsumer<BitBuffer, PacketStore> encode) {
        int maxEntryBits = pusSimulator.maxTmDataSize() * 8 - PusPackedFields.OCTET_BITS;
        int maxEntries = Math.max(1, Math.min(255, maxEntryBits / entryBits));
        List<PusTmPacket> pages = new ArrayList<>();
        int from = 0;
        do {
            int end = Math.min(from + maxEntries, stores.size());
            long bits = PusPackedFields.OCTET_BITS + (long) (end - from) * entryBits;
            PusTmPacket packet = newPacket(subtype, PusPackedFields.bytesForBits(bits));
            BitBuffer out = PusPackedFields.bitBuffer(packet.getUserDataBuffer());
            out.putBits(end - from, PusPackedFields.OCTET_BITS);
            for (var store : stores.subList(from, end)) {
                encode.accept(out, store);
            }
            pages.add(packet);
            from = end;
        } while (from < stores.size());
        sendPages(pages);
    }

    private static int fillPct(long usedBytes, long capacityBytes) {
        return capacityBytes <= 0 ? 0 : (int) Math.min(100, (usedBytes * 100) / capacityBytes);
    }

    // ---- TC[15,14]/[15,15]/[15,16]: open retrieval cursor / resume / suspend ----

    private void changeOpenRetrievalStartTime(PusTcPacket tc) {
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        long startTime = readStorageTime(bits);
        List<PacketStore> targets = resolveTargets(tc, bits, true);
        if (targets == null) {
            return;
        }
        for (PacketStore s : targets) {
            s.openRetrievalStartTime = startTime;
            s.openRetrievalMinimumTime = startTime;
            s.openRetrievalLastSentSeq = -1;
        }
        ack_completion(tc);
    }

    private void resumeOpenRetrieval(PusTcPacket tc) {
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        int count = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
        List<PacketStore> targets = new ArrayList<>();
        List<Integer> priorities = new ArrayList<>();
        if (count == 0) {
            targets.addAll(stores.values());
            for (PacketStore store : targets) {
                priorities.add(store.openPriority);
            }
        } else {
            for (int i = 0; i < count; i++) {
                PacketStore store = resolveStore(tc, storeIds.read(bits));
                if (store == null) {
                    return;
                }
                targets.add(store);
                priorities.add(PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS));
            }
        }
        for (int i = 0; i < targets.size(); i++) {
            PacketStore store = targets.get(i);
            store.openPriority = priorities.get(i);
            store.openRetrievalOwner = null;
            store.openRetrievalInProgress = true;
        }
        if (!targets.isEmpty()) {
            ensureRetrievalTask();
        }
        ack_completion(tc);
    }

    private void suspendOpenRetrieval(PusTcPacket tc) {
        ack_start(tc);
        List<PacketStore> targets = resolveTargets(tc, PusPackedFields.readBuffer(payload(tc)), false);
        if (targets == null) {
            return;
        }
        for (PacketStore s : targets) {
            stopOpenRetrieval(s);
        }
        ack_completion(tc);
    }

    private void stopOpenRetrieval(PacketStore s) {
        s.openRetrievalInProgress = false;
        s.openRetrievalOwner = null;
    }

    // ---- TC[15,18]/TM[15,19]: status report ----

    private void reportStatus(PusTcPacket tc) {
        ack_start(tc);
        sendStatusReport(new ArrayList<>(stores.values()));
        ack_completion(tc);
    }

    private void sendStatusReport(List<PacketStore> targets) {
        // N(1) + N x { store_id, storage_status(1), open_retrieval_status(1), btr_status(1) }
        int entryBits = storeIds.bits() + 3 * PusPackedFields.OCTET_BITS;
        sendStoreReport(19, targets, entryBits, (out, s) -> {
            storeIds.write(out, s.storeId);
            out.putBits(s.storageEnabled ? 1 : 0, PusPackedFields.OCTET_BITS);
            out.putBits(s.openRetrievalInProgress ? 1 : 0, PusPackedFields.OCTET_BITS);
            out.putBits(s.btrEnabled ? 1 : 0, PusPackedFields.OCTET_BITS);
        });
    }

    // ---- TC[15,20]: create packet stores ----

    private void createStores(PusTcPacket tc) {
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        int n = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
        List<PacketStore> pending = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            long id = storeIds.read(bits);
            long size = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS) * sizeUnitBytes;
            int type = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
            int vc = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
            // With configured stores, the ID is an enumeration of them on the ground: any other ID names no store.
            if (!storeIds.isMissionStore(id)) {
                log.warn("ST15: store {} is not one of the configured packet stores", storeIds.describe(id));
                nack_completion(tc, COMPL_ERR_STORE_NOT_FOUND);
                return;
            }
            if (stores.containsKey(id) || pending.stream().anyMatch(s -> s.storeId == id)) {
                log.warn("ST15: store {} already exists", storeIds.describe(id));
                nack_completion(tc, COMPL_ERR_STORE_ALREADY_EXISTS);
                return;
            }
            if (stores.size() + pending.size() >= MAX_STORES) {
                log.warn("ST15: max store count ({}) exceeded", MAX_STORES);
                nack_completion(tc, COMPL_ERR_MAX_STORES_EXCEEDED);
                return;
            }
            if (size == 0 || type > STORE_TYPE_BOUNDED) {
                nack_completion(tc, COMPL_ERR_INVALID_DATA);
                return;
            }
            pending.add(new PacketStore(id, size, type, vc));
        }
        for (PacketStore s : pending) {
            stores.put(s.storeId, s);
        }
        log.info("ST15: created {} packet store(s), now {} total", pending.size(), stores.size());
        ack_completion(tc);
    }

    // ---- TC[15,21]: delete packet stores ----

    private void deleteStores(PusTcPacket tc) {
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        int n = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
        List<PacketStore> targets;
        if (n == 0) {
            targets = new ArrayList<>();
            for (PacketStore s : stores.values()) {
                if (!s.isActive()) {
                    targets.add(s);
                }
            }
        } else {
            targets = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                PacketStore s = resolveStore(tc, storeIds.read(bits));
                if (s == null) {
                    return;
                }
                if (s.isActive()) {
                    log.warn("ST15: store {} is active, rejecting delete", describe(s));
                    nack_completion(tc, COMPL_ERR_STORE_ACTIVE);
                    return;
                }
                targets.add(s);
            }
        }
        for (PacketStore s : targets) {
            stopOpenRetrieval(s);
            stores.remove(s.storeId);
        }
        log.info("ST15: deleted {} packet store(s), now {} total", targets.size(), stores.size());
        ack_completion(tc);
    }

    // ---- TC[15,22]/TM[15,23]: configuration report ----

    private void reportConfig(PusTcPacket tc) {
        ack_start(tc);
        sendConfigReport(new ArrayList<>(stores.values()));
        ack_completion(tc);
    }

    private void sendConfigReport(List<PacketStore> targets) {
        // N(1) + N x { store_id, size_units(1), store_type(1), vc_id(1) }
        int entryBits = storeIds.bits() + 3 * PusPackedFields.OCTET_BITS;
        sendStoreReport(23, targets, entryBits, (out, s) -> {
            storeIds.write(out, s.storeId);
            out.putBits(s.sizeBytes / sizeUnitBytes, PusPackedFields.OCTET_BITS);
            out.putBits(s.storeType, PusPackedFields.OCTET_BITS);
            out.putBits(s.vcId, PusPackedFields.OCTET_BITS);
        });
    }

    private void copyPackets(PusTcPacket tc) {
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        int selector = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
        if (selector > 2) {
            nack_completion(tc, COMPL_ERR_INVALID_DATA);
            return;
        }
        long from = selector == 2 ? Long.MIN_VALUE : readStorageTime(bits);
        long to = selector == 1 ? Long.MAX_VALUE : readStorageTime(bits);
        PacketStore source = resolveStore(tc, storeIds.read(bits));
        if (source == null) {
            return;
        }
        PacketStore destination = resolveStore(tc, storeIds.read(bits));
        if (destination == null) {
            return;
        }
        if (source == destination || from > to) {
            nack_completion(tc, COMPL_ERR_INVALID_DATA);
            return;
        }
        // Snapshot preserves the source; copied packets retain their storage time and raw bytes.
        List<StoredPacket> selected = source.packets.stream()
                .filter(p -> (selector == 1 ? p.timestamp > from : p.timestamp >= from)
                        && (selector == 2 ? p.timestamp < to : p.timestamp <= to)).toList();
        long bytes = selected.stream().mapToLong(p -> p.raw.length).sum();
        if (selected.stream().anyMatch(packet -> packet.raw.length > destination.sizeBytes)
                || (destination.storeType == STORE_TYPE_BOUNDED && destination.usedBytes + bytes > destination.sizeBytes)) {
            nack_completion(tc, COMPL_ERR_INVALID_DATA);
            return;
        }
        for (StoredPacket packet : selected) {
            destination.append(packet.raw, packet.timestamp);
        }
        ack_completion(tc);
    }

    private void changeStoreType(PusTcPacket tc, int type) {
        ack_start(tc);
        PacketStore store = resolveStore(tc, storeIds.read(PusPackedFields.readBuffer(payload(tc))));
        if (store == null) {
            return;
        }
        if (store.isActive()) {
            nack_completion(tc, COMPL_ERR_STORE_ACTIVE);
            return;
        }
        store.storeType = type;
        ack_completion(tc);
    }

    private Map<Integer, PusStructureSelection> structureConfig(PacketStore store, ConfigKind kind) {
        return kind == ConfigKind.HK ? store.hkConfig : store.diagnosticConfig;
    }

    private void updateStructureConfig(PusTcPacket tc, ConfigKind kind, boolean add) {
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        PacketStore store = resolveStore(tc, storeIds.read(bits));
        if (store == null) {
            return;
        }
        Map<Integer, PusStructureSelection> config = structureConfig(store, kind);
        int count = PusPackedFields.readUnsigned(bits, 8);
        if (!add && count == 0) {
            config.clear();
        }
        for (int i = 0; i < count; i++) {
            int apid = PusPackedFields.readUnsigned(bits, 11);
            int identifiers = PusPackedFields.readUnsigned(bits, 8);
            PusStructureSelection selection = config.get(apid);
            if (!add && selection == null) {
                nack_completion(tc, COMPL_ERR_APID_NOT_IN_CONFIG);
                return;
            }
            if (identifiers == 0) {
                if (add) {
                    config.put(apid, new PusStructureSelection());
                } else {
                    config.remove(apid);
                }
                continue;
            }
            if (add && selection == null) {
                selection = new PusStructureSelection();
                config.put(apid, selection);
            } else if (selection.rates.isEmpty()) {
                nack_completion(tc, COMPL_ERR_WILDCARD_CONFLICT);
                return;
            }
            for (int j = 0; j < identifiers; j++) {
                int id = PusPackedFields.readUnsigned(bits, 8);
                if (add) {
                    selection.setRate(id, PusPackedFields.readUnsigned(bits, 8));
                } else if (selection.rates.remove(id) == null) {
                    nack_completion(tc, COMPL_ERR_IDENTIFIER_NOT_IN_CONFIG);
                    return;
                }
            }
            if (!add && selection.rates.isEmpty()) {
                config.remove(apid);
            }
        }
        ack_completion(tc);
    }

    private void reportStructureConfig(PusTcPacket tc, ConfigKind kind, int subtype) {
        ack_start(tc);
        PacketStore store = resolveStore(tc, storeIds.read(PusPackedFields.readBuffer(payload(tc))));
        if (store == null) {
            return;
        }
        Map<Integer, PusStructureSelection> config = structureConfig(store, kind);
        List<ReportRow> rows = new ArrayList<>();
        for (var entry : config.entrySet()) {
            int apid = entry.getKey();
            var rates = List.copyOf(entry.getValue().rates.entrySet());
            for (int from = 0; from == 0 || from < rates.size(); from += 255) {
                var chunk = rates.subList(from, Math.min(from + 255, rates.size()));
                rows.add(new ReportRow(apid, 19 + chunk.size() * 16, out -> {
                    out.putBits(apid, 11);
                    out.putBits(chunk.size(), 8);
                    for (var rate : chunk) {
                        out.putBits(rate.getKey(), 8);
                        out.putBits(rate.getValue(), 8);
                    }
                }));
            }
        }
        sendPackedReport(tc, subtype, store.storeId, rows);
    }

    // ---- TC[15,25]: resize packet stores ----

    private void resizeStores(PusTcPacket tc) {
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        int n = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
        List<PacketStore> targets = new ArrayList<>(n);
        List<Long> sizes = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            long id = storeIds.read(bits);
            long newSize = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS) * sizeUnitBytes;
            PacketStore s = resolveStore(tc, id);
            if (s == null) {
                return;
            }
            if (s.isActive()) {
                log.warn("ST15: store {} is active, rejecting resize", describe(s));
                nack_completion(tc, COMPL_ERR_STORE_ACTIVE);
                return;
            }
            if (newSize == 0 || newSize < s.usedBytes) {
                nack_completion(tc, COMPL_ERR_INVALID_DATA);
                return;
            }
            targets.add(s);
            sizes.add(newSize);
        }
        for (int i = 0; i < targets.size(); i++) {
            targets.get(i).sizeBytes = sizes.get(i);
        }
        ack_completion(tc);
    }

    // ---- TC[15,28]: change virtual channel ----

    private void changeVc(PusTcPacket tc) {
        ack_start(tc);
        BitBuffer bits = PusPackedFields.readBuffer(payload(tc));
        long id = storeIds.read(bits);
        int newVc = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
        PacketStore s = resolveStore(tc, id);
        if (s == null) {
            return;
        }
        if (s.isActive()) {
            log.warn("ST15: store {} is active, rejecting VC change", describe(s));
            nack_completion(tc, COMPL_ERR_STORE_ACTIVE);
            return;
        }
        s.vcId = newVc;
        ack_completion(tc);
    }

    // ---- Counted store selection: N=0 selects all eligible stores ----

    /**
     * @param requireSuspended when true, "all stores" silently means "all suspended stores", and a
     *                         specific store id that isn't suspended is rejected with
     *                         {@link #COMPL_ERR_NOT_SUSPENDED} (used by TC[15,14]).
     * @return the resolved target stores, or {@code null} if a NACK completion was already sent.
     */
    private List<PacketStore> resolveTargets(PusTcPacket tc, BitBuffer bits, boolean requireSuspended) {
        int n = PusPackedFields.readUnsigned(bits, PusPackedFields.OCTET_BITS);
        if (n == 0) {
            List<PacketStore> all = new ArrayList<>(stores.values());
            if (requireSuspended) {
                all.removeIf(s -> s.openRetrievalInProgress);
            }
            return all;
        }
        List<PacketStore> targets = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            PacketStore s = resolveStore(tc, storeIds.read(bits));
            if (s == null) {
                return null;
            }
            if (requireSuspended && s.openRetrievalInProgress) {
                log.warn("ST15: store {} is not suspended", describe(s));
                nack_completion(tc, COMPL_ERR_NOT_SUSPENDED);
                return null;
            }
            targets.add(s);
        }
        return targets;
    }

    private static ByteBuffer payload(PusTcPacket tc) {
        ByteBuffer data = tc.getUserDataBuffer();
        return data;
    }

    // ---- State ----

    private enum ConfigKind {
        HK,
        DIAGNOSTIC,
        EVENT
    }

    private static class AppProcessSelection {
        // Empty map = all service types; empty subtype set = all subtypes for that service.
        final Map<Integer, Set<Integer>> services = new LinkedHashMap<>();
    }

    private static class StoredPacket {
        final byte[] raw;
        final long timestamp;
        final long seq;

        StoredPacket(byte[] raw, long timestamp, long seq) {
            this.raw = raw;
            this.timestamp = timestamp;
            this.seq = seq;
        }
    }

    private static class PacketStore {
        final long storeId;
        long sizeBytes;
        int storeType;
        int vcId;
        boolean storageEnabled = false;
        boolean openRetrievalInProgress = false;
        Object openRetrievalOwner;
        boolean btrEnabled = false;
        long openRetrievalStartTime = 0;
        long openRetrievalMinimumTime = 0;
        long openRetrievalLastSentSeq = -1;
        long usedBytes = 0;
        long nextSeq = 0;
        final Deque<StoredPacket> packets = new ArrayDeque<>();
        final Map<Integer, AppProcessSelection> appProcessConfig = new LinkedHashMap<>();
        // Empty identifier set = all structures for HK/diagnostic, all events blocked for event config.
        final Map<Integer, PusStructureSelection> hkConfig = new LinkedHashMap<>();
        final Map<Integer, PusStructureSelection> diagnosticConfig = new LinkedHashMap<>();
        final Map<Integer, Set<Integer>> eventBlockingConfig = new LinkedHashMap<>();
        int openPriority;
        int btrPriority;
        final Deque<StoredPacket> btrPackets = new ArrayDeque<>();

        PacketStore(long storeId, long sizeBytes, int storeType, int vcId) {
            this.storeId = storeId;
            this.sizeBytes = sizeBytes;
            this.storeType = storeType;
            this.vcId = vcId;
        }

        void append(byte[] raw, long ts) {
            if (raw.length > sizeBytes) {
                return; // An oversized packet must not evict existing circular-store content.
            }
            int size = raw.length;
            if (storeType == STORE_TYPE_CIRCULAR) {
                while (usedBytes + size > sizeBytes && !packets.isEmpty()) {
                    StoredPacket evicted = packets.pollFirst();
                    usedBytes -= evicted.raw.length;
                }
            }
            if (usedBytes + size > sizeBytes) {
                return; // bounded store full, or packet larger than capacity even after eviction
            }
            packets.addLast(new StoredPacket(raw, ts, nextSeq++));
            usedBytes += size;
        }

        boolean isActive() {
            return storageEnabled || openRetrievalInProgress || btrEnabled;
        }
    }
}
