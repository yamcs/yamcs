package org.yamcs.commanding;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.yamcs.ConfigurationException;
import org.yamcs.Processor;
import org.yamcs.algorithms.AlgorithmExecutionContext;
import org.yamcs.algorithms.AlgorithmManager;
import org.yamcs.cmdhistory.Attribute;
import org.yamcs.cmdhistory.CommandHistoryConsumer;
import org.yamcs.cmdhistory.CommandHistoryPublisher;
import org.yamcs.cmdhistory.CommandHistoryPublisher.AckStatus;
import org.yamcs.commanding.Verifier.State;
import org.yamcs.logging.Log;
import org.yamcs.parameter.ParameterValue;
import org.yamcs.parameter.Value;
import org.yamcs.protobuf.Commanding.CommandId;
import org.yamcs.protobuf.Commanding.VerifierConfig;
import org.yamcs.utils.StringConverter;
import org.yamcs.xtce.Argument;
import org.yamcs.xtce.CheckWindow;
import org.yamcs.xtce.CheckWindow.TimeWindowIsRelativeToType;
import org.yamcs.xtce.CommandVerifier;
import org.yamcs.xtce.CommandVerifier.TerminationAction;
import org.yamcs.xtce.MetaCommand;

/**
 * This class implements the (post transmission) command verification.
 * <p>
 * There is one handler for all the verifiers of a command.
 * <p>
 * This handler collects all command attributes, command arguments and command history events and transforms them to
 * parameters to be given to the verifiers when they run.
 *
 */
public class CommandVerificationHandler implements CommandHistoryConsumer {
    final Processor processor;
    final ActiveCommand activeCommand;
    final ScheduledThreadPoolExecutor timer;
    final Map<Argument, ArgumentValue> cmdArguments;
    final CommandingManager commandingManager;
    private final Log log;
    private final List<Verifier> verifiers = Collections.synchronizedList(new ArrayList<>());
    AlgorithmExecutionContext algorithmCtx;
    // true once start() has created all verifiers
    private volatile boolean started;
    private final AtomicBoolean stopped = new AtomicBoolean();

    public CommandVerificationHandler(CommandingManager commandingManager, ActiveCommand pc) {
        this.commandingManager = commandingManager;
        this.processor = commandingManager.getProcessor();
        this.activeCommand = pc;
        this.timer = processor.getTimer();
        log = new Log(this.getClass(), processor.getInstance());
        this.cmdArguments = activeCommand.getArguments();
    }

    public void start() {
        MetaCommand cmd = activeCommand.getMetaCommand();
        List<CommandVerifier> cmdVerifiers = new ArrayList<>();
        collectCmdVerifiers(cmd, cmdVerifiers, activeCommand.getVerifierOverride());

        if (activeCommand.disableCommandVerifiers()) {
            log.debug("All verifiers are disabled");
            CommandHistoryPublisher cmdHistPublisher = processor.getCommandHistoryPublisher();
            cmdVerifiers.forEach(cv -> cmdHistPublisher.publishAck(activeCommand.getCommandId(), getHistKey(cv),
                    processor.getCurrentTime(), AckStatus.DISABLED));
            stop();
            return;
        }

        Verifier prevVerifier = null;

        try {
            processor.getCommandHistoryManager().subscribeCommand(activeCommand.getCommandId(), this);
        } catch (InvalidCommandId e) {
            log.error("Got invalidCommand id while subscribing for command history", e);
        }

        for (CommandVerifier cv : cmdVerifiers) {
            Verifier verifier;

            switch (cv.getType()) {
            case ALGORITHM:
                if (algorithmCtx == null) {
                    createAlgorithmContext();
                }
                verifier = new AlgorithmVerifier(this, cv);
                break;
            case CONTAINER:
                verifier = new ContainerVerifier(this, cv, cv.getContainerRef());
                break;
            case MATCH_CRITERIA:
                verifier = new MatchCriteriaVerifier(this, cv);
                break;
            case PARAMETER_VALUE_CHANGE:
                verifier = new ValueChangeVerifier(this, cv);
                  break;
              default:
                  throw new IllegalStateException("Command verifier of type " + cv.getType() + " not implemented");
            }

            CheckWindow checkWindow = cv.getCheckWindow();
            boolean scheduleNow = true;

            if (checkWindow.getTimeWindowIsRelativeTo() == TimeWindowIsRelativeToType.LAST_VERIFIER) {
                if (prevVerifier != null) {
                    prevVerifier.nextVerifier = verifier;
                    scheduleNow = false;
                }
            }
            verifiers.add(verifier);
            if (scheduleNow) {
                scheduleVerifier(verifier, checkWindow.getTimeToStartChecking(), checkWindow.getTimeToStopChecking());
            } else {
                log.debug("Not scheduling {} because it depends on the {}", cv, prevVerifier.getStage());
            }
            prevVerifier = verifier;
        }
        started = true;
        stopIfNothingPending();
    }

    /**
     * collects all the required command verifiers from this command and its parents, taking care not to add two
     * verifiers for the same stage
     */
    private void collectCmdVerifiers(MetaCommand cmd, List<CommandVerifier> cmdVerifiers,
                                     Map<String, VerifierConfig> verifierOverride) {
        CommandHistoryPublisher cmdHistPublisher = processor.getCommandHistoryPublisher();
        MetaCommand basecmd = cmd.getBaseMetaCommand();
        if (basecmd != null) {
            collectCmdVerifiers(basecmd, cmdVerifiers, verifierOverride);
        }

        for (CommandVerifier cv : cmd.getCommandVerifiers(false)) {
            // A verifier may not be applicable to a command. E.g. a Scheduled verifier may be defined in the MDB,
            // but is only applicable if the command was an on-board scheduling command, e.g. PUS ST[11]/ST[22].
            if (!isApplicable(cv)) {
                log.debug("Not using verifier {} because the command has none of the required attributes {}",
                        cv.getStage(), cv.getRequiredAttributes());
                continue;
            }
            boolean found = false;
            for (CommandVerifier existingv : cmdVerifiers) {
                if (existingv.getStage().equals(cv.getStage())) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                VerifierConfig extraOptions = verifierOverride.get(cv.getStage());
                if (extraOptions == null) {
                    cmdVerifiers.add(cv);
                } else {
                    if (extraOptions.getDisable()) {
                        cmdHistPublisher.publishAck(activeCommand.getCommandId(), getHistKey(cv),
                                processor.getCurrentTime(), AckStatus.DISABLED);
                        log.debug("skipping verifier {}", cv.getStage());
                        continue;
                    }
                    cmdVerifiers.add(overrideVerifier(cv, extraOptions));
                }
            }
        }

    }

    /**
     * A verifier with required attributes only applies to commands having at least one of them. E.g. if a command does
     * not have onboard scheduling attributes, the Scheduled verifier should not be used.
     */
    private boolean isApplicable(CommandVerifier cv) {
        var required = cv.getRequiredAttributes();
        if (required.isEmpty()) {
            return true;
        }
        PreparedCommand pc = activeCommand.getPreparedCommand();
        return required.stream().anyMatch(name -> pc.getAttribute(name) != null);
    }

    private CommandVerifier overrideVerifier(CommandVerifier cv, VerifierConfig extraOptions) {
        if (!extraOptions.hasCheckWindow()) { // maybe we should throw an exception here
            return cv;
        }
        VerifierConfig.CheckWindow cw = extraOptions.getCheckWindow();
        CheckWindow cw1 = new CheckWindow(cw.getTimeToStartChecking(), cw.getTimeToStopChecking(),
                cv.getCheckWindow().getTimeWindowIsRelativeTo());
        CommandVerifier cv1 = new CommandVerifier(cv);
        cv1.setCheckWindow(cw1);
        log.debug("Replacing verifier {} with {}", cv, cv1);
        return cv1;
    }

    private void createAlgorithmContext() {
        AlgorithmManager algMgr = processor.getParameterProcessorManager().getParameterProvider(AlgorithmManager.class);
        if (algMgr == null) {
            String msg = "Algorithm manager not configured for this processor, cannot run command verification based " +
                    "on algorithms";
            log.error(msg);
            throw new ConfigurationException(msg);
        }

        algorithmCtx = algMgr.createContext(activeCommand.getCmdName());
    }

    private void scheduleVerifier(final Verifier verifier, long windowStart, long windowStop) {
        CommandHistoryPublisher cmdHistPublisher = processor.getCommandHistoryPublisher();
        String histKey = getHistKey(verifier.cv);

        if (windowStart > 0) {
            timer.schedule(() -> {
                if (verifier.state == State.NEW) {
                    cmdHistPublisher.publishAck(activeCommand.getCommandId(), histKey, processor.getCurrentTime(),
                            AckStatus.PENDING);
                    startVerifier(verifier);
                }
            }, windowStart, TimeUnit.MILLISECONDS);

            cmdHistPublisher.publishAck(activeCommand.getCommandId(), histKey, processor.getCurrentTime(),
                    AckStatus.SCHEDULED);
        } else {
            cmdHistPublisher.publishAck(activeCommand.getCommandId(), histKey, processor.getCurrentTime(),
                    AckStatus.PENDING);
            verifier.start();
        }

        if (windowStop <= 0) {
            throw new IllegalArgumentException("The window stop has to be greater than 0");
        }

        timer.schedule(() -> {
            verifier.timeout();
        }, windowStop, TimeUnit.MILLISECONDS);
    }

    private void startVerifier(Verifier verifier) {
        log.debug("Command {} starting verifier: {}", StringConverter.toString(activeCommand.getCommandId()),
                verifier.cv);
        verifier.start();

    }

    String getHistKey(CommandVerifier cv) {
        return CommandHistoryPublisher.Verifier_KEY_PREFIX + "_" + cv.getStage();
    }

    void onVerifierFinished(Verifier v) {
        onVerifierFinished(v, null, null);
    }

    void onVerifierFinished(Verifier v, String failureReason, ParameterValue returnPv) {
        Verifier.State state = v.getState();
        log.debug("Command {} verifier finished: {} result: {}",
                StringConverter.toString(activeCommand.getCommandId()), v.cv, state);
        CommandVerifier cv = v.cv;
        CommandHistoryPublisher cmdHistPublisher = processor.getCommandHistoryPublisher();
        String histKey = CommandHistoryPublisher.Verifier_KEY_PREFIX + "_" + cv.getStage();
        cmdHistPublisher.publishAck(activeCommand.getCommandId(), histKey, processor.getCurrentTime(),
                getAckState(v.state), failureReason, returnPv);
        TerminationAction ta = null;
        switch (state) {
        case OK:
            ta = cv.getOnSuccess();
            break;
        case NOK:
            ta = cv.getOnFail();
            break;
        case TIMEOUT:
            ta = cv.getOnTimeout();
            break;
        case CANCELLED:
        case SKIPPED:
            // a skipped verifier does not apply to this command instance: it can neither complete nor fail it,
            // regardless of the onSuccess/onFail/onTimeout configured for this stage
            break;
        default:
            log.error("Illegal state onVerifierFinished called with state: {}", state);
        }
        // Sometimes if a verifier succeeds, other verifiers should be skipped. For example, for PUS ST[11]/ST[22]
        // on-board scheduling commands, the verifiers Accepted/Started/etc. do not make sense.
        if (state == State.OK && cv.isSkipOthersOnSuccess()) {
            // has to happen before the command is completed below, otherwise the remaining verifiers get cancelled
            skipOtherVerifiers(v);
        }
        if (ta == TerminationAction.SUCCESS) {
            cmdHistPublisher.publishAck(activeCommand.getCommandId(), CommandHistoryPublisher.CommandComplete_KEY,
                    processor.getCurrentTime(), AckStatus.OK, null, returnPv);
            stop();
        } else if (ta == TerminationAction.FAIL) {

            if (failureReason == null && returnPv != null) {
                Value engvalue = returnPv.getEngValue();
                if (engvalue != null) {
                    failureReason = "Verifier " + cv.getStage() + " return: " + engvalue;
                }
            }

            if (failureReason == null) {
                failureReason = "Verifier " + cv.getStage() + " result: " + state;
            }
            cmdHistPublisher.commandFailed(activeCommand.getCommandId(), processor.getCurrentTime(), failureReason);
            stop();
        }

        if (v.nextVerifier != null && (state == State.OK)) {
            CheckWindow cw = v.nextVerifier.cv.getCheckWindow();
            scheduleVerifier(v.nextVerifier, cw.getTimeToStartChecking(), cw.getTimeToStopChecking());
        }
        stopIfNothingPending();
    }

    /**
     * Stops the verification when no verifier is running or can still start, whether or not one of them has completed
     * the command.
     */
    private void stopIfNothingPending() {
        if (!started) {
            return;
        }
        synchronized (verifiers) {
            Verifier prev = null;
            for (Verifier v : verifiers) {
                // a verifier that waits for the previous one only starts if that one succeeds
                boolean canStart = prev == null || prev.nextVerifier != v || prev.state == State.OK;
                if (v.state == State.RUNNING || (v.state == State.NEW && canStart)) {
                    return;
                }
                prev = v;
            }
        }
        stop();
    }

    private void skipOtherVerifiers(Verifier finished) {
        List<Verifier> others;
        synchronized (verifiers) {
            others = new ArrayList<>(verifiers);
        }
        for (Verifier other : others) {
            if (other != finished) {
                other.skipped("Skipped because verifier " + finished.cv.getStage() + " succeeded");
            }
        }
    }

    private AckStatus getAckState(State state) {
        switch (state) {
        case NEW:
        case RUNNING:
            return AckStatus.PENDING;
        case NOK:
            return AckStatus.NOK;
        case OK:
            return AckStatus.OK;
        case TIMEOUT:
            return AckStatus.TIMEOUT;
        case CANCELLED:
            return AckStatus.CANCELLED;
        case DISABLED:
            return AckStatus.DISABLED;
        case SKIPPED:
            return AckStatus.NA;
        default:
            throw new IllegalArgumentException("Unknown state " + state);
        }
    }

    private void stop() {
        if (!stopped.compareAndSet(false, true)) {
            return;
        }
        log.debug("{} command verification finished", activeCommand);
        processor.getCommandHistoryManager().unsubscribeCommand(activeCommand.getCommandId(), this);
        commandingManager.verificatonFinished(activeCommand);
        if (algorithmCtx != null) {
            AlgorithmManager algMgr = processor.getParameterProcessorManager()
                    .getParameterProvider(AlgorithmManager.class);
            algMgr.removeContext(algorithmCtx);
        }
    }

    public Processor getProcessor() {
        return processor;
    }

    public AlgorithmExecutionContext getAlgorithmExecutionContext() {
        return algorithmCtx;
    }

    public ActiveCommand getActiveCommand() {
        return activeCommand;
    }

    public AlgorithmManager getAlgorithmManager() {
        return processor.getParameterProcessorManager().getParameterProvider(AlgorithmManager.class);
    }

    @Override
    public void updatedCommand(CommandId cmdId, long time, List<Attribute> attrs) {
        for (Attribute attr : attrs) {
            if (attr.getKey().equals(CommandHistoryPublisher.CommandComplete_KEY + "_Status")) {
                log.trace("Command completed, canceling all pending verifiers");
                for (Verifier v : verifiers) {
                    v.cancel();
                }
            }
        }
    }

    @Override
    public void addedCommand(PreparedCommand pc) {
        // this will not be called because we subscribe to only one command
    }

}
