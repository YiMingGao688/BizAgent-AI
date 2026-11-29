package com.bizagent.poc.agentscope;

import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

import com.bizagent.poc.agentscope.ProbeProtocol.Result;
import com.bizagent.poc.agentscope.ProbeProtocol.SaleState;
import com.bizagent.poc.agentscope.ProbeProtocol.Status;

import static com.bizagent.poc.agentscope.FixtureDirectory.*;
import static com.bizagent.poc.agentscope.HarnessPositiveTest.WAIT;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProbeMvcTest {

    private static final String FIXTURE_PASSWORD = UUID.randomUUID().toString();
    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(5);

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper mvcJson;

    @Autowired
    ProbeRunner runner;

    @Autowired
    FixtureDirectory directory;

    @DynamicPropertySource
    static void temporaryLogins(DynamicPropertyRegistry properties) {
        properties.add("poc.fixture-login", () -> FIXTURE_PASSWORD);
    }

    @Test
    void jacksonTwoAndThreeCoexistAcrossActualMvcAndHarnessCalls() throws Exception {
        var sdkJson = new com.fasterxml.jackson.databind.ObjectMapper();
        assertEquals("2.21.8", sdkJson.version().toString());
        assertEquals("3.1.8", mvcJson.version().toString());
        assertEquals(21, Runtime.version().feature());
        var model = HarnessPositiveTest.bothToolsModel();
        var run = runner.start(ALICE, "mvc", "第一项核对库存，第二项查询销售", model);
        assertEquals(Status.SUCCESS, run.await(WAIT).status(), run.result().summary());

        String path = "/api/runs/" + run.id();
        try (HttpClient anonymous = HttpClient.newHttpClient();
             HttpClient owner = sessionClient();
             HttpClient otherTenant = sessionClient()) {
            assertEquals(401, send(anonymous, request(path).GET()).statusCode());

            login(owner, ALICE.userId());
            var response = send(owner, request(path).GET());
            assertEquals(200, response.statusCode());
            assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"));
            var tree = mvcJson.readTree(response.body());
            assertEquals(Set.of("requestId", "status", "summary", "evidence", "data"), Set.copyOf(tree.propertyNames()));
            assertTrue(response.body().contains("\"grossPaid\":1288.30"));
            assertTrue(response.body().contains("\"date\":\"2026-11-20\""));
            assertTrue(response.body().contains("\"saleState\":\"PAID\""));
            var decoded = mvcJson.readValue(response.body(), Result.class);
            assertEquals(run.result(), decoded);
            var sales = decoded.data().stream().filter(fact -> fact.tool().equals(SALES)).findFirst().orElseThrow();
            assertEquals(LocalDate.of(2026, 11, 20), sales.date());
            assertEquals(new BigDecimal("1288.30"), sales.grossPaid());
            assertEquals(SaleState.PAID, sales.saleState());

            login(otherTenant, BOB.userId());
            assertEquals(403, send(otherTenant, request(path).GET()).statusCode());
            directory.revoke(ALICE);
            assertEquals(403, send(owner, request(path).GET()).statusCode());
            assertEquals(2, model.requests.get());
        }
        System.out.printf("POC-02 runtime: Jackson SDK %s, MVC %s, Java %d%n",
                sdkJson.version(), mvcJson.version(), Runtime.version().feature());
    }

    @Test
    void dashScopeAdapterBuildsWithoutProviderCall() {
        var adapter = QwenCandidate.build("offline-builder-fixture", "qwen-plus");
        assertEquals("qwen-plus", adapter.getModelName());
        assertThrows(IllegalArgumentException.class, () -> QwenCandidate.build("", "qwen-plus"));
    }

    private HttpClient sessionClient() {
        return HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT)
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    }

    private void login(HttpClient client, String login) throws Exception {
        var csrf = send(client, request("/api/csrf").GET());
        assertEquals(200, csrf.statusCode());
        var token = mvcJson.readTree(csrf.body());
        String form = "username=" + URLEncoder.encode(login, StandardCharsets.UTF_8)
                + "&password=" + URLEncoder.encode(FIXTURE_PASSWORD, StandardCharsets.UTF_8);
        var response = send(client, request("/api/login")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header(token.get("headerName").asString(), token.get("token").asString())
                .POST(HttpRequest.BodyPublishers.ofString(form)));
        assertEquals(204, response.statusCode());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(HTTP_TIMEOUT);
    }

    private HttpResponse<String> send(HttpClient client, HttpRequest.Builder builder) throws Exception {
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
