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
  <img src="https://img.shields.io/badge/status-early%20development-64748b" alt="Early development">
</p>

<p align="center">
  <a href="README.ko.md">한국어</a> · <a href="docs/architecture.md">Architecture</a> · <a href="docs/development/ROADMAP.md">Roadmap</a>
</p>

Scree is a lightweight JDBC connection profiler in development for Spring and MySQL. It is designed for short captures during local load tests, connecting individual connection leases with requests, transactions, JDBC calls and observed database lock contention.

> **Early development.** JDBC lease capture is verified in the bundled Spring Boot, HikariCP and MySQL 8.4 Testbed.

## Why Scree?

A saturated connection pool tells you that requests are waiting. It does not, by itself, tell you what each connection is doing while it is held.

Scree is being built to answer that question without adding a new monitoring server or scattering diagnostic code across the application. The motivation comes from real load-test investigations in PawCycle Commerce: [connection pool saturation](https://github.com/guseoh/pawcycle-commerce/issues/314), [checkout latency](https://github.com/guseoh/pawcycle-commerce/issues/333) and [InnoDB lock observations](https://github.com/guseoh/pawcycle-commerce/pull/104).

## What Scree captures

- **Connection leases.** Follow acquisition attempts, timeouts and returns, linked to synchronous HTTP requests and Spring JDBC transactions.
- **JDBC calls.** See execution, commit and rollback intervals alongside the physical MySQL session ID when it is available.
- **Local JSONL.** Capture a short run to a file with a summary of dropped events and incomplete leases. The default capture excludes SQL text, parameter values and request bodies.

## How it works

The current Testbed links synchronous HTTP, Spring transaction and JDBC events in one local capture.

```text
HTTP request → Spring JDBC transaction → JDBC calls → HikariCP → MySQL 8.4
       │                 │                    │
       └─────────────────┴──── Scree capture ─┘
                                    │
                                  JSONL
```

Scree measures the JDBC API boundary above HikariCP. JDBC elapsed time includes client-side and network costs. The physical session ID can recur in successive leases when HikariCP reuses a connection.

The initial target is a synchronous Spring Boot application with one primary HikariCP DataSource and MySQL 8.4, running in a local or isolated test environment.

## Development status

The [Slice 1 verification](results/slice-01.md) covers real connection reuse, acquisition timeout, HTTP correlation, and transaction outcomes checked against MySQL data.

| Area | Status |
| --- | --- |
| Build foundation and engineering harness | Verified |
| JDBC lease capture | Verified in the Testbed |
| Temporal attribution and lock correlation | Planned |
| CLI, Perfetto and load-test experiments | Planned |

No product release or benchmark is available yet.

## Build from source

Requires JDK 25. Gradle is provided through the checked-in wrapper.

```sh
git clone https://github.com/guseoh/Scree.git
cd Scree
sh ./gradlew --no-daemon build
```

On Windows, use `.\gradlew.bat --no-daemon build`. To reproduce lease capture with a temporary MySQL 8.4.9 container, run `sh ./gradlew :testbed:integrationTest` with Docker running. See the [Testbed guide](docs/learning/01-lease-capture.md#직접-확인하기) to inspect a JSONL file locally.

## Documentation

[Architecture](docs/architecture.md) · [Product scope](docs/development/SPEC.md) · [Roadmap](docs/development/ROADMAP.md) · [Current status](docs/development/STATUS.md)
