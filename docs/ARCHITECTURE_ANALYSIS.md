# Architecture Analysis — Echo YouTube Music Extension

Source repository inspected: `E:\echo\echo-youtube-extension-old` (`origin`: `git@github.com:ram222-git/echo-youtube-extension.git`, `main` at `9f74679`).

## 1. Gradle & Packaging Structure

The project is a two-module Gradle build (JVM toolchain 17, AGP `8.12.1`, Kotlin `2.2.10`):

- **`:app`** (`com.android.application`, `app/build.gradle.kts`)
  - `namespace`: `dev.brahmkshatriya.echo.extension`
  - `applicationId`: `dev.brahmkshatriya.echo.extension.ytm`
  - `minSdk = 24`, `compileSdk = 36`, `targetSdk = 36`
  - Depends on `implementation(project(":ext"))`, `compileOnly(libs.echo.common)`, `compileOnly(libs.kotlin.stdlib)` (Echo's host app supplies `echo:common` and `kotlin-stdlib` at runtime).
  - Release build enables R8/ProGuard (`isMinifyEnabled = true`) with a generated rule keeping `dev.brahmkshatriya.echo.extension.YoutubeExtension`.
  - `app/src/main/AndroidManifest.xml` declares:
    - `<uses-feature android:name="dev.brahmkshatriya.echo.music" />`
    - `<meta-data>` entries for `class` (`dev.brahmkshatriya.echo.extension.YoutubeExtension`), `id` (`youtube-music`), `version_code`, `version`, `icon_url`, `name`, `description`, `author`, `author_url`, `repo_url`, `update_url`.
    - `dev.brahmkshatriya.echo.link.Opener` activity with `http`/`https` deep-link intent filters for `music.youtube.com`.

- **`:ext`** (`java-library`, `kotlin.jvm`, `gradle.shadow`, `kotlinx.serialization`, `ext/build.gradle.kts`)
  - Produces a shadow JAR (`shadowJar`) and is also consumed directly by `:app`.
  - Uses `compileOnly(files(androidJar))` from the local Android SDK solely to compile `android.webkit.WebView` for the on-device PO Token minter.
  - Bundles (excluding `kotlin-stdlib` and `kotlinx-coroutines-core`):
    - `dev.toastbits:ytm-kt:0.4.3`
    - `com.github.teamnewpipe:NewPipeExtractor:v0.26.5`
    - `org.mozilla:rhino:1.8.1`
    - `io.ktor:ktor-client-core`, `ktor-client-cio`, `ktor-client-content-negotiation`, `ktor-serialization-kotlinx-json` (`3.0.0-beta-2`)
  - Unit tests use JUnit 4 (`4.13.2`) + `kotlinx-coroutines-test` (`1.10.2`).

## 2. Public Interfaces & Entry Points

- **`YoutubeExtension`** (`ext/src/main/java/dev/brahmkshatriya/echo/extension/YoutubeExtension.kt`)
  - Implements 20 Echo `dev.brahmkshatriya.echo.common.clients.*` interfaces:
    `ExtensionClient`, `HomeFeedClient`, `TrackClient`, `SearchFeedClient`, `RadioClient`, `AlbumClient`, `ArtistClient`, `PlaylistClient`, `LoginClient.WebView`, `TrackerClient`, `TrackerMarkClient`, `LibraryFeedClient`, `ShareClient`, `LyricsClient`, `FollowClient`, `LikeClient`, `PlaylistEditClient`, `LyricsSearchClient`, `QuickSearchClient`, `SettingsChangeListenerClient`.
  - Exposes 7 settings (`high_quality`, `enable_video`, `preload_stream`, `send_back_to_google`, `spoof_stream_client`, `potoken_mode`, `potoken_url`) and heals legacy `Set<String>` preferences via `SettingsCompat.stringSetting`.

- **`ExtensionComponents`** (`ext/src/main/java/dev/brahmkshatriya/echo/extension/providers/ExtensionComponents.kt`)
  - Composition root wiring `YoutubeiApi`, `Settings`, and `Json` into endpoints, auth, caching, PO Token provider, stream resolver, prefetcher, search, and feature providers.

## 3. Core Subsystems

| Subsystem | Key Files | Responsibilities |
|---|---|---|
| **Data Models & Mapping** | `Convertors.kt`, `ModelTypeHelper.kt` | Maps `ytm-kt` (`YtmSong`, `YtmArtist`, `YtmPlaylist`, `MediaItemLayout`) to Echo `Track`, `Album`, `Artist`, `Playlist`, `Shelf`, `Feed`, `User`. |
| **Innertube Endpoints** | `endpoints/Echo*.kt`, `MusicShelf.kt`, `YoutubeiBrowseResponse.kt`, `YtContinuation.kt`, `GoogleAccountResponse.kt` | Custom Ktor/kotlinx.serialization endpoints supplementing `ytm-kt` (account, artist, artist more, playlist, continuation, edit playlist, library, lyrics, search, suggestions, song, feed, radio, related, video, visitor). |
| **Search & Feeds** | `search/YouTubeSearchService.kt`, `providers/feeds/{Home,Library,Search}FeedProvider.kt` | Concurrent category search (`SONG`, `VIDEO`, `ALBUM`, `ARTIST`, `PLAYLIST`), home/library feeds, search suggestions. |
| **Playback & Streaming** | `streaming/YouTubeStreamResolver.kt`, `SpoofClient.kt`, `StreamTokenPolicy.kt`, `RealNewPipeVideoFormatsEndpoint.kt`, `YtmKtVideoFormatsEndpoint.kt`, `providers/playback/{TrackLoader,RadioGenerator,PlaybackTracker}.kt` | Multi-client Innertube cascade (`IOS`, `VISIONOS`, `TV`, `TV_DOWNGRADED`, `TV_CURRENT`, `MWEB`, `WEB_REMIX`, `WEB_CREATOR`, `WEB_EMBEDDED`), OkHttp non-Range stream probing, HLS playlist sorting, and `WEB_REMIX` watchtime/ATR telemetry. |
| **Signature Deobfuscation** | `streaming/YouTubeSignatureDeobfuscator.kt` | Downloads `base.js` from YouTube homepage and evaluates `s` / `n` decipher functions in Rhino (`org.mozilla:rhino`). |
| **PO Token** | `streaming/PoTokenProvider.kt`, `AndroidPoTokenProvider.kt`, `WebViewMintEngine.kt` | On-device headless `android.webkit.WebView` BotGuard minter, external `bgutil-ytdlp-pot-provider` HTTP client, and `off` mode. |
| **Caching & Concurrency** | `streaming/StreamMediaCache.kt`, `StreamCacheStore.kt`, `StreamPrefetcher.kt`, `utils/SingleFlight.kt`, `utils/RetryUtils.kt` | In-memory LRU + TTL stream cache with debounced file persistence, speculative prefetching on `Dispatchers.IO`, and `SingleFlight` request deduplication. |
| **Auth & Cookies** | `auth/YouTubeAuthManager.kt`, `utils/CookieParser.kt`, `utils/WebViewCookieWaiter.kt` | Cookie parsing, `Set-Cookie` merging, dynamic `SAPISIDHASH` (SHA-1) generation, visitor ID single-flighting. |
| **Settings & Helpers** | `utils/SettingsCompat.kt`, `utils/ArtistUtils.kt` | `Set<String>` -> `String` preference healing and multi-artist parsing. |

## 4. Migration Risks & Architectural Boundaries

1. **Echo Host Contract Must Stay in Kotlin**: Echo discovers and loads extensions via Android APK `AndroidManifest.xml` metadata (`class = dev.brahmkshatriya.echo.extension.YoutubeExtension`) and calls `suspend` methods with `dev.brahmkshatriya.echo.common.*` types. A Kotlin adapter layer (`YoutubeExtension` + Echo model conversion) is mandatory.
2. **Android Framework Dependencies**: `WebViewMintEngine` (`android.webkit.WebView`), `LoginClient.WebView`, `AndroidStreamCacheFile`, and `Settings` (`SharedPreferences`) are Android/host-bound and should remain in Kotlin.
3. **minSdk vs. Rust Android API Level**: `:app` specifies `minSdk = 24`. Rust's `*-linux-android` targets and NDK linkers must be configured for API 24 (or `minSdk` compatibility verified). Note that `rust-anything`'s `languages/kotlin.md` states `build --profile android` targets API 26+ by default.
4. **JNI / FFI Boundary & Threading**: `YoutubeExtension` uses Kotlin `suspend` functions on `Dispatchers.IO` and `SingleFlight`/`Mutex`. Rust core calls across JNI must be non-blocking on the Android main thread, thread-safe, and avoid leaking sensitive tokens/cookies in logs.
5. **Heavy JVM Libraries (`ytm-kt`, `NewPipeExtractor`, `Rhino`)**: Progressive migration should target self-contained, pure-logic modules first (cookie/`SAPISIDHASH`, token/URL policy, settings compat, JSON/API response parsing, search/browse models, stream cache) before tackling HTTP/Innertube clients or JS signature solving.
