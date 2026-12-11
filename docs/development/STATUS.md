# 개발 상태

**현재** Phase 0 · Slice 0 Engineering Harness

| Slice | 개발 | 검증 | 사용자 학습 |
| --- | --- | --- | --- |
| [0 · Engineering Harness](slices/00-harness.md) | VERIFIED | PASSED · 로컬 기반 및 원격 CI | LEARNING_PENDING |
| [1 · Connection Lease Capture](slices/01-lease-capture.md) | TODO | NOT_RUN | LEARNING_PENDING |

개발 상태는 `TODO`, `IN_PROGRESS`, `IMPLEMENTED`, `VERIFIED`, `BLOCKED`를 사용한다. 검증 항목은 `NOT_RUN`, `PASSED`, `FAILED`, `BLOCKED`를 사용한다. 사용자 학습 상태는 `LEARNING_PENDING`, `LEARNING_IN_PROGRESS`, `LEARNING_COMPLETED`를 사용한다.

## 기준과 결정

- Phase 0의 최초 로컬 검증 기준은 커밋 전 작업 트리였다. 원격 기준 커밋은 [`abe91cc72c0ee9f27c27e9a233dbc13c409f7143`](https://github.com/guseoh/Scree/commit/abe91cc72c0ee9f27c27e9a233dbc13c409f7143)이며 2026-12-11 GitHub Actions의 Linux·Windows 빌드 및 Wrapper 검증 성공을 확인했다. 초기 확인 시 GitHub 저장소는 공개 상태이며 기본 브랜치 설정은 `main`이었다. 연결 계정의 쓰기 권한, 빈 저장소 응답과 PR 조회 결과 0건을 확인했다.
- [ADR 0001](../decisions/0001-baseline-stack.md)은 JDK 25, Gradle 9.5.1, Slice 1 Testbed의 Spring Boot 4.1.0 기준과 JDBC 래퍼 선택 근거를 기록한다.
- 초기 브랜드는 조정 가능한 시안이다. 라이선스 선택은 사용자 결정 대기다.

## 검증 근거

| 항목 | 상태 | 증거 |
| --- | --- | --- |
| Windows PowerShell Wrapper | PASSED | `Get-FileHash -Algorithm SHA256 gradle/wrapper/gradle-wrapper.jar`가 [공식 JAR 체크섬](https://gradle.org/release-checksums/)과 일치했다. `.\gradlew.bat --version`은 Gradle 9.5.1, Launcher JVM 21.0.12를 출력했다. |
| Windows PowerShell 기본 빌드 | PASSED | `.\gradlew.bat --no-daemon build`가 `Java compiler toolchain: 25`와 `BUILD SUCCESSFUL`을 출력했다. |
| 로컬 정적 검토 | PASSED | Markdown 로컬 링크·앵커, 공백, Git 제외 규칙, 브랜드 SVG, CI YAML 및 Unix Wrapper 셸 구문을 확인했다. |
| 신규 Gradle 배포본 다운로드 | NOT_RUN | 로컬에 이미 캐시된 Gradle 9.5.1을 사용했다. Wrapper 설정에 공식 배포 ZIP 체크섬을 기록했다. |
| Linux GitHub Actions | PASSED | [Run 48748365320 · Linux](https://github.com/guseoh/Scree/actions/runs/48748365320/job/149857629014), `abe91cc`의 Wrapper 검증 및 `sh ./gradlew --no-daemon build` 단계 성공. |
| Windows GitHub Actions | PASSED | [Run 48748365320 · Windows](https://github.com/guseoh/Scree/actions/runs/48748365320/job/149857628503), `abe91cc`의 Wrapper 검증 및 `.\gradlew.bat --no-daemon build` 단계 성공. |
| 제품 단위·통합 테스트 | NOT_RUN | 제품 코드를 도입하는 Slice에서 수행한다. |

재현 명령은 [기본 검증](slices/00-harness.md#기본-검증)을 참조한다.

## 인계

Phase 0의 원격 초기화와 두 CI 작업이 완료됐다. 이후 Slice는 최신 원격 기준에서 별도 브랜치로 시작한다. Phase 0 CI는 기본 빌드와 Toolchain 검증이며 제품 소스·테스트 성공을 뜻하지 않는다.

Slice 1 시작 지시가 오면 `git status --short --branch`와 `.\gradlew.bat --no-daemon build`로 기반을 확인한다. [Slice 1 계약](slices/01-lease-capture.md)과 ADR을 읽고 실제 의존성, 트랜잭션 Listener 순서, Connector/J 세션 ID 경로를 확인한다. 실제 MySQL 8.4 테스트 환경은 Slice 1에서 구성한다.
