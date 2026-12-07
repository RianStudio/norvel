# Communication Protocol Plan

The Phase 0 development protocol covers [Pairing, Sessions, and Device Status](PAIRING_V1.md) and [Memory Commands](MEMORY_V1.md). [Memory Request Example](examples/memory-v1.json)

## Boundaries

Clients interact with the authoritative Android device over same-origin HTTPS. The device owns pairing, authorization, memory transactions, and receipts. Clients query data and submit commands through the protocol.

## Message Contract

Memory requests carry `protocol_version`, `request_id`, `operation`, and `payload`. Credentials are sent via `Authorization`. The device identifies the client from the authenticated session.

Responses include `protocol_version`, `ok`, and either `result` or `error`; memory endpoints echo the parsed `request_id`. Success is returned only after the database transaction commits, and mutation receipts contain `memory_id`, `revision`, and `committed_at`.

| Operation | Permission | Result |
| --- | --- | --- |
| `device.status` | `device:read` | Identity, service status, protocol version; never exposes keys |
| `memory.prepare` | Target mutation permission | Device-issued time-limited request ID |
| `memory.create` | `memory:write` | ID, revision, commit timestamp |
| `memory.get` / `memory.list` | `memory:read` | Bounded-page content, source, revision |
| `memory.delete` | `memory:delete` | Deletion result and revision |

Pairing start/confirmation and revocation are separate management flows: the authoritative entry point for confirmation and revocation lives in the Android owner UI, and arbitrary remote clients are never allowed to self-authorize.

Error codes and request limits are defined in each protocol spec. On connection interruption, clients mark unacknowledged mutations as pending confirmation.

The device issues mutation request IDs bound to the client and operation. Retrying with the same ID and payload returns the already-committed result; changing the payload returns a conflict. Past receipts return commit metadata. After deletion, prior creation receipts report the deleted state. Receipt expiration and pagination rules are specified in the [Memory Protocol](MEMORY_V1.md).

If streaming events are introduced later, event ordering, reconnection recovery, and deduplication will be specified separately.
