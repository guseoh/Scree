<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/brand/scree-banner-dark.svg">
    <img src="assets/brand/scree-banner-light.svg" width="760" alt="Scree — JDBC 커넥션 프로파일러">
  </picture>
</p>

<p align="center"><b>커넥션을 점유하는 동안 어디에 시간이 쓰였는지 확인하세요.</b></p>

<p align="center">
  <a href="https://github.com/guseoh/Scree/actions/workflows/ci.yml"><img src="https://github.com/guseoh/Scree/actions/workflows/ci.yml/badge.svg?branch=main" alt="CI"></a>
  <img src="https://img.shields.io/badge/Java-25-536b75" alt="Java 25">
  <img src="https://img.shields.io/badge/status-early%20development-64748b" alt="초기 개발 단계">
</p>

<p align="center">
  <a href="README.md">English</a> · <a href="docs/architecture.md">아키텍처</a> · <a href="docs/development/ROADMAP.md">로드맵</a>
</p>

Scree는 Spring과 MySQL을 위한 경량 JDBC 커넥션 프로파일러다. 로컬 부하 테스트에서 짧게 수집한 이벤트를 분석해 개별 커넥션 대여 구간과 HTTP 요청, 트랜잭션, JDBC 호출 및 관측된 데이터베이스 락 경합을 연결하는 것을 목표로 개발 중이다.

> **초기 개발 단계.** 저장소의 Spring Boot·HikariCP·MySQL 8.4 Testbed에서 JDBC Lease 캡처를 검증했다.

## 왜 Scree인가?

커넥션 풀 포화 지표는 요청이 대기하고 있음을 보여준다. 그러나 개별 커넥션이 점유되는 동안 어떤 작업이 이루어졌는지까지 설명하지는 못한다.

Scree는 별도 모니터링 서버나 도메인 코드 곳곳의 진단 계측 없이 이 질문에 답할 수 있는 도구를 지향한다. 개발 동기는 PawCycle Commerce의 실제 부하 테스트 분석 과정에서 비롯됐다. [커넥션 풀 포화](https://github.com/guseoh/pawcycle-commerce/issues/314), [Checkout 응답 지연](https://github.com/guseoh/pawcycle-commerce/issues/333), [InnoDB 락 관측](https://github.com/guseoh/pawcycle-commerce/pull/104)을 참고할 수 있다.

## 현재 수집하는 데이터

- **커넥션 대여.** 획득 시도, 타임아웃, 반납을 동기 HTTP 요청 및 Spring JDBC 트랜잭션에 연결한다.
- **JDBC 호출.** 실행, 커밋, 롤백의 경과 시간과 확인 가능한 물리 MySQL 세션 ID를 기록한다.
- **로컬 JSONL.** 짧은 캡처를 파일로 저장하고 드롭과 불완전한 Lease를 표시한다. 기본 캡처는 SQL 원문, 바인딩 값, 요청 본문을 제외한다.

## 동작 방식

현재 Testbed는 동기 HTTP, Spring 트랜잭션, JDBC 이벤트를 하나의 로컬 캡처로 연결한다.

```text
HTTP 요청 → Spring JDBC 트랜잭션 → JDBC 호출 → HikariCP → MySQL 8.4
    │                │                 │
    └────────────────┴──── Scree 캡처 ─┘
                               │
                             JSONL
```

HikariCP 바로 위의 JDBC API 경계를 측정한다. JDBC 경과 시간에는 클라이언트와 네트워크 비용이 포함된다. HikariCP가 연결을 재사용하면 여러 Lease에서 같은 물리 세션 ID가 나타날 수 있다.

초기 대상은 로컬 또는 격리된 테스트 환경의 동기식 Spring Boot 애플리케이션, 하나의 주요 HikariCP DataSource 및 MySQL 8.4다.

## 개발 상태

[Slice 1 검증 결과](results/slice-01.md)에서 실제 커넥션 재사용, 획득 타임아웃, HTTP 요청 연결, MySQL 데이터와 대조한 트랜잭션 결과를 확인할 수 있다.

| 영역 | 상태 |
| --- | --- |
| 빌드 기반 및 개발 하네스 | 검증 완료 |
| JDBC Lease 캡처 | Testbed 검증 완료 |
| 시간 구간 분해 및 락 관계 분석 | 개발 예정 |
| CLI, Perfetto 및 부하 테스트 실험 | 개발 예정 |

아직 제품 릴리스와 벤치마크는 없다.

## 소스 빌드

JDK 25가 필요하며 Gradle Wrapper를 사용한다.

```sh
git clone https://github.com/guseoh/Scree.git
cd Scree
sh ./gradlew --no-daemon build
```

Windows에서는 `.\gradlew.bat --no-daemon build`를 실행한다. Docker가 실행 중인 환경에서 `sh ./gradlew :testbed:integrationTest`로 임시 MySQL 8.4.9 컨테이너에서 캡처를 재현할 수 있다. [Testbed 가이드](docs/learning/01-lease-capture.md#직접-확인하기)에서는 로컬 JSONL을 직접 확인하는 방법을 설명한다.

## 문서

[아키텍처](docs/architecture.md) · [제품 범위](docs/development/SPEC.md) · [로드맵](docs/development/ROADMAP.md) · [현재 상태](docs/development/STATUS.md)
