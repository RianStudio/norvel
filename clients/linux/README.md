# Norvel for Linux

The Linux desktop development edition uses a Norvel account by default. After signing in, select an Android device registered under the account to view its device ID, online status, and last contact time. Signing out, losing window focus, or closing clears the local session.

When a device is online, the detail page offers "Request Device Confirmation", automatically displaying the device's response latency or timeout result after submission.

After selecting an online device, open "View Device Memories" to read the Android list, content, record IDs, and revisions. You can create new memories in the list and confirm deletions in details. If a receipt is missed, verify using the original request; after leaving the window, check unconfirmed mutations on the original device. Losing window focus or invalidating the account authorization clears the current memory view.

## Building and Running

Requires JDK 17, a graphical desktop, and system fonts supporting CJK characters. Build and run from the repository root:

```sh
android/ai-device/gradlew -p clients/linux -PnorvelAccountOrigin=https://accounts.example.test installDist
clients/linux/build/install/norvel-linux/bin/norvel-linux
```

The Gradle wrapper is shared with Android; the Linux app builds independently of the Android SDK. `installDist` outputs the launcher script and runtime dependencies.

Replace the example domain at build time with the central account service HTTPS domain used by the device side.

## Historical Pairing Verification

The workflow below applies only to the development workspace launched with `--legacy-workspace`.

1. Enable LAN pairing on Android and obtain the HTTPS origin, public leaf certificate, and SHA-256 fingerprint.
2. On Linux, enter the origin and import the certificate. Verify the displayed fingerprint, enter the one-time pairing code, and request pairing.
3. Compare the 6-digit codes on both ends and have the device owner approve access. Status-only grants show device status only; memory read grants enable viewing the list, pagination, and details.
4. Disconnection, revocation, loss of contact, window focus loss, or minimization clears the current session and memories. Re-pair upon returning to the window.
5. When write access is granted, enter content and tap "Save to Device". To delete, verify the record in details and click "Confirm Delete".
6. If no receipt arrives, retry the original request within the same foreground session. After leaving the session, inspect the result on the original Android device before confirming resolution on desktop.

Network hints are shown when the device is unreachable. Certificate validation failures prompt verifying the certificate; unspecified TLS failures prompt checking network, device service, and certificate together. [Connection Failure Verification](../../docs/VERIFICATION.md)

[Pairing Verification](../../docs/VERIFICATION.md) · [Write/Delete Verification](../../docs/VERIFICATION.md)
