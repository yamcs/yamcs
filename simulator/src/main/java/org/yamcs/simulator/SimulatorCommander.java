package org.yamcs.simulator;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.IntSupplier;
import java.util.logging.LogManager;
import java.util.stream.Collectors;

import org.slf4j.LoggerFactory;
import org.yamcs.ConfigurationException;
import org.yamcs.InitException;
import org.yamcs.ProcessRunner;
import org.yamcs.Spec;
import org.yamcs.Spec.OptionType;
import org.yamcs.ValidationException;
import org.yamcs.YConfiguration;
import org.yamcs.security.sdls.SdlsSecurityAssociation;
import org.yamcs.security.sdls.SdlsSecurityAssociationFactory;
import org.yamcs.simulator.pus.Pus11ScheduleConfig;
import org.yamcs.simulator.pus.Pus22ScheduleConfig;
import org.yamcs.simulator.pus.PusMdbTelemetry;
import org.yamcs.simulator.pus.PusPacketConfig;
import org.yamcs.simulator.pus.PusPacketStoreIds;
import org.yamcs.simulator.pus.PusScheduleId;
import org.yamcs.simulator.pus.PusSimulator;
import org.yamcs.simulator.pus.PusTimeEncoding;
import org.yamcs.simulator.pus.PusTimeEncoding.Epoch;
import org.yamcs.simulator.UdpTcFrameLink.TcEncoding;
import org.yamcs.utils.TimeEncoding;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import com.beust.jcommander.JCommander;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.common.util.concurrent.Service;
import com.google.common.util.concurrent.ServiceManager;

/**
 * Starts the simulator.
 * <p>
 * This class is configured as a service inside Yamcs but it starts itself as an external process via the
 * {@link #main(String[])} function.
 *
 */
public class SimulatorCommander extends ProcessRunner {

    @Override
    public Spec getSpec() {

        Spec telnetSpec = new Spec();
        telnetSpec.addOption("port", OptionType.INTEGER);

        Spec tmtcSpec = new Spec();
        tmtcSpec.addOption("tcPort", OptionType.INTEGER);
        tmtcSpec.addOption("tmPort", OptionType.INTEGER);
        tmtcSpec.addOption("losPort", OptionType.INTEGER);
        tmtcSpec.addOption("tm2Port", OptionType.INTEGER);

        Spec frameEncryptionSpec = new Spec();
        frameEncryptionSpec.addOption("class", OptionType.STRING).withRequired(true);
        frameEncryptionSpec.addOption("args", OptionType.ANY);
        frameEncryptionSpec.addOption("spi", OptionType.INTEGER).withRequired(true);

        Spec frameSpec = new Spec();
        frameSpec.addOption("scid", OptionType.INTEGER);
        frameSpec.addOption("type", OptionType.STRING);
        frameSpec.addOption("tmPort", OptionType.INTEGER);
        frameSpec.addOption("tmHost", OptionType.STRING);
        frameSpec.addOption("tmFrameLength", OptionType.INTEGER);
        frameSpec.addOption("tmFrameFreq", OptionType.FLOAT);
        frameSpec.addOption("tcPort", OptionType.INTEGER);
        frameSpec.addOption("tcEncoding", OptionType.STRING);
        frameSpec.addOption("tcMaxFrameLength", OptionType.INTEGER);
        frameSpec.addOption("tcErrorDetection", OptionType.STRING).withChoices("CRC16", "NONE");
        frameSpec.addOption("tmErrorDetection", OptionType.STRING).withChoices("CRC16", "NONE");
        frameSpec.addOption("tmOcfPresent", OptionType.BOOLEAN);
        frameSpec.addOption("uslpTcPort", OptionType.INTEGER);
        frameSpec.addOption("encryption", OptionType.MAP).withSpec(frameEncryptionSpec);

        Spec pusTimeEncodingSpec = new Spec();
        pusTimeEncodingSpec.addOption("type", OptionType.STRING);
        pusTimeEncodingSpec.addOption("epoch", OptionType.STRING);
        pusTimeEncodingSpec.addOption("pfield", OptionType.INTEGER);
        pusTimeEncodingSpec.addOption("pfieldCont", OptionType.INTEGER);
        pusTimeEncodingSpec.addOption("implicitPfield", OptionType.BOOLEAN);

        Spec storageTimeSpec = new Spec();
        storageTimeSpec.addOption("pField", OptionType.INTEGER);
        storageTimeSpec.addOption("pFieldCont", OptionType.INTEGER);
        storageTimeSpec.addOption("epoch", OptionType.STRING);

        Spec pusSpec = new Spec();
        pusSpec.addOption("storageTimeEncoding", OptionType.MAP).withSpec(storageTimeSpec);
        pusSpec.addOption("timeEncoding", OptionType.MAP).withSpec(pusTimeEncodingSpec);
        pusSpec.addOption("apid", OptionType.INTEGER);
        // spareBytes sets the TM and the TC spare width; tmSpareBytes and tcSpareBytes override one of them
        pusSpec.addOption("spareBytes", OptionType.INTEGER);
        pusSpec.addOption("tmSpareBytes", OptionType.INTEGER);
        pusSpec.addOption("tcSpareBytes", OptionType.INTEGER);
        pusSpec.addOption("packetStoreSizeUnitBytes", OptionType.INTEGER);
        pusSpec.addOption("tmPacketCrc", OptionType.BOOLEAN);
        pusSpec.addOption("tcPacketCrc", OptionType.BOOLEAN);
        pusSpec.addOption("embeddedTcCrc", OptionType.BOOLEAN);
        pusSpec.addOption("pus22WrapperCrc", OptionType.BOOLEAN);

        // Same loader tree an instance accepts under its own `mdb:` key
        Spec mdbLoaderSpec = new Spec();
        mdbLoaderSpec.addOption("type", OptionType.STRING).withRequired(true);
        mdbLoaderSpec.addOption("spec", OptionType.STRING);
        mdbLoaderSpec.addOption("writable", OptionType.BOOLEAN);
        mdbLoaderSpec.addOption("args", OptionType.MAP).withSpec(Spec.ANY);
        mdbLoaderSpec.addOption("subLoaders", OptionType.LIST).withElementType(OptionType.MAP)
                .withSpec(mdbLoaderSpec);

        Spec telemetrySpec = new Spec();
        // Name of a loader tree in etc/mdb.yaml, like an instance's `mdbSpec`
        telemetrySpec.addOption("mdbSpec", OptionType.STRING);
        // Inline loader tree, like an instance's `mdb` list
        telemetrySpec.addOption("mdb", OptionType.LIST).withElementType(OptionType.MAP).withSpec(mdbLoaderSpec);
        telemetrySpec.requireOneOf("mdbSpec", "mdb");
        telemetrySpec.mutuallyExclusive("mdbSpec", "mdb");
        telemetrySpec.addOption("housekeepingPeriodMillis", OptionType.INTEGER);
        telemetrySpec.addOption("eventPeriodMillis", OptionType.INTEGER);
        pusSpec.addOption("telemetry", OptionType.MAP).withSpec(telemetrySpec);

        // sub-schedule or group id: present only with enabled: true, like in the ground command postprocessor
        Spec scheduleIdSpec = new Spec();
        scheduleIdSpec.addOption("enabled", OptionType.BOOLEAN);
        scheduleIdSpec.addOption("bytes", OptionType.INTEGER);
        scheduleIdSpec.addOption("default", OptionType.INTEGER);
        Spec scheduleSpec = new Spec();
        scheduleSpec.addOption("wrapperCrc", OptionType.BOOLEAN);
        scheduleSpec.addOption("implicitPfield", OptionType.BOOLEAN);
        scheduleSpec.addOption("subScheduleId", OptionType.MAP).withSpec(scheduleIdSpec);
        scheduleSpec.addOption("groupId", OptionType.MAP).withSpec(scheduleIdSpec);
        pusSpec.addOption("pus11", OptionType.MAP).withSpec(scheduleSpec);
        Spec positionScheduleSpec = new Spec();
        positionScheduleSpec.addOption("subScheduleId", OptionType.MAP).withSpec(scheduleIdSpec);
        positionScheduleSpec.addOption("groupId", OptionType.MAP).withSpec(scheduleIdSpec);
        pusSpec.addOption("pus22", OptionType.MAP).withSpec(positionScheduleSpec);

        // ST[15] packet store ID, as the ground MDB describes it: without the block, one-byte numbers
        Spec packetStoreSpec = new Spec();
        packetStoreSpec.addOption("label", OptionType.STRING).withRequired(true);
        // text for TEXT, a number for UINT; checked in addPacketStoreOptions
        packetStoreSpec.addOption("id", OptionType.ANY).withRequired(true);
        Spec packetStoresSpec = new Spec();
        packetStoresSpec.addOption("idType", OptionType.STRING).withRequired(true).withChoices("TEXT", "UINT");
        packetStoresSpec.addOption("idSize", OptionType.INTEGER).withRequired(true);
        packetStoresSpec.addOption("stores", OptionType.LIST).withElementType(OptionType.MAP)
                .withSpec(packetStoreSpec);
        pusSpec.addOption("packetStores", OptionType.MAP).withSpec(packetStoresSpec);

        Spec perfTestSpec = new Spec();
        perfTestSpec.addOption("numPackets", OptionType.INTEGER);
        perfTestSpec.addOption("packetSize", OptionType.INTEGER);
        perfTestSpec.addOption("interval", OptionType.INTEGER);
        perfTestSpec.addOption("changePercent", OptionType.FLOAT);

        Spec spec = new Spec();
        spec.addOption("telnet", OptionType.MAP).withSpec(telnetSpec);
        spec.addOption("tctm", OptionType.MAP).withSpec(tmtcSpec);
        spec.addOption("frame", OptionType.MAP).withSpec(frameSpec);
        spec.addOption("pus", OptionType.MAP).withSpec(pusSpec);
        spec.addOption("perfTest", OptionType.MAP).withSpec(perfTestSpec);

        spec.addOption("type", OptionType.STRING);

        return spec;
    }

    @Override
    public void init(String yamcsInstance, String serviceName, YConfiguration config) throws InitException {
        SimulatorArgs defaultOptions = new SimulatorArgs();
        List<String> cmdl = new ArrayList<>();

        cmdl.add(new File(System.getProperty("java.home"), "bin/java").toString());
        // Debugging:
        // cmdl.add("-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=8989");
        cmdl.add(SimulatorCommander.class.getName());
        if (config.containsKey("telnet")) {
            YConfiguration telnetArgs = config.getConfig("telnet");
            int telnetPort = telnetArgs.getInt("port", defaultOptions.telnetPort);
            cmdl.add("--telnet-port");
            cmdl.add(Integer.toString(telnetPort));
        }

        if (config.containsKey("scid")) {
            cmdl.add("--scid");
            cmdl.add(Integer.toString(config.getInt("scid")));
        }

        if (config.containsKey("type")) {
            cmdl.add("--type");
            cmdl.add(config.getString("type"));
        }

        if (config.containsKey("tctm")) {
            YConfiguration yamcsArgs = config.getConfig("tctm");
            int tcPort = yamcsArgs.getInt("tcPort", defaultOptions.tcPort);
            int tmPort = yamcsArgs.getInt("tmPort", defaultOptions.tmPort);
            int losPort = yamcsArgs.getInt("losPort", defaultOptions.losPort);
            int tm2Port = yamcsArgs.getInt("tm2Port", defaultOptions.tm2Port);

            cmdl.addAll(Arrays.asList("--tc-port", "" + tcPort,
                    "--tm-port", "" + tmPort,
                    "--los-port", "" + losPort,
                    "--tm2-port", "" + tm2Port));
        }
        if (config.containsKey("frame")) {
            YConfiguration frameArgs = config.getConfig("frame");
            int scid = frameArgs.getInt("scid", defaultOptions.scid);
            String tmFrameType = frameArgs.getString("type", defaultOptions.tmFrameType);
            int tmFramePort = frameArgs.getInt("tmPort", defaultOptions.tmFramePort);
            String tmFrameHost = frameArgs.getString("tmHost", defaultOptions.tmFrameHost);
            int tmFrameSize = frameArgs.getInt("tmFrameLength", defaultOptions.tmFrameLength);
            double tmFrameFreq = frameArgs.getDouble("tmFrameFreq", defaultOptions.tmFrameFreq);
            int tcFramePort = frameArgs.getInt("tcPort", defaultOptions.tcFramePort);
            String tcFrameEncoding = frameArgs.getString("tcEncoding", defaultOptions.tcFrameEncoding);
            int tcMaxFrameLength = frameArgs.getInt("tcMaxFrameLength", defaultOptions.tcMaxFrameLength);
            String tcFrameErrorDetection = frameArgs.getString("tcErrorDetection", defaultOptions.tcFrameErrorDetection);
            String tmFrameErrorDetection = frameArgs.getString("tmErrorDetection", defaultOptions.tmFrameErrorDetection);
            boolean tmOcfPresent = frameArgs.getBoolean("tmOcfPresent", defaultOptions.tmOcfPresent);

            if (frameArgs.containsKey("encryption")) {
                YConfiguration frameEncryption = frameArgs.getConfig("encryption");
                short encryptionSpi = (short) frameEncryption.getInt("spi", defaultOptions.encryptionSpi);

                String encryptionClass = frameEncryption.getString("class", defaultOptions.encryptionClass);
                Map<String, String> encryptionArgs = frameEncryption.getMap("args");

                cmdl.addAll(Arrays.asList(
                        "--encryption-class", encryptionClass,
                        "--encryption-spi", "" + encryptionSpi));
                // Pass all custom encryption arguments in the format:
                // --encryption-args arg1=val1:arg2=val2
                List<String> sArgs = encryptionArgs.entrySet().stream()
                        .map(e -> e.getKey() + "=" + e.getValue())
                        .toList();
                cmdl.addAll(Arrays.asList("--encryption-args", String.join(":", sArgs)));
            }

            int uslpTcFramePort = frameArgs.getInt("uslpTcPort", defaultOptions.uslpTcFramePort);
            cmdl.addAll(Arrays.asList("--scid", "" + scid,
                    "--tm-frame-type", "" + tmFrameType,
                    "--tm-frame-host", "" + tmFrameHost,
                    "--tm-frame-port", "" + tmFramePort,
                    "--tc-frame-port", "" + tcFramePort,
                    "--tc-frame-encoding", "" + tcFrameEncoding,
                    "--tc-max-frame-length", "" + tcMaxFrameLength,
                    "--tc-frame-error-detection", tcFrameErrorDetection,
                    "--tm-frame-error-detection", tmFrameErrorDetection,
                    "--tm-ocf-present", "" + tmOcfPresent,
                    "--uslp-tc-frame-port", "" + uslpTcFramePort,
                    "--tm-frame-length", "" + tmFrameSize,
                    "--tm-frame-freq", "" + tmFrameFreq));
        }

        if (config.containsKey("pus")) {
            YConfiguration pusArgs = config.getConfig("pus");
            boolean tcCrc = pusArgs.getBoolean("tcPacketCrc", defaultOptions.pusTcPacketCrc);
            int spareBytes = pusArgs.getInt("spareBytes", defaultOptions.pusSpareBytes);
            int tmSpareBytes = pusArgs.getInt("tmSpareBytes", spareBytes);
            int tcSpareBytes = pusArgs.getInt("tcSpareBytes", spareBytes);
            checkSpareWidths(pusArgs, spareBytes, tmSpareBytes, tcSpareBytes);
            cmdl.addAll(List.of("--pus-apid", Integer.toString(pusArgs.getInt("apid", defaultOptions.pusApid)),
                    "--pus-spare-bytes", Integer.toString(spareBytes),
                    "--pus-tm-spare-bytes", Integer.toString(tmSpareBytes),
                    "--pus-tc-spare-bytes", Integer.toString(tcSpareBytes),
                    "--pus-packet-store-size-unit-bytes", Integer.toString(
                            pusArgs.getInt("packetStoreSizeUnitBytes", defaultOptions.pusPacketStoreSizeUnitBytes)),
                    "--pus-tm-packet-crc", Boolean.toString(pusArgs.getBoolean("tmPacketCrc", defaultOptions.pusTmPacketCrc)),
                    "--pus-tc-packet-crc", Boolean.toString(tcCrc),
                    "--pus22-wrapper-crc", Boolean.toString(pusArgs.getBoolean("pus22WrapperCrc", tcCrc)),
                    "--pus-embedded-tc-crc", Boolean.toString(pusArgs.getBoolean("embeddedTcCrc", tcCrc))));
            if (pusArgs.containsKey("telemetry")) {
                YConfiguration telemetry = pusArgs.getConfig("telemetry");
                cmdl.addAll(List.of("--pus-telemetry-mdb-loaders", encodeMdbLoaders(telemetryMdbLoaders(telemetry))));
                cmdl.addAll(List.of(
                        "--pus-housekeeping-period", Integer.toString(telemetry.getInt("housekeepingPeriodMillis",
                                defaultOptions.pusHousekeepingPeriod)),
                        "--pus-event-period", Integer.toString(telemetry.getInt("eventPeriodMillis",
                                defaultOptions.pusEventPeriod))));
            }
            if (pusArgs.containsKey("pus11")) {
                YConfiguration schedule = pusArgs.getConfig("pus11");
                cmdl.addAll(List.of("--pus11-wrapper-crc", Boolean.toString(schedule.getBoolean("wrapperCrc", tcCrc))));
                if (schedule.containsKey("implicitPfield")) {
                    cmdl.addAll(List.of("--pus11-tc-implicit-p-field",
                            Boolean.toString(schedule.getBoolean("implicitPfield"))));
                }
                addScheduleIdOptions(cmdl, schedule, "pus11", "subScheduleId", "subschedule");
                addScheduleIdOptions(cmdl, schedule, "pus11", "groupId", "group");
            }
            if (pusArgs.containsKey("pus22")) {
                YConfiguration positionSchedule = pusArgs.getConfig("pus22");
                addScheduleIdOptions(cmdl, positionSchedule, "pus22", "subScheduleId", "subschedule");
                addScheduleIdOptions(cmdl, positionSchedule, "pus22", "groupId", "group");
            }
            if (pusArgs.containsKey("packetStores")) {
                addPacketStoreOptions(cmdl, pusArgs.getConfig("packetStores"));
            }
            if (pusArgs.containsKey("storageTimeEncoding")) {
                YConfiguration storageTime = pusArgs.getConfig("storageTimeEncoding");
                cmdl.addAll(Arrays.asList(
                        "--pus-storage-time-pfield", "" + storageTime.getInt("pField", defaultOptions.pusStorageTimePfield),
                        "--pus-storage-time-pfield-cont", "" + storageTime.getInt("pFieldCont", defaultOptions.pusStorageTimePfieldCont),
                        "--pus-storage-time-epoch", storageTime.getString("epoch", defaultOptions.pusStorageTimeEpoch)));
            }
            if (pusArgs.containsKey("timeEncoding")) {
                YConfiguration timeEncodingArgs = pusArgs.getConfig("timeEncoding");
                cmdl.addAll(Arrays.asList(
                        "--pus-time-type", timeEncodingArgs.getString("type", defaultOptions.pusTimeType),
                        "--pus-time-epoch", timeEncodingArgs.getString("epoch", defaultOptions.pusTimeEpoch),
                        "--pus-time-pfield", "" + timeEncodingArgs.getInt("pfield", defaultOptions.pusTimePfield),
                        "--pus-time-pfield-cont",
                        "" + timeEncodingArgs.getInt("pfieldCont", defaultOptions.pusTimePfieldCont)));
                if (timeEncodingArgs.getBoolean("implicitPfield", defaultOptions.pusTimeImplicitPfield)) {
                    cmdl.add("--pus-time-implicit-pfield");
                }
            }
        }

        if ("pus".equalsIgnoreCase(config.getString("type", defaultOptions.type))
                && !config.containsKey("tctm")
                && config.containsKey("frame")) {
            cmdl.add("--no-tcp-tmtc");
        }
        if (config.containsKey("perfTest")) {
            YConfiguration yamcsArgs = config.getConfig("perfTest");
            int numPackets = yamcsArgs.getInt("numPackets", defaultOptions.perfNp);
            if (numPackets > 0) {
                int packetSize = yamcsArgs.getInt("packetSize", defaultOptions.perfPs);
                long interval = yamcsArgs.getLong("interval", defaultOptions.perfMs);
                double changePercent = yamcsArgs.getDouble("changePercent", defaultOptions.perfChangePercent);
                cmdl.addAll(Arrays.asList("--perf-np", "" + numPackets,
                        "--perf-ps", "" + packetSize,
                        "--perf-ms", "" + interval,
                        "--perf-cp", "" + changePercent));
            }
        }

        try {
            Map<String, Object> processRunnerConfig = new HashMap<>();
            processRunnerConfig.put("command", cmdl);
            processRunnerConfig.put("logPrefix", "");
            Map<String, Object> processEnvironment = new HashMap<>();
            processEnvironment.put("CLASSPATH", System.getProperty("java.class.path"));
            processRunnerConfig.put("environment", processEnvironment);
            processRunnerConfig = super.getSpec().validate(processRunnerConfig);
            super.init(yamcsInstance, serviceName, YConfiguration.wrap(processRunnerConfig));
        } catch (ValidationException e) {
            throw new InitException(e.getMessage());
        }
    }

    public static void main(String[] args) {
        SimulatorArgs runtimeOptions = new SimulatorArgs();
        new JCommander(runtimeOptions).parse(args);

        configureLogging();
        TimeEncoding.setUp();

        List<Service> services = createServices(runtimeOptions);

        ServiceManager serviceManager = new ServiceManager(services);
        serviceManager.addListener(new ServiceManager.Listener() {
            @Override
            public void failure(Service service) {
                // Stop entire process as soon as one service fails.
                service.failureCause().printStackTrace(System.err);
                System.exit(1);
            }
        }, MoreExecutors.directExecutor());

        // Allow services to shutdown gracefully
        Runtime.getRuntime().addShutdownHook(new Thread() {
            @Override
            public void run() {
                try {
                    serviceManager.stopAsync().awaitStopped(10, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    // ignore
                }
            }
        });

        serviceManager.startAsync();
    }

    private static void configureLogging() {
        try {
            LogManager logManager = LogManager.getLogManager();
            try (InputStream in = SimulatorCommander.class.getResourceAsStream("/simulator-logging.properties")) {
                logManager.readConfiguration(in);
            }
        } catch (IOException e) {
            System.err.println("Failed to set up logging configuration: " + e.getMessage());
        }
    }

    private static void createDirectory(File dir, String description) {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            LoggerFactory.getLogger(SimulatorCommander.class)
                    .warn("Could not create {} directory {}", description, dir.getAbsolutePath());
        }
    }

    private static boolean frameCrcEnabled(String errorDetection, String option) {
        return switch (errorDetection.toUpperCase(Locale.ROOT)) {
        case "CRC16" -> true;
        case "NONE" -> false;
        default -> throw new ConfigurationException("Unsupported simulator " + option + " " + errorDetection);
        };
    }

    /**
     * Loader tree for {@code pus.telemetry}: the inline {@code mdb} list, or the {@code mdbSpec} entry of
     * {@code etc/mdb.yaml}. Resolved here because the simulator process has no Yamcs configuration directory.
     */
    private static List<Object> telemetryMdbLoaders(YConfiguration telemetry) throws InitException {
        List<Object> loaders;
        String source;
        if (telemetry.containsKey("mdb")) {
            loaders = telemetry.getList("mdb");
            source = "pus.telemetry.mdb";
        } else {
            String name = telemetry.getString("mdbSpec");
            source = "pus.telemetry.mdbSpec '" + name + "'";
            try {
                YConfiguration mdbConfig = YConfiguration.getConfiguration("mdb");
                if (!mdbConfig.containsKey(name)) {
                    throw new InitException(source + " is not defined in mdb.yaml");
                }
                loaders = mdbConfig.getList(name);
            } catch (ConfigurationException e) {
                throw new InitException("Cannot resolve " + source + ": " + e.getMessage(), e);
            }
        }
        if (loaders.isEmpty()) {
            throw new InitException(source + " must contain at least one MDB loader");
        }
        return loaders;
    }

    /** Single-line YAML, so the loader tree travels as one command-line argument. */
    public static String encodeMdbLoaders(List<Object> loaders) {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.FLOW);
        options.setWidth(Integer.MAX_VALUE);
        return new Yaml(options).dump(loaders).strip();
    }

    @SuppressWarnings("unchecked")
    public static List<YConfiguration> decodeMdbLoaders(String encoded) {
        Object loaders = new Yaml().load(encoded);
        if (!(loaders instanceof List<?> list) || list.isEmpty()) {
            throw new ConfigurationException("--pus-telemetry-mdb-loaders must be a non-empty list of MDB loaders");
        }
        return list.stream().map(loader -> {
            if (!(loader instanceof Map<?, ?> map)) {
                throw new ConfigurationException("Each MDB loader must be a map, got: " + loader);
            }
            return YConfiguration.wrap((Map<String, Object>) map);
        }).toList();
    }

    /**
     * Passes the switch, width and default of the sub-schedule or group id block {@code key} of a configured
     * {@code pus11} or {@code pus22} block. As in the ground command postprocessor, only {@code enabled: true}
     * switches the identifier on: without the block, or without {@code enabled}, it is absent from the packets.
     * Without the {@code pus11} or {@code pus22} block itself, this is not called and both identifiers stay absent.
     * <p>
     * The width and default of an enabled identifier are checked here with the rules of {@link PusScheduleId}, so a
     * mistake stops the Yamcs instance instead of only the simulator process.
     */
    private static void addScheduleIdOptions(List<String> args, YConfiguration schedule, String service, String key,
            String option) {
        String prefix = "--" + service + "-" + option;
        boolean enabled = false;
        if (schedule.containsKey(key)) {
            YConfiguration id = schedule.getConfig(key);
            enabled = id.getBoolean("enabled", false);
            if (enabled) {
                int bytes = id.getInt("bytes", 1);
                long defaultValue = id.getLong("default", 0);
                new PusScheduleId(true, bytes, defaultValue).check("pus -> " + service + " -> " + key);
                args.addAll(List.of(prefix + "-bytes", Integer.toString(bytes),
                        prefix + "-default", Long.toString(defaultValue)));
            }
        }
        args.addAll(List.of(prefix + "-enabled", Boolean.toString(enabled)));
    }

    /**
     * Checks the TM and TC spare widths the simulator gets, with the rules of {@link PusPacketConfig}, so a mistake
     * stops the Yamcs instance instead of only the simulator process. The error names the key the width came from:
     * {@code spareBytes} sets both widths unless {@code tmSpareBytes} or {@code tcSpareBytes} is given. When both are
     * given, {@code spareBytes} is unused, but a value that no width could take is still rejected.
     */
    private static void checkSpareWidths(YConfiguration pus, int spareBytes, int tmSpareBytes, int tcSpareBytes) {
        if (pus.containsKey("tmSpareBytes")) {
            PusPacketConfig.checkTmSpareBytes("pus -> tmSpareBytes", tmSpareBytes);
        } else {
            try {
                PusPacketConfig.checkTmSpareBytes("pus -> spareBytes", tmSpareBytes);
            } catch (ConfigurationException e) {
                // a width meant for the TC spare alone: tell how to keep the TM width apart
                throw new ConfigurationException(e.getMessage() + ". spareBytes sets the TM spare width too:"
                        + " set pus -> tmSpareBytes for the TM and pus -> tcSpareBytes for the TC", e);
            }
        }
        String tcKey = pus.containsKey("tcSpareBytes") ? "pus -> tcSpareBytes" : "pus -> spareBytes";
        PusPacketConfig.checkTcSpareBytes(tcKey, tcSpareBytes);
        if (pus.containsKey("spareBytes") && pus.containsKey("tmSpareBytes") && pus.containsKey("tcSpareBytes")) {
            // both widths are overridden, so spareBytes is unused; the TC range is the wider of the two
            PusPacketConfig.checkTcSpareBytes("pus -> spareBytes", spareBytes);
        }
    }

    /**
     * Packet settings. {@code --pus-spare-bytes} gives the spare width of TM and TC, unless
     * {@code --pus-tm-spare-bytes} or {@code --pus-tc-spare-bytes} sets one of them.
     */
    static PusPacketConfig pusPacketConfig(SimulatorArgs args) {
        boolean tcCrc = args.pusTcPacketCrc;
        int tmSpareBytes = args.pusSpareBytes;
        if (args.pusTmSpareBytes != null) {
            tmSpareBytes = args.pusTmSpareBytes;
        }
        int tcSpareBytes = args.pusSpareBytes;
        if (args.pusTcSpareBytes != null) {
            tcSpareBytes = args.pusTcSpareBytes;
        }
        return new PusPacketConfig(args.pusApid, tmSpareBytes, tcSpareBytes, args.pusTmPacketCrc, tcCrc,
                args.pus11WrapperCrc == null ? tcCrc : args.pus11WrapperCrc,
                args.pus22WrapperCrc == null ? tcCrc : args.pus22WrapperCrc,
                args.pusEmbeddedTcCrc == null ? tcCrc : args.pusEmbeddedTcCrc,
                args.pusPacketStoreSizeUnitBytes);
    }

    static Pus11ScheduleConfig pus11ScheduleConfig(SimulatorArgs args, PusTimeEncoding timeEncoding) {
        PusTimeEncoding scheduleTime = args.pus11TcImplicitPfield == null ? timeEncoding
                : new PusTimeEncoding(args.pusTimePfield, args.pusTimePfieldCont, args.pus11TcImplicitPfield,
                        timeEncoding.epoch());
        var subScheduleId = new PusScheduleId(args.pus11SubScheduleEnabled, args.pus11SubScheduleBytes,
                args.pus11SubScheduleDefault);
        var groupId = new PusScheduleId(args.pus11GroupEnabled, args.pus11GroupBytes, args.pus11GroupDefault);
        return new Pus11ScheduleConfig(scheduleTime, subScheduleId, groupId);
    }

    static Pus22ScheduleConfig pus22ScheduleConfig(SimulatorArgs args) {
        var subScheduleId = new PusScheduleId(args.pus22SubScheduleEnabled, args.pus22SubScheduleBytes,
                args.pus22SubScheduleDefault);
        var groupId = new PusScheduleId(args.pus22GroupEnabled, args.pus22GroupBytes, args.pus22GroupDefault);
        return new Pus22ScheduleConfig(subScheduleId, groupId);
    }

    /**
     * Passes the type, size and stores of the {@code pus.packetStores} block. They are checked here as well, so a
     * mistake stops the Yamcs instance instead of only the simulator process.
     */
    static void addPacketStoreOptions(List<String> args, YConfiguration packetStores) {
        String type = packetStores.getString("idType");
        int size = packetStores.getInt("idSize");
        List<String> entries = new ArrayList<>();
        if (packetStores.containsKey("stores")) {
            for (YConfiguration store : packetStores.getConfigList("stores")) {
                String label = store.getString("label");
                entries.add(PusPacketStoreIds.entry(label, packetStoreIdText(store, type, label)));
            }
        }
        PusPacketStoreIds.parse(type, size, entries);
        args.addAll(List.of("--pus-packet-store-id-type", type,
                "--pus-packet-store-id-size", Integer.toString(size)));
        for (String entry : entries) {
            args.addAll(List.of("--pus-packet-store", entry));
        }
    }

    /**
     * The {@code id} of a store as text: a TEXT ID must be a YAML string, so that an unquoted ID such as
     * {@code 0010} or {@code ON} is not silently read as a number or a boolean; a UINT ID may be a number or a string.
     */
    private static String packetStoreIdText(YConfiguration store, String type, String label) {
        Object id = store.get("id");
        if (id instanceof String text) {
            return text;
        }
        boolean integer = id instanceof Integer || id instanceof Long || id instanceof BigInteger;
        if ("UINT".equals(type) && integer) {
            return id.toString();
        }
        throw new ConfigurationException(store.getPath(), "the ID of packet store '" + label + "' must be "
                + ("UINT".equals(type) ? "an unsigned integer" : "a string (quote it)") + ", got " + id);
    }

    /** The ST[15] packet store ID: the built-in one-byte numbers unless a type is given. */
    static PusPacketStoreIds pusPacketStoreIds(SimulatorArgs args) {
        if (args.pusPacketStoreIdType == null) {
            if (args.pusPacketStoreIdSize != null || !args.pusPacketStores.isEmpty()) {
                throw new ConfigurationException(
                        "--pus-packet-store-id-size and --pus-packet-store need --pus-packet-store-id-type");
            }
            return PusPacketStoreIds.DEFAULT;
        }
        if (args.pusPacketStoreIdSize == null) {
            throw new ConfigurationException("--pus-packet-store-id-type needs --pus-packet-store-id-size");
        }
        return PusPacketStoreIds.parse(args.pusPacketStoreIdType, args.pusPacketStoreIdSize, args.pusPacketStores);
    }

    public static List<Service> createServices(SimulatorArgs runtimeOptions) {
        TcPacketFactory pktFactory;
        AbstractSimulator simulator;
        File losDir = runtimeOptions.losDir.toFile();
        createDirectory(losDir, "LOS");
        File dataDir = runtimeOptions.dataDir.toFile();
        createDirectory(dataDir, "data");

        if (runtimeOptions.noTcpTmtc) {
            runtimeOptions.tmPort = null;
            runtimeOptions.tm2Port = null;
            runtimeOptions.losPort = null;
            runtimeOptions.tcPort = null;
        }

        if (runtimeOptions.type.equalsIgnoreCase("col")) {
            pktFactory = TcPacketFactory.COL_PACKET_FACTORY;
            simulator = new ColSimulator(losDir, dataDir);
        } else if (runtimeOptions.type.equalsIgnoreCase("pus")) {
            PusTimeEncoding timeEncoding = new PusTimeEncoding(
                    runtimeOptions.pusTimePfield,
                    runtimeOptions.pusTimePfieldCont,
                    runtimeOptions.pusTimeImplicitPfield,
                    Epoch.valueOf(runtimeOptions.pusTimeEpoch.toUpperCase()));
            if (!"CUC".equalsIgnoreCase(runtimeOptions.pusTimeType)) {
                throw new ConfigurationException("Unsupported PUS time encoding type '" + runtimeOptions.pusTimeType
                        + "'. Only CUC is supported");
            }
            PusTimeEncoding storageTime = new PusTimeEncoding(runtimeOptions.pusStorageTimePfield,
                    runtimeOptions.pusStorageTimePfieldCont, true,
                    Epoch.valueOf(runtimeOptions.pusStorageTimeEpoch.toUpperCase()));
            PusPacketConfig packetConfig = pusPacketConfig(runtimeOptions);
            Pus11ScheduleConfig scheduleConfig = pus11ScheduleConfig(runtimeOptions, timeEncoding);
            Pus22ScheduleConfig positionScheduleConfig = pus22ScheduleConfig(runtimeOptions);
            PusPacketStoreIds packetStoreIds = pusPacketStoreIds(runtimeOptions);
            pktFactory = TcPacketFactory.pusPacketFactory(packetConfig);
            var telemetryMdbLoaders = runtimeOptions.pusTelemetryMdbLoaders;
            PusMdbTelemetry telemetry = telemetryMdbLoaders == null ? null
                    : PusMdbTelemetry.load(decodeMdbLoaders(telemetryMdbLoaders));
            PusSimulator pus = new PusSimulator(dataDir, timeEncoding, storageTime, packetConfig, scheduleConfig,
                    positionScheduleConfig, packetStoreIds, telemetry == null);
            if (telemetry != null) {
                pus.configureMdbTelemetry(telemetry,
                        runtimeOptions.pusHousekeepingPeriod, runtimeOptions.pusEventPeriod);
            }
            simulator = pus;
        } else {
            throw new ConfigurationException("Unknown simulator type '" + runtimeOptions.type + "'. Use COL or PUS");
        }

        List<Service> services = new ArrayList<>();
        services.add(simulator);
        if (runtimeOptions.tmPort != null) {
            TcpTmTcLink tmLink = new TcpTmTcLink("TM", simulator, runtimeOptions.tmPort, pktFactory);
            services.add(tmLink);
            simulator.setTmLink(tmLink);
        }

        if (runtimeOptions.tm2Port != null) {
            TcpTmTcLink tm2Link = new TcpTmTcLink("TM2", simulator, runtimeOptions.tm2Port, pktFactory);
            services.add(tm2Link);
            simulator.setTm2Link(tm2Link);
        }

        if (runtimeOptions.losPort != null) {
            TcpTmTcLink losLink = new TcpTmTcLink("LOS", simulator, runtimeOptions.losPort, pktFactory);
            services.add(losLink);
            simulator.setLosLink(losLink);
        }

        if (runtimeOptions.tcPort != null) {
            services.add(new TcpTmTcLink("TC", simulator, runtimeOptions.tcPort, pktFactory));
        }

        if (simulator instanceof ColSimulator colSimulator) {
            if (runtimeOptions.telnetPort != null) {
                TelnetServer telnetServer = new TelnetServer(colSimulator);
                telnetServer.setPort(runtimeOptions.telnetPort);
                services.add(telnetServer);
            }
        }

        if (runtimeOptions.tmFrameLength > 0) {
            if (simulator instanceof PusSimulator && !"TM".equalsIgnoreCase(runtimeOptions.tmFrameType)) {
                throw new ConfigurationException("PUS simulator frame.type supports only TM for now; got "
                        + runtimeOptions.tmFrameType);
            }
            if (simulator instanceof PusSimulator && runtimeOptions.uslpTcFramePort > 0) {
                throw new ConfigurationException("PUS simulator does not support USLP TC frame ingest for now");
            }
            // Load a key for encryption/decryption if one was provided
            final SdlsSecurityAssociation maybeSdlsTm, maybeSdlsTc;

            short spi = (short) runtimeOptions.encryptionSpi;
            String encryptionClass = runtimeOptions.encryptionClass;
            if (encryptionClass != null) {
                String argStr = runtimeOptions.encryptionArgs;
                Yaml yaml = new Yaml();
                Map<String, Object> args = Arrays.stream(argStr.split(":"))
                        .map(s -> s.split("="))
                        .collect(Collectors.toMap(a -> a[0], a -> yaml.load(a[1])));
                YConfiguration argsConfig = new YConfiguration(null, null, args);

                ServiceLoader<SdlsSecurityAssociationFactory> loader = ServiceLoader
                        .load(SdlsSecurityAssociationFactory.class);
                Optional<ServiceLoader.Provider<SdlsSecurityAssociationFactory>> maybeSaImpl = loader.stream()
                        .filter(l -> l.get().getClass().getName().equals(encryptionClass))
                        .findFirst();
                if (maybeSaImpl.isEmpty()) {
                    throw new ConfigurationException("No implementation of SdlsSecurityAssociationFactory found " +
                            "for " + encryptionClass);
                }
                SdlsSecurityAssociationFactory saImpl = maybeSaImpl.get().get();

                maybeSdlsTc = saImpl.create(null, "TC", spi, argsConfig);
                maybeSdlsTm = saImpl.create(null, "TM", spi, argsConfig);

            } else {
                maybeSdlsTm = null;
                maybeSdlsTc = null;
            }

            TcEncoding tcEncoding = TcEncoding.valueOf(runtimeOptions.tcFrameEncoding.toUpperCase(Locale.ROOT));
            boolean tcFrameCrc = frameCrcEnabled(runtimeOptions.tcFrameErrorDetection, "tcErrorDetection");
            boolean tmFrameCrc = frameCrcEnabled(runtimeOptions.tmFrameErrorDetection, "tmErrorDetection");
            int expectedScid = simulator instanceof PusSimulator ? runtimeOptions.scid : -1;
            UdpTcFrameLink tcFrameLink = new UdpTcFrameLink(simulator, runtimeOptions.tcFramePort, maybeSdlsTc,
                    pktFactory, tcEncoding, tcFrameCrc, runtimeOptions.tcMaxFrameLength, expectedScid);

            UdpUslpFrameLink uslpFrameLink = null;
            if (simulator instanceof ColSimulator colSimulator) {
                if (runtimeOptions.uslpTcFramePort > 0) {
                    uslpFrameLink = new UdpUslpFrameLink(colSimulator, runtimeOptions.uslpTcFramePort);
                    services.add(uslpFrameLink);
                }
            }

            final UdpUslpFrameLink finalUslpFrameLink = uslpFrameLink;
            IntSupplier clcwSupplier = finalUslpFrameLink != null
                    ? finalUslpFrameLink::getClcw
                    : tcFrameLink::getClcw;
            UdpTmFrameLink frameLink = new UdpTmFrameLink(runtimeOptions.scid, runtimeOptions.tmFrameType,
                    runtimeOptions.tmFrameHost, runtimeOptions.tmFramePort, runtimeOptions.tmFrameLength,
                    runtimeOptions.tmFrameFreq,
                    clcwSupplier, maybeSdlsTm, runtimeOptions.tmOcfPresent, tmFrameCrc);

            services.add(tcFrameLink);
            services.add(frameLink);
            simulator.setTmFrameLink(frameLink);
        }

        if (simulator instanceof ColSimulator colSimulator) {
            if (runtimeOptions.perfNp > 0) {
                PerfPacketGenerator ppg = new PerfPacketGenerator(
                        colSimulator,
                        runtimeOptions.perfNp,
                        runtimeOptions.perfPs,
                        runtimeOptions.perfMs,
                        runtimeOptions.perfChangePercent);
                colSimulator.setPerfPacketGenerator(ppg);
                services.add(ppg);
            }
        }
        return services;
    }
}
