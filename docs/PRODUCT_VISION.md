# Product Vision

Product baseline updated 2026-12-06 (commercial transition baseline; see [M1 Commercial Transition Decision](decisions/M1-COMMERCIAL-TRANSITION.md)). Historical technology stacks and earlier schedules are superseded by this baseline.

## Positioning

Norvel is a personal digital companion built for all-day companionship and lightweight life workflows. The first commercial release targets the overseas Google Play market: users install a single app on their primary Android phone to chat out of the box, remember important commitments, set review reminders, organize drafts, and safely hand off calendar events and emails. Models are backend-hosted with seamless switching (while preserving an advanced bring-your-own-key option), shared history and memories are stored encrypted locally on-device, and M3 will enable seamless device migration and cross-device continuity through end-to-end encrypted cloud sync keyed by a user-held recovery passphrase. The original dedicated spare-phone/dock mode remains available as an optional advanced companion form factor.

Each user interacts with a single Norvel. Work and personal life happen within one continuous conversation. She maintains a shared history inside the user's encrypted database and remembers revised decisions; opening the chat resumes right where things left off without requiring the user to manage memory cards.

In the morning, you look at a tricky email together and agree to revisit it in the afternoon. During the day, you share relevant web pages or videos with her. In the afternoon, she reminds you as agreed, ready to help draft a reply or simply listen to why it has been weighing on you. When you return in the evening, she picks up the same thread and respects your decision if you change your mind, postpone, or drop it. Work, daily life, and emotional companionship all unfold within one relationship. [A Day in v1](DEVELOPMENT_PLAN.md#a-day-with-norvel)

Long term, with user authorization, she will read web pages, emails, and videos, and—as hardware matures—perceive and interact with the physical environment. Version 1 validates companionship first using text materials explicitly provided by the user. All-day availability is measured through full-day physical-device logs tracking reachable time, interruptions, and recovery.

## Established Principles

1. Local-first encrypted storage + zero-knowledge end-to-end encrypted cloud sync (M3). Each device stores identity, dialogue state, memories, and tasks encrypted in a local SQLCipher database; cloud sync stores only ciphertext blobs encrypted client-side with the user's recovery key plus minimal version metadata, leaving the server with zero decryption capability. A dedicated spare phone or self-hosted node remains an optional advanced companion mode rather than a prerequisite for new users.
2. Clients may hold short-lived or locally encrypted caches to support offline viewing and sync, but authenticated encrypted state and version conflict checks remain authoritative—never falling back to a plaintext online database.
3. Inference for commercial users provides managed model access (M2, metered by quota/subscription with strict prohibition against persisting plaintext conversations or memories on the server), while retaining an advanced bring-your-own-key (BYOK) option.
4. External edits and side-effecting actions (such as writing memories, setting reminders, or opening calendar/email drafts) still require user preview and confirmation in the UI.
5. The standard edition targets official Google Play distribution, bounded by official APIs, removing restricted battery-optimization exemption prompts and any root requirement.
6. Advanced is installed and distributed independently and may extend advanced adapters, but must be separately authorized, revocable, and auditable; advanced capabilities are not a prerequisite for the standard edition or commercial MVP.
7. The commercial MVP prioritizes validating retention and paid conversion on a single Android app; iOS and Web follow after v1 commercial metrics are proven.
8. Voice and vision capabilities retain explicit-trigger principles: the microphone is used on demand, and the camera is explicitly opened per session and stoppable at any time.

## Product Trade-offs

Prove trustworthy identity, durable memory, and secure access before expanding into natural voice, vision, and task automation. Early Web prototypes verified the communication link, while the current dual-Android setup validates the product experience. Build user-confirmed explicit memories before tackling automated extraction and conflict resolution; model guesses must never become long-term facts automatically.

We do not promise unbounded background survival, arbitrary control over other apps, automated payments, covert ambient capture, or day-one parity across all platforms. Advanced must never serve as a channel to bypass authorization.

## Success Signals

When a user returns hours later, they can pick up the morning's thread without repeating the backstory; commitments stick, and changing one's mind takes effect properly. Users can explain where their memories live, what data left the device, which clients are authorized, and how to turn off capture or revoke access. Progress at each stage is measured by reproducible verification records, with schedules estimated only after device validation and engineering capacity are confirmed.
