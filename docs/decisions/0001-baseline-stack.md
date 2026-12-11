# ADR 0001 · 기준 스택과 계측 경계

**상태** 채택. 로컬 빌드 증거와 실행 미검증 범위는 [STATUS](../development/STATUS.md)에 기록한다.

## 선택

- **Java 25, Gradle 9.5.1.** Java 21과 25는 LTS다. 실제 부착 대상인 PawCycle이 Java 25와 Wrapper 9.5.1을 사용한다. 동일한 기준은 부착 시 도구와 의존성 차이를 줄인다. Java 21이 필요한 대상은 별도 호환 검증이 필요하다. Gradle의 Java 25 실행·Toolchain 지원은 9.1부터다. [Java 지원 로드맵](https://www.oracle.com/java/technologies/java-se-support-roadmap.html), [Gradle 호환성](https://docs.gradle.org/current/userguide/compatibility.html), [Gradle 9.5.1 릴리스](https://docs.gradle.org/9.5.1/release-notes.html), [PawCycle Wrapper](https://github.com/guseoh/pawcycle-commerce/blob/main/backend/gradle/wrapper/gradle-wrapper.properties)
- **Slice 1 Testbed의 기준 Spring Boot 4.1.0.** PawCycle의 실제 선언에 맞춘다. Boot 3.5는 Spring Framework 6.2와 Servlet 6.0을 사용하고 공식 Gradle 통합은 8.x까지다. Boot 4.0·4.1은 Spring Framework 7과 Servlet 6.1을 사용하고 Gradle 9.x를 지원한다. Boot 3.x와 Java 21 조합은 필요성이 생길 때 검토한다. [Boot 3.5 요구사항](https://docs.spring.io/spring-boot/3.5/system-requirements.html), [Boot 4.0 요구사항](https://docs.spring.io/spring-boot/4.0/system-requirements.html), [Boot 4.1 요구사항](https://docs.spring.io/spring-boot/4.1/system-requirements.html), [Boot 4.1.0 릴리스](https://github.com/spring-projects/spring-boot/releases/tag/v4.1.0), [PawCycle 빌드](https://github.com/guseoh/pawcycle-commerce/blob/main/backend/build.gradle)
- **HikariCP, Connector/J와 Jackson은 Slice 1에서 Boot 관리 버전을 우선 사용한다.** 실제 해석된 버전과 MySQL 8.4 패치·이미지를 기록하고, Driver의 세션 ID 경계와 연결 재사용을 실제 DB에서 확인한다. JUnit/Testcontainers는 실제 테스트에 맞춰 도입하고 Compose는 반복 실험에 필요할 때 추가한다. Picocli, Perfetto Trace Event Format, k6 연동은 각 담당 Slice에서 확정한다.
- **Scree가 직접 관리하는 JDBC 래퍼를 첫 계측 구현으로 검토한다.** 획득 실패, 논리 Lease 수명, `close()`의 양쪽 경계, 예외 및 세션 ID를 한 계약에서 제어할 수 있고 그 경계를 학습할 수 있다. datasource-proxy 사용은 실행 콜백과 위임 코드의 작성량을 줄일 수 있다. Slice 1에서 회귀 비용, 정확도, 제어 가능성, 오버헤드를 비교한다. JDBC 래퍼에서는 특히 `unwrap`, `isWrapperFor`, Statement에서 Connection으로 돌아오는 경로, 중복 `close()`와 원래 예외 보존을 검증한다.

## 검증과 재검토

Phase 0은 JDK·Gradle·빌드 설정을 검증한다. Boot 플러그인, 의존성 호환성과 계측의 적합성은 Slice 1에서 `dependencies`/`dependencyInsight`와 실제 통합 검증으로 판단한다. PawCycle의 기준이 이동하거나 Java 21 수요, 지원 일정, JDBC 동작 보존 또는 무왕복 식별 문제가 확인되면 관련 결정을 재검토한다.
