package io.github.guseoh.scree.starter;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import io.github.guseoh.scree.capture.CaptureController;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.*;

class HttpStatusTest {
    @RestController
    @EnableAutoConfiguration
    static class Endpoints {
        @GetMapping("/ok")
        String ok() { return "ok"; }

        @GetMapping("/failure")
        String failure() { throw new IllegalStateException("test failure"); }

        @GetMapping("/async")
        Callable<String> async(HttpServletResponse response) {
            return () -> {
                response.setStatus(201);
                return "created";
            };
        }

        @GetMapping("/committed")
        void committed(HttpServletResponse response) throws IOException {
            response.setStatus(202);
            response.setContentLength(0);
            response.flushBuffer();
            throw new IllegalStateException("after commit");
        }
    }

    @Test
    void reportsOneOriginalRequestWithFinalStatus(@TempDir Path dir) throws Exception {
        try (var app = new SpringApplicationBuilder(Endpoints.class).run(
                "--server.port=0", "--server.address=127.0.0.1", "--scree.control.enabled=true",
                "--scree.captures.dir=" + dir, "--spring.jpa.hibernate.ddl-auto=none")) {
            int port = ((ServletWebServerApplicationContext) app).getWebServer().getPort();
            var control = app.getBean(CaptureController.class);
            control.start(new CaptureController.StartRequest("status", null, null, null, null, null));
            var path = control.current().eventsPath();
            try (var client = HttpClient.newHttpClient()) {
                for (String route : new String[]{"ok", "failure", "async", "committed"}) {
                    var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/" + route)).build();
                    var response = client.send(req, HttpResponse.BodyHandlers.discarding());
                    assertEquals(switch (route) {
                        case "ok" -> 200;
                        case "async" -> 201;
                        case "committed" -> 202;
                        default -> 500;
                    }, response.statusCode());
                }
            }
            control.stop();
            var requests = CaptureAnalyzer.analyzeFile(path).requests();
            assertEquals(4, requests.size());
            for (var r : requests) {
                assertEquals(switch (r.routeTemplate()) {
                    case "/ok" -> 200;
                    case "/async" -> 201;
                    case "/committed" -> 202;
                    case "/failure" -> 500;
                    default -> throw new AssertionError(r.routeTemplate());
                }, r.httpStatus());
                assertEquals(r.httpStatus() == 500 || r.httpStatus() == 202 ? "FAILURE" : "SUCCESS", r.outcome());
            }
        }
    }
}
