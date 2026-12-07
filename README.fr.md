# Norvel

[![CI](https://github.com/RianStudio/norvel/actions/workflows/ci.yml/badge.svg)](https://github.com/RianStudio/norvel/actions/workflows/ci.yml)
[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
![Android: Kotlin + Jetpack Compose](https://img.shields.io/badge/Android-Kotlin%20%2B%20Compose-3DDC84.svg)
![Backend: Rust + Axum](https://img.shields.io/badge/Backend-Rust%20%2B%20Axum-DEA584.svg)
![Privacy: Zero-Knowledge E2EE](https://img.shields.io/badge/Privacy-Zero--Knowledge%20E2EE-111111.svg)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg)](#contribuer)

**Un compagnon IA local-first et à divulgation nulle de connaissance, doté d'une continuité de personnalité multi-modèles et d'une mémoire épisodique bitemporelle.**

[English](README.md) · [简体中文](README.zh-CN.md) · [日本語](README.ja.md) · [한국어](README.ko.md) · [Español](README.es.md) · [Deutsch](README.de.md) · **Français**

[Architecture](docs/SYSTEM_ARCHITECTURE.md) · [Modèle de sécurité](docs/SECURITY_MODEL.md) · [Plan de développement](docs/DEVELOPMENT_PLAN.md) · [Vérification](docs/VERIFICATION.md)

Norvel repose sur une idée simple : changer de modèle d'IA dans le cloud (Gemini, DeepSeek, Claude, OpenAI) ou changer de téléphone ne devrait jamais réinitialiser la personnalité de votre compagnon, effacer votre vécu commun ni livrer vos souvenirs en clair à un serveur.

---

## Captures d'écran

| Discussion continue multi-modèles | Archive vivante en 4 volets | Fiches épisodiques bitemporelles | IA gérée & sync E2EE |
| :---: | :---: | :---: | :---: |
| ![Discussion continue multi-modèles](docs/assets/screenshot-chat.png) | ![Archive vivante en 4 volets](docs/assets/screenshot-summary.png) | ![Fiches épisodiques bitemporelles](docs/assets/screenshot-memory.png) | ![IA gérée & sync E2EE](docs/assets/screenshot-mine.png) |
| Fil unique basculant vers Gemini 2.5 Flash tout en gardant vos plans. | Synthèse en 4 sections avec jauges de mémoire à court et long terme. | Fiches actives et remplacées gérées localement dans SQLCipher. | Changement de modèle, quotas jour/mois et statut du coffre E2EE. |

---

## Pourquoi Norvel ?

La plupart des compagnons IA souffrent de trois compromis structurels :

- **Verrouillage modèle & dérive de personnalité** : changer de fournisseur réinitialise le ton, la complicité et le contexte partagé.
- **Sessions fragmentées** : les échanges sont découpés en fils isolés plutôt que de nourrir une relation continue.
- **Exposition en clair côté serveur** : les plateformes conservent prompts, souvenirs et historiques personnels en clair dans leurs bases et journaux.

Norvel fait de votre **coffre local chiffré par SQLCipher** l'unique source de vérité, unifie chaque échange dans un fil continu unique (`CompanionDialogue`), modélise explicitement le temps via des **fiches épisodiques bitemporelles** et réduit le cloud au rôle strict de **relais IA sans état + coffre de synchronisation chiffré à connaissance nulle**.

---

## Architecture en un coup d'œil

```mermaid
flowchart LR
  subgraph Device["Coffre sur l'appareil (Android · Kotlin & Jetpack Compose)"]
    UI["CompanionDialogue & Interface RianStudio"]
    DB["SQLCipher 4.20 + Room v13 (persona_profile, companion_memory, episodes)"]
    Recall["EpisodeRecall (Tokeniseur 7 langues + TF-IDF + Décroissance temporelle)"]
    Crypto["SyncCrypto (Argon2id + AES-256-GCM AAD + Android Keystore)"]
    UI --> DB
    DB --> Recall
    DB --> Crypto
  end

  subgraph Server["Backend Rust sans état (norvel-account · Axum)"]
    GW["AI Gateway géré (Flux SSE + Quotas jour/mois · Zéro log de prompt)"]
    Vault["Coffre E2EE (PostgreSQL + Redis · Sel, nonce et texte chiffré uniquement)"]
  end

  subgraph LLMs["Modèles interchangeables à chaud"]
    Models["Gemini · DeepSeek · Claude · OpenAI · BYOK"]
  end

  UI -- "HTTPS / SSE (Prompts en RAM uniquement)" --> GW
  UI -. "BYOK direct optionnel" .-> Models
  GW -- "Requête streaming normalisée" --> Models
  Crypto -- "Chiffre opaque + Version monotone" --> Vault
```

---

## Capacités clés

- **Un compagnon continu à travers les modèles**
  - Toutes les conversations résident dans un fil unique et continu (`CompanionDialogue`), préservant identité et contexte même lors d'un changement de fournisseur ou de modèle à chaud.
- **Personnalité en 4 couches & mémoire épisodique bitemporelle (`Room v13` + `SQLCipher 4.20`)**
  1. **Couche 1 · `persona_profile`** : personnalité fondamentale, complicité évolutive et jusqu'à 5 ancres de style inter-modèles pour prévenir toute dérive de ton.
  2. **Couche 2 · `companion_memory`** : synthèse vivante en 4 volets (*À propos de vous / Complicité / Épisodes & émotions partagés / Engagements actuels*) + tours récents horodatés.
  3. **Couche 3 · `episodes`** : fiches épisodiques bitemporelles structurées (`event_at`, `valid_from`, `superseded_at`, `status = active | superseded`, étiquettes d'émotion et de thème, importance), extraites lors de la compression ou gérées manuellement.
  4. **Rappel hybride local (`EpisodeRecall`)** : tokeniseur embarqué en 7 langues (Unicode NFKC, normalisation des diacritiques latins/`ß`, bigrammes han/kana et segmentation hangul), score TF sous-linéaire et IDF lissé, pondération d'importance et décroissance temporelle exponentielle, n'injectant que les épisodes actifs pertinents sous contrainte stricte d'octets.
- **Coffre cloud E2EE à connaissance nulle (`Argon2id` + `AES-256-GCM`)**
  - Votre phrase de récupération dérive côté client une clé de coffre 256 bits via `Argon2id` (`argon2id-v1`).
  - Les enregistrements (`persona_profile`, `companion_memory`, `episodes`, `memories`) sont scellés par `AES-256-GCM` en liant les métadonnées d'entité comme AAD avant de quitter l'appareil.
  - Le backend Rust sans état (`server/account`, PostgreSQL + Redis) ne stocke **que** sel, paramètres KDF, vérificateur de clé client, numéros de version monotones, nonces et texte chiffré opaque — sans aucune capacité de déchiffrement serveur ni stockage ou journalisation en clair.
- **AI Gateway géré + BYOK optionnel**
  - Proxy SSE streaming (`norvel-account`) normalisant les flux OpenAI-compatibles et Anthropic avec quotas de jetons quotidiens/mensuels par utilisateur et `/metrics` Prometheus — enregistrant uniquement des compteurs d'usage, jamais prompts ni réponses.
- **Outils Android local-first & Design System RianStudio**
  - Enveloppement matériel des clés via Android Keystore, interface Android en 7 langues (`English`, `简体中文`, `日本語`, `한국어`, `Español`, `Deutsch`, `Français`) avec sélecteur de langue intégré et langue par application Android 13+, synthèse vocale strictement hors ligne sensible à la langue, reconnaissance vocale hors ligne (`sherpa-onnx` ; le modèle Zipformer fourni est actuellement en mandarin), questions visuelles par caméra sous consentement explicite, rappels locaux et transfert audité de brouillons vers agenda/e-mail externes. Conçu avec le **RianStudio Design System** (palette `Warm Companion`) et des icônes vectorielles Apache-2.0.

---

## Où vous pouvez aider (Feuille de route & pistes de contribution)

Les contributions sont les bienvenues en Android, Rust, IA/recherche locale, cryptographie et clients multiplateformes :

| Domaine | Stack | Pistes de contribution à fort impact |
| --- | --- | --- |
| **Mémoire & recherche locale** | `Kotlin / AI` | Ajouter des embeddings locaux + re-classement hybride BM25 dans `EpisodeRecall`, lemmatisation morphologique sur les 7 langues supportées et création d'une vue chronologique / graphe mémoire. |
| **Fournisseurs LLM & AI Gateway** | `Rust / Kotlin` | Ajouter Ollama et d'autres endpoints compatibles OpenAI dans `norvel-account`, prise en charge du prompt caching et adaptateurs d'appels d'outils en streaming. |
| **Compagnons multiplateformes** | `Swift / JVM / Web` | Aligner `clients/ios`, `clients/macos`, Desktop JVM et `clients/web` (HPKE) sur les fonctionnalités de l'app Android `app.rianstudio.norvel`. |
| **Voix, vision & accessibilité** | `Android / ONNX` | Intégrer des packs vocaux hors ligne multilingues `sherpa-onnx` (ASR/TTS), affiner le VAD / mot-clé d'éveil et peaufiner TalkBack et les mises en page tablette/pliable. |
| **Sync E2EE & sécurité** | `Rust / Crypto` | Concevoir une interface de résolution de conflits multi-appareils, publier des vecteurs de test E2EE multiplateformes (`Argon2id` + `AES-256-GCM` AAD) et mener des audits de sécurité indépendants. |

---

## Organisation du dépôt

| Répertoire | Description |
| --- | --- |
| `android/ai-device` | Application Android principale (`app.rianstudio.norvel`) en Kotlin, Jetpack Compose, Room + SQLCipher |
| `android/rian-theme` | Jetons de thème partagés RianStudio Material 3 Expressive, typographie Roboto Flex & icônes Apache-2.0 |
| `android/shared-ui` | Navigation adaptative, moteur Markdown & composants Jetpack Compose partagés |
| `android/account` | Interface unifiée de chat compagnon, connexion/libre-service & persistance de session Keystore |
| `server/account` | Backend Rust sans état (`norvel-account`) : Axum, SQLx PostgreSQL, Redis, AI Gateway & coffre E2EE |
| `server/relay` | Relais Rust TLS de bout en bout optionnel (`norvel-relay`) pour le mode compagnon pair-à-pair |
| `clients/*` | Clients multiplateformes (Android, Desktop JVM, iOS, macOS, Web HPKE) & modules partagés |
| `protocols/` | Spécifications d'échange signé, appairage, mémoire & relais (`MEMORY_V1.md`, `PAIRING_V1.md`, `RELAY_V1.md`) |
| `docs/` | Vision, PRD, architecture, frontières de sécurité, feuille de route & ADRs |

---

## Démarrage rapide

### 1. Serveur Rust de comptes, AI Gateway & synchronisation E2EE

```sh
cd server
cargo clippy --workspace --all-targets --offline -- -D warnings
cargo test --workspace --offline
cargo build --workspace --release --package norvel-account
```

Pour le déploiement Docker Compose (`PostgreSQL 17` + `Redis 7` + `norvel-account`), consultez [server/account/README.md](server/account/README.md) et [server/account/compose.yaml](server/account/compose.yaml).

### 2. Application Android (`app.rianstudio.norvel`)

Exécutez les tests unitaires, APK debug/release (minifiés par R8) et Android Lint (nécessite le SDK Android via `local.properties` ou `ANDROID_HOME`) :

```sh
android/ai-device/gradlew -p android/ai-device \
  -PnorvelAccountOrigin=https://accounts.example.com \
  :app:testDebugUnitTest :client:testDebugUnitTest :app:lintDebug
android/ai-device/gradlew -p android/ai-device :app:assembleRelease
```

---

## Engagements de sécurité et de confidentialité

- Les prompts, réponses de discussion, profils de personnalité, fiches épisodiques et notes en clair ne sont **jamais** stockés dans PostgreSQL ou Redis ni écrits dans les journaux serveur.
- L'application de production n'utilise ni `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, ni root, ADB, Shizuku ou contournements via services d'accessibilité.
- Le microphone et la caméra restent désactivés sauf action explicite de l'utilisateur accompagnée d'un indicateur visible.
- Les effets de bord externes (brouillons e-mail/agenda, création de notes, rappels) exigent une approbation déterministe de l'utilisateur ; les sorties du modèle n'ont aucune autorité d'outil.

---

## Contribuer

Issues, Discussions, propositions d'architecture, rapports de bugs et Pull Requests sont chaleureusement accueillis.

Avant de soumettre une PR, merci de préserver ces trois invariants architecturaux non négociables :

1. **Zéro texte clair côté serveur** : ne persistez et ne journalisez jamais de prompts, réponses, profils, fiches épisodiques ou notes en clair dans les bases ou logs de `server/account`.
2. **Uniquement des API officielles conformes à Google Play** : n'introduisez ni root, ADB, Shizuku, automatisation d'accessibilité ni permissions restreintes telles que `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` dans `app.rianstudio.norvel`.
3. **Consentement explicite & frontières d'outils déterministes** : gardez micro et caméra coupés par défaut avec indicateur visible, et faites passer toute action à effet de bord par des validations déterministes plutôt que par la sortie brute du modèle.

Exécutez les suites de vérification avant d'ouvrir une PR (`cargo test --workspace --offline`, tests unitaires & Lint Android, et tests Swift le cas échéant). Les étapes complètes de vérification et de migration sont documentées dans [docs/VERIFICATION.md](docs/VERIFICATION.md).

---

## Licence et attribution

Distribué sous licence **Apache License, Version 2.0** — voir [LICENSE](LICENSE) et [NOTICE](NOTICE).

L'utilisation commerciale, la modification et la redistribution sont autorisées sous réserve de conserver les mentions de droit d'auteur et l'attribution figurant dans `NOTICE`. Les noms et emblèmes de marque `Norvel` et `RianStudio` restent des marques déposées de **RianStudio**.
