# Norvel for iOS

iOS 18 and later. The native entry point signs in with a Norvel account and lists the account's devices, online status, and last contact time. Select a device to inspect its ID and refresh status. Signing out or losing foreground clears the current session.

When a device is online, request device confirmation from the detail screen; the detail view automatically displays the device's response latency or timeout result.

From an online device's detail page, open "View Device Memories" to browse content and revisions, create entries, and confirm deletions. If the device committed a mutation without returning a receipt, tap "Confirm with Original Request". After leaving the foreground, only a per-device verification-needed marker is retained.

## Building

Open `clients/ios/Norvel.xcodeproj` in Xcode and choose the `Norvel` scheme and an iPhone Simulator, or run from the repository root:

```sh
xcodebuild -project clients/ios/Norvel.xcodeproj -scheme Norvel \
  -configuration Debug NORVEL_ACCOUNT_ORIGIN=https://account.example.org \
  -destination 'generic/platform=iOS Simulator' build
```

Replace the example origin with your actual account service HTTPS origin; the build writes it into `Info.plist`. First build downloads locked Swift Packages. Simulators use Xcode development builds; physical iPhones require appropriate development signing.

## Historical LAN Dev Verification

Use Swift compilation condition `NORVEL_LEGACY_WORKSPACE` for legacy workspace regression testing.

1. Enable LAN pairing on Android and obtain the displayed HTTPS origin, public leaf certificate, and SHA-256 fingerprint.
2. On iOS, enter the origin, select the public certificate via the system Files picker, verify the fingerprint and check confirmation, and enter the one-time pairing code.
3. Verify the 6-digit code on both sides and have the device owner approve access. iOS prompts for Local Network permission on first connection to a physical device.
4. Once the device grants `memory:read`, page through device-stored memories. Backgrounding the app, device revocation, or disconnection clears the current session and memories.
5. When write access is granted, enter text and tap "Save to Device". When delete access is granted, open a record's details, inspect its content, and confirm deletion. The UI updates upon receiving the device receipt.
6. If a receipt does not arrive, retry manually within the same session. After leaving the session, inspect the result on the original Android device before confirming resolution on iOS.

On connection failure, the UI distinguishes unreachable device, certificate validation failure, and unspecified TLS failure. [Connection Failure Verification](../../docs/VERIFICATION.md)

[P2-07 Pairing Verification](../../docs/VERIFICATION.md) · [P2-08 Write/Delete Verification](../../docs/VERIFICATION.md)
