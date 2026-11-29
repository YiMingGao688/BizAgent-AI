package com.bizagent.poc.baseline;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;
import jakarta.servlet.ServletContext;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.SpringVersion;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.SpringSecurityCoreVersion;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 使用真实回环 HTTP、嵌入 Tomcat 和独立的 MySQL 8.4.13 验证核心链路。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        useMainMethod = SpringBootTest.UseMainMethod.ALWAYS)
class JavaBaselineIntegrationTest {

    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);
    private static final String SHOP_A_ITEMS = "/api/shops/shop-a/items";

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private Flyway flyway;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JsonMapper json;

    @Autowired
    private ServletContext servletContext;

    @Autowired
    private ProbeInventoryService inventory;

    @Autowired
    private TransactionTemplate transactions;

    private String fixturePassword;

    @BeforeEach
    void seedIsolatedFixtures() {
        fixturePassword = UUID.randomUUID().toString();
        String hash = passwordEncoder.encode(fixturePassword);
        jdbc.update("DELETE FROM poc_item");
        jdbc.update("DELETE FROM poc_account");
        jdbc.update("""
                INSERT INTO poc_account (username, password_hash, tenant_id, shop_id, enabled)
                VALUES ('operator-a', ?, 'tenant-a', 'shop-a', TRUE),
                       ('operator-b', ?, 'tenant-b', 'shop-a', TRUE)
                """, hash, hash);
        jdbc.update("""
                INSERT INTO poc_item (tenant_id, shop_id, sku, units)
                VALUES ('tenant-a', 'shop-a', 'SHARED', 11),
                       ('tenant-a', 'shop-b', 'SHARED', 29),
                       ('tenant-b', 'shop-a', 'SHARED', 47)
                """);
    }

    @Test
    void bootsOnJava21AndRevalidatesFlywayMigration() {
        assertEquals(21, Runtime.version().feature());
        assertEquals("7.0.11", SpringVersion.getVersion());
        assertEquals("7.1.3", SpringSecurityCoreVersion.getVersion());
        assertEquals("3.1.8", json.version().toString());
        assertEquals(6, servletContext.getMajorVersion());
        assertEquals(1, servletContext.getMinorVersion());
        System.out.printf("POC runtime versions: Java %s, Spring %s, Security %s, Jackson databind %s, Servlet %d.%d%n",
                Runtime.version(), SpringVersion.getVersion(), SpringSecurityCoreVersion.getVersion(),
                json.version(), servletContext.getMajorVersion(), servletContext.getMinorVersion());
        assertEquals("8.4.13", jdbc.queryForObject("SELECT VERSION()", String.class));
        assertTrue(Objects.requireNonNull(jdbc.queryForObject("SELECT DATABASE()", String.class))
                .matches("bizagent_poc_[0-9a-f]{12}"));
        assertEquals(0, flyway.migrate().migrationsExecuted);
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history WHERE success = TRUE AND version = '1'",
                Integer.class));
    }

    @Test
    void rejectsAlteredFlywayMigration(@TempDir Path alternativeMigrations) throws IOException {
        String migration;
        try (var stream = getClass().getResourceAsStream("/db/migration/V1__poc_baseline.sql")) {
            migration = new String(Objects.requireNonNull(stream).readAllBytes(), StandardCharsets.UTF_8);
        }
        Files.writeString(alternativeMigrations.resolve("V1__poc_baseline.sql"),
                migration + "\n-- Changed checksum for the POC negative control\n");
        Flyway changed = Flyway.configure()
                .dataSource(dataSource)
                .locations("filesystem:" + alternativeMigrations.toAbsolutePath().toString().replace('\\', '/'))
                .load();

        FlywayValidateException failure = assertThrows(FlywayValidateException.class, changed::validate);
        assertTrue(failure.getMessage().toLowerCase(java.util.Locale.ROOT).contains("checksum mismatch"));
        flyway.validate();
    }

    @Test
    void rejectsAnonymousBusinessRequest() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            assertEquals(401, send(client, request(SHOP_A_ITEMS).GET()).statusCode());
        }
    }

    @Test
    void logsInWithSessionReturnsJsonAndInvalidatesSessionAtLogout() throws Exception {
        try (SessionClient session = newSession()) {
            login(session, "operator-a");
            HttpResponse<String> response = send(session.client(), request(SHOP_A_ITEMS).GET());
            assertEquals(200, response.statusCode());
            assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
            assertSnapshot(json.readTree(response.body()), 11);
            String activeSessionId = sessionId(session);

            Csrf csrf = csrf(session);
            assertEquals(204, send(session.client(), request("/api/logout")
                    .header(csrf.headerName(), csrf.token()).POST(HttpRequest.BodyPublishers.noBody())).statusCode());
            assertEquals(401, send(session.client(), request(SHOP_A_ITEMS).GET()).statusCode());

            try (HttpClient replay = HttpClient.newHttpClient()) {
                assertEquals(401, send(replay, request(SHOP_A_ITEMS)
                        .header("Cookie", "JSESSIONID=" + activeSessionId).GET()).statusCode());
            }
        }
    }

    @Test
    void blocksMissingAndInvalidCsrfAndWritesWithCurrentToken() throws Exception {
        try (SessionClient session = newSession()) {
            login(session, "operator-a");
            String body = "{\"sku\":\"CREATED\",\"units\":7}";

            assertEquals(403, send(session.client(), jsonPost(SHOP_A_ITEMS, body)).statusCode());
            Csrf csrf = csrf(session);
            assertEquals(403, send(session.client(), jsonPost(SHOP_A_ITEMS, body)
                    .header(csrf.headerName(), "invalid")).statusCode());
            assertEquals(0, countSku("CREATED"));

            HttpResponse<String> accepted = send(session.client(), jsonPost(SHOP_A_ITEMS, body)
                    .header(csrf.headerName(), csrf.token()));
            assertEquals(201, accepted.statusCode());
            assertEquals("CREATED", json.readTree(accepted.body()).get("sku").asString());
            assertEquals(1, countSku("CREATED"));
            assertEquals(7, jdbc.queryForObject("""
                    SELECT units FROM poc_item
                    WHERE tenant_id = 'tenant-a' AND shop_id = 'shop-a' AND sku = 'CREATED'
                    """, Integer.class));
        }
    }

    @Test
    void filtersSharedSkuByAuthenticatedTenantAndAuthorizedShop() throws Exception {
        try (SessionClient first = newSession(); SessionClient second = newSession()) {
            login(first, "operator-a");
            login(second, "operator-b");
            HttpResponse<String> response = send(first.client(), request(SHOP_A_ITEMS + "?tenantId=tenant-b")
                    .header("X-Tenant-Id", "tenant-b").GET());
            assertEquals(200, response.statusCode());
            assertSnapshot(json.readTree(response.body()), 11);

            HttpResponse<String> otherTenant = send(second.client(), request(SHOP_A_ITEMS).GET());
            assertEquals(200, otherTenant.statusCode());
            assertSnapshot(json.readTree(otherTenant.body()), 47);
            assertEquals(403, send(first.client(), request("/api/shops/shop-b/items").GET()).statusCode());

            Csrf csrf = csrf(first);
            assertEquals(403, send(first.client(),
                    jsonPost("/api/shops/shop-b/items", "{\"sku\":\"DENIED\",\"units\":1}")
                            .header(csrf.headerName(), csrf.token())).statusCode());
            assertEquals(0, countSku("DENIED"));
        }
    }

    @Test
    void refusesExistingSessionAfterAccountIsDisabled() throws Exception {
        try (SessionClient session = newSession()) {
            login(session, "operator-a");
            assertEquals(200, send(session.client(), request(SHOP_A_ITEMS).GET()).statusCode());
            Csrf csrf = csrf(session);
            assertEquals(1, jdbc.update("UPDATE poc_account SET enabled = FALSE WHERE username = 'operator-a'"));

            assertEquals(403, send(session.client(), request(SHOP_A_ITEMS).GET()).statusCode());
            assertEquals(403, send(session.client(), jsonPost(SHOP_A_ITEMS, "{\"sku\":\"DISABLED\",\"units\":1}")
                    .header(csrf.headerName(), csrf.token())).statusCode());
            assertEquals(0, countSku("DISABLED"));
        }
    }

    @Test
    void rollsBackARealMyBatisPlusInsertOnTransactionFailure() {
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> transactions.executeWithoutResult(status -> {
                    inventory.create("operator-a", "shop-a", "ROLLBACK", 5);
                    assertEquals(1, countSku("ROLLBACK"));
                    throw new IllegalStateException("rollback probe");
                }));
        assertEquals("rollback probe", failure.getMessage());
        assertEquals(0, countSku("ROLLBACK"));
        assertEquals(3, countSku("SHARED"));
    }

    private int countSku(String sku) {
        return Objects.requireNonNull(
                jdbc.queryForObject("SELECT COUNT(*) FROM poc_item WHERE sku = ?", Integer.class, sku));
    }

    private void assertSnapshot(JsonNode result, int expectedUnits) {
        assertEquals("shop-a", result.get("shopId").asString());
        assertEquals(expectedUnits, result.get("totalUnits").asInt());
        assertEquals(1, result.get("items").size());
        assertEquals("SHARED", result.at("/items/0/sku").asString());
        assertEquals(expectedUnits, result.at("/items/0/units").asInt());
        assertFalse(result.has("passwordHash"));
    }

    private SessionClient newSession() {
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        return new SessionClient(cookies, HttpClient.newBuilder()
                .cookieHandler(cookies).connectTimeout(HTTP_TIMEOUT).build());
    }

    private void login(SessionClient session, String username) throws Exception {
        Csrf csrf = csrf(session);
        String preLoginId = sessionId(session);
        String form = "username=" + URLEncoder.encode(username, StandardCharsets.UTF_8)
                + "&password=" + URLEncoder.encode(fixturePassword, StandardCharsets.UTF_8);
        HttpResponse<String> response = send(session.client(), request("/api/login")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header(csrf.headerName(), csrf.token())
                .POST(HttpRequest.BodyPublishers.ofString(form)));
        assertEquals(204, response.statusCode());
        assertFalse(preLoginId.equals(sessionId(session)), "Login must rotate the session identifier");
    }

    private Csrf csrf(SessionClient session) throws Exception {
        HttpResponse<String> response = send(session.client(), request("/api/csrf").GET());
        assertEquals(200, response.statusCode());
        JsonNode payload = json.readTree(response.body());
        assertNotNull(payload.get("token"));
        return new Csrf(payload.get("headerName").asString(), payload.get("token").asString());
    }

    private String sessionId(SessionClient session) {
        return session.cookies().getCookieStore().getCookies().stream()
                .filter(cookie -> cookie.getName().equals("JSESSIONID"))
                .findFirst().orElseThrow().getValue();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(HTTP_TIMEOUT);
    }

    private HttpRequest.Builder jsonPost(String path, String body) {
        return request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
    }

    private HttpResponse<String> send(HttpClient client, HttpRequest.Builder request)
            throws IOException, InterruptedException {
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private record Csrf(String headerName, String token) {
    }

    private record SessionClient(CookieManager cookies, HttpClient client) implements AutoCloseable {
        @Override
        public void close() {
            client.close();
        }
    }
}
