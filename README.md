<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/brand/scree-banner-dark.svg">
    <img src="assets/brand/scree-banner-light.svg" width="760" alt="Scree — Real-Time JDBC & JPA Connection Profiler">
  </picture>
</p>

<p align="center"><b>See exactly where your database connections spend every millisecond.</b></p>

<p align="center">
  <a href="https://github.com/guseoh/Scree/actions/workflows/ci.yml"><img src="https://github.com/guseoh/Scree/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
  <img src="https://img.shields.io/badge/Java-25-536b75" alt="Java 25">
  <img src="https://img.shields.io/badge/Spring%20Boot-4.1-478458" alt="Spring Boot 4.1">
  <img src="https://img.shields.io/badge/MySQL-8.4-4479a1" alt="MySQL 8.4">
  <img src="https://img.shields.io/badge/PostgreSQL-16%2B-336791" alt="PostgreSQL">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache%202.0-64748b" alt="Apache 2.0 License"></a>
</p>

<p align="center">
  <a href="README.ko.md">한국어</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="#feature-tour">Feature Tour</a> ·
  <a href="#quick-start">Quick Start</a> ·
  <a href="#cli--ci-regression-gate">CLI &amp; CI Gate</a> ·
  <a href="#benchmarks--testing">Benchmarks</a>
</p>

<br>

<p align="center">
  <img src="assets/screenshots/timeline-inspector.png" width="100%" alt="Scree Pool Slot Timeline with Minimap Scrubber, External HTTP I/O Attribution, and Lease Inspector Drawer showing Call-Site">
</p>

**Scree** is a local, zero-APM **real-time JDBC & JPA connection profiler** for Spring Boot, HikariCP, MySQL 8.4, and PostgreSQL. Designed for short capture windows during local or isolated load tests, Scree correlates every connection lease with HTTP routes, Spring transactions (`JdbcTransactionManager` / `JpaTransactionManager` / OSIV / `REQUIRES_NEW`), outbound HTTP calls (`RestTemplate` / `RestClient`), slow-lease Java call-sites, normalized SQL hotspots, and live database lock waits—without touching domain code.

---

## Why Scree?

Pool saturation metrics only tell you *that* threads are waiting for a connection. They never tell you *why* the held connections aren't coming back:

- Is a checkout transaction holding an **InnoDB / PostgreSQL row lock** while waiting 255 ms on an external payment API?
- Is a Hibernate query triggering **JPA N+1**, inside one connection lease or spread over many leases of the same request?
- Is **OSIV (`open-in-view`)** running lazy queries on a connection long after `COMMIT`?
- Which exact Java method (`Call Site`) and SQL template caused the **Root Blocker**?

Scree grew out of real load-test bottleneck investigations in PawCycle Commerce ([pool saturation](https://github.com/guseoh/pawcycle-commerce/issues/314), [checkout latency](https://github.com/guseoh/pawcycle-commerce/issues/333), [InnoDB lock observations](https://github.com/guseoh/pawcycle-commerce/pull/104)).

---

## Architecture

The target Spring Boot JVM **never** writes to SQLite or serves browser WebSockets, and the observed database is **never** used as profiler storage. All indexing, attribution, lock correlation, and UI streaming run out-of-process in `scree-server`.

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/architecture/scree-architecture-dark.png">
    <img src="assets/architecture/scree-architecture.png" width="100%" alt="Scree System Architecture: Target Spring Boot JVM with scree-capture streams JSONL v2 events to Tomcat 11 scree-server, SQLite WAL, React Canvas 2D UI, and offline Scree CLI, while polling MySQL 8.4 Performance Schema or PostgreSQL pg_locks over a dedicated read-only connection">
  </picture>
</p>

| Component | Responsibility |
| --- | --- |
| **`scree-spring-boot-starter`** | Zero-code auto-configuration wrapping single or multiple `DataSource` beans (Primary + Read Replica, strictly below `LazyConnectionDataSourceProxy`), Spring transaction managers, and `RestTemplate` / `RestClient.Builder`. |
| **`scree-capture`** | Lock-free CAS capture state machine, non-proxy concrete JDBC wrappers, 0-RTT session ID resolution (`JdbcConnection.getId()` / `PGConnection.getBackendPID()`), `StackWalker` call-site capture on slow leases (`>= 50 ms`), and dedicated read-only MySQL / PostgreSQL lock pollers. |
| **`events.jsonl` (Schema v2)** | Append-only batched telemetry log written by a single background daemon thread. Portable across machines for offline CLI analysis, CI gates, or Web UI drag-and-drop import. |
| **`scree-server` (`:19420`)** | Embedded Tomcat 11 server that tails `events.jsonl` by byte offset, streams single-pass finalization into embedded SQLite WAL (`~/.scree/scree.db`), serves REST + 300 ms WebSocket `LIVE_TICK` frames, and exports Perfetto JSON & Markdown reports. |
| **`scree-ui`** | React 19 + TypeScript + Canvas 2D profiler interface with True Black monochrome dark mode, light mode, and instant Korean/English (`한/EN`) toggle. |

---

## Feature Tour

### 1. Overview Dashboard & 100% Exclusive Lease Attribution
Every millisecond of a connection lease is partitioned via a sweep-line engine into mutually exclusive categories—`JDBC_EXECUTE`, `JDBC_COMMIT_ROLLBACK`, `JDBC_OTHER`, `EXTERNAL_IO_OBSERVED`, `NON_JDBC_RESIDUAL`, and `UNKNOWN`—guaranteeing **exact sum equality** (`slicesSum == leaseDuration`) with zero double counting.

<img src="assets/screenshots/overview.png" width="100%" alt="Scree Overview Dashboard showing pool saturation, P95 wait/hold latencies, anomaly chips, 100% exclusive attribution bar with External HTTP I/O, and top bottleneck routes">

### 2. Canvas 2D Pool Slot Timeline, Minimap & Lease Inspector
Visualize every physical database connection lane at 60 fps with wheel/brush zoom, a 42 px **Minimap scrubber**, `#lease / route` search highlight, multi-pool filtering (Primary / Replica), and keyboard shortcuts (`W/S` zoom · `A/D` pan · `0` reset · `Esc` close drawer). Clicking any bar opens the 3-tab **Lease Inspector Drawer** with slow-lease **Call-Site**, chronological SQL + outbound HTTP operations, and lock evidence.

<img src="assets/screenshots/timeline-inspector.png" width="100%" alt="Scree Pool Slot Timeline with Minimap, External HTTP I/O segment, POLL_GAP band, and Lease Inspector Drawer">

### 3. Lock Contention Graph — Root Blocker & Deadlock Detection
Dedicated read-only lock polling correlates MySQL `performance_schema.data_lock_waits` or PostgreSQL `pg_blocking_pids()` / `pg_locks` to active leases, highlighting **Root Blockers**, flagging **Deadlock Cycles**, and honestly preserving `POLL_GAP` blind spots and `AMBIGUOUS` / `UNMATCHED` mappings.

<img src="assets/screenshots/locks.png" width="100%" alt="Scree Lock Contention Dependency Graph highlighting Lease #1 as ROOT BLOCKER with lock wait edge details">

### 4. SQL Hotspots & JPA N+1 Explorer
Aggregates literal-masked SQL fingerprints (`NORMALIZED`, `HASH_ONLY`, or `OFF` mode) by total time, execution count, P95 latency, and per-request and per-lease repetition to pinpoint JPA N+1 queries without ever recording raw bind parameters or PII.

<img src="assets/screenshots/sql-hotspots.png" width="100%" alt="Scree SQL Hotspots table with normalized templates, P95 latency bars, and N+1 suspected lease counts">

### 5. Quantitative Before-After Comparison & Markdown Export
Compare any two captures side-by-side to verify tuning impact across P95 acquire wait, P95 lease hold, failed acquires, lock waits, N+1/OSIV counts, exclusive attribution shifts, and SQL fingerprint diffs (`IMPROVED`, `REGRESSED`, `REMOVED_IN_TARGET`, `NEW_IN_TARGET`)—and export ready-to-paste GitHub Markdown reports (`.md`).

<img src="assets/screenshots/compare.png" width="100%" alt="Scree Before-After Comparison showing -128ms P95 acquire wait, -277ms P95 hold, zero lock waits, and attribution shift">

---

## Quick Start

Requires **JDK 25** and **Node 22** (for building the bundled React UI).

### 1. Build & Launch with 1-Click Demo (No Target App Required)

```bash
git clone https://github.com/guseoh/Scree.git
cd Scree

# Build the bundled React UI
cd ui && npm ci && npm run build && cd ..

# Build all modules, publish starter to ~/.m2, and assemble standalone CLI
./gradlew --no-daemon publishToMavenLocal :server:installDist

# Start local Scree server (http://127.0.0.1:19420)
./server/build/install/scree/bin/scree serve
```

> **Windows PowerShell:** replace `./gradlew` with `.\gradlew.bat` and `scree` with `.\server\build\install\scree\bin\scree.bat serve`.

Open **`http://127.0.0.1:19420/captures`** and click **`Load Demo` (`샘플 불러오기`)** to immediately seed a realistic Checkout Before/After scenario (InnoDB row lock contention, 255 ms external HTTP payment call inside `@Transactional`, JPA N+1, OSIV leak, and slow-lease Call-Site) into SQLite WAL. You can also drag-and-drop any existing `events.jsonl` file onto `/captures` to import it.

### 2. Attach to Your Spring Boot Application

Add the starter to your Spring Boot 4.x application:

```groovy
repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation 'io.github.guseoh.scree:scree-spring-boot-starter:0.1.0-SNAPSHOT'
}
```

Enable the loopback-only control API in a local or isolated load-test profile (`application-scree.properties`):

```properties
# Disabled by default; automatically blocked if 'prod' or 'production' profile is active
scree.control.enabled=true
scree.captures.dir=${user.home}/.scree/captures

# Auto-detects jdbc:mysql: (Performance Schema) and jdbc:postgresql: (pg_locks / pg_blocking_pids)
scree.lock-polling.enabled=true
```

- **Multi-DataSource (Primary / Read Replica):** Every `HikariDataSource` bean is discovered and tagged with its own `poolName` automatically; the Timeline view exposes a pool filter whenever a capture spans multiple pools.
- **External HTTP I/O Attribution:** All `RestTemplate` and `RestClient.Builder` beans are automatically instrumented to record sanitized `host` + `path` (query strings, headers, and bodies are stripped).

---

## CLI & CI Regression Gate

The standalone `scree` CLI works completely offline on any `events.jsonl` file—ideal for local scripts and CI pull-request regression gates.

```bash
# 1. Print or save a GitHub-flavored Markdown analysis report
scree analyze before.jsonl --format md --output report.md

# 2. Generate a Before-After comparison table for PR comments
scree compare before.jsonl after.jsonl --format md --output diff.md

# 3. Enforce connection-pool SLOs in CI (exits 0 on pass, 1 on violation)
scree check capture.jsonl \
  --max-p95-wait-ms 20 \
  --max-p95-hold-ms 100 \
  --max-failed-acquires 0 \
  --max-n-plus-one 0 \
  --max-n-plus-one-requests 0 \
  --max-osiv 0 \
  --max-lock-waits 0 \
  --require-complete
```

Connection usage limits are optional: `--max-repeated-acquire-requests` (requests borrowing 5+ times), `--max-concurrent-lease-requests` (requests holding 2+ connections of one pool at once) and `--max-external-io-in-tx` (remote calls made inside a transaction).

Example `scree check` output on a regressed capture:

```text
FAIL — 체크아웃 병목 · 튜닝 전 (demo-checkout-before, COMPLETE)
  [x] P95 acquire wait 130.00 ms exceeds threshold 20.00 ms
  [x] P95 lease hold 316.00 ms exceeds threshold 100.00 ms
  [x] Failed acquire attempts 1 exceeds threshold 0
  [x] N+1 suspected leases 2 exceeds threshold 0
  [x] OSIV extended leases 1 exceeds threshold 0
  [x] N+1 suspected requests 2 exceeds threshold 0
  [x] Lock wait observations 6 exceeds threshold 0
```

Example GitHub Actions step:

```yaml
- name: Enforce Scree Connection Pool SLO Gate
  run: |
    ./server/build/install/scree/bin/scree check build/scree/events.jsonl \
      --max-p95-wait-ms 25 \
      --max-failed-acquires 0 \
      --max-n-plus-one 0 \
      --max-osiv 0 \
      --require-complete
```

---

## Benchmarks & Testing

### Formal JMH Microbenchmark (`:starter:runJmh`)

Measured with **OpenJDK 25.0.4** + **JMH 1.37** on HikariCP + H2 (`SELECT id, label FROM jmh_items WHERE id = ?`, average time per full `getConnection → prepareStatement → executeQuery → close` cycle):

| Mode | Avg Time (µs/op) | Delta vs Baseline | Notes |
| --- | ---: | ---: | --- |
| `baseline_rawHikari` | **1.259 ± 0.417** | — | Uninstrumented `HikariDataSource` |
| `scree_idle` | **1.258 ± 0.462** | **~0.00 µs** | Single volatile null check; zero allocation |
| `scree_capturing_hashOnly` | **11.790 ± 7.712** | +10.53 µs | Lock-free ring enqueue + SQL hash |
| `scree_capturing_normalized` | **12.166 ± 9.592** | +10.91 µs | Lock-free ring enqueue + SQL template normalization |

### Running Tests & Benchmarks

```bash
# Full Java build + all unit, HTTP/WS, multi-pool, PostgreSQL, and 100k-event scale tests
./gradlew --no-daemon build

# Frontend TypeScript check + Vitest unit tests (12/12) + Vite production build
cd ui && npm run typecheck && npm test && npm run build && cd ..

# Formal JMH microbenchmark harness
./gradlew --no-daemon :starter:runJmh

# Real MySQL 8.4.9 InnoDB lock & Before-After integration tests (requires Docker)
./gradlew --no-daemon :testbed:integrationTest

# Controlled 5-bottleneck experiment suite (see experiments/README.md)
./experiments/run-experiments.sh
```

| Test Suite | Coverage Highlights |
| --- | --- |
| **Core & Capture** | Lock-free ring backpressure, SQL literal masking, `CaptureHttpClientInterceptor`, `CallSiteResolver`, `MySqlLockPoller`, `PostgresLockPoller`, `DbSessionIdResolver` |
| **Analyzer** | Sweep-line 100% attribution invariant, `EXTERNAL_IO_OBSERVED`, Root Blocker & Deadlock cycle DFS, N+1 / OSIV detection, `CompareEngine`, `MarkdownReportExporter`, `CiGateEvaluator`, `PerfettoExporter` |
| **Server & Scale** | SQLite WAL schema migration, `LargeCaptureScaleTest` (**100,002 events / 25,000 leases** streaming finalize & windowed timeline query), REST/WS live ticks, JSONL import, Markdown/Perfetto export, CLI `analyze`/`compare`/`check` |
| **Starter & Testbed** | Multi-DataSource Primary/Replica pool registry, Hibernate 7 / JPA / OSIV / `REQUIRES_NEW`, real MySQL 8.4.9 Testcontainers InnoDB lock correlation (verified in GitHub Actions `ubuntu-latest` CI) |

---

## Project Modules & Docs

- `core` — Schema v2 event records, `SqlNormalizer`, `SafeError`
- `capture` — Lock-free `CaptureSession`, JDBC wrappers, HTTP interceptor, `CallSiteResolver`, MySQL & PostgreSQL lock pollers
- `analyzer` — `CaptureAnalyzer`, `TemporalAttributionEngine`, `LockCorrelationEngine`, `CompareEngine`, `PerfettoExporter`, `MarkdownReportExporter`, `CiGateEvaluator`
- `server` — Embedded Tomcat 11 REST/WS server, `JsonlTailIngester`, `SqliteCaptureStore` (WAL), `ScreeServerMain` standalone CLI
- `starter` — Spring Boot 4 auto-configuration (`scree-spring-boot-starter`) + JMH benchmark harness
- `ui` — React 19 + TypeScript + Canvas 2D web dashboard
- `testbed` — Real Spring Boot + MySQL 8.4.9 Testcontainers integration test harness

Further reading: [Architecture](docs/architecture.md) · [System Design](docs/design/system-design.md) · [ERD & Data Model](docs/design/erd-and-data-model.md) · [API & WS Contract](docs/design/api-contract.md) · [Experiments Guide](experiments/README.md) · [PawCycle Playbook](experiments/pawcycle-integration.md)

---

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
