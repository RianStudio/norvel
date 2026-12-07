## Summary

<!-- Briefly describe what this PR changes and why. -->

## Related Issue

<!-- Fixes #<issue-number> -->

## Verification

<!-- List the exact commands you ran and their observed results. -->
- [ ] Rust (`cargo clippy --manifest-path server/Cargo.toml --workspace --all-targets -- -D warnings` & `cargo test --manifest-path server/Cargo.toml --workspace`)
- [ ] Android (`./android/ai-device/gradlew -p android/ai-device -PnorvelAccountOrigin=https://accounts.example.com :app:testDebugUnitTest :client:testDebugUnitTest :app:lintDebug`)
- [ ] macOS Swift (`swift test --package-path clients/macos`, if touching Apple client files)

## Norvel Invariants Checklist

- [ ] **Zero server plaintext**: `server/account` and `server/relay` do not persist or log user prompts, replies, persona profiles, episodic cards, or notes in plaintext.
- [ ] **Google Play–compliant Android APIs**: Production code in `app.rianstudio.norvel` introduces no `REQUEST_IGNORE_BATTERY_OPTIMATIONS`, root, ADB, Shizuku, or accessibility-service workarounds.
- [ ] **Explicit user consent & deterministic tool gates**: Mic/camera remain opt-in with visible indicators; side-effect actions pass deterministic user approval (no raw LLM tool authority).
- [ ] **Non-destructive storage**: Room/SQLCipher changes include explicit migrations and exported schema JSON, and fail closed if vault keys are unavailable.
- [ ] **Hygiene**: No secrets, API keys, signing files, private IPs, or proprietary assets added; relevant docs/protocols updated.
