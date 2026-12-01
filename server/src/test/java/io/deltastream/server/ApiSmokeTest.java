package io.deltastream.server;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"deltastream.agent.mode=mock", "deltastream.partitions=2"})
class ApiSmokeTest {
    @Value("${local.server.port}")
    int port;

    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void endToEndThroughTheApi() throws Exception {
        assertThat(get("/api/summary").body()).contains("\"openBreaks\":8");
        assertThat(get("/api/positions").statusCode()).isEqualTo(200);
        assertThat(get("/api/breaks").body()).contains("BRK-008");

        HttpResponse<String> booked = post("/api/trades",
                "{\"ticker\":\"SAGE\",\"side\":\"SELL\",\"quantity\":1500,\"product\":\"CFD\",\"spreadBps\":60}");
        assertThat(booked.statusCode()).isEqualTo(200);
        assertThat(booked.body()).contains("\"side\":\"SHORT\"");

        assertThat(post("/api/eod", "").body()).contains("businessDate");
        assertThat(post("/api/replay?partitions=5", "").body()).contains("\"matches\":true");

        HttpResponse<String> inv = post("/api/agent/investigate/BRK-001", "");
        assertThat(inv.body()).contains("\"finding\"").contains("mock-playbook");

        assertThat(post("/api/trades", "{\"ticker\":\"NOPE\",\"quantity\":1}").statusCode()).isEqualTo(400);
        assertThat(get("/api/metrics").body()).contains("processedPerPartition");
    }
}
