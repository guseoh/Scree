package io.github.guseoh.scree.server.control;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.guseoh.scree.core.event.CaptureEndEvent;
import io.github.guseoh.scree.core.event.CaptureStartEvent;
import io.github.guseoh.scree.core.event.ExternalIoEvent;
import io.github.guseoh.scree.core.event.HttpRequestEvent;
import io.github.guseoh.scree.core.event.JdbcCommitEvent;
import io.github.guseoh.scree.core.event.JdbcExecuteEvent;
import io.github.guseoh.scree.core.event.LeaseAcquireEvent;
import io.github.guseoh.scree.core.event.LeaseReleaseEvent;
import io.github.guseoh.scree.core.event.LockPollSampleEvent;
import io.github.guseoh.scree.core.event.LockWaitObservedEvent;
import io.github.guseoh.scree.core.event.SafeError;
import io.github.guseoh.scree.core.event.ScreeEvent;
import io.github.guseoh.scree.core.event.SqlFingerprintMode;
import io.github.guseoh.scree.core.event.TxBoundaryEvent;
import io.github.guseoh.scree.core.sql.SqlNormalizer;
import io.github.guseoh.scree.server.store.CaptureStore;
import io.github.guseoh.scree.server.store.StoreModels.CaptureSummaryView;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Generates a realistic Before/After demo pair (checkout bottlenecks vs optimized run)
 * using the real JSONL v2 schema and SQLite WAL reindex pipeline so users can explore
 * all 6 Scree views immediately without running a live Spring Boot target.
 */
public final class DemoCaptureSeeder {
    public static final String BEFORE_ID = "demo-checkout-before";
    public static final String AFTER_ID = "demo-checkout-after";
    private static final long MS = 1_000_000L;
    private static final String POOL = "HikariPool-checkout";
    private static final JsonMapper JSON = JsonMapper.builder()
            .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    private DemoCaptureSeeder() {}

    public static List<CaptureSummaryView> seed(Path capturesDir, CaptureStore store) throws IOException {
        Objects.requireNonNull(capturesDir, "capturesDir");
        Objects.requireNonNull(store, "store");
        String utcAnchor = Instant.now().toString();

        Path beforePath = writeEvents(capturesDir, BEFORE_ID, buildBeforeEvents(BEFORE_ID, utcAnchor));
        store.reindex(BEFORE_ID, beforePath);

        Path afterPath = writeEvents(capturesDir, AFTER_ID, buildAfterEvents(AFTER_ID, utcAnchor));
        store.reindex(AFTER_ID, afterPath);

        List<CaptureSummaryView> result = new ArrayList<>(2);
        store.findCapture(BEFORE_ID).ifPresent(result::add);
        store.findCapture(AFTER_ID).ifPresent(result::add);
        return List.copyOf(result);
    }

    private static Path writeEvents(Path capturesDir, String captureId, List<ScreeEvent> events) throws IOException {
        Path dir = capturesDir.resolve(captureId);
        Files.createDirectories(dir);
        Path eventsPath = dir.resolve("events.jsonl");
        try (BufferedWriter writer = Files.newBufferedWriter(eventsPath, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            for (ScreeEvent event : events) {
                writer.write(JSON.writeValueAsString(event));
                writer.newLine();
            }
        }
        return eventsPath;
    }

    private static List<ScreeEvent> buildBeforeEvents(String cid, String utcAnchor) {
        EventBuilder b = new EventBuilder(cid, POOL);
        b.start("체크아웃 병목 · 튜닝 전 (Demo)", List.of("demo", "before", "checkout"), utcAnchor, 4, 50);

        // Lease #1 (Conn #101): Blocker holding FOR UPDATE row lock while performing 260ms external PG I/O inside @Transactional
        b.tx(10L, 1L, 100L, "JPA", "BEFORE_BEGIN", null, 10);
        b.acquireOk(10L, 1L, 100L, 1L, 1L, 101L, 10, 14);
        b.tx(10L, 1L, 100L, "JPA", "AFTER_BEGIN", "SUCCESS", 15);
        b.exec(10L, 1L, 100L, 1L, 1L, 100L,
                "SELECT id, stock_qty FROM inventory WHERE sku_id = 1001 FOR UPDATE", 18, 30);
        // 255ms observed outbound HTTP payment call inside @Transactional -> attributed as EXTERNAL_IO_OBSERVED!
        b.externalIo(10L, 1L, 100L, "HTTP_CLIENT", "POST", "pg.payments.example", "/v1/charges", 200, "SUCCESS", 32, 287);
        b.exec(10L, 1L, 100L, 1L, 1L, 100L,
                "UPDATE inventory SET stock_qty = stock_qty - 1 WHERE sku_id = 1001", 290, 302);
        b.exec(10L, 1L, 100L, 1L, 1L, 100L,
                "INSERT INTO orders (customer_id, total_amount, status) VALUES (77, 49000, 'PAID')", 304, 316);
        b.commit(10L, 1L, 100L, 1L, 1L, 100L, 318, 326);
        b.tx(10L, 1L, 100L, "JPA", "AFTER_COMMIT", "SUCCESS", 327);
        b.release(10L, 1L, null, 1L, 1L, 100L, 328, 330,
                "io.pawcycle.checkout.CheckoutService.placeOrder(CheckoutService.java:84)");
        b.http(10L, 1L, "POST", "/api/orders/checkout", 200, "SUCCESS", 8, 334, null);

        // Lease #2 (Conn #102): Waiter blocked on inventory.PRIMARY lock held by Conn #101
        b.tx(11L, 2L, 101L, "JPA", "BEFORE_BEGIN", null, 40);
        b.acquireOk(11L, 2L, 101L, 2L, 2L, 102L, 40, 88); // 48ms acquire wait
        b.tx(11L, 2L, 101L, "JPA", "AFTER_BEGIN", "SUCCESS", 89);
        b.exec(11L, 2L, 101L, 2L, 2L, 101L,
                "SELECT id, stock_qty FROM inventory WHERE sku_id = 1001 FOR UPDATE", 92, 336);
        b.exec(11L, 2L, 101L, 2L, 2L, 101L,
                "UPDATE inventory SET stock_qty = stock_qty - 1 WHERE sku_id = 1001", 340, 352);
        b.commit(11L, 2L, 101L, 2L, 2L, 101L, 354, 362);
        b.tx(11L, 2L, 101L, "JPA", "AFTER_COMMIT", "SUCCESS", 363);
        b.release(11L, 2L, null, 2L, 2L, 101L, 364, 366,
                "io.pawcycle.checkout.CheckoutService.placeOrder(CheckoutService.java:84)");
        b.http(11L, 2L, "POST", "/api/orders/checkout", 200, "SUCCESS", 38, 370, null);

        // Lease #3 (Conn #103): Second waiter blocked on Conn #101 -> then Conn #102
        b.tx(12L, 3L, 102L, "JPA", "BEFORE_BEGIN", null, 70);
        b.acquireOk(12L, 3L, 102L, 3L, 3L, 103L, 70, 145); // 75ms acquire wait
        b.tx(12L, 3L, 102L, "JPA", "AFTER_BEGIN", "SUCCESS", 146);
        b.exec(12L, 3L, 102L, 3L, 3L, 102L,
                "SELECT id, stock_qty FROM inventory WHERE sku_id = 1001 FOR UPDATE", 150, 372);
        b.exec(12L, 3L, 102L, 3L, 3L, 102L,
                "UPDATE inventory SET stock_qty = stock_qty - 1 WHERE sku_id = 1001", 376, 388);
        b.commit(12L, 3L, 102L, 3L, 3L, 102L, 390, 398);
        b.tx(12L, 3L, 102L, "JPA", "AFTER_COMMIT", "SUCCESS", 399);
        b.release(12L, 3L, null, 3L, 3L, 102L, 400, 402);
        b.http(12L, 3L, "POST", "/api/orders/checkout", 200, "SUCCESS", 68, 406, null);

        // Failed acquire attempt under pool saturation
        SafeError timeoutErr = new SafeError("java.sql.SQLTransientConnectionException", "08001", 0);
        b.acquireFail(13L, 4L, null, 4L, 180, 310, timeoutErr);
        b.http(13L, 4L, "POST", "/api/orders/checkout", 503, "FAILURE", 178, 314, timeoutErr);

        // Lease #4 (Conn #104): JPA N+1 hotspot (1 parent + 8 repeated item SELECTs)
        b.tx(14L, 5L, 103L, "JPA", "BEFORE_BEGIN", null, 120);
        b.acquireOk(14L, 5L, 103L, 5L, 4L, 104L, 120, 132);
        b.tx(14L, 5L, 103L, "JPA", "AFTER_BEGIN", "SUCCESS", 133);
        b.exec(14L, 5L, 103L, 4L, 5L, 103L,
                "SELECT id, customer_id, status FROM orders WHERE customer_id = 77 ORDER BY id DESC", 136, 152);
        long c = 158;
        for (int i = 1; i <= 8; i++) {
            b.exec(14L, 5L, 103L, 4L, 5L, 103L,
                    "SELECT id, order_id, sku_id, qty FROM order_items WHERE order_id = " + (500 + i),
                    c, c + 12);
            c += 16;
        }
        b.commit(14L, 5L, 103L, 4L, 5L, 103L, c + 2, c + 8);
        b.tx(14L, 5L, 103L, "JPA", "AFTER_COMMIT", "SUCCESS", c + 9);
        b.release(14L, 5L, null, 4L, 5L, 103L, c + 10, c + 12,
                "io.pawcycle.order.OrderQueryService.loadOrderSummary(OrderQueryService.java:51)");
        b.http(14L, 5L, "GET", "/api/orders/summary", 200, "SUCCESS", 118, c + 16, null);

        // Lease #5 (Conn #102 reused): OSIV Extended hold + post-commit lazy load
        b.tx(15L, 6L, 104L, "JPA", "BEFORE_BEGIN", null, 430);
        b.acquireOk(15L, 6L, 104L, 6L, 5L, 102L, 430, 442);
        b.tx(15L, 6L, 104L, "JPA", "AFTER_BEGIN", "SUCCESS", 443);
        b.exec(15L, 6L, 104L, 5L, 6L, 104L,
                "SELECT id, customer_id, status FROM orders WHERE id = 501", 446, 462);
        b.commit(15L, 6L, 104L, 5L, 6L, 104L, 466, 472);
        b.tx(15L, 6L, 104L, "JPA", "AFTER_COMMIT", "SUCCESS", 473);
        // OSIV keeps connection open after commit, runs lazy query outside TX, plus 75ms serialization residual
        b.exec(15L, 6L, null, 5L, 6L, 104L,
                "SELECT id, order_id, sku_id, qty FROM order_items WHERE order_id = 501", 510, 524);
        b.release(15L, 6L, null, 5L, 6L, 104L, 595, 598,
                "io.pawcycle.order.OrderController.getOrder(OrderController.java:42)");
        b.http(15L, 6L, "GET", "/api/orders/{id}", 200, "SUCCESS", 428, 602, null);

        // Lease #6 (Conn #101 reused): Second N+1 request to make SQL hotspot stats rich
        b.tx(16L, 7L, 105L, "JPA", "BEFORE_BEGIN", null, 450);
        b.acquireOk(16L, 7L, 105L, 7L, 6L, 101L, 450, 465);
        b.tx(16L, 7L, 105L, "JPA", "AFTER_BEGIN", "SUCCESS", 466);
        b.exec(16L, 7L, 105L, 6L, 7L, 105L,
                "SELECT id, customer_id, status FROM orders WHERE customer_id = 88 ORDER BY id DESC", 470, 484);
        long c2 = 490;
        for (int i = 1; i <= 6; i++) {
            b.exec(16L, 7L, 105L, 6L, 7L, 105L,
                    "SELECT id, order_id, sku_id, qty FROM order_items WHERE order_id = " + (600 + i),
                    c2, c2 + 11);
            c2 += 15;
        }
        b.commit(16L, 7L, 105L, 6L, 7L, 105L, c2 + 2, c2 + 8);
        b.tx(16L, 7L, 105L, "JPA", "AFTER_COMMIT", "SUCCESS", c2 + 9);
        b.release(16L, 7L, null, 6L, 7L, 105L, c2 + 10, c2 + 12);
        b.http(16L, 7L, "GET", "/api/orders/summary", 200, "SUCCESS", 448, c2 + 18, null);

        // MySQL Performance Schema lock poll samples + observed Blocker/Waiter edges + 1 realistic POLL_GAP
        b.poll(1L, 50, 53, 0);
        b.poll(2L, 100, 103, 1);
        b.lockWait(2L, 100, 103, 102L, 101L, "shop", "inventory", "PRIMARY", "RECORD", "X,REC_NOT_GAP");
        b.poll(3L, 150, 154, 2);
        b.lockWait(3L, 150, 154, 102L, 101L, "shop", "inventory", "PRIMARY", "RECORD", "X,REC_NOT_GAP");
        b.lockWait(3L, 150, 154, 103L, 101L, "shop", "inventory", "PRIMARY", "RECORD", "X,REC_NOT_GAP");
        b.poll(4L, 200, 204, 2);
        b.lockWait(4L, 200, 204, 102L, 101L, "shop", "inventory", "PRIMARY", "RECORD", "X,REC_NOT_GAP");
        b.lockWait(4L, 200, 204, 103L, 101L, "shop", "inventory", "PRIMARY", "RECORD", "X,REC_NOT_GAP");
        // 140ms pause -> triggers honest POLL_GAP (>= 2 * 50ms) between 204ms and 345ms
        b.poll(5L, 345, 349, 1);
        b.lockWait(5L, 345, 349, 103L, 102L, "shop", "inventory", "PRIMARY", "RECORD", "X,REC_NOT_GAP");
        b.poll(6L, 400, 403, 0);
        b.poll(7L, 450, 453, 0);

        b.end(630);
        return b.events;
    }

    private static List<ScreeEvent> buildAfterEvents(String cid, String utcAnchor) {
        EventBuilder b = new EventBuilder(cid, POOL);
        b.start("체크아웃 최적화 · 튜닝 후 (Demo)", List.of("demo", "after", "checkout"), utcAnchor, 4, 50);

        // 3 fast checkout requests after moving external PG I/O outside @Transactional
        long[][] checkouts = {
                {10L, 1L, 100L, 1L, 101L, 12},
                {11L, 2L, 101L, 2L, 102L, 42},
                {12L, 3L, 102L, 3L, 103L, 74}
        };
        for (long[] row : checkouts) {
            long tid = row[0], req = row[1], tx = row[2], lease = row[3], conn = row[4], t = row[5];
            b.tx(tid, req, tx, "JPA", "BEFORE_BEGIN", null, t);
            b.acquireOk(tid, req, tx, lease, lease, conn, t, t + 2);
            b.tx(tid, req, tx, "JPA", "AFTER_BEGIN", "SUCCESS", t + 3);
            b.exec(tid, req, tx, lease, req, tx,
                    "SELECT id, stock_qty FROM inventory WHERE sku_id = 1001 FOR UPDATE", t + 4, t + 12);
            b.exec(tid, req, tx, lease, req, tx,
                    "UPDATE inventory SET stock_qty = stock_qty - 1 WHERE sku_id = 1001", t + 14, t + 22);
            b.exec(tid, req, tx, lease, req, tx,
                    "INSERT INTO orders (customer_id, total_amount, status) VALUES (77, 49000, 'PAID')", t + 24, t + 32);
            b.commit(tid, req, tx, lease, req, tx, t + 33, t + 38);
            b.tx(tid, req, tx, "JPA", "AFTER_COMMIT", "SUCCESS", t + 39);
            b.release(tid, req, null, lease, req, tx, t + 40, t + 41);
            // External PG call happened outside TX (reflected in HTTP duration, not lease hold!)
            b.http(tid, req, "POST", "/api/orders/checkout", 200, "SUCCESS", t - 2, t + 280, null);
        }

        // 2 optimized summary requests using JOIN FETCH (1 SQL instead of 9 -> N+1 eliminated!)
        long[][] summaries = {
                {14L, 5L, 103L, 4L, 104L, 120},
                {16L, 7L, 105L, 6L, 101L, 260}
        };
        for (long[] row : summaries) {
            long tid = row[0], req = row[1], tx = row[2], lease = row[3], conn = row[4], t = row[5];
            b.tx(tid, req, tx, "JPA", "BEFORE_BEGIN", null, t);
            b.acquireOk(tid, req, tx, lease, lease, conn, t, t + 2);
            b.tx(tid, req, tx, "JPA", "AFTER_BEGIN", "SUCCESS", t + 3);
            b.exec(tid, req, tx, lease, req, tx,
                    "SELECT o.id, o.status, i.id, i.sku_id, i.qty FROM orders o JOIN order_items i ON i.order_id = o.id WHERE o.customer_id = 77",
                    t + 4, t + 20);
            b.commit(tid, req, tx, lease, req, tx, t + 21, t + 25);
            b.tx(tid, req, tx, "JPA", "AFTER_COMMIT", "SUCCESS", t + 26);
            b.release(tid, req, null, lease, req, tx, t + 27, t + 28);
            b.http(tid, req, "GET", "/api/orders/summary", 200, "SUCCESS", t - 2, t + 32, null);
        }

        // OSIV OFF + JOIN FETCH detail request (releases immediately after commit)
        b.tx(15L, 6L, 104L, "JPA", "BEFORE_BEGIN", null, 190);
        b.acquireOk(15L, 6L, 104L, 5L, 5L, 102L, 190, 192);
        b.tx(15L, 6L, 104L, "JPA", "AFTER_BEGIN", "SUCCESS", 193);
        b.exec(15L, 6L, 104L, 5L, 6L, 104L,
                "SELECT o.id, o.status, i.id, i.sku_id, i.qty FROM orders o JOIN order_items i ON i.order_id = o.id WHERE o.id = 501",
                194, 208);
        b.commit(15L, 6L, 104L, 5L, 6L, 104L, 209, 213);
        b.tx(15L, 6L, 104L, "JPA", "AFTER_COMMIT", "SUCCESS", 214);
        b.release(15L, 6L, null, 5L, 6L, 104L, 215, 216);
        b.http(15L, 6L, "GET", "/api/orders/{id}", 200, "SUCCESS", 188, 295, null);

        // Clean lock polls with zero lock waits and zero gaps
        for (int p = 1; p <= 6; p++) {
            b.poll(p, p * 50L, p * 50L + 2L, 0);
        }

        b.end(380);
        return b.events;
    }

    private static final class EventBuilder {
        final String cid;
        final String pool;
        final List<ScreeEvent> events = new ArrayList<>();
        long eid;

        EventBuilder(String cid, String pool) {
            this.cid = cid;
            this.pool = pool;
        }

        void start(String label, List<String> tags, String utcAnchor, int maxPoolSize, int pollMs) {
            events.add(new CaptureStartEvent(ScreeEvent.SCHEMA_VERSION, cid, ++eid, "CAPTURE_START",
                    0, 0, 0, label, tags, utcAnchor, Runtime.version().toString(), "0.1.0-SNAPSHOT",
                    pool, maxPoolSize, SqlFingerprintMode.NORMALIZED.name(), pollMs, 16_384, 5_000));
        }

        void tx(long tid, Long req, Long txId, String mgr, String phase, String outcome, long atMs) {
            events.add(new TxBoundaryEvent(ScreeEvent.SCHEMA_VERSION, cid, ++eid, "TX_BOUNDARY",
                    atMs * MS, atMs * MS, 0, tid, req, txId, mgr, phase, outcome, null));
        }

        void acquireOk(long tid, Long req, Long txId, long attemptId, long leaseId, long connId, long sMs, long eMs) {
            events.add(new LeaseAcquireEvent(ScreeEvent.SCHEMA_VERSION, cid, ++eid, "LEASE_ACQUIRE",
                    sMs * MS, eMs * MS, (eMs - sMs) * MS, tid, req, txId,
                    pool, attemptId, leaseId, "SUCCESS", "AVAILABLE", connId, null));
        }

        void acquireFail(long tid, Long req, Long txId, long attemptId, long sMs, long eMs, SafeError err) {
            events.add(new LeaseAcquireEvent(ScreeEvent.SCHEMA_VERSION, cid, ++eid, "LEASE_ACQUIRE",
                    sMs * MS, eMs * MS, (eMs - sMs) * MS, tid, req, txId,
                    pool, attemptId, null, "FAILURE", null, null, err));
        }

        void exec(long tid, Long req, Long txId, long leaseId, Long acqReq, Long acqTx,
                  String rawSql, long sMs, long eMs) {
            var norm = SqlNormalizer.normalize(rawSql, SqlFingerprintMode.NORMALIZED).orElseThrow();
            events.add(new JdbcExecuteEvent(ScreeEvent.SCHEMA_VERSION, cid, ++eid, "JDBC_EXECUTE",
                    sMs * MS, eMs * MS, (eMs - sMs) * MS, tid, req, txId,
                    pool, leaseId, "executeQuery", acqReq, acqTx,
                    norm.fingerprint(), norm.template(), norm.kind().name(), "SUCCESS", null));
        }

        void commit(long tid, Long req, Long txId, long leaseId, Long acqReq, Long acqTx, long sMs, long eMs) {
            events.add(new JdbcCommitEvent(ScreeEvent.SCHEMA_VERSION, cid, ++eid, "JDBC_COMMIT",
                    sMs * MS, eMs * MS, (eMs - sMs) * MS, tid, req, txId,
                    pool, leaseId, "commit", acqReq, acqTx, "SUCCESS", null));
        }

        void release(long tid, Long req, Long txId, long leaseId, Long acqReq, Long acqTx, long sMs, long eMs) {
            release(tid, req, txId, leaseId, acqReq, acqTx, sMs, eMs, null);
        }

        void release(long tid, Long req, Long txId, long leaseId, Long acqReq, Long acqTx,
                     long sMs, long eMs, String callSite) {
            events.add(new LeaseReleaseEvent(ScreeEvent.SCHEMA_VERSION, cid, ++eid, "LEASE_RELEASE",
                    sMs * MS, eMs * MS, (eMs - sMs) * MS, tid, req, txId,
                    pool, leaseId, "close", acqReq, acqTx, "SUCCESS", null, callSite));
        }

        void externalIo(long tid, Long req, Long txId, String ioType, String method,
                        String host, String path, int status, String outcome, long sMs, long eMs) {
            events.add(new ExternalIoEvent(ScreeEvent.SCHEMA_VERSION, cid, ++eid, "EXTERNAL_IO",
                    sMs * MS, eMs * MS, (eMs - sMs) * MS, tid, req, txId,
                    ioType, method, host, path, status, outcome, null));
        }

        void http(long tid, Long req, String method, String route, int status, String outcome,
                  long sMs, long eMs, SafeError err) {
            events.add(new HttpRequestEvent(ScreeEvent.SCHEMA_VERSION, cid, ++eid, "HTTP_REQUEST",
                    sMs * MS, eMs * MS, (eMs - sMs) * MS, tid, req, null,
                    method, route, status, outcome, err));
        }

        void poll(long pollId, long sMs, long eMs, int waits) {
            events.add(new LockPollSampleEvent(ScreeEvent.SCHEMA_VERSION, cid, ++eid, "LOCK_POLL_SAMPLE",
                    sMs * MS, eMs * MS, (eMs - sMs) * MS, pollId, waits, "SUCCESS", null));
        }

        void lockWait(long pollId, long sMs, long eMs, long waiterConn, long blockerConn,
                      String schema, String table, String index, String type, String mode) {
            events.add(new LockWaitObservedEvent(ScreeEvent.SCHEMA_VERSION, cid, ++eid, "LOCK_WAIT_OBSERVED",
                    sMs * MS, eMs * MS, (eMs - sMs) * MS, pollId, waiterConn, blockerConn,
                    waiterConn + 1000, blockerConn + 1000, "trx-" + waiterConn, "trx-" + blockerConn,
                    schema, table, index, type, mode, "WAITING"));
        }

        void end(long endMs) {
            long observed = Math.max(0L, eid - 1);
            events.add(new CaptureEndEvent(ScreeEvent.SCHEMA_VERSION, cid, ++eid, "CAPTURE_END",
                    endMs * MS, (endMs + 2) * MS, 2 * MS,
                    "COMPLETE", observed, observed, 0, 0, 0, 0, false, false));
        }
    }
}
