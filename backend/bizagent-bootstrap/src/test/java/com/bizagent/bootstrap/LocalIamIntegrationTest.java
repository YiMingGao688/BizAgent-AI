package com.bizagent.bootstrap;

import com.bizagent.agent.dto.AgentAnswer.ModelState;
import com.bizagent.agent.harness.BusinessAssistant;
import com.bizagent.business.api.command.ReplenishmentOperations;
import com.bizagent.business.api.query.BusinessQueries;
import com.bizagent.common.telemetry.AiTelemetry;
import com.bizagent.iam.api.IamAuthority;
import com.bizagent.knowledge.api.KnowledgeQueries;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 在独立测试库和真实 HTTP 会话边界验证 IAM。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(named = "BIZAGENT_IAM_TEST_DB_PASSWORD", matches = ".+")
class LocalIamIntegrationTest {

    private static final String EXECUTION = "/api/execution/replenishments";

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry properties) {
        // 库名和账号固定，故障注入仅允许作用于本项目的测试库。
        String port = System.getenv().getOrDefault("BIZAGENT_IAM_TEST_DB_PORT", "33367");
        properties.add("spring.datasource.url", () -> "jdbc:mysql://127.0.0.1:" + port + "/" + isolatedName()
                + "?sslMode=DISABLED&allowPublicKeyRetrieval=true&connectionTimeZone=UTC");
        properties.add("spring.datasource.username", () -> "bizagent_test");
        properties.add("spring.datasource.password", () -> System.getenv("BIZAGENT_IAM_TEST_DB_PASSWORD"));
        properties.add("bizagent.iam.seed-password", LocalIamIntegrationTest::loginPassword);
        properties.add("bizagent.ai.mode", () -> "controlled");
        properties.add("bizagent.ai.fixtures.large", () -> true);
    }

    /** 可用新的专用回归库运行补货用例，保留历史验证库内的模拟单。 */
    private static String isolatedName() {
        String name = System.getenv().getOrDefault("BIZAGENT_IAM_TEST_DB_NAME", "bizagent_iam_test");
        if (!Set.of("bizagent_iam_test", "bizagent_rag_regression").contains(name)) throw new IllegalStateException("Invalid test database");
        return name;
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JsonMapper json;

    @Autowired
    private IamAuthority access;

    @Autowired
    private BusinessQueries queries;

    @Autowired
    private AiTelemetry telemetry;

    @Autowired
    private SlowSseOutput slowSseOutput;

    @MockitoSpyBean
    private BusinessAssistant assistant;

    @MockitoSpyBean
    private KnowledgeQueries knowledge;

    @MockitoSpyBean
    private ReplenishmentOperations replenishment;

    @Test
    void flywayCreatesIamAndBusinessTablesAndSeedsWithBcrypt() {
        assertEquals(isolatedName(), jdbc.queryForObject("SELECT DATABASE()", String.class));
        assertInstanceOf(HikariDataSource.class, dataSource);
        assertEquals(0, jdbc.queryForObject("SELECT TIMESTAMPDIFF(SECOND, UTC_TIMESTAMP(), CURRENT_TIMESTAMP())", Integer.class));
        var tables = jdbc.queryForList("""
                SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()
                """, String.class);
        assertEquals(Set.of("flyway_schema_history", "sys_tenant", "sys_user", "sys_role", "sys_permission",
                        "sys_user_role", "sys_role_permission", "biz_shop", "sys_user_shop", "biz_category", "biz_product",
                        "biz_sku", "biz_order", "biz_order_item", "biz_inventory", "biz_sales_coverage",
                        "agent_conversation", "agent_task", "agent_message", "kb_library", "kb_document",
                        "kb_version", "kb_chunk", "kb_ingest_task", "biz_replenishment_policy", "exec_replenishment_draft",
                        "exec_replenishment_submission", "exec_replenishment_audit", "biz_replenishment_order",
                        "ai_route_policy", "ai_budget_guard", "ai_trace", "ai_trace_stage", "ai_model_usage", "kb_ingest_outbox",
                        "sys_tenant_member", "kb_embedding_batch", "kb_paid_retry_review"),
                Set.copyOf(tables));
        assertEquals(15, jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success = TRUE", Integer.class));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM sys_tenant", Integer.class));
        assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM biz_shop", Integer.class));
        assertEquals(7, jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE password_hash LIKE '$2%'", Integer.class));
    }

    @Test
    void governanceUsesRealCallLedgerAndCorrelatesReconnectedSseWithoutRunningAgain() throws Exception {
        try (var operator = loggedIn("atlas.ops"); var admin = loggedIn("atlas.admin"); var other = loggedIn("boreal.admin")) {
            String id = submit(operator.client(), createConversation(operator.client()), "SKU-A 还有多少库存？");
            var path = taskPath(id) + "/events" + atlasRange();
            var first = get(operator.client(), path);
            assertEquals(id, first.headers().firstValue("X-BizAgent-Trace-Id").orElseThrow());
            assertTrue(eventNames(first.body()).contains("completed"));
            assertTrue(eventNames(get(operator.client(), path + "&after=3").body()).contains("completed"));
            String tracePath = "/api/governance/traces/" + id;
            assertEquals(403, get(operator.client(), tracePath + atlasRange()).statusCode());
            assertEquals(404, get(other.client(), tracePath + "?tenantId=2&shopId=21").statusCode());
            assertEquals(403, get(admin.client(), tracePath + "?tenantId=1&shopId=12").statusCode());
            var trace = read(get(admin.client(), tracePath + atlasRange()), 200);
            var stages = trace.path("stages").valueStream().map(stage -> stage.path("stage").asText()).toList();
            assertTrue(stages.containsAll(List.of("REQUEST", "ROUTE", "MODEL", "TOOL", "EVIDENCE", "GENERATIVE_UI", "RESPONSE", "SSE_DELIVERY")), stages.toString());
            assertEquals(2, trace.path("calls").size());
            assertTrue(trace.path("calls").get(0).path("simulated").asBoolean());
            assertTrue(trace.path("calls").get(0).path("inputTokens").asInt() > 0);
            assertTrue(trace.path("calls").get(0).path("estimatedCost").decimalValue().signum() > 0);
            assertFalse(trace.toString().contains("SKU-A"));
            var overview = "/api/governance/overview" + atlasRange();
            assertEquals(403, get(operator.client(), overview).statusCode());
            assertEquals(0, read(get(admin.client(), overview), 200).path("summary").path("calls").asInt());
            var sampled = read(get(admin.client(), overview + "&simulated=true"), 200);
            assertTrue(sampled.path("summary").path("calls").asInt() >= 2);
            assertEquals("FIXED", sampled.path("policy").path("mode").asText());
        }
    }

    @Test
    void manualSelectionRequiresCsrfAndRoleAndPreservesToolAuthority() throws Exception {
        String path = "/api/governance/policy";
        String manual = "{\"tenantId\":1,\"shopId\":11,\"mode\":\"MANUAL\",\"modelKey\":\"controlled\"}";
        try (var admin = loggedIn("atlas.admin"); var ops = loggedIn("atlas.ops"); var supervisor = loggedIn("atlas.supervisor")) {
            assertEquals(403, admin.client().send(request(path).header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(manual)).build(), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(403, mutation(ops.client(), path, "PUT", manual).statusCode());
            assertEquals(200, mutation(admin.client(), path, "PUT", manual).statusCode());
            try {
                var options = "/api/agent/model-options" + atlasRange();
                assertEquals(0, read(get(ops.client(), options), 200).size());
                assertEquals(2, read(get(supervisor.client(), options), 200).size());
                var payload = json.writeValueAsString(Map.of("tenantId", 1, "shopId", 11, "question", "SKU-A 库存是多少？",
                        "clientRequestId", UUID.randomUUID().toString(), "modelKey", "controlled-large"));
                assertEquals(403, post(ops.client(), createConversation(ops.client()) + "/tasks", payload,
                        "application/json", csrf(ops.client())).statusCode());
                String id = read(post(supervisor.client(), createConversation(supervisor.client()) + "/tasks", payload,
                        "application/json", csrf(supervisor.client())), 202).path("id").asText();
                assertTrue(eventNames(events(supervisor.client(), id, 0)).contains("completed"));
                var reply = task(supervisor.client(), id);
                assertEquals("bizagent-controlled-large", reply.path("model").path("name").asText());
                assertEquals(20, evidence(reply.path("result"), "queryInventory").path("inventory").path("available").asInt());
                var trace = read(get(admin.client(), "/api/governance/traces/" + id + atlasRange()), 200);
                assertEquals(2, trace.path("calls").size());
                assertTrue(trace.path("stages").valueStream().anyMatch(row -> "MANUAL_SELECTION".equals(row.path("reason").asText())));
            } finally {
                jdbc.update("DELETE FROM ai_route_policy WHERE tenant_id=1 AND mode='MANUAL' AND model_key='controlled'");
            }
        }
    }

    @Test
    void budgetReservationSerializesParallelCallsAndRetainsUnknownUsage() throws Exception {
        String testTraceId = UUID.randomUUID().toString();
        var context = new AiTelemetry.Context(testTraceId, testTraceId, 1, 11, null);
        telemetry.begin(context, "TEST", Instant.now());
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var go = new CountDownLatch(1);
            java.util.concurrent.Callable<Boolean> race = () -> {
                go.await();
                try {
                    var ticket = telemetry.reserve(context, AiTelemetry.Kind.CHAT, "controlled", 130_000, 1024);
                    ticket.finish(null, "FAILED", "HTTP_503");
                    return true;
                } catch (AiTelemetry.BudgetExceeded budget) {
                    return false;
                }
            };
            var left = executor.submit(race);
            var right = executor.submit(race);
            go.countDown();
            assertNotEquals(left.get(10, TimeUnit.SECONDS), right.get(10, TimeUnit.SECONDS));
            assertEquals(131_024, jdbc.queryForObject("SELECT charge_tokens FROM ai_model_usage WHERE trace_id=?", Integer.class, testTraceId));
            assertNull(jdbc.queryForObject("SELECT estimated_cost FROM ai_model_usage WHERE trace_id=?", BigDecimal.class, testTraceId));
            assertNull(jdbc.queryForObject("SELECT input_tokens FROM ai_model_usage WHERE trace_id=?", Integer.class, testTraceId));
            assertThrows(AiTelemetry.BudgetExceeded.class, () -> telemetry.reserve(context, AiTelemetry.Kind.CHAT, "controlled", 249_000, 1024));
        } finally {
            jdbc.update("DELETE FROM ai_model_usage WHERE trace_id=?", testTraceId);
            jdbc.update("DELETE FROM ai_trace_stage WHERE trace_id=?", testTraceId);
            jdbc.update("DELETE FROM ai_trace WHERE id=?", testTraceId);
        }
    }

    @Test
    void taskStopsBeforeAnySupplierCallWhenTenantBudgetIsSpent() throws Exception {
        String seed = UUID.randomUUID().toString();
        telemetry.begin(new AiTelemetry.Context(seed, seed, 1, 11, null), "TEST", Instant.now());
        try (var ops = loggedIn("atlas.ops"); var admin = loggedIn("atlas.admin")) {
            jdbc.update("""
                    INSERT INTO ai_model_usage(trace_id,session_id,tenant_id,kind,provider_code,model_id,simulated,charge_tokens,
                        charge_cost,currency,price_version,started_at,usage_day,status)
                    VALUES (?, ?, 1, 'CHAT', 'CONTROLLED', 'fixture-test', TRUE, 12000000,
                        0, 'CNY', 'fixture-v1', NOW(6), DATE(UTC_TIMESTAMP()+INTERVAL 8 HOUR), 'FAILED')
                    """, seed, seed);
            String id = submit(ops.client(), createConversation(ops.client()), "SKU-A 库存是多少？");
            assertEquals("failed", eventNames(events(ops.client(), id, 0)).getLast());
            var stopped = task(ops.client(), id);
            assertEquals("MODEL_BUDGET_EXCEEDED", stopped.path("error").asText());
            assertEquals(0, stopped.path("steps").size());
            assertEquals(0, read(get(admin.client(), "/api/governance/traces/" + id + atlasRange()), 200).path("calls").size());
            assertEquals(200, get(ops.client(), "/api/dashboard?period=7d").statusCode());
        } finally {
            jdbc.update("DELETE FROM ai_model_usage WHERE trace_id=?", seed);
            jdbc.update("DELETE FROM ai_trace WHERE id=?", seed);
        }
    }

    @Test
    void anonymousInterfacesAreProtectedAndLoginRequiresCsrf() throws Exception {
        try (var browser = browser()) {
            assertEquals(401, get(browser.client(), "/api/auth/me").statusCode());
            assertEquals(401, get(browser.client(), "/api/auth/shops").statusCode());
            assertEquals(401, get(browser.client(), "/api/dashboard").statusCode());
            assertEquals(403, login(browser.client(), "atlas.ops", loginPassword(), null).statusCode());
        }
    }

    @Test
    void correctLoginRotatesSessionAndReturnsScopedIdentity() throws Exception {
        try (var browser = browser()) {
            var token = csrf(browser.client());
            String anonymous = browser.sessionCookie();
            assertEquals(204, login(browser.client(), "atlas.ops", loginPassword(), token).statusCode());
            assertNotEquals(anonymous, browser.sessionCookie());
            var me = read(get(browser.client(), "/api/auth/me"), 200);
            assertEquals("atlas.ops", me.path("username").asString());
            assertEquals(1, me.path("tenant").path("id").asInt());
            assertEquals(11, me.path("shop").path("id").asInt());
            assertEquals(1, me.path("tenants").size());
            assertEquals(1, read(get(browser.client(), "/api/auth/shops"), 200).size());
            assertEquals(401, withCookie(anonymous, "/api/auth/me").statusCode());
        }
    }

    @Test
    void wrongPasswordAndUnknownLoginDoNotAuthenticate() throws Exception {
        try (var browser = browser()) {
            assertEquals(401, login(browser.client(), "atlas.ops", "wrong-only-for-tests", csrf(browser.client())).statusCode());
            assertEquals(401, login(browser.client(), "missing.ops", "wrong-only-for-tests", csrf(browser.client())).statusCode());
            assertEquals(401, get(browser.client(), "/api/dashboard").statusCode());
        }
    }

    @Test
    void sameShopCodeDoesNotPermitCrossTenantAndShopTampering() throws Exception {
        try (var atlas = loggedIn("atlas.ops"); var boreal = loggedIn("boreal.ops")) {
            var a = read(get(atlas.client(), "/api/dashboard"), 200);
            var b = read(get(boreal.client(), "/api/dashboard"), 200);
            assertEquals("SIMULATED_DB", a.path("source").asString());
            assertEquals(a.path("shop").path("code").asString(), b.path("shop").path("code").asString());
            assertNotEquals(a.path("shop").path("name").asString(), b.path("shop").path("name").asString());
            assertNotEquals(a.path("metrics").get(0).path("value"), b.path("metrics").get(0).path("value"));
            assertEquals(403, get(atlas.client(), "/api/dashboard?tenantId=2&shopId=21").statusCode());
            assertEquals(403, get(boreal.client(), "/api/dashboard?tenantId=1&shopId=11").statusCode());
            assertEquals(403, get(atlas.client(), "/api/dashboard?shopId=12").statusCode());
            assertEquals(403, selectScope(atlas.client(), 2, 21L, csrf(atlas.client())).statusCode());
            assertEquals(403, selectScope(atlas.client(), 1, 12L, csrf(atlas.client())).statusCode());
            assertEquals(11, read(get(atlas.client(), "/api/auth/me"), 200).path("shop").path("id").asInt());
        }
    }

    @Test
    void crossTenantMembershipEnablesExplicitScopedSwitch() throws Exception {
        try (var browser = loggedIn("shared.ops")) {
            var before = read(get(browser.client(), "/api/auth/me"), 200);
            assertEquals(2, before.path("tenants").size());
            assertEquals(403, selectScope(browser.client(), 2, 22L, null).statusCode());
            var after = read(selectScope(browser.client(), 2, null, csrf(browser.client())), 200);
            assertEquals(2, after.path("tenant").path("id").asInt());
            assertEquals(21, after.path("shop").path("id").asInt());
            var shopChanged = read(selectScope(browser.client(), 2, 22L, csrf(browser.client())), 200);
            assertEquals(22, shopChanged.path("shop").path("id").asInt());
            assertEquals("远山奥莱店", read(get(browser.client(), "/api/dashboard?tenantId=2&shopId=22"), 200)
                    .path("shop").path("name").asString());
            assertEquals(403, get(browser.client(), "/api/dashboard?shopId=11").statusCode());
        }
    }

    @Test
    void tenantAdminAndSupportRoleCannotReadDashboard() throws Exception {
        try (var admin = loggedIn("atlas.admin"); var support = loggedIn("atlas.support")) {
            assertEquals(2, read(get(admin.client(), "/api/auth/shops"), 200).size());
            assertEquals(1, read(get(support.client(), "/api/auth/shops"), 200).size());
            assertEquals(403, get(admin.client(), "/api/dashboard").statusCode());
            assertEquals(403, get(support.client(), "/api/dashboard").statusCode());
        }
    }

    @Test
    void logoutRejectsMissingCsrfAndInvalidatesTheOriginalSession() throws Exception {
        try (var browser = loggedIn("atlas.ops")) {
            String token = browser.sessionCookie();
            assertEquals(403, post(browser.client(), "/api/auth/logout", "", null, null).statusCode());
            assertEquals(200, get(browser.client(), "/api/dashboard").statusCode());
            assertEquals(204, post(browser.client(), "/api/auth/logout", "", null, csrf(browser.client())).statusCode());
            assertEquals(401, get(browser.client(), "/api/dashboard").statusCode());
            assertEquals(401, withCookie(token, "/api/dashboard").statusCode());
        }
    }

    @Test
    void disabledAccountRevokesOldCookieAndCannotLogIn() throws Exception {
        try (var browser = loggedIn("atlas.ops")) {
            String token = browser.sessionCookie();
            jdbc.update("UPDATE sys_user SET enabled = FALSE, auth_version = auth_version + 1 WHERE username = ?", "atlas.ops");
            try {
                assertEquals(401, withCookie(token, "/api/dashboard").statusCode());
                try (var fresh = browser()) {
                    assertEquals(401, login(fresh.client(), "atlas.ops", loginPassword(), csrf(fresh.client())).statusCode());
                }
            } finally {
                jdbc.update("UPDATE sys_user SET enabled = TRUE, auth_version = auth_version + 1 WHERE username = ?", "atlas.ops");
            }
            assertEquals(401, withCookie(token, "/api/dashboard").statusCode());
        }
    }

    @Test
    void shopGrantWithdrawalBlocksAnAlreadyAuthenticatedRequest() throws Exception {
        try (var browser = loggedIn("atlas.ops")) {
            long id = read(get(browser.client(), "/api/auth/me"), 200).path("userId").asLong();
            jdbc.update("DELETE FROM sys_user_shop WHERE user_id = ? AND tenant_id = 1 AND shop_id = 11", id);
            try {
                assertEquals(403, get(browser.client(), "/api/dashboard").statusCode());
                assertTrue(read(get(browser.client(), "/api/auth/me"), 200).path("shop").isNull());
            } finally {
                jdbc.update("INSERT INTO sys_user_shop (user_id, tenant_id, shop_id) VALUES (?, 1, 11)", id);
            }
        }
    }

    @Test
    void foreignKeysRejectMismatchedTenantShopAndRoleBindings() {
        assertEquals(isolatedName(), jdbc.queryForObject("SELECT DATABASE()", String.class));
        Long id = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, "atlas.ops");
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO sys_user_shop (user_id, tenant_id, shop_id) VALUES (?, 1, 21)", id));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO sys_user_role (user_id, tenant_id, role_id) VALUES (?, 1, 21)", id));
    }

    @Test
    void businessLedgerFiltersPagesAndReturnsOnlyOwnDetails() throws Exception {
        try (var browser = loggedIn("atlas.ops")) {
            var client = browser.client();
            var categories = read(get(client, "/api/business/categories?tenantId=1&shopId=11"), 200);
            assertEquals(4, categories.size());
            var selected = read(get(client, "/api/business/products?keyword=SKU-A&categoryId=1101&state=ON_SALE&size=1"), 200);
            assertEquals(1, selected.path("total").asInt());
            long product = selected.path("items").get(0).path("id").asLong();
            assertEquals(2, read(get(client, "/api/business/products/" + product), 200).path("skus").size());
            var page = read(get(client, "/api/business/products?page=2&size=3"), 200);
            assertEquals(8, page.path("total").asInt());
            assertEquals(3, page.path("items").size());
            assertEquals(2, page.path("page").asInt());
            assertEquals(0, read(get(client, "/api/business/products?keyword=NOWHERE"), 200).path("total").asInt());

            var orders = read(get(client, "/api/business/orders?keyword=BZA-20261120-01&state=COMPLETED&from=2026-11-20&to=2026-11-20"), 200);
            assertEquals(1, orders.path("total").asInt());
            var order = read(get(client, "/api/business/orders/" + orders.path("items").get(0).path("id").asLong()), 200);
            assertEquals("SKU-A", order.path("items").get(0).path("sku").asString());
            assertTrue(order.path("payment").path("amount").isNumber());
            assertEquals(400, get(client, "/api/business/orders?from=2026-11-22&to=2026-11-20").statusCode());
            assertEquals(400, get(client, "/api/business/products?size=101").statusCode());

            var inventory = read(get(client, "/api/business/inventory?state=AT_RISK&keyword=SKU-A"), 200);
            assertEquals(1, inventory.path("total").asInt());
            var item = read(get(client, "/api/business/inventory/" + inventory.path("items").get(0).path("id").asLong()), 200);
            assertEquals(20, item.path("available").asInt());
            assertEquals(120, item.path("paidUnits").asInt());
            assertEquals(0, new BigDecimal("1.17").compareTo(item.path("coverageDays").decimalValue()));
        }
    }

    @Test
    void sameNumberAndRestrictedRolesDoNotCrossTenantOrShopScope() throws Exception {
        try (var atlas = loggedIn("atlas.ops"); var boreal = loggedIn("boreal.ops");
             var support = loggedIn("atlas.support"); var admin = loggedIn("atlas.admin");
             var supervisor = loggedIn("atlas.supervisor")) {
            var sameNumber = "/api/business/orders?keyword=BZA-20261120-01";
            var atlasOrder = read(get(atlas.client(), sameNumber), 200).path("items").get(0);
            var borealOrder = read(get(boreal.client(), sameNumber), 200).path("items").get(0);
            assertEquals(atlasOrder.path("number"), borealOrder.path("number"));
            assertNotEquals(atlasOrder.path("id"), borealOrder.path("id"));
            assertEquals(404, get(atlas.client(), "/api/business/orders/" + borealOrder.path("id").asLong()).statusCode());
            assertEquals(404, get(atlas.client(), "/api/business/products/2101").statusCode());
            assertEquals(404, get(atlas.client(), "/api/business/inventory/1201").statusCode());
            assertEquals(403, get(atlas.client(), "/api/business/products?shopId=12").statusCode());
            assertEquals(403, get(boreal.client(), "/api/business/inventory?tenantId=1&shopId=11").statusCode());
            assertEquals(403, get(admin.client(), "/api/business/orders").statusCode());
            assertEquals(403, get(admin.client(), "/api/business/inventory").statusCode());
            assertEquals(403, get(admin.client(), "/api/business/products").statusCode());

            var supportRow = read(get(support.client(), sameNumber), 200).path("items").get(0);
            var supportOrder = read(get(support.client(), "/api/business/orders/" + supportRow.path("id").asLong()), 200);
            assertEquals(Set.of("id", "number", "status", "orderedAt"), Set.copyOf(supportOrder.propertyNames()));
            assertEquals(403, get(support.client(), "/api/business/products").statusCode());
            assertEquals(403, get(support.client(), "/api/business/inventory").statusCode());

            assertEquals(200, selectScope(supervisor.client(), 1, 12L, csrf(supervisor.client())).statusCode());
            var multiLine = read(get(supervisor.client(), "/api/business/orders/1202306"), 200);
            assertEquals(2, multiLine.path("items").size());
            var paid = multiLine.path("payment").path("amount").decimalValue();
            assertEquals(0, paid.compareTo(multiLine.path("items").get(0).path("amount").decimalValue()
                    .add(multiLine.path("items").get(1).path("amount").decimalValue())));
        }
    }

    @Test
    void fixedSevenDaySampleReconcilesWithIndependentMysqlFacts() throws Exception {
        try (var browser = loggedIn("atlas.ops")) {
            var response = read(get(browser.client(), "/api/dashboard?period=7d"), 200);
            var summary = response.path("sourceDetails").path("summary");
            assertEquals("2026-11-27", summary.path("analysisDate").asString());
            assertEquals(840, summary.path("current").path("units").asInt());
            assertEquals(1000, summary.path("previous").path("units").asInt());
            assertEquals(-160, summary.path("unitsDelta").asInt());
            assertEquals(0, new BigDecimal("-16").compareTo(summary.path("unitsChangePercent").decimalValue()));
            var decline = response.path("sourceDetails").path("contributions").get(0);
            assertEquals("SKU-A", decline.path("sku").asString());
            assertEquals(-120, decline.path("delta").asInt());
            assertEquals(1, response.path("metrics").get(3).path("value").asInt());

            var verify = jdbc.queryForMap("""
                    SELECT SUM(o.paid_amount) AS revenue, COUNT(*) AS orders, COUNT(DISTINCT o.customer_ref) AS customers
                    FROM biz_order o WHERE o.tenant_id=1 AND o.shop_id=11
                        AND DATE(o.paid_at) BETWEEN '2026-11-20' AND '2026-11-26'
                    """);
            BigDecimal revenue = (BigDecimal) verify.get("revenue");
            assertEquals(0, new BigDecimal("35516").compareTo(revenue));
            assertEquals(0, revenue.compareTo(summary.path("current").path("amount").decimalValue()));
            assertEquals(((Number) verify.get("orders")).longValue(), summary.path("current").path("orders").asLong());
            assertEquals(((Number) verify.get("customers")).longValue(), summary.path("current").path("customers").asLong());
            assertTrue(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM biz_order WHERE tenant_id=1 AND shop_id=11
                    AND status='REFUNDED' AND DATE(paid_at) BETWEEN '2026-11-20' AND '2026-11-26'
                    """, Integer.class) > 0);
            assertEquals(0, revenue.compareTo(sumAmounts(response.path("trend"))));
            assertEquals(0, revenue.compareTo(sumAmounts(response.path("composition"))));
        }
    }

    @Test
    void publicQueriesUseAuthenticatedScopeAndDistinguishZeroFromUncovered() throws Exception {
        try (var browser = loggedIn("shared.ops")) {
            assertEquals(200, selectScope(browser.client(), 2, 22L, csrf(browser.client())).statusCode());
            var response = read(get(browser.client(), "/api/dashboard?period=30d"), 200);
            var summary = response.path("sourceDetails").path("summary");
            assertTrue(summary.path("current").isNull());
            assertEquals("2026-11-10", summary.path("missingCurrent").get(0).asString());
            assertEquals(0, trendDay(response, "2026-11-08").path("amount").decimalValue().signum());
            assertTrue(trendDay(response, "2026-11-10").path("amount").isNull());
            assertEquals(403, get(browser.client(), "/api/business/inventory?tenantId=1&shopId=11").statusCode());

            var username = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = 'shared.ops'", Long.class);
            var version = jdbc.queryForObject("SELECT auth_version FROM sys_user WHERE username = 'shared.ops'", Integer.class);
            var selection = new com.bizagent.iam.api.IamSession.Selection(2L, 22L);
            var authorized = access.current(username, version, selection);
            var zeroBase = queries.statistics(authorized, LocalDate.of(2026, 11, 10), 1);
            assertEquals(0, zeroBase.previous().units());
            assertTrue(zeroBase.current().units() > 0);
            assertNull(zeroBase.unitsChangePercent());
            assertEquals(0, queries.salesTrend(authorized, LocalDate.of(2026, 11, 10), 1)
                    .getFirst().previousAmount().signum());

            var atlas = access.current(username, version, new com.bizagent.iam.api.IamSession.Selection(1L, 11L));
            // 样例里 11 月 21 日和 22 日均售出 120 件，实际无变化应返回零。
            var unchanged = queries.statistics(atlas, LocalDate.of(2026, 11, 23), 1);
            assertEquals(120L, unchanged.current().units());
            assertEquals(120L, unchanged.previous().units());
            assertEquals(0L, unchanged.unitsDelta());
            assertEquals(0, unchanged.unitsChangePercent().signum());
            assertEquals(-120, queries.salesContribution(atlas, LocalDate.of(2026, 11, 27), 7).rows().getFirst().delta());
            var sku = queries.skuInventory(atlas, "SKU-A");
            assertEquals(20, sku.available());
            assertEquals(100L, sku.paidUnits() - sku.available());
        }
    }

    @Test
    @org.springframework.transaction.annotation.Transactional
    void businessFixturesAndCompositeKeysStayShopScoped() {
        assertEquals(64, jdbc.queryForObject("SELECT COUNT(*) FROM biz_sku", Integer.class));
        assertEquals(4522, jdbc.queryForObject("SELECT COUNT(*) FROM biz_order", Integer.class));
        assertEquals(30, jdbc.queryForObject("SELECT COUNT(DISTINCT DATE(ordered_at)) FROM biz_order", Integer.class));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO biz_inventory(tenant_id,shop_id,sku_id,available_qty,snapshot_at)
                VALUES (1,11,2101,0,'2026-11-27 08:00:00')
                """));
    }

    @Test
    void assistantReadsMysqlThroughFourToolsAndReconcilesWithDashboard() throws Exception {
        try (var browser = loggedIn("atlas.ops")) {
            var client = browser.client();
            var dashboard = read(get(client, "/api/dashboard?period=7d"), 200);
            var status = read(get(client, "/api/agent/status?tenantId=1&shopId=11"), 200);
            assertEquals("CONTROLLED", status.path("mode").asString());
            var result = read(ask(client, 1, 11, "帮我分析最近七天的店铺经营情况。"), 200);
            assertEquals("ANSWER", result.path("status").asString());
            assertEquals("SIMULATED_DB", result.path("dataSource").asString());
            assertEquals("2026-11-27", result.path("analysisDate").asString());
            assertEquals(3, result.path("executions").size());
            var stats = evidence(result, "querySalesStatistics").path("statistics");
            var facts = dashboard.path("sourceDetails").path("summary");
            assertEquals(facts, stats);
            assertEquals(840, stats.path("current").path("units").asInt());
            assertEquals(1000, stats.path("previous").path("units").asInt());
            assertEquals(-160, stats.path("unitsDelta").asInt());
            assertEquals(0, new BigDecimal("-16").compareTo(stats.path("unitsChangePercent").decimalValue()));
            assertEquals(dashboard.path("trend"), evidence(result, "querySalesTrend").path("trend"));
            var first = evidence(result, "querySkuContribution").path("contribution").path("rows").get(0);
            assertEquals("SKU-A", first.path("sku").asString());
            assertEquals(-120, first.path("delta").asInt());

            var inventory = read(ask(client, 1, 11, "SKU-A 的库存可以支撑多少天？"), 200);
            var stock = evidence(inventory, "queryInventory").path("inventory");
            assertEquals(20, stock.path("available").asInt());
            assertEquals("AT_RISK", stock.path("state").asString());
            assertEquals(0, new BigDecimal("1.17").compareTo(stock.path("coverageDays").decimalValue()));
            assertTrue(stock.path("snapshotAt").asString().startsWith("2026-11-27T"));
            assertTrue(inventory.path("summary").asString().contains("1.17"));
            var amount = read(ask(client, 1, 11, "最近七天销售额是多少？"), 200);
            assertTrue(amount.path("summary").asString().contains("35,516.00"));
            var units = read(ask(client, 1, 11, "最近七天卖出了多少件商品？"), 200);
            assertTrue(units.path("summary").asString().contains("840 件"));
            var downs = read(ask(client, 1, 11, "哪些商品销量下降最严重？"), 200);
            assertTrue(downs.path("summary").asString().contains("减少 120 件"));
            var available = read(ask(client, 1, 11, "SKU-A 还有多少库存？"), 200);
            assertTrue(available.path("summary").asString().contains("可售 20 件"));
        }
    }

    @Test
    void controlledShortageCombinesPolicyAndSkuFactsButRequiresAnActivePolicyForQuantity() throws Exception {
        try (var browser = loggedIn("atlas.ops")) {
            var result = read(ask(browser.client(), 1, 11, "按门店规程核查 SKU-A 还能撑几天，看看应当增加多少库存。"), 200);
            assertEquals("REPLENISHMENT", result.path("focus").asString());
            assertEquals(4, result.path("executions").size());
            assertEquals(20, evidence(result, "queryInventory").path("inventory").path("available").asInt());
            assertEquals(120, evidence(result, "querySkuContribution").path("contribution")
                    .path("rows").get(0).path("currentUnits").asInt());
            assertEquals(840, evidence(result, "querySalesStatistics").path("statistics").path("current").path("units").asInt());
            assertEquals("UNAVAILABLE", evidence(result, "searchKnowledge").path("knowledge").path("status").asString());
            assertEquals("EVIDENCE_INSUFFICIENT", result.path("advice").path("status").asString());
            assertTrue(result.path("advice").path("quantity").isNull());
        }
    }

    @Test
    void assistantCannotBypassSessionScopeRolesOrCsrf() throws Exception {
        try (var anon = browser(); var atlas = loggedIn("atlas.ops"); var support = loggedIn("atlas.support");
             var admin = loggedIn("atlas.admin"); var shared = loggedIn("shared.ops")) {
            String query = "最近七天销售额是多少？";
            assertEquals(401, get(anon.client(), "/api/agent/status?tenantId=1&shopId=11").statusCode());
            assertEquals(403, ask(atlas.client(), 1, 12, query).statusCode());
            assertEquals(403, ask(atlas.client(), 2, 21, query).statusCode());
            assertEquals(403, ask(support.client(), 1, 11, query).statusCode());
            assertEquals(403, ask(admin.client(), 1, 11, query).statusCode());
            assertEquals(403, post(atlas.client(), "/api/agent/ask", "{}", "application/json", null).statusCode());
            assertEquals(200, selectScope(shared.client(), 2, 22L, csrf(shared.client())).statusCode());
            assertEquals(403, ask(shared.client(), 1, 11, query).statusCode());
            var atlasStock = evidence(read(ask(atlas.client(), 1, 11, "SKU-A 还有多少库存？"), 200),
                    "queryInventory").path("inventory");
            var borealResult = read(ask(shared.client(), 2, 22, "SKU-A 还有多少库存？"), 200);
            assertEquals(22, borealResult.path("scope").path("shopId").asInt());
            var borealStock = evidence(borealResult, "queryInventory").path("inventory");
            assertNotEquals(atlasStock.path("available"), borealStock.path("available"));
        }
    }

    @Test
    void assistantClarifiesAmbiguityAndDeclinesWritesWithoutChangingFacts() throws Exception {
        try (var browser = loggedIn("atlas.ops")) {
            var before = jdbc.queryForMap("""
                    SELECT (SELECT COUNT(*) FROM biz_order) AS orders,
                           (SELECT SUM(available_qty) FROM biz_inventory) AS available
                    """);
            var rejected = read(ask(browser.client(), 1, 11, "现在给 SKU-A 补货并创建订单。"), 200);
            assertEquals("UNSUPPORTED", rejected.path("status").asString());
            assertTrue(rejected.path("evidence").isEmpty());
            assertTrue(rejected.path("executions").isEmpty());
            assertEquals(before, jdbc.queryForMap("""
                    SELECT (SELECT COUNT(*) FROM biz_order) AS orders,
                           (SELECT SUM(available_qty) FROM biz_inventory) AS available
                    """));
            var clarify = read(ask(browser.client(), 1, 11, "这个库存还有多少？"), 200);
            assertEquals("CLARIFY", clarify.path("status").asString());
            assertTrue(clarify.path("executions").isEmpty());
            var otherShop = read(ask(browser.client(), 1, 11, "查看远山奥莱店最近七天销售额。"), 200);
            assertEquals("CLARIFY", otherShop.path("status").asString());
            assertTrue(otherShop.path("executions").isEmpty());
            assertEquals(200, get(browser.client(), "/api/dashboard?period=7d").statusCode());
        }
    }

    @Test
    void assistantPersistsThreeTurnsAndReplaysTheSameTaskWithoutRerun() throws Exception {
        try (var owner = loggedIn("atlas.ops")) {
            var client = owner.client();
            var conversation = createConversation(client);
            String key = UUID.randomUUID().toString();
            String payload = question("SKU-A 还有多少库存？", key);
            var token = csrf(client);
            var submit = request(conversation + "/tasks").header("Content-Type", "application/json")
                    .header(token.header(), token.value()).POST(HttpRequest.BodyPublishers.ofString(payload)).build();
            var first = client.sendAsync(submit, HttpResponse.BodyHandlers.ofString());
            var resend = client.sendAsync(submit, HttpResponse.BodyHandlers.ofString());
            String task1 = read(first.get(8, TimeUnit.SECONDS), 202).path("id").asString();
            assertEquals(task1, read(resend.get(8, TimeUnit.SECONDS), 202).path("id").asString());
            assertEquals(409, post(client, conversation + "/tasks", question("改为别的问题", key),
                    "application/json", token).statusCode());
            String sse = events(client, task1, 0);
            assertEquals(List.of("accepted", "running", "tool_started", "tool_completed", "result", "completed"), eventNames(sse));
            assertEquals(List.of("tool_completed", "result", "completed"), eventNames(events(client, task1, 3)));
            verify(assistant, times(1)).runTask(any(), any(), anyString(), eq(task1), any(), any(), any());
            var initial = task(client, task1).path("result");
            assertEquals(20, evidence(initial, "queryInventory").path("inventory").path("available").asInt());
            assertEquals("inventory", initial.path("ui").path("nodes").get(1).path("type").asString());
            assertTrue(sse.contains("\"type\":\"inventory\""));

            String task2 = submit(client, conversation, "那它还能卖几天？");
            assertEquals("completed", eventNames(events(client, task2, 0)).getLast());
            var coverage = evidence(task(client, task2).path("result"), "queryInventory").path("inventory");
            assertEquals(0, coverage.path("coverageDays").decimalValue().compareTo(new BigDecimal("1.17")));
            assertEquals("SKU-A", coverage.path("sku").asString());
            String task3 = submit(client, conversation, "它最近销量下降了多少？");
            assertEquals("completed", eventNames(events(client, task3, 0)).getLast());
            var result = task(client, task3).path("result");
            var row = evidence(result, "querySkuContribution").path("contribution").path("rows").get(0);
            assertEquals("SKU-A", row.path("sku").asString());
            assertEquals(240, row.path("previousUnits").asInt());
            assertEquals(120, row.path("currentUnits").asInt());
            assertEquals(-120, row.path("delta").asInt());
            assertEquals("SKU-A", result.path("executions").get(0).path("arguments").path("sku").asString());

            try (var reloaded = loggedIn("atlas.ops")) {
                var history = read(get(reloaded.client(), conversation + "/messages" + atlasRange()), 200);
                assertEquals(3, history.size());
                assertEquals(task3, history.get(0).path("id").asString());
                String renamed = json.writeValueAsString(Map.of("tenantId", 1, "shopId", 11, "title", "库存复盘"));
                var response = mutation(reloaded.client(), conversation, "PATCH", renamed);
                assertEquals("库存复盘", read(response, 200).path("title").asString());
            }
            var isolated = createConversation(client);
            String isolatedTask = submit(client, isolated, "那它还能卖几天？");
            events(client, isolatedTask, 0);
            assertEquals("CLARIFY", task(client, isolatedTask).path("result").path("status").asString());
            assertEquals(0, task(client, isolatedTask).path("steps").size());
            assertEquals(204, mutation(client, isolated + atlasRange(), "DELETE", null).statusCode());
            assertEquals(404, get(client, taskPath(isolatedTask) + atlasRange()).statusCode());
            assertEquals(204, mutation(client, conversation + atlasRange(), "DELETE", null).statusCode());
        }
    }

    @Test
    void assistantReformatsTheSameBusinessDataAndReplaysTheBoundSchema() throws Exception {
        try (var owner = loggedIn("atlas.ops")) {
            var client = owner.client();
            var conversation = createConversation(client);
            String first = submit(client, conversation, "对比最近七天两期商品销量，用柱状图展示。");
            String sse = events(client, first, 0);
            var bar = task(client, first).path("result");
            assertEquals(1, bar.path("ui").path("version").asInt());
            assertEquals("bar", bar.path("ui").path("nodes").get(1).path("type").asString());
            assertTrue(sse.contains("\"type\":\"bar\""));
            assertTrue(events(client, first, 3).contains("\"type\":\"bar\""));
            verify(assistant, times(1)).runTask(any(), any(), anyString(), eq(first), any(), any(), any());

            String second = submit(client, conversation, "请把上面的结果改成表格。");
            assertTrue(events(client, second, 0).contains("\"type\":\"table\""));
            var table = task(client, second).path("result");
            assertEquals("table", table.path("ui").path("nodes").get(1).path("type").asString());
            assertEquals(evidence(bar, "querySkuContribution"), evidence(table, "querySkuContribution"));
            assertNotEquals(bar.path("evidence").get(0).path("ref"), table.path("evidence").get(0).path("ref"));
            verify(assistant, times(1)).runTask(any(), any(), anyString(), eq(second), any(), any(), any());

            try (var reloaded = loggedIn("atlas.ops")) {
                var history = read(get(reloaded.client(), conversation + "/messages" + atlasRange()), 200);
                assertEquals(table.path("ui"), history.get(0).path("result").path("ui"));
                assertEquals(bar.path("ui"), history.get(1).path("result").path("ui"));
            }
            assertEquals(204, mutation(client, conversation + atlasRange(), "DELETE", null).statusCode());
        }
    }

    @Test
    void explicitPresentationRoundTripKeepsTheOriginalPaidUnitsAndUsesNoModel() throws Exception {
        try (var owner = loggedIn("atlas.ops")) {
            var client = owner.client();
            var conversation = createConversation(client);
            try {
                String first = submit(client, conversation, "请用柱状图比较最近七天和对照期的支付销量。");
                assertEquals("completed", eventNames(events(client, first, 0)).getLast());
                var original = task(client, first).path("result");
                var units = evidence(original, "querySalesStatistics").path("statistics");
                assertEquals(840, units.path("current").path("units").asInt());
                assertEquals(1000, units.path("previous").path("units").asInt());
                assertEquals("2026-11-20", units.path("currentRange").path("start").asString());
                Integer usage = jdbc.queryForObject("SELECT COUNT(*) FROM ai_model_usage", Integer.class);

                var tablePath = presentationPath(conversation, first, "TABLE");
                var tableResponse = get(client, tablePath + atlasRange());
                assertTrue(tableResponse.headers().firstValue("Cache-Control").orElseThrow().contains("no-store"));
                var table = read(tableResponse, 200);
                var projected = table.path("nodes").get(1);
                assertEquals("table", projected.path("type").asString());
                assertEquals("periodUnits", projected.path("view").asString());
                assertEquals(original.path("ui").path("nodes").get(1).path("dataRef"), projected.path("dataRef"));
                assertEquals(original.path("ui"), read(get(client,
                        presentationPath(conversation, first, "BAR") + atlasRange()), 200));
                assertEquals(original, task(client, first).path("result"));
                assertEquals(1, read(get(client, conversation + "/messages" + atlasRange()), 200).size());
                assertEquals(usage, jdbc.queryForObject("SELECT COUNT(*) FROM ai_model_usage", Integer.class));
                verify(assistant, times(1)).runTask(any(), any(), anyString(), anyString(), any(), any(), any());
                assertEquals(400, get(client, tablePath + atlasRange() + "&days=14").statusCode());
                assertEquals(400, get(client, tablePath + atlasRange() + "&dataRef=forged").statusCode());
                assertEquals(400, get(client, tablePath + atlasRange() + "&shopId=12").statusCode());

                String newer = submit(client, conversation, "按最近14天重新查询两期支付销量并用表格展示。");
                assertEquals("completed", eventNames(events(client, newer, 0)).getLast());
                var fresh = task(client, newer).path("result");
                assertEquals(14, fresh.path("executions").get(0).path("arguments").path("days").asInt());
                assertNotEquals(original.path("executions").get(0).path("evidenceRef"),
                        fresh.path("executions").get(0).path("evidenceRef"));
                assertEquals("2026-11-13", evidence(fresh, "querySalesStatistics").path("statistics")
                        .path("currentRange").path("start").asString());
                assertEquals(original, task(client, first).path("result"));
            } finally {
                mutation(client, conversation + atlasRange(), "DELETE", null);
            }
        }
    }

    @Test
    void explicitPresentationRejectsWrongOwnerConversationShopAndRevokedScope() throws Exception {
        try (var owner = loggedIn("shared.ops"); var teammate = loggedIn("atlas.ops");
             var other = loggedIn("boreal.ops"); var anonymous = browser()) {
            var client = owner.client();
            var conversation = createConversation(client);
            var unrelated = createConversation(client);
            try {
                String id = submit(client, conversation, "请用柱状图比较最近七天和对照期的支付销量。");
                assertEquals("completed", eventNames(events(client, id, 0)).getLast());
                String path = presentationPath(conversation, id, "TABLE");
                assertEquals(200, get(client, path + atlasRange()).statusCode());
                assertEquals(401, get(anonymous.client(), path + atlasRange()).statusCode());
                assertEquals(404, get(client, presentationPath(unrelated, id, "TABLE") + atlasRange()).statusCode());
                assertEquals(404, get(teammate.client(), path + atlasRange()).statusCode());
                assertEquals(404, get(other.client(), path + "?tenantId=2&shopId=21").statusCode());
                assertEquals(200, selectScope(client, 1, 12L, csrf(client)).statusCode());
                assertEquals(403, get(client, path + atlasRange()).statusCode());
                assertEquals(404, get(client, path + "?tenantId=1&shopId=12").statusCode());
                assertEquals(200, selectScope(client, 1, 11L, csrf(client)).statusCode());

                // 只撤销原分析依赖的库存权限，保留经营读取权限，验证持久快照也不会放行。
                Long permission = jdbc.queryForObject("SELECT id FROM sys_permission WHERE code='inventory:read'", Long.class);
                assertEquals(1, jdbc.update("DELETE FROM sys_role_permission WHERE role_id=11 AND permission_id=?", permission));
                try {
                    assertEquals(403, get(client, path + atlasRange()).statusCode());
                } finally {
                    jdbc.update("INSERT INTO sys_role_permission(role_id,permission_id) VALUES (11,?)", permission);
                }

                // 仅在本测试库中篡改原布局绑定。即使请求格式合法，也不能接受无实际执行记录的引用。
                jdbc.update("UPDATE agent_message SET body=JSON_SET(body,'$.ui.nodes[1].dataRef',?) WHERE task_id=? AND role='ASSISTANT'",
                        id + "-99", id);
                assertEquals(403, get(client, path + atlasRange()).statusCode());
            } finally {
                mutation(client, unrelated + atlasRange(), "DELETE", null);
                mutation(client, conversation + atlasRange(), "DELETE", null);
            }
        }
    }

    @Test
    void explicitPresentationRechecksRetiredKnowledgeAtTheFinalDeliveryBoundary() throws Exception {
        var checking = new CountDownLatch(1);
        var retired = new CountDownLatch(1);
        var armed = new AtomicBoolean();
        long library = 49001L;
        long document = 49002L;
        long version = 49003L;
        String chunk = version + "-1";
        String excerpt = "模拟制度规定库存覆盖少于三天时复核。";
        jdbc.update("INSERT INTO kb_library(id,tenant_id,name) VALUES(?,1,'展示复核测试')", library);
        jdbc.update("INSERT INTO kb_document(id,tenant_id,library_id,name) VALUES(?,1,?,'展示复核.pdf')", document, library);
        jdbc.update("""
                INSERT INTO kb_version(id,document_id,version_no,object_key,checksum,status,vector_space,page_count,chunk_count)
                VALUES(?,?,1,'integration/presentation-retirement.pdf',REPEAT('a',64),'READY','TEST_128',1,1)
                """, version, document);
        jdbc.update("UPDATE kb_document SET active_version_id=? WHERE id=?", version, document);
        jdbc.update("INSERT INTO kb_chunk(id,version_id,page_no,content) VALUES(?,?,1,?)", chunk, version, excerpt);
        var hit = new KnowledgeQueries.Reference(chunk, library, document, version, "展示复核.pdf",
                1, 1, excerpt, 0.9f, null);
        doReturn(new KnowledgeQueries.Search(KnowledgeQueries.Status.MATCHED, "TEST_128", List.of(hit)))
                .when(knowledge).searchWithContext(any(), any(), anyString(), anyInt(), isNull(), any());
        doAnswer(call -> {
            java.util.Collection<String> references = call.getArgument(1);
            if (armed.get() && references.contains(chunk)) {
                checking.countDown();
                assertTrue(retired.await(8, TimeUnit.SECONDS));
            }
            return call.callRealMethod();
        }).when(AopTestUtils.<KnowledgeQueries>getUltimateTargetObject(knowledge)).lockReferences(any(), anyCollection());

        try (var owner = loggedIn("atlas.ops")) {
            var client = owner.client();
            var conversation = createConversation(client);
            try {
                String id = submit(client, conversation, "请分析最近七天经营概况，结合库存制度提供补货建议。");
                assertEquals("completed", eventNames(events(client, id, 0)).getLast());
                var result = task(client, id).path("result");
                assertEquals(chunk, evidence(result, "searchKnowledge").path("knowledge").path("references").get(0)
                        .path("chunkId").asString());
                String path = presentationPath(conversation, id, "BAR") + atlasRange();
                assertEquals(200, get(client, path).statusCode());
                armed.set(true);
                var switching = client.sendAsync(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertTrue(checking.await(8, TimeUnit.SECONDS));
                assertEquals(1, jdbc.update("UPDATE kb_version SET status='RETIRED' WHERE id=?", version));
                retired.countDown();
                var rejected = switching.get(8, TimeUnit.SECONDS);
                assertEquals(403, rejected.statusCode());
                assertFalse(rejected.body().contains(excerpt));
                assertEquals(0, read(get(client, conversation + "/messages" + atlasRange()), 200).size());
            } finally {
                retired.countDown();
                mutation(client, conversation + atlasRange(), "DELETE", null);
            }
        } finally {
            retired.countDown();
            jdbc.update("UPDATE kb_document SET active_version_id=NULL WHERE id=?", document);
            jdbc.update("DELETE FROM kb_chunk WHERE id=?", chunk);
            jdbc.update("DELETE FROM kb_version WHERE id=?", version);
            jdbc.update("DELETE FROM kb_document WHERE id=?", document);
            jdbc.update("DELETE FROM kb_library WHERE id=?", library);
        }
    }

    @Test
    void assistantHistoryChecksOwnershipAndRemovesMemoryWhenToolPermissionIsLost() throws Exception {
        try (var owner = loggedIn("atlas.ops"); var teammate = loggedIn("atlas.supervisor");
             var otherTenant = loggedIn("boreal.ops"); var anonymous = browser()) {
            var client = owner.client();
            var conversation = createConversation(client);
            String storedTask = submit(client, conversation, "SKU-A 还有多少库存？");
            assertTrue(events(client, storedTask, 0).contains("\"type\":\"inventory\""));
            assertEquals(404, get(teammate.client(), conversation + "/messages" + atlasRange()).statusCode());
            assertEquals(404, get(otherTenant.client(), taskPath(storedTask) + "/events?tenantId=2&shopId=21").statusCode());
            assertEquals(401, get(anonymous.client(), conversation + "/messages" + atlasRange()).statusCode());
            assertEquals(403, post(client, conversation + "/tasks", question("库存", UUID.randomUUID().toString()),
                    "application/json", null).statusCode());
            Long inventory = jdbc.queryForObject("SELECT id FROM sys_permission WHERE code='inventory:read'", Long.class);
            assertEquals(1, jdbc.update("DELETE FROM sys_role_permission WHERE role_id=11 AND permission_id=?", inventory));
            try {
                assertEquals(0, read(get(client, conversation + "/messages" + atlasRange()), 200).size());
                assertEquals(403, get(client, taskPath(storedTask) + atlasRange()).statusCode());
                assertEquals(403, get(client, taskPath(storedTask) + "/events" + atlasRange()).statusCode());
                String reformat = submit(client, conversation, "请把上面的结果改成表格。");
                events(client, reformat, 0);
                assertEquals("CLARIFY", task(client, reformat).path("result").path("status").asString());
                assertTrue(task(client, reformat).path("result").path("ui").isNull());
                String followup = submit(client, conversation, "那它还能卖几天？");
                events(client, followup, 0);
                assertEquals("CLARIFY", task(client, followup).path("result").path("status").asString());
                assertEquals(0, task(client, followup).path("steps").size());
            } finally {
                jdbc.update("INSERT INTO sys_role_permission(role_id,permission_id) VALUES (11,?)", inventory);
            }
            assertEquals(204, mutation(client, conversation + atlasRange(), "DELETE", null).statusCode());
        }
    }

    @Test
    void assistantDisconnectKeepsRunningAndCancellationStopsTheOriginalWorker() throws Exception {
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        String slow = "SKU-A 还有多少库存？";
        doAnswer(call -> {
            reached.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Worker not released");
                return call.callRealMethod();
            } catch (InterruptedException stopping) {
                cancelled.countDown();
                throw new IllegalStateException("Worker cancelled");
            }
        }).when(assistant).runTask(any(), any(), eq(slow), anyString(), any(), any(), any());
        try (var owner = loggedIn("atlas.ops")) {
            var client = owner.client();
            var conversation = createConversation(client);
            try {
                String id = submit(client, conversation, slow);
                assertTrue(reached.await(5, TimeUnit.SECONDS));
                String path = taskPath(id) + "/events" + atlasRange();
                try (var initial = openEvents(client, path)) {
                    assertEquals("accepted", readEventName(initial));
                    assertEquals("running", readEventName(initial));
                }
                assertEquals("RUNNING", task(client, id).path("status").asString());
                var replay = client.sendAsync(request(path).header("Last-Event-ID", "2").GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                String anotherKey = question("第二轮尝试", UUID.randomUUID().toString());
                assertEquals(409, post(client, conversation + "/tasks", anotherKey, "application/json", csrf(client)).statusCode());
                assertEquals(409, mutation(client, conversation + atlasRange(), "DELETE", null).statusCode());
                var cancel = read(post(client, taskPath(id) + "/cancel", "{\"tenantId\":1,\"shopId\":11}",
                        "application/json", csrf(client)), 200);
                assertEquals("CANCELLED", cancel.path("status").asString());
                assertTrue(cancelled.await(5, TimeUnit.SECONDS));
                assertEquals(List.of("cancelled"), eventNames(replay.get(8, TimeUnit.SECONDS).body()));
                assertTrue(task(client, id).path("result").isNull());
                verify(assistant, times(1)).runTask(any(), any(), eq(slow), eq(id), any(), any(), any());
                assertEquals(204, mutation(client, conversation + atlasRange(), "DELETE", null).statusCode());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void assistantStopsStreamingWhenTheOriginalSessionChangesShop() throws Exception {
        var paused = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        String prompt = "SKU-A 最近还有多少库存？";
        doAnswer(call -> {
            paused.countDown();
            if (!release.await(8, TimeUnit.SECONDS)) throw new IllegalStateException("Worker not released");
            return call.callRealMethod();
        }).when(assistant).runTask(any(), any(), eq(prompt), anyString(), any(), any(), any());
        try (var shared = loggedIn("shared.ops")) {
            var client = shared.client();
            String conversation = createConversation(client);
            String id = submit(client, conversation, prompt);
            assertTrue(paused.await(5, TimeUnit.SECONDS));
            try (var connected = openEvents(client, taskPath(id) + "/events" + atlasRange())) {
                assertEquals("accepted", readEventName(connected));
                assertEquals("running", readEventName(connected));
                assertEquals(200, selectScope(client, 1, 12L, csrf(client)).statusCode());
                assertEquals(404, get(client, conversation + "/messages?tenantId=1&shopId=12").statusCode());
                assertEquals(403, get(client, taskPath(id) + "/events" + atlasRange()).statusCode());
                assertEquals(200, selectScope(client, 1, 11L, csrf(client)).statusCode());
                release.countDown();
                assertEquals("access_changed", readEventName(connected));
                assertNull(readEventName(connected));
            } finally {
                release.countDown();
            }
            assertEquals("failed", eventNames(events(client, id, 2)).getLast());
            assertEquals("DENIED", task(client, id).path("error").asString());
            assertEquals(0, task(client, id).path("steps").size());
            assertEquals(204, mutation(client, conversation + atlasRange(), "DELETE", null).statusCode());
        }
    }

    @Test
    void assistantClosesAnAlreadyConnectedStreamWhenInventoryPermissionIsRevoked() throws Exception {
        var paused = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        String prompt = "SKU-A 的库存还能支撑几天？";
        doAnswer(call -> {
            paused.countDown();
            if (!release.await(8, TimeUnit.SECONDS)) throw new IllegalStateException("Worker not released");
            return call.callRealMethod();
        }).when(assistant).runTask(any(), any(), eq(prompt), anyString(), any(), any(), any());
        try (var owner = loggedIn("atlas.ops")) {
            var client = owner.client();
            String conversation = createConversation(client);
            String id = submit(client, conversation, prompt);
            assertTrue(paused.await(5, TimeUnit.SECONDS));
            try (var connected = openEvents(client, taskPath(id) + "/events" + atlasRange())) {
                assertEquals("accepted", readEventName(connected));
                assertEquals("running", readEventName(connected));
                Long inventory = jdbc.queryForObject("SELECT id FROM sys_permission WHERE code='inventory:read'", Long.class);
                assertEquals(1, jdbc.update("DELETE FROM sys_role_permission WHERE role_id=11 AND permission_id=?", inventory));
                try {
                    release.countDown();
                    assertEquals("access_changed", readEventName(connected));
                    assertNull(readEventName(connected));
                    assertEquals(403, get(client, taskPath(id) + "/events" + atlasRange()).statusCode());
                    assertEquals(0, read(get(client, conversation + "/messages" + atlasRange()), 200).size());
                } finally {
                    jdbc.update("INSERT INTO sys_role_permission(role_id,permission_id) VALUES (11,?)", inventory);
                }
            } finally {
                release.countDown();
            }
            assertEquals("failed", eventNames(events(client, id, 2)).getLast());
            var state = task(client, id);
            assertEquals("DENIED", state.path("error").asString());
            assertEquals(0, state.path("steps").size());
            assertTrue(state.path("result").isNull());
            assertEquals(204, mutation(client, conversation + atlasRange(), "DELETE", null).statusCode());
        }
    }

    @Test
    void streamAuthorizationRemainsLockedUntilTheEventEntersTheResponse() throws Exception {
        var afterChecks = new CountDownLatch(1);
        var writeEvent = new CountDownLatch(1);
        var revokeStarted = new CountDownLatch(1);
        var first = new AtomicBoolean(true);
        Long permission = jdbc.queryForObject("SELECT id FROM sys_permission WHERE code='inventory:read'", Long.class);
        doAnswer(call -> {
            call.callRealMethod();
            if (first.getAndSet(false)) {
                afterChecks.countDown();
                if (!writeEvent.await(8, TimeUnit.SECONDS)) throw new IllegalStateException("Event not released");
            }
            return null;
        }).when(AopTestUtils.<KnowledgeQueries>getUltimateTargetObject(knowledge)).lockReferences(any(), anyCollection());
        try (var owner = loggedIn("atlas.ops")) {
            var client = owner.client();
            String conversation = createConversation(client);
            String id = submit(client, conversation, "SKU-A 的可售库存");
            try (var connected = openEvents(client, taskPath(id) + "/events" + atlasRange())) {
                assertTrue(afterChecks.await(5, TimeUnit.SECONDS));
                var revoked = CompletableFuture.supplyAsync(() -> {
                    revokeStarted.countDown();
                    return jdbc.update("DELETE FROM sys_role_permission WHERE role_id=11 AND permission_id=?", permission);
                });
                try {
                    assertTrue(revokeStarted.await(3, TimeUnit.SECONDS));
                    assertThrows(TimeoutException.class, () -> revoked.get(400, TimeUnit.MILLISECONDS));
                } finally {
                    writeEvent.countDown();
                    assertEquals(1, revoked.get(8, TimeUnit.SECONDS));
                    try {
                        assertEquals("accepted", readEventName(connected));
                        assertEquals(403, get(client, taskPath(id) + "/events" + atlasRange()).statusCode());
                    } finally {
                        jdbc.update("INSERT INTO sys_role_permission(role_id,permission_id) VALUES(11,?)", permission);
                    }
                }
            } finally {
                writeEvent.countDown();
            }
        }
    }

    @Test
    void slowStreamsLeaveConnectionsForDashboardRevocationAndApproval() throws Exception {
        policyFixture();
        var pool = (HikariDataSource) dataSource;
        int capacity = pool.getMaximumPoolSize();
        long user = jdbc.queryForObject("SELECT id FROM sys_user WHERE username='shared.ops'", Long.class);
        var observers = new ArrayList<Browser>();
        var streams = new ArrayList<CompletableFuture<HttpResponse<String>>>();
        String draft = null;
        String approvalConversation = null;
        String watched = null;
        CompletableFuture<Integer> revoke = null;
        CompletableFuture<HttpResponse<String>> approve = null;
        try (var owner = loggedIn("atlas.ops"); var chief = loggedIn("atlas.supervisor"); var other = loggedIn("boreal.ops")) {
            approvalConversation = createConversation(owner.client());
            draft = replenishmentPreview(owner.client(), approvalConversation).path("id").asString();
            String approval = EXECUTION + '/' + draft;
            int revision = read(executionPost(owner.client(), approval + "/submit", Map.of("clientKey", UUID.randomUUID().toString())), 200)
                    .path("revision").asInt();
            var approvalRequest = executionRequest(chief.client(), approval + "/decision", decision(revision, true));

            for (int i = 0; i < capacity; i++) observers.add(loggedIn("shared.ops"));
            var observer = observers.getFirst().client();
            watched = createConversation(observer);
            String id = submit(observer, watched, "SKU-A 有多少库存？");
            assertEquals("completed", eventNames(events(observer, id, 0)).getLast());
            String eventsPath = taskPath(id) + "/events" + atlasRange();
            var gate = slowSseOutput.pause(capacity);
            boolean responsive;
            CompletableFuture<HttpResponse<String>> dashboard;
            try {
                for (var browser : observers) {
                    var request = request(eventsPath).header(SlowSseOutput.HEADER, gate.id()).GET().build();
                    streams.add(browser.client().sendAsync(request, HttpResponse.BodyHandlers.ofString()));
                }
                assertTrue(gate.waiting().await(5, TimeUnit.SECONDS), "所有独立会话均应抵达慢输出边界");
                int active = pool.getHikariPoolMXBean().getActiveConnections();
                long started = System.nanoTime();
                dashboard = other.client().sendAsync(request("/api/dashboard?tenantId=2&shopId=21").GET().build(), HttpResponse.BodyHandlers.ofString());
                revoke = CompletableFuture.supplyAsync(() -> jdbc.update(
                        "DELETE FROM sys_user_shop WHERE user_id=? AND tenant_id=1 AND shop_id=11", user));
                approve = chief.client().sendAsync(approvalRequest, HttpResponse.BodyHandlers.ofString());
                try {
                    CompletableFuture.allOf(dashboard, revoke, approve).get(1500, TimeUnit.MILLISECONDS);
                    responsive = true;
                } catch (TimeoutException blocked) {
                    responsive = false;
                }
                System.out.printf("SSE backpressure: held=%d/%d dashboard=%s revoke=%s approval=%s elapsedMs=%d%n",
                        active, capacity, dashboard.isDone(), revoke.isDone(), approve.isDone(),
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
            } finally {
                gate.release().countDown();
            }
            assertEquals(200, dashboard.get(8, TimeUnit.SECONDS).statusCode());
            assertEquals(1, revoke.get(8, TimeUnit.SECONDS));
            assertEquals("EXECUTED", read(approve.get(8, TimeUnit.SECONDS), 200).path("state").asString());
            assertTrue(responsive, "工作台、撤权与审批应在释放慢输出之前完成");
            for (var result : streams) {
                var data = result.get(8, TimeUnit.SECONDS);
                assertEquals(200, data.statusCode());
                assertTrue(data.body().startsWith(":connected"), "应先建立订阅，再模拟事件写入背压");
                assertTrue(eventNames(data.body()).stream().allMatch("access_changed"::equals),
                        "撤权时仍在等待可写的事件不得进入响应");
            }
            assertEquals(403, get(observer, eventsPath).statusCode());
            assertEquals(1, orders(draft));
        } finally {
            if (revoke != null) {
                revoke.get(8, TimeUnit.SECONDS);
                jdbc.update("INSERT IGNORE INTO sys_user_shop(user_id,tenant_id,shop_id) VALUES(?,1,11)", user);
            }
            if (approve != null) approve.get(8, TimeUnit.SECONDS);
            cleanupDraft(draft);
            for (String conversation : new String[]{watched, approvalConversation}) {
                if (conversation != null) jdbc.update("DELETE FROM agent_conversation WHERE id=?",
                        conversation.substring(conversation.lastIndexOf('/') + 1));
            }
            for (var browser : observers) browser.close();
        }
    }

    @Test
    void historyCursorAdvancesThroughAPageOfRevokedKnowledgeTurns() throws Exception {
        try (var owner = loggedIn("atlas.ops")) {
            var client = owner.client();
            String conversationPath = createConversation(client);
            String conversationId = conversationPath.substring(conversationPath.lastIndexOf('/') + 1);
            Instant base = Instant.now().minusSeconds(60);
            try {
                for (int index = 0; index <= 40; index++) {
                    String id = UUID.randomUUID().toString();
                    jdbc.update("""
                            INSERT INTO agent_task(id,conversation_id,client_request_id,status,model_mode,inventory_scope,tool_steps,created_at)
                            VALUES(?,?,?,'SUCCEEDED','CONTROLLED',FALSE,JSON_ARRAY(),?)
                            """, id, conversationId, UUID.randomUUID().toString(), java.sql.Timestamp.from(base.plusSeconds(index)));
                    jdbc.update("INSERT INTO agent_message(task_id,role,body) VALUES(?,'USER',?)", id, "history-" + index);
                    if (index > 0) {
                        jdbc.update("INSERT INTO agent_message(task_id,role,body) VALUES(?,'ASSISTANT',?)", id, """
                                {"evidence":[{"tool":"searchKnowledge","data":{"knowledge":{"references":[{"chunkId":"899999999-1"}]}}}]}
                                """);
                    }
                }
                String endpoint = conversationPath + "/messages" + atlasRange();
                var first = get(client, endpoint);
                assertEquals(0, read(first, 200).size(), first.body());
                String cursor = first.headers().firstValue("X-BizAgent-Next-Offset").orElseThrow();
                var next = get(client, endpoint + "&offset=" + cursor);
                assertEquals("history-0", read(next, 200).get(0).path("question").asText());
                assertTrue(next.headers().firstValue("X-BizAgent-Next-Offset").isEmpty());
            } finally {
                assertEquals(204, mutation(client, conversationPath + atlasRange(), "DELETE", null).statusCode());
            }
        }
    }

    @Test
    void assistantReportsDeadlineAndModelFailureWhileWarehouseDashboardRemainsAvailable() throws Exception {
        String timeoutQuestion = "SKU-A 还剩多少库存？";
        doAnswer(call -> assistant.runTask(call.getArgument(0), call.getArgument(1), call.getArgument(2),
                call.getArgument(3), call.getArgument(4), call.getArgument(5), Duration.ofNanos(1)))
                .when(assistant).runTask(any(), any(), eq(timeoutQuestion), anyString(), any(), any(),
                        argThat(budget -> budget.compareTo(Duration.ofMillis(1)) > 0));
        try (var owner = loggedIn("atlas.ops")) {
            var client = owner.client();
            String conversation = createConversation(client);
            String timedOut = submit(client, conversation, timeoutQuestion);
            assertEquals("timed_out", eventNames(events(client, timedOut, 0)).getLast());
            assertTrue(task(client, timedOut).path("result").isNull());
            doReturn(new ModelState("UNAVAILABLE", null)).when(assistant).status(any(), eq(1L), eq(11L));
            String failed = submit(client, conversation, "SKU-A 的可售库存");
            assertEquals("failed", eventNames(events(client, failed, 0)).getLast());
            assertEquals("MODEL_UNAVAILABLE", task(client, failed).path("error").asString());
            var dashboard = read(get(client, "/api/dashboard?period=7d"), 200);
            assertEquals(840, dashboard.path("sourceDetails").path("summary").path("current").path("units").asInt());
            assertEquals(204, mutation(client, conversation + atlasRange(), "DELETE", null).statusCode());
        }
    }

    @Test
    void runtimeIdentifiesTheActualPortAndExplicitControlledModeBeforeLogin() throws Exception {
        try (var anonymous = browser()) {
            var response = get(anonymous.client(), "/api/runtime");
            var identity = read(response, 200);
            assertEquals("bizagent-ai", identity.path("application").asString());
            assertEquals(1, identity.path("protocol").asInt());
            assertEquals(port, identity.path("port").asInt());
            assertEquals("local", identity.path("profile").asString());
            assertEquals("CONTROLLED", identity.path("model").path("mode").asString());
            assertTrue(response.headers().firstValue("Cache-Control").orElseThrow().contains("no-store"));
        }
    }

    @Test
    void onlyKnowledgeManagersCanUseScopedDiagnostics() throws Exception {
        String endpoint = "/api/knowledge/search/debug" + atlasRange();
        String payload = """
                {"libraryId":9223372036854775806,"query":"发布流程","topK":5,"strategy":"HYBRID"}
                """;
        try (var admin = loggedIn("atlas.admin"); var operator = loggedIn("atlas.ops")) {
            assertEquals(403, post(operator.client(), endpoint, payload, "application/json", csrf(operator.client())).statusCode());
            assertEquals(404, post(admin.client(), endpoint, payload, "application/json", csrf(admin.client())).statusCode());
            assertEquals(403, post(admin.client(), endpoint, payload, "application/json", null).statusCode());
        }
    }

    @Test
    void replenishmentFreezesEvidenceAndEnforcesApprovalScopeAndConcurrentIdempotency() throws Exception {
        policyFixture();
        try (var operator = loggedIn("atlas.ops"); var supervisor = loggedIn("atlas.supervisor");
             var outsider = loggedIn("boreal.ops"); var customerSupport = loggedIn("atlas.support");
             var secondary = loggedIn("shared.ops")) {
            var owner = operator.client();
            var chief = supervisor.client();
            String conversation = createConversation(owner);
            String id = null;
            String competingId = null;
            String browserKey = UUID.randomUUID().toString();
            try {
                var preview = replenishmentPreview(owner, conversation);
                var second = replenishmentPreview(owner, conversation);
                id = preview.path("id").asString();
                competingId = second.path("id").asString();
                String path = EXECUTION + '/' + id;
                String competingPath = EXECUTION + '/' + competingId;
                assertEquals("PREVIEW", preview.path("state").asString());
                assertEquals(100, preview.path("proposal").path("quantity").asInt());
                assertEquals(2, preview.path("citation").path("page").asInt());
                assertEquals(0, orders(id));
                assertEquals(404, get(chief, path + atlasRange()).statusCode());
                assertEquals(403, get(customerSupport.client(), path + atlasRange()).statusCode());
                assertEquals(404, get(outsider.client(), path + "?tenantId=2&shopId=21").statusCode());
                assertEquals(200, selectScope(secondary.client(), 1, 12L, csrf(secondary.client())).statusCode());
                assertEquals(404, get(secondary.client(), path + "?tenantId=1&shopId=12").statusCode());
                assertEquals(403, post(owner, path + "/submit", "{}", "application/json", null).statusCode());
                assertEquals(400, executionPost(owner, path + "/submit", Map.of("clientKey", browserKey, "quantity", 999)).statusCode());

                var a = executionAsync(owner, path + "/submit", Map.of("clientKey", browserKey));
                var b = executionAsync(owner, path + "/submit", Map.of("clientKey", browserKey));
                var alias = executionAsync(owner, path + "/submit", Map.of("clientKey", UUID.randomUUID().toString()));
                var pending = read(a.get(10, TimeUnit.SECONDS), 200);
                assertEquals(pending.path("revision"), read(b.get(10, TimeUnit.SECONDS), 200).path("revision"));
                assertEquals(pending.path("id"), read(alias.get(10, TimeUnit.SECONDS), 200).path("id"));
                assertEquals("PENDING", pending.path("state").asString());
                assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM exec_replenishment_submission "
                        + "WHERE draft_id=? AND confirmed=TRUE", Integer.class, id));
                assertEquals(1L, actions(pending).stream().filter("SUBMITTED"::equals).count());
                assertEquals(409, executionPost(owner, competingPath + "/submit", Map.of("clientKey", browserKey)).statusCode());
                assertEquals(403, executionPost(outsider.client(), path + "/submit", Map.of("clientKey", browserKey)).statusCode());
                assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM exec_replenishment_audit "
                        + "WHERE tenant_id=2 AND shop_id=21 AND draft_id=? AND action_code='DENIED'", Integer.class, id));

                int version = pending.path("revision").asInt();
                long actor = preview.path("ownerId").asLong();
                assertEquals(1, jdbc.update("INSERT INTO sys_user_role(user_id,tenant_id,role_id) VALUES(?,1,12)", actor));
                try {
                    assertEquals(403, executionPost(owner, path + "/decision", decision(version, true)).statusCode());
                } finally {
                    jdbc.update("DELETE FROM sys_user_role WHERE user_id=? AND tenant_id=1 AND role_id=12", actor);
                }
                assertEquals(200, executionPost(owner, competingPath + "/submit", Map.of("clientKey", UUID.randomUUID().toString())).statusCode());
                assertEquals(0, orders(id) + orders(competingId));

                var firstApproval = executionAsync(chief, path + "/decision", decision(version, true));
                var secondApproval = executionAsync(chief, competingPath + "/decision", decision(version, true));
                String firstId = id;
                read(firstApproval.get(15, TimeUnit.SECONDS), 200);
                read(secondApproval.get(15, TimeUnit.SECONDS), 200);
                var firstFinal = read(get(chief, path + atlasRange()), 200);
                var otherFinal = read(get(chief, competingPath + atlasRange()), 200);
                assertEquals(Set.of("EXECUTED", "INVALIDATED"), Set.of(firstFinal.path("state").asString(), otherFinal.path("state").asString()));
                assertEquals(1, orders(firstId) + orders(competingId));
                var successful = "EXECUTED".equals(firstFinal.path("state").asString()) ? firstFinal : otherFinal;
                assertEquals("PENDING_RECEIPT", successful.path("receipt").path("status").asString());
                assertEquals(100, successful.path("receipt").path("quantity").asInt());
                assertTrue(actions(successful).containsAll(List.of("SUBMITTED", "APPROVED", "CLAIMED", "EXECUTED")));
                assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM ai_trace_stage WHERE trace_id=? AND stage='EXECUTION' AND state='EXECUTED'",
                        Integer.class, successful.path("analysisId").asText()));
                String successPath = EXECUTION + '/' + successful.path("id").asString();
                assertEquals(successful.path("receipt"), read(executionPost(chief, successPath + "/decision", decision(version, true)), 200).path("receipt"));
                assertEquals(20, evidence(read(ask(owner, 1, 11, "SKU-A 还有多少库存？"), 200), "queryInventory")
                        .path("inventory").path("available").asInt());
                var inTransit = read(ask(owner, 1, 11, "按补货制度给出 SKU-A 的补货建议"), 200).path("advice");
                assertEquals("PENDING_REPLENISHMENT", inTransit.path("status").asText());
                assertTrue(inTransit.path("quantity").isNull());
            } finally {
                cleanupDraft(id);
                cleanupDraft(competingId);
                mutation(owner, conversation + atlasRange(), "DELETE", null);
            }
        }
    }

    @Test
    void mainQuestionReportsShopFactsThenUsesDatabaseEligibilityForTheChosenSku() throws Exception {
        policyFixture();
        long sku = jdbc.queryForObject("SELECT id FROM biz_sku WHERE tenant_id=1 AND shop_id=11 AND code='SKU-B'", Long.class);
        int original = jdbc.queryForObject("SELECT available_qty FROM biz_inventory WHERE sku_id=?", Integer.class, sku);
        jdbc.update("UPDATE biz_inventory SET available_qty=0 WHERE sku_id=?", sku);
        try (var owner = loggedIn("atlas.ops")) {
            var client = owner.client();
            String question = "帮我分析最近七天的店铺经营情况，找出销量下降的原因，并给出补货建议。";
            var report = read(ask(client, 1, 11, question), 200);
            assertEquals("OVERVIEW", report.path("focus").asText());
            assertEquals(840, evidence(report, "querySalesStatistics").path("statistics").path("current").path("units").asInt());
            assertEquals(7, evidence(report, "querySalesTrend").path("trend").size());
            assertEquals("SKU-A", evidence(report, "querySkuContribution").path("contribution").path("rows").get(0).path("sku").asText());
            assertTrue(report.path("advice").isNull());
            var followup = read(ask(client, 1, 11, question + " 使用 SKU-B。"), 200);
            assertEquals("REPLENISHMENT", followup.path("focus").asText());
            assertEquals(7, evidence(followup, "querySalesTrend").path("trend").size());
            assertEquals("SUGGESTED", followup.path("advice").path("status").asText());
            assertEquals(400, followup.path("advice").path("quantity").asInt());
        } finally {
            jdbc.update("UPDATE biz_inventory SET available_qty=? WHERE sku_id=?", original, sku);
        }
    }

    @Test
    void replenishmentPausesFirstSubmissionDuringKnowledgeOutageAndRecoversAnAtomicWriteFailure() throws Exception {
        policyFixture();
        try (var operator = loggedIn("atlas.ops"); var supervisor = loggedIn("atlas.supervisor")) {
            var owner = operator.client();
            var chief = supervisor.client();
            String conversation = createConversation(owner);
            String id = null;
            try {
                var preview = replenishmentPreview(owner, conversation);
                id = preview.path("id").asString();
                String path = EXECUTION + '/' + id;
                var key = Map.<String, Object>of("clientKey", UUID.randomUUID().toString());
                doThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "制度暂不可用"))
                        .when(knowledge).requirePolicyEvidence(any(), anyString(), anyString());
                assertEquals(503, executionPost(owner, path + "/submit", key).statusCode());
                assertEquals("PREVIEW", read(get(owner, path + atlasRange()), 200).path("state").asString());
                assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM exec_replenishment_submission WHERE draft_id=?", Integer.class, id));
                doNothing().when(knowledge).requirePolicyEvidence(any(), anyString(), anyString());
                var pending = read(executionPost(owner, path + "/submit", key), 200);
                doThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "制度暂不可用"))
                        .when(knowledge).requirePolicyEvidence(any(), anyString(), anyString());
                doThrow(new org.springframework.security.access.AccessDeniedException("引用撤回"))
                        .when(knowledge).requireReferences(any(), anyCollection());
                assertTrue(read(get(chief, path + atlasRange()), 200).path("citation").isNull());

                // 单据已经 INSERT 后，在同一事务内模拟写入故障。回执与成功记录必须一起回滚。
                var inject = new AtomicBoolean(true);
                ReplenishmentOperations writingTarget = AopTestUtils.getUltimateTargetObject(replenishment);
                doAnswer(call -> {
                    var receipt = call.callRealMethod();
                    if (inject.getAndSet(false)) throw new DataIntegrityViolationException("模拟建单后写事务失败");
                    return receipt;
                }).when(writingTarget).create(any(), eq(id), anyInt(), any());
                var decision = decision(pending.path("revision").asInt(), true);
                var failed = read(executionPost(chief, path + "/decision", decision), 200);
                assertEquals("RETRYABLE", failed.path("state").asString());
                assertEquals(0, orders(id));
                assertFalse(actions(failed).contains("EXECUTED"));
                assertTrue(actions(failed).contains("ROLLED_BACK"));
                assertEquals("RETRYABLE", read(executionPost(chief, path + "/recover", Map.of("retry", false)), 200).path("state").asString());

                var restored = read(executionPost(chief, path + "/recover", Map.of("retry", true)), 200);
                assertEquals("EXECUTED", restored.path("state").asString());
                assertEquals(2, restored.path("attempts").asInt());
                assertEquals(1, orders(id));
                assertEquals(restored.path("receipt"), read(executionPost(chief, path + "/recover", Map.of("retry", true)), 200).path("receipt"));
                assertEquals(1, orders(id));
            } finally {
                cleanupDraft(id);
                mutation(owner, conversation + atlasRange(), "DELETE", null);
            }
        }
    }

    @Test
    void replenishmentRejectsExpiredDraftsAndChangedPoliciesBeforeAnyBusinessWrite() throws Exception {
        policyFixture();
        try (var operator = loggedIn("atlas.ops"); var supervisor = loggedIn("atlas.supervisor")) {
            var owner = operator.client();
            var chief = supervisor.client();
            String conversation = createConversation(owner);
            var created = new java.util.ArrayList<String>();
            try {
                for (String change : List.of("rejected", "expired", "policy", "revoked")) {
                    String id = replenishmentPreview(owner, conversation).path("id").asString();
                    created.add(id);
                    String path = EXECUTION + '/' + id;
                    var pending = read(executionPost(owner, path + "/submit", Map.of("clientKey", UUID.randomUUID().toString())), 200);
                    int revision = pending.path("revision").asInt();
                    assertEquals(409, executionPost(chief, path + "/decision", decision(revision + 1, true)).statusCode());
                    if ("expired".equals(change)) {
                        jdbc.update("UPDATE exec_replenishment_draft SET expires_at=CURRENT_TIMESTAMP(6)-INTERVAL 1 SECOND WHERE id=?", id);
                    }
                    if ("policy".equals(change)) jdbc.update("UPDATE biz_replenishment_policy SET enabled=FALSE WHERE tenant_id=1");
                    Long permission = jdbc.queryForObject("SELECT id FROM sys_permission WHERE code='replenishment:submit'", Long.class);
                    if ("revoked".equals(change)) jdbc.update("DELETE FROM sys_role_permission WHERE role_id=11 AND permission_id=?", permission);
                    try {
                        var result = read(executionPost(chief, path + "/decision", decision(revision, !"rejected".equals(change))), 200);
                        assertEquals("rejected".equals(change) ? "REJECTED" : "INVALIDATED", result.path("state").asString(), change);
                        assertEquals(0, orders(id));
                    } finally {
                        if ("policy".equals(change)) jdbc.update("UPDATE biz_replenishment_policy SET enabled=TRUE WHERE tenant_id=1");
                        if ("revoked".equals(change)) jdbc.update("INSERT INTO sys_role_permission(role_id,permission_id) VALUES(11,?)", permission);
                    }
                }
            } finally {
                created.forEach(this::cleanupDraft);
                mutation(owner, conversation + atlasRange(), "DELETE", null);
            }
        }
    }

    @Test
    void replenishmentDoesNotRetryWhileTheOriginalAttemptRemainsUnverified() throws Exception {
        policyFixture();
        try (var operator = loggedIn("atlas.ops"); var supervisor = loggedIn("atlas.supervisor")) {
            var owner = operator.client();
            var chief = supervisor.client();
            String conversation = createConversation(owner);
            String id = null;
            try {
                id = replenishmentPreview(owner, conversation).path("id").asString();
                String path = EXECUTION + '/' + id;
                var pending = read(executionPost(owner, path + "/submit", Map.of("clientKey", UUID.randomUUID().toString())), 200);
                int requiredRevision = pending.path("revision").asInt();
                ReplenishmentOperations writer = AopTestUtils.getUltimateTargetObject(replenishment);
                doThrow(new DataAccessResourceFailureException("模拟原执行中断"))
                        .when(writer).create(any(), eq(id), anyInt(), any());
                doThrow(new DataAccessResourceFailureException("模拟原单查询不可用"))
                        .when(writer).receipt(eq(1L), eq(11L), eq(id), anyInt());
                assertEquals(503, executionPost(chief, path + "/decision", decision(requiredRevision, true)).statusCode());
                assertEquals("VERIFYING", read(get(chief, path + atlasRange()), 200).path("state").asString());
                assertEquals(409, executionPost(chief, path + "/recover", Map.of("retry", true)).statusCode());
                assertEquals(0, orders(id));

                // 模拟原进程在持久化领取之后退出。新进程没有活跃领取者，须先按原批准版本核对。
                jdbc.update("UPDATE exec_replenishment_draft SET state='EXECUTING', attempt_token=? WHERE id=?",
                        UUID.randomUUID().toString(), id);
                doCallRealMethod().when(writer).receipt(eq(1L), eq(11L), eq(id), anyInt());
                doCallRealMethod().when(writer).create(any(), eq(id), anyInt(), any());
                var stillUnknown = read(get(chief, path + atlasRange()), 200);
                assertEquals("VERIFYING", stillUnknown.path("state").asString());
                assertEquals("RETRYABLE", read(executionPost(chief, path + "/recover", Map.of("retry", false)), 200).path("state").asString());
                var completed = read(executionPost(chief, path + "/recover", Map.of("retry", true)), 200);
                assertEquals("EXECUTED", completed.path("state").asString());
                assertEquals(1, orders(id));
                assertEquals(completed.path("receipt"), read(get(chief, path + atlasRange()), 200).path("receipt"));
            } finally {
                cleanupDraft(id);
                mutation(owner, conversation + atlasRange(), "DELETE", null);
            }
        }
    }

    /** 仅替换远程知识依赖。真实的 HTTP、AgentScope、业务查询、事务、RBAC 和数据隔离均走原入口。 */
    private void policyFixture() {
        var hit = new KnowledgeQueries.Reference("9001-1", 4001, 5001, 9001, "模拟补货制度.pdf", 1, 2,
                "模拟制度。低于三天预警，目标七天。", 0.9f, KnowledgeQueries.REPLENISHMENT_POLICY);
        doReturn(new KnowledgeQueries.Search(KnowledgeQueries.Status.MATCHED, "TEST_128", List.of(hit)))
                .when(knowledge).searchWithContext(any(), any(), anyString(), anyInt(), isNull(), any());
        doNothing().when(knowledge).requireReferences(any(), anyCollection());
        doNothing().when(AopTestUtils.<KnowledgeQueries>getUltimateTargetObject(knowledge)).lockReferences(any(), anyCollection());
        doNothing().when(knowledge).requirePolicyEvidence(any(), anyString(), anyString());
    }

    private JsonNode replenishmentPreview(HttpClient owner, String conversation) throws Exception {
        String analysis = submit(owner, conversation, "根据公司的补货制度，帮我处理 SKU-A 的库存不足问题。");
        assertEquals("completed", eventNames(events(owner, analysis, 0)).getLast());
        assertEquals("SUGGESTED", task(owner, analysis).path("result").path("advice").path("status").asString());
        return read(executionPost(owner, EXECUTION + "/previews", Map.of("taskId", analysis)), 200);
    }

    private HttpResponse<String> executionPost(HttpClient client, String path, Map<String, Object> fields) throws Exception {
        return executionAsync(client, path, fields).get(15, TimeUnit.SECONDS);
    }

    private java.util.concurrent.CompletableFuture<HttpResponse<String>> executionAsync(HttpClient client, String path,
                                                                                      Map<String, Object> fields) throws Exception {
        return client.sendAsync(executionRequest(client, path, fields), HttpResponse.BodyHandlers.ofString());
    }

    /** 提前取得审批用的 CSRF，避免把慢输出期间的额外读取计为审批耗时。 */
    private HttpRequest executionRequest(HttpClient client, String path, Map<String, Object> fields) throws Exception {
        var payload = new java.util.HashMap<>(fields);
        payload.put("tenantId", 1);
        payload.put("shopId", 11);
        var token = csrf(client);
        return request(path).header("Content-Type", "application/json").header(token.header(), token.value())
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload))).build();
    }

    private Map<String, Object> decision(int revision, boolean approve) {
        return Map.of("revision", revision, "approve", approve, "reason", approve ? "" : "模拟驳回原因");
    }

    private List<String> actions(JsonNode draft) {
        return draft.path("audit").valueStream().map(event -> event.path("actionCode").asString()).toList();
    }

    private int orders(String draft) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM biz_replenishment_order WHERE draft_id=?", Integer.class, draft);
    }

    /** 只清理当前测试直接创建的 UUID，保留之前已复测的真实任务。 */
    private void cleanupDraft(String id) {
        if (id == null) return;
        jdbc.update("DELETE FROM biz_replenishment_order WHERE draft_id=?", id);
        jdbc.update("DELETE FROM exec_replenishment_audit WHERE draft_id=?", id);
        jdbc.update("DELETE FROM exec_replenishment_submission WHERE draft_id=?", id);
        jdbc.update("DELETE FROM exec_replenishment_draft WHERE id=?", id);
    }

    private String createConversation(HttpClient client) throws Exception {
        var payload = "{\"tenantId\":1,\"shopId\":11}";
        var created = read(post(client, "/api/agent/conversations", payload, "application/json", csrf(client)), 201);
        return "/api/agent/conversations/" + created.path("id").asString();
    }

    private String question(String text, String clientId) {
        return json.writeValueAsString(Map.of("tenantId", 1, "shopId", 11, "clientRequestId", clientId, "question", text));
    }

    private String submit(HttpClient client, String conversation, String text) throws Exception {
        return read(post(client, conversation + "/tasks", question(text, UUID.randomUUID().toString()),
                "application/json", csrf(client)), 202).path("id").asString();
    }

    private JsonNode task(HttpClient client, String id) throws Exception {
        return read(get(client, taskPath(id) + atlasRange()), 200);
    }

    private String taskPath(String id) { return "/api/agent/tasks/" + id; }

    /** 读取同一原任务的白名单展示形式，不发送历史引用或业务参数。 */
    private String presentationPath(String conversation, String task, String format) {
        return conversation + "/tasks/" + task + "/presentation/" + format;
    }

    private String atlasRange() { return "?tenantId=1&shopId=11"; }

    private String events(HttpClient client, String id, int cursor) throws Exception {
        var response = get(client, taskPath(id) + "/events" + atlasRange() + "&after=" + cursor);
        assertEquals(200, response.statusCode());
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("text/event-stream"));
        return response.body();
    }

    private List<String> eventNames(String body) {
        return body.lines().filter(line -> line.startsWith("event:")).map(line -> line.substring(6).strip()).toList();
    }

    private BufferedReader openEvents(HttpClient client, String path) throws Exception {
        var response = client.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200, response.statusCode());
        return new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
    }

    private String readEventName(BufferedReader source) throws Exception {
        String line;
        while ((line = source.readLine()) != null) {
            if (line.startsWith("event:")) return line.substring(6).strip();
        }
        return null;
    }

    private HttpResponse<String> mutation(HttpClient client, String path, String method, String payload) throws Exception {
        var token = csrf(client);
        var builder = request(path).header(token.header(), token.value());
        if (payload != null) builder.header("Content-Type", "application/json");
        return client.send(builder.method(method, payload == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(payload)).build(), HttpResponse.BodyHandlers.ofString());
    }

    /** 通过同一真实会话和 CSRF 请求执行单轮问答。 */
    private HttpResponse<String> ask(HttpClient client, long tenantId, long shopId, String question) throws Exception {
        String body = json.writeValueAsString(java.util.Map.of("tenantId", tenantId, "shopId", shopId, "question", question));
        return post(client, "/api/agent/ask", body, "application/json", csrf(client));
    }

    /** 按已执行的工具名读取响应中经服务端确认的事实。 */
    private JsonNode evidence(JsonNode answer, String tool) {
        for (var fact : answer.path("evidence")) {
            if (tool.equals(fact.path("tool").asString())) return fact.path("data");
        }
        throw new AssertionError("Missing evidence for " + tool);
    }

    private BigDecimal sumAmounts(JsonNode items) {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode row : items) sum = sum.add(row.path("amount").decimalValue());
        return sum;
    }

    private JsonNode trendDay(JsonNode response, String day) {
        for (JsonNode row : response.path("trend")) {
            if (day.equals(row.path("date").asString())) return row;
        }
        throw new AssertionError("Missing trend date " + day);
    }

    private Browser loggedIn(String username) throws Exception {
        var browser = browser();
        try {
            assertEquals(204, login(browser.client(), username, loginPassword(), csrf(browser.client())).statusCode());
            return browser;
        } catch (Exception | Error failure) {
            browser.close();
            throw failure;
        }
    }

    private Browser browser() {
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        return new Browser(HttpClient.newBuilder().cookieHandler(cookies).connectTimeout(Duration.ofSeconds(5)).build(), cookies);
    }

    private static String loginPassword() {
        return System.getenv("BIZAGENT_IAM_TEST_LOGIN_PASSWORD");
    }

    private JsonNode read(HttpResponse<String> response, int expected) {
        assertEquals(expected, response.statusCode());
        return json.readTree(response.body());
    }

    private Csrf csrf(HttpClient client) throws Exception {
        var value = read(get(client, "/api/auth/csrf"), 200);
        return new Csrf(value.path("headerName").asString(), value.path("token").asString());
    }

    private HttpResponse<String> login(HttpClient client, String username, String password, Csrf token) throws Exception {
        String form = "username=" + URLEncoder.encode(username, StandardCharsets.UTF_8) + "&password="
                + URLEncoder.encode(password, StandardCharsets.UTF_8);
        return post(client, "/api/auth/login", form, "application/x-www-form-urlencoded", token);
    }

    private HttpResponse<String> selectScope(HttpClient client, long tenantId, Long shopId, Csrf token) throws Exception {
        return post(client, "/api/auth/scope",
                json.writeValueAsString(new Scope(tenantId, shopId)), "application/json", token);
    }

    private HttpResponse<String> post(HttpClient client, String path, String body, String type, Csrf token) throws Exception {
        var builder = request(path).POST(HttpRequest.BodyPublishers.ofString(body));
        if (type != null) builder.header("Content-Type", type);
        if (token != null) builder.header(token.header(), token.value());
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> withCookie(String cookie, String path) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request(path).header("Cookie", cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(8));
    }

    private record Csrf(String header, String value) {}
    private record Scope(long tenantId, Long shopId) {}

    @TestConfiguration(proxyBeanMethods = false)
    static class SlowSseConfiguration {
        @Bean SlowSseOutput slowSseOutput() { return new SlowSseOutput(); }
    }

    /** 仅在测试 Servlet 出口模拟背压。阻塞输出停在事务内的写入处，非阻塞输出报告暂不可写。 */
    static final class SlowSseOutput implements Filter {
        static final String HEADER = "X-Test-Slow-Sse";
        private volatile Gate gate;

        Gate pause(int sockets) {
            return gate = new Gate(UUID.randomUUID().toString(), new CountDownLatch(sockets), new CountDownLatch(1));
        }

        @Override
        public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain) throws IOException, ServletException {
            var active = gate;
            if (active == null || !active.id().equals(((HttpServletRequest) req).getHeader(HEADER))) {
                chain.doFilter(req, res);
                return;
            }
            chain.doFilter(req, new HttpServletResponseWrapper((HttpServletResponse) res) {
                private ServletOutputStream output;

                @Override
                public ServletOutputStream getOutputStream() throws IOException {
                    if (output == null) output = wrap(super.getOutputStream(), active);
                    return output;
                }
            });
        }

        private ServletOutputStream wrap(ServletOutputStream delegate, Gate active) {
            var seen = new AtomicBoolean();
            return new ServletOutputStream() {
                private boolean headersFlushed;

                private void holdBlockingWrite() throws IOException {
                    if (active.release().getCount() == 0 || !TransactionSynchronizationManager.isActualTransactionActive()) return;
                    arrived();
                    try {
                        if (!active.release().await(8, TimeUnit.SECONDS)) throw new IOException("Slow output was not released");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException(interrupted);
                    }
                }

                private void arrived() {
                    if (seen.compareAndSet(false, true)) active.waiting().countDown();
                }

                @Override public boolean isReady() {
                    if (!headersFlushed || active.release().getCount() == 0) return delegate.isReady();
                    arrived();
                    return false;
                }
                @Override public void setWriteListener(WriteListener listener) { delegate.setWriteListener(listener); }
                @Override public void write(int value) throws IOException { holdBlockingWrite(); delegate.write(value); }
                @Override public void write(byte[] bytes, int from, int count) throws IOException {
                    holdBlockingWrite();
                    delegate.write(bytes, from, count);
                }
                @Override public void flush() throws IOException {
                    delegate.flush();
                    headersFlushed = true;
                }
            };
        }

        record Gate(String id, CountDownLatch waiting, CountDownLatch release) {}
    }

    private record Browser(HttpClient client, CookieManager cookies) implements AutoCloseable {

        String sessionCookie() {
            return cookies.getCookieStore().getCookies().stream().filter(cookie -> cookie.getName().equals("JSESSIONID"))
                    .map(cookie -> cookie.getName() + "=" + cookie.getValue()).findFirst().orElseThrow();
        }

        @Override
        public void close() { client.close(); }
    }
}
