package com.bizagent.poc.agentscope;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import io.agentscope.core.agent.AgentRun;
import io.agentscope.core.model.ChatResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import com.bizagent.poc.agentscope.ProbeProtocol.Status;

import static com.bizagent.poc.agentscope.ControlledModel.*;
import static com.bizagent.poc.agentscope.FixtureDirectory.*;
import static com.bizagent.poc.agentscope.HarnessPositiveTest.WAIT;
import static org.junit.jupiter.api.Assertions.*;

class HarnessLifecycleTest {

    @TempDir
    Path workspace;

    @Test
    void concurrentSameAliasKeepsDifferentTenantsAndStatesApart() throws Exception {
        var runner = new ProbeRunner(new FixtureDirectory(), workspace, ProbeRunner.DEFAULT_DEADLINE);
        var arrived = new CountDownLatch(2);
        var release = Sinks.<ChatResponse>one();
        var one = gatedInventoryModel(arrived, release);
        var two = gatedInventoryModel(arrived, release);
        var first = runner.start(ALICE, "same-alias", "库存 ONLY_ALPHA", one);
        var second = runner.start(BOB, "same-alias", "库存 ONLY_BETA", two);
        assertTrue(arrived.await(8, TimeUnit.SECONDS));
        assertNotNull(first.stateStore());
        assertNotNull(second.stateStore());
        assertNotSame(first.stateStore(), second.stateStore());
        assertNotEquals(first.context().getUserId(), second.context().getUserId());
        assertNotEquals(first.context().getSessionId(), second.context().getSessionId());
        assertTrue(release.tryEmitValue(requestTools(tool("same-tool-id", INVENTORY, inventoryArgs()))).isSuccess());

        assertEquals(Status.SUCCESS, first.await(WAIT).status());
        assertEquals(Status.SUCCESS, second.await(WAIT).status());
        assertEquals(17, first.result().data().getFirst().availableStock());
        assertEquals(61, second.result().data().getFirst().availableStock());
        assertTrue(one.modelInputs.stream().noneMatch(text -> text.contains("ONLY_BETA")));
        assertTrue(two.modelInputs.stream().noneMatch(text -> text.contains("ONLY_ALPHA")));
        String firstRef = first.result().evidence().getFirst().ref();
        assertTrue(two.toolResults.stream().noneMatch(text -> text.contains(firstRef)));

        assertThrows(ProbeRun.Rejected.class, () -> first.observe(BOB).collectList().block(WAIT));
        var later = HarnessPositiveTest.bothToolsModel();
        var laterRun = runner.start(BOB, "same-alias", "库存 NEW_TURN", later);
        assertEquals(Status.SUCCESS, laterRun.await(WAIT).status());
        assertNotEquals(second.result().evidence().getFirst().ref(), laterRun.result().evidence().getFirst().ref());
        assertTrue(later.modelInputs.stream().noneMatch(text -> text.contains("ONLY_")));
    }

    @Test
    void previousAuthorizedRunReferenceCannotBeReplayedInNewRun() {
        var runner = new ProbeRunner(new FixtureDirectory(), workspace, ProbeRunner.DEFAULT_DEADLINE);
        var previous = runner.start(ALICE, "same-user", "查询库存", HarnessPositiveTest.bothToolsModel());
        var priorResult = previous.await(WAIT);
        assertEquals(Status.SUCCESS, priorResult.status());
        String previousRef = priorResult.evidence().getFirst().ref();

        var forged = new ControlledModel((turn, messages) -> {
            if (turn == 1) {
                return Flux.just(requestTools(tool("fresh-inventory", INVENTORY, inventoryArgs())));
            }
            return Flux.just(answer("{\"evidence\":[\"" + previousRef + "\"]}"));
        });
        var fresh = runner.start(ALICE, "same-user", "再次查询库存", forged);

        var outcome = fresh.await(WAIT);
        assertEquals(Status.INVALID_RESULT, outcome.status());
        assertTrue(outcome.data().isEmpty());
        assertEquals(List.of(INVENTORY), fresh.dispatches());
        assertFalse(fresh.facts().containsKey(previousRef));
    }

    @Test
    void revocationDuringAnInFlightModelCallDeniesToolAndDelivery() throws Exception {
        var directory = new FixtureDirectory();
        var runner = new ProbeRunner(directory, workspace, ProbeRunner.DEFAULT_DEADLINE);
        var began = new CountDownLatch(1);
        var release = Sinks.<ChatResponse>one();
        var model = gatedInventoryModel(began, release);
        var run = runner.start(ALICE, "revoke", "查询库存", model);
        var delivered = new AtomicInteger();
        var originalSubscriber = run.observe(ALICE).doOnNext(event -> delivered.incrementAndGet()).then().toFuture();
        assertTrue(began.await(8, TimeUnit.SECONDS));
        int before = delivered.get();
        directory.revoke(ALICE);
        assertTrue(release.tryEmitValue(requestTools(tool("late", INVENTORY, inventoryArgs()))).isSuccess());

        assertEquals(Status.DENIED, run.await(WAIT).status());
        assertEquals(List.of(), run.dispatches());
        assertTrue(run.result().data().isEmpty());
        assertThrows(ExecutionException.class, () -> originalSubscriber.get(5, TimeUnit.SECONDS));
        assertEquals(before, delivered.get(), "The pre-existing subscription must stop delivery after revocation");
        assertThrows(ProbeRun.Rejected.class, () -> run.observe(ALICE).collectList().block(WAIT));
    }

    @Test
    void cancellationStopsTheActualAgentRunAndYieldsOneTerminal() throws Exception {
        var runner = new ProbeRunner(new FixtureDirectory(), workspace, ProbeRunner.DEFAULT_DEADLINE);
        var began = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var run = runner.start(ALICE, "cancel", "查询库存", neverModel(began, cancelled));
        assertTrue(began.await(8, TimeUnit.SECONDS));
        AgentRun<?> framework = run.framework();
        assertNotNull(framework);

        run.cancel();
        assertEquals(Status.CANCELLED, run.await(WAIT).status());
        assertEquals(AgentRun.Status.CANCELLED, framework.termination().block(WAIT));
        assertTrue(cancelled.await(5, TimeUnit.SECONDS));
        assertEquals(1, run.observe(ALICE).collectList().block(WAIT).stream()
                .filter(event -> event.type() == ProbeProtocol.EventType.TERMINAL).count());
        assertTrue(run.dispatches().isEmpty());
    }

    @Test
    void totalDeadlineCancelsPendingModelAndProvidesTimeoutTerminal() throws Exception {
        assertEquals(Duration.ofSeconds(45), ProbeRunner.DEFAULT_DEADLINE);
        assertThrows(IllegalArgumentException.class,
                () -> new ProbeRunner(new FixtureDirectory(), workspace, Duration.ofSeconds(46)));
        var runner = new ProbeRunner(new FixtureDirectory(), workspace, Duration.ofSeconds(2));
        var began = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var run = runner.start(ALICE, "timeout", "查询库存", neverModel(began, cancelled));

        assertTrue(began.await(6, TimeUnit.SECONDS));
        assertEquals(Status.TIMED_OUT, run.await(WAIT).status());
        assertTrue(cancelled.await(5, TimeUnit.SECONDS));
        assertEquals(Status.TIMED_OUT, run.observe(ALICE).collectList().block(WAIT).getLast().status());
        assertTrue(run.dispatches().isEmpty());
    }

    @Test
    void modelExceptionProducesFailedTerminalWithoutRawError() {
        var runner = new ProbeRunner(new FixtureDirectory(), workspace, ProbeRunner.DEFAULT_DEADLINE);
        var model = new ControlledModel((turn, msgs) -> Flux.error(new IllegalStateException("CONTROLLED_FAILURE")));
        var run = runner.start(ALICE, "exception", "查询库存", model);
        var result = run.await(WAIT);

        assertEquals(Status.FAILED, result.status(), result.summary());
        assertFalse(result.summary().contains("CONTROLLED_FAILURE"));
        assertEquals(Status.FAILED, run.observe(ALICE).collectList().block(WAIT).getLast().status());
        assertTrue(run.dispatches().isEmpty());
    }

    private static ControlledModel gatedInventoryModel(CountDownLatch began, Sinks.One<ChatResponse> response) {
        return new ControlledModel((turn, messages) -> turn == 1 ? Mono.defer(() -> {
            began.countDown();
            return response.asMono();
        }).flux() : Flux.just(answer(selection(messages))));
    }

    private static ControlledModel neverModel(CountDownLatch began, CountDownLatch cancelled) {
        return new ControlledModel((turn, msgs) -> Flux.<ChatResponse>never()
                .doOnSubscribe(subscription -> began.countDown()).doOnCancel(cancelled::countDown));
    }
}
