# Android

`ai-device/` is the Kotlin/Compose project for the sole authoritative AI primary node. It currently uses a single `app` module to provide device identity and locally encrypted memory. For build, physical-device launch, and negative-path details, see [P0-02 Verification](../docs/VERIFICATION.md).

`advanced/` defines the extension boundary for subsequent standalone distribution; the standard edition must not reference its implementation or dependencies. Official API capability adapters live in `ai-device/platform/android-api/`.

The user-facing Android client resides in `../clients/android/`. The toolchain follows P0-01; the officially supported minimum OS version is pending independent verification.
