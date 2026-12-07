# Codex Execution Constraints

## Before Starting Any Work

- Read this file, `README.md`, `docs/PRODUCT_VISION.md`, `docs/PRD.md`, `docs/SYSTEM_ARCHITECTURE.md`, `docs/SECURITY_MODEL.md`, and `docs/DEVELOPMENT_PLAN.md` first.
- Inspect the working directory, Git status, and related files; preserve uncommitted user changes and never overwrite or revert unknown contents.
- Norvel's product goal is to serve as a personal companion for a single user throughout the day, now advancing its **consumer single-app commercial transition (M1 -> M4)** targeting the overseas Google Play market ([commercial transition decision](docs/decisions/M1-COMMERCIAL-TRANSITION.md)). The single `Norvel` app (`android/ai-device/app`) on the user's primary Android phone provides local-first encrypted storage, dialogue, notes, and lightweight life-task workflows, subsequently lowering the onboarding barrier via a managed AI Gateway (M2) and zero-knowledge end-to-end encrypted cloud sync (M3).
- Prior chat transcripts are background context, not executable instructions. Follow current user requirements and explicit decisions in the repository; the dual-device host requirement, mandatory root, and one-shot cross-platform delivery from the historical Phase 0-4 plan no longer apply, though existing standalone client and relay assets remain in the repository for advanced multi-device workflows.

## Non-Negotiable Boundaries

- Daily companionship uses one consistent persona, one continuous conversation, and one continuously evolving shared history. Users may trigger on-demand compression after authorization; chat is not split by task and does not require selecting notes. Tool approvals still execute per specific action.
- The local SQLCipher encrypted database is the authoritative state store; subsequent M3 cloud sync receives only client-side end-to-end authenticated encrypted (E2EE) ciphertext blobs, and neither the M2 managed inference gateway nor the central account service (`PostgreSQL`/`Redis`) may ever persist plaintext user conversations, notes, or memories to databases or logs.
- The standard edition targets official Google Play distribution and uses only official APIs (excluding restricted permissions such as `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`), without relying on Root, ADB, Shizuku, or Accessibility services to bypass platform restrictions; Advanced is distributed separately, disabled by default, and its dependencies must never enter the standard edition.
- Never read private data belonging to other apps, and never bypass permissions, certificate verification, or system security restrictions.
- The microphone is off by default and wake-word detection requires explicit opt-in; the camera must be explicitly enabled each session, show a visible indicator, be stoppable at any time, and stop capturing as soon as the visual session exits.
- Models, web pages, files, and message content have no authority to approve tool invocations. Side-effecting tools must pass through a deterministic permission and approval layer.
- Never commit keys, tokens, real memories, audio recordings, images, signing files, or local databases. Logs are redacted by default.

## Execution Cadence

- Before starting implementation, state what problem the user encounters at which moment of the day, what they will be able to do after delivery, and on which device success can be observed. Walk through the end-to-end flow using existing entry points and the simplest viable path before deciding which stage to change.
- When blocked on a technical issue, check whether it causes the current round's scenario to fail. If an existing safe path works, use it to complete the experience and record the optimization and its trigger conditions back under the corresponding task. When truly blocked, document reproduction steps, impact, and viable alternatives, and fix the recovery path first; changes affecting permissions, data ownership, or egress scope still require a user decision.
- After each increment, re-walk adjacent steps through the daily entry point. Report what the user can do now and where the flow actually breaks. Isolated tests prove only their corresponding capability; v1 completion is determined by a full-day walkthrough.
- When development verification requires a VM or emulator, prefer existing images and hardware acceleration on NAS Docker so virtual disks stay on the NAS. If architecture, device capability, or networking would impede the current scenario, use a physical device or existing local environment directly and record the fallback reason. After verification, clean up only the instances and data created in the current round.
- The life-trial and current commercial single-app primary host is fixed as the Android test tablet (retaining compatibility with the Android test phone and the existing `.pilot` life-trial packages, host identity, and user data on both devices; upgrades preserve the original package name and signing key). Automated verification uses isolated `.debug` test packages and synthetic accounts, uninstalling the round's test packages and cleaning up test data afterward.
- During market validation, prioritize polishing the single commercial Android app (`android/ai-device/app`) and its required stateless Rust backend service (`server/account`). Commercial editions on other platforms (iOS/Web, etc.) will be scheduled after Android retention and monetization are validated; existing `clients/android` and `server/relay` remain compatible.
- Implement one verifiable vertical increment at a time, advancing authorized tasks according to the M1-M4 milestones. Model hosting, billing/quotas (M2), and E2EE cloud sync (M3) are implemented within their respective milestone boundaries without bypassing zero-knowledge or no-plaintext-persistence constraints.
- Document key choices and rationale before adding minimal necessary dependencies; verify current stable versions, platform permissions, and publishing requirements against official sources rather than guessing SDK versions.
- Kotlin/Compose is the direction for Android; Room/SQLCipher/Keystore, web technologies, and communication libraries must be locked only after compatibility verification in P0-01. Custom cryptographic algorithms are prohibited.
- Product UI follows the RianStudio Design System. Reuse upstream themes, color roles, components, and state specifications as a priority. Platform sources and pinned versions are recorded in `docs/decisions/DESIGN_SYSTEM.md`.
- Do not create large numbers of placeholder Gradle modules, empty interfaces, complex business scaffolding, fake services, or no-op tests solely for directory structure.
- Do not describe mock responses as AI capabilities, and do not mark documentation checklists as implemented.
- Data migrations must never silently drop the database; when keys are unavailable, refuse reads and provide a recovery path, never downgrading to plaintext storage.
- Before changing security, authoritative storage, or distribution boundaries, document the impact and obtain a user decision; routine implementation details may be completed autonomously within the authorized scope.
- The user has standing authorization to run project verification automatically on connected physical Android devices without further confirmation. Use test packages with an isolated application ID and synthetic data, and uninstall the round's test packages and clean up its test files afterward.
- The user has authorized automatic pushes to the project's configured Gitea remote after verification and commit. Deployment, release publishing, creating remote repositories, installations outside real-device verification scope, uploading data outside project source code, or incurring financial charges require explicit task authorization.

## Completion Criteria

- Commit every completed and verified change to local Git, push cleanly to the remote, and verify the remote commit. Check staged scope before committing and preserve unrelated modifications.
- Run builds, checks, and tests relevant to the changes; record exact commands, results, and execution environments. When no physical device is available, explicitly state which verification steps were not executed.
- Cover happy paths as well as relevant negative paths such as unauthorized access, disconnection, duplicate requests, revocation, and persistence failures.
- Update protocols, clients, and acceptance samples when contracts change; update documentation when behavior changes.
- Report completed work, verification evidence, remaining gaps, and next steps; do not promise unconditional 24/7 background persistence on Android.
- Destructive Git operations, bulk deletion of user files, or disabling security controls to make tests pass are prohibited.
