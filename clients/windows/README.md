# Norvel for Windows

The Windows desktop development edition uses a Norvel account by default. After signing in, select an Android device registered under the account to view its device ID, online status, and last contact time. Signing out, losing window focus, or closing clears the local session.

When a device is online, the detail page offers "Request Device Confirmation", automatically displaying the device's response latency or timeout result after submission.

After selecting an online device, open "View Device Memories" to read the Android list, content, record IDs, and revisions. You can create new memories in the list and confirm deletions in details. If a receipt is missed, verify using the original request; after leaving the window, check unconfirmed mutations on the original device. Losing window focus or invalidating the account authorization clears the current memory view.

## Building

Run in PowerShell from the repository root on Windows:

```powershell
.\android\ai-device\gradlew.bat -p clients\windows -PnorvelAccountOrigin=https://accounts.example.test test distZip
```

Build the same portable ZIP from macOS or Linux:

```sh
android/ai-device/gradlew -p clients/windows -PnorvelAccountOrigin=https://accounts.example.test test distZip
```

Output is written to `clients/windows/build/distributions/norvel-windows.zip`. Extract the ZIP and run `bin\norvel-windows.bat` inside the extracted `norvel-windows` directory. The launcher script uses Java 17 from `JAVA_HOME` or `PATH`. Both building and running are independent of the Android SDK.

Replace the example domain at build time with the central account service HTTPS domain used by the device side.

## Windows Native Window Verification

Use two isolated test accounts. Register a device with the first account in the Android test package, save a synthetic memory in the local workspace, and note its content, record ID, and revision. Leave the second account's device directory empty. Both Windows and the phone must be able to reach the HTTPS account service specified at build time.

1. Extract the ZIP above on Windows and double-click `bin\norvel-windows.bat` to open "Sign in to Norvel Account". Sign in with the first account, select the online Android device, and open "View Device Memories". Compare the content, record ID, and revision in details item-by-item against the phone.
2. Return to the list, enter another synthetic memory, and click "Save to Device". To verify receipt interruption, configure an isolated server to return a single 503 for the client's next receipt poll after the device finishes writing. Keep the window in the foreground and click "Confirm with Original Request". It should return revision 1 with only one new record in the list.
3. Open the newly created record, click "Delete Memory", and choose "Cancel Delete" first, verifying the original ID remains readable. Repeat and choose "Confirm Delete"; it should return revision 2, leaving only the record pre-seeded on the phone.
4. Open the remaining record, switch focus to another window, and return. Norvel should display the login page. Sign in with the second account and observe "No devices registered to this account yet".

Record the Windows version, Java version, commit SHA for the ZIP, and actual outcomes per step in the verification log. If receipt interruption cannot be injected in the environment, mark that item as pending. Existing platform results are in [Account Memory Verification](../../docs/VERIFICATION.md).

## Historical Pairing Verification

The workflow below applies only to the development workspace launched with `--legacy-workspace`.

1. Enable LAN pairing on Android and obtain the device origin, public leaf certificate, and SHA-256 fingerprint.
2. On Windows, enter the origin and import the certificate. Verify the displayed fingerprint, enter the device's one-time pairing code, and request pairing.
3. Compare the pairing digits on both sides and have the device owner approve access. Sessions with `memory:read` can page through the list and inspect details.
4. Offline status, revocation, sign-out, or window focus loss clears the session and loaded content. Re-pair when reconnecting.
5. When write access is granted, enter content and click "Save to Device". To delete, verify the record in details and click "Confirm Delete".
6. If no receipt arrives, retry the original request within the same foreground session. After leaving the session, inspect the result on the original Android device before confirming resolution on desktop.

Network hints are shown when the device is unreachable. Certificate validation failures prompt verifying the certificate; unspecified TLS failures prompt checking network, device service, and certificate together. [Connection Failure Verification](../../docs/VERIFICATION.md)

[Pairing Verification](../../docs/VERIFICATION.md) · [Write/Delete Verification](../../docs/VERIFICATION.md)
