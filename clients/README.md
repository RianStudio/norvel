# User Clients

During market validation, a standalone Android client is used. Users sign in with a Norvel account, select a registered Android device, and view status, read memories, and confirm writes. [Android Client](android/README.md)

## Historical Client Prototypes

Development and verification for other platforms will be scheduled after market validation completes. Web provides secure pairing, connection status, and explicit memory save, read, and delete operations. [Web Client](web/README.md)

iOS, macOS, Windows, and Linux follow the same protocol boundary. The Android AI Device holds the authoritative memory store, while interactive clients retain only clearable session state.

The Linux desktop development edition shares the Android client's JVM connection layer to provide pairing, status, and read-only memory access. [Linux Client](linux/README.md)

The Windows development edition shares the desktop implementation with Linux and ships as a standalone portable ZIP. [Windows Client](windows/README.md)

Both desktop development editions reuse the device's write, confirmed-delete, and receipt-verification contracts. [P2-11 Decision](../docs/decisions/P2-11.md)
