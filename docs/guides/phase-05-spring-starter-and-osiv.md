# Phase 5 · Spring Boot Starter 자동 설정과 JPA/Hibernate/OSIV 관측

> Phase 5의 목표는 대상 Spring Boot 애플리케이션의 도메인 코드와 설정 클래스를 수정하지 않고 의존성 추가만으로(`scree-spring-boot-starter`) JDBC·`HikariDataSource`·`LazyConnectionDataSourceProxy`·`JpaTransactionManager`·OSIV·`REQUIRES_NEW` 경계까지 정확하게 관측하는 것이다.

---

## 1. 이 단계에서 해결하려는 문제 (왜 필요한가?)

Phase 4까지 Scree의 수집기(`capture`), 분석기(`analyzer`), 실시간 서버(`server`), 웹 대시보드(`ui`)가 모두 동작했지만, 대상 Spring Boot 앱에 붙이려면 여전히 **약 148줄짜리 수동 설정 클래스(`TestbedConfiguration.java`)**를 직접 작성해야 했다.

- `HikariDataSource`를 수동으로 만들고 `InstrumentedDataSource`로 감싸 `@Primary`로 등록해야 했고,
- `CaptureController`, `CaptureControlFilter`, `CaptureRequestFilter` 빈을 직접 선언해야 했으며,
- `JdbcTransactionManager`에 `CaptureTransactionListener`를 수동 연결해야 했다.

더 큰 문제는 실무 Spring Boot 앱의 대다수가 **`spring-boot-starter-data-jpa`(Hibernate) + `JpaTransactionManager` + 선택적 `LazyConnectionDataSourceProxy` + OSIV(`open-in-view`)** 조합을 사용한다는 점이다.

| 관측 사각지대 | 기존 수동 부착(`TestbedConfiguration`)의 한계 | Phase 5(`scree-spring-boot-starter`) 목표 |
| --- | --- | --- |
| 부착 비용 | 앱마다 148줄 수동 Bean 배선 필요 | 의존성 추가만으로 자동 부착 (설정 코드 0줄) |
| 트랜잭션 매니저 | `JdbcTransactionManager`만 `"JDBC"`로 수동 등록 | 모든 `ConfigurableTransactionManager` 자동 감지 (`"JPA"` / `"JDBC"`) |
| 지연 프록시 | `LazyConnectionDataSourceProxy` 위에 감싸면 빈 TX도 획득으로 오인 | `BeanPostProcessor`가 프록시 **아래**에 `InstrumentedDataSource` 삽입 |
| `REQUIRES_NEW` / `NOT_SUPPORTED` | 내부 트랜잭션 시작 시 외부 트랜잭션이 무조건 `ambiguous` 처리 | `TransactionSynchronization`의 `suspend()`/`resume()`으로 외부 `txId` 무손실 복원 |
| OSIV 연장 | 실제 Hibernate `EntityManager` 기반 검증 부재 | Hibernate 7.4.1.Final + Spring Boot 4.1.0 + MySQL 8.4.9에서 OSIV ON/OFF 실측 |

---

## 2. 꼭 알아야 할 핵심 개념 (원리부터 차근차근 설명)

### 2.1 `BeanPostProcessor`와 `ROLE_INFRASTRUCTURE`

Spring Boot Starter가 사용자 앱의 `DataSource`나 `TransactionManager`를 대체 선언하면, 사용자가 직접 커스터마이징한 풀 설정이나 멀티 데이터소스 구성을 깨뜨리기 쉽다. 대신 **`BeanPostProcessor(BPP)`**를 사용하면 이미 생성·초기화된 빈을 가로채 **원래 설정을 보존한 채 얇은 래퍼만 덧씌울 수 있다**.

단, BPP 자체가 의존하는 협력 빈(`ScreeSessionHolder`, `ScreePoolRegistry`)을 일반 빈으로 등록하면 Spring 컨테이너가 초기화 중 다음과 같은 경고를 출력한다.

```text
WARN PostProcessorRegistrationDelegate$BeanPostProcessorChecker --
Bean 'screeSessionHolder' is not eligible for getting processed by all BeanPostProcessors...
If this bean does not have to be post-processed, declare it with ROLE_INFRASTRUCTURE.
```

이 빈들은 프록싱·AOP 대상이 아닌 내부 인프라이므로 `ScreeAutoConfiguration`의 `static @Bean` 팩토리 메서드에 **`@Role(BeanDefinition.ROLE_INFRASTRUCTURE)`**를 붙여 초기화 순서 경고와 순환 참조 위험을 모두 제거한다.

### 2.2 왜 `LazyConnectionDataSourceProxy`의 **아래**에 들어가야 하는가?

읽기/쓰기 라우팅이나 불필요한 커넥션 점유 방지를 위해 실무에서는 `LazyConnectionDataSourceProxy`를 즐겨 사용한다. 이 프록시는 `DataSource.getConnection()` 시점에 실제 DB 커넥션을 빌리지 않고 JDK 동적 프록시만 돌려줬다가, **최초의 SQL 실행 메서드가 호출되는 순간** 하위 `targetDataSource.getConnection()`을 호출한다.

```mermaid
flowchart TB
  App["Service / @Transactional (JpaTransactionManager)"]
  Lazy["LazyConnectionDataSourceProxy<br/>(SQL 실행 시점까지 지연)"]
  Scree["Scree InstrumentedDataSource<br/>(실제 borrow ~ close 구간만 계측)"]
  Hikari["HikariDataSource<br/>(물리 커넥션 풀)"]
  MySQL["MySQL 8.4 / InnoDB"]

  App --> Lazy --> Scree --> Hikari --> MySQL
```

- 만약 `InstrumentedDataSource`가 `LazyConnectionDataSourceProxy` **위**에 놓이면, 빈 `@Transactional` 메서드 진입 시에도 가짜 `LEASE_ACQUIRE`가 기록되어 커넥션 점유 시간이 부풀려진다.
- 반대로 `LazyConnectionDataSourceProxy` **아래**에 위치하면, 빈 트랜잭션에서는 `LEASE_ACQUIRE`가 **0건**이고 실제 SQL이 실행될 때만 `TX_BOUNDARY(AFTER_BEGIN)` 이후에 `LEASE_ACQUIRE`가 1건 기록된다.

또한 바이트코드 확인으로 한 가지 중요한 함정을 확인했다. `LazyConnectionDataSourceProxy`는 `defaultAutoCommit` 또는 `defaultTransactionIsolation`이 `null`이면 **최초 `getConnection()` 호출 시 `checkDefaultConnectionProperties()`가 실제 커넥션을 1회 프로브로 빌려 닫는다**. 따라서 실무에서 완전한 지연을 원하면 기본 속성을 명시하거나 첫 워밍업 이후를 측정해야 한다.

### 2.3 Spring 트랜잭션 일시중단(`suspend` / `resume`)과 `REQUIRES_NEW`

Spring의 `TransactionExecutionListener`는 `beforeBegin` → `afterBegin` → `beforeCommit` → `afterCommit` / `beforeRollback` → `afterRollback` 6개 콜백만 제공한다. **중첩 `REQUIRES_NEW`나 `NOT_SUPPORTED`가 기존 트랜잭션을 잠시 멈추고(`suspend`) 나중에 되살리는(`resume`) 경계는 `TransactionExecutionListener` 인터페이스에 직접 노출되지 않는다.**

이 문제를 해결하기 위해 `afterBegin()` 직후 `TransactionSynchronizationManager.isSynchronizationActive()`가 참일 때 `TransactionSynchronization`을 함께 등록한다.

```mermaid
sequenceDiagram
  autonumber
  participant Outer as Outer TX (tx1)
  participant Inner as Inner REQUIRES_NEW (tx2)
  participant Sync as TransactionSynchronization
  participant Ctx as CaptureContext (ThreadLocal Stack)

  Outer->>Ctx: beforeBegin(tx1) → push(tx1)
  Outer->>Sync: afterBegin(tx1) → register(suspend/resume)
  Note over Outer,Ctx: tx1 SQL 실행 → transactionId = tx1
  Outer->>Sync: suspend()
  Sync->>Ctx: tx1.suspended = true (transactionId = null)
  Inner->>Ctx: beforeBegin(tx2) → push(tx2) (tx1이 suspended이므로 ambiguous=false!)
  Note over Inner,Ctx: tx2 SQL 실행 → transactionId = tx2
  Inner->>Ctx: afterCommit(tx2) → pop(tx2)
  Outer->>Sync: resume()
  Sync->>Ctx: tx1.suspended = false (transactionId = tx1 복원)
  Note over Outer,Ctx: 외부 UPDATE 실행 → transactionId = tx1
  Outer->>Ctx: afterCommit(tx1) → pop(tx1)
```

동기화가 비활성화된 특수 환경이라면 기존처럼 `previous.ambiguous = true`로 보수적으로 표시해 **잘못된 `transactionId` 귀속보다 정직한 미확정 보존**을 택한다.

### 2.4 Hibernate 7.4와 OSIV (`spring.jpa.open-in-view`)

Spring Boot 4.1.0은 **Hibernate ORM 7.4.1.Final**을 기본 포함한다. OSIV가 켜져 있으면(`spring.jpa.open-in-view=true`, Spring Boot 기본값) `OpenEntityManagerInViewInterceptor`가 HTTP 요청이 끝날 때까지 영속성 컨텍스트를 닫지 않고 유지한다.

- **OSIV ON**: `@Transactional` 메서드가 끝나 `AFTER_COMMIT`이 찍혔는데도 `LEASE_RELEASE`가 발생하지 않고, 컨트롤러/뷰 렌더링 구간의 지연(`NON_JDBC_RESIDUAL`)과 지연 로딩 `SELECT`(`transactionId == null`)가 **동일한 `leaseId`** 위에서 이어진다. `OsivDetector`가 이를 정확히 `osivExtended = true`로 식별한다.
- **OSIV OFF**: `@Transactional` 종료 직후 `LEASE_RELEASE`가 완료되고, 이후 컨트롤러의 50ms 대기 시간은 커넥션 풀 밖에서 흘러간다. 트랜잭션 밖에서 지연 로딩에 접근하면 `LazyInitializationException`(HTTP 500)이 발생하지만, Scree 캡처는 `COMPLETE`로 안전하게 완결된다.
- **Dirty-Check Flush**: 영속 엔티티 필드를 변경만 해도 커밋 시점에 Hibernate가 `UPDATE` SQL을 플러시하며, `JDBC_EXECUTE (sqlKind=UPDATE)` → `JDBC_COMMIT` → `AFTER_COMMIT` 순서가 그대로 기록된다.

---

## 3. 설계 선택과 트레이드오프 (대안 비교와 선택 이유)

| 설계 결정 | 대안 비교 | Scree 선택 및 이유 |
| --- | --- | --- |
| `DataSource` 부착 방식 | A) `@Primary` 래핑 빈 직접 선언<br/>B) `BeanPostProcessor` 자동 래핑 | **B) `BeanPostProcessor`**. 사용자 빈 정의·커스텀 풀 설정·`LazyConnectionDataSourceProxy` 구성을 깨뜨리지 않고 무설정 부착 가능 |
| `CaptureSession` 참조 전달 | A) Hot Path마다 `BeanFactory.getBean()`<br/>B) `ScreeSessionHolder` (`volatile Supplier`) | **B) `ScreeSessionHolder`**. JDBC 호출마다 컨테이너 조회 오버헤드 0, `IDLE` 상태에서 단일 volatile 읽기 후 즉시 위임, 순환 참조 방지 |
| `HikariCP` 의존성 처리 | A) `api 'com.zaxxer:HikariCP'` 강제 의존<br/>B) `compileOnly` + `ClassUtils.isPresent()` 중첩 클래스 격리 | **B) 선택적 격리(`HikariSupport`)**. 비-Hikari 앱에서도 `NoClassDefFoundError` 없이 동작하며 Hikari 사용 시에만 풀 메타·MXBean 지표를 노출 |
| `CaptureController` 메타 조회 | A) 생성자 시점에 `poolName`/`maxPoolSize` 고정 주입<br/>B) `Supplier<PoolInfo>` / `Supplier<MonitorConnectionFactory>` 지연 조회 | **B) 지연 조회**. `CaptureController`가 `DataSource`보다 먼저 생성되더라도 실제 `start()`/`status()` 시점에 최신 풀 메타·JDBC URL을 안전하게 읽음 |
| 트랜잭션 매니저 타입 감지 | A) `instanceof JpaTransactionManager` 직접 참조<br/>B) 클래스 계층 이름 비교(`detectManagerType`) | **B) 문자열 계층 비교**. `spring-orm`을 런타임 강제 의존성에서 제외해 순수 JDBC 앱에서도 가볍게 동작 |
| 제어 API 기본값 | A) Starter 추가 시 즉시 `/internal/scree` 활성화<br/>B) `scree.control.enabled=false` 기본 + 루프백 + `prod` 차단 | **B) 기본 비활성(Fail-Closed)**. 실수로 운영 환경에 스타터가 들어가도 외부 제어 표면이 열리지 않도록 보호 |

---

## 4. 실제 구현 구조와 실행 흐름

### 모듈 구성 (`:starter` → `scree-spring-boot-starter`)

| 파일 | 역할 |
| --- | --- |
| [`ScreeAutoConfiguration.java`](../../starter/src/main/java/io/github/guseoh/scree/starter/ScreeAutoConfiguration.java) | `@AutoConfiguration`, 인프라 BPP 등록, 선택적 `CaptureController`·정적 `CaptureSession`·서블릿 필터 등록 |
| [`ScreeProperties.java`](../../starter/src/main/java/io/github/guseoh/scree/starter/ScreeProperties.java) | `scree.enabled`, `scree.captures.dir`, `scree.control.*`, `scree.lock-polling.*`, `scree.capture.*` 바인딩 |
| [`ScreeSessionHolder.java`](../../starter/src/main/java/io/github/guseoh/scree/starter/ScreeSessionHolder.java) | `CaptureController::current`(우선) 또는 정적 `CaptureSession`을 volatile 위임으로 연결 |
| [`ScreePoolRegistry.java`](../../starter/src/main/java/io/github/guseoh/scree/starter/ScreePoolRegistry.java) | `DelegatingDataSource` 체인을 따라 `HikariDataSource` 메타·MXBean 지표·JDBC 자격 증명을 등록 |
| [`ScreeDataSourceBeanPostProcessor.java`](../../starter/src/main/java/io/github/guseoh/scree/starter/ScreeDataSourceBeanPostProcessor.java) | 멱등 가드 및 `LazyConnectionDataSourceProxy` 하위 래핑 |
| [`ScreeTransactionManagerBeanPostProcessor.java`](../../starter/src/main/java/io/github/guseoh/scree/starter/ScreeTransactionManagerBeanPostProcessor.java) | 모든 `ConfigurableTransactionManager`에 `CaptureTransactionListener` 중복 없이 추가 |
| [`AutoConfiguration.imports`](../../starter/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports) | Spring Boot 4.1 자동 설정 진입점 |

### Before vs After: 대상 Spring Boot 앱 설정 비교

**Before (Phase 4까지 `TestbedConfiguration.java`, 148줄)**:
```java
@Configuration(proxyBeanMethods = false)
class TestbedConfiguration {
    @Bean HikariDataSource hikariPool(Environment env) { /* 수동 생성 */ }
    @Bean CaptureController captureController(...) { /* 수동 MXBean·모니터 팩토리 연결 */ }
    @Bean CaptureControlFilter captureControlFilter(...) { /* 수동 prod 가드 */ }
    @Bean @Primary DataSource dataSource(...) { return new InstrumentedDataSource(...); }
    @Bean CaptureRequestFilter captureRequestFilter(...) { /* 수동 경로 제외 */ }
    @Bean JdbcTransactionManager transactionManager(...) { /* 수동 리스너 연결 */ }
}
```

**After (Phase 5, `TestbedConfiguration.java` 삭제 — `application.properties` 6줄)**:
```properties
spring.application.name=scree-testbed
spring.datasource.hikari.pool-name=scree-testbed
spring.datasource.hikari.maximum-pool-size=1
spring.datasource.hikari.connection-timeout=500
spring.jpa.hibernate.ddl-auto=none
spring.jpa.open-in-view=false
```

### 핵심 구현 스니펫

`ScreeDataSourceBeanPostProcessor`는 `LazyConnectionDataSourceProxy`를 만나면 바깥이 아니라 **안쪽 `targetDataSource`**를 감싼다.

```java
private DataSource wrapIfNeeded(DataSource dataSource, String beanName) {
    if (alreadyInstrumented(dataSource)) {
        return dataSource;
    }
    if (dataSource instanceof LazyConnectionDataSourceProxy lazy) {
        DataSource target = lazy.getTargetDataSource();
        if (target != null && !alreadyInstrumented(target)) {
            poolRegistry.inspectAndRegister(target);
            lazy.setTargetDataSource(wrapIfNeeded(target, beanName));
        }
        return lazy;
    }
    String poolName = resolvePoolName(dataSource, beanName);
    return new InstrumentedDataSource(dataSource, poolName, sessionHolder);
}
```

`CaptureTransactionListener`는 `afterBegin` 시점에 `TransactionSynchronization`을 등록해 `REQUIRES_NEW` / `NOT_SUPPORTED`의 일시중단과 복원을 정확히 추적한다.

```java
private static void registerSuspensionSynchronization(CaptureSession session, TransactionExecution transaction) {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
        return;
    }
    try {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void suspend() { session.context.suspendTransaction(transaction); }
            @Override public void resume()  { session.context.resumeTransaction(transaction); }
        });
    } catch (IllegalStateException ignored) {
        // Never disrupt user transaction execution if synchronization state changes unexpectedly.
    }
}
```

---

## 5. 검증 결과 및 시행착오·개선 기록

### 로컬 검증 결과 (`.\gradlew.bat --no-daemon build :testbed:compileIntegrationTestJava`)

| 모듈 | 테스트 수 | 실패 | 핵심 검증 내용 |
| --- | ---: | ---: | --- |
| `:core` | 7 | 0 | SQL 정규화·마스킹·SHA-256·이벤트 모델 |
| `:capture` | 16 | 0 | Lock-Free 동시성, 컨트롤러, 제어 필터, `CaptureTransactionListenerTest`(4건: 단일/`REQUIRES_NEW`/`NOT_SUPPORTED`/모호 fallback) |
| `:analyzer` | 10 | 0 | 배타적 시간 분해, `OsivDetector`, 락 상관관계, N+1, Compare |
| `:server` | 7 | 0 | SQLite WAL 분할 저장소, REST 15종, WebSocket 라이브 스트리밍·백프레셔 |
| `:starter` | 8 | 0 | 자동 설정 5건 + Spring Boot 4.1.0 / Hibernate 7.4.1.Final / H2 2.4.240 OSIV·Flush·`REQUIRES_NEW` 3건 |
| **합계** | **48** | **0** | **`BUILD SUCCESSFUL in 1m 9s`** (상세: [`results/phase-05.md`](../../results/phase-05.md)) |

### 겪은 문제 3가지와 해결

1. **중첩 `@Configuration`의 `@ConditionalOnBean` 평가 순서 함정**
   - **증상**: `scree.control.enabled=true`임에도 `screeCaptureControlFilterRegistration` 빈이 등록되지 않아 `/internal/scree/captures/start`가 `404`를 반환했다.
   - **원인**: `ScreeAutoConfiguration` 내부의 정적 중첩 클래스 `ServletFilterConfiguration`에 붙은 `@ConditionalOnBean(CaptureController.class)`가 외부 클래스의 `screeCaptureController` 빈 메서드보다 먼저 평가되었다.
   - **해결**: 중복 `@ConditionalOnBean(CaptureController.class)`를 제거하고 `@ConditionalOnProperty(prefix = "scree.control", name = "enabled", havingValue = "true")`로 통일했으며, 인프라 빈에 `@Role(BeanDefinition.ROLE_INFRASTRUCTURE)`를 붙여 `BeanPostProcessorChecker` 경고까지 함께 제거했다.

2. **`LazyConnectionDataSourceProxy`의 첫 호출 메타 프로브**
   - **증상**: 빈 트랜잭션 1회 + SQL 트랜잭션 1회 실행 시 `LEASE_ACQUIRE`가 기대값 `1`이 아니라 `2`가 되었다.
   - **원인**: `spring-jdbc` 바이트코드(`javap -c`) 확인 결과, `LazyConnectionDataSourceProxy.getConnection()`은 `defaultAutoCommit` 또는 `defaultTransactionIsolation`이 `null`이면 `checkDefaultConnectionProperties()`를 호출해 **실제 커넥션을 1회 빌려 기본 속성을 읽어 온 뒤 닫는다**.
   - **해결**: 테스트 설정에서 `setDefaultAutoCommit(true)` / `setDefaultTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED)`를 명시하고, 단일 `LEASE_ACQUIRE`가 `TX_BOUNDARY(AFTER_BEGIN)` 이후에 발생하는지 검증했다.

3. **콜드 워밍업 쿼리 지연과 고정 시간 단언의 취약성**
   - **증상**: OSIV OFF 테스트에서 `assertFalse(lease1.osivExtended())`는 통과했으나, 첫 쿼리 자체의 콜드 워밍업 시간(159.9ms)이 고정 `45ms` 상한을 초과해 실패했다.
   - **해결**: 고정 `leaseDuration < 45ms` 대신 **구조적 불변식(`req.endOffsetNanos() - lease.endOffsetNanos() >= 40ms`)**으로 교체해, 쿼리 자체 소요 시간과 무관하게 50ms 컨트롤러 지연 **이전에** 커넥션이 반납되었음을 증명했다.

4. **`SpringApplicationBuilder.properties()` 우선순위 함정 (MySQL CI 실측)**
   - **증상**: `ubuntu-latest` MySQL 8.4.9 통합 테스트에서 `osiv-lazy`는 `LazyInitializationException`(500), `requires-new`는 `maximum-pool-size=1` 데드락 타임아웃(500ms)으로 실패했다.
   - **원인**: `SpringApplicationBuilder.properties(...)`는 `defaultProperties`(최하위 우선순위)에 등록되기 때문에 `src/main/resources/application.properties`의 `spring.jpa.open-in-view=false`, `spring.datasource.hikari.maximum-pool-size=1`을 덮어쓰지 못했다.
   - **해결**: 테스트 헬퍼가 `--spring.jpa.open-in-view=...`, `--spring.datasource.hikari.maximum-pool-size=...`를 CLI 인자(`CommandLinePropertySource`, 최상위 우선순위)로 전달하도록 수정해 MySQL 8.4.9 통합 테스트 10건 전체가 통과했다.

5. **기존 `SqliteCaptureStoreTest` 동시 읽기 타이밍 경합 제거**
   - **증상**: Linux CI에서 `reader` 스레드가 `writer`의 첫 배치 커밋보다 먼저 5회 루프를 돌면 `findCheckpoint("live").isPresent()`가 거짓으로 떨어졌다.
   - **해결**: 루프 내 경합 단언을 제거하고 `writerFuture.get()` 이후 최종 체크포인트 값을 결정론적으로 검증하도록 정리했다.

---

## 6. 기술 블로그 추천 주제 & 글 구성 초안

### 주제 1: "Spring Boot 4.1 Starter로 코드 한 줄 안 고치고 커넥션 풀 프로파일러 붙이기"
1. 왜 `@Primary DataSource` 교체 대신 `BeanPostProcessor`인가
2. `BeanPostProcessorChecker` 경고와 `@Role(ROLE_INFRASTRUCTURE)`의 정체
3. 중첩 `@Configuration`에서 `@ConditionalOnBean`이 `404`를 만든 이유
4. `compileOnly` + 정적 중첩 클래스(`HikariSupport`)로 선택적 의존성 격리하기

### 주제 2: "`LazyConnectionDataSourceProxy`를 쓰고도 빈 트랜잭션이 커넥션을 빌린 이유 (바이트코드 해부)"
1. `LazyConnectionDataSourceProxy`의 지연 획득 원리와 프록시 순서(`Lazy → Scree → Hikari`)
2. `javap -c`로 확인한 `checkDefaultConnectionProperties()` 첫 호출 프로브
3. `defaultAutoCommit`/`defaultTransactionIsolation` 설정 전후 `LEASE_ACQUIRE` 이벤트 비교
4. 계측 도구가 프록시 위치 하나 때문에 통계를 왜곡하는 방식

### 주제 3: "OSIV ON/OFF와 `REQUIRES_NEW`를 DB 커넥션 타임라인으로 눈으로 확인하기"
1. `TransactionExecutionListener`만으로는 `REQUIRES_NEW` 일시중단을 알 수 없는 이유
2. `TransactionSynchronization.suspend()`/`resume()`으로 외부 `txId` 무손실 복원하기
3. Hibernate 7.4 환경에서 OSIV ON(단일 Lease 연장 + `txId=null` 지연 로딩) vs OFF(커밋 직후 반납) 타임라인 비교
4. 고정 시간 단언 대신 구조적 불변식(`req.end - lease.end >= delay`)으로 통합 테스트 안정화하기
