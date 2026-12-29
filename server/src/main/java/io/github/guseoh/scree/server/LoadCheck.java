package io.github.guseoh.scree.server;

import io.github.guseoh.scree.analyzer.CaptureAnalyzer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Offline k6 summaries and matching Scree windows. Each row represents one run. */
final class LoadCheck {
    private LoadCheck() {}
    private static final JsonMapper JSON = new JsonMapper();
    record Sample(String events, String summary) {}
    record Config(String route, List<Sample> base, List<Sample> target,
                  Double maxSqlPerRequest, Double maxWaitP95Ms, Double maxHttpP95Ms) {}
    record Range(double min, double median, double max) {}
    record Group(int runs, Range httpRequests, Range routeRequests, Range httpP95Ms,
                 Range waitP95Ms, Range sqlPerRequest) {}
    record Report(String route, Group base, Group target, List<String> violations) {}

    static int run(Path config, PrintStream out) throws IOException {
        Config c = JSON.readValue(Files.readString(config), Config.class);
        if (c == null || c.route == null || c.route.isBlank()) throw new IllegalArgumentException("Missing METHOD /route");
        Path dir = config.toAbsolutePath().getParent();
        Group base = group(dir, c.route, c.base);
        Group target = group(dir, c.route, c.target);
        List<String> violations = new ArrayList<>();
        limit(violations, "sqlPerRequest", target.sqlPerRequest.median, c.maxSqlPerRequest);
        limit(violations, "waitP95Ms", target.waitP95Ms.median, c.maxWaitP95Ms);
        limit(violations, "httpP95Ms", target.httpP95Ms.median, c.maxHttpP95Ms);
        out.println(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(new Report(c.route, base, target, violations)));
        return violations.isEmpty() ? 0 : 1;
    }

    private static void limit(List<String> errors, String metric, double measured, Double budget) {
        if (budget == null) return;
        if (!Double.isFinite(budget) || budget < 0) throw new IllegalArgumentException("Invalid budget for " + metric);
        if (measured > budget) errors.add(metric + " median " + measured + " exceeds " + budget);
    }

    private static Group group(Path dir, String route, List<Sample> runs) throws IOException {
        if (runs == null || runs.isEmpty()) throw new IllegalArgumentException("Both groups need samples");
        List<Double> http = new ArrayList<>(), volume = new ArrayList<>(), requests = new ArrayList<>();
        List<Double> waits = new ArrayList<>(), sql = new ArrayList<>();
        for (Sample pair : runs) {
            if (pair == null || pair.events == null || pair.summary == null)
                throw new IllegalArgumentException("Each run needs events and summary");
            var metrics = JSON.readTree(Files.readString(dir.resolve(pair.summary))).path("metrics");
            double count = metric(metrics, "http_reqs", "count");
            if (count < 1) throw new IllegalArgumentException("Empty k6 run");
            volume.add(count);
            http.add(metric(metrics, "http_req_duration", "p(95)"));
            var capture = CaptureAnalyzer.analyzeFile(dir.resolve(pair.events));
            if (!"COMPLETE".equals(capture.run().completeness()))
                throw new IllegalArgumentException("Incomplete capture");
            var row = capture.overview().topRoutes().stream()
                    .filter(r -> (r.httpMethod() + " " + r.route()).equals(route) && r.requestCount() > 0)
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("Missing route: " + route));
            Set<Long> ids = new HashSet<>();
            for (var r : capture.requests()) {
                if ((r.httpMethod() + " " + r.routeTemplate()).equals(route)) ids.add(r.requestId());
            }
            if (capture.acquireAttempts().stream().noneMatch(a -> ids.contains(a.requestId())))
                throw new IllegalArgumentException("No acquisition evidence for " + route);
            requests.add((double) row.requestCount());
            waits.add(row.p95AcquireWaitMs());
            sql.add(row.avgSqlPerRequest());
        }
        return new Group(runs.size(), range(volume), range(requests), range(http), range(waits), range(sql));
    }

    private static double metric(JsonNode metrics, String name, String key) {
        JsonNode series = metrics.path(name);
        JsonNode v = (series.has("values") ? series.path("values") : series).path(key);
        if (!v.isNumber() || !Double.isFinite(v.asDouble()) || v.asDouble() < 0)
            throw new IllegalArgumentException("Missing or invalid k6 metric " + name + "." + key);
        return v.asDouble();
    }

    static Range range(List<Double> values) {
        var sorted = values.stream().sorted().toList();
        int n = sorted.size();
        return new Range(sorted.getFirst(), (sorted.get((n - 1) / 2) + sorted.get(n / 2)) / 2, sorted.getLast());
    }
}
