plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

dependencies {
    implementation(project(":ext"))
    compileOnly(libs.echo.common)
    compileOnly(libs.kotlin.stdlib)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

val extType: String by project
val extId: String by project
val extClass: String by project

val extIconUrl: String? by project
val extName: String by project
val extDescription: String? by project

val extAuthor: String by project
val extAuthorUrl: String? by project

val extRepoUrl: String? by project
val extUpdateUrl: String? by project

val gitHash = execute("git", "rev-parse", "HEAD").take(7)
val gitCount = execute("git", "rev-list", "--count", "HEAD").toInt()
val verCode = gitCount
val verName = "v$gitHash"


val outputDir = file("${layout.buildDirectory.asFile.get()}/generated/proguard")
val generatedProguard = file("${outputDir}/generated-rules.pro")

tasks.register("generateProguardRules") {
    doLast {
        outputDir.mkdirs()
        generatedProguard.writeText(
            """
                -dontobfuscate
                -keep,allowoptimization class dev.brahmkshatriya.echo.extension.$extClass
                """.trimMargin()
        )
    }
}

tasks.register("buildRustAndroidLibs") {
    group = "Build"
    description = "Builds rust-core native libraries for all supported Android ABIs."
    val rustCoreDir = rootProject.file("rust-core")
    val jniLibsDir = file("src/main/jniLibs")
    inputs.files(
        rustCoreDir.resolve("Cargo.toml"),
        fileTree(rustCoreDir.resolve("src"))
    )
    outputs.dir(jniLibsDir)

    doLast {
        val osName = System.getProperty("os.name").lowercase()
        val isWindows = osName.contains("win")
        val hostTag = when {
            isWindows -> "windows-x86_64"
            osName.contains("mac") -> "darwin-x86_64"
            else -> "linux-x86_64"
        }
        val cargoExe = if (isWindows) {
            val userCargo = file("${System.getProperty("user.home")}/.cargo/bin/cargo.exe")
            if (userCargo.isFile) userCargo.absolutePath else "cargo"
        } else {
            "cargo"
        }
        val sdkDir = file(
            System.getenv("ANDROID_HOME")
                ?: System.getenv("ANDROID_SDK_ROOT")
                ?: "${System.getProperty("user.home")}/AppData/Local/Android/Sdk"
        )
        val ndkDir = (System.getenv("ANDROID_NDK_HOME") ?: System.getenv("ANDROID_NDK_LATEST_HOME"))
            ?.let(::file)?.takeIf { it.isDirectory }
            ?: sdkDir.resolve("ndk").listFiles()?.filter { it.isDirectory }?.maxByOrNull { it.name }
            ?: error("Android NDK not found under ${sdkDir}/ndk")
        val llvmBin = ndkDir.resolve("toolchains/llvm/prebuilt/$hostTag/bin")
        val ext = if (isWindows) ".cmd" else ""

        val abis = listOf(
            Triple("aarch64-linux-android", "arm64-v8a", "aarch64-linux-android24-clang$ext"),
            Triple("armv7-linux-androideabi", "armeabi-v7a", "armv7a-linux-androideabi24-clang$ext"),
            Triple("x86_64-linux-android", "x86_64", "x86_64-linux-android24-clang$ext"),
            Triple("i686-linux-android", "x86", "i686-linux-android24-clang$ext")
        )

        for ((target, abi, clangName) in abis) {
            val linker = llvmBin.resolve(clangName).absolutePath
            val envKey = "CARGO_TARGET_${target.uppercase().replace('-', '_')}_LINKER"
            val proc = ProcessBuilder(cargoExe, "build", "--release", "--target", target)
                .directory(rustCoreDir)
                .apply {
                    environment()[envKey] = linker
                    environment()["CC_$target"] = linker
                }
                .inheritIO()
                .start()
            val code = proc.waitFor()
            if (code != 0) error("cargo build failed for $target (exit $code)")

            val soFile = rustCoreDir.resolve("target/$target/release/librust_core.so")
            val outDir = jniLibsDir.resolve(abi)
            outDir.mkdirs()
            soFile.copyTo(outDir.resolve("librust_core.so"), overwrite = true)
        }
    }
}

tasks.named("preBuild") {
    dependsOn("generateProguardRules", "buildRustAndroidLibs")
}

tasks.register("uninstall") {
    dependsOn("uninstallDebug")
    group = "Install"
    description = "Uninstalls the debug build from connected devices."
}

android {
    namespace = "dev.brahmkshatriya.echo.extension"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.brahmkshatriya.echo.extension.ytm"
        minSdk = 24
        targetSdk = 36

        manifestPlaceholders.apply {
            put("type", "dev.brahmkshatriya.echo.${extType}")
            put("id", extId)
            put("class_path", "dev.brahmkshatriya.echo.extension.${extClass}")
            put("version", verName)
            put("version_code", verCode.toString())
            put("icon_url", extIconUrl ?: "")
            put("app_name", "Echo : $extName Extension")
            put("name", extName)
            put("description", extDescription ?: "")
            put("author", extAuthor)
            put("author_url", extAuthorUrl ?: "")
            put("repo_url", extRepoUrl ?: "")
            put("update_url", extUpdateUrl ?: "")
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                generatedProguard.absolutePath,
                "proguard-rules.pro"
            )
        }
        getByName("debug") {
            isMinifyEnabled = false
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += listOf("google/protobuf/*.proto")
        }
    }
}

fun execute(vararg command: String): String = providers.exec {
    commandLine(*command)
}.standardOutput.asText.get().trim()