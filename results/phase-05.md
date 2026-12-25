# Phase 5 검증 결과 · `scree-spring-boot-starter` & JPA/Hibernate/OSIV

## 환경 및 범위

- 기준 커밋: `f9cfccb` (`main`, 트랙 B PR #9~#11 병합 후)
- 작업 브랜치: `feat/phase-5-spring-starter-and-osiv`
- 로컬 환경: Windows PowerShell 5.1, OpenJDK Temurin 25.0.4.1, Gradle 9.5.1, Spring Boot 4.1.0 BOM, Hibernate ORM 7.4.1.Final, Apache Tomcat 11.0.22, H2 2.4.240
- 구현 범위:
  - `:capture` 보강:
    - `CaptureController`: `PoolInfo` record 및 지연 `Supplier<PoolInfo>` / `Supplier<MonitorConnectionFactory>` 생성자 오버로드 추가 (기존 생성자 3종 하위 호환 유지)
    - `CaptureContext` & `CaptureTransactionListener`: `Transaction.suspended` 상태 및 `TransactionSynchronization.suspend()`/`resume()` 등록으로 `REQUIRES_NEW`/`NOT_SUPPORTED` 일시중단·복원 경계를 모호 플래그 없이 추적 (동기화 비활성 시 기존 보수적 `ambiguous` 유지)
    - `CaptureTransactionListenerTest` 4건 추가
  - `:starter` (`scree-spring-boot-starter`) 신규 모듈:
    - `ScreeProperties`, `ScreeSessionHolder`, `ScreePoolRegistry` (런타임 HikariCP 선택적 링크 `HikariSupport`), `ScreeDataSourceBeanPostProcessor` (`LazyConnectionDataSourceProxy` 하위 래핑 및 멱등 가드), `ScreeTransactionManagerBeanPostProcessor` (`JpaTransactionManager` → `"JPA"`, `JdbcTransactionManager`/`DataSourceTransactionManager` → `"JDBC"`, 기존 리스너 보존), `ScreeAutoConfiguration` (`@Role(BeanDefinition.ROLE_INFRASTRUCTURE)`, 루프백 제어 API 기본 비활성 + `prod` 차단 가드)
    - `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 등록
    - `ScreeAutoConfigurationTest` 5건 + `StarterJpaOsivIntegrationTest` 3건 (실제 Spring Boot `RANDOM_PORT` + Hibernate 7.4.1.Final + H2 2.4.240)
  - `:testbed` 무설정 전환 및 JPA/OSIV 시나리오 확장:
    - 수동 `TestbedConfiguration.java` 삭제, `:starter` + `spring-boot-starter-data-jpa` 의존성으로 전환
    - `application.properties`, `schema.sql`(`customer_orders`, `order_items`), `jpa/` 패키지(`CustomerOrder`, `OrderItem`, `CustomerOrderRepository`, `OrderService`, `OrderController`) 추가
    - `TestbedMysqlTest`: `DataSource` 언래핑 전환 + `starterAutoInstrumentsJpaOsivOnVsOffAndHibernateFlushAgainstMysql`, `starterPreservesRequiresNewTransactionBoundariesOnMysql` 추가

## 검증 결과

### 로컬 빌드 및 단위/통합 테스트
- `git diff --check` — 오류 없음
- `.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava` — **`BUILD SUCCESSFUL in 1m 9s`** (29 actionable tasks: 9 executed, 20 up-to-date)
  - `:core:test`: **7건 통과** (1 suite, 0 failures)
  - `:capture:test`: **16건 통과** (6 suites, 0 failures — `CaptureTransactionListenerTest` 4건 포함)
  - `:analyzer:test`: **10건 통과** (5 suites, 0 failures)
  - `:server:test`: **7건 통과** (4 suites, 0 failures)
  - `:starter:test`: **8건 통과** (2 suites, 0 failures — `ScreeAutoConfigurationTest` 5건, `StarterJpaOsivIntegrationTest` 3건)
  - **총 Java 단위/통합 테스트**: **48건 통과** (18 suites, 0 failures)
  - `:testbed:compileIntegrationTestJava`: 컴파일 통과
- 로컬 Docker 미기동으로 실제 MySQL 8.4.9 `:testbed:integrationTest`는 로컬 `NOT_RUN`이며 GitHub Actions `ubuntu-latest` CI에서 실행한다.

### 시행착오 및 해결 기록
1. **중첩 `ServletFilterConfiguration`의 `@ConditionalOnBean(CaptureController.class)` 평가 순서**: 중첩 설정 클래스의 조건이 외부 클래스의 `screeCaptureController` 빈 등록 전에 평가되어 `CaptureControlFilter`가 누락(`404`)되었다. 조건을 `@ConditionalOnProperty(prefix = "scree.control", name = "enabled", havingValue = "true")`로 정리하고 인프라 빈에 `@Role(BeanDefinition.ROLE_INFRASTRUCTURE)`를 부여해 경고까지 제거했다.
2. **`LazyConnectionDataSourceProxy.checkDefaultConnectionProperties()` 프로브**: `defaultAutoCommit` / `defaultTransactionIsolation`이 `null`이면 첫 `getConnection()` 호출 시 기본 속성 확인용 실제 커넥션을 1회 빌려 빈 트랜잭션에서도 `LEASE_ACQUIRE`가 2건으로 관측되었다. 테스트에서 기본 속성을 명시하고 `LEASE_ACQUIRE`가 `AFTER_BEGIN` 이후에 발생하는지 검증했다.
3. **Hibernate 7.4.1.Final 콜드 워밍업 지연**: 첫 요청의 쿼리 자체가 ~160ms 소요되어 고정 `45ms` 상한 단언이 실패했다. `osivExtended == false` 확인과 함께 `req.endOffsetNanos() - lease.endOffsetNanos() >= 40ms` 구조적 불변식으로 교체해, 50ms 컨트롤러 지연 이전에 커넥션이 실제로 반납되었음을 증명했다.

### 원격 CI
- **GitHub Actions CI (HEAD `ecc4ad5`)**:
  - [CI Run 51745707749](https://github.com/guseoh/Scree/actions/runs/51745707749) — **모두 통과**
  - [Linux (`ubuntu-latest`)](https://github.com/guseoh/Scree/actions/runs/51745707749/job/159966759165): Node 22 UI `npm ci`·`typecheck`·`vitest`·`vite build` + 전체 Gradle 빌드 + Java 단위/통합 48건 + 실제 MySQL 8.4.9 `:testbed:integrationTest` **10건** (OSIV ON/OFF, Hibernate 7.4 dirty-check flush, N+1, `REQUIRES_NEW` 포함) 통과 (2m 8s)
  - [Windows (`windows-latest`)](https://github.com/guseoh/Scree/actions/runs/51745707749/job/159966759765): Node 22 UI `npm ci`·`typecheck`·`vitest`·`vite build` + 전체 Gradle 빌드 + Java 단위/통합 48건 통과 (2m 16s)
- **CI에서 발견해 수정한 추가 사항 2건**:
  1. `SqliteCaptureStoreTest.java:148`: 동시 리더 루프가 라이터의 첫 배치 커밋보다 앞서 실행되면 실패하는 타이밍 경합 단언 제거(`f73d02f`).
  2. `TestbedMysqlTest.startDynamicAppWithOsiv()`: `SpringApplicationBuilder.properties(...)`가 가장 낮은 우선순위(`defaultProperties`)로 적용되어 `application.properties`의 `open-in-view=false`, `maximum-pool-size=1`이 오버라이드되지 않던 문제(`LazyInitializationException` 및 단일 풀 `REQUIRES_NEW` 500ms 타임아웃)를 `--` CLI 인자 전달로 수정(`ecc4ad5`).
