# Slice 0 · Project Foundation & Engineering Harness

## 범위와 완료 조건

| 책임 | 산출물과 완료 기준 |
| --- | --- |
| 프로젝트 기반 | 빈 원격과 로컬 상태 확인, 범위·모듈 경계, 영문·한국어 제품 README 및 검토 가능한 초기 브랜드 시안 |
| Context | `AGENTS.md`에서 상태·제품·Slice 계약으로 진입, 제품 경계와 공통 기술 계약의 정본 지정 |
| Workflow | ROADMAP, STATUS와 두 Slice 계약. 구현·검증·학습 상태를 분리하고 재현 명령과 인계 기록 유지 |
| Validation | 체크섬이 고정된 Wrapper, Java Toolchain, Windows와 Linux CI, Git 제외 규칙, 로컬 실행 결과 및 CI 상태 기록 |
| Knowledge | 기준 스택 ADR 및 후속 실험·증거·코드 학습 방식 정의 |
| Slice 1 준비 | 계측 경계, 식별자와 시간, 이벤트 스키마 초안, 실제 MySQL 검증 시나리오 정의 |

제품 코드, 빈 모듈, Docker Compose, Testcontainers, 범용 하네스 런타임은 후속 작업에서 필요한 시점에 도입한다. 검증 증거는 [STATUS](../STATUS.md)에 기록한다.

## 기본 검증

JDK 25를 설치하고 `JAVA_HOME` 또는 `PATH`로 설정한다. 최초 Wrapper 실행에는 Gradle 배포본을 내려받을 수 있는 환경이 필요하다. 이미 내려받은 배포본을 사용하는 경우에는 로컬로 실행할 수 있다.

Windows PowerShell

```powershell
.\gradlew.bat --version
.\gradlew.bat --no-daemon build
```

Linux / macOS

```sh
sh ./gradlew --version
sh ./gradlew --no-daemon build
```

`build`는 Java 25 컴파일러 Toolchain 조회를 포함한다. Phase 0의 기대 결과는 도구 설정과 기본 빌드 확인이다. 제품 소스와 테스트가 생긴 뒤에는 순수 로직 단위 테스트, 실제 JDBC/HikariCP/MySQL 통합 테스트, 정확성·회귀 테스트, 부하·오버헤드 실험, 실제 프로젝트 부착 검증을 각각 결과로 보고한다. CI는 같은 빌드 명령을 사용하며 실제 실행 결과는 대상 커밋에 연결한다.

## 제품 페이지 시안

[oh-my-hermes README](https://github.com/rlaope/oh-my-hermes)의 상단 워드마크와 짧은 소개, 언어 전환, 기능별 실제 화면, 하단 문서 링크 배치를 확인했다. Scree 초안은 짙은 바탕과 민트색 시간축 선을 사용한 작은 오리지널 마크, 텍스트 워드마크, 언어 전환과 짧은 기능 소개를 사용한다. 마크에는 두 테마에서 경계를 구분할 수 있도록 외곽선을 뒀다. 설치, 실행 화면, 벤치마크, 배지 및 라이선스 섹션은 해당 근거 또는 사용자 결정이 생길 때 추가한다.
