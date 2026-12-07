# Norvel

[![CI](https://github.com/RianStudio/norvel/actions/workflows/ci.yml/badge.svg)](https://github.com/RianStudio/norvel/actions/workflows/ci.yml)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
![Android: Kotlin + Jetpack Compose](https://img.shields.io/badge/Android-Kotlin%20%2B%20Compose-3DDC84.svg)
![Backend: Rust + Axum](https://img.shields.io/badge/Backend-Rust%20%2B%20Axum-DEA584.svg)
![Privacy: Zero-Knowledge E2EE](https://img.shields.io/badge/Privacy-Zero--Knowledge%20E2EE-111111.svg)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](#contribuir)

**Un compañero de IA local-first y de conocimiento cero, con continuidad de personalidad entre modelos y memoria episódica bitemporal.**

[English](README.md) · [简体中文](README.zh-CN.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · **Español** · [Deutsch](README.de.md) · [Français](README.fr.md)

[Arquitectura](docs/SYSTEM_ARCHITECTURE.md) · [Modelo de seguridad](docs/SECURITY_MODEL.md) · [Plan de desarrollo](docs/DEVELOPMENT_PLAN.md) · [Verificación](docs/VERIFICATION.md)

Norvel parte de una idea sencilla: cambiar de modelo de IA en la nube (Gemini, DeepSeek, Claude, OpenAI) o cambiar de teléfono nunca debería reiniciar la personalidad de tu compañero, borrar lo vivido juntos ni entregar tus recuerdos en texto plano a un servidor.

---

## Capturas de pantalla

| Chat continuo multimodelo | Archivo vivo en 4 secciones | Tarjetas episódicas bitemporales | IA gestionada y sync E2EE |
| :---: | :---: | :---: | :---: |
| ![Chat continuo multimodelo](docs/assets/screenshot-chat.png) | ![Archivo vivo en 4 secciones](docs/assets/screenshot-summary.png) | ![Tarjetas episódicas bitemporales](docs/assets/screenshot-memory.png) | ![IA gestionada y sync E2EE](docs/assets/screenshot-mine.png) |
| Hilo único que cambia a Gemini 2.5 Flash sin perder planes ni contexto. | Resumen en 4 bloques con medidores de ventana corta y memoria larga. | Tarjetas activas y sustituidas en SQLCipher local sin conflictos. | Selector de modelos, cuotas diarias/mensuales y bóveda E2EE sin texto plano. |

---

## ¿Por qué Norvel?

La mayoría de los compañeros de IA sufren tres compromisos estructurales:

- **Dependencia de modelo y deriva de personalidad**: cambiar de proveedor reinicia el tono, la complicidad y el contexto compartido.
- **Sesiones fragmentadas**: las conversaciones se dividen en hilos aislados en lugar de construir una relación continua.
- **Exposición en texto plano en servidor**: los proveedores almacenan prompts, recuerdos y líneas temporales personales en bases de datos y registros en la nube.

Norvel mantiene tu **bóveda local cifrada con SQLCipher** como única fuente de verdad, unifica toda interacción en un único hilo continuo (`CompanionDialogue`), modela explícitamente el tiempo mediante **tarjetas episódicas bitemporales** y trata la nube estrictamente como un **retransmisor de IA sin estado + almacenamiento de sincronización cifrado de conocimiento cero**.

---

## Arquitectura de un vistazo

```mermaid
flowchart LR
  subgraph Device["Bóveda en el dispositivo (Android · Kotlin y Jetpack Compose)"]
    UI["CompanionDialogue e interfaz RianStudio"]
    DB["SQLCipher 4.20 + Room v13 (persona_profile, companion_memory, episodes)"]
    Recall["EpisodeRecall (Tokenizador en 7 idiomas + TF-IDF + Decaimiento temporal)"]
    Crypto["SyncCrypto (Argon2id + AES-256-GCM AAD + Android Keystore)"]
    UI --> DB
    DB --> Recall
    DB --> Crypto
  end

  subgraph Server["Backend Rust sin estado (norvel-account · Axum)"]
    GW["AI Gateway gestionado (Stream SSE + Cuotas diarias/mensuales · Cero logs de prompts)"]
    Vault["Bóveda E2EE (PostgreSQL + Redis · Solo sal, nonce y texto cifrado)"]
  end

  subgraph LLMs["Modelos intercambiables en caliente"]
    Models["Gemini · DeepSeek · Claude · OpenAI · BYOK"]
  end

  UI -- "HTTPS / SSE (Prompts solo en RAM)" --> GW
  UI -. "BYOK directo opcional" .-> Models
  GW -- "Petición en streaming normalizada" --> Models
  Crypto -- "Texto cifrado opaco + Versión monótona" --> Vault
```

---

## Capacidades clave

- **Un compañero continuo entre distintos modelos**
  - Todas las conversaciones viven en un único hilo continuo (`CompanionDialogue`), preservando la identidad y el contexto incluso si cambias de proveedor o modelo en caliente.
- **Personalidad en 4 capas y memoria episódica bitemporal (`Room v13` + `SQLCipher 4.20`)**
  1. **Capa 1 · `persona_profile`**: personalidad base, vínculo en evolución y hasta 5 anclas de estilo multimodelo para evitar la deriva de tono.
  2. **Capa 2 · `companion_memory`**: resumen vivo en 4 secciones (*Sobre ti / Complicidad / Episodios y emociones compartidas / Compromisos actuales*) + turnos recientes con marca temporal.
  3. **Capa 3 · `episodes`**: tarjetas episódicas bitemporales estructuradas (`event_at`, `valid_from`, `superseded_at`, `status = active | superseded`, etiquetas de emoción y tema, importancia), destiladas automáticamente al comprimir o editables manualmente.
  4. **Recuperación híbrida local (`EpisodeRecall`)**: tokenizador local para 7 idiomas (NFKC Unicode, plegado de diacríticos latinos/`ß`, bigramas han/kana y tokenización hangul), puntuación TF sublineal e IDF suavizado, ponderación por importancia y decaimiento temporal exponencial para inyectar solo episodios activos relevantes dentro de presupuestos estrictos de bytes.
- **Bóveda de sincronización en la nube E2EE de conocimiento cero (`Argon2id` + `AES-256-GCM`)**
  - Tu frase de recuperación deriva en el propio dispositivo una clave de 256 bits mediante `Argon2id` (`argon2id-v1`).
  - Los registros (`persona_profile`, `companion_memory`, `episodes`, `memories`) se sellan con `AES-256-GCM` vinculando los metadatos de la entidad como AAD antes de salir del dispositivo.
  - El backend Rust sin estado (`server/account`, PostgreSQL + Redis) almacena **únicamente** sal, parámetros KDF, verificador de clave del cliente, números de versión monótonos, nonces y texto cifrado opaco, sin capacidad de descifrado en servidor y sin persistir ni registrar texto plano.
- **AI Gateway gestionado + BYOK opcional**
  - Proxy SSE en streaming (`norvel-account`) compatible con OpenAI y Anthropic, cuotas de tokens diarias/mensuales por usuario y `/metrics` para Prometheus: registra únicamente conteos de uso, nunca prompts ni respuestas.
- **Herramientas Android local-first y sistema de diseño RianStudio**
  - Envoltorio de claves en hardware con Android Keystore, interfaz Android en 7 idiomas (`English`, `简体中文`, `日本語`, `한국어`, `Español`, `Deutsch`, `Français`) con selector interno y soporte de idioma por app en Android 13+, reproducción TTS estrictamente sin conexión consciente del idioma, ASR sin conexión (`sherpa-onnx`; el modelo Zipformer incluido es actualmente para mandarín), preguntas visuales con cámara bajo consentimiento explícito, recordatorios locales y entrega auditada de borradores a calendario/correo externos. Diseñado con el **RianStudio Design System** (paleta `Warm Companion`) e iconos vectoriales Apache-2.0.

---

## Dónde puedes ayudar (Hoja de ruta e ideas de contribución)

Damos la bienvenida a colaboradores en Android, Rust, IA/recuperación local, criptografía y clientes multiplataforma:

| Área | Stack | Ideas de contribución de alto impacto |
| --- | --- | --- |
| **Memoria y recuperación local** | `Kotlin / AI` | Añadir embeddings locales + reordenamiento híbrido BM25 en `EpisodeRecall`, lematización morfológica sobre los 7 idiomas soportados y crear una interfaz visual de línea temporal / grafo de recuerdos. |
| **Proveedores LLM y AI Gateway** | `Rust / Kotlin` | Añadir soporte para Ollama y más endpoints compatibles con OpenAI en `norvel-account`, cabeceras de prompt caching y adaptadores de tool-use en streaming. |
| **Compañeros multiplataforma** | `Swift / JVM / Web` | Llevar `clients/ios`, `clients/macos`, Desktop JVM y `clients/web` (HPKE) a paridad funcional con la app principal Android `app.rianstudio.norvel`. |
| **Voz, visión y accesibilidad** | `Android / ONNX` | Integrar paquetes de voz offline multilingües para `sherpa-onnx` (ASR/TTS), ajustar VAD/wake-word y pulir TalkBack y diseños para tablets/plegables. |
| **Sincronización E2EE y seguridad** | `Rust / Crypto` | Construir una interfaz visual de resolución de conflictos multidispositivo, publicar vectores de prueba E2EE multiplataforma (`Argon2id` + `AES-256-GCM` AAD) y realizar auditorías de seguridad. |

---

## Estructura del repositorio

| Directorio | Descripción |
| --- | --- |
| `android/ai-device` | App principal de Android (`app.rianstudio.norvel`) con Kotlin, Jetpack Compose y Room + SQLCipher |
| `android/rian-theme` | Tokens compartidos de RianStudio Material 3 Expressive, tipografía Roboto Flex e iconos Apache-2.0 |
| `android/shared-ui` | Navegación adaptativa, renderizador Markdown y componentes compartidos de Jetpack Compose |
| `android/account` | Interfaz unificada de chat, inicio de sesión/autoservicio y persistencia de sesión en Keystore |
| `server/account` | Backend Rust sin estado (`norvel-account`): Axum, SQLx PostgreSQL, Redis, AI Gateway y bóveda E2EE |
| `server/relay` | Retransmisor Rust TLS de extremo a extremo opcional (`norvel-relay`) para modo compañero entre pares |
| `clients/*` | Clientes multiplataforma (Android, Desktop JVM, iOS, macOS, Web HPKE) y módulos compartidos |
| `protocols/` | Especificaciones de intercambio firmado, emparejamiento, memoria y retransmisión (`MEMORY_V1.md`, `PAIRING_V1.md`, `RELAY_V1.md`) |
| `docs/` | Visión, PRD, arquitectura, límites de seguridad, hoja de ruta y ADRs |

---

## Inicio rápido

### 1. Servidor Rust de cuentas, AI Gateway y sincronización E2EE

```sh
cd server
cargo clippy --workspace --all-targets --offline -- -D warnings
cargo test --workspace --offline
cargo build --workspace --release --package norvel-account
```

Para desplegar con Docker Compose (`PostgreSQL 17` + `Redis 7` + `norvel-account`), consulta [server/account/README.md](server/account/README.md) y [server/account/compose.yaml](server/account/compose.yaml).

### 2. App Android (`app.rianstudio.norvel`)

Ejecuta pruebas unitarias, APK debug/release (con R8) y Android Lint (requiere Android SDK configurado en `local.properties` o `ANDROID_HOME`):

```sh
android/ai-device/gradlew -p android/ai-device \
  -PnorvelAccountOrigin=https://accounts.example.com \
  :app:testDebugUnitTest :client:testDebugUnitTest :app:lintDebug
android/ai-device/gradlew -p android/ai-device :app:assembleRelease
```

---

## Compromisos de seguridad y privacidad

- Los prompts, respuestas de chat, perfiles de personalidad, tarjetas episódicas y notas en texto plano **nunca** se guardan en PostgreSQL ni Redis ni se escriben en logs del servidor.
- En la app de producción no se utiliza `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, root, ADB, Shizuku ni servicios de accesibilidad para eludir restricciones del sistema.
- El micrófono y la cámara permanecen apagados salvo activación explícita del usuario con indicadores visibles.
- Los efectos secundarios externos (borradores de correo/calendario, creación de notas, recordatorios) requieren aprobación determinista del usuario; la salida del modelo no tiene autoridad sobre herramientas.

---

## Contribuir

Issues, Discussions, propuestas de arquitectura, reportes de errores y Pull Requests son bienvenidos.

Antes de enviar un PR, respeta estas tres invariantes arquitectónicas no negociables:

1. **Cero texto plano en el servidor**: nunca persistas ni registres prompts, respuestas, perfiles de personalidad, tarjetas episódicas o notas en texto plano dentro de las bases de datos o logs de `server/account`.
2. **Solo APIs oficiales compatibles con Google Play**: no introduzcas root, ADB, Shizuku, automatización con servicios de accesibilidad ni permisos restringidos como `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` en `app.rianstudio.norvel`.
3. **Consentimiento explícito y límites deterministas de herramientas**: mantén micrófono y cámara apagados por defecto con indicador visible y enruta las acciones con efectos secundarios a través de aprobaciones deterministas, nunca por salida directa del modelo.

Ejecuta las suites de verificación antes de abrir un PR (`cargo test --workspace --offline`, pruebas unitarias y Lint de Android, y pruebas Swift cuando aplique). Los pasos completos de verificación y detalles de migración están documentados en [docs/VERIFICATION.md](docs/VERIFICATION.md).

---

## Licencia y atribución

Licenciado bajo **Apache License, Version 2.0** — consulta [LICENSE](LICENSE) y [NOTICE](NOTICE).

Se permite el uso comercial, la modificación y la distribución siempre que conserves los avisos de copyright y la atribución incluida en `NOTICE`. Los nombres y emblemas de marca `Norvel` y `RianStudio` siguen siendo marcas registradas de **RianStudio**.
