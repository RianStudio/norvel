# Norvel

[![CI](https://github.com/RianStudio/norvel/actions/workflows/ci.yml/badge.svg)](https://github.com/RianStudio/norvel/actions/workflows/ci.yml)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
![Android: Kotlin + Jetpack Compose](https://img.shields.io/badge/Android-Kotlin%20%2B%20Compose-3DDC84.svg)
![Backend: Rust + Axum](https://img.shields.io/badge/Backend-Rust%20%2B%20Axum-DEA584.svg)
![Privacy: Zero-Knowledge E2EE](https://img.shields.io/badge/Privacy-Zero--Knowledge%20E2EE-111111.svg)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](#기여하기)

**로컬 암호화 우선 및 영지식 클라우드 동기화를 지원하는 크로스 모델 연속 페르소나 · 이중 시간(Bi-Temporal) 에피소드 메모리 기반 AI 동반자.**

[English](README.md) · [简体中文](README.zh-CN.md) · [日本語](README.ja.md) · **한국어** · [Español](README.es.md) · [Deutsch](README.de.md) · [Français](README.fr.md)

[시스템 아키텍처](docs/SYSTEM_ARCHITECTURE.md) · [보안 모델](docs/SECURITY_MODEL.md) · [개발 로드맵](docs/DEVELOPMENT_PLAN.md) · [검증 가이드](docs/VERIFICATION.md)

Norvel은 단순하지만 분명한 아이디어에서 출발했습니다. 클라우드 AI 모델(Gemini, DeepSeek, Claude, OpenAI)을 바꾸거나 기기를 교체하더라도, 동반자의 성격이 초기화되거나 함께 쌓은 기억이 사라지거나 평문 메모리가 서버에 넘어가서는 안 된다는 것입니다.

---

## 스크린샷

| 크로스 모델 연속 대화 | 4계층 장기 기억 아카이브 | 이중 시간 에피소드 카드 | 관리형 AI 및 E2EE 동기화 |
| :---: | :---: | :---: | :---: |
| ![크로스 모델 연속 대화](docs/assets/screenshot-chat.png) | ![4계층 장기 기억 아카이브](docs/assets/screenshot-summary.png) | ![이중 시간 에피소드 카드](docs/assets/screenshot-memory.png) | ![관리형 AI 및 E2EE 동기화](docs/assets/screenshot-mine.png) |
| Gemini 2.5 Flash로 전환해도 주말 일정과 말투를 자연스럽게 유지. | 단기 대화 창과 4 KiB 장기 메모리 게이지를 한눈에 확인. | 기기 내 SQLCipher에서 활성 및 대체됨(과거) 에피소드를 분리 관리. | 멀티 모델 선택, 일/월 토큰 할당량 및 영지식 E2EE 동기화 상태. |

---

## 왜 Norvel인가요?

대부분의 AI 동반자 서비스는 세 가지 구조적 한계를 안고 있습니다.

- **모델 종속과 페르소나 표류**: 모델이나 공급자를 바꾸는 순간 말투, 라포, 공유된 맥락이 단절됩니다.
- **파편화된 세션**: 대화가 흩어진 수많은 스레드로 나뉘어 하나의 지속적인 관계로 쌓이지 않습니다.
- **서버 측 평문 노출**: 프롬프트와 개인 기억, 타임라인이 클라우드 DB와 로그에 평문으로 남습니다.

Norvel은 **SQLCipher로 암호화된 기기 내 볼트**를 단일 진실 공급원(Single Source of Truth)으로 삼아 모든 상호작용을 하나의 연속 스레드(`CompanionDialogue`)로 통합하고, **이중 시간(Bi-Temporal) 에피소드 카드**로 시간 변화에 따른 사실 갱신을 다루며, 클라우드는 오직 **무상태 AI 릴레이 + 영지식 암호화 동기화 저장소** 역할만 수행하도록 설계했습니다.

---

## 한눈에 보는 아키텍처

```mermaid
flowchart LR
  subgraph Device["기기 내 암호화 볼트 (Android · Kotlin & Jetpack Compose)"]
    UI["CompanionDialogue 및 RianStudio UI"]
    DB["SQLCipher 4.20 + Room v13 (persona_profile, companion_memory, episodes)"]
    Recall["EpisodeRecall (7개 언어 토크나이저 + TF-IDF + 시간 감쇠)"]
    Crypto["SyncCrypto (Argon2id + AES-256-GCM AAD + Android Keystore)"]
    UI --> DB
    DB --> Recall
    DB --> Crypto
  end

  subgraph Server["무상태 Rust 백엔드 (norvel-account · Axum)"]
    GW["관리형 AI Gateway (SSE 스트림 + 일/월 할당량 · 프롬프트 비저장)"]
    Vault["E2EE 동기화 볼트 (PostgreSQL + Redis · Salt, Nonce, 암호문만 저장)"]
  end

  subgraph LLMs["교체 가능한 상위 LLM"]
    Models["Gemini · DeepSeek · Claude · OpenAI · BYOK"]
  end

  UI -- "HTTPS / SSE (RAM 통과만 허용)" --> GW
  UI -. "선택적 클라이언트 직접 BYOK" .-> Models
  GW -- "정규화된 스트리밍 전달" --> Models
  Crypto -- "불투명 암호문 + 단조 증가 버전" --> Vault
```

---

## 핵심 기능

- **모델을 바꿔도 유지되는 하나의 연속 동반자**
  - 모든 대화가 하나의 연속 스레드(`CompanionDialogue`)에 기록되므로, 관계 도중에 AI 공급자나 모델을 핫스왑해도 정체성과 맥락이 그대로 이어집니다.
- **4계층 페르소나 & 이중 시간 에피소드 메모리 (`Room v13` + `SQLCipher 4.20`)**
  1. **Layer 1 · `persona_profile`**: 핵심 성격, 축적된 유대감(Rapport), 모델 변경 시 말투 이탈을 막는 최대 5개의 크로스 모델 스타일 앵커.
  2. **Layer 2 · `companion_memory`**: 4개 섹션의 장기 요약(*당신에 대해 / 유대감 / 공유한 사건과 감정 / 현재의 약속*) + 타임스탬프가 포함된 최근 턴 기록.
  3. **Layer 3 · `episodes`**: 대화 압축 시 자동 추출되거나 수동 관리 가능한 구조화된 이중 시간 에피소드 카드(`event_at`, `valid_from`, `superseded_at`, `status = active | superseded`, 감정/주제 태그, 중요도).
  4. **온디바이스 하이브리드 리콜 (`EpisodeRecall`)**: 7개 언어 토크나이저(Unicode NFKC, 라틴 발음 구별 부호/`ß` 폴딩, 한자·가나 바이그램, 한글 토큰화), 준선형 TF 및 평활화 IDF 점수화, 중요도 가중치, 지수 시간 감쇠를 적용해 엄격한 바이트 예산 안에서 관련성 높은 활성 기억만 주입합니다.
- **영지식 E2EE 클라우드 동기화 볼트 (`Argon2id` + `AES-256-GCM`)**
  - 복구 패스프레이즈로부터 클라이언트에서 직접 `Argon2id`(`argon2id-v1`)로 256비트 볼트 키를 파생합니다.
  - 레코드(`persona_profile`, `companion_memory`, `episodes`, `memories`)는 엔티티 메타데이터를 AAD로 바인딩한 `AES-256-GCM`으로 암호화한 뒤에만 기기를 떠납니다.
  - 무상태 Rust 백엔드(`server/account`, PostgreSQL + Redis)는 Salt, KDF 파라미터, 클라이언트 키 검증값, 단조 증가 버전 번호, Nonce, 불투명 암호문만 저장하며 서버 복호화 권한이나 평문 저장·로깅이 전혀 없습니다.
- **관리형 AI Gateway + 선택적 BYOK**
  - OpenAI 호환 및 Anthropic 상위 스트림을 정규화하는 SSE 프록시(`norvel-account`), 사용자별 일/월 토큰 할당량, Prometheus `/metrics`를 제공하며 사용 횟수와 토큰 수만 기록합니다(프롬프트·응답 비저장). Android Keystore로 보호되는 직접 키 입력(BYOK)도 함께 지원합니다.
- **로컬 우선 Android 도구 및 RianStudio 디자인 시스템**
  - 하드웨어 기반 Android Keystore 키 래핑, 7개 언어 Android UI(`English`, `简体中文`, `日本語`, `한국어`, `Español`, `Deutsch`, `Français`) 및 앱 내 언어 전환기·Android 13+ 앱별 언어 설정, 언어 자동 인식 완전 오프라인 TTS 재생, `sherpa-onnx` 오프라인 음성 인식(번들된 Zipformer 모델은 현재 중국어 지원), 명시적 동의 기반 단발성 카메라 Q&A, 로컬 복습 알림, 외부 캘린더/메일 초안 핸드오프를 포함합니다. UI는 **RianStudio Design System**(`Warm Companion` 팔레트)과 Apache-2.0 벡터 아이콘으로 구성됩니다.

---

## 함께 만들어 갈 수 있는 영역 (로드맵 및 기여 아이디어)

Android, Rust, 온디바이스 AI/검색, 암호학, 멀티플랫폼 클라이언트 분야의 기여자를 적극 환영합니다.

| 영역 | 기술 스택 | 우선 기여 아이디어 |
| --- | --- | --- |
| **온디바이스 메모리 및 검색** | `Kotlin / AI` | `EpisodeRecall`에 로컬 임베딩 + BM25 하이브리드 재순위화 추가, 7개 언어 토크나이저 위 형태소 분석/어간 추출 고도화, 에피소드 타임라인 및 메모리 그래프 UI. |
| **LLM 연동 및 AI Gateway** | `Rust / Kotlin` | `norvel-account`에 Ollama 및 다양한 OpenAI 호환 업스트림 지원 추가, Prompt Caching 헤더 전달, 스트리밍 툴 호출 어댑터. |
| **멀티플랫폼 클라이언트 확장** | `Swift / JVM / Web` | `clients/ios`, `clients/macos`, Desktop JVM, `clients/web`(HPKE)을 Android 메인 앱 `app.rianstudio.norvel` 수준으로 기능 정렬. |
| **음성, 비전 및 접근성** | `Android / ONNX` | 다국어 `sherpa-onnx` 오프라인 ASR/TTS 보이스팩 통합, VAD/웨이크워드 튜닝, TalkBack 및 태블릿/폴더블 화면 레이아웃 개선. |
| **영지식 동기화 및 보안 감사** | `Rust / Crypto` | 멀티 디바이스 충돌 해결 UI 구축, 크로스 플랫폼 E2EE 테스트 벡터(`Argon2id` + `AES-256-GCM` AAD) 공개, 독립 보안 및 암호 검증. |

---

## 저장소 구조

| 디렉터리 | 설명 |
| --- | --- |
| `android/ai-device` | 주력 Android 앱 (`app.rianstudio.norvel`, Kotlin, Jetpack Compose, Room + SQLCipher) |
| `android/rian-theme` | 공유 RianStudio Material 3 Expressive 테마 토큰, Roboto Flex 타이포그래피 및 Apache-2.0 아이콘 |
| `android/shared-ui` | 적응형 내비게이션 스캐폴드, 마크다운 렌더러 및 공통 Jetpack Compose 컴포넌트 |
| `android/account` | 통합 동반자 채팅 UI, 계정 로그인/셀프서비스 및 Keystore 세션 영속화 |
| `server/account` | 무상태 Rust 백엔드 (`norvel-account`): Axum, SQLx PostgreSQL, Redis, 관리형 AI Gateway 및 E2EE 동기화 볼트 |
| `server/relay` | 피어 동반자 모드를 위한 선택적 E2E TLS Rust 릴레이 (`norvel-relay`) |
| `clients/*` | 멀티플랫폼 동반자 클라이언트 (Android, Desktop JVM, iOS, macOS, Web HPKE) 및 공통 모듈 |
| `protocols/` | 서명된 교환, 페어링, 메모리 및 릴레이 프로토콜 명세 (`MEMORY_V1.md`, `PAIRING_V1.md`, `RELAY_V1.md`) |
| `docs/` | 비전, PRD, 시스템 아키텍처, 보안 경계, 로드맵 및 ADR |

---

## 빠른 시작

### 1. Rust 계정 · 관리형 AI Gateway · E2EE 동기화 서버

```sh
cd server
cargo clippy --workspace --all-targets --offline -- -D warnings
cargo test --workspace --offline
cargo build --workspace --release --package norvel-account
```

Docker Compose 배포(`PostgreSQL 17` + `Redis 7` + `norvel-account`)는 [server/account/README.md](server/account/README.md) 및 [server/account/compose.yaml](server/account/compose.yaml)을 참고하세요.

### 2. Android 앱 (`app.rianstudio.norvel`)

유닛 테스트, 디버그/릴리스 APK(R8 축소 적용), Android Lint를 빌드합니다(`local.properties` 또는 `ANDROID_HOME`에 Android SDK 설정 필요):

```sh
android/ai-device/gradlew -p android/ai-device \
  -PnorvelAccountOrigin=https://accounts.example.com \
  :app:testDebugUnitTest :client:testDebugUnitTest :app:lintDebug
android/ai-device/gradlew -p android/ai-device :app:assembleRelease
```

---

## 보안 및 프라이버시 약속

- 프롬프트, 채팅 응답, 페르소나 프로필, 에피소드 카드, 노트의 평문은 PostgreSQL, Redis 또는 서버 로그에 **절대** 저장되거나 기록되지 않습니다.
- 프로덕션 앱은 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, Root, ADB, Shizuku 또는 접근성 서비스 우회를 사용하지 않습니다.
- 마이크와 카메라는 사용자가 명시적으로 시작하기 전까지 꺼져 있으며, 활성화 시 명확한 시각적 표시를 제공합니다.
- 외부 부작용(메일/캘린더 핸드오프, 노트 생성, 작업 알림)은 결정론적 사용자 승인을 거쳐야 하며, 모델 출력 자체에는 도구 실행 권한이 없습니다.

---

## 기여하기

Issue, Discussion, 아키텍처 제안, 버그 리포트, Pull Request 모두 언제든 환영합니다.

PR을 제출하기 전에는 다음 세 가지 타협할 수 없는 아키텍처 불변 원칙을 지켜주세요.

1. **서버 측 평문 제로**: `server/account`의 데이터베이스, 캐시, 로그에 사용자의 프롬프트, 응답, 페르소나 프로필, 에피소드 카드, 노트의 평문을 절대 저장하거나 남기지 마세요.
2. **Google Play 정책을 준수하는 공식 Android API만 사용**: `app.rianstudio.norvel`에 Root, ADB, Shizuku, 접근성 서비스 자동화 또는 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 등 제한된 권한을 추가하지 마세요.
3. **명시적 사용자 동의와 결정론적 도구 승인 경계**: 마이크/카메라는 기본 비활성 상태와 가시적 상태 표시를 유지하고, 부작용 작업은 모델의 원시 출력이 아니라 결정론적 승인 게이트를 통과해야 합니다.

PR을 열기 전에 워크스페이스 검증 스위트(`cargo test --workspace --offline`, Android 유닛 테스트 및 Lint, 해당 시 Swift 테스트)를 실행하세요. 전체 검증 절차 및 스키마 마이그레이션 안내는 [docs/VERIFICATION.md](docs/VERIFICATION.md)에서 확인할 수 있습니다.

---

## 라이선스 및 저작권 표시

이 프로젝트는 **Apache License, Version 2.0**에 따라 배포됩니다([LICENSE](LICENSE) 및 [NOTICE](NOTICE) 참고).

저작권 고지와 `NOTICE` 파일의 출처 표시를 유지하는 조건으로 상업적 이용, 수정 및 재배포가 허용됩니다. `Norvel`과 `RianStudio` 명칭 및 브랜드 엠블럼에 대한 상표권은 **RianStudio**에 있으며 소스 코드 라이선스로 부여되지 않습니다.
