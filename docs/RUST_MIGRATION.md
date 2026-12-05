# Rust Migration Guide — Echo YouTube Music Extension

## Architecture

Echo Music Player loads the extension as an Android APK whose `AndroidManifest.xml` points to the Kotlin `YoutubeExtension` entry point. Core logic is progressively migrated into `rust-core/` (`cdylib` + `rlib`) and exposed to Kotlin via `dev.brahmkshatriya.echo.extension.rust.RustCore` over JNI.

```
Echo Music Player
    |
YoutubeExtension (Kotlin Adapter + Echo SDK / WebView)
    |
RustCore (JNI Bridge)
    |
rust-core (librust_core.so)
```

## Migrated Modules (Wave 1)

- `rust-core/src/cookie.rs` — `CookieParser` (`parse_cookies`, `serialize_cookies`, `merge_cookies`, `get_sapisid`, `generate_sapisid_hash`, `generate_dynamic_auth_header`, `has_valid_sapisid`)
- `rust-core/src/token_policy.rs` — `StreamTokenPolicy` (`requires_stream_token`, `requires_signature_timestamp`, `with_po_token`, `normalized_po_token_base_url`, `redacted_stream_url`)
- `rust-core/src/jni_bridge.rs` — JNI entry points for `dev.brahmkshatriya.echo.extension.rust.RustCore`

## Supported Android ABIs

- `arm64-v8a` (`aarch64-linux-android`)
- `armeabi-v7a` (`armv7-linux-androideabi`)
- `x86_64` (`x86_64-linux-android`)
- `x86` (`i686-linux-android`)

## Prerequisites & Build Commands

1. Install Rust via `rustup` and add the Android targets:
   ```bash
   rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
   ```
2. Ensure Android NDK (API 24+ clang linkers) is installed under `$ANDROID_HOME/ndk/` (or set `ANDROID_NDK_HOME`).
3. Run Rust checks and build the host test library:
   ```bash
   cd rust-core
   cargo fmt --check
   cargo clippy --all-targets -- -D warnings
   cargo test
   cargo build --release
   ```
4. Run Gradle tests and build Debug / Release APKs (automatically invokes `:app:buildRustAndroidLibs`):
   ```bash
   ./gradlew test assembleDebug assembleRelease
   ```
