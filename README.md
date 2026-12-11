# <img src="assets/brand/scree-mark.svg" alt="" width="32" height="32"> Scree

**See where your connections spend their time.**

[한국어](README.ko.md) · [Architecture](docs/architecture.md)

Scree is a lightweight JDBC connection profiler in development for Spring and MySQL. It is designed for short captures during local load tests, with offline analysis of how long requests wait for a connection and what happens while they hold it.

## What Scree is designed to show

- How long each connection acquisition took and which request or transaction used the resulting lease.
- How much of a lease overlaps JDBC execution, commit, or rollback, and how much time remains unattributed.
- Which MySQL sessions were observed blocking or waiting, and which leases can be linked to those observations.

## How it will work

Enable capture in a synchronous Spring Boot application, run a load test, then inspect a local report or Perfetto trace. Scree is designed to observe the JDBC boundary above HikariCP and correlate it with MySQL 8.4 observations.

## Development status

**Phase 0 · Project foundation.** The repository contains the design and development harness. JDBC capture, CLI reports, and Perfetto export are planned.

[Product scope and motivation](docs/development/SPEC.md) · [Roadmap](docs/development/ROADMAP.md) · [Current status](docs/development/STATUS.md)
