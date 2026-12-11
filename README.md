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

> **Early development.** The project foundation is in place; capture, analysis and visualization are planned, not yet available. Scree is not ready for application integration or production use.

## Why Scree?

A saturated connection pool tells you that requests are waiting. It does not, by itself, tell you what each connection is doing while it is held.

Scree is being built to answer that question without adding a new monitoring server or scattering diagnostic code across the application. The motivation comes from real load-test investigations in PawCycle Commerce: [connection pool saturation](https://github.com/guseoh/pawcycle-commerce/issues/314), [checkout latency](https://github.com/guseoh/pawcycle-commerce/issues/333) and [InnoDB lock observations](https://github.com/guseoh/pawcycle-commerce/pull/104).

## What Scree is designed to show

- **Connection tracing.** Follow acquisition attempts and successful leases, linked to HTTP requests and Spring transactions.
- **Lease attribution.** Separate observed JDBC execution, commit, rollback and other work from unattributed time without double counting.
- **Lock correlation.** Connect sampled MySQL blocker/waiter relationships to physical sessions and individual leases where evidence permits.
- **Local analysis.** Inspect a short JSONL capture using a CLI report or a Perfetto timeline, without a separate storage service.

## How it works

The intended workflow keeps collection inside the application and analysis offline.

```text
Spring application                     MySQL 8.4
        │                                   │
   JDBC capture                      Lock observations
        │                                   │
        └──────────── JSONL ────────────────┘
                         │
                   Scree analyzer
                         │
                  CLI / Perfetto
```

Scree measures the JDBC API boundary above HikariCP, not the exact internal pool borrow/return instants. JDBC elapsed time includes client-side and network costs; sampled lock observations are not exact lock durations. Missing or ambiguous evidence is reported as such.

The initial target is a synchronous Spring Boot application with one primary HikariCP DataSource and MySQL 8.4, running in a local or isolated test environment.

## Development status

The [initial foundation CI](https://github.com/guseoh/Scree/actions/runs/48748365320) passed on Linux and Windows. These checks verify the build foundation and Java toolchain, not the profiler itself.

| Area | Status |
| --- | --- |
| Build foundation and engineering harness | Verified |
| JDBC lease capture | Next |
| Temporal attribution and lock correlation | Planned |
| CLI, Perfetto and load-test experiments | Planned |

No product release or benchmark is available yet.

## Build from source

Requires JDK 25. Gradle is provided through the checked-in wrapper. The current build validates the foundation only; it does not produce a usable profiler.

```sh
git clone https://github.com/guseoh/Scree.git
cd Scree
sh ./gradlew --no-daemon build
```

On Windows, use `.\gradlew.bat --no-daemon build`.

## Documentation

[Architecture](docs/architecture.md) · [Product scope](docs/development/SPEC.md) · [Roadmap](docs/development/ROADMAP.md) · [Current status](docs/development/STATUS.md)
