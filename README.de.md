# Norvel

[![CI](https://github.com/RianStudio/norvel/actions/workflows/ci.yml/badge.svg)](https://github.com/RianStudio/norvel/actions/workflows/ci.yml)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
![Android: Kotlin + Jetpack Compose](https://img.shields.io/badge/Android-Kotlin%20%2B%20Compose-3DDC84.svg)
![Backend: Rust + Axum](https://img.shields.io/badge/Backend-Rust%20%2B%20Axum-DEA584.svg)
![Privacy: Zero-Knowledge E2EE](https://img.shields.io/badge/Privacy-Zero--Knowledge%20E2EE-111111.svg)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](#mitwirken)

**Ein Local-First- und Zero-Knowledge-KI-Begleiter mit modellübergreifender Persona-Kontinuität und bitemporalem episodischem Gedächtnis.**

[English](README.md) · [简体中文](README.zh-CN.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · **Deutsch** · [Français](README.fr.md)

[Systemarchitektur](docs/SYSTEM_ARCHITECTURE.md) · [Sicherheitsmodell](docs/SECURITY_MODEL.md) · [Entwicklungsplan](docs/DEVELOPMENT_PLAN.md) · [Verifikation](docs/VERIFICATION.md)

Norvel basiert auf einem einfachen Prinzip: Ein Wechsel zwischen Cloud-KI-Modellen (Gemini, DeepSeek, Claude, OpenAI) oder ein neues Smartphone darf niemals die Persönlichkeit deines Begleiters zurücksetzen, gemeinsame Erlebnisse löschen oder Erinnerungen im Klartext an einen Server übergeben.

---

## Screenshots

| Modellübergreifender Chat | 4-Bereiche-Langzeitprofil | Bitemporale Episodenkarten | Managed AI & E2EE-Sync |
| :---: | :---: | :---: | :---: |
| ![Modellübergreifender Chat](docs/assets/screenshot-chat.png) | ![4-Bereiche-Langzeitprofil](docs/assets/screenshot-summary.png) | ![Bitemporale Episodenkarten](docs/assets/screenshot-memory.png) | ![Managed AI & E2EE-Sync](docs/assets/screenshot-mine.png) |
| Durchgehender Thread mit Wechsel zu Gemini 2.5 Flash ohne Gedächtnisverlust. | Kompaktes 4-Sektionen-Archiv mit Budget-Anzeige für Kurz- & Langzeitspeicher. | Aktive & überholte Episodenkarten lokal im SQLCipher-Tresor verwaltet. | Modellauswahl, Tages-/Monatskontingente & Zero-Knowledge-E2EE-Status. |

---

## Warum Norvel?

Die meisten KI-Begleiter leiden unter drei strukturellen Kompromissen:

- **Modellbindung & Persona-Drift**: Ein Anbieterwechsel setzt Tonfall, Vertrautheit und gemeinsamen Kontext zurück.
- **Fragmentierte Sitzungen**: Gespräche werden in unverbundene Einzel-Chats zerlegt, statt eine fortlaufende Beziehung zu bilden.
- **Klartext auf dem Server**: Anbieter speichern Prompts, Erinnerungen und persönliche Verläufe im Klartext in Cloud-Datenbanken und Logs.

Norvel hält deinen **SQLCipher-verschlüsselten On-Device-Tresor** als einzige maßgebliche Datenquelle, bündelt jede Interaktion in einem einzigen fortlaufenden Thread (`CompanionDialogue`), modelliert Zeit explizit über **bitemporale Episodenkarten** und nutzt die Cloud ausschließlich als **zustandsloses KI-Relay + Zero-Knowledge-E2EE-Synchronisationsspeicher**.

---

## Architektur auf einen Blick

```mermaid
flowchart LR
  subgraph Device["Geräte-Tresor (Android · Kotlin & Jetpack Compose)"]
    UI["CompanionDialogue & RianStudio UI"]
    DB["SQLCipher 4.20 + Room v13 (persona_profile, companion_memory, episodes)"]
    Recall["EpisodeRecall (7-Sprachen-Tokenizer + TF-IDF + Zeitabfall)"]
    Crypto["SyncCrypto (Argon2id + AES-256-GCM AAD + Android Keystore)"]
    UI --> DB
    DB --> Recall
    DB --> Crypto
  end

  subgraph Server["Zustandsloses Rust-Backend (norvel-account · Axum)"]
    GW["Managed AI Gateway (SSE-Stream + Tages-/Monatskontingente · Keine Prompt-Logs)"]
    Vault["E2EE-Sync-Tresor (PostgreSQL + Redis · Nur Salt, Nonce & Chiffretext)"]
  end

  subgraph LLMs["Nahtlos austauschbare Modelle"]
    Models["Gemini · DeepSeek · Claude · OpenAI · BYOK"]
  end

  UI -- "HTTPS / SSE (Prompts nur im RAM)" --> GW
  UI -. "Optionales direktes BYOK" .-> Models
  GW -- "Normalisierte Streaming-Anfrage" --> Models
  Crypto -- "Opaker Chiffretext + Monotone Version" --> Vault
```

---

## Kernfunktionen

- **Ein durchgängiger Begleiter über Modellgrenzen hinweg**
  - Alle Gespräche laufen in einem einzigen fortlaufenden Thread (`CompanionDialogue`), sodass Identität und Kontext selbst beim Live-Wechsel von Anbietern oder Modellen erhalten bleiben.
- **4-Schichten-Persona & bitemporales episodisches Gedächtnis (`Room v13` + `SQLCipher 4.20`)**
  1. **Schicht 1 · `persona_profile`**: Kernpersönlichkeit, gewachsene Vertrautheit (Rapport) und bis zu 5 modellübergreifende Stil-Anker gegen Tonfall-Drift.
  2. **Schicht 2 · `companion_memory`**: Kompakte 4-teilige Zusammenfassung (*Über dich / Rapport / Gemeinsame Episoden & Emotionen / Aktuelle Zusagen*) + zeitgestempelte aktuelle Dialogrunden.
  3. **Schicht 3 · `episodes`**: Strukturierte bitemporale Episodenkarten (`event_at`, `valid_from`, `superseded_at`, `status = active | superseded`, Emotions-/Themen-Tags, Wichtigkeit), automatisch bei Verdichtung extrahiert oder manuell gepflegt.
  4. **Lokaler Hybrid-Abruf (`EpisodeRecall`)**: Geräteinterner 7-Sprachen-Tokenizer (Unicode NFKC, Faltung lateinischer Diakritika/`ß`, Han/Kana-Bigramme, Hangul-Tokenisierung), sublineare TF- & geglättete IDF-Bewertung, Wichtigkeitsgewichtung und exponentieller Zeitabfall — injiziert nur relevante aktive Episoden innerhalb strikter Byte-Budgets.
- **Zero-Knowledge-E2EE-Cloud-Sync (`Argon2id` + `AES-256-GCM`)**
  - Aus deiner Wiederherstellungs-Passphrase wird clientseitig per `Argon2id` (`argon2id-v1`) ein 256-Bit-Tresorschlüssel abgeleitet.
  - Datensätze (`persona_profile`, `companion_memory`, `episodes`, `memories`) werden mit `AES-256-GCM` samt Entitätsmetadaten als AAD versiegelt, bevor sie das Gerät verlassen.
  - Das zustandslose Rust-Backend (`server/account`, PostgreSQL + Redis) speichert **ausschließlich** Salt, KDF-Parameter, Client-Schlüsselprüfwert, monotone Versionsnummern, Nonces und opaken Chiffretext — ohne serverseitige Entschlüsselung und ohne Klartext in Datenbank oder Logs.
- **Managed AI Gateway + optionales BYOK**
  - Streaming-SSE-Proxy (`norvel-account`) für OpenAI-kompatible und Anthropic-Upstreams mit nutzerbezogenen Tages-/Monats-Token-Kontingenten und Prometheus `/metrics` — protokolliert nur Nutzungszähler, niemals Prompts oder Antworten.
- **Local-First-Android-Tools & RianStudio-Designsystem**
  - Hardware-gestütztes Android Keystore Key Wrapping, Android-UI in 7 Sprachen (`English`, `简体中文`, `日本語`, `한국어`, `Español`, `Deutsch`, `Français`) mit In-App-Sprachumschalter & Android 13+ Per-App-Locale-Unterstützung, spracherkennende strikte Offline-TTS-Wiedergabe, Offline-Spracherkennung (`sherpa-onnx`; das mitgelieferte Zipformer-Modell unterstützt derzeit Mandarin), Kamera-Q&A nach expliziter Freigabe, lokale Erinnerungen sowie geprüfte Entwurfsübergabe an externe Kalender-/Mail-Apps. Gestaltet mit dem **RianStudio Design System** (`Warm Companion`-Palette) und eigenen Apache-2.0-Vektoricons.

---

## Wo du helfen kannst (Roadmap & Beitrags-Ideen)

Wir freuen uns über Mitwirkende aus den Bereichen Android, Rust, lokale KI/Information Retrieval, Kryptografie und Multi-Plattform-Clients:

| Bereich | Stack | Wirkungsvolle Beitrags-Ideen |
| --- | --- | --- |
| **On-Device-Gedächtnis & Suche** | `Kotlin / AI` | Hybride lokale Embeddings + BM25-Reranking für `EpisodeRecall`, morphologische Lemmatisierung für die 7 unterstützten Sprachen sowie eine visuelle Episoden-Timeline / Memory-Graph-UI. |
| **LLM-Provider & AI Gateway** | `Rust / Kotlin` | Ollama- und weitere OpenAI-kompatible Upstreams in `norvel-account`, Prompt-Caching-Header und Streaming-Tool-Use-Adapter. |
| **Multi-Plattform-Begleiter** | `Swift / JVM / Web` | `clients/ios`, `clients/macos`, Desktop JVM und `clients/web` (HPKE) auf Funktionsparität mit Android `app.rianstudio.norvel` bringen. |
| **Sprache, Vision & Barrierefreiheit** | `Android / ONNX` | Mehrsprachige Offline-ASR/TTS-Sprachpakete für `sherpa-onnx`, VAD-/Wake-Word-Feintuning sowie TalkBack- und Tablet-/Foldable-UX. |
| **Zero-Knowledge-Sync & Security** | `Rust / Crypto` | UI zur Konfliktlösung bei Multi-Device-Sync, plattformübergreifende E2EE-Testvektoren (`Argon2id` + `AES-256-GCM` AAD) und unabhängige Sicherheitsaudits. |

---

## Repository-Struktur

| Verzeichnis | Beschreibung |
| --- | --- |
| `android/ai-device` | Primäre Android-App (`app.rianstudio.norvel`) mit Kotlin, Jetpack Compose, Room + SQLCipher |
| `android/rian-theme` | Gemeinsame RianStudio Material-3-Expressive-Theme-Tokens, Roboto-Flex-Typografie & Apache-2.0-Icons |
| `android/shared-ui` | Adaptives Navigationsgerüst, Markdown-Renderer & gemeinsame Jetpack-Compose-Komponenten |
| `android/account` | Einheitliche Companion-Chat-UI, Anmeldung/Self-Service & Keystore-Sitzungspersistenz |
| `server/account` | Zustandsloses Rust-Backend (`norvel-account`): Axum, SQLx PostgreSQL, Redis, AI Gateway & E2EE-Sync |
| `server/relay` | Optionales Ende-zu-Ende-TLS-Rust-Relay (`norvel-relay`) für den Peer-Companion-Modus |
| `clients/*` | Multi-Plattform-Clients (Android, Desktop JVM, iOS, macOS, Web HPKE) & gemeinsame Module |
| `protocols/` | Signierte Austausch-, Pairing-, Memory- & Relay-Protokollspezifikationen (`MEMORY_V1.md`, `PAIRING_V1.md`, `RELAY_V1.md`) |
| `docs/` | Vision, PRD, Architektur, Sicherheitsgrenzen, Roadmap & ADRs |

---

## Schnellstart

### 1. Rust Account-, Managed-AI-Gateway- & E2EE-Sync-Server

```sh
cd server
cargo clippy --workspace --all-targets --offline -- -D warnings
cargo test --workspace --offline
cargo build --workspace --release --package norvel-account
```

Für das Docker-Compose-Setup (`PostgreSQL 17` + `Redis 7` + `norvel-account`) siehe [server/account/README.md](server/account/README.md) und [server/account/compose.yaml](server/account/compose.yaml).

### 2. Android-App (`app.rianstudio.norvel`)

Unit-Tests, Debug-/Release-APK (mit R8-Minifizierung) und Android Lint bauen (erfordert Android SDK via `local.properties` oder `ANDROID_HOME`):

```sh
android/ai-device/gradlew -p android/ai-device \
  -PnorvelAccountOrigin=https://accounts.example.com \
  :app:testDebugUnitTest :client:testDebugUnitTest :app:lintDebug
android/ai-device/gradlew -p android/ai-device :app:assembleRelease
```

---

## Sicherheits- & Datenschutzversprechen

- Prompts, Chat-Antworten, Persona-Profile, Episodenkarten und Notizen im Klartext werden **niemals** in PostgreSQL oder Redis gespeichert oder in Server-Logs ausgegeben.
- In der Produktiv-App werden weder `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` noch Root, ADB, Shizuku oder Bedienungshilfen-Workarounds eingesetzt.
- Mikrofon und Kamera bleiben ausgeschaltet, sofern sie nicht explizit durch den Nutzer mit sichtbarem Indikator gestartet werden.
- Externe Seiteneffekte (Mail-/Kalender-Übergabe, Notizerstellung, Aufgaben-Erinnerungen) erfordern eine deterministische Nutzerfreigabe; Modellantworten besitzen keine Tool-Autorität.

---

## Mitwirken

Issues, Discussions, Architekturvorschläge, Fehlerberichte und Pull Requests sind herzlich willkommen.

Bitte beachte vor jedem PR diese drei unverhandelbaren Architektur-Invarianten:

1. **Kein Klartext auf dem Server**: Speichere oder protokolliere niemals Prompts, Antworten, Persona-Profile, Episodenkarten oder Notizen im Klartext in `server/account`-Datenbanken oder -Logs.
2. **Nur offizielle, Google-Play-konforme Android-APIs**: Füge `app.rianstudio.norvel` niemals Root, ADB, Shizuku, Accessibility-Service-Automatisierung oder eingeschränkte Berechtigungen wie `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` hinzu.
3. **Explizite Einwilligung & deterministische Tool-Freigaben**: Mikrofon und Kamera bleiben standardmäßig deaktiviert mit sichtbarem Indikator; Aktionen mit Seiteneffekten laufen stets über deterministische Freigabe-Gates statt über direkte Modellausgaben.

Führe vor dem Öffnen eines PRs bitte die Test-Suites aus (`cargo test --workspace --offline`, Android Unit-Tests & Lint sowie ggf. Swift-Tests). Alle Prüfschritte und Migrationsdetails sind in [docs/VERIFICATION.md](docs/VERIFICATION.md) dokumentiert.

---

## Lizenz & Namensnennung

Lizenziert unter der **Apache License, Version 2.0** — siehe [LICENSE](LICENSE) und [NOTICE](NOTICE).

Kommerzielle Nutzung, Modifikation und Verbreitung sind unter Beibehaltung der Urheberrechtshinweise sowie der Namensnennung in `NOTICE` erlaubt. Die Namen und Markenlogos `Norvel` und `RianStudio` bleiben Marken von **RianStudio**.
