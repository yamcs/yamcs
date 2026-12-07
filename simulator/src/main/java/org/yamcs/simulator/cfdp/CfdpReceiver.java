package org.yamcs.simulator.cfdp;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.csvreader.CsvWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yamcs.cfdp.CfdpTransactionId;
import org.yamcs.cfdp.DataFile;
import org.yamcs.cfdp.FileDirective;
import org.yamcs.cfdp.pdu.*;
import org.yamcs.simulator.AbstractSimulator;
import org.yamcs.cfdp.pdu.AckPacket.FileDirectiveSubtypeCode;
import org.yamcs.cfdp.pdu.AckPacket.TransactionStatus;
import org.yamcs.cfdp.pdu.FinishedPacket.FileStatus;
import org.yamcs.utils.StringConverter;

/**
 * Receives CFDP files.
 * <p>
 * It handles one transaction at a time; a PDU belonging to a different transaction starts a new one. If file data or
 * the EOF arrive before the Metadata (for example because the simulator was restarted while Yamcs resumed a
 * transfer), the data is kept aside and the Metadata is requested with a NAK, as a class 2 receiver would.
 * 
 * @author nm
 *
 */
public class CfdpReceiver {
    private static final Logger log = LoggerFactory.getLogger(CfdpReceiver.class);
    final AbstractSimulator simulator;
    final File dataDir;
    private CfdpTransactionId transactionId;
    // created once the metadata (and thus the file size) is known
    private DataFile cfdpDataFile = null;
    // file data received before the metadata
    private final List<FileDataPacket> pendingData = new ArrayList<>();
    // EOF received before the metadata
    private EofPacket pendingEof;
    private boolean metadataRequested;
    List<SegmentRequest> missingSegments;
    MetadataPacket metadata;
    private SegmentRequest lastRequestedSegment;
    // probabilities used for the data loss simulation
    double eofLossProbability = 0.5;
    double dataLossProbability = 0.2;

    public CfdpReceiver(AbstractSimulator simulator, File dataDir) {
        this.simulator = simulator;
        this.dataDir = dataDir;
    }

    public void processCfdp(ByteBuffer buffer) {
        CfdpPacket packet = CfdpPacket.getCFDPPacket(buffer);
        if (packet.getHeader().isFileDirective()) {
            processFileDirective(packet);
        } else {
            processFileData((FileDataPacket) packet);
        }
    }

    /**
     * Starts a new transaction if the PDU does not belong to the current one
     */
    private void checkTransaction(CfdpHeader header) {
        CfdpTransactionId id = header.getTransactionId();
        if (id.equals(transactionId)) {
            return;
        }
        if (transactionId != null) {
            log.info("Abandoning transaction {}, starting new transaction {}", transactionId, id);
        } else {
            log.info("Starting new transaction {}", id);
        }
        transactionId = id;
        metadata = null;
        cfdpDataFile = null;
        pendingData.clear();
        pendingEof = null;
        metadataRequested = false;
        missingSegments = null;
        lastRequestedSegment = null;
    }

    private void processFileDirective(CfdpPacket packet) {
        switch (((FileDirective) packet).getFileDirectiveCode()) {
        case EOF:
            // 1 in 2 chance that we did not receive the EOF packet
            if (Math.random() < eofLossProbability) {
                log.warn("EOF CFDP packet received and dropped (data loss simulation)");
                break;
            }
            processEofPacket((EofPacket) packet);
            break;
        case FINISHED:
            log.info("Finished CFDP packet received");
            break;
        case ACK:
            log.info("ACK CFDP packet received");
            break;
        case METADATA:
            processMetadataPacket((MetadataPacket) packet);
            break;
        case NAK:
            log.info("NAK CFDP packet received");
            break;
        case PROMPT:
            log.info("Prompt CFDP packet received");
            break;
        case KEEP_ALIVE:
            log.info("KeepAlive CFDP packet received");
            break;
        default:
            log.error("CFDP packet of unknown type received");
            break;
        }
    }

    private void processMetadataPacket(MetadataPacket packet) {
        checkTransaction(packet.getHeader());
        if (metadata != null) {
            log.info("Duplicate Metadata CFDP packet received for transaction {}, ignoring", transactionId);
            return;
        }
        metadata = packet;
        log.info("Metadata CFDP packet received");
        long packetLength = metadata.getFileLength();
        cfdpDataFile = new DataFile(packetLength);
        missingSegments = null;

        ProxyPutRequest proxyPutRequest = null;
        ProxyTransmissionMode proxyTransmissionMode = null;
        ProxyClosureRequest proxyClosureRequest = null;

        if (metadata.getOptions() != null) {
            for (TLV option : metadata.getOptions()) {
                if (option instanceof ProxyPutRequest && proxyPutRequest == null) {
                    proxyPutRequest = (ProxyPutRequest) option;
                } else if (option instanceof ProxyTransmissionMode && proxyTransmissionMode == null) {
                    proxyTransmissionMode = (ProxyTransmissionMode) option;
                } else if (option instanceof ProxyClosureRequest && proxyClosureRequest == null) {
                    proxyClosureRequest = (ProxyClosureRequest) option;
                } else if (option instanceof DirectoryListingRequest) {
                    sendDirectoryListingResponse(packet.getHeader(), (DirectoryListingRequest) option);
                } else if (option instanceof ReservedMessageToUser) {
                    log.warn("Ignoring reserved message to user " + ((ReservedMessageToUser) option).getMessageType()
                            + ":" + StringConverter.arrayToHexString(((ReservedMessageToUser) option).getContent()));
                } else {
                    log.warn("Ignoring metadata option TLV: " + StringConverter.arrayToHexString(option.getValue()));
                }
            }
        }

        if (proxyPutRequest != null) {
            executeProxyPutRequest(packet.getHeader(), proxyPutRequest, proxyTransmissionMode, proxyClosureRequest);
        } else {
            if (proxyTransmissionMode != null)
                log.warn("Ignoring Proxy Transmission Mode, no Proxy Put Request specified");
            if (proxyClosureRequest != null)
                log.warn("Ignoring Proxy Closure Request, no Proxy Put Request specified");
        }

        if (!pendingData.isEmpty()) {
            log.info("Adding {} file data packets received before the metadata", pendingData.size());
            pendingData.forEach(cfdpDataFile::addSegment);
            pendingData.clear();
        }
        if (pendingEof != null) {
            // the EOF has already been received and acknowledged
            EofPacket eof = pendingEof;
            pendingEof = null;
            checkCompletion(eof.getHeader());
        }
    }

    private void sendDirectoryListingResponse(CfdpHeader header, DirectoryListingRequest request) {
        File directory = resolveInDataDir(request.getDirectoryName());
        if (directory == null) {
            log.warn("Ignoring Directory Listing Request outside of the data directory: {}", request);
            return;
        }
        File[] files = directory.listFiles();
        if (files == null) {
            return;
        }

        try {
            File directoryListing = File.createTempFile("YamcsSim-dirlist-", ".tmp");
            directoryListing.deleteOnExit();

            CsvWriter writer = new CsvWriter(directoryListing.getPath());
            for (File file : files) {
                writer.writeRecord(new String[] { file.getName(), String.valueOf(file.isDirectory()),
                        String.valueOf(file.length()), String.valueOf(file.lastModified()) });
            }
            writer.close();

            log.info("Sending DirectoryListingResponse following request: " + request);
            CfdpSender sender = new CfdpSender(simulator, (int) header.getSourceId(), directoryListing,
                    request.getDirectoryFileName(),
                    List.of(new DirectoryListingResponse(DirectoryListingResponse.ListingResponseCode.SUCCESSFUL,
                            request.getDirectoryName(), request.getDirectoryFileName()),
                            new OriginatingTransactionId(header.getSourceId(), header.getSequenceNumber())),
                    new int[0]);
            simulator.setCfdpSender(sender);
            sender.addEndCallback(directoryListing::delete);
            sender.start();
            // TODO: according response
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

    }

    private void executeProxyPutRequest(CfdpHeader header, ProxyPutRequest proxyPutRequest,
            ProxyTransmissionMode proxyTransmissionMode, ProxyClosureRequest proxyClosureRequest) {
        if (proxyTransmissionMode != null
                && proxyTransmissionMode.getTransmissionMode() == CfdpPacket.TransmissionMode.UNACKNOWLEDGED) {
            log.warn(
                    "Unacknowledged transmission requested but not implemented in simulator, defaulting to acknowledged");
        }
        if (proxyClosureRequest != null && proxyClosureRequest.isClosureRequested()) {
            log.warn("Closure requested but not implemented in simulator, defaulting to acknowledged transmission");
        }

        File sourceFile = resolveInDataDir(proxyPutRequest.getSourceFileName());
        if (sourceFile == null) {
            log.warn("Ignoring Proxy Put Request for a file outside of the data directory: {}", proxyPutRequest);
            return;
        }

        try {
            // WARNING: Only sends the file with the proxy put request, does not respond with correct messages
            log.info("Starting upload following Proxy Put Request: " + proxyPutRequest);
            CfdpSender sender = new CfdpSender(simulator, (int) proxyPutRequest.getDestinationEntityId(),
                    sourceFile, proxyPutRequest.getDestinationFileName(),
                    List.of(new OriginatingTransactionId(header.getSourceId(), header.getSequenceNumber())),
                    new int[0]);
            simulator.setCfdpSender(sender);
            // TODO: send ProxyPutResponse afterwards // sender.addEndCallbacks();
            sender.start();
        } catch (FileNotFoundException e) {
            log.error("File '" + proxyPutRequest.getSourceFileName() + "' does not exist!");
        } catch (ClassCastException e) {
            log.error("Failed to cast " + simulator + " to ColSimulator");
        }
    }

    private void processEofPacket(EofPacket packet) {
        checkTransaction(packet.getHeader());
        ConditionCode code = packet.getConditionCode();
        log.info("EOF CFDP packet received code={}, sending back ACK (EOF) packet", code);

        CfdpHeader header = new CfdpHeader(
                true,
                true,
                false,
                false,
                packet.getHeader().getEntityIdLength(),
                packet.getHeader().getSequenceNumberLength(),
                packet.getHeader().getSourceId(),
                packet.getHeader().getDestinationId(),
                packet.getHeader().getSequenceNumber());
        AckPacket EofAck = new AckPacket(
                FileDirectiveCode.EOF,
                FileDirectiveSubtypeCode.FINISHED_BY_WAYPOINT_OR_OTHER,
                code,
                TransactionStatus.ACTIVE,
                header);
        transmitCfdp(EofAck);
        if (code != ConditionCode.NO_ERROR) {
            return;
        }
        if (metadata == null) {
            pendingEof = packet;
            DataFile received = new DataFile(packet.getFileLength());
            pendingData.forEach(received::addSegment);
            List<SegmentRequest> requests = new ArrayList<>();
            requests.add(new SegmentRequest(0, 0));
            requests.addAll(received.getMissingChunks());
            log.warn("EOF received for transaction {} without metadata, requesting it", transactionId);
            metadataRequested = true;
            sendMissingSegments(packet.getHeader(), requests);
            return;
        }
        log.info("ACK (EOF) sent, delaying a bit and sending Finished packet");
        try {
            Thread.sleep(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        checkCompletion(packet.getHeader());
    }

    /**
     * Called after the EOF has been received and the metadata is known: sends the Finished PDU if the file is
     * complete, or a NAK with the missing segments otherwise.
     */
    private void checkCompletion(CfdpHeader eofHeader) {
        missingSegments = cfdpDataFile.getMissingChunks();
        if (missingSegments.isEmpty()) {
            if (metadata.getFileLength() > 0 || eofHeader.isLargeFile()) {
                saveFile();
            }

            log.info("Sending back finished PDU");
            CfdpHeader header = new CfdpHeader(
                    true, // file directive
                    true, // towards sender
                    false, // not acknowledged
                    false, // no CRC
                    eofHeader.getEntityIdLength(),
                    eofHeader.getSequenceNumberLength(),
                    eofHeader.getSourceId(),
                    eofHeader.getDestinationId(),
                    eofHeader.getSequenceNumber());

            FinishedPacket finished = new FinishedPacket(ConditionCode.NO_ERROR,
                    true, // data complete
                    FileStatus.SUCCESSFUL_RETENTION,
                    null,
                    header);

            transmitCfdp(finished);
        } else {
            sendMissingSegments(eofHeader, missingSegments);
        }
    }

    private void sendMissingSegments(CfdpHeader headerTemplate, List<SegmentRequest> missingSegments) {
        CfdpHeader header = new CfdpHeader(
                true, // file directive
                true, // towards sender
                false, // not acknowledged
                false, // no CRC
                headerTemplate.getEntityIdLength(),
                headerTemplate.getSequenceNumberLength(),
                headerTemplate.getSourceId(),
                headerTemplate.getDestinationId(),
                headerTemplate.getSequenceNumber());

        int maxNumSeg = NakPacket.maxNumSegments(simulator.maxTmDataSize() - header.getLength());
        if (missingSegments.size() > maxNumSeg) {
            missingSegments = missingSegments.subList(0, maxNumSeg);
        }

        NakPacket nak = new NakPacket(
                missingSegments.get(0).getSegmentStart(),
                missingSegments.get(missingSegments.size() - 1).getSegmentEnd(),
                missingSegments,
                header);
        // the metadata request (0, 0) does not count, the retransmitted file data is compared with the last segment
        SegmentRequest last = missingSegments.get(missingSegments.size() - 1);
        lastRequestedSegment = last.isMetadata() ? null : last;

        log.info("File not complete, sending NAK for {} segments covering {} - {} ", missingSegments.size(),
                nak.getScopeStart(), nak.getScopeEnd());
        transmitCfdp(nak);
    }

    private void saveFile() {
        try {
            File f = resolveInDataDir(sanitize(metadata.getDestinationFilename()));
            if (f == null) {
                log.warn("Not saving CFDP file outside of the data directory: {}", metadata.getDestinationFilename());
                return;
            }
            try (FileOutputStream fw = new FileOutputStream(f)) {
                fw.write(cfdpDataFile.getData());
                log.info("CFDP file saved in {}", f.getAbsolutePath());
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    String sanitize(String filename) {
        return filename.replace("/", "_").replace("\\", "_");
    }

    /**
     * Resolves a remotely provided path against the data directory, returning null if the result would lie outside of
     * it.
     */
    File resolveInDataDir(String name) {
        try {
            Path root = dataDir.getCanonicalFile().toPath();
            Path resolved = new File(dataDir, name).getCanonicalFile().toPath();
            return resolved.startsWith(root) ? resolved.toFile() : null;
        } catch (IOException e) {
            return null;
        }
    }

    private void processFileData(FileDataPacket packet) {
        checkTransaction(packet.getHeader());
        // in "resending mode" there is no more data loss
        boolean resending = pendingEof != null || (missingSegments != null && !missingSegments.isEmpty());
        if (!resending && Math.random() < dataLossProbability) {
            // 1 in 5 chance to 'lose' the packet
            log.warn("Received and dropped (data loss simulation) {}", packet);
            return;
        }

        if (metadata == null) {
            pendingData.add(packet);
            if (!metadataRequested) {
                log.warn("File data received for transaction {} without metadata, requesting it", transactionId);
                metadataRequested = true;
                sendMissingSegments(packet.getHeader(), List.of(new SegmentRequest(0, 0)));
            }
            return;
        }

        if (!resending) {
            log.info("Received {}", packet);
            cfdpDataFile.addSegment(packet);
        } else {
            cfdpDataFile.addSegment(packet);
            missingSegments = cfdpDataFile.getMissingChunks();
            log.info("Received missing data: {} still missing: {}", packet, missingSegments.size());

            if (missingSegments.isEmpty()) {
                saveFile();

                CfdpHeader header = new CfdpHeader(
                        true, // file directive
                        true, // towards sender
                        false, // not acknowledged
                        false, // no CRC
                        packet.getHeader().getEntityIdLength(),
                        packet.getHeader().getSequenceNumberLength(),
                        packet.getHeader().getSourceId(),
                        packet.getHeader().getDestinationId(),
                        packet.getHeader().getSequenceNumber());

                FinishedPacket finished = new FinishedPacket(
                        ConditionCode.NO_ERROR,
                        true, // data complete
                        FileStatus.SUCCESSFUL_RETENTION,
                        null,
                        header);

                transmitCfdp(finished);
            } else if (lastRequestedSegment != null
                    && packet.getOffset() >= lastRequestedSegment.getSegmentStart()) {
                sendMissingSegments(packet.getHeader(), missingSegments);
            }
        }

    }

    protected void transmitCfdp(CfdpPacket packet) {
        simulator.transmitCfdp(packet);
    }
}
