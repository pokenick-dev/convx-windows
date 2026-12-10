import java.util.Properties
import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(21)
}

/** Windows app version: the installer's, shown in Settings (read at run time from jpackage.app-version). */
val appVersion = "2.0.5"
val javacvVersion = "1.5.11"
val ffmpegVersion = "7.1-1.5.11"
val nativePlatform = "windows-x86_64"

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutines.swing)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.koin.core)
    implementation(libs.koin.compose)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.room.runtime)

    implementation(project(":catalog-presentation"))
    implementation(project(":account-presentation"))
    implementation(project(":playback-core"))
    implementation(project(":playback-data"))
    implementation(project(":playback-presentation"))
    implementation(project(":lyrics-core"))
    implementation(project(":lyrics-data"))
    implementation(project(":library-core"))
    implementation(project(":library-data"))
    implementation(project(":innertube"))
    implementation(project(":modules-core"))
    implementation(project(":modules-runtime"))
    implementation(project(":modules-presentation"))
    implementation(project(":design-system"))
    // Music on the user's own servers (SMB shares and WebDAV folders).
    implementation(project(":network-storage-core"))
    implementation(project(":network-storage-transports"))
    implementation(project(":network-storage-presentation"))
    implementation(project(":listen-together-core"))
    implementation(libs.jetpackSfSymbols)
    implementation(libs.coil.compose)

    // Audio decoding: FFmpeg handles every YouTube audio container (MP4/AAC and WebM/Opus).
    implementation("org.bytedeco:javacv:$javacvVersion") {
        exclude(group = "org.bytedeco", module = "opencv")
        exclude(group = "org.bytedeco", module = "openblas")
        exclude(group = "org.bytedeco", module = "flycapture")
        exclude(group = "org.bytedeco", module = "libdc1394")
        exclude(group = "org.bytedeco", module = "libfreenect")
        exclude(group = "org.bytedeco", module = "libfreenect2")
        exclude(group = "org.bytedeco", module = "librealsense")
        exclude(group = "org.bytedeco", module = "librealsense2")
        exclude(group = "org.bytedeco", module = "videoinput")
        exclude(group = "org.bytedeco", module = "artoolkitplus")
        exclude(group = "org.bytedeco", module = "leptonica")
        exclude(group = "org.bytedeco", module = "tesseract")
    }
    implementation("org.bytedeco:ffmpeg:$ffmpegVersion")
    implementation("org.bytedeco:ffmpeg:$ffmpegVersion:$nativePlatform")
    implementation("org.bytedeco:javacpp:$javacvVersion:$nativePlatform")

    // Windows DPAPI for the stored account session.
    implementation("net.java.dev.jna:jna-platform:5.15.0")

    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.uiTest)
    testImplementation(compose.desktop.uiTestJUnit4)
}

tasks.withType<Test>().configureEach {
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
    jvmArgs("-Xss16m")
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = false
    }
    // The real-YouTube test only runs when asked: -Pnetwork=true
    systemProperty("convx.test.network", providers.gradleProperty("network").getOrElse("false"))
    // Listen Together end to end against a server, e.g. -PlistenTogether=ws://127.0.0.1:8787 (wrangler dev)
    systemProperty("convx.test.listenTogether", providers.gradleProperty("listenTogether").getOrElse(""))
}

// Run and package with the same JDK 21 used to compile (not whatever JAVA_HOME points to).
val jdk21Launcher = javaToolchains.launcherFor {
    languageVersion.set(JavaLanguageVersion.of(21))
}

compose.desktop {
    application {
        mainClass = "com.convx.music.desktop.MainKt"
        javaHome = jdk21Launcher.get().metadata.installationPath.asFile.absolutePath
        // -Xss: NewPipe runs YouTube's player JS (Rhino), which recurses deeply; 1 MB default stacks overflow on Windows.
        jvmArgs += listOf("-Xmx1g", "-Xss16m", "-Dfile.encoding=UTF-8")

        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "Convx"
            packageVersion = appVersion
            description = "Convx Music para Windows"
            vendor = "Convx"
            copyright = "GPL-3.0"
            licenseFile.set(rootProject.file("../../LICENSE"))
            includeAllModules = true

            windows {
                iconFile.set(project.file("src/main/resources/convx.ico"))
                menu = true
                menuGroup = "Convx"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "6f2c1d8e-3b7a-4f51-9c2e-0a8d4e7b5c31"
            }
        }

        buildTypes.release.proguard {
            isEnabled.set(false)
        }
    }
}

// The BotGuard page is shared with Android/iOS; package the same file instead of keeping a copy.
// Last.fm keys for the packaged app (dev runs get them as system properties below): written into the
// resources only when LASTFM_API_KEY / LASTFM_SECRET are in the repo's local.properties, as Android's BuildConfig does.
val lastFmKeysDir = layout.buildDirectory.dir("generated/lastfm")
val writeLastFmKeys = tasks.register("writeLastFmKeys") {
    val source = rootDir.resolve("../../local.properties")
    inputs.files(listOfNotNull(source.takeIf { it.exists() }))
    outputs.dir(lastFmKeysDir)
    doLast {
        val dir = lastFmKeysDir.get().asFile.apply { deleteRecursively(); mkdirs() }
        val local = Properties().apply { source.takeIf { it.exists() }?.reader()?.use { load(it) } }
        val key = local.getProperty("LASTFM_API_KEY").orEmpty()
        val secret = local.getProperty("LASTFM_SECRET").orEmpty()
        if (key.isNotBlank() && secret.isNotBlank()) {
            dir.resolve("lastfm.properties").writeText("key=$key\nsecret=$secret\n")
        }
    }
}

tasks.named<ProcessResources>("processResources") {
    from(rootProject.file("shared/src/commonMain/composeResources/files/po_token.html"))
    from(writeLastFmKeys)
}

// Headless playback diagnostic: gradlew -p clients/kmp :desktopHost:diagResolve [-PvideoId=<id>]
tasks.register<JavaExec>("diagResolve") {
    group = "verification"
    mainClass.set("com.convx.music.desktop.DiagResolveKt")
    classpath = sourceSets["main"].runtimeClasspath
    javaLauncher.set(jdk21Launcher)
    jvmArgs("-Xmx1g", "-Xss" + providers.gradleProperty("xss").getOrElse("16m"))
    args(providers.gradleProperty("videoId").getOrElse("JrQAIqetNEk"))
    systemProperty("convx.diag.session", providers.gradleProperty("session").getOrElse("false"))
    systemProperty("convx.diag.lyrics", providers.gradleProperty("lyrics").getOrElse("false"))
    systemProperty("convx.diag.potoken", providers.gradleProperty("potoken").getOrElse("false"))
    listOf("title", "artist", "durationMs", "library", "history", "radio", "quality").forEach { key ->
        providers.gradleProperty(key).orNull?.let { systemProperty("convx.diag.$key", it) }
    }
}

// Local music check: gradlew -p clients/kmp :desktopHost:diagLocal -Pdir=<folder>
tasks.register<JavaExec>("diagLocal") {
    group = "verification"
    mainClass.set("com.convx.music.desktop.DiagLocalKt")
    classpath = sourceSets["main"].runtimeClasspath
    javaLauncher.set(jdk21Launcher)
    args(providers.gradleProperty("dir").getOrElse(layout.buildDirectory.dir("local-diag").get().asFile.absolutePath))
}

// Equalizer filter check: gradlew -p clients/kmp :desktopHost:diagEq
tasks.register<JavaExec>("diagEq") {
    group = "verification"
    mainClass.set("com.convx.music.desktop.DiagEqKt")
    classpath = sourceSets["main"].runtimeClasspath
    javaLauncher.set(jdk21Launcher)
}

// Isolated Windows media controls (SMTC) check: gradlew -p clients/kmp :desktopHost:diagSmtc
tasks.register<JavaExec>("diagSmtc") {
    group = "verification"
    mainClass.set("com.convx.music.desktop.DiagSmtcKt")
    classpath = sourceSets["main"].runtimeClasspath
    javaLauncher.set(jdk21Launcher)
}

// Dev runs (gradlew :desktopHost:run) write their log inside the project: desktopHost/build/logs/convx.log
tasks.withType<JavaExec>().configureEach {
    val logDir = layout.buildDirectory.dir("logs").get().asFile.absolutePath
    systemProperty("convx.logDir", logDir)
    // The installed app gets this from jpackage; dev runs the same way.
    systemProperty("jpackage.app-version", appVersion)
    providers.gradleProperty("convx.dataDir").orNull?.let { systemProperty("convx.dataDir", it) }
    // -Pconvx.sysProps="key=value,key2=value2" adds system properties to a dev run (e.g. a dead proxy to test
    // offline mode). Compose's run task replaces jvmArgs at launch, so these go in as system properties.
    providers.gradleProperty("convx.sysProps").orNull?.split(',')?.filter { '=' in it }?.forEach { pair ->
        systemProperty(pair.substringBefore('=').trim(), pair.substringAfter('=').trim())
    }
    // Last.fm keys, like the Android build: LASTFM_API_KEY / LASTFM_SECRET in the repo's local.properties
    // (or the environment, which the app also reads by itself).
    val localProperties = Properties().apply {
        rootDir.resolve("../../local.properties").takeIf { it.exists() }?.reader()?.use { load(it) }
    }
    localProperties.getProperty("LASTFM_API_KEY")?.let { systemProperty("convx.lastfm.key", it) }
    localProperties.getProperty("LASTFM_SECRET")?.let { systemProperty("convx.lastfm.secret", it) }
    // If the JVM itself crashes (native code), keep the crash report next to the log.
    jvmArgs("-XX:ErrorFile=$logDir/hs_err_pid%p.log")
}

// Download check: gradlew -p clients/kmp :desktopHost:diagDownload [-PvideoId=<id>] [-Pdir=<folder>]
tasks.register<JavaExec>("diagDownload") {
    group = "verification"
    mainClass.set("com.convx.music.desktop.DiagDownloadKt")
    classpath = sourceSets["main"].runtimeClasspath
    javaLauncher.set(jdk21Launcher)
    jvmArgs("-Xmx1g", "-Xss16m")
    args(
        providers.gradleProperty("videoId").getOrElse("JrQAIqetNEk"),
        providers.gradleProperty("dir").getOrElse(layout.buildDirectory.dir("download-diag").get().asFile.absolutePath),
    )
}
