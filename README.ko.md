# <img src="assets/brand/scree-mark.svg" alt="" width="32" height="32"> Scree

**커넥션을 점유하는 동안 어디에 시간이 쓰였는지 확인하세요.**

[English](README.md) · [아키텍처](docs/architecture.md)

Scree는 Spring과 MySQL을 위한 경량 JDBC 커넥션 프로파일러다. 로컬 부하 테스트에서 짧게 캡처한 데이터를 오프라인에서 분석해 요청이 커넥션을 얼마나 기다렸고 점유 중 어떤 작업이 있었는지 살펴보는 도구를 개발하고 있다.

## Scree로 확인하려는 것

- 커넥션 획득에 걸린 시간과 해당 커넥션을 사용한 요청 또는 트랜잭션
- 커넥션 점유 중 JDBC 실행, 커밋, 롤백이 차지한 시간과 귀속할 수 없는 나머지 시간
- 락을 보유하거나 기다리는 것으로 관측된 MySQL 세션과 연결할 수 있는 커넥션 대여 구간

## 예정된 사용 흐름

동기식 Spring Boot 애플리케이션에서 캡처를 켜고 부하 테스트를 실행한 뒤, 로컬 보고서나 Perfetto 트레이스를 확인한다. HikariCP 바로 위의 JDBC 경계와 MySQL 8.4 관측을 연결하는 것이 목표다.

## 개발 상태

**Phase 0 · 프로젝트 기반.** 현재 저장소에는 설계와 개발 하네스가 있다. JDBC 캡처, CLI 보고서, Perfetto 내보내기는 이후 개발 범위다.

[제품 범위와 개발 배경](docs/development/SPEC.md) · [로드맵](docs/development/ROADMAP.md) · [현재 상태](docs/development/STATUS.md)
