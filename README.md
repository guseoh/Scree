<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/brand/scree-banner-dark.svg">
    <img src="assets/brand/scree-banner-light.svg" width="760" alt="Scree — JDBC connection profiler">
  </picture>
</p>

<p align="center"><b>See where your connections spend their time.</b></p>

<p align="center">
  <a href="https://github.com/guseoh/Scree/actions/workflows/ci.yml"><img src="https://github.com/guseoh/Scree/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
  <img src="https://img.shields.io/badge/Java-25-536b75" alt="Java 25">
  <img src="https://img.shields.io/badge/Spring%20Boot-4.1-478458" alt="Spring Boot 4.1">
  <img src="https://img.shields.io/badge/MySQL-8.4-4479a1" alt="MySQL 8.4">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-Apache%202.0-64748b" alt="Apache 2.0 License"></a>
</p>

<p align="center">
  <a href="README.ko.md">한국어</a> · <a href="docs/architecture.md">Architecture</a> · <a href="docs/development/ROADMAP.md">Roadmap</a> · <a href="results/phase-06.md">Benchmarks</a>
</p>

Scree is a local, standalone **real-time JDBC & JPA connection profiler** for Spring Boot, HikariCP, and MySQL 8.4. Designed for short capture windows during local or isolated load tests, it connects each connection lease to HTTP requests, Spring transactions (JDBC / JPA / OSIV / `REQUIRES_NEW`), normalized SQL patterns, and observed InnoDB lock contention—without an external APM server or touching domain code.

## Why Scree?

A saturated connection pool metric tells you that requests are waiting. It does not tell you what each connection is actually doing while it is held—whether it is blocked on an InnoDB row lock, executing N+1 queries, stalling on external I/O inside `@Transactional`, or staying open after commit due to OSIV.

The motivation comes from real load-test investigations in PawCycle Commerce: [connection pool saturation](https://github.com/guseoh/pawcycle-commerce/issues/314), [checkout latency](https://github.com/guseoh/pawcycle-commerce/issues/333), and [InnoDB lock observations](https://github.com/guseoh/pawcycle-commerce/pull/104).

## Key capabilities

- **Zero-code-change attachment (`scree-spring-boot-starter`).** Automatically wraps single or multiple `DataSource` beans (Primary + Read Replica, strictly below `LazyConnectionDataSourceProxy`), attaches transaction listeners to `JdbcTransactionManager` and `JpaTransactionManager` (Hibernate 7 / OSIV / `REQUIRES_NEW`), and intercepts outbound `RestTemplate` / `RestClient` HTTP calls (`EXTERNAL_IO_OBSERVED`) without recording query strings or bodies.
- **Lock-free capture hot path, slow-lease call-site, & dynamic Start/Stop.** Zero `java.lang.reflect.Proxy` boxing on JDBC wrappers, packed CAS session state, loopback-only control API (disabled by default, blocked on `prod` profiles), 0-RTT MySQL/PostgreSQL session ID lookup (`JdbcConnection.getId()` / `PGConnection.getBackendPID()`), and `StackWalker` call-site capture triggered only on slow leases (`>= 50ms`).
- **Real-time WebSocket streaming & embedded SQLite WAL.** `scree-server` tails `events.jsonl` by byte offset, indexes into `~/.scree/scree.db` (WAL mode), supports raw `.jsonl` import, and broadcasts 300ms `LIVE_TICK` updates with bounded per-client backpressure.
- **Exclusive temporal attribution.** Sweep-line partitioning guarantees that slices (`JDBC_EXECUTE`, `JDBC_COMMIT_ROLLBACK`, `JDBC_OTHER`, `EXTERNAL_IO_OBSERVED`, `NON_JDBC_RESIDUAL`, `UNKNOWN`) sum strictly to lease duration without double counting.
- **MySQL 8.4 & PostgreSQL lock contention correlation.** Dedicated read-only monitoring connection polls MySQL `performance_schema` or PostgreSQL `pg_locks`/`pg_blocking_pids`, highlighting **Root Blockers** and **Deadlock Cycles** while explicitly preserving `POLL_GAP` blind spots and `AMBIGUOUS` / `UNMATCHED` states.
- **6-screen Web UI (`scree-ui`), CLI CI Gate & Reports.** True Black monochrome dark/light UI with Korean/English toggle, Canvas 2D Pool Slot Timeline (Minimap scrubber, `W/S/A/D/0/Esc` shortcuts, lease search highlight, pool filter), Lock Contention Graph, SQL Hotspots & N+1 detector, Before-After Compare, Perfetto & Markdown report exports, and standalone `scree analyze` / `compare` / `check` CLI commands.

## Architecture

The target JVM never writes to SQLite or serves browser WebSockets directly, and the target MySQL instance is never used as profiler storage.

```text
[Target Spring Boot App]                          [MySQL 8.4]
  scree-spring-boot-starter                            │
  └─ scree-capture (JDBC Wrappers · Lock-Free Queue    ├─ performance_schema
                    SQL Normalizer · Lock Poller)      │  (dedicated monitor conn)
          │ (batched JSONL flush)
          ▼
    events.jsonl ──▶ [scree-server (Embedded Tomcat 11 · :19420)]
                       ├── JsonlTailIngester (byte-offset tail)
                       ├── SqliteCaptureStore (WAL · ~/.scree/scree.db)
                       ├── scree-analyzer (Attribution · Locks · SQL/N+1 · Compare)
                       └── LiveTickAggregator + WebSocket Hub (/ws/captures/{id}/live)
                                   │ (REST + WS)
                                   ▼
                     [scree-ui (React 19 · TypeScript · Canvas 2D)]
```

## Quick start

Requires **JDK 25** and **Node 22** (for building the bundled UI).

### 1. Build from source & publish starter locally

```sh
git clone https://github.com/guseoh/Scree.git
cd Scree

# Build the React UI bundle (embedded into scree-server)
cd ui && npm ci && npm run build && cd ..

# Build all Java modules and publish starter artifacts to ~/.m2
sh ./gradlew --no-daemon publishToMavenLocal build
```

On Windows PowerShell:

```powershell
cd ui; npm ci; npm run build; cd ..
.\gradlew.bat --no-daemon publishToMavenLocal build
```

### 2. Attach to a Spring Boot app (local / isolated test profile)

```groovy
repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation 'io.github.guseoh.scree:scree-spring-boot-starter:0.1.0-SNAPSHOT'
}
```

```properties
# application-scree.properties (loopback-only; auto-blocked when prod/production profile is active)
scree.control.enabled=true
scree.captures.dir=${user.home}/.scree/captures
scree.lock-polling.enabled=true
```

### 3. Launch the local Scree server & Web UI

Run directly via Gradle, or install the standalone `scree` CLI distribution (with bundled UI and `--enable-native-access`):

```sh
# Option A: Gradle run
sh ./gradlew --no-daemon :server:runServer

# Option B: Standalone CLI distribution (web server, offline analysis, Before-After compare, CI gate)
sh ./gradlew --no-daemon :server:installDist
./server/build/install/scree/bin/scree serve
./server/build/install/scree/bin/scree analyze events.jsonl --format md --output report.md
./server/build/install/scree/bin/scree compare before.jsonl after.jsonl --format md
./server/build/install/scree/bin/scree check events.jsonl --max-p95-wait-ms 20 --max-n-plus-one 0 --require-complete

# Option C: Formal JMH microbenchmark
sh ./gradlew --no-daemon :starter:runJmh
```

Open `http://127.0.0.1:19420` in your browser, start a short capture during your load test, watch the live pool timeline, stop, and compare Before-After runs.

## Verification & benchmark highlights

All 6 phases and 3 hardening refactors are verified on both `ubuntu-latest` (including MySQL 8.4.9 Testcontainers integration tests) and `windows-latest`.

| Phase | Scope | Status | Verification & Guide |
| --- | --- | --- | --- |
| Phase 0 | Architecture, SQLite WAL ERD, REST/WS & UI contracts | Verified | [Guide](docs/guides/phase-00-architecture-and-design.md) |
| Phase 1 | `scree-core` schema v2, SQL normalizer, lock-free capture, Start/Stop | Verified | [Results](results/phase-01.md) · [Guide](docs/guides/phase-01-jdbc-capture-and-lockfree.md) |
| Phase 2 | `JsonlTailIngester`, SQLite WAL store, attribution, SQL/N+1, Compare | Verified | [Results](results/phase-02.md) · [Guide](docs/guides/phase-02-storage-and-attribution.md) |
| Phase 3 | MySQL 8.4 Performance Schema lock poller & lease correlation | Verified | [Results](results/phase-03.md) · [Guide](docs/guides/phase-03-mysql-lock-correlation.md) |
| Phase 4 | Embedded Tomcat REST + WebSocket Live Tick + 6-view Canvas 2D UI | Verified | [Results](results/phase-04.md) · [Guide](docs/guides/phase-04-realtime-streaming-and-ui.md) |
| Phase 5 | `scree-spring-boot-starter`, `JpaTransactionManager`, Hibernate/OSIV, `REQUIRES_NEW` | Verified | [Results](results/phase-05.md) · [Guide](docs/guides/phase-05-spring-starter-and-osiv.md) |
| Phase 6 | Overhead benchmark, 5 controlled bottleneck experiments, Maven local publish | Verified | [Results](results/phase-06.md) · [Guide](docs/guides/phase-06-experiments-and-benchmark.md) |

Reproduce the overhead benchmark and controlled Before-After experiments (see [experiments/README.md](experiments/README.md) and [results/phase-06.md](results/phase-06.md)):

```sh
# Local H2 + Hibernate overhead benchmark & 4 bottleneck experiments (no Docker required)
./experiments/run-experiments.sh

# Include real MySQL 8.4.9 InnoDB integration tests (requires Docker)
sh ./gradlew --no-daemon :testbed:integrationTest
```

## Documentation

- [Architecture](docs/architecture.md) · [Product Spec](docs/development/SPEC.md) · [Roadmap](docs/development/ROADMAP.md) · [Status](docs/development/STATUS.md)
- Detailed design: [System Design](docs/design/system-design.md) · [ERD & Data Model](docs/design/erd-and-data-model.md) · [API & WS Contract](docs/design/api-contract.md) · [UI/UX Design](docs/design/ui-ux-design.md)
- Real-world playbook: [PawCycle Integration Guide](experiments/pawcycle-integration.md)

## License

Licensed under the [Apache License, Version 2.0](LICENSE).
