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

> **초기 개발 단계.** 프로젝트 기반은 구축했으며 캡처, 분석 및 시각화 기능은 개발 예정이다. 아직 애플리케이션에 부착하거나 운영 환경에서 사용할 수 없다.

## 왜 Scree인가?

커넥션 풀 포화 지표는 요청이 대기하고 있음을 보여준다. 그러나 개별 커넥션이 점유되는 동안 어떤 작업이 이루어졌는지까지 설명하지는 못한다.

Scree는 별도 모니터링 서버나 도메인 코드 곳곳의 진단 계측 없이 이 질문에 답할 수 있는 도구를 지향한다. 개발 동기는 PawCycle Commerce의 실제 부하 테스트 분석 과정에서 비롯됐다. [커넥션 풀 포화](https://github.com/guseoh/pawcycle-commerce/issues/314), [Checkout 응답 지연](https://github.com/guseoh/pawcycle-commerce/issues/333), [InnoDB 락 관측](https://github.com/guseoh/pawcycle-commerce/pull/104)을 참고할 수 있다.

## 주요 기능 (개발 예정)

- **커넥션 추적.** 획득 시도와 성공한 Lease를 HTTP 요청 및 Spring 트랜잭션에 연결한다.
- **점유 시간 분석.** JDBC 실행, 커밋, 롤백 및 기타 관측된 작업과 귀속되지 않은 시간을 중복 없이 구분한다.
- **락 관계 분석.** 폴링에서 관측한 MySQL blocker/waiter 관계를 물리 세션과 개별 Lease에 근거가 있는 경우 연결한다.
- **로컬 분석.** 별도 저장 서비스 없이 짧은 JSONL 캡처를 CLI 보고서와 Perfetto 타임라인으로 분석한다.

## 동작 방식

수집은 애플리케이션 내부에서, 분석은 오프라인에서 수행하는 구조를 목표로 한다.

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

HikariCP 바로 위의 JDBC API 경계를 측정하며 풀 내부의 정확한 대여·반납 시점과 동일하다고 가정하지 않는다. JDBC 경과 시간에는 클라이언트와 네트워크 비용이 포함되고, 폴링으로 관측한 락 관계는 정확한 락 지속 시간을 뜻하지 않는다. 누락되거나 모호한 증거는 해당 상태로 표시한다.

초기 대상은 로컬 또는 격리된 테스트 환경의 동기식 Spring Boot 애플리케이션, 하나의 주요 HikariCP DataSource 및 MySQL 8.4다.

## 개발 상태

[초기 기반 CI](https://github.com/guseoh/Scree/actions/runs/48748365320)는 Linux와 Windows에서 통과했다. 이 검증은 빌드 기반과 Java Toolchain에 한정되며 실제 프로파일러 검증을 의미하지 않는다.

| 영역 | 상태 |
| --- | --- |
| 빌드 기반 및 개발 하네스 | 검증 완료 |
| JDBC Lease 캡처 | 다음 작업 |
| 시간 구간 분해 및 락 관계 분석 | 개발 예정 |
| CLI, Perfetto 및 부하 테스트 실험 | 개발 예정 |

아직 제품 릴리스와 벤치마크는 없다.

## 소스 빌드

JDK 25가 필요하며 Gradle Wrapper를 사용한다. 현재 빌드는 프로젝트 기반을 검증하기 위한 것으로 실행 가능한 프로파일러를 제공하지 않는다.

```sh
git clone https://github.com/guseoh/Scree.git
cd Scree
sh ./gradlew --no-daemon build
```

Windows에서는 `.\gradlew.bat --no-daemon build`를 실행한다.

## 문서

[아키텍처](docs/architecture.md) · [제품 범위](docs/development/SPEC.md) · [로드맵](docs/development/ROADMAP.md) · [현재 상태](docs/development/STATUS.md)
