package com.bizagent.poc.agentscope;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.agentscope.core.agent.AgentRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

import com.bizagent.poc.agentscope.ProbeProtocol.Event;
import com.bizagent.poc.agentscope.ProbeProtocol.EventType;
import com.bizagent.poc.agentscope.ProbeProtocol.SaleState;
import com.bizagent.poc.agentscope.ProbeProtocol.Status;

import static com.bizagent.poc.agentscope.ControlledModel.*;
import static com.bizagent.poc.agentscope.FixtureDirectory.*;
import static org.junit.jupiter.api.Assertions.*;

class HarnessPositiveTest {

    static final Duration WAIT = Duration.ofSeconds(15);

    @TempDir
    Path workspace;

    @Test
    void usesRealToolkitSchemaAndDispatchForTwoReadOnlyFacts() throws Exception {
        var runner = new ProbeRunner(new FixtureDirectory(), workspace, ProbeRunner.DEFAULT_DEADLINE);
        var model = bothToolsModel();
        var run = runner.start(ALICE, "demo", "请核对库存和销售", model);
        var firstObserver = run.observe(ALICE).collectList().toFuture();
        var result = run.await(WAIT);

        assertEquals(Status.SUCCESS, result.status(), result.summary());
        assertEquals(ALL_TOOLS, run.toolkitNames());
        assertEquals(2, model.requests.get());
        assertEquals(ALL_TOOLS, Set.copyOf(run.dispatches()));
        for (var request : model.requestSchemas) {
            assertEquals(ALL_TOOLS, Set.copyOf(request.stream().map(schema -> schema.getName()).toList()));
            request.forEach(schema -> {
                assertTrue(schema.getStrict());
                assertEquals(false, schema.getParameters().get("additionalProperties"));
            });
        }
        var inventory = result.data().stream().filter(fact -> fact.tool().equals(INVENTORY)).findFirst().orElseThrow();
        var sales = result.data().stream().filter(fact -> fact.tool().equals(SALES)).findFirst().orElseThrow();
        assertEquals(17, inventory.availableStock());
        assertEquals(new BigDecimal("1288.30"), sales.grossPaid());
        assertEquals(LocalDate.of(2026, 11, 20), sales.date());
        assertEquals(SaleState.PAID, sales.saleState());
        assertEquals(run.facts().keySet(), Set.copyOf(result.evidence().stream().map(item -> item.ref()).toList()));
        assertTrue(model.toolResults.stream().anyMatch(body -> body.contains("\"grossPaid\":1288.30")));
        assertTrue(model.toolResults.stream().anyMatch(body -> body.contains("\"availableStock\":17")));

        List<Event> actualEvents = firstObserver.get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertNotNull(actualEvents);
        assertEquals(EventType.ACCEPTED, actualEvents.getFirst().type());
        assertEquals(EventType.TERMINAL, actualEvents.getLast().type());
        assertEquals(2, actualEvents.stream().filter(x -> x.type() == EventType.TOOL_STARTED).count());
        assertEquals(2, actualEvents.stream().filter(x -> x.type() == EventType.TOOL_FINISHED).count());
        assertEquals(actualEvents, run.observe(ALICE).collectList().block(WAIT));
        assertEquals(2, model.requests.get(), "A later observer must not start another run");
        assertEquals(AgentRun.Status.COMPLETED, run.frameworkStatus());

        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("lane", "CONTROLLED_MODEL");
        evidence.put("toolkit", run.toolkitNames().stream().sorted().toList());
        evidence.put("schemaArgumentsAtModelStream", model.requestSchemas.stream().map(request ->
                request.stream().map(schema -> Map.of("name", schema.getName(), "strict", schema.getStrict(),
                        "description", schema.getDescription(),
                        "parameters", schema.getParameters())).toList()).toList());
        evidence.put("actualDispatches", run.dispatches());
        evidence.put("actualToolResultJson", model.toolResults.stream().distinct().toList());
        evidence.put("frameworkEvents", run.frameworkEvents());
        evidence.put("applicationEvents", actualEvents);
        evidence.put("result", result);
        Path evidenceDirectory = Path.of(System.getProperty("poc.evidenceDirectory", "target/poc-evidence"));
        Files.createDirectories(evidenceDirectory);
        Files.writeString(evidenceDirectory.resolve("tool-and-event-observation.json"),
                JsonMapper.builder().build().writerWithDefaultPrettyPrinter().writeValueAsString(evidence));
    }

    static ControlledModel bothToolsModel() {
        return new ControlledModel((turn, messages) -> {
            if (turn == 1) {
                boolean inventory = messages.stream().anyMatch(message -> message.getTextContent().contains("库存"));
                boolean sales = messages.stream().anyMatch(message -> message.getTextContent().contains("销售"));
                if (inventory && sales) {
                    return Flux.just(requestTools(tool("inventory-first", INVENTORY, inventoryArgs()),
                            tool("sales-first", SALES, salesArgs())));
                }
                if (inventory) {
                    return Flux.just(requestTools(tool("inventory-first", INVENTORY, inventoryArgs())));
                }
                if (sales) {
                    return Flux.just(requestTools(tool("sales-first", SALES, salesArgs())));
                }
            }
            return Flux.just(answer(selection(messages)));
        });
    }
}
