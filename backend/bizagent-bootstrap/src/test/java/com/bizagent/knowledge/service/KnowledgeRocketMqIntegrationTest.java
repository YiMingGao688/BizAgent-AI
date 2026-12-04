package com.bizagent.knowledge.service;

import com.bizagent.bootstrap.BizAgentApplication;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 真实 MySQL、RocketMQ、MinIO、Milvus。只在 Embedding 适配边界注入确定性错误。 */
@SpringBootTest(classes = BizAgentApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
@EnabledIfEnvironmentVariable(named = "BIZAGENT_MQ_TEST", matches = "true")
class KnowledgeRocketMqIntegrationTest {
    private static final String SCOPE = "?tenantId=1&shopId=11";
    private static final String TEXT = "SKU-A stock count and inventory snapshot for warehouse 11.";

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry options) {
        String port = System.getenv().getOrDefault("BIZAGENT_IAM_TEST_DB_PORT", "33367");
        options.add("spring.datasource.url", () -> "jdbc:mysql://127.0.0.1:" + port
                + "/bizagent_kb_mq_test?sslMode=DISABLED&allowPublicKeyRetrieval=true&connectionTimeZone=UTC");
        options.add("spring.datasource.username", () -> "bizagent_test");
        options.add("spring.datasource.password", () -> System.getenv("BIZAGENT_IAM_TEST_DB_PASSWORD"));
        options.add("bizagent.iam.seed-password", () -> System.getenv("BIZAGENT_IAM_TEST_LOGIN_PASSWORD"));
        options.add("bizagent.ai.mode", () -> "controlled");
        options.add("bizagent.knowledge.ingest.transport", () -> "rocketmq");
        options.add("bizagent.knowledge.ingest.endpoint", KnowledgeRocketMqIntegrationTest::mqEndpoint);
        options.add("bizagent.knowledge.ingest.retry-seconds", () -> 1);
        options.add("bizagent.knowledge.embedding.mode", () -> "test");
        options.add("bizagent.knowledge.minio.url", () -> "http://127.0.0.1:" + testPort("MINIO", 19000));
        options.add("bizagent.knowledge.minio.bucket", () -> "bizagent-r11-mq");
        options.add("bizagent.knowledge.milvus.url", () -> "http://127.0.0.1:" + testPort("MILVUS", 29530));
        options.add("bizagent.knowledge.milvus.database", () -> "bizagent_r11_mq");
    }

    /** 可切换隔离 Compose 的回环端口，测试不会向工程外部服务发请求。 */
    private static int testPort(String service, int fallback) {
        int port = Integer.parseInt(System.getenv().getOrDefault("BIZAGENT_MQ_TEST_" + service + "_PORT", Integer.toString(fallback)));
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid test port");
        return port;
    }

    private static String mqEndpoint() {
        return "127.0.0.1:" + testPort("BROKER", 28081);
    }

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper json;
    @MockitoSpyBean EmbeddingVectors embeddings;

    @Test
    void actualBrokerReplaysDuplicatesAndNeverRevivesRetiredOrDeletedVersions() throws Exception {
        try (var admin = login("atlas.admin"); var foreign = login("boreal.admin"); var reader = login("atlas.ops")) {
            long library = library(admin);
            byte[] original = pdf(TEXT);
            var first = upload(admin, "/libraries/" + library + "/documents", original, "MQ 版本实测.pdf");
            long doc = first.path("id").asLong();
            var ready = await(admin, doc, version -> version.path("status").asText().equals("READY"));
            long initial = ready.path("id").asLong();
            String oldEvent = eventId(initial);
            assertArrayEquals(original, request(admin, "GET", "/api/knowledge/versions/" + initial + "/file" + SCOPE, null, null).body());
            var result = read(write(reader, "/search" + SCOPE, Map.of("query", TEXT, "libraryId", library)), 200);
            assertEquals(initial, result.path("references").get(0).path("versionId").asLong());
            assertEquals(1, result.path("references").get(0).path("page").asInt());
            assertEquals(404, request(foreign, "GET", "/api/knowledge/documents/" + doc + "?tenantId=2&shopId=21", null, null).statusCode());
            assertEquals(403, write(reader, "/documents/" + doc + "/versions/" + initial + "/retry" + SCOPE, Map.of()).statusCode());
            replay(oldEvent, 2);

            upload(admin, "/documents/" + doc + "/versions", pdf(TEXT + " Revised inventory."), "MQ 版本实测.pdf");
            var newer = await(admin, doc, v -> v.path("status").asText().equals("READY") && v.path("version").asInt() == 2);
            long replacement = newer.path("id").asLong();
            replay(oldEvent, 1);
            assertEquals(404, request(admin, "GET", "/api/knowledge/versions/" + initial + "/file" + SCOPE, null, null).statusCode());
            assertEquals("RETIRED", scalar("SELECT status FROM kb_version WHERE id=?", initial));
            assertEquals(1, attempts(initial));
            assertEquals(1, attempts(replacement));
            assertEquals(202, mutation(admin, "DELETE", "/documents/" + doc + SCOPE, null, null).statusCode());
            replay(eventId(replacement), 1);
            assertEquals(404, request(admin, "GET", "/api/knowledge/versions/" + replacement + "/file" + SCOPE, null, null).statusCode());
            assertEquals(1, attempts(replacement));
            assertNull(jdbc.queryForObject("SELECT active_version_id FROM kb_document WHERE id=?", Long.class, doc));
        }
    }

    @Test
    void temporaryEmbeddingFailuresBackOffAndThenPublish() throws Exception {
        var calls = new AtomicInteger();
        doAnswer(call -> switch (calls.incrementAndGet()) {
            case 1 -> throw new KnowledgeUnavailable("EMBEDDING_RATE_LIMITED");
            case 2 -> throw new KnowledgeUnavailable("EMBEDDING_TIMEOUT");
            default -> call.callRealMethod();
        }).when(embeddings).encode(anyList(), eq(false), any(), any());
        try (var admin = login("atlas.admin")) {
            long lib = library(admin);
            long doc = upload(admin, "/libraries/" + lib + "/documents", pdf(TEXT), "MQ 临时嵌入故障.pdf").path("id").asLong();
            var ready = await(admin, doc, v -> v.path("status").asText().equals("READY"));
            assertEquals(3, ready.path("attempts").asInt());
            assertEquals(3, calls.get());
            var reasons = jdbc.queryForList("SELECT reason FROM ai_trace_stage WHERE trace_id=? AND stage='INGEST_RETRY' ORDER BY id",
                    String.class, ready.path("traceId").asText());
            assertEquals(java.util.List.of("EMBEDDING_RATE_LIMITED", "EMBEDDING_TIMEOUT"), reasons);
        }
    }

    @Test
    void exhaustedTaskPublishesDeadLetterAndManualRetryUsesNewDispatch() throws Exception {
        doThrow(new KnowledgeUnavailable("EMBEDDING_RATE_LIMITED")).when(embeddings).encode(anyList(), eq(false), any(), any());
        try (var admin = login("atlas.admin")) {
            long lib = library(admin);
            long doc = upload(admin, "/libraries/" + lib + "/documents", pdf(TEXT), "MQ 死信实测.pdf").path("id").asLong();
            var failed = await(admin, doc, v -> v.path("status").asText().equals("FAILED"));
            long version = failed.path("id").asLong();
            String rejected = eventId(version);
            assertEquals(3, failed.path("attempts").asInt());
            assertTrue(failed.path("retryAllowed").asBoolean());
            long until = System.nanoTime() + Duration.ofSeconds(10).toNanos();
            while (System.nanoTime() < until && sentDead(version) == 0) Thread.sleep(100);
            assertEquals(1, sentDead(version));
            doCallRealMethod().when(embeddings).encode(anyList(), eq(false), any(), any());
            read(write(admin, "/documents/" + doc + "/versions/" + version + "/retry" + SCOPE, Map.of()), 202);
            replay(rejected, 1);
            var ready = await(admin, doc, v -> v.path("status").asText().equals("READY"));
            assertEquals(version, ready.path("id").asLong());
            assertEquals(4, ready.path("attempts").asInt());
            assertNotEquals(rejected, eventId(version));
        }
    }

    @Test
    void ambiguousPaidTimeoutNeverReplaysAndRevokedActorCannotPublish() throws Exception {
        doAnswer(call -> {
            // 模拟供应商已经可能收到请求，此处不出网、不消耗任何额度。
            call.<Runnable>getArgument(3).run();
            throw new KnowledgeUnavailable("EMBEDDING_TIMEOUT");
        }).when(embeddings).encode(anyList(), eq(false), any(), any());
        try (var admin = login("atlas.admin")) {
            long lib = library(admin);
            byte[] raw = pdf(TEXT);
            long doc = upload(admin, "/libraries/" + lib + "/documents", raw, "MQ 待核对用量.pdf").path("id").asLong();
            var failure = await(admin, doc, v -> v.path("status").asText().equals("FAILED"));
            long ver = failure.path("id").asLong();
            assertEquals("EMBEDDING_REVIEW_REQUIRED", failure.path("error").asText());
            assertFalse(failure.path("retryAllowed").asBoolean());
            assertEquals(409, write(admin, "/documents/" + doc + "/versions/" + ver + "/retry" + SCOPE, Map.of()).statusCode());
            assertEquals(409, uploadResponse(admin, "/libraries/" + lib + "/documents", raw, "MQ 待核对用量.pdf").statusCode());
            replay(eventId(ver), 1);
            assertEquals(1, attempts(ver));

            var working = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            doAnswer(call -> {
                working.countDown();
                assertTrue(release.await(8, TimeUnit.SECONDS));
                return call.callRealMethod();
            }).when(embeddings).encode(anyList(), eq(false), any(), any());
            long pending = upload(admin, "/libraries/" + lib + "/documents", raw, "MQ 授权撤销实测.pdf")
                    .path("versions").get(0).path("id").asLong();
            assertTrue(working.await(8, TimeUnit.SECONDS));
            assertEquals(1, jdbc.update("UPDATE sys_user SET enabled=FALSE WHERE username='atlas.admin' AND enabled=TRUE"));
            try {
                release.countDown();
                long until = System.nanoTime() + Duration.ofSeconds(8).toNanos();
                while (System.nanoTime() < until && !"FAILED".equals(scalar("SELECT status FROM kb_version WHERE id=?", pending))) Thread.sleep(100);
                assertEquals("FAILED", scalar("SELECT status FROM kb_version WHERE id=?", pending));
                assertEquals("DENIED", scalar("SELECT error_code FROM kb_ingest_task WHERE version_id=?", pending));
            } finally {
                jdbc.update("UPDATE sys_user SET enabled=TRUE WHERE username='atlas.admin'");
            }
        }
    }

    @Test
    void completedEmbeddingBatchSurvivesExhaustedBudgetAndIsNotSentTwice() throws Exception {
        var budgetRestored = new AtomicBoolean();
        var firstBatch = new AtomicInteger();
        var lastBatch = new AtomicInteger();
        doAnswer(call -> {
            if (call.<List<String>>getArgument(0).size() == EmbeddingVectors.BATCH) {
                firstBatch.incrementAndGet();
                call.<Runnable>getArgument(3).run();
            } else {
                if (!budgetRestored.get()) throw new KnowledgeUnavailable("EMBEDDING_BUDGET_EXHAUSTED");
                lastBatch.incrementAndGet();
                call.<Runnable>getArgument(3).run();
            }
            return call.callRealMethod();
        }).when(embeddings).encode(anyList(), eq(false), any(), any());
        try (var admin = login("atlas.admin")) {
            long lib = library(admin);
            long doc = upload(admin, "/libraries/" + lib + "/documents", pdf(TEXT, 11), "MQ 部分批次恢复.pdf").path("id").asLong();
            var stopped = await(admin, doc, v -> v.path("status").asText().equals("FAILED"));
            long id = stopped.path("id").asLong();
            assertEquals("EMBEDDING_BUDGET_EXHAUSTED", stopped.path("error").asText());
            assertTrue(stopped.path("retryAllowed").asBoolean());
            assertFalse(stopped.path("paidReviewRequired").asBoolean());
            assertEquals(1, checkpoints(id));
            budgetRestored.set(true);
            read(write(admin, "/documents/" + doc + "/versions/" + id + "/retry" + SCOPE, Map.of()), 202);
            var finished = await(admin, doc, v -> v.path("status").asText().equals("READY"));
            assertEquals(11, finished.path("chunks").asInt());
            assertEquals(1, firstBatch.get());
            assertEquals(1, lastBatch.get());
            assertEquals(0, checkpoints(id));
        }
    }

    @Test
    void anEndedUnknownCallRequiresExplicitAuditedReviewBeforeRetry() throws Exception {
        doAnswer(call -> {
            call.<Runnable>getArgument(3).run();
            throw new KnowledgeUnavailable("EMBEDDING_TIMEOUT");
        }).when(embeddings).encode(anyList(), eq(false), any(), any());
        try (var admin = login("atlas.admin"); var operator = login("atlas.ops")) {
            long lib = library(admin);
            long doc = upload(admin, "/libraries/" + lib + "/documents", pdf(TEXT), "MQ 账单核对恢复.pdf").path("id").asLong();
            var stopped = await(admin, doc, v -> v.path("status").asText().equals("FAILED"));
            long id = stopped.path("id").asLong();
            var path = "/documents/" + doc + "/versions/" + id + "/retry" + SCOPE;
            assertTrue(stopped.path("paidReviewRequired").asBoolean());
            assertEquals(409, write(admin, path, Map.of()).statusCode());
            // 旧格式接受部分不带 sk- 前缀的凭据。所有反例均为生成的测试值。
            for (String sensitive : List.of("sk-" + "a1".repeat(16), "a7".repeat(24), "f8".repeat(32),
                    "service_" + "Ab9".repeat(12), "fixtureA.fixtureB.fixtureC", "BILL-" + "c9".repeat(24),
                    "TICKET-20261201-" + "1".repeat(36), "123456", "invalid reference")) {
                var rejected = write(admin, path, Map.of("providerReference", sensitive));
                assertEquals(400, rejected.statusCode());
                assertFalse(new String(rejected.body(), StandardCharsets.UTF_8).contains(sensitive));
            }
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM kb_paid_retry_review WHERE version_id=?", Integer.class, id));
            assertEquals(1, attempts(id));
            String reference = "BILL-20261201-0001";
            assertEquals(403, write(operator, path, Map.of("providerReference", reference)).statusCode());
            doCallRealMethod().when(embeddings).encode(anyList(), eq(false), any(), any());
            read(write(admin, path, Map.of("providerReference", reference)), 202);
            var finished = await(admin, doc, v -> v.path("status").asText().equals("READY"));
            assertEquals(2, finished.path("attempts").asInt());
            assertEquals(1, jdbc.queryForObject("""
                    SELECT COUNT(*) FROM kb_paid_retry_review r JOIN sys_user u ON u.id=r.reviewer_id
                    WHERE r.version_id=? AND r.previous_trace_id=? AND r.retry_trace_id=?
                      AND r.provider_reference=? AND u.username='atlas.admin'
                    """, Integer.class, id, stopped.path("traceId").asText(), finished.path("traceId").asText(), reference));
        }
    }

    private int checkpoints(long version) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM kb_embedding_batch WHERE version_id=?", Integer.class, version);
    }

    private long library(HttpClient client) throws Exception {
        return read(write(client, "/libraries" + SCOPE,
                Map.of("name", "MQ 回归 " + UUID.randomUUID(), "adminOnly", false)), 201).path("id").asLong();
    }

    private JsonNode upload(HttpClient client, String endpoint, byte[] raw, String name) throws Exception {
        return read(uploadResponse(client, endpoint, raw, name), 202);
    }

    private HttpResponse<byte[]> uploadResponse(HttpClient client, String endpoint, byte[] raw, String name) throws Exception {
        String boundary = "bizagent-" + UUID.randomUUID();
        var body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name
                + "\"\r\nContent-Type: application/pdf\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(raw);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        return mutation(client, "POST", endpoint + SCOPE, "multipart/form-data; boundary=" + boundary, body.toByteArray());
    }

    private JsonNode await(HttpClient client, long doc, Predicate<JsonNode> condition) throws Exception {
        var until = System.nanoTime() + Duration.ofSeconds(42).toNanos();
        JsonNode version = null;
        do {
            version = read(request(client, "GET", "/api/knowledge/documents/" + doc + SCOPE, null, null), 200)
                    .path("versions").get(0);
            if (condition.test(version)) return version;
            Thread.sleep(160);
        } while (System.nanoTime() < until);
        throw new AssertionError("Ingestion did not reach expected state: " + version);
    }

    private byte[] pdf(String text) throws Exception {
        return pdf(text, 1);
    }

    private byte[] pdf(String text, int pages) throws Exception {
        try (var document = new PDDocument(); var output = new ByteArrayOutputStream()) {
            for (int pageNumber = 1; pageNumber <= pages; pageNumber++) {
                var page = new PDPage();
                document.addPage(page);
                try (var stream = new PDPageContentStream(document, page)) {
                    stream.beginText();
                    stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    stream.newLineAtOffset(40, 700);
                    stream.showText(pages == 1 ? text : text + " Page " + pageNumber + ".");
                    stream.endText();
                }
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private void replay(String id, int times) throws Exception {
        var factory = ClientServiceProvider.loadService();
        var configuration = ClientConfiguration.newBuilder().setEndpoints(mqEndpoint()).enableSsl(false)
                .setRequestTimeout(Duration.ofSeconds(3)).setMaxStartupAttempts(1).build();
        try (var sender = factory.newProducerBuilder().setClientConfiguration(configuration).setTopics(KnowledgeRocketMq.INGEST)
                .setMaxAttempts(1).build()) {
            for (int index = 0; index < times; index++) {
                assertNotNull(sender.send(factory.newMessageBuilder().setTopic(KnowledgeRocketMq.INGEST)
                        .setKeys(id).setBody(id.getBytes(StandardCharsets.US_ASCII)).build()).getMessageId());
            }
        }
    }

    private int sentDead(long version) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM kb_ingest_outbox WHERE version_id=? AND kind='DEAD' AND state='SENT'", Integer.class, version);
    }

    private int attempts(long version) {
        return jdbc.queryForObject("SELECT attempts FROM kb_ingest_task WHERE version_id=?", Integer.class, version);
    }

    private String eventId(long version) { return scalar("SELECT dispatch_id FROM kb_ingest_task WHERE version_id=?", version); }

    private String scalar(String sql, long id) { return jdbc.queryForObject(sql, String.class, id); }

    private HttpClient login(String user) throws Exception {
        var client = HttpClient.newBuilder().cookieHandler(new CookieManager()).connectTimeout(Duration.ofSeconds(4)).build();
        var login = form(user, System.getenv("BIZAGENT_IAM_TEST_LOGIN_PASSWORD"));
        assertEquals(204, mutation(client, "POST", "/auth/login", "application/x-www-form-urlencoded", login.getBytes(StandardCharsets.UTF_8)).statusCode());
        return client;
    }

    private String form(String user, String password) {
        return "username=" + URLEncoder.encode(user, StandardCharsets.UTF_8) + "&password=" + URLEncoder.encode(password, StandardCharsets.UTF_8);
    }

    private HttpResponse<byte[]> write(HttpClient client, String route, Object body) throws Exception {
        return mutation(client, "POST", route, "application/json", json.writeValueAsBytes(body));
    }

    private HttpResponse<byte[]> mutation(HttpClient client, String method, String route, String type, byte[] bytes) throws Exception {
        var csrf = read(request(client, "GET", "/api/auth/csrf", null, null), 200);
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + (route.startsWith("/auth/") ? "" : "/knowledge") + route))
                .timeout(Duration.ofSeconds(15)).header(csrf.path("headerName").asText(), csrf.path("token").asText());
        if (type != null) builder.header("Content-Type", type);
        return client.send(builder.method(method, bytes == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(bytes)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<byte[]> request(HttpClient client, String method, String route, String type, byte[] body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + route)).timeout(Duration.ofSeconds(12));
        if (type != null) builder.header("Content-Type", type);
        return client.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private JsonNode read(HttpResponse<byte[]> response, int status) {
        assertEquals(status, response.statusCode());
        return json.readTree(response.body());
    }
}
