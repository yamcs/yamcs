package org.yamcs.mdb;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.namespace.QName;
import javax.xml.stream.Location;
import javax.xml.stream.XMLEventReader;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.events.Attribute;
import javax.xml.stream.events.XMLEvent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yamcs.ConfigurationException;
import org.yamcs.YConfiguration;
import org.yamcs.utils.GlobFileFinder;
import org.yamcs.xtce.SequenceContainer;
import org.yamcs.xtce.SpaceSystem;
import org.yamcs.xtce.xml.AbstractStaxReader;
import org.yamcs.xtce.xml.XtceLoadException;
import org.yamcs.xtce.xml.XtceStaxReader;

/**
 * XTCE XML loader. Used when the MDB configuration contains the type "xtce". For example in yamcs.instance.yaml:
 * 
 * <pre>
 * mdb:
 * - type: xtce
 *   args:
 *     file: "mdb/BogusSAT-1.xml"
 * </pre>
 * 
 * The loader is tolerant for XTCE versions 1.1 and 1.2.
 * <p>
 * For strict adherence to the standard, the file can be verified against the XSD with an external tool.
 * <p>
 * Options:
 * <ul>
 * <li>file: the XML file to be loaded. Can be an absolute path or relative to the server directory. Mandatory.</li>
 * <li>autoPacketNames (old name autoTmPartitions): if true (default) all the {@link SequenceContainer} will be
 * automatically used as packet names unless they have a parent in the hierarchy that is manually configured as packet
 * name. The manual configuration can be achieved using an AncillaryData property with the name Yamcs and the value
 * UseAsPacketName. See {@link SequenceContainer#useAsPacketName(boolean)}</li>
 * </ul>
 * 
 * @author mu
 * 
 */
public class XtceLoader implements SpaceSystemLoader {
    private transient XtceStaxReader xtceReader = null;
    private transient List<String> xtceFileNames;
    transient static Logger log = LoggerFactory.getLogger(XtceLoader.class.getName());
    boolean autoPacketNames = true;
    Set<String> excludedContainers;
    private final String configHash;
    private transient List<String> filesWithIncludes;
    // files included by the loaded XTCE files, used to check the validity of the serialized MDB
    private transient Set<Path> includedFiles;

    // maps files to space system name
    Map<String, String> ss2file;

    public XtceLoader(String fn) {
        this.xtceFileNames = Arrays.asList(fn);
        configHash = Integer.toUnsignedString(fn.hashCode());
    }

    public XtceLoader(YConfiguration config) {
        if (config.containsKey("file")) {
            String fn = (String) config.get("file");
            this.xtceFileNames = Arrays.asList(fn);
        } else if (config.containsKey("fileset")) {
            xtceFileNames = new ArrayList<>();
            List<String> fileset;
            if (config.get("fileset") instanceof String) {
                fileset = Arrays.asList(config.getString("fileset"));
            } else {
                fileset = config.getList("fileset");
            }
            for (String f : fileset) {
                GlobFileFinder gff = new GlobFileFinder();
                for (Path p : gff.find(f)) {
                    xtceFileNames.add(p.toAbsolutePath().normalize().toString());
                }
            }
        } else {
            throw new ConfigurationException(
                    "the configuration has to contain the keyword 'file' or 'fileset' pointing to the XTCE file(s) to be loaded");
        }
        if (config.containsKey("excludeTmContainers")) {
            List<String> ec = config.getList("excludeTmContainers");
            excludedContainers = new HashSet<>(ec);
        }
        if (config.containsKey("autoPacketNames")) {
            autoPacketNames = config.getBoolean("autoPacketNames");
        } else if (config.containsKey("autoTmPartitions")) {
            log.warn("The XTCE loader option 'autoTmPartitions' is deprecated, use 'autoPacketNames' instead");
            autoPacketNames = config.getBoolean("autoTmPartitions");
        }
        configHash = Integer.toUnsignedString(config.toString().hashCode());
    }

    @Override
    public boolean needsUpdate(RandomAccessFile consistencyDateFile) throws IOException, ConfigurationException {
        String line = null;
        String configName = getConfigName();
        while ((line = consistencyDateFile.readLine()) != null) {
            if (line.startsWith("XTCE ")) {
                // configName, followed by tab-separated "<lastModified> <path>" entries for included files
                String[] parts = line.substring(5).split("\t");
                if (!parts[0].equals(configName)) {
                    return true;
                }
                for (int i = 1; i < parts.length; i++) {
                    int idx = parts[i].indexOf(' ');
                    if (idx == -1) {
                        return true;
                    }
                    String path = parts[i].substring(idx + 1);
                    if (!parts[i].substring(0, idx).equals(Long.toString(new File(path).lastModified()))) {
                        log.debug("Included file {} has changed", path);
                        return true;
                    }
                }
                return false;
            }
        }
        return true;
    }

    private String getVersionFromXTCEFile(String xtceFileName) {
        File file = new File(xtceFileName);
        try (InputStream in = new FileInputStream(xtceFileName)) {
            XMLEventReader xmlEventReader = AbstractStaxReader.createInputFactory().createXMLEventReader(in);

            while (xmlEventReader.hasNext()) {
                XMLEvent xmlEvent = xmlEventReader.nextEvent();
                int eventType = xmlEvent.getEventType();
                if (eventType == XMLStreamConstants.START_ELEMENT) {
                    Attribute att = xmlEvent.asStartElement().getAttributeByName(new QName("name"));
                    if (att != null) {
                        return att.getValue() + Long.toString(file.lastModified());
                    } else {
                        return null;
                    }
                }
            }
        } catch (IOException | XMLStreamException e) {
            log.warn("Exception when parsing XML file ", e);
        }
        return null;
    }

    @Override
    public List<SpaceSystem> loadList() throws ConfigurationException, DatabaseLoadException {
        List<SpaceSystem> result = new ArrayList<>();
        ss2file = new HashMap<>();
        filesWithIncludes = new ArrayList<>();
        includedFiles = new LinkedHashSet<>();
        for (String xtceFileName : xtceFileNames) {
            try {
                SpaceSystem ss = doLoad(xtceFileName);
                ss2file.put(ss.getName(), xtceFileName);
                result.add(ss);
            } catch (FileNotFoundException e) {
                throw new ConfigurationException("XTCE file not found: " + xtceFileName);
            } catch (XMLStreamException e) {
                Location loc = e.getLocation();
                String fn = (loc != null && loc.getSystemId() != null) ? loc.getSystemId() : xtceFileName;
                throw new DatabaseLoadException("Cannot parse file: '" + fn + "': " + e.toString(), e);
            } catch (XtceLoadException e) {
                String where = e.getFileName();
                if (e.getLocation() != null) {
                    where += ":" + e.getLocation().getLineNumber() + ":" + e.getLocation().getColumnNumber();
                }
                throw new DatabaseLoadException("Error loading " + where + ": " + e.getMessage(), e);
            } catch (Exception e) {
                throw new DatabaseLoadException(e);
            }
        }
        return result;
    }

    private SpaceSystem doLoad(String xtceFileName) throws Exception {
        xtceReader = new XtceStaxReader(xtceFileName);
        if (excludedContainers != null) {
            xtceReader.setExcludedContainers(excludedContainers);
        }
        SpaceSystem spaceSystem = xtceReader.readXmlDocument();
        if (!xtceReader.getIncludedFiles().isEmpty()) {
            filesWithIncludes.add(xtceFileName);
            includedFiles.addAll(xtceReader.getIncludedFiles());
        }

        if (autoPacketNames) {
            markAutoPacketNames(spaceSystem);
        }

        return spaceSystem;
    }

    private void markAutoPacketNames(SpaceSystem spaceSystem) {
        for (SequenceContainer sc : spaceSystem.getSequenceContainers()) {
            if (!sc.useAsPacketName()) {
                sc.setAutoPacketName(true);
            }
        }
        for (SpaceSystem ss : spaceSystem.getSubSystems()) {
            markAutoPacketNames(ss);
        }
    }

    @Override
    public String getConfigName() throws ConfigurationException {
        StringBuilder sb = new StringBuilder();
        sb.append(configHash);
        for (String fn : xtceFileNames) {
            try {
                sb.append(":").append(getVersionFromXTCEFile(fn));
            } catch (Exception e) {
                sb.append("unknown");
            }
        }
        return sb.toString();
    }

    @Override
    public void writeConsistencyDate(FileWriter consistencyDateFile) throws IOException {

        StringBuilder sb = new StringBuilder("XTCE ").append(getConfigName());
        if (includedFiles != null) {
            for (Path p : includedFiles) {
                sb.append("\t").append(p.toFile().lastModified()).append(" ").append(p);
            }
        }
        consistencyDateFile.write(sb.append("\n").toString());
    }

    @Override
    public SpaceSystem load() throws ConfigurationException, DatabaseLoadException {
        throw new IllegalStateException("loadList should be used instead");
    }

    public boolean isWritable() {
        return true;
    }

    @Override
    public SpaceSystemWriter getWriter() {
        if (ss2file == null) {
            throw new IllegalStateException("this method should only be called after loadList has been called");
        }
        if (!filesWithIncludes.isEmpty()) {
            throw new ConfigurationException(
                    "writable is not supported for XTCE files that use xi:include: " + filesWithIncludes);
        }
        return new XtceMdbWriter(ss2file);
    }
}
