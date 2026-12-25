# PawCycle Commerce 실전 부착 플레이북 (`scree-spring-boot-starter`)

이 문서는 `pawcycle-commerce/backend`의 **도메인 코드를 한 줄도 수정하지 않고** 로컬/격리 부하 테스트 환경에서 Scree를 부착해 Catalog([#314](https://github.com/guseoh/pawcycle-commerce/issues/314)) 및 Checkout([#333](https://github.com/guseoh/pawcycle-commerce/issues/333), [PR #104](https://github.com/guseoh/pawcycle-commerce/pull/104)) 커넥션 풀 병목을 진단하는 절차를 정리한다.

## 1. 대상 스택 호환성 확인 (`pawcycle-commerce/backend/build.gradle`)

| 항목 | PawCycle Backend | Scree Starter (`0.1.0-SNAPSHOT`) | 호환성 |
| --- | --- | --- | --- |
| Java Toolchain | Java 25 | Java 25 | 완전 일치 |
| Spring Boot | `4.1.0` | `4.1.0` BOM | 완전 일치 |
| 데이터 접근 | `spring-boot-starter-data-jpa`, QueryDSL 7.7, Flyway, MySQL Connector/J | `ScreeDataSourceBeanPostProcessor` + `ScreeTransactionManagerBeanPostProcessor` (`"JPA"`) | 자동 부착 |
| 보안 필터 | `spring-boot-starter-security` | `CaptureControlFilter` (`HIGHEST_PRECEDENCE + 10`) — Spring Security `FilterChainProxy` 이전 실행, 루프백 전용 + `prod` 차단 | Security 설정 변경 불필요 |

## 2. 로컬 Maven 저장소 배포 (Scree 저장소)

```powershell
Set-Location C:\Users\guseo\IdeaProjects\Scree
.\gradlew.bat --no-daemon publishToMavenLocal
```

`~/.m2/repository/io/github/guseoh/scree/`에 다음 3개 아티팩트가 배포된다.
- `scree-core:0.1.0-SNAPSHOT`
- `scree-capture:0.1.0-SNAPSHOT`
- `scree-spring-boot-starter:0.1.0-SNAPSHOT`

## 3. PawCycle 의존성 및 로컬 프로파일 추가 (임시 실험용)

`pawcycle-commerce/backend/build.gradle`:
```groovy
repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    implementation 'io.github.guseoh.scree:scree-spring-boot-starter:0.1.0-SNAPSHOT'
}
```

로컬 격리 프로파일 `application-scree.properties` (운영 프로파일 `prod`/`production`에서는 `scree.control.allow-in-prod=false` 기본 가드에 의해 자동 차단된다):
```properties
scree.control.enabled=true
scree.captures.dir=${user.home}/.scree/captures
scree.lock-polling.enabled=true
# 권장: performance_schema SELECT 전용 읽기 계정 별도 지정
# scree.lock-polling.username=scree_monitor
# scree.lock-polling.password=***
```

## 4. 실시간 부하 캡처 및 Before-After 비교 절차

1. **PawCycle 기동**: `--spring.profiles.active=local,scree`로 로컬 기동 (`http://127.0.0.1:8080`).
2. **Scree 서버 기동**:
   ```powershell
   Set-Location C:\Users\guseo\IdeaProjects\Scree
   .\gradlew.bat --no-daemon :server:runServer
   ```
   브라우저에서 `http://127.0.0.1:19420` 접속 → `Target Connected · pawcycle-backend` 확인.
3. **Before 캡처 (튜닝 전)**:
   - k6 부하(Catalog 목록 또는 Checkout 주문 생성) 실행 중 UI에서 **Start Capture** (`label=checkout-before`, `duration=30s`, `SQL Mode=NORMALIZED`, `Lock Poll=50ms`).
   - Live Mode에서 실시간 `Active / Max Pool`, `Recent Acquire P95`, `Lock Waits Δ`, 자동 스크롤 타임라인 및 알림(`N_PLUS_ONE_DETECTED`, `LOCK_SPIKE`) 관찰.
4. **진단 포인트 확인**:
   - **Overview**: `NON_JDBC_RESIDUAL` 비중이 크면 트랜잭션 내부 외부 I/O 또는 OSIV 연장 의심.
   - **Pool Slot Timeline**: 노란 Acquire Wait 꼬리가 길면 풀 고갈, 보라 점선 이후 구간이 길면 OSIV 연장, 빨간 삼각형(`▲`)이면 InnoDB 락 대기.
   - **Lock Graph**: Blocker ↔ Waiter 노드 및 `POLL_GAP` 확인.
   - **SQL Hotspots**: N+1 탭에서 반복 쿼리 템플릿 및 영향 라우트 확인.
5. **After 캡처 & Compare**:
   - 튜닝(Fetch Join 적용, 외부 I/O 트랜잭션 밖 이동, OSIV OFF, 락 범위 축소 등) 후 동일 k6 부하로 `checkout-after` 캡처.
   - **Compare** 화면에서 `checkout-before` vs `checkout-after`의 P95 Acquire Wait Δ, P95 Lease Duration Δ, 원인 비중 Δ, SQL Diff(`REMOVED_IN_TARGET` / `IMPROVED`) 정량 확인.
