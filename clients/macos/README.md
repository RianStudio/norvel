# Norvel for macOS

macOS 15 and later. The native client signs in with a Norvel account. Users view their devices and select one to check online status, last contact time, and device ID. Account sessions are held in foreground memory only.

When a device is online, request device confirmation from the detail screen; the detail view automatically displays the device's response latency or timeout result.

From an online device's detail page, open "View Device Memories" to browse content and revisions, create entries, and confirm deletions. If the device committed a mutation without returning a receipt, click "Confirm with Original Request". After leaving the foreground, only a per-device verification-needed marker is retained.

## Building and Running

Run the following commands from the repository root. The output directory must exist; the app bundle path is dedicated to the current build:

```sh
swift test --package-path clients/macos
mkdir -p work/macos-client
NORVEL_ACCOUNT_ORIGIN=https://account.example.org clients/macos/build-app.sh work/macos-client/Norvel.app
open work/macos-client/Norvel.app
```

Replace the example domain with the account service HTTPS origin. The packaging script writes the origin into the app's `Info.plist`. If no service is configured, the login view reports that the build lacks an account server. The app bundle uses local ad-hoc signing. [Local Network Privacy](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy)

## Historical LAN Dev Verification

Development regression testing can enable the legacy workspace via Swift compilation condition `NORVEL_LEGACY_WORKSPACE`.

1. Enable LAN pairing on the Android AI Device and record the origin and SHA-256 fingerprint of the public leaf certificate.
2. On Mac, enter the device origin and import its public leaf certificate. Compare the fingerprint shown on the device, check confirmation, and enter the one-time pairing code.
3. Verify the 6-digit code shown on both sides; approve desired scopes on the device.
4. When the session holds `memory:read`, Mac displays the memory list, next pages, and details. Switching to another app, disconnecting, device offline, or revocation clears the session and loaded memories.
5. When write access is granted, enter a new memory and click "Save to Device". When delete access is granted, verify and confirm deletion from the detail view. The client refreshes the list upon receiving the device receipt.
6. If a receipt does not arrive, retry the same request manually in the original session. After leaving the session, verify the prior mutation on the original Android device before confirming resolution on Mac.

On connection failure, the UI distinguishes unreachable device, certificate validation failure, and unspecified TLS failure. [Connection Failure Verification](../../docs/VERIFICATION.md)

If the initial connection is interrupted by the system Local Network authorization prompt, handle the prompt and re-enter the origin, re-import the certificate, and re-pair. Check Norvel's permission in "System Settings > Privacy & Security > Local Network". [Pairing Recovery Verification](../../docs/VERIFICATION.md)

[P2-05 Pairing Verification](../../docs/VERIFICATION.md) · [P2-06 Write/Delete Verification](../../docs/VERIFICATION.md)
