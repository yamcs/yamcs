package org.yamcs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

public class ProcessRunnerTest {

    @BeforeAll
    public static void setupConfig() {
        YConfiguration.setupTest(null);
    }

    /**
     * Stopping the service closes the output stream of the process while the gobbler thread reads it. That must end
     * the thread quietly, not as an uncaught {@code UncheckedIOException: Stream closed}.
     */
    @Test
    public void stopWhileProcessWritesEndsGobblerQuietly() throws Exception {
        List<Throwable> uncaught = new CopyOnWriteArrayList<>();
        var previousHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> uncaught.add(e));
        try {
            for (int i = 0; i < 5; i++) {
                var runner = new ProcessRunner();
                Map<String, Object> args = Map.of(
                        "command", List.of("yes", "tick"),
                        "logLevel", "TRACE");
                runner.init("test", "runner", runner.getSpec().validate(YConfiguration.wrap(args)));

                runner.startAsync().awaitRunning(5, TimeUnit.SECONDS);
                Thread.sleep(100);
                runner.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);
                joinGobblers();
            }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler);
        }
        assertEquals(List.of(), uncaught);
    }

    private static void joinGobblers() throws InterruptedException {
        for (var thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().equals("ProcessRunner Gobbler")) {
                thread.join(5000);
            }
        }
    }
}
