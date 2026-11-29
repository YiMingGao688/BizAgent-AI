package com.bizagent.bootstrap;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("demo")
class DemoDashboardTest {

    @LocalServerPort
    int port;

    @Autowired
    JsonMapper json;

    @Test
    void defaultWeekReconcilesTrendCompositionAndMetrics() throws Exception {
        try (var client = client()) {
            var response = get(client, "/api/dashboard");
            assertEquals(200, response.statusCode());
            assertTrue(response.headers().firstValue("content-type").orElse("").startsWith("application/json"));
            var body = json.readTree(response.body());

            assertEquals("DEMO", body.path("source").asString());
            assertEquals("demo-shop", body.path("shop").path("code").asString());
            assertEquals("2026-11-20", body.path("currentRange").path("start").asString());
            assertEquals("2026-11-26", body.path("currentRange").path("end").asString());
            assertEquals("2026-11-13", body.path("previousRange").path("start").asString());
            assertEquals("2026-11-19", body.path("previousRange").path("end").asString());

            var trend = body.path("trend");
            var composition = body.path("composition");
            var revenue = body.path("metrics").get(0).path("value").decimalValue();
            assertEquals(0, BigDecimal.valueOf(186420).compareTo(revenue));
            assertEquals(0, revenue.compareTo(total(trend)));
            assertEquals(0, revenue.compareTo(total(composition)));
            assertEquals(3862, body.path("metrics").get(1).path("value").asInt());
            int customers = body.path("metrics").get(2).path("value").asInt();
            assertTrue(customers > 0 && customers < 3862);
            assertEquals(12, body.path("metrics").get(3).path("value").asInt());
            assertEquals(7, trend.size());
            assertEquals(5, body.path("products").size());
            assertTrue(body.path("products").get(0).path("units").asInt()
                    > body.path("products").get(4).path("units").asInt());
        }
    }

    @Test
    void periodSwitchUpdatesDatesTrendAndAggregate() throws Exception {
        try (var client = client()) {
            var month = json.readTree(get(client, "/api/dashboard?period=month").body());
            var thirty = json.readTree(get(client, "/api/dashboard?period=30d").body());
            assertEquals("2026-11-01", month.path("currentRange").path("start").asString());
            assertEquals(26, month.path("trend").size());
            assertEquals("2026-10-28", thirty.path("currentRange").path("start").asString());
            assertEquals(30, thirty.path("trend").size());
            assertTrue(total(thirty.path("trend")).compareTo(total(month.path("trend"))) > 0);
        }
    }

    @Test
    void invalidPeriodReturnsPublicError() throws Exception {
        try (var client = client()) {
            var response = get(client, "/api/dashboard?period=1yr");
            assertEquals(400, response.statusCode());
            assertEquals("INVALID_REQUEST", json.readTree(response.body()).path("code").asString());
        }
    }

    @Test
    void demoOnlyAllowsDashboardRead() throws Exception {
        try (var client = client()) {
            var post = HttpRequest.newBuilder(uri("/api/dashboard"))
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            assertEquals(403, client.send(post, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(401, get(client, "/api/orders").statusCode());
        }
    }

    private BigDecimal total(JsonNode points) {
        BigDecimal result = BigDecimal.ZERO;
        for (JsonNode point : points) {
            result = result.add(point.path("amount").decimalValue());
        }
        return result;
    }

    private HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    private HttpResponse<String> get(HttpClient client, String path) throws Exception {
        var request = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(5)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
