plugins {
    id("dev.brahmkshatriya.echo.wasm") version "0.1.0"
}

echoExtensionRepo {
    packageId.set("dev.brahmkshatriya.echo.extension.youtube_music")
    version.set("2.0.0")
    versionCode.set(200)
    author("ram22002", "https://github.com/ram22002")
    repoUrl.set("https://github.com/ram22002/echo-youtube-extension")
    updateUrl.set("https://api.github.com/repos/ram22002/echo-youtube-extension/releases")

    extension("youtube_music") {
        name.set("YouTube Music")
        description.set("YouTube Music extension for Echo Compose (multiplatform Wasm/WASI).")
        icon.set("icon.png")
        tags.addAll("music", "youtube", "lyrics")

        permissions {
            http(
                "music.youtube.com",
                "www.youtube.com",
                "youtubei.googleapis.com",
                "*.googlevideo.com",
                "*.googleusercontent.com",
                "lrclib.net",
            )
            webView(
                "music.youtube.com",
                "www.youtube.com",
                "accounts.google.com",
                "*.youtube.com",
                "*.google.com",
            )
            storage()
            credentials()
        }

        links {
            https("music.youtube.com", "www.youtube.com", "youtu.be")
        }
    }
}
