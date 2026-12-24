# Phase 0 해설 · Scree 아키텍처와 설계의 모든 것

이 문서는 Scree의 전체 아키텍처, 핵심 개념, 설계 선택과 트레이드오프, 그리고 초기 구상에서 실시간 웹 프로파일러로 진화하기까지의 의사결정 과정을 풀어쓴 **설명 글**입니다. 요약이나 체크리스트가 아니라, 나중에 혼자 이 문서만 다시 읽어도 *"왜 Scree는 이런 모양이어야만 했는가?"*를 온전히 이해하고 기술 블로그로 바로 옮길 수 있도록 작성했습니다.

---

## 1. 이 단계에서 해결하려는 문제

### 증상은 하나인데 원인은 다섯 가지인 상황

Spring Boot와 MySQL을 사용하는 웹 애플리케이션에 부하 테스트를 걸어보면 가장 먼저 무너지는 지점 중 하나가 커넥션 풀(HikariCP)입니다. 대기 큐가 쌓이기 시작하면 HikariCP 지표에는 *"active=10/10, pending=48, connection acquisition timeout"* 같은 숫자가 찍힙니다. 그런데 이 숫자만으로는 **그다음에 무엇을 고쳐야 할지 알 수 없습니다.**

커넥션 풀이 가득 찼다는 사실은 **"빌려간 커넥션들이 제때 돌아오지 않는다"**는 **증상**일 뿐이기 때문입니다. 실제로 커넥션이 돌아오지 않는 **원인**은 서로 전혀 다른 다섯 가지로 갈립니다.

1. **느린 SQL 한 방**: 단건 쿼리 자체가 인덱스를 타지 못해 수백 밀리초씩 걸립니다. 해결책은 쿼리/인덱스 튜닝입니다.
2. **N+1 반복 호출**: 개별 쿼리는 1~2ms로 아주 빠르지만, 한 요청이 커넥션 하나를 쥔 채 같은 패턴의 쿼리를 수십 번 반복합니다. 해결책은 Fetch Join이나 배치 조회입니다.
3. **MySQL InnoDB 락 경합**: 쿼리 자체의 연산량은 거의 없지만, 다른 트랜잭션이 같은 행(Hot Row)의 락을 쥐고 있어서 내 세션이 멈춰 기다립니다. 해결책은 트랜잭션 범위 축소나 락 순서/전략 변경입니다.
4. **비-JDBC 작업으로 인한 점유(외부 I/O · CPU 연산 · OSIV)**: DB는 이미 할 일을 끝냈는데 애플리케이션이 커넥션을 놓지 않고 외부 결제 API 응답을 기다리거나, 무거운 직렬화를 수행하거나, OSIV(Open Session In View)가 켜진 채 뷰 렌더링 끝까지 커넥션을 물고 있습니다. 해결책은 트랜잭션 경계 분리와 OSIV 조정입니다.
5. **커밋·롤백 지연**: SQL 실행은 빠르지만 트랜잭션 마지막 커밋 단계에서 디스크 플러시나 지연 제약 검사 등으로 시간이 지연됩니다.

겉보기에는 이 다섯 가지가 전부 "커넥션 풀 포화"라는 똑같은 얼굴로 나타납니다. 그래서 흔히 가장 먼저 하는 실수가 **"일단 풀 크기부터 늘려보자"**입니다. 하지만 원인이 핫 로우 락 경합이거나 외부 API 대기라면 풀 크기를 늘려도 경합만 커지거나 장애 반경만 넓어질 뿐입니다.

### Scree가 목표하는 자리

기존에 이 원인을 가리려면 HikariCP 메트릭, 애플리케이션 로그, MySQL `performance_schema.data_lock_waits` 조회 결과를 각기 다른 화면에서 띄워놓고 타임스탬프를 눈으로 맞춰야 했습니다. 실제로 PawCycle Commerce 부하 테스트([#314](https://github.com/guseoh/pawcycle-commerce/issues/314), [#333](https://github.com/guseoh/pawcycle-commerce/issues/333), [PR #104](https://github.com/guseoh/pawcycle-commerce/pull/104))를 조사하면서도 바로 이 간극 때문에 *"커넥션 점유 시간을 세부적으로 어디에 썼는지"*를 따로 계측해야 했습니다.

Scree는 바로 이 빈자리를 채우기 위해 태어난 **로컬 독립 실행형 실시간 웹 프로파일러**입니다. 거창한 상시 APM 서버나 분산 시계열 DB를 구축하는 대신, 부하 테스트 중인 Spring 앱에 가볍게 붙여 **라이브로 풀 포화와 락을 눈으로 확인**하고, 캡처가 끝난 뒤에는 **요청 · 트랜잭션 · 커넥션 대여 · 정규화 SQL · MySQL 락 관계**를 하나의 시간축 위에서 해부하고 튜닝 전후(Before-After)를 정량적으로 비교할 수 있게 만드는 것이 목표입니다.

---

## 2. 꼭 알아야 할 핵심 개념

본격적인 설계 선택을 이해하려면, 먼저 프로파일러가 다루는 여섯 가지 핵심 개념의 원리를 정확히 짚고 넘어가야 합니다.

### 2.1 논리 커넥션(Lease)과 물리 세션(`CONNECTION_ID()`)

많은 개발자가 커넥션을 떠올릴 때 "DB와 연결된 소켓 하나"라고 단순하게 생각합니다. 하지만 커넥션 풀(HikariCP) 환경에서는 반드시 **두 개의 층**을 구분해야 합니다.

- **물리 세션(Physical Session)**: MySQL 서버가 실제로 유지하는 TCP 연결과 세션 상태입니다. MySQL 내부에서는 `CONNECTION_ID()`(Performance Schema에서는 `threads.PROCESSLIST_ID`)로 식별됩니다. 풀이 크기 10으로 설정돼 있고 안정 상태라면 물리 세션 10개가 계속 살아 있습니다.
- **논리 대여(Connection Lease)**: 애플리케이션이 `dataSource.getConnection()`을 호출해 커넥션을 빌려온 순간부터 `connection.close()`로 풀에 돌려줄 때까지의 **한 번의 점유 수명**입니다. HikariCP에서 `close()`는 물리 소켓을 닫지 않고, 단지 해당 물리 세션을 풀로 반납합니다.

따라서 **물리 세션 1개는 시간축을 따라 수백, 수천 개의 서로 다른 Lease에 재사용**됩니다. 이 구분이 결정적으로 중요한 이유는 **MySQL 락 테이블이 Lease가 아니라 물리 세션 ID만 알기 때문**입니다. MySQL은 Spring의 요청 ID나 `leaseId`를 전혀 모릅니다. 그래서 Scree는 각 Lease가 빌려간 시점의 `mysqlConnectionId`와 시간 구간 `[lease.start, lease.end]`를 기록해 두었다가, 나중에 MySQL에서 관측된 락 대기 관계를 시간축 위에서 역으로 해당 Lease에 매핑합니다.

### 2.2 관측자 효과(Observer Effect)

물리학에서 전자 하나를 관찰하려고 빛을 쏘면 그 빛의 에너지 때문에 전자의 운동량이 바뀌어 버립니다. 소프트웨어 프로파일링도 똑같습니다. **커넥션 풀 병목을 찾으려고 켠 프로파일러가 스스로 락을 잡거나, 메모리를 과도하게 할당해 GC를 유발하거나, DB에 추가 쿼리를 날리거나, 브라우저 통신까지 떠안으면 측정하려는 병목 자체가 왜곡됩니다.** 이를 **관측자 효과(Observer Effect)**라고 합니다.

프로파일러에서 관측자 효과가 침투하는 대표적인 경로는 네 가지입니다.

1. **추가 DB 왕복**: 커넥션을 빌릴 때마다 `SELECT CONNECTION_ID()`를 실행하면 매 요청마다 DB 네트워크 왕복이 한 번씩 늘어납니다.
2. **전역 동기화 락**: 수십~수백 개의 HTTP 스레드가 이벤트를 기록하려고 하나의 `synchronized` 블록 앞에 줄을 서면, 커넥션 풀 대기보다 프로파일러 락 대기가 더 커집니다.
3. **동기 파일·네트워크 I/O**: JDBC 호출 스레드가 직접 디스크에 쓰거나 `scree-server`에 HTTP 전송을 기다리면, 프로파일러 디스크/네트워크 지연이 곧바로 커넥션 점유 시간으로 부풀려집니다.
4. **같은 JVM/DB 자원 공유**: 분석기·웹 UI·프로파일러용 DB 쓰기 부하를 측정 대상 JVM이나 대상 MySQL 안에 섞으면, 원래 서비스가 쓰던 CPU·힙·디스크 I/O가 프로파일러에 빼앗깁니다.

Scree의 모든 아키텍처 결정은 사실상 **"어떻게 하면 이 네 가지 관측자 효과를 구조적으로 차단할 것인가?"**에 대한 답이라고 보셔도 됩니다.

### 2.3 단조 시계(`System.nanoTime()`)와 Wall Clock

시간을 잴 때 흔히 `System.currentTimeMillis()`나 `Instant.now()`를 쓰기 쉽지만, 경과 시간(duration) 측정에는 부적합합니다. 운영체제의 시계(Wall Clock)는 NTP 동기화나 서머타임 조정 때문에 **갑자기 앞으로 뛰거나 심지어 뒤로 감길 수 있기 때문**입니다.

반면 `System.nanoTime()`은 JVM 프로세스 내부에서 오직 "흐른 시간의 차이"를 측정하기 위한 **단조 시계(Monotonic Clock)**입니다. 뒤로 가지 않고 해상도도 높습니다. 다만 `nanoTime()`의 절대값 자체는 "현재가 몇 시 몇 분인지"를 뜻하지 않으며, 서로 다른 JVM이나 MySQL 서버 프로세스끼리 직접 뺄셈할 수도 없습니다.

그래서 Scree는 다음 원칙을 지킵니다.
- 같은 JVM 안에서 일어난 모든 구간의 시작·종료·지속 시간은 캡처 시작 시점의 `originNanos`를 뺀 상대 나노초 오프셋(`startOffsetNanos`, `endOffsetNanos`)으로 기록합니다.
- Wall Clock(`utcAnchor`)은 캡처 시작 시점에 한 번만 남겨, 사람이 보는 시각 표기나 외부 관측과의 보조 연결고리로만 사용합니다.
- 비동기 큐를 통해 여러 스레드가 이벤트를 기록하므로 **JSONL 파일의 줄 순서가 곧 실제 시간 순서라는 보장이 없습니다.** 분석기는 절대 줄 순서에 의존하지 않고 오프셋과 식별자(`leaseId`, `requestId`, `transactionId`)로 인과를 복원합니다.

### 2.4 배타적 시간 분해와 증거의 정직성

Lease 하나가 500ms 동안 점유됐을 때, 개발자가 가장 보고 싶은 그림은 *"그 500ms를 100%로 놓고 봤을 때 어디에 몇 ms씩 쓰였는가?"*입니다. 만약 `JDBC_EXECUTE`와 `JDBC_COMMIT`의 합이 500ms를 넘거나(중복 합산) 빈 시간이 설명되지 않으면 그 프로파일러는 신뢰를 잃습니다.

**배타적 시간 분해(Exclusive Temporal Attribution)**는 완전한 Lease 구간 `[L_start, L_end)`를 겹치지 않는 조각(Slice)들로 잘라, 모든 조각의 합이 정확히 Lease 전체 길이와 같아지도록 만드는 기법입니다.

$$\sum_{k} \text{duration}(S_k) = L_{\text{end}} - L_{\text{start}}$$

여기서 Scree가 지키는 철학이 **증거의 정직성(Epistemic Honesty)**입니다.
- **드롭이 없는 완전한 캡처(`COMPLETE`)**에서는 JDBC 호출과 다음 JDBC 호출 사이의 빈 시간을 `NON_JDBC_RESIDUAL`(커넥션을 쥔 채 DB 외의 일을 한 시간)로 해석할 수 있습니다.
- 하지만 큐가 넘쳐 이벤트가 하나라도 버려진 **불완전 캡처(`INCOMPLETE`)**에서는, 그 빈 시간이 정말 비-JDBC 작업이었는지 아니면 버려진 SQL 실행이었는지 증명할 수 없습니다. 그래서 억지로 추측하지 않고 `UNKNOWN`으로 남깁니다.
- **MySQL 락 관측 시간도 SQL 시간에서 빼지 않습니다.** 락 관측은 50ms 간격 폴링으로 포착한 독립 근거일 뿐, 정확한 시작~종료 락 대기 시간이 아닙니다. 부정확한 폴링 값으로 정밀한 JDBC 호출 시간을 차감해 숫자를 왜곡하지 않는 것이 원칙입니다.

### 2.5 SQLite WAL(Write-Ahead Logging)의 동시성 원리

로컬 단일 파일 DB인 SQLite에 대해 흔히 가진 오해가 *"쓰는 동안 읽기가 전부 막혀서 웹 대시보드에 못 쓴다"*는 것입니다. 이는 과거 기본 저널 모드인 `DELETE` (rollback journal) 방식의 이야기입니다.

`WAL(Write-Ahead Logging)` 모드를 켜면 동작 방식이 완전히 달라집니다.
- 변경 내용을 원본 DB 파일(`scree.db`)에 바로 덮어쓰지 않고, 옆에 있는 `scree.db-wal` 파일의 끝에 **순차적으로 append**합니다.
- 읽는 쪽(웹 UI 조회 커넥션)은 자신이 쿼리를 시작한 시점의 일관된 스냅샷을 기준으로 원본 파일과 WAL을 함께 읽습니다.
- 예를 들어 `t = 10.0s`에 브라우저가 `GET /api/captures/id/timeline`을 호출하면, 같은 순간 `JsonlTailIngester`가 `t = 10.1s` 배치 500건을 WAL 끝에 추가하고 있더라도 브라우저의 쿼리는 `t = 10.0s` 시점의 일관된 데이터만 깔끔하게 읽어 옵니다. 두 작업 사이에 잠금 대기가 발생하지 않습니다.
- `scree.db-wal` 파일이 일정 크기(기본 1,000페이지) 이상 커지면 SQLite가 읽기 없는 틈에 변경분을 본체 `scree.db`로 옮기는 **체크포인트(Checkpoint)**를 수행합니다.

다만 SQLite에서도 **동시 쓰기(Writer vs Writer)는 한 번에 하나만** 가능합니다. 그래서 Scree는 `scree-server` 안에 **쓰기 전용 커넥션 1개(단일 Writer 스레드)**만 두고, 웹 API 조회는 별도의 읽기 전용 커넥션 풀(2~4개)로 분리해 `SQLITE_BUSY` 경합을 구조적으로 없앱니다.

### 2.6 2단계 배칭 스트리밍과 백프레셔

부하 테스트가 절정에 달하면 초당 수천에서 수만 건의 JDBC 이벤트가 쏟아집니다. 이걸 매 건마다 디스크에 `fsync`하거나, 매 건마다 WebSocket으로 브라우저에 쏘아 보내면 두 곳 다 순식간에 무너집니다. 특히 브라우저의 React 상태 트리는 초당 10,000번의 리렌더링을 견디지 못합니다.

**2단계 배칭(Two-Stage Batching)**은 이 속도의 불균형을 흡수하는 충격 흡수장치입니다.
1. **1단계 (`Target JVM` → `events.jsonl`)**: 백그라운드 Writer가 100~200ms 또는 256건 단위로 모아서 파일에 `flush()`합니다. 초당 10,000건이 와도 디스크 쓰기 호출은 초당 5~40번으로 줄어듭니다.
2. **2단계 (`scree-server` → SQLite WAL & WebSocket)**: 서버는 파일에서 새로 추가된 줄을 읽어 **200ms/500건 단위 단일 트랜잭션**으로 SQLite에 적재합니다(트랜잭션 1번당 수백 건을 넣으면 SQLite 쓰기 속도가 수십~수백 배 빨라집니다). 동시에 브라우저에는 **250~500ms 단위로 집계한 `LIVE_TICK`**만 WebSocket으로 보냅니다. 초당 2~4회 갱신은 사람 눈에는 충분히 부드러운 "실시간"이면서도 브라우저가 절대 버벅이지 않는 속도입니다.

여기에 더해 **백프레셔(Backpressure)** 전략으로 "느린 소비자가 빠른 생산자를 멈추게 하지 않는다"를 강제합니다. Target 큐가 가득 차면 HTTP 스레드를 블로킹하는 대신 이벤트를 드롭하고 `dropped`를 세어 `INCOMPLETE`로 경고합니다. WebSocket 클라이언트가 느려지면 중간 `LIVE_TICK`을 병합/드롭하고, `seq` 번호가 빈 것을 알아챈 클라이언트가 `SNAPSHOT`을 다시 받아 복구합니다.

### 2.7 한 요청을 예제로 따라가 보기 (Checkout 500ms)

위 개념들이 실제로 어떻게 맞물리는지 이해하려면 500ms가 걸린 `POST /api/orders/checkout` 요청 하나를 머릿속으로 추적해 보는 것이 가장 빠릅니다.

```text
t = 0ms     HTTP 요청 진입 (requestId=88)
t = 2ms     @Transactional 진입 (transactionId=91, BEFORE_BEGIN)
t = 3ms     getConnection() 호출 → 풀 대기 45ms
t = 48ms    획득 성공! leaseId=101, mysqlConnectionId=42 (무왕복 getId())
t = 49ms    SELECT ... FOR UPDATE (SQL 실행: 180ms — 단, 그 사이 150ms에 락 폴링이 session #38 블로킹 관측!)
t = 229ms   외부 결제 API 호출 (DB는 놀고 있지만 커넥션 #42는 여전히 점유 중: 200ms)
t = 429ms   UPDATE orders ... (SQL 실행: 20ms)
t = 449ms   commit() 호출 (JDBC_COMMIT: 45ms)
t = 494ms   close() 호출 (JDBC_OTHER: 6ms) → leaseId=101 종료, 물리 세션 #42는 풀로 복귀
t = 500ms   HTTP 응답 완료
```

이 한 건의 데이터를 Scree가 분석하면 다음 사실이 중복 없이 드러납니다.
- **획득 대기**: 45ms (`ACQUIRE_WAIT`, Lease 점유 시간 밖의 별도 수치)
- **총 점유 시간(Lease #101)**: `500 - 48 = 452ms`
  - `JDBC_EXECUTE`: `180 + 20 = 200ms` (44.2%)
  - `NON_JDBC_RESIDUAL`: `200ms` (44.2%, 외부 결제 API 대기 구간 — 캡처가 `COMPLETE`이므로 귀속)
  - `JDBC_COMMIT_ROLLBACK`: `45ms` (10.0%)
  - `JDBC_OTHER`: `6ms` (1.3%, `close()` 등) + 나머지 준비 호출 합산 시 정확히 452ms
- **독립 락 근거**: `t = 150ms` 폴링에서 `waiter: session #42 (Lease #101) → blocker: session #38` 관측. 단, 180ms SQL 실행 시간에서 락 추정 시간을 억지로 빼지는 않습니다.

이처럼 **"얼마나 기다렸는가(45ms)", "빌려간 뒤 무엇에 썼는가(200ms SQL + 200ms 외부 대기 + 45ms 커밋 + 6ms 반납)", "누구에게 막혔는가(session #38)"**가 한 화면에서 연결되기 때문에, 풀 크기를 무작정 늘리는 대신 ① 외부 결제 API를 트랜잭션 밖으로 빼고 ② 핫 로우 락 범위를 줄이라는 명확한 처방이 나옵니다.

---

## 3. 설계 선택과 트레이드오프

### 3.1 프로세스 분리: `Target JVM` ↔ `scree-server` vs 앱 내장 UI

Spring Boot 앱에 `/scree` 같은 내장 웹 대시보드를 붙이면 실행은 프로세스 하나로 아주 간편합니다. 하지만 Scree는 평상시 쓰는 관리 도구가 아니라 **성능 한계까지 부하를 걸어 병목을 재는 프로파일러**입니다. 대상 앱 안에 SQLite 쓰기, 집계 분석, WebSocket 브로드캐스트, 정적 리소스를 전부 집어넣으면 대상 앱의 힙 메모리와 GC 주기가 흔들려 측정 결과의 신뢰도가 떨어집니다.

그래서 **수집기(`scree-capture`)만 가볍게 대상 JVM에 두고, 적재·저장·분석·UI·WebSocket은 별도 프로세스(`scree-server`)로 완전히 분리**했습니다. 프로세스를 하나 더 띄워야 한다는 번거로움을 감수하는 대신, 측정 대상 JVM을 깨끗하게 유지하고 캡처가 끝난 뒤 앱을 꺼도 과거 결과를 언제든 다시 열어볼 수 있는 이점을 얻었습니다.

### 3.2 계측 위치: HikariCP 바로 위 `DataSource` 래퍼

계측 지점으로 선택할 수 있는 후보는 크게 세 곳이었습니다. ① HikariCP 내부 클래스 수정/포킹, ② Bytecode Agent(Java Instrumentation) 방식, ③ 표준 JDBC `DataSource` / `Connection` / `Statement` 프록시 래퍼.

Scree는 **표준 JDBC `DataSource` 래퍼를 HikariCP 바로 위(단, `LazyConnectionDataSourceProxy`가 있다면 그 아래)**에 두는 방식을 택했습니다.
- **왜 HikariCP 내부가 아닌가?**: `ConcurrentBag` 같은 내부 구현에 결합하지 않고 표준 JDBC 계약 위에서 깔끔하게 동작하며, 핵심 원리(프록시, `unwrap`, `close()` 재시도, 예외 보존)를 직접 제어·학습할 수 있습니다.
- **왜 `LazyConnectionDataSourceProxy` 아래인가?**: Spring에서 `LazyConnectionDataSourceProxy`를 쓰면 `@Transactional`에 진입하는 시점에는 가짜 프록시만 잡고 **실제 첫 SQL을 실행할 때** 비로소 HikariCP에서 커넥션을 빌립니다. 만약 Scree가 `LazyConnectionDataSourceProxy` 위에 있으면 아직 물리 커넥션을 빌리지도 않았는데 Lease가 시작된 것처럼 잘못 측정됩니다. 반드시 실제 풀 바로 위에 놓아야 진짜 획득·반납 경계를 잡을 수 있습니다.
- **어떻게 추가 왕복 없이 세션 ID를 얻는가?**: 커넥션 획득 직후 `connection.unwrap(JdbcConnection.class).getId()`를 호출해 Connector/J가 핸드셰이크 때 이미 메모리에 저장해 둔 서버 세션 번호를 읽어옵니다. 단, 이 방식을 택한 대가로 `unwrap()`을 통해 원시 드라이버 객체로 직접 나가는 우회 호출이나 `ResultSet.next()` 스트리밍 지연, 그리고 HikariCP `ConcurrentBag.borrow()` 내부의 마이크로초 단위 시간은 계측 경계 밖에 남는다는 한계를 정직하게 문서화합니다.

### 3.3 저장소: 내장 SQLite WAL vs Zero-DB 인메모리 vs PostgreSQL vs 대상 MySQL

| 후보 | 선택 여부 | 핵심 이유와 트레이드오프 |
| --- | --- | --- |
| **내장 SQLite (WAL 모드)** | **채택** | 별도 Docker나 서버 설치 없이 `~/.scree/scree.db` 파일 하나로 동작하면서, 실시간 배치 쓰기와 웹 UI 시간창 줌·다회 이력 검색을 모두 소화합니다. 다중 서버 분산 저장은 범위 밖이므로 단일 로컬 서버에서 단점이 거의 없습니다. |
| **Zero-DB 인메모리 JSONL 단독** | 제외 | 초기안이었으나, 캡처가 누적되거나 이벤트가 수십만 건에 달하면 매번 전체 파일을 파싱해야 하고 실시간 적재 중 검색/줌이 불편합니다. |
| **Docker PostgreSQL** | 보류 | SQL 기능과 실무 어필 면에서는 훌륭하지만, 사용자가 Scree를 쓰기 위해 대상 MySQL 외에 프로파일러용 Postgres 컨테이너까지 별도로 띄워야 하는 진입 장벽이 생깁니다. 대신 **`CaptureStore` Repository 인터페이스로 추상화**해 추후 교체 가능성을 열어두었습니다. |
| **대상 MySQL 재사용** | **절대 금지** | 측정하려는 대상 DB에 프로파일러의 INSERT/인덱스 부하를 섞는 순간 실험 결과 전체가 오염됩니다. |

동시에 `events.jsonl` 원시 파일은 버리지 않고 **불변 원본 아티팩트**로 함께 유지합니다. DB 스키마가 바뀌거나 `scree.db`를 지워도 `POST /api/captures/{id}/reindex`로 언제든 재구축할 수 있고, 다른 사람에게 파일 하나만 넘기거나 Perfetto로 내보내기도 쉽습니다.

### 3.4 실시간 전달 경로: `events.jsonl` Tail vs 직접 네트워크 푸시

Target JVM에서 `scree-server`로 실시간 이벤트를 넘기는 방법은 크게 두 가지입니다. 하나는 Target JVM이 HTTP/WebSocket으로 직접 쏘아 보내는 것, 다른 하나는 로컬 `events.jsonl`에 배치 flush하고 `scree-server`가 이를 실시간으로 Tail하는 것입니다.

Scree는 **로컬 `events.jsonl` 실시간 Tail**을 기본 방식으로 선택했습니다.
- **오버헤드 및 단순성**: Target JVM은 네트워크 소켓, 연결 끊김 감지, 재연결 백오프, 원격 송신 버퍼를 전혀 신경 쓸 필요가 없습니다.
- **내결함성**: 캡처 도중 `scree-server`가 잠깐 종료되거나 재시작돼도 원시 파일이 디스크에 계속 쌓이므로, 다시 켜면 `ingest_checkpoints.byte_offset`부터 끊김 없이 이어서 적재할 수 있습니다.
- **미완성 줄(Partial Line) 안전 처리**: Tail러가 Target JVM이 줄을 쓰는 도중에 파일을 읽으면 마지막 JSON 객체가 잘려 보일 수 있습니다. `JsonlTailIngester`는 반드시 개행 문자(`\n`)로 끝난 완전한 줄까지만 파싱해 SQLite에 넣고, 아직 개행이 없는 꼬리 바이트는 다음 읽기 주기까지 버퍼에 남겨둡니다. 또한 모든 테이블이 `(capture_id, event_id)` 같은 복합 기본 키를 가지므로, 서버가 재시작돼 체크포인트 앞쪽을 한 번 더 읽더라도 중복 레코드가 생기지 않습니다(멱등 적재).
- **감수하는 트레이드오프**: Target JVM과 `scree-server`가 같은 호스트(또는 공유 볼륨)에 있어야 합니다. 원격 컨테이너 분리 환경이 필요해지는 시점에 별도의 네트워크 전송 어댑터를 추가하는 것이 과설계를 피하는 길입니다.

### 3.5 정규화 SQL(Fingerprint) 보안 경계

초기에는 민감 정보 유출을 막기 위해 SQL 본문을 완전히 빼고 `jdbcMethod`(`executeQuery` 등)만 기록했습니다. 하지만 막상 설계를 깊게 검토해 보니, SQL 패턴조차 구분할 수 없으면 **N+1 쿼리 탐지도, 핫 로우를 일으킨 쿼리 특정도, Before-After 쿼리 감소 비교도 불가능**해집니다.

반대로 SQL 원문과 바인딩 파라미터를 그대로 남기면 개인정보·비밀번호·토큰이 캡처 파일에 섞일 위험이 있습니다. 그래서 **중간 지점인 `NORMALIZED` 모드를 기본값**으로 채택했습니다. 주석을 제거하고 문자열/숫자 리터럴을 `?`로 바꾸며 `IN (1, 2, 3)` 같은 가변 목록을 `IN (?)`로 축약한 **정규화 템플릿**과 **SHA-256 앞 16자리 해시(`sqlFingerprint`)**만 기록합니다. 동적 SQL에 민감한 식별자(예: 동적 테이블명)가 들어갈 우려가 있는 환경에서는 `HASH_ONLY` 또는 `OFF` 모드로 낮출 수 있습니다.

---

## 4. 전체 아키텍처와 설계 문서 지도

Phase 0에서 확정한 전체 구조는 **7개 모듈의 비순환 의존 그래프(DAG)**로 나뉩니다. 각 모듈은 자신이 필요한 Phase에서 순차적으로 생성합니다.

```text
scree-core  (순수 Java: ScreeEvent record, SqlNormalizer, 공통 타입)
   ├── scree-capture  (JDBC/Tx/HTTP 계측, Lock-Free 버퍼, 배치 flush, Start/Stop 제어 API, MySQL 락 폴러)
   │      └── scree-spring-boot-starter  (AutoConfig, DataSource BPP, JPA/OSIV 리스너 자동 연결)
   └── scree-analyzer  (시간 분해, 락 매핑, SQL/N+1 집계, Before-After 비교, Perfetto 변환)
          └── scree-server  (JsonlTailIngester, SqliteCaptureStore WAL, LiveTickAggregator, WS Hub, REST API)
                 └── scree-ui  (React 19 + TS + Vite, REST + WS 계약에만 의존)
testbed  (실제 Spring Boot + JDBC/JPA/OSIV + HikariCP + MySQL 8.4 통합 검증 및 실험 앱)
```

앞으로 Phase 1~6을 구현할 때 기준이 될 상세 설계 문서는 다음 네 편입니다.

- **[system-design.md](../design/system-design.md)**: 프로세스 토폴로지, 실시간 캡처·스트리밍·분석 시퀀스, 동적 캡처 상태 머신(`IDLE → STARTING → CAPTURING → DRAINING → COMPLETED/FAILED`), `JsonlTailIngester`와 SQLite WAL 설정, lock-free `AtomicLong` 비트 패킹, 배타적 시간 분해(스위프 라인)와 MySQL 락 폴링 알고리즘이 들어 있습니다.
- **[erd-and-data-model.md](../design/erd-and-data-model.md)**: 12개 테이블의 논리 ERD와 물리 SQLite WAL DDL 초안, 타임라인 시간창 줌과 락 양방향 조회를 위한 복합 인덱스 전략, `~/.scree/` 디렉터리 구조, JSONL 이벤트 스키마 v2가 정의되어 있습니다.
- **[api-contract.md](../design/api-contract.md)**: 대상 앱의 루프백 전용 제어 API(`/internal/scree/*`), `scree-server`의 분석·비교 REST API(`/api/*`), 그리고 250~500ms 단위 `LIVE_TICK`을 나르는 WebSocket 계약(`/ws/captures/{captureId}/live`)이 들어 있습니다.
- **[ui-ux-design.md](../design/ui-ux-design.md)**: 다크/라이트 시맨틱 컬러 토큰, 글로벌 레이아웃과 Inspector Drawer, Live Mode UX(실시간 KPI 스트립·자동 스크롤 일시정지·알림 피드), 6개 핵심 화면 와이어프레임, HTML5 Canvas 2D 타임라인 렌더링 전략을 다룹니다.

---

## 5. 설계 진화 및 개선 기록

Phase 0는 한 번에 완성된 것이 아니라 세 번의 사고 전환을 거치며 단단해졌습니다.

1. **초기 하네스 (Slice 0)**: CLI 요약 리포트와 Perfetto 내보내기를 목표로 하고 웹 대시보드, DB, SQL 문자열 수집을 모두 제외한 극단적 경량 도구로 출발했습니다. 범위 통제와 증거 정직성 철학은 여기서 잡혔습니다.
2. **확대 MVP 전환 ([ADR 0003](../decisions/0003-expanded-mvp-web-ui.md))**: 실제 진단 시나리오를 검토하며 세 가지 공백을 발견했습니다. Perfetto만으로는 커넥션 슬롯·락 그래프·N+1·튜닝 전후 비교를 한눈에 보기 어렵고, SQL 식별자 없이는 N+1/핫 로우 원인 쿼리를 특정할 수 없으며, `JdbcTransactionManager`만으로는 실제 Spring 서비스의 JPA/OSIV 문제를 재현하기 어렵다는 점이었습니다. 이를 해결하기 위해 **로컬 독립 실행형 웹 UI(`scree-server` + React/TS/Vite), 정규화 SQL Fingerprint, 동적 Start/Stop 제어, Before-After 비교, JPA/OSIV Starter**를 핵심 범위로 편입했습니다.
3. **실시간 스트리밍 + SQLite WAL 확장 ([ADR 0004](../decisions/0004-realtime-streaming-and-sqlite-wal.md))**: 부하 테스트가 진행되는 바로 그 순간 풀 포화와 락 경합을 보고 싶다는 요구와, 누적되는 대용량 캡처를 매번 파싱하지 않고 빠르게 탐색하려는 요구가 더해졌습니다. 관측자 효과를 지키기 위해 Target JVM을 건드리지 않고 **`events.jsonl` 배치 flush → `scree-server` 실시간 Tail → 내장 SQLite WAL 배치 적재 + WebSocket `LIVE_TICK` 브로드캐스트**라는 2단계 파이프라인을 확정했습니다.

또한 진행 방식 역시 매번 긴 사전 토론으로 속도를 늦추는 대신, **설계 확정 후 Phase 1~6을 순차 구현·실측하고, 각 단계가 끝날 때마다 이 문서와 같은 완결된 설명 글을 남기는 방식**으로 정리했습니다.

---

## 6. 기술 블로그 추천 주제 & 글 구성 초안

Phase 0 설계 과정 자체만으로도 백엔드·시스템 엔지니어링 블로그 글 세 편이 자연스럽게 나옵니다.

### 주제 1. *"커넥션 풀이 꽉 찼는데 왜 풀 크기만 늘리면 망할까? — JDBC 커넥션 프로파일러 설계기"*
- **핵심 메시지**: HikariCP 포화는 증상일 뿐이며, 느린 SQL·N+1·InnoDB 락·비-JDBC/OSIV를 구분하려면 논리 Lease와 물리 세션을 연결하는 별도의 관측 경계가 필요하다.
- **권장 목차**:
  1. 부하 테스트에서 마주한 "풀 포화"라는 가짜 답
  2. 논리 Lease vs 물리 세션(`CONNECTION_ID()`) — 재사용 구조 그림으로 이해하기
  3. 다섯 가지 병목 원인과 Scree가 택한 계측 경계(`LazyConnectionDataSourceProxy` 아래)
  4. 증거의 정직성: 왜 `UNKNOWN`과 "락 시간 비차감 원칙"이 중요한가

### 주제 2. *"프로파일러가 측정 대상을 방해하지 않게 만드는 법 — 관측자 효과와 프로세스 분리"*
- **핵심 메시지**: 진단 도구를 붙이는 순간 병목이 달라지지 않도록 하려면, 추가 DB 왕복·전역 락·동기 I/O·공유 DB를 구조적으로 제거해야 한다.
- **권장 목차**:
  1. 관측자 효과가 부하 테스트를 오염시키는 4가지 경로
  2. Target JVM 내장 UI vs 독립 로컬 서버(`scree-server`) 트레이드오프
  3. `SELECT CONNECTION_ID()` 대신 Connector/J 내부 상태를 읽는 이유
  4. 완전한 기록(Zero-loss)보다 대상 성능 보존(Drop + `INCOMPLETE` 경고)을 선택한 이유

### 주제 3. *"초당 수만 건 JDBC 이벤트를 브라우저 멈춤 없이 실시간으로 보여주는 법 — SQLite WAL과 2단계 배칭"*
- **핵심 메시지**: 로컬 프로파일러에서 무거운 Kafka/ClickHouse 없이도 내장 SQLite WAL + 파일 Tail + 250~500ms WebSocket `LIVE_TICK`으로 부드러운 실시간 모니터링과 고속 탐색을 동시에 달성할 수 있다.
- **권장 목차**:
  1. 왜 단건 WebSocket 푸시와 대상 MySQL 재사용은 최악의 선택인가?
  2. `events.jsonl` 배치 flush → `JsonlTailIngester` → SQLite WAL 2단계 파이프라인 구조
  3. SQLite WAL에서 단일 Writer와 다중 Reader가 공존하는 원리
  4. 느린 브라우저 탭이 서버를 막지 않게 만드는 백프레셔(`LIVE_TICK` 병합 + `seq` 재동기화)

---

다음 단계인 **Phase 1**에서는 `scree-core`(타입드 이벤트 스키마 v2, `SqlNormalizer`)와 `scree-capture`(lock-free hot path, 동적 `CaptureController`, 로컬 제어 API, 배치 flush JSONL Writer)를 구현하고 실제 MySQL 8.4에서 검증한 뒤, 그 실측 근거를 담아 `phase-01-jdbc-capture-and-lockfree.md` 해설 글로 이어갑니다.
