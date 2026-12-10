package com.convx.music.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberDialogState
import androidx.compose.ui.window.rememberWindowState
import androidx.room.Room
import com.convx.music.account.MusicAccountState
import com.convx.music.account.SecureSessionStore
import com.convx.music.account.presentation.MusicAccountStateHolder
import com.convx.music.account.presentation.musicAccountPresentationModule
import com.convx.music.catalog.presentation.catalogPresentationModule
import com.convx.music.library.data.MusicLibraryDatabase
import com.convx.music.library.data.buildMusicLibraryDatabase
import com.convx.music.library.data.libraryDataModule
import com.convx.music.library.libraryCoreModule
import com.convx.music.modules.DesktopModuleStore
import com.convx.music.modules.ModuleAudioStreamResolver
import com.convx.music.modules.ModuleEnvironment
import com.convx.music.modules.ModulesScreen
import com.convx.music.playback.AudioStreamResolver
import com.convx.music.playback.PlaybackCheckpointRepository
import com.convx.music.playback.PlaybackController
import com.convx.music.playback.PlaybackSettingsRepository
import com.convx.music.playback.data.PlaybackSettingsDatabase
import com.convx.music.playback.data.buildPlaybackSettingsDatabase
import com.convx.music.playback.data.playbackDataModule
import com.convx.music.playback.presentation.playbackPresentationModule
import com.music.innertube.innertubeDataModule
import com.convx.music.desktop.ui.BackgroundTray
import com.convx.music.desktop.ui.ConvxDesktopTheme
import com.convx.music.desktop.ui.Cx
import com.convx.music.desktop.ui.CxText
import com.convx.music.desktop.ui.DesktopAppShell
import com.convx.music.desktop.ui.SfIcon
import com.convx.music.desktop.ui.applyDarkTitleBar
import com.convx.music.desktop.ui.cxClickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import org.koin.compose.KoinApplication
import org.koin.compose.koinInject
import org.koin.dsl.module
import java.io.PrintStream
import kotlinx.coroutines.flow.distinctUntilChanged
import java.nio.file.Files

private val desktopHostModule = module {
    single<SecureSessionStore> { DesktopSecureSessionStore() }
    single<PlaybackController> {
        DesktopPlaybackController(
            streamResolver = get<AudioStreamResolver>(),
            playbackSettingsRepository = get<PlaybackSettingsRepository>(),
            playbackCheckpointRepository = get<PlaybackCheckpointRepository>(),
            listenHistory = DesktopListenHistory(get<com.music.innertube.InnertubeRepository>()),
            trackAnalysisRepository = get<com.convx.music.playback.PlaybackTrackAnalysisRepository>(),
        )
    }
}

fun main() {
    // A second launch brings the running window to the front instead of starting another player.
    if (!SingleInstance.acquire()) return
    redirectLogs()
    com.music.innertube.innertubeStreamTrace = { System.err.println("[stream] $it") }
    // Fallback for cipher/n challenges NewPipe can no longer read; runs only when a stream needs it.
    com.music.innertube.DesktopStreamChallenges.solver = DesktopSignatureSolver()
    startUiWatchdog()
    // Remote control for scripts/smoke.ps1; off unless CONVX_SMOKE_DIR is set.
    DesktopSmoke.start()
    application {
        val windowState = rememberWindowState(
            size = DpSize(1280.dp, 820.dp),
            position = WindowPosition.PlatformDefault,
        )
        var playbackRef by remember { mutableStateOf<PlaybackController?>(null) }
        // When Windows' media controls are attached they deliver the media keys (even unfocused);
        // the window then ignores those keys so a press is not handled twice.
        var systemMediaControls by remember { mutableStateOf(false) }
        // Closing hides the window and the music goes on (notification-area icon + mini player), unless turned off.
        val background = remember { DesktopBackground() }
        var mainVisible by remember { mutableStateOf(true) }
        // The tray icon and its mini player live outside the main window: a hidden window stops composing its
        // content, so a panel inside it could never open after the window was closed to the tray.
        var traySettings by remember { mutableStateOf<com.convx.music.playback.presentation.PlaybackSettingsStateHolder?>(null) }
        var showWindowAction by remember { mutableStateOf<(() -> Unit)?>(null) }
        SmokeReport("mainVisible") { mainVisible }
        SmokeCommand("quit") { exitApplication() }
        Window(
            visible = mainVisible,
            onCloseRequest = {
                if (background.closesToTray()) {
                    mainVisible = false
                    background.onWindowHidden()
                } else {
                    exitApplication()
                }
            },
            title = if (DesktopPaths.customDataDirectory == null) "Convx" else "Convx (prueba)",
            state = windowState,
            icon = remember { appIcon() },
            onPreviewKeyEvent = { event ->
                val controller = playbackRef
                if (controller == null || event.type != KeyEventType.KeyDown) return@Window false
                when {
                    event.key == Key.MediaPlayPause && !systemMediaControls -> { controller.togglePlayPause(); true }
                    (event.key == Key.MediaNext && !systemMediaControls) || (event.isCtrlPressed && event.key == Key.DirectionRight) -> {
                        controller.requestSkip(forward = true); true
                    }
                    (event.key == Key.MediaPrevious && !systemMediaControls) || (event.isCtrlPressed && event.key == Key.DirectionLeft) -> {
                        controller.requestSkip(forward = false); true
                    }
                    else -> false
                }
            },
        ) {
            window.minimumSize = java.awt.Dimension(1000, 640)
            window.background = java.awt.Color(0x12, 0x12, 0x12)
            LaunchedEffect(window) { applyDarkTitleBar(window) }
            LaunchedEffect(window, playbackRef) {
                val controller = playbackRef ?: return@LaunchedEffect
                val controls = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    WindowsMediaControls.attach(window.windowHandle) { button ->
                        java.awt.EventQueue.invokeLater {
                            when (button) {
                                WindowsMediaControls.Button.PLAY -> controller.play()
                                WindowsMediaControls.Button.PAUSE, WindowsMediaControls.Button.STOP -> controller.pause()
                                WindowsMediaControls.Button.NEXT -> controller.requestSkip(forward = true)
                                WindowsMediaControls.Button.PREVIOUS -> controller.requestSkip(forward = false)
                            }
                        }
                    }
                } ?: return@LaunchedEffect
                systemMediaControls = true
                kotlinx.coroutines.flow.combine(controller.playbackSnapshot, controller.queueSnapshot) { playback, queue ->
                    val track = playback.track
                    listOf(
                        track?.title, track?.artists?.joinToString(", "), track?.artworkUrl,
                        when {
                            track == null -> WindowsMediaControls.Status.STOPPED
                            playback.isPlaying -> WindowsMediaControls.Status.PLAYING
                            else -> WindowsMediaControls.Status.PAUSED
                        },
                        track != null,
                        queue.currentIndex in 0 until queue.entries.size - 1,
                    )
                }.distinctUntilChanged().collect { values ->
                    controls.update(
                        title = values[0] as String?,
                        artist = values[1] as String?,
                        artworkUrl = values[2] as String?,
                        status = values[3] as WindowsMediaControls.Status,
                        hasPrevious = values[4] as Boolean,
                        hasNext = values[5] as Boolean,
                    )
                }
            }
            val showWindow: () -> Unit = {
                java.awt.EventQueue.invokeLater {
                    mainVisible = true
                    if (window.extendedState and java.awt.Frame.ICONIFIED != 0) {
                        window.extendedState = window.extendedState and java.awt.Frame.ICONIFIED.inv()
                    }
                    window.isVisible = true
                    window.toFront()
                    window.requestFocus()
                }
            }
            DisposableEffect(window) {
                SingleInstance.onActivate = showWindow
                showWindowAction = showWindow
                onDispose {
                    SingleInstance.onActivate = null
                    showWindowAction = null
                }
            }
            ConvxDesktopApp(
                onPlaybackReady = { playbackRef = it },
                onTrayReady = { traySettings = it },
                background = background,
                onQuit = ::exitApplication,
            )
        }
        val trayController = playbackRef
        val settingsHolder = traySettings
        if (trayController != null && settingsHolder != null) {
            BackgroundTray(
                background = background,
                controller = trayController,
                settings = settingsHolder,
                onOpen = { showWindowAction?.invoke() },
                onQuit = ::exitApplication,
            )
        }
    }
}

@Composable
private fun ConvxDesktopApp(
    onPlaybackReady: (PlaybackController) -> Unit,
    onTrayReady: (com.convx.music.playback.presentation.PlaybackSettingsStateHolder) -> Unit,
    background: DesktopBackground,
    onQuit: () -> Unit,
) {
    val moduleEnvironment = remember { ModuleEnvironment(DesktopModuleStore()) }
    // BotGuard tokens let guests (no YouTube session) play full streams through the web clients.
    val webPoTokenProvider = remember { DesktopWebPoTokenProvider() }
    DisposableEffect(webPoTokenProvider) { onDispose { webPoTokenProvider.close() } }
    // Downloaded tracks play from disk (also offline) before any network resolve.
    val downloads = remember { DesktopDownloads() }
    DisposableEffect(downloads) { onDispose { downloads.close() } }
    // SMB / WebDAV sources: their tracks play through a local bridge, their covers load through Coil.
    val networkMusic = remember { DesktopNetworkMusic() }
    DisposableEffect(networkMusic) { onDispose { networkMusic.close() } }
    val integrations = remember { DesktopIntegrations() }
    DisposableEffect(integrations) { onDispose { integrations.close() } }
    val playStats = remember { DesktopPlayStats() }
    DisposableEffect(playStats) { onDispose { playStats.flush() } }
    // New versions from the GitHub releases: checked on start and every few hours; "Actualizar" by the logo.
    val updater = remember { DesktopUpdater() }
    DisposableEffect(updater) {
        updater.start()
        onDispose { updater.close() }
    }
    // Test aid (CONVX_DEV_AUTOUPDATE=1): download and install an offered update without clicks.
    if (System.getenv("CONVX_DEV_AUTOUPDATE") == "1") {
        val updateState by updater.state.collectAsState()
        LaunchedEffect(updateState) {
            when (val current = updateState) {
                is UpdateState.Available -> updater.download(current.info)
                is UpdateState.ReadyToInstall -> updater.install(onQuit)
                else -> Unit
            }
        }
    }
    coil3.compose.setSingletonImageLoaderFactory { context ->
        coil3.ImageLoader.Builder(context).components { add(networkMusic.artworkFetcher()) }
            .apply { if (DesktopSmoke.enabled) eventListener(SmokeArtworkListener) }
            .build()
    }
    SmokeReport("update") {
        when (val current = updater.state.value) {
            is UpdateState.Available -> "Available ${current.info.version}"
            is UpdateState.ReadyToInstall -> "ReadyToInstall ${current.info.version}"
            is UpdateState.Failed -> "Failed ${current.message}"
            else -> current::class.simpleName
        }
    }
    SmokeCommand("update-download") {
        val current = updater.state.value
        check(current is UpdateState.Available) { "no update offered ($current)" }
        updater.download(current.info)
    }
    val libraryDatabase = remember {
        buildMusicLibraryDatabase(Room.databaseBuilder<MusicLibraryDatabase>(DesktopPaths.file("client-library.db")))
    }
    val playbackSettingsDatabase = remember {
        buildPlaybackSettingsDatabase(
            Room.databaseBuilder<PlaybackSettingsDatabase>(DesktopPaths.file("client-playback-settings.db")),
        )
    }
    DisposableEffect(libraryDatabase, playbackSettingsDatabase) {
        onDispose {
            libraryDatabase.close()
            playbackSettingsDatabase.close()
        }
    }
    KoinApplication(application = {
        modules(
            libraryDataModule(libraryDatabase),
            playbackDataModule(playbackSettingsDatabase),
            playbackPresentationModule(),
            innertubeDataModule(webPoTokenProvider = webPoTokenProvider) {
                OfflineAudioStreamResolver(
                    downloads,
                    LocalAudioStreamResolver(networkMusic.resolver(ModuleAudioStreamResolver(moduleEnvironment.repository, it))),
                )
            },
            libraryCoreModule,
            musicAccountPresentationModule,
            catalogPresentationModule,
            desktopHostModule,
        )
    }) {
        // Content in the user's language and country (Windows settings), as the Android app does with
        // the system locale; set before anything asks YouTube for a page.
        val innertube = koinInject<com.music.innertube.InnertubeRepository>()
        remember(innertube) { innertube.locale = desktopContentLocale(); true }
        val playbackController = koinInject<PlaybackController>()
        LaunchedEffect(playbackController) { onPlaybackReady(playbackController) }
        SmokeReport("playback") {
            val snapshot = playbackController.playbackSnapshot.value
            mapOf(
                "phase" to snapshot.phase.name,
                "isPlaying" to snapshot.isPlaying,
                "title" to snapshot.track?.title,
                "positionMs" to snapshot.positionMs,
                "error" to snapshot.errorMessage,
            )
        }
        val playback by playbackController.playbackSnapshot.collectAsState()
        // Discord status and Last.fm scrobbles follow what plays.
        // The tray icon itself is composed by main(), outside the window (see traySettings there).
        val playbackSettings = koinInject<com.convx.music.playback.presentation.PlaybackSettingsStateHolder>()
        LaunchedEffect(playbackSettings) { onTrayReady(playbackSettings) }
        val listenTogether = remember(playbackController) { DesktopListenTogether(playbackController) }
        DisposableEffect(listenTogether) { onDispose { listenTogether.close() } }
        LaunchedEffect(playbackController, integrations) {
            playbackController.playbackSnapshot.collect { snapshot ->
                integrations.onPlayback(snapshot)
                playStats.onPlayback(snapshot)
                listenTogether.onPlayback(snapshot)
            }
        }
        val sleepTimer = remember(playbackController) { requireNotNull(playbackController.sleepTimer) }
        val sleepTimerState by sleepTimer.state.collectAsState()
        val accountHolder = koinInject<MusicAccountStateHolder>()
        val account by accountHolder.state.collectAsState()
        var showSignIn by remember { mutableStateOf(false) }
        var showModules by remember { mutableStateOf(false) }
        var showSleepTimer by remember { mutableStateOf(false) }

        LaunchedEffect(account.account, account.isWorking, account.message) {
            if (
                account.account is MusicAccountState.SignedIn ||
                account.account is MusicAccountState.ChoosingChannel ||
                (!account.isWorking && account.message != null)
            ) {
                showSignIn = false
            }
        }
        DisposableEffect(playbackController, accountHolder) {
            onDispose {
                moduleEnvironment.close()
                accountHolder.close()
                playbackController.release()
            }
        }

        val accountSubtitle = when (val accountState = account.account) {
            MusicAccountState.SignedOut -> "Invitado"
            is MusicAccountState.ChoosingChannel -> "Elige un canal de YouTube"
            is MusicAccountState.SignedIn -> accountState.account.name
        }
        val accountActionLabel = when (account.account) {
            MusicAccountState.SignedOut -> when {
                account.isRestoring -> "Comprobando…"
                account.isWorking -> "Iniciando sesión…"
                else -> "Iniciar sesión"
            }
            is MusicAccountState.ChoosingChannel -> "Cancelar"
            is MusicAccountState.SignedIn -> "Cerrar sesión"
        }

        val accountStatus = when (account.account) {
            MusicAccountState.SignedOut -> if (account.isRestoring) "Comprobando sesión…" else "Sin sesión"
            is MusicAccountState.ChoosingChannel -> "Elige un canal de YouTube"
            is MusicAccountState.SignedIn -> "YouTube Music"
        }

        ConvxDesktopTheme {
            DesktopAppShell(
                playbackController = playbackController,
                downloads = downloads,
                networkMusic = networkMusic,
                integrations = integrations,
                background = background,
                updater = updater,
                onQuit = onQuit,
                playStats = playStats,
                listenTogether = listenTogether,
                isSignedIn = account.account is MusicAccountState.SignedIn,
                accountName = (account.account as? MusicAccountState.SignedIn)?.let { accountSubtitle },
                accountStatus = accountStatus,
                accountActionLabel = accountActionLabel,
                accountActionEnabled = !account.isRestoring && !account.isWorking,
                onAccountAction = {
                    when (account.account) {
                        MusicAccountState.SignedOut -> showSignIn = true
                        is MusicAccountState.ChoosingChannel -> accountHolder.cancelSignIn()
                        is MusicAccountState.SignedIn -> {
                            accountHolder.signOut()
                            // Forget the Google session of the Convx browser profile so another account can be used.
                            BrowserSignIn().clearProfile()
                        }
                    }
                },
                onSignInRequested = { showSignIn = true },
                statusMessages = listOfNotNull(account.message),
                sleepTimerActive = sleepTimerState.isActive,
                onSleepTimer = { showSleepTimer = true },
                modulesContent = { contentModifier ->
                    ModulesScreen(
                        repository = moduleEnvironment.repository,
                        onPlay = { playbackController.playTrack(it) },
                        modifier = contentModifier,
                        embedded = true,
                    )
                },
            )
        }

        if (showSleepTimer) {
            ConvxDesktopTheme {
                DesktopSleepTimerDialog(
                    timer = sleepTimer,
                    playback = playback,
                    onDismiss = { showSleepTimer = false },
                )
            }
        }

        if (showSignIn) {
            DesktopSignInDialog(
                accountIsWorking = account.isWorking,
                onComplete = { cookie, visitorData, dataSyncId ->
                    accountHolder.completeWebSignIn(cookie, visitorData, dataSyncId)
                },
                onDismiss = {
                    accountHolder.cancelSignIn()
                    showSignIn = false
                },
            )
        }

        val channels = (account.account as? MusicAccountState.ChoosingChannel)?.channels.orEmpty()
        if (channels.isNotEmpty()) {
            DialogWindow(
                onCloseRequest = accountHolder::cancelSignIn,
                title = "Elige un canal de YouTube",
                state = rememberDialogState(size = DpSize(420.dp, 420.dp)),
            ) {
                LaunchedEffect(window) { applyDarkTitleBar(window) }
                ConvxDesktopTheme {
                    Column(
                        Modifier.fillMaxSize().background(Cx.Card).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CxText("Elige un canal de YouTube", size = 18.sp, weight = androidx.compose.ui.text.font.FontWeight.Bold)
                        CxText("Tu cuenta tiene varios canales.", size = 13.sp, color = Cx.SecondaryLabel, modifier = Modifier.padding(bottom = 8.dp))
                        channels.forEach { channel ->
                            androidx.compose.foundation.layout.Row(
                                Modifier.fillMaxWidth().height(48.dp)
                                    .cxClickable { accountHolder.selectChannel(channel.dataSyncId) }
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            ) {
                                SfIcon("person.crop.circle.fill", 22.dp, Cx.Accent)
                                CxText(channel.name, size = 15.sp, modifier = Modifier.padding(start = 12.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Logs every thread's stack when the UI thread stops responding, so freezes can be diagnosed. */
private fun startUiWatchdog() {
    Thread({
        var reported = false
        while (true) {
            val latch = java.util.concurrent.CountDownLatch(1)
            java.awt.EventQueue.invokeLater { latch.countDown() }
            val responsive = latch.await(4, java.util.concurrent.TimeUnit.SECONDS)
            if (!responsive && !reported) {
                reported = true
                System.err.println("[watchdog] UI thread blocked for 4s. Thread dump:")
                Thread.getAllStackTraces()
                    .entries
                    .sortedByDescending { it.key.name.startsWith("AWT-EventQueue") }
                    .forEach { (thread, stack) ->
                        if (stack.isEmpty()) return@forEach
                        System.err.println("\"${thread.name}\" ${thread.state}")
                        stack.take(60).forEach { System.err.println("    at $it") }
                    }
            }
            if (responsive) {
                if (reported) System.err.println("[watchdog] UI thread responsive again")
                reported = false
                Thread.sleep(2_000)
            } else {
                latch.await()
            }
        }
    }, "convx-ui-watchdog").apply { isDaemon = true; start() }
}

private fun appIcon(): androidx.compose.ui.graphics.painter.Painter? = runCatching {
    val stream = Thread.currentThread().contextClassLoader.getResourceAsStream("convx.png") ?: return null
    stream.use {
        androidx.compose.ui.graphics.painter.BitmapPainter(javax.imageio.ImageIO.read(it).toComposeImageBitmap())
    }
}.getOrNull()

/** A packaged GUI app has no console; keep diagnostics in %APPDATA%\Convx\convx.log. */
/** Where [redirectLogs] writes; shown in Settings. */
internal fun appLogFile(): java.nio.file.Path =
    (System.getProperty("convx.logDir")?.let { java.nio.file.Path.of(it) } ?: DesktopPaths.dataDirectory).resolve("convx.log")

private fun redirectLogs() {
    if (System.console() != null && System.getProperty("convx.logDir") == null) return
    runCatching {
        val logFile = appLogFile()
        Files.createDirectories(logFile.parent)
        if (Files.exists(logFile) && Files.size(logFile) > 5_000_000) Files.delete(logFile)
        val stream = PrintStream(Files.newOutputStream(logFile, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND), true, Charsets.UTF_8)
        System.setOut(stream)
        System.setErr(stream)
        stream.println("==== Convx ${java.time.LocalDateTime.now()} (Java ${System.getProperty("java.version")}) ====")
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            stream.println("Uncaught exception in ${thread.name}")
            error.printStackTrace(stream)
        }
    }
}

/**
 * YouTube content locale: the chosen [language]/[country] when set, otherwise the Windows locale
 * (e.g. es-CL → hl "es", gl "CL"), defaulting to en / US.
 */
internal fun desktopContentLocale(language: String? = null, country: String? = null): com.music.innertube.models.YouTubeLocale {
    val locale = java.util.Locale.getDefault()
    return com.music.innertube.models.YouTubeLocale(
        gl = country ?: locale.country.takeIf { it.length == 2 }?.uppercase() ?: "US",
        hl = language ?: locale.language.takeIf { it.isNotBlank() } ?: "en",
    )
}
