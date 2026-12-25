package io.github.guseoh.scree.server.http;

import io.github.guseoh.scree.server.ScreeServer;
import io.github.guseoh.scree.server.ScreeServer.ScreeServerConfig;
import io.github.guseoh.scree.server.control.DemoCaptureSeeder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class ReportExportAndImportHttpTest {
    private static final JsonMapper JSON = new JsonMapper();

    @Test
    void exportsMarkdownReportsAndImportsRawJsonlViaRestApi(@TempDir Path tempDir) throws Exception {
        ScreeServerConfig cfg = new ScreeServerConfig(
                "127.0.0.1", 0, tempDir, "http://127.0.0.1:1/internal/scree", null, Duration.ofMillis(200));
        HttpClient client = HttpClient.newHttpClient();

        try (ScreeServer server = ScreeServer.start(cfg)) {
            // Seed demo captures first
            HttpResponse<String> seedResp = client.send(
                    HttpRequest.newBuilder(URI.create(server.baseUrl() + "/api/demo/seed"))
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, seedResp.statusCode());

            // 1. Export single capture Markdown report
            HttpResponse<String> mdResp = client.send(
                    HttpRequest.newBuilder(URI.create(
                                    server.baseUrl() + "/api/captures/" + DemoCaptureSeeder.BEFORE_ID + "/export/markdown"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, mdResp.statusCode());
            assertTrue(mdResp.headers().firstValue("Content-Type").orElse("").contains("text/markdown"));
            assertTrue(mdResp.body().contains("# Scree Connection Pool Analysis"));
            assertTrue(mdResp.body().contains("EXTERNAL_IO_OBSERVED"));

            // 2. Export compare Markdown report
            HttpResponse<String> cmpMdResp = client.send(
                    HttpRequest.newBuilder(URI.create(
                                    server.baseUrl() + "/api/compare/export/markdown?base="
                                            + DemoCaptureSeeder.BEFORE_ID + "&target=" + DemoCaptureSeeder.AFTER_ID))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, cmpMdResp.statusCode());
            assertTrue(cmpMdResp.body().contains("# Scree Before-After Comparison"));
            assertTrue(cmpMdResp.body().contains("P95 Acquire Wait"));

            // 3. Import raw JSONL file (re-importing existing captureId creates unique non-colliding copy)
            Path rawJsonl = tempDir.resolve("captures").resolve(DemoCaptureSeeder.AFTER_ID).resolve("events.jsonl");
            String payload = Files.readString(rawJsonl, StandardCharsets.UTF_8);
            HttpResponse<String> importResp = client.send(
                    HttpRequest.newBuilder(URI.create(server.baseUrl() + "/api/captures/import?label=Uploaded+Run"))
                            .header("Content-Type", "application/x-ndjson")
                            .POST(HttpRequest.BodyPublishers.ofString(payload))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(201, importResp.statusCode());
            JsonNode imported = JSON.readTree(importResp.body());
            assertNotEquals(DemoCaptureSeeder.AFTER_ID, imported.path("captureId").asString());
            assertEquals("Uploaded Run", imported.path("label").asString());
            assertEquals("COMPLETE", imported.path("completeness").asString());

            // 4. Reject invalid garbage upload with 400
            HttpResponse<String> badResp = client.send(
                    HttpRequest.newBuilder(URI.create(server.baseUrl() + "/api/captures/import"))
                            .header("Content-Type", "text/plain")
                            .POST(HttpRequest.BodyPublishers.ofString("not valid jsonl\n{broken"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, badResp.statusCode());
        }
    }
}
