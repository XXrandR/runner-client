package com.maximus.runner.application.command;

import com.google.gson.JsonObject;
import com.google.protobuf.Duration;
import com.maximus.runner.*;
import com.maximus.runner.configuration.connectors.ConnectorConfig;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class CommandEngineTest {
    @TempDir Path temporary;
    private CommandEngine engine;
    @AfterEach void close() { if (engine != null) engine.close(); }
    ConnectorConfig config(int workers, int queue) throws Exception {
        JsonObject object = new JsonObject(); object.addProperty("workers", workers); object.addProperty("queueCapacity", queue);
        return new ConnectorConfig(object, temporary);
    }
    Command command(String id) { return Command.newBuilder().setCommandId(id).setType("test").setGeneric(GenericCommand.getDefaultInstance()).build(); }
    CommandEngine engine(CommandExecutor executor, int queue) throws Exception {
        CommandRegistry registry = new CommandRegistry().register("test", Command.BodyCase.GENERIC, executor);
        return engine = new CommandEngine(registry, config(1, queue));
    }
    static final class Results implements java.util.function.Consumer<CommandResult> {
        final List<CommandResult> values = new CopyOnWriteArrayList<>(); final CountDownLatch finished = new CountDownLatch(1);
        @Override public void accept(CommandResult result) { values.add(result); if (result.getFinal()) finished.countDown(); }
        CommandResult terminal() throws Exception { assertTrue(finished.await(8, TimeUnit.SECONDS)); return values.stream().filter(CommandResult::getFinal).findFirst().orElseThrow(); }
    }
    @Test void emitsOrderedResultsOffCallerThread() throws Exception {
        Thread caller = Thread.currentThread();
        engine((command, context) -> { assertNotSame(caller, Thread.currentThread()); return ResultValues.generic(Map.of("ok", true)); }, 1);
        Results results = new Results(); engine.submit(command("one"), results);
        assertEquals(CommandResultStatus.SUCCEEDED, results.terminal().getStatus());
        assertEquals(List.of(CommandResultStatus.ACCEPTED, CommandResultStatus.RUNNING, CommandResultStatus.SUCCEEDED), results.values.stream().map(CommandResult::getStatus).toList());
        assertEquals(List.of(0L, 1L, 2L), results.values.stream().map(CommandResult::getSequence).toList());
    }
    @Test void rejectsUnknownActionAndWrongBody() throws Exception {
        engine((command, context) -> fail("Must not execute"), 1);
        Results unknown = new Results(); engine.submit(command("unknown").toBuilder().setType("absent").build(), unknown);
        assertEquals(CommandResultStatus.REJECTED, unknown.terminal().getStatus());
        Results body = new Results(); engine.submit(command("body").toBuilder().setSsh(SshRequest.getDefaultInstance()).build(), body);
        assertEquals(CommandResultStatus.REJECTED, body.terminal().getStatus());
    }
    @Test void duplicateDoesNotExecuteAgain() throws Exception {
        AtomicInteger executions = new AtomicInteger(); engine((command, context) -> { executions.incrementAndGet(); return CommandResult.newBuilder(); }, 1);
        Results first = new Results(); Command command = command("same"); engine.submit(command, first); first.terminal();
        Results repeat = new Results(); engine.submit(command, repeat); assertEquals(CommandResultStatus.SUCCEEDED, repeat.terminal().getStatus());
        assertEquals(1, executions.get());
        Results conflict = new Results(); engine.submit(command.toBuilder().setPayload("different").build(), conflict);
        assertEquals(CommandResultStatus.REJECTED, conflict.terminal().getStatus()); assertEquals(1, executions.get());
    }
    @Test void cancelHasExactlyOneTerminalResultAndClosesResources() throws Exception {
        CountDownLatch started = new CountDownLatch(1), closed = new CountDownLatch(1);
        engine((command, context) -> { context.track(closed::countDown); started.countDown(); Thread.sleep(10_000); return CommandResult.newBuilder(); }, 1);
        Results target = new Results(); engine.submit(command("target"), target); assertTrue(started.await(5, TimeUnit.SECONDS));
        Results cancel = new Results(); engine.submit(Command.newBuilder().setCommandId("cancel").setType("command.cancel")
                .setCancel(CancelCommand.newBuilder().setTargetCommandId("target")).build(), cancel);
        assertEquals(CommandResultStatus.CANCELLED, target.terminal().getStatus()); assertEquals(CommandResultStatus.SUCCEEDED, cancel.terminal().getStatus());
        assertTrue(closed.await(5, TimeUnit.SECONDS)); assertEquals(1, target.values.stream().filter(CommandResult::getFinal).count());
    }
    @Test void deadlineTerminatesJobOnce() throws Exception {
        engine((command, context) -> { Thread.sleep(10_000); return CommandResult.newBuilder(); }, 1);
        Results results = new Results(); engine.submit(command("timeout").toBuilder().setTimeout(Duration.newBuilder().setNanos(150_000_000)).build(), results);
        assertEquals(CommandResultStatus.TIMED_OUT, results.terminal().getStatus()); assertEquals(1, results.values.stream().filter(CommandResult::getFinal).count());
    }
    @Test void queueIsBounded() throws Exception {
        CountDownLatch start = new CountDownLatch(1), release = new CountDownLatch(1);
        engine((command, context) -> { start.countDown(); release.await(); return CommandResult.newBuilder(); }, 1);
        Results first = new Results(); engine.submit(command("first"), first); assertTrue(start.await(5, TimeUnit.SECONDS));
        Results second = new Results(); engine.submit(command("second"), second);
        Results full = new Results(); engine.submit(command("full"), full); assertEquals(CommandResultStatus.REJECTED, full.terminal().getStatus());
        release.countDown(); first.terminal(); second.terminal();
    }
    @Test void priorityOrdersWaitingJobs() throws Exception {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1); List<String> order = new CopyOnWriteArrayList<>();
        engine((command, context) -> { if (command.getCommandId().equals("block")) { started.countDown(); release.await(); } order.add(command.getCommandId()); return CommandResult.newBuilder(); }, 3);
        Results block = new Results(); engine.submit(command("block"), block); assertTrue(started.await(5, TimeUnit.SECONDS));
        Results low = new Results(), high = new Results(); engine.submit(command("low").toBuilder().setPriority(CommandPriority.LOW).build(), low);
        engine.submit(command("high").toBuilder().setPriority(CommandPriority.HIGH).build(), high); release.countDown(); block.terminal(); high.terminal(); low.terminal();
        assertEquals(List.of("block", "high", "low"), order);
    }
    @Test void exceptionsAreRedactedAndDoNotStopOtherJobs() throws Exception {
        engine((command, context) -> { if (command.getCommandId().equals("fail")) throw new java.io.IOException("password-secret"); return CommandResult.newBuilder(); }, 1);
        Results failure = new Results(); engine.submit(command("fail"), failure); assertEquals(CommandResultStatus.FAILED, failure.terminal().getStatus());
        assertFalse(failure.terminal().getError().contains("password-secret"));
        Results success = new Results(); engine.submit(command("ok"), success); assertEquals(CommandResultStatus.SUCCEEDED, success.terminal().getStatus());
    }
    @Test void limitsResultSize() throws Exception {
        engine((command, context) -> CommandResult.newBuilder().setPayload("x".repeat(1_100_000)), 1);
        Results results = new Results(); engine.submit(command("large"), results); assertEquals(CommandResultStatus.FAILED, results.terminal().getStatus());
        assertTrue(results.terminal().getSerializedSize() < 1024);
    }
    @Test void rejectsInvalidTimeoutAndPriority() throws Exception {
        engine((command, context) -> fail("Must not execute"), 1);
        Results results = new Results(); engine.submit(command("invalid").toBuilder().setTimeout(Duration.newBuilder().setSeconds(-1)).build(), results);
        assertEquals(CommandResultStatus.REJECTED, results.terminal().getStatus());
        Results priority = new Results(); engine.submit(command("priority").toBuilder().setPriorityValue(99).build(), priority);
        assertEquals(CommandResultStatus.REJECTED, priority.terminal().getStatus());
    }

    @Test void runsIndependentCommandsTogetherAndKeepsWorkerLimit() throws Exception {
        CountDownLatch started = new CountDownLatch(3), release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger(), peak = new AtomicInteger();
        CommandRegistry registry = new CommandRegistry().register("test", Command.BodyCase.GENERIC, (command, context) -> {
            int count = active.incrementAndGet(); peak.accumulateAndGet(count, Math::max); started.countDown();
            try { release.await(); return CommandResult.newBuilder(); }
            finally { active.decrementAndGet(); }
        });
        engine = new CommandEngine(registry, config(3, 2));
        List<Results> results = new ArrayList<>();
        try {
            for (int i = 0; i < 4; i++) { Results sink = new Results(); results.add(sink); engine.submit(command("parallel-" + i), sink); }
            assertTrue(started.await(5, TimeUnit.SECONDS), "Three workers must enter before any is released");
            assertEquals(3, active.get());
            assertTrue(results.get(3).values.stream().noneMatch(r -> r.getStatus() == CommandResultStatus.RUNNING));
        } finally { release.countDown(); }
        for (Results result : results) assertEquals(CommandResultStatus.SUCCEEDED, result.terminal().getStatus());
        assertEquals(3, peak.get());
    }

    @Test void failingBranchDoesNotStopAnotherRunningBranch() throws Exception {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        CommandRegistry registry = new CommandRegistry().register("test", Command.BodyCase.GENERIC, (command, context) -> {
            if (command.getCommandId().equals("failure")) throw new java.io.IOException("test failure");
            started.countDown(); release.await(); return CommandResult.newBuilder();
        });
        engine = new CommandEngine(registry, config(2, 1));
        Results slow = new Results(), failure = new Results();
        try {
            engine.submit(command("slow"), slow); assertTrue(started.await(5, TimeUnit.SECONDS));
            engine.submit(command("failure"), failure);
            assertEquals(CommandResultStatus.FAILED, failure.terminal().getStatus());
            assertEquals(1, slow.finished.getCount(), "Failure must not finish the other branch");
        } finally { release.countDown(); }
        assertEquals(CommandResultStatus.SUCCEEDED, slow.terminal().getStatus());
    }

    @Test void runningCancellationKeepsCapacityUntilConnectorActuallyExits() throws Exception {
        keepsCapacityAfterStop(false);
    }

    @Test void runningTimeoutKeepsCapacityUntilConnectorActuallyExits() throws Exception {
        keepsCapacityAfterStop(true);
    }

    @Test void cancellingQueuedCommandFreesWaitingSlotAndLeavesRunningCommandAlone() throws Exception {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1); List<String> executed = new CopyOnWriteArrayList<>();
        engine((command, context) -> {
            executed.add(command.getCommandId());
            if (command.getCommandId().equals("block")) { started.countDown(); release.await(); }
            return CommandResult.newBuilder();
        }, 1);
        Results block = new Results(), waiting = new Results(), replacement = new Results();
        try {
            engine.submit(command("block"), block); assertTrue(started.await(5, TimeUnit.SECONDS));
            engine.submit(command("waiting"), waiting);
            Results cancel = new Results(); engine.submit(Command.newBuilder().setCommandId("cancel-waiting").setType("command.cancel")
                    .setCancel(CancelCommand.newBuilder().setTargetCommandId("waiting")).build(), cancel);
            assertEquals(CommandResultStatus.SUCCEEDED, cancel.terminal().getStatus());
            assertEquals(CommandResultStatus.CANCELLED, waiting.terminal().getStatus());
            engine.submit(command("replacement"), replacement);
            Results overflow = new Results(); engine.submit(command("overflow"), overflow);
            assertEquals(CommandResultStatus.REJECTED, overflow.terminal().getStatus());
            assertEquals(1, block.finished.getCount(), "Cancelling a queued command must leave the running one alone");
        } finally { release.countDown(); }
        assertEquals(CommandResultStatus.SUCCEEDED, block.terminal().getStatus());
        assertEquals(CommandResultStatus.SUCCEEDED, replacement.terminal().getStatus());
        assertEquals(List.of("block", "replacement"), executed);
    }

    private void keepsCapacityAfterStop(boolean timeout) throws Exception {
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        engine((command, context) -> {
            if (command.getCommandId().equals("stuck")) {
                started.countDown();
                // A driver may take time to honour interruption. The slot is still physically busy.
                while (release.getCount() > 0) { try { release.await(); } catch (InterruptedException ignored) { } }
            }
            return CommandResult.newBuilder();
        }, 1);
        Results stuck = new Results(), waiting = new Results(), overflow = new Results();
        try {
            Command blocked = command("stuck");
            if (timeout) blocked = blocked.toBuilder().setTimeout(Duration.newBuilder().setNanos(250_000_000)).build();
            engine.submit(blocked, stuck); assertTrue(started.await(5, TimeUnit.SECONDS));
            if (!timeout) {
                Results cancel = new Results();
                engine.submit(Command.newBuilder().setCommandId("stop-stuck").setType("command.cancel")
                        .setCancel(CancelCommand.newBuilder().setTargetCommandId("stuck")).build(), cancel);
                cancel.terminal();
            }
            assertEquals(timeout ? CommandResultStatus.TIMED_OUT : CommandResultStatus.CANCELLED, stuck.terminal().getStatus());
            engine.submit(command("waiting"), waiting); engine.submit(command("overflow"), overflow);
            assertEquals(CommandResultStatus.REJECTED, overflow.terminal().getStatus(), "The still-running connector must retain its capacity slot");
        } finally { release.countDown(); }
        assertEquals(CommandResultStatus.SUCCEEDED, waiting.terminal().getStatus());
        assertEquals(1, stuck.values.stream().filter(CommandResult::getFinal).count());
    }
}
