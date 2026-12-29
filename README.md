# YouTube Music Extension for Echo Compose

<p align="center">
  <img src="https://music.youtube.com/img/favicon_144.png" width="96" height="96" alt="YouTube Music Logo" />
</p>

<p align="center">
  A YouTube Music extension for <b>Echo Compose</b> (multiplatform Wasm/WASI <code>.ewasm</code>), powered by <a href="https://github.com/brahmkshatriya/echo"><b>Echo</b></a>.
</p>

<p align="center">
  <a href="https://github.com/ram22002/echo-youtube-extension/releases/latest"><img src="https://img.shields.io/github/v/release/ram22002/echo-youtube-extension?color=red&label=Release" alt="Latest Release"></a>
  <a href="https://github.com/ram22002/echo-youtube-extension/actions/workflows/compose.yml"><img src="https://img.shields.io/github/actions/workflow/status/ram22002/echo-youtube-extension/compose.yml?branch=main&label=Build" alt="Build Status"></a>
  <a href="https://github.com/brahmkshatriya/echo"><img src="https://img.shields.io/badge/Echo-Compose%20Wasm-blue" alt="Echo Compose Extension"></a>
</p>

---

## ✨ Features

- **🎵 Full YouTube Music Streaming**: Stream tracks, albums, playlists, artists, and radios directly in Echo Compose with a smart Innertube client cascade.
- **🔐 Google Sign-In & Library Sync**:
  - Sign in with Google via the built-in persistent WebView flow.
  - Access your Liked Music, Playlists, Albums, Artists, subscribed Podcast Channels, and Listening History.
  - Like/unlike tracks and follow/unfollow artists directly from Echo.
- **📊 Listening History Sync**:
  - Reports playback start and watchtime to YouTube Music when signed in (after half the track duration or 30 seconds, whichever comes first).
  - Configurable in extension settings (*"Sync Listening History"*).
- **🎤 Lyrics Support**:
  - Fetches lyrics from YouTube Music along with synced lyrics fallback from [LRCLIB](https://lrclib.net).
- **🎨 High-Quality Artwork & Video Streams**:
  - Toggle between full-resolution artwork and lower-resolution data-saver thumbnails.
  - Optionally include video qualities in the stream selector.
- **🔍 Quick Search, Dynamic Feed & Deep Links**:
  - Fast search suggestions, explore/home feeds, sharing, and deep link handling for `music.youtube.com`, `www.youtube.com`, and `youtu.be`.

---

## 📥 Installation

### Option 1: Install from Release

1. Install **Echo Compose** (minimum extension version `0.1.0`).
2. Go to the **[Latest Release](https://github.com/ram22002/echo-youtube-extension/releases/latest)** page.
3. Download the `.ewasm` package (`youtube_music-<version>.ewasm`).
4. Open or import the downloaded `.ewasm` file in **Echo Compose**.

### Option 2: Auto-Update Catalog URL

You can add this repository's catalog feed for automatic updates in Echo Compose:

```text
https://raw.githubusercontent.com/ram22002/echo-youtube-extension/main/catalog.json
```

---

## ⚙️ Settings

Inside Echo Compose's extension settings for **YouTube Music**:

| Setting | Description | Default |
|---|---|---|
| **High Thumbnail Quality** | On: original full-res artwork. Off: low-res thumbnails (Data Saver). | `Enabled` |
| **Enable Video Streams** | Include video qualities in the stream selector. | `Disabled` |
| **Spoof Stream Client** | Client profile used when resolving playback streams (`Auto`, `visionOS`, `Android VR`, `iOS`, `TV`, `MWEB`, `Web`, `Web Remix`, `Web Creator`, `Web Embedded`). | `Auto` |
| **Region (GL)** | Two-letter country code for charts and recommendations. | `US` |
| **Language (HL)** | Two-letter language code for YouTube Music responses. | `en` |
| **Sync Listening History** | Report played songs to your YouTube Music history when signed in. | `Enabled` |

---

## 🙏 Credits & Acknowledgments

- **[Echo](https://github.com/brahmkshatriya/echo)** by [Brahmkshatriya](https://github.com/brahmkshatriya)
- **[LRCLIB](https://lrclib.net)** for synced lyrics support.
- **[YTM-kt](https://gitlab.com/toasterofbread/ytm-kt)** by [Talo (toasterofbread)](https://gitlab.com/toasterofbread) for reference on YouTube Music Innertube APIs.