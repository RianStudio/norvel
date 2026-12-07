# Norvel Android Client

Standalone app `app.rianstudio.norvel.client` (debug application ID `app.rianstudio.norvel.client.debug`). After launching from the home screen and signing in to a Norvel account, users view their registered devices, select one to inspect its ID, online status, and last contact time, or sign out. The device side uses the same account. The central account service origin is supplied via build parameter `-PnorvelAccountOrigin=https://your-account-domain`. Locking the screen or backgrounding closes the memory channel and task views. Upon returning to a still-live account page, the client re-verifies against the NAS using the in-memory login credential and restores the device list; on transient network outages, tap "Retry Connection". Explicit sign-out, process termination, or NAS session expiration requires signing in again. [Account Service](../../server/account/README.md)

When a device is online, tap "View Device Memories" or "View Curation Tasks" to interact with the same-account device. To verify live connectivity at any moment, tap "Check Device Response" on the device detail page; the device session responds automatically and the client displays latency or timeout status.

In "View Device Memories", enter a content snippet in the search bar and tap "Search Notes" to page through matches. "Back to Memory List" in detail view returns to the selected page, and "Clear Search" browses all memories.

In "View Curation Tasks", enter part of a curation instruction or a full task ID to find matching tasks, including cancelled ones. IDs are case-insensitive. If the search bar reads "Search curation instructions", search by instruction. The list shows the device's committed draft status; if a row also shows "Generating draft when fetched", staying on the page automatically shows the final status once generation finishes. Returning from task details preserves the current page and filter.

In "Create Curation Task from Notes", users can search by content; changing keywords, paging, or clearing search preserves selected notes. Tap "Verify Selected Notes" to inspect revisions, expand unchanged notes to read full text, and remove unwanted sources; selection changes only apply upon tapping "Apply Verification". When a note has been amended, users can inspect the new text and adopt the current revision; deleted entries can be removed individually. Older devices fall back to paged selection.

Opening a task whose draft is currently generating automatically displays the completed draft and its sources once ready for review. Tapping a citation number at the end of a line re-verifies and opens the referenced note from the device. While generating, tap "Stop This Generation" and confirm to refresh task and source views; older devices omitting `run_id` display progress only.

After selecting a device, open "View Curation Tasks -> View Review Checklist". Items are sorted by due time. While staying on the checklist or task detail page, due items automatically transition to overdue display. Tap any item to edit or close its reminder. Older devices continue managing reminders through task details.

Build from the repository root:

```sh
export JAVA_HOME="$(/usr/libexec/java_home -v 17)"
export ANDROID_HOME="$HOME/Library/Android/sdk"
android/ai-device/gradlew -p android/ai-device :client:assembleDebug :client:testDebugUnitTest :client:lintDebug
```

Open an online device under "My Devices" and tap "View Curation Tasks". The list displays tasks belonging to the current account. Tap "Create Curation Task from Notes", enter an instruction, and pick up to 16 sources; creation opens task details directly. Tasks created offline on the device must first be individually confirmed for account assignment by the owner. Open any task to view its instruction, status, and originally selected source revisions. Tap "Refresh Task" to check whether the device is generating, whether sources changed, and whether a draft is ready for review. Devices supporting review also allow setting, editing, and closing reminders in task details; once confirmed, the device handles notifications according to its local settings. Device-generated drafts cite source indices per line for direct comparison with detail entries. Tap "Review & Save as Memory" to edit final text; after confirmation, the detail view shows the `memory_id` written by the device. Pending tasks support "Edit Instruction" or "Cancel This Task" (with confirmation). On revision conflict, refresh first and act on the current instruction. Displayed content is cleared when the device goes offline or the login expires; tap "Refresh Task" to reload once the device recovers. [Task Protocol](../../protocols/MEMORY_V1.md#account-assigned-curation-tasks)

## Historical Dev Verification: Connecting via Central Relay

Historical verification requires explicitly launching `app.rianstudio.norvel.ui.DeviceActivity` in the debug build. Opening "Open Local Workspace" from the account page accesses local memories, backups, and chat.

1. The relay administrator configures a route for the target device, provisions a dedicated access credential for this client, and delivers `client/remote.json` over a trusted channel. Use the offline init tool for first-time provisioning. This file contains a live relay credential and must be safeguarded as a secret. To rotate or revoke credentials, update the digest table on the relay and restart it. [Generate First Route](../../server/relay/README.md#generating-the-first-route) · [File Fields](../../protocols/RELAY_V1.md#android-client-configuration)
2. On the device, tap "Pair via Central Server". To also accept LAN connections, tap "LAN Dev Testing" first and then "Enable Remote Relay". On the client, tap "Import Central Server Config" and open the file via the system file picker. Compare SHA-256 fingerprints against the device screen and enter the pairing code shown on the device. The device owner verifies the 6-digit code and chooses which scopes to grant.
3. Once connected, use the same device status and memory operations per granted scopes. Switch back to LAN connections from the pairing screen. Losing foreground focus clears the imported remote config on the client; the original file remains managed by the user. Turning off pairing on the device immediately stops remote access.

If remote pairing times out, verify that the device home screen is in the foreground, pairing is enabled, and both sides can reach the relay. If a relay or device handshake times out while waiting for a write or delete receipt, the client retains the pending request for the current session; once connectivity recovers, tap "Confirm with Original Request" to verify the result.

## LAN Dev Testing

1. Open the LAN pairing window on the AI Device and note the device address, certificate fingerprint, and one-time pairing code. See [P0-03](../../docs/VERIFICATION.md) for dev certificate setup.
2. On the native client, tap "LAN Dev Testing", enter the device HTTPS origin, import its public leaf certificate, and compare the SHA-256 fingerprint shown on both sides.
3. Enter the pairing code, compare the client's 6-digit verification number on the AI Device, and approve device status or memory scopes as needed.
4. The client displays `device_id` and granted scopes. With `memory:read`, open "Device Memories" to page through records and open details to inspect source, update timestamp, and revision.
5. Memories remain only in foreground page memory on the client. Leaving the memory view clears loaded content. Losing input focus also disconnects and clears content and drafts, including when still visible in split-screen or multi-window mode. Re-pair after expiration, revocation, or disconnection.
6. In "Device Memories", write new content or confirm deletion in details. The client displays mutation results once the device returns a verifiable receipt.
7. When "One operation is pending confirmation" appears, confirm within the current session using the original request. After a session ends, re-pair and check device records before resuming writes or deletes.

While in the foreground, the client enforces an 8-second total deadline per device request covering connection setup through reading the full response. On write/delete receipt timeout, the UI shows pending confirmation with "Confirm with Original Request" within the active session. Known disconnects report offline; confirmed certificate verification failures report a certificate error; opaque TLS failures prompt checking network, device service, and certificate.

[Pairing Verification](../../docs/VERIFICATION.md) · [Memory Read Verification](../../docs/VERIFICATION.md) · [Memory Mutation Verification](../../docs/VERIFICATION.md)

Select the host device and tap "Chat with Norvel". The client fetches recent Q&A turns from the host. Enter a message and tap "Send" to continue; streaming chunks render in the same bubble, and completion is shown only after receiving and verifying the complete reply. Leaving the foreground clears the local chat view; reopening reloads from the host. Older turns are compacted and retained only for subsequent inference.
