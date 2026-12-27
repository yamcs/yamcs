package org.yamcs.commanding;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledThreadPoolExecutor;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.yamcs.ContainerExtractionResult;
import org.yamcs.Processor;
import org.yamcs.cmdhistory.Attribute;
import org.yamcs.cmdhistory.CommandHistoryPublisher;
import org.yamcs.cmdhistory.CommandHistoryRequestManager;
import org.yamcs.container.ContainerConsumer;
import org.yamcs.container.ContainerRequestManager;
import org.yamcs.mdb.ContainerProcessingResult;
import org.yamcs.protobuf.Commanding.CommandId;
import org.yamcs.utils.ValueUtility;
import org.yamcs.xtce.CheckWindow;
import org.yamcs.xtce.CheckWindow.TimeWindowIsRelativeToType;
import org.yamcs.xtce.CommandVerifier;
import org.yamcs.xtce.CommandVerifier.TerminationAction;
import org.yamcs.xtce.MetaCommand;
import org.yamcs.xtce.SequenceContainer;

/**
 * Checks that the verification finishes, such that the command is removed from the active commands.
 */
public class CommandVerificationHandlerTest {
    ScheduledThreadPoolExecutor timer;
    CommandingManager commandingManager;
    ContainerRequestManager containerRequestManager;
    ActiveCommand activeCommand;
    MetaCommand metaCommand;
    CommandVerificationHandler handler;

    @BeforeEach
    public void before() {
        timer = new ScheduledThreadPoolExecutor(1);
        var processor = mock(Processor.class);
        when(processor.getInstance()).thenReturn("test");
        when(processor.getTimer()).thenReturn(timer);
        when(processor.getCommandHistoryPublisher()).thenReturn(mock(CommandHistoryPublisher.class));
        when(processor.getCommandHistoryManager()).thenReturn(mock(CommandHistoryRequestManager.class));
        containerRequestManager = mock(ContainerRequestManager.class);
        when(processor.getContainerRequestManager()).thenReturn(containerRequestManager);
        commandingManager = mock(CommandingManager.class);
        when(commandingManager.getProcessor()).thenReturn(processor);

        metaCommand = new MetaCommand("cmd");
        activeCommand = mock(ActiveCommand.class);
        when(activeCommand.getMetaCommand()).thenReturn(metaCommand);
        when(activeCommand.getVerifierOverride()).thenReturn(Map.of());
        when(activeCommand.getCommandId()).thenReturn(CommandId.newBuilder().setCommandName("/cmd").setOrigin("test")
                .setSequenceNumber(1).setGenerationTime(0).build());
        handler = new CommandVerificationHandler(commandingManager, activeCommand);
    }

    @AfterEach
    public void after() {
        timer.shutdownNow();
    }

    @Test
    public void testCompletedBySomethingElse() {
        addVerifier("Accepted", 10_000, TimeWindowIsRelativeToType.COMMAND_RELEASE);
        addVerifier("Complete", 10_000, TimeWindowIsRelativeToType.LAST_VERIFIER);
        handler.start();
        verifyNotFinished();

        handler.updatedCommand(activeCommand.getCommandId(), 0,
                List.of(new Attribute(CommandHistoryPublisher.CommandComplete_KEY + "_Status",
                        ValueUtility.getStringValue("NOK"))));
        verifyFinished();
    }

    @Test
    public void testVerifiersDisabled() {
        addVerifier("Complete", 10_000, TimeWindowIsRelativeToType.COMMAND_RELEASE);
        when(activeCommand.disableCommandVerifiers()).thenReturn(true);
        handler.start();
        verifyFinished();
    }

    @Test
    public void testTimeoutWithoutAction() {
        // the second verifier cannot start anymore
        addVerifier("Accepted", 100, TimeWindowIsRelativeToType.COMMAND_RELEASE);
        addVerifier("Complete", 100, TimeWindowIsRelativeToType.LAST_VERIFIER);
        handler.start();
        verifyNotFinished();
        verify(commandingManager, timeout(5000)).verificatonFinished(activeCommand);
    }

    @Test
    public void testSuccessWithoutAction() {
        var accepted = addVerifier("Accepted", 10_000, TimeWindowIsRelativeToType.COMMAND_RELEASE);
        handler.start();
        verifyNotFinished();
        succeed(accepted);
        verifyFinished();
    }

    @Test
    public void testChainedVerifiers() {
        var accepted = addVerifier("Accepted", 10_000, TimeWindowIsRelativeToType.COMMAND_RELEASE);
        var complete = addVerifier("Complete", 10_000, TimeWindowIsRelativeToType.LAST_VERIFIER);
        complete.setOnSuccess(TerminationAction.SUCCESS);
        handler.start();
        succeed(accepted);
        // the second verifier is running now
        verifyNotFinished();
        succeed(complete);
        verifyFinished();
    }

    private CommandVerifier addVerifier(String stage, long timeToStop, TimeWindowIsRelativeToType relativeTo) {
        var verifier = new CommandVerifier(CommandVerifier.Type.CONTAINER, stage,
                new CheckWindow(-1, timeToStop, relativeTo));
        verifier.setContainerRef(new SequenceContainer(stage));
        metaCommand.addVerifier(verifier);
        return verifier;
    }

    private void succeed(CommandVerifier verifier) {
        var container = verifier.getContainerRef();
        var consumer = ArgumentCaptor.forClass(ContainerConsumer.class);
        verify(containerRequestManager).subscribe(consumer.capture(), eq(container));
        consumer.getValue().processContainer(mock(ContainerProcessingResult.class),
                new ContainerExtractionResult(container, new byte[0], 0, 0, 0, 0, 0, false));
    }

    private void verifyNotFinished() {
        verify(commandingManager, never()).verificatonFinished(activeCommand);
    }

    private void verifyFinished() {
        verify(commandingManager).verificatonFinished(activeCommand);
    }
}
