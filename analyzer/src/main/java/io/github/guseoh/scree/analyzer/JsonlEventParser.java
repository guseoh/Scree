package io.github.guseoh.scree.analyzer;

import io.github.guseoh.scree.core.event.CaptureEndEvent;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.ExternalIoEvent;
import io.github.guseoh.scree.core.event.HttpRequestEvent;
import io.github.guseoh.scree.core.event.JdbcCommitEvent;
import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.JdbcOtherEvent;
import io.github.guseoh.scree.core.event.JdbcRollbackEvent;
import io.github.guseoh.scree.core.event.LeaseAcquireEvent;
import io.github.guseoh.scree.core.event.LeaseReleaseEvent;
import io.github.guseoh.scree.core.event.LockPollSampleEvent;
import io.github.guseoh.scree.core.event.LockWaitObservedEvent;
import io.github.guseoh.scree.core.event.SafeError;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.core.event.TxBoundaryEvent;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;

/** Parses UTF-8 JSONL lines into typed ScreeEvent v2 records with schema v1 compatibility. */
public final class JsonlEventParser {
    private static final JsonMapper MAPPER = new JsonMapper();

    private JsonlEventParser() {}

    public static ScreeEvent parseLine(String jsonLine) {
        if (jsonLine == null || jsonLine.isBlank()) {
            throw new IllegalArgumentException("Cannot parse blank JSONL line");
        }
        JsonNode n = MAPPER.readTree(jsonLine);
        int schemaVersion = n.path("schemaVersion").asInt(1);
        String captureId = requiredText(n, "captureId");
        long eventId = n.path("eventId").asLong();
        String type = requiredText(n, "type");
        long start = n.path("startOffsetNanos").asLong();
        long end = n.path("endOffsetNanos").asLong();
        long duration = n.hasNonNull("durationNanos") ? n.path("durationNanos").asLong() : (end - start);

        return switch (type) {
            case "CAPTURE_START" -> new CaptureStartEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    textOrDefault(n, "label", "capture"),
                    readStringList(n.get("tags")),
                    textOrNull(n, "utcAnchor"),
                    textOrNull(n, "javaVersion"),
                    textOrNull(n, "screeVersion"),
                    textOrNull(n, "poolName"),
                    intOrNull(n, "maxPoolSize"),
                    textOrDefault(n, "sqlFingerprintMode", "OFF"),
                    intOrNull(n, "lockPollIntervalMs"),
                    n.path("bufferCapacity").asInt(0),
                    n.path("drainTimeoutMillis").asLong(0L),
                    n.path("poolLimits").isObject() ? MAPPER.convertValue(n.get("poolLimits"),
                            new tools.jackson.core.type.TypeReference<java.util.Map<String, Integer>>() {}) : java.util.Map.of()
            );
            case "HTTP_REQUEST" -> new HttpRequestEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    n.path("jvmThreadId").asLong(0L),
                    longOrNull(n, "requestId"),
                    longOrNull(n, "transactionId"),
                    textOrDefault(n, "httpMethod", "OTHER"),
                    textOrNull(n, "route"),
                    n.path("httpStatus").asInt(0),
                    textOrDefault(n, "outcome", "UNKNOWN"),
                    readError(n.get("error"))
            );
            case "TX_BOUNDARY" -> new TxBoundaryEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    n.path("jvmThreadId").asLong(0L),
                    longOrNull(n, "requestId"),
                    longOrNull(n, "transactionId"),
                    textOrDefault(n, "managerType", "JDBC"),
                    textOrDefault(n, "phase", "UNKNOWN"),
                    textOrNull(n, "outcome"),
                    readError(n.get("error"))
            );
            case "LEASE_ACQUIRE" -> new LeaseAcquireEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    n.path("jvmThreadId").asLong(0L),
                    longOrNull(n, "requestId"),
                    longOrNull(n, "transactionId"),
                    textOrNull(n, "poolName"),
                    n.path("acquireAttemptId").asLong(eventId),
                    longOrNull(n, "leaseId"),
                    textOrDefault(n, "outcome", "UNKNOWN"),
                    textOrNull(n, "mysqlSessionStatus"),
                    longOrNull(n, "mysqlConnectionId"),
                    readError(n.get("error")), textOrNull(n, "callSite")
            );
            case "JDBC_EXECUTE" -> new JdbcExecuteEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    n.path("jvmThreadId").asLong(0L),
                    longOrNull(n, "requestId"),
                    longOrNull(n, "transactionId"),
                    textOrNull(n, "poolName"),
                    n.path("leaseId").asLong(0L),
                    textOrDefault(n, "jdbcMethod", "execute"),
                    longOrNull(n, "acquiredRequestId"),
                    longOrNull(n, "acquiredTransactionId"),
                    textOrNull(n, "sqlFingerprint"),
                    textOrNull(n, "sqlTemplate"),
                    textOrNull(n, "sqlKind"),
                    textOrDefault(n, "outcome", "UNKNOWN"),
                    readError(n.get("error")), textOrNull(n, "callSite")
            );
            case "JDBC_COMMIT" -> new JdbcCommitEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    n.path("jvmThreadId").asLong(0L),
                    longOrNull(n, "requestId"),
                    longOrNull(n, "transactionId"),
                    textOrNull(n, "poolName"),
                    n.path("leaseId").asLong(0L),
                    textOrDefault(n, "jdbcMethod", "commit"),
                    longOrNull(n, "acquiredRequestId"),
                    longOrNull(n, "acquiredTransactionId"),
                    textOrDefault(n, "outcome", "UNKNOWN"),
                    readError(n.get("error"))
            );
            case "JDBC_ROLLBACK" -> new JdbcRollbackEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    n.path("jvmThreadId").asLong(0L),
                    longOrNull(n, "requestId"),
                    longOrNull(n, "transactionId"),
                    textOrNull(n, "poolName"),
                    n.path("leaseId").asLong(0L),
                    textOrDefault(n, "jdbcMethod", "rollback"),
                    textOrDefault(n, "rollbackScope", "TRANSACTION"),
                    longOrNull(n, "acquiredRequestId"),
                    longOrNull(n, "acquiredTransactionId"),
                    textOrDefault(n, "outcome", "UNKNOWN"),
                    readError(n.get("error"))
            );
            case "JDBC_OTHER" -> new JdbcOtherEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    n.path("jvmThreadId").asLong(0L),
                    longOrNull(n, "requestId"),
                    longOrNull(n, "transactionId"),
                    textOrNull(n, "poolName"),
                    n.path("leaseId").asLong(0L),
                    textOrDefault(n, "jdbcMethod", "other"),
                    longOrNull(n, "acquiredRequestId"),
                    longOrNull(n, "acquiredTransactionId"),
                    textOrDefault(n, "outcome", "UNKNOWN"),
                    readError(n.get("error"))
            );
            case "LEASE_RELEASE" -> new LeaseReleaseEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    n.path("jvmThreadId").asLong(0L),
                    longOrNull(n, "requestId"),
                    longOrNull(n, "transactionId"),
                    textOrNull(n, "poolName"),
                    n.path("leaseId").asLong(0L),
                    textOrDefault(n, "jdbcMethod", "close"),
                    longOrNull(n, "acquiredRequestId"),
                    longOrNull(n, "acquiredTransactionId"),
                    textOrDefault(n, "outcome", "UNKNOWN"),
                    readError(n.get("error")),
                    textOrNull(n, "callSite")
            );
            case "EXTERNAL_IO" -> new ExternalIoEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    n.path("jvmThreadId").asLong(0L),
                    longOrNull(n, "requestId"),
                    longOrNull(n, "transactionId"),
                    textOrDefault(n, "ioType", "HTTP"),
                    textOrDefault(n, "httpMethod", "OTHER"),
                    textOrNull(n, "targetHost"),
                    textOrNull(n, "targetPath"),
                    intOrNull(n, "httpStatus"),
                    textOrDefault(n, "outcome", "UNKNOWN"),
                    readError(n.get("error"))
            );
            case "LOCK_POLL_SAMPLE" -> new LockPollSampleEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    n.path("pollId").asLong(eventId),
                    n.path("waitRowCount").asInt(0),
                    textOrDefault(n, "outcome", "UNKNOWN"),
                    readError(n.get("error"))
            );
            case "LOCK_WAIT_OBSERVED" -> new LockWaitObservedEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    n.path("pollId").asLong(0L),
                    n.path("waiterConnId").asLong(0L),
                    n.path("blockerConnId").asLong(0L),
                    longOrNull(n, "waiterThreadId"),
                    longOrNull(n, "blockerThreadId"),
                    textOrNull(n, "waiterTrxId"),
                    textOrNull(n, "blockerTrxId"),
                    textOrNull(n, "lockSchema"),
                    textOrNull(n, "lockTable"),
                    textOrNull(n, "lockIndex"),
                    textOrNull(n, "lockType"),
                    textOrNull(n, "lockMode"),
                    textOrNull(n, "lockStatus")
            );
            case "CAPTURE_END" -> new CaptureEndEvent(
                    schemaVersion, captureId, eventId, type, start, end, duration,
                    textOrDefault(n, "status", "INCOMPLETE"),
                    n.path("observed").asLong(0L),
                    n.path("written").asLong(0L),
                    n.path("dropped").asLong(0L),
                    n.path("unwritten").asLong(0L),
                    n.path("openLeases").asLong(0L),
                    n.path("inFlight").asLong(0L),
                    n.path("writerFailed").asBoolean(false),
                    n.path("drainTimedOut").asBoolean(false),
                    n.path("observationFailures").asLong(0L),
                    n.path("sqlAnalysisFailures").asLong(0L)
            );
            default -> throw new IllegalArgumentException("Unsupported ScreeEvent type: " + type);
        };
    }

    private static String requiredText(JsonNode node, String field) {
        if (!node.hasNonNull(field)) {
            throw new IllegalArgumentException("Missing required field: " + field);
        }
        return node.get(field).asString();
    }

    private static String textOrNull(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asString() : null;
    }

    private static String textOrDefault(JsonNode node, String field, String fallback) {
        return node.hasNonNull(field) ? node.get(field).asString() : fallback;
    }

    private static Long longOrNull(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asLong() : null;
    }

    private static Integer intOrNull(JsonNode node, String field) {
        return node.hasNonNull(field) ? node.get(field).asInt() : null;
    }

    private static List<String> readStringList(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        List<String> list = new ArrayList<>(node.size());
        for (JsonNode item : node) {
            if (item.isString()) {
                list.add(item.asString());
            }
        }
        return List.copyOf(list);
    }

    private static SafeError readError(JsonNode node) {
        if (node == null || !node.isObject()) {
            return null;
        }
        return new SafeError(
                textOrNull(node, "exceptionClass"),
                textOrNull(node, "sqlState"),
                intOrNull(node, "vendorCode")
        );
    }
}
