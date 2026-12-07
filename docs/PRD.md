# Product Requirements Document

Status: Phase 0 is closed. P0-06 completed full A01-A11 acceptance on the Android test phone and desktop Chrome. [P0-06 Verification](VERIFICATION.md)

## Users and Scenarios

A single owner uses a spare Android phone as the AI Device and installs a standalone client on their daily Android phone. Both ends sign in to the same Norvel account, select the target device, and save or query personal memories. During market validation, dialogue, home voice, and controlled tasks are all scoped to the two Android endpoints. Device hosts and clients for other platforms are deferred until market validation completes. Shared households, multi-user isolation, and multiple primary nodes are out of scope for Phase 0.

The daily entry point is a single continuous conversation. State something in the morning, amend it from the same entry point in the afternoon, and follow up in the evening. Users can review recent turns from the tablet or disable cloud dialogue on the host. Older turns are compacted into a summary only, which may omit minor details. Email, calendar, and reminders still require separate action-level authorizations.

## Requirement Priorities

| ID | Requirement | Phase |
| --- | --- | --- |
| R01 | First-time identity initialization remaining consistent across launches | 0 |
| R02 | Locally encrypted memory write, read, and delete with traceable source | 0 |
| R03 | One-time pairing, device-side confirmation, authorization, and revocation | 0 |
| R04 | Minimal Web UI: connect, save, read, delete, and error states | 0 |
| R05 | Persistence across restarts, offline indicators, idempotent retries | 0 |
| R06 | Stable persona, text dialogue, optional models, memory confirmation & amendment | 1 |
| R07 | Encrypted export, optional cloud backup, independent recovery key & restore drill | 1 |
| R08 | Android client signs in via central server, selects Android device, and accesses memories | 2 |
| R09 | Real-time voice, optional wake word, explicit visual sessions | 3 |
| R10 | Approved external tools and proactive reminders | 4 |
| R11 | Standalone Advanced distribution and isolated adapters | 5 |

## Current Product Login Flow

The central server authenticates Norvel accounts. The device registers itself, and clients list only devices belonging to that account—eliminating manual IP entry, certificate import, or pairing codes. Registration status and live online presence are displayed separately in the device list. Same-account clients can read, write, and delete memories on the selected device by default. Tool actions still obey individual approval rules. The historical Phase 0 pairing flow is retained for technical regression.

## Phase 0 User Flow

1. The owner manually initiates initialization on the Android device, generating identity and device keys and creating the encrypted database.
2. The device opens a short-lived, one-time pairing window. After Web connects, both sides compare device info and the Android side confirms client authorization.
3. Web enters "I prefer unsweetened coffee" and explicitly clicks save; the device commits the transaction and returns `memory_id` and `revision`.
4. Web queries and displays the memory's content, source, and timestamp. Force-closing and restarting the Android app and reconnecting still returns the same `device_id` and record.
5. The user can delete the memory; once Web authorization is revoked on Android, existing connections and new requests are rejected.

## Phase 0 Integration Acceptance

| ID | Action | Required Observable Outcome |
| --- | --- | --- |
| A01 | Clean install, initialize, restart app | Identity is generated only once and does not change across normal restarts |
| A02 | Secure pairing between recorded physical device and desktop browser | Pairing requires device confirmation; expired, reused, and wrong pairing data fail |
| A03 | Save sample text, query, restart and re-query | Confirmed only after device persistence; returns the same ID, content, and revision |
| A04 | Submit the same `request_id` twice | Only one record is created; returns the identical result |
| A05 | Unpaired, wrong credentials, or active connection during revocation | Reads/writes rejected; revocation immediately closes sessions and blocks reconnection |
| A06 | Network drop and device service stop | Client shows offline; unconfirmed mutations marked pending, never falsely reported as succeeded |
| A07 | Simulated commit failure, unavailable key, wrong decryption key | No success response, no plaintext downgrade, no silent database recreation |
| A08 | Inspect test database, auxiliary files, logs, and browser storage | Database unreadable without key; zero business plaintext leaks; Web does not persist memories |
| A09 | Delete record, re-query, restart and re-query | Record no longer returned; derived indexes cleaned; no claim of physical flash erasure |
| A10 | Unknown protocol version, unauthorized op, oversized payload | Structured rejection; service remains operational |
| A11 | No model, cloud account, or sensor permissions configured | Closed loop above still holds with zero external model or cloud requests |

Verification data uses synthetic samples only. Beyond string scanning, A08 requires verifying database encryption configuration, WAL/temp file behavior, and wrong-key tests; absence of plaintext in grep alone does not prove security.

## Scope and Experience

Phase 0 covers LAN only, single device, single owner, and one Web client launched manually in the foreground. Text responses are deterministic receipts; LLMs, Agent Runtimes, background daemons, cloud backups, external accounts, and sensors are not required.

States must at least distinguish unpaired, awaiting device confirmation, connected, offline, revoked, and key unavailable. Failures must never lose or fabricate success states; retries reuse `request_id`, and uncertain outcomes query state first.

P1-01 covers R06 persona and cancellable text dialogue. The device owner in the Android debug build can opt in to DeepSeek, inspect outbound scope before sending, stop generation at any time, or disable and clear the session. [P1-01 Verification](VERIFICATION.md)

P1-02 allows the owner to generate local drafts from their own messages and edit or cancel before confirming write. From the device home screen, the owner can also enter "Manage Memories" to inspect source and revision and amend or cancel entries individually. Amendments preserve `memory_id` and original source, reporting success only after commit. [P1-02 Verification](VERIFICATION.md)

P1-03 allows the owner to search records in "Manage Memories" by literal substring in content. Search covers single-character and two-character CJK queries as well as mixed English, case-insensitive for ASCII letters. Results show original source and revision, with pagination, amendment, and filter clearing. Same-account Android clients can search in the device memory list and open matches to inspect source and revision. [P1-03 Verification](VERIFICATION.md)

P1-04 allows the owner to export an encrypted memory snapshot from the Android device. The app generates a separate recovery key per backup, stored separately from the file by the user. The restore drill verifies original content, source, timestamp, and revision in a temporary isolated database and displays snapshot time and read-back counts. The original device retains the authoritative database. [P1-04 Verification](VERIFICATION.md)

P2-01 provides a standalone Android native client. After verifying the device certificate fingerprint and pairing digits, the device owner approves access; the client shows real `device_id`, granted scopes, and connection status. [P2-01 Decision](decisions/P2-01.md)

P2-02 allows the native client to page through memories after the device grants `memory:read` and open details to inspect source, update time, and revision. [P2-02 Decision](decisions/P2-02.md)

P2-03 allows the native client to write or confirm-delete memories with matching permissions. The client displays mutation outcomes after receiving the device receipt, or prompts to confirm with the original request or inspect device records if the receipt is missing. [P2-03 Decision](decisions/P2-03.md)

P2-05 provides the macOS debug native client, allowing users to verify the device certificate and pairing digits and view device status, paged memories, and sources once approved. Revocation, offline state, and backgrounding clear the client session and loaded content. [P2-05 Decision](decisions/P2-05.md)

P2-06 adds device-authorized explicit writes and delete confirmations on macOS. When receipts do not arrive, users can retry the original request in the current session or inspect the device first after re-pairing. [P2-06 Decision](decisions/P2-06.md)

P2-07 provides pairing, device status, and read-only memory access in the iOS debug client. Leaf certificates are imported via the system Files picker, with authorization completed by the device owner. [P2-07 Decision](decisions/P2-07.md)

P2-08 adds iOS authorized writes, delete confirmation, and receipt recovery. Users see mutation results upon receiving the device receipt and can retry the original request or check the original device after interruptions. [P2-08 Decision](decisions/P2-08.md)

P2-09 provides pairing, device status, and read-only memory access in the Linux desktop debug build. Users verify the leaf certificate fingerprint and pairing digits before viewing data per granted scopes. [P2-09 Decision](decisions/P2-09.md)

P2-10 provides a Windows desktop debug build for pairing, status, and read-only memory access. Users extract the portable distribution and launch via the batch script. [P2-10 Decision](decisions/P2-10.md)

P2-11 adds authorized writes, in-detail delete confirmation, and receipt verification for Linux and Windows. Original requests can be retried within the session; after restart, the original device must be checked. [P2-11 Decision](decisions/P2-11.md)

Subsequent voice listening and capture indicators remain continuously visible with one-tap stop. Visual sessions require separate authorization and close the camera immediately on stop, timeout, or exit. All platforms degrade gracefully and explain limitations when permissions change.

## Non-Functional Requirements

Plaintext credentials and personal content must never enter logs; requests enforce size, rate, and timeout bounds; storage operations enforce transactions, versioning, and migration policies; errors must be explainable. Performance, power draw, and background availability are measured on named devices and environments—never promised via untested SLAs.
