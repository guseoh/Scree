# Phase 4 해설 · 실시간 WebSocket 스트리밍(`LIVE_TICK`)과 Canvas 2D 웹 UI

Phase 3까지 Scree는 대상 JVM의 커넥션 점유와 MySQL InnoDB 락 대기를 JSONL로 기록하고, SQLite WAL에 적재해 배타적으로 분해하는 분석 엔진을 완성했습니다. 하지만 **성능 엔지니어링 도구가 숫자와 파일로만 머물러 있으면 병목을 찾는 속도가 느립니다.** 부하 테스트 도중 *"지금 풀이 꽉 찼는가?"*, *"방금 락 경합이 터진 Lease가 어느 라우트인가?"*, *"N+1 수정 전후로 `NON_JDBC_RESIDUAL`과 `JDBC_EXECUTE` 비중이 실제로 어떻게 바뀌었는가?"*를 **눈으로 즉시 확인**할 수 있어야 합니다.

Phase 4에서는 `scree-server`에 **내장 Tomcat 11 + Jakarta WebSocket + REST API + 정적 SPA 서빙 + CLI 진입점**을 올리고, `scree-ui`에 **React 19 + TypeScript + Vite 기반 6개 핵심 화면과 HTML5 Canvas 2D 타임라인**을 구축해 **확대 MVP를 완성**했습니다.

---

## 1. 이 단계에서 해결하려는 문제

로컬 독립 실행형 프로파일러의 웹 계층은 일반적인 CRUD 웹 앱과 다른 세 가지 제약에 부딪힙니다.

1. **관측자 효과 격리와 실시간성의 양립**: 대상 Spring Boot 앱에서 WebSocket 서버를 띄우거나 SQLite에 직접 쓰면 부하 테스트 대상 JVM의 스레드와 메모리를 오염시킵니다. 반대로 캡처가 끝난 뒤 파일만 열면 30초~2분짜리 부하 테스트 동안 **지금 무슨 일이 일어나고 있는지(포화, 드롭, 락 스파이크)**를 볼 수 없습니다.
2. **브라우저 백프레셔와 메모리 폭발**: 초당 수천 건의 JDBC 이벤트를 브라우저로 단건 푸시하면 직렬화 CPU, WebSocket 송신 큐, React 리렌더링이 먼저 터집니다.
3. **수천~수만 개 Lease/Slice 렌더링**: 타임라인 막대를 DOM/SVG 노드로 수만 개 만들면 줌·패닝 시 프레임이 급락합니다.

| 문제 영역 | 나이브한 접근 | Scree Phase 4 해법 |
| --- | --- | --- |
| 대상 앱 영향 | 대상 앱 내부에 WebSocket + UI 내장 | 대상 앱은 `events.jsonl` 배치 flush만 수행, `scree-server`가 Tail + WS + SQLite 단독 소유 |
| 실시간 전송 | 단건 `ScreeEvent` 즉시 WebSocket 푸시 | **2단계 배치 파이프라인**: 40~200ms JSONL Tail → **300ms `LIVE_TICK` 집계·배치 푸시** |
| 느린 브라우저 탭 | 무제한 송신 큐 or 블로킹 전송 | 연결별 **32프레임 유한 큐 + 가상 스레드**, 포화 시 오래된 `LIVE_TICK`만 제거하고 제어 프레임 보존 |
| 타임라인 렌더링 | `<div>` 또는 `<svg>` 수천 개 | **HTML5 Canvas 2D** HiDPI 렌더링 + 클라이언트 **1,500개 링 버퍼** |

---

## 2. 꼭 알아야 할 핵심 개념과 실제 코드

### 2.1 2단계 실시간 스트리밍 아키텍처

```mermaid
flowchart LR
  App["Target Spring Boot JVM\n(CaptureSession)"] -->|"150ms / 256건 배치 flush"| File["events.jsonl"]
  File -->|"40ms byte-offset tail"| Ingest["JsonlTailIngester"]
  Ingest -->|"단일 Writer 트랜잭션"| DB[("SQLite WAL\nscree.db")]
  Ingest -->|"onBatch()"| Agg["LiveTickAggregator\n(300ms 주기 집계)"]
  Agg -->|"SNAPSHOT / LIVE_TICK\nALERT / CAPTURE_COMPLETED"| Hub["LiveStreamHub\n(연결별 32큐 + Virtual Thread)"]
  Hub -->|"ws://127.0.0.1:19420"| UI["scree-ui\n(liveRingBuffer + Canvas 2D)"]
  UI -.->|"seq 갭 감지 시 RESYNC"| Hub
```

이 구조에서 **원본 저장(`events.jsonl`) → 분석 적재(SQLite WAL) → 라이브 브로드캐스트(`LiveStreamHub`)**가 단방향으로 흘러가므로, 브라우저 탭이 10개 열려 있든 하나가 백그라운드 탭에서 얼어붙어 있든 **Ingester와 대상 JVM은 단 1ms도 블로킹되지 않습니다.**

### 2.2 연결별 유한 큐 백프레셔 (`LiveStreamHub`)

실시간 스트리밍에서 가장 중요한 불변식은 두 가지입니다.

- **느린 소비자가 빠른 소비자와 Ingester를 막으면 안 된다.**
- **`LIVE_TICK`은 버려도 되지만, `SNAPSHOT`, `ALERT`, `CAPTURE_COMPLETED`/`CAPTURE_FAILED` 제어 프레임은 반드시 지켜야 한다.**

[LiveStreamHub.java](../../server/src/main/java/io/github/guseoh/scree/server/stream/LiveStreamHub.java)는 클라이언트마다 **Java 25 가상 스레드(`Thread.ofVirtual()`)**와 크기 `32`의 `ArrayDeque<QueuedFrame>`을 둡니다. 큐가 가득 찼을 때는 머리(`head`)를 무조건 버리지 않고, 큐를 순회해 **가장 오래된 `LIVE_TICK`만 선택적으로 제거**합니다.

```java
boolean enqueue(String type, String json) {
    synchronized (lock) {
        if (!active) {
            return false;
        }
        if (queue.size() >= capacity) {
            if ("LIVE_TICK".equals(type)) {
                if (!evictOldestLiveTickLocked()) {
                    droppedTickCount.incrementAndGet();
                    return true;
                }
                droppedTickCount.incrementAndGet();
            } else {
                // Prefer dropping oldest LIVE_TICK to preserve control frames (SNAPSHOT/ALERT/COMPLETE).
                if (!evictOldestLiveTickLocked()) {
                    queue.pollFirst();
                }
            }
        }
        queue.addLast(new QueuedFrame(type, json));
        lock.notifyAll();
        return true;
    }
}
```

### 2.3 집계와 배타적 슬라이스 재사용 (`LiveTickAggregator`)

라이브 타임라인이라고 해서 대충 "전체 실행 시간"만 그려 버리면, 캡처가 끝난 뒤 SQLite에서 불러오는 정밀 배타적 타임라인과 색깔·비중이 어긋납니다. [LiveTickAggregator.java](../../server/src/main/java/io/github/guseoh/scree/server/stream/LiveTickAggregator.java)는 Lease가 닫히는 순간 **Phase 2에서 만든 `TemporalAttributionEngine.attribute()`를 그대로 재사용**해 `JDBC_EXECUTE` / `NON_JDBC_RESIDUAL` / `JDBC_COMMIT_ROLLBACK` / `JDBC_OTHER` / `UNKNOWN` 슬라이스를 계산합니다.

```java
var result = TemporalAttributionEngine.attribute(
        lease.leaseId, lease.startOffsetNanos, endNanos, lease.ops, droppedEvents == 0);
List<TimelineSliceView> slices = new ArrayList<>(result.slices().size());
for (LeaseTimeSliceRecord s : result.slices()) {
    slices.add(new TimelineSliceView(s.attribution(), s.startOffsetNanos(), s.endOffsetNanos()));
}

String route = lease.requestId == null ? null : routeByRequest.get(lease.requestId);
Long txEnd = lease.transactionId == null ? null : txEndByTxId.get(lease.transactionId);
boolean osivExtended = txEnd != null && endNanos - txEnd >= 5_000_000L;
```

동시에 각 tick마다 단조 증가하는 `seq`를 부여하고, 다음 세 가지 실시간 경고(`ALERT`)를 자동 발행합니다.

- `EVENT_DROPPED`: 대상 JVM 큐 드롭 발생 시 (`INCOMPLETE` 예고)
- `LOCK_SPIKE`: 단일 윈도우에서 락 대기 관측이 5건 이상 급증했을 때
- `N_PLUS_ONE_DETECTED`: 단일 Lease 내에서 동일 `sqlFingerprint`가 5회 이상 반복됐을 때

### 2.4 Embedded Tomcat 11 + Jakarta WebSocket 프로그래밍 방식 등록 (`ScreeServer`)

`:server` 모듈은 `:testbed`의 `integrationTest`에서도 의존하기 때문에 Spring Boot Web starter를 올리면 자동 설정/컴포넌트 스캔 충돌과 불필요한 기동 시간이 생깁니다. 대신 Spring Boot 4.1.0 BOM이 이미 관리하는 **Embedded Tomcat 11 (`tomcat-embed-core`, `tomcat-embed-websocket`)**을 직접 기동해 REST(`/api/*`), WebSocket(`/ws/captures/{captureId}/live`), 정적 SPA(`/`)를 한 프로세스에 담았습니다.

[ScreeServer.java](../../server/src/main/java/io/github/guseoh/scree/server/ScreeServer.java)의 핵심 등록 코드는 다음과 같습니다.

```java
Context ctx = tomcat.addContext("", docBase.toString());
ctx.addServletContainerInitializer(new WsSci(), Set.of());

Tomcat.addServlet(ctx, "screeApi", new ScreeApiServlet(store, targetClient, captureManager));
ctx.addServletMappingDecoded("/api/*", "screeApi");

Tomcat.addServlet(ctx, "staticUi", new StaticUiServlet(config.uiDir()));
ctx.addServletMappingDecoded("/", "staticUi");

tomcat.start();
ServerContainer serverContainer = (ServerContainer) servletContext.getAttribute(
        "jakarta.websocket.server.ServerContainer");
ServerEndpointConfig endpointConfig = ServerEndpointConfig.Builder
        .create(LiveCaptureWebSocketEndpoint.class, LiveCaptureWebSocketEndpoint.PATH)
        .build();
endpointConfig.getUserProperties().put(LiveCaptureWebSocketEndpoint.HUB_PROPERTY, hub);
serverContainer.addEndpoint(endpointConfig);
```

### 2.5 프론트엔드 `seq` 갭 복구 링 버퍼 (`liveRingBuffer.ts`)

브라우저가 30분짜리 캡처를 보더라도 메모리가 끝없이 늘어나면 안 됩니다. [liveRingBuffer.ts](../../ui/src/ws/liveRingBuffer.ts)는 최대 `1,500`개 Lease만 슬라이딩 윈도우로 유지하며 중복 `leaseId`를 제거하고, `incomingSeq > lastSeq + 1`이면 `needsResync: true`를 반환해 `useLiveCaptureStream`이 즉시 `{ "type": "RESYNC" }`를 서버에 보내 `SNAPSHOT`으로 상태를 복구합니다.

```ts
export function checkSeqGap(lastSeq: number | null, incomingSeq: number): boolean {
  if (lastSeq === null) return false;
  return incomingSeq > lastSeq + 1;
}

export function applyTick(
  state: RingBufferState,
  seq: number,
  windowToNanos: number,
  newLeases: LiveLeaseItem[],
  newFailed: FailedAcquire[],
  newGaps: PollGap[],
  maxLeases = DEFAULT_MAX_LEASES,
): { state: RingBufferState; needsResync: boolean } {
  if (state.lastSeq !== null && seq <= state.lastSeq) {
    return { state, needsResync: false };
  }
  const needsResync = checkSeqGap(state.lastSeq, seq);
  const leases = newLeases.length > 0 ? dedupAndTrimLeases([...state.leases, ...newLeases], maxLeases) : state.leases;
  ...
```

### 2.6 Canvas 2D 타임라인의 HiDPI·시각 요소 (`TimelineCanvas.tsx`)

[TimelineCanvas.tsx](../../ui/src/components/timeline/TimelineCanvas.tsx)는 `ResizeObserver` + `devicePixelRatio` + `requestAnimationFrame` 조합으로 선명한 레티나 렌더링을 유지하면서 다음 다섯 가지 증거를 한 화면에 겹칩니다.

1. **노란 리드선(`#FACC15`)**: `acquireStartNanos → startOffsetNanos` 커넥션 획득 대기 시간
2. **배타적 컬러 슬라이스**: `JDBC_EXECUTE`(민트), `NON_JDBC_RESIDUAL`(오렌지), `JDBC_COMMIT_ROLLBACK`(바이올렛), `JDBC_OTHER`(슬레이트), `UNKNOWN`(사선 해치)
3. **붉은 삼각형(`▲`) & `✕` 마커**: MySQL 락 대기 관측 지점 및 풀 획득 타임아웃 실패 지점
4. **보라 점선 경계**: `osivExtended` Lease의 `txEndOffsetNanos`(`AFTER_COMMIT`) 시점
5. **전높이 사선 해치 밴드**: `POLL_GAP` 미관측 공백 구간

---

## 3. 설계 결정과 트레이드오프

### 3.1 `scree-server` HTTP/WS 스택 선택

| 대안 | 장점 | 단점 | 결정 |
| --- | --- | --- | --- |
| Spring Boot WebMVC + WebSocket | 익숙한 `@RestController` | `:testbed` 의존 시 충돌 위험, JAR/기동 무게 증가 | 미채택 |
| Javalin 6 / Netty 별도 추가 | API 간결 | Boot 4.1.0 BOM 외부 의존성 버전 드리프트(Jackson 2 vs 3) | 미채택 |
| **Embedded Tomcat 11 + Jakarta WS** | Boot 4.1.0 BOM 내장 관리, Jackson 3 통일, 수동 제어 명확 | 서블릿 라우팅 코드를 직접 작성 | **채택** |

### 3.2 Control Proxy SSRF 차단과 단일 패키징

- `TargetControlClient.validateLoopbackUri()`는 `PUT /api/target/config`로 들어오는 대상 URL이 **반드시 `http`/`https` 루프백(`localhost`/`127.0.0.1`/`::1`)**인지 검사해, 로컬 프로파일러가 임의의 원격 호스트로 HTTP 요청을 중계(SSRF)하는 경로를 원천 차단합니다.
- `server/build.gradle`의 `processResources`는 `ui/dist`가 존재하면 자동으로 classpath `static/`에 패키징하므로, 배포 시 `scree-server` **단일 프로세스(`.\gradlew.bat :server:runServer`)**로 API·WebSocket·UI를 모두 제공합니다. 개발 중에는 Vite(`:5173`) 프록시를 통해 HMR을 유지합니다.

### 3.3 Before / After 비교 · UI 렌더링 전략

| 지표 (10,000 슬라이스 기준 관점) | Before: SVG/DOM 막대 | After: HTML5 Canvas 2D + SQLite 시간창 조회 |
| --- | --- | --- |
| 브라우저 노드 수 | 수만 개 `<rect>`/`<div>` | `<canvas>` 1개 + 호버 툴팁 `<div>` 1개 |
| 줌/패닝 처리 | 전체 DOM 재배치(Layout/Paint) | `requestAnimationFrame` 단일 캔버스 재그리기 |
| 백엔드 전송량 | 전체 캡처 JSON 일괄 전송 | `GET /timeline?fromNanos=...&toNanos=...&limit=2000` |
| 라이브 메모리 상한 | 무제한 배열 누적 | `liveRingBuffer` 1,500 Lease 상한 |

---

## 4. 구현 중 겪은 함정과 디버깅 교훈

1. **Tomcat 프로그래밍 방식 `WsSci` 등록 순서와 `userProperties` 전파**
   - `tomcat.addContext()` 직후에는 `ServerContainer`가 아직 `ServletContext`에 없습니다. `ctx.addServletContainerInitializer(new WsSci(), Set.of())`를 먼저 등록한 뒤 **`tomcat.start()` 이후에** `ServerContainer.addEndpoint(endpointConfig)`를 호출해야 정상 등록됩니다.
   - 또한 `LiveCaptureWebSocketEndpoint.onOpen()`에서 `session.getUserProperties().put(HUB_PROPERTY, hub)`를 명시해 `onClose`/`onError`에서도 `LiveStreamHub` 참조를 안전하게 회수하도록 했습니다.
2. **가상 스레드 `registerConnection` 세션 바인딩 누락 사전 포착**
   - `LiveStreamHub.register()`가 `ClientConnection`에 `attachSession(session)`을 호출하지 않으면 `RESYNC` 및 `onClose` 시 세션을 찾을 수 없었습니다. 구현 직후 코드 리뷰로 수정해 `ScreeServerIntegrationTest`의 `RESYNC` 검증까지 단번에 통과했습니다.
3. **느린 소비자 백프레셔 테스트의 큐 크기 함정**
   - `LiveTickAggregatorTest.slowConsumerDropsOldLiveTicksWithoutBlockingFastConsumerOrDroppingCompletion`에서 처음에 공용 큐 용량을 `4`로 두고 루프에서 19개 프레임을 순식간에 밀어 넣자, 빠른 소비자의 가상 스레드도 스케줄링 전에 오버플로를 겪어 `fastReceived.size() == 21` 단언이 실패했습니다.
   - `Thread.yield()`로 빠른 소비자 드레인을 허용하고, **"느린 소비자가 아직 첫 프레임에 묶여 있는 동안(`slowReceived.isEmpty()`) 빠른 소비자가 `CAPTURE_COMPLETED`까지 먼저 끝내고, 이후 느린 소비자도 `CAPTURE_COMPLETED`를 유실 없이 받는지"**를 검증하도록 개선해 진짜 백프레셔 불변식을 증명했습니다.
4. **Windows 경로 및 안전한 디렉터리 삭제**
   - `DELETE /api/captures/{captureId}`는 `eventsPath` 부모 디렉터리가 반드시 `capturesDir.toAbsolutePath().normalize()` **하위(`startsWith`)**인지 검증한 뒤에만 재귀 삭제합니다. `meta.json` 수정도 `ATOMIC_MOVE` 실패 시 `REPLACE_EXISTING` 폴백으로 Windows 파일 시스템에서 안전하게 동작합니다.

---

## 5. 검증 결과 요약

상세 실행 기록과 원격 CI 결과는 [results/phase-04.md](../../results/phase-04.md)에 정리되어 있습니다.

- **백엔드 (`:server:test`)**: `LiveTickAggregatorTest` (2건: `LIVE_TICK`·`ALERT`·`seq` 단조 증가·느린 소비자 백프레셔), `ScreeServerIntegrationTest` (실제 `CaptureController` + `InstrumentedDataSource` 스텁 대상 REST 15종 + WebSocket `SNAPSHOT` → `LIVE_TICK` → `ALERT(N_PLUS_ONE_DETECTED)` → `RESYNC` → `CAPTURE_COMPLETED` + `400/404/409/502` 오류 계약) 통과.
- **프론트엔드 (`ui/`)**: TypeScript `strict` 타입체크, Vitest 단위 테스트 (`liveRingBuffer`, `format`), Vite 프로덕션 번들 빌드 및 `server` `static/` 패키징 통과.
- **원격 CI**: `.github/workflows/ci.yml`에 Node 22 UI 검증/빌드 단계를 추가해 Linux(MySQL 8.4.9 `:testbed:integrationTest` 포함)와 Windows 모두에서 매 커밋마다 전체 풀스택을 검증합니다.

---

## 6. 기술 블로그 글 설계안 (3편)

### 글 1 · "초당 5,000건 JDBC 이벤트를 브라우저로 실시간 스트리밍하면서 백프레셔로 살아남는 법"
- **대상 독자**: 실시간 모니터링·관측성 도구를 만드는 백엔드/풀스택 개발자
- **도입 훅**: "WebSocket으로 원시 이벤트를 그대로 쏘았더니 대상 앱보다 대시보드 브라우저 탭이 먼저 뻗었다."
- **핵심 구성**:
  1. 대상 JVM 격리를 위한 2단계 배치 파이프라인 다이어그램 (`events.jsonl` → Tail → `LIVE_TICK`)
  2. Java 25 Virtual Thread + 크기 32 유한 큐에서 **`LIVE_TICK`만 선택적으로 버리는 코드** (`LiveStreamHub.java`)
  3. 단조 `seq`와 클라이언트 `RESYNC` 핸드셰이크로 연결 유실/순서 갭 복구 (`liveRingBuffer.ts`)
  4. `slowConsumerDropsOldLiveTicks...` 테스트로 증명한 격리 불변식

### 글 2 · "DOM 대신 HTML5 Canvas 2D로 10,000개 DB 커넥션 타임라인을 60fps로 그리기"
- **대상 독자**: 개발자 도구·성능 프로파일러 UI를 구축하는 프론트엔드/백엔드 엔지니어
- **도입 훅**: "Perfetto나 Chrome DevTools는 왜 타임라인에 `<div>`를 쓰지 않을까?"
- **핵심 구성**:
  1. Before/After 비교: DOM 노드 폭발 vs Canvas 2D 단일 엘리먼트 + SQLite 시간창 쿼리
  2. Acquire Wait(노란 리드선) + 배타적 슬라이스 + Lock Triangle + OSIV 점선 + `POLL_GAP` 해치 패턴 시각화 설계
  3. HiDPI 스케일링(`devicePixelRatio`) + 커서 기준 휠 줌 수학 공식 & Shift+드래그 브러시 구현 코드 (`TimelineCanvas.tsx`)

### 글 3 · "Spring Boot 없이 Embedded Tomcat 11 + SQLite WAL + React SPA를 한 프로세스로 묶기"
- **대상 독자**: 로컬 개발자 CLI/데스크톱 도구를 Java로 만들고 싶은 개발자
- **도입 훅**: "로컬 프로파일러를 켜려고 Docker, PostgreSQL, Node 서버 세 개를 띄우게 만들 수는 없다."
- **핵심 구성**:
  1. Boot 4.1.0 BOM 위에서 Tomcat 11 + `WsSci`를 직접 조립해 Jackson 3 버전 드리프트를 피한 선택
  2. `processResources`로 `ui/dist`를 `static/`에 자동 포함시키고 Vite 프록시로 개발 DX 유지하기
  3. 로컬 전용 도구라도 챙긴 3가지 보안 가드 (`validateLoopbackUri` SSRF 차단, 경로 탐색 차단, 안전한 캡처 삭제)
