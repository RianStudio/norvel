# Norvel Web Client

Open the central account service's HTTPS homepage in a browser and sign in with a Norvel account. The page lists devices registered to the account; select a device to inspect its ID, online status, and last contact time. Username and password are submitted via a same-origin form, and the server handles login, logout, and directory permissions. Browser and Android share the same device directory. [Account Service](../../server/account/README.md)

After selecting an online device, click "View Device Memories" to browse, save, or confirm deletion. If the device committed a mutation but the page did not receive the result, click "Confirm with Original Request". Leaving the memory page clears on-page content and keys; if the page warns of unconfirmed mutations, verify on the selected device. This feature requires an HTTPS browser supporting Web Crypto X25519.

## Historical Direct-Device Dev Verification

Pages live under [`assets/web/`](assets/web/). Building the Android debug build from the repository root serves these pages directly over same-origin HTTPS. See [P0-05 Verification](../../docs/VERIFICATION.md) for certificates, installation, pairing, and test steps.

After approving memory permissions on Android, you can save, browse, and delete memories in the browser. The page confirms success only upon receiving a committed receipt. If a receipt is lost, read device records first or confirm within the same session using the original request. After re-pairing, inspect device records before submitting further changes. Refreshing the page clears the session and unconfirmed requests; verify the outcome on the device first. [Pairing Protocol](../../protocols/PAIRING_V1.md) · [Memory Protocol](../../protocols/MEMORY_V1.md)

Memory details display "From Device" or "From Client" along with `memory_id`, `source_id`, and `revision`. Memories written to the same device by other clients also appear here. [Cross-Client Verification](../../docs/VERIFICATION.md)
