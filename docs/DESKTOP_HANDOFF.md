# Convx Desktop (Windows) — contexto para continuar

## Objetivo
Convx es una app Android (Kotlin, Compose, Media3; ~208k líneas en `app/`). Se está creando una **versión nativa de Windows reducida** reutilizando la capa Kotlin Multiplatform que ya existe en el repo. Entregable final: instalador `.exe` (Compose Desktop `packageExe`). Ahora mismo se prueba en **modo dev**.

Alcance inicial: navegar/Home, búsqueda, reproducir, cola, letras, temporizador, Modules, inicio de sesión. Después se añadieron descargas y el **bloque 5**: crossfade/AutoMix, música en red (SMB/WebDAV), Discord + Last.fm, Estadísticas y Escuchar juntos. Pendiente: instalador `.exe` probado y Spotify. Fuera de alcance: ecualizador.

## Cómo correr
Desde la raíz del repo (PowerShell):
```
.\gradlew.bat -p clients/kmp :desktopHost:run --console=plain
```
o doble clic en `run-dev.cmd` (mata la instancia previa con título "Convx" y escribe la salida de Gradle en `run-dev.log`).

Instalador: `.\gradlew.bat -p clients/kmp :desktopHost:packageExe` → `clients/kmp/desktopHost/build/compose/binaries/main/exe/`.

**Log de la app en dev**: `clients/kmp/desktopHost/build/logs/convx.log` (stdout/stderr redirigidos ahí; también `hs_err_pid*.log` si la JVM se cae). En la app instalada el log va a `%APPDATA%\Convx\convx.log`. Ajustes → "Registro" lo abre.

### Probar sin tocar la instancia que está abierta
La app en ejecución mantiene bloqueados (Windows) los `.jar` de `build/libs`. Para compilar y abrir otra copia en paralelo:
```
.\gradlew.bat -p clients/kmp :desktopHost:run "-Pconvx.buildDirName=build-test" "-Pconvx.dataDir=<carpeta>"
```
- `convx.buildDirName` (en `clients/kmp/build.gradle.kts`): todos los módulos compilan en `<módulo>/build-test` en vez de `build/`.
- `convx.dataDir`: bases de datos, sesión y log separados (la ventana se titula "Convx (prueba)"). Para probar con cuenta, copiar `%APPDATA%\Convx\session.bin` a esa carpeta (DPAPI: mismo usuario de Windows).
- Las carpetas `build-test*` se pueden borrar sin problema.

### Prueba de humo (`scripts/smoke.ps1`) — antes de cada PR y de cada release
```
.\scripts\smoke.ps1              # app empaquetada (createDistributable), ~1 min
.\scripts\smoke.ps1 -Online      # + buscar y reproducir en YouTube Music
.\scripts\smoke.ps1 -Target dev  # modo desarrollo (:desktopHost:run)
.\scripts\smoke.ps1 -Exe "$env:LOCALAPPDATA\Convx\Convx.exe"   # un Convx.exe ya instalado
```
Recorre lo que hace una persona y lo comprueba con el estado de la app **y** con las ventanas reales de Windows: arranque, instancia única, música local en una carpeta con tilde (Coil tiene que cargar la carátula `file:`), reproducir, cerrar con la X (sigue sonando, ventana oculta), un clic en el icono con la ventana cerrada (panel visible junto al reloj), otro clic lo cierra, menú del clic derecho (pausar y reanudar), doble clic (ventana sin panel), actualización ofrecida y descargada con SHA-256 contra un GitHub falso local, y salir. Deja capturas, registro e `informe.md` en `%TEMP%\convx-smoke\<fecha>` (se borra si todo pasa, salvo con `-Keep`). No toca `%APPDATA%\Convx` ni el Convx instalado, no mueve el ratón; suena un tono a -40 dB.
- Si Windows no deja ejecutar scripts: `powershell -ExecutionPolicy Bypass -File scripts\smoke.ps1`.
- Funciona con el control remoto de la app (`DesktopSmoke.kt`): solo con `CONVX_SMOKE_DIR`, la app ejecuta los comandos de `commands.txt` (`tray-click`, `tray-double`, `tray-menu <texto>`, `page <Destination>`, `local-folder <ruta>`, `play-local`, `play <búsqueda>`, `update-download`, `quit`) por el mismo código que el clic real, y escribe `state.json` cada 0,5 s (ventana, panel, menú, reproducción, música local, actualización y contadores de carátulas de Coil). Los valores se leen del estado vivo, no de la composición: una ventana oculta deja de recomponer.
- Comprobado que atrapa los bugs reales: con el icono otra vez dentro de la ventana (bug de la 2.0.6) y con la URI `File.toURI()` de las carátulas, falla en «Música local», «Un clic en el icono» y «Clic derecho» (el menú tampoco se actualizaba con la ventana oculta).
- No cubre lo que necesita un clic físico (el foco del panel desde la flecha «^», el inicio de sesión en un navegador real) ni el instalador: eso va en la lista de release de `.github/CONTRIBUTING.md`.

### Pruebas automáticas (`clients/kmp/desktopHost/src/test`)
```
.\gradlew.bat -p clients/kmp :desktopHost:test                  # 155 pruebas locales (sin red)
.\gradlew.bat -p clients/kmp :desktopHost:test -Pnetwork=true   # + las de YouTube real
.\gradlew.bat -p clients/kmp :desktopHost:test -PlistenTogether=ws://127.0.0.1:8787   # + Escuchar juntos contra el servidor local
```
Suite completa del build KMP (2026-12-08): 310 pruebas, 0 fallos, 16 omitidas (las que necesitan red o servidor). Para `-PlistenTogether`: en `listen-together-server/`, `npm ci` y `npx wrangler dev --local --port 8787 --ip 127.0.0.1`.
- `NetworkMusicTest` — servidor WebDAV falso (JDK `HttpServer`, auth básica): explorar, portadas, escanear, reproducir por el puente HTTP local + FFmpeg y saltar (petición `Range`), contraseña incorrecta, persistencia DPAPI y archivo corrupto. `NetworkMusicUiTest` — página y diálogo de servidor.
- `IntegrationsTest` — Discord (IPC falso) y Last.fm (API falsa que comprueba la firma md5): estado, limpiar al pausar, reconexión, regla de scrobble (mitad o 4 min, > 30 s), cola pendiente, sesión revocada (error 9).
- `StatsUiTest` — conteo de escuchas (30 s), periodos, resumen y página. `ListenTogetherTest` (gated) — anfitrión + invitado reales contra `wrangler dev`. `SidebarScrollTest` — degradado de la barra lateral al desplazarse (imagen renderizada).
- `DesktopDownloadsTest` — gestor de descargas contra un servidor HTTP local que imita googlevideo (tramos, URL caducada 403, servidor sin `Range`, errores, cancelación, 2 en paralelo, reinicio, índice corrupto, archivo bloqueado por el reproductor, cambio de formato, orden de álbum).
- `DownloadsUiTest` — menús (Descargar / Cancelar / Quitar) y la página «Descargas» renderizada con Compose.
- `RealDownloadTest` — «Descargar» de un álbum real por `DesktopEntryActions`, cada archivo decodificado hasta el final y reproducido desde disco.
- `PlaybackBehaviourTest` — controlador y deck FFmpeg reales con WAV generados (volumen 0): repetir off/todo/una, aleatorio (y su orden original tras reiniciar), saltar silencios, calidad, «Reintentar audio».
- `EntryActionsTest` — colocación en la cola (a continuación / al final / duplicados), álbum/playlist desde el menú, enlaces al portapapeles, suscripción, quitar del historial.
- `PlaylistEditorTest` — quitar/mover/renombrar/borrar contra un YouTube simulado que aplica las ediciones; playlists de varias páginas, canciones ocultas, clics rápidos en orden, rechazos.
- `MenusSettingsUiTest` — contenido de todos los menús, cabecera de playlist propia, flechas, Ajustes (interruptores y calidad), diálogos.
- `SettingsPersistenceTest` — ajustes y aleatorio/repetir en la base SQLite real, ida y vuelta.
- `RealMenusSettingsTest` (-Pnetwork) — calidad baja/alta, filtro explícito, radio de artista, letras, playlists >100 canciones completas, y edición de una playlist **privada temporal** en la cuenta guardada (se crea y se borra); además: estado «Me gusta» real (`likeButtonRenderer.likeStatus`) en filas de álbum y en el reproductor, artistas suscritos marcados como tales, y la búsqueda separa episodios de podcast de «Canciones».
- Ronda manual en la app (capturas, 2026-12-07): menús de canción/álbum/artista/reproductor, letras con desfase, Ajustes persistentes, y en una playlist propia temporal: añadir un álbum entero, mover, quitar, renombrar, borrar (cuenta restaurada después). Al crear una playlist desde el selector aparece al momento en la barra lateral y se resincroniza a los 4 s.
- Probar sin conexión: `-Pconvx.sysProps=https.proxyHost=127.0.0.1,https.proxyPort=9,http.proxyHost=127.0.0.1,http.proxyPort=9` en `:desktopHost:run` (propiedades de sistema separadas por comas; el `run` de Compose ignora `jvmArgs` añadidos).

### Diagnósticos sin interfaz (`clients/kmp/desktopHost`)
- `:desktopHost:diagResolve [-PvideoId=<id>] [-Psession=true] [-Ppotoken=true] [-Plyrics=true -Ptitle=… -Partist=… -PdurationMs=…]` — resuelve una pista con el resolver real, la decodifica 3 s con FFmpeg e imprime el trace `[stream]` de cada cliente; con `-Plyrics` lista qué devuelve cada proveedor de letras.
- `:desktopHost:diagSmtc` — prueba aislada de los controles multimedia de Windows (ventana vacía + metadatos de ejemplo + imprime los botones pulsados).

## Estructura relevante
- Build KMP: `clients/kmp/` (settings propio, `-p clients/kmp`). Los módulos compartidos viven en `feature/*`, `core/*` y se incluyen con `projectDir` desde `clients/kmp/settings.gradle.kts`.
- **Módulo `clients/kmp/desktopHost/`** (Kotlin JVM + Compose Desktop) — todo el código de escritorio:
  - `Main.kt` — `application { Window }`, Koin, instancia única, controles multimedia de Windows, redirección de logs y **watchdog del hilo de UI** (si el EDT no responde 4 s, vuelca stacks al log). Atajos: teclas multimedia (si el SMTC no está activo) y Ctrl+←/→. Instala `innertubeStreamTrace` (líneas `[stream]` en el log) y `DesktopStreamChallenges.solver`.
  - `DesktopPlaybackController.kt` — implementa `PlaybackController` (modelado sobre el de iOS, sin crossfade/EQ). Cola, checkpoint (guarda también la duración de la pista actual para restaurar la barra al reabrir), sleep timer. Mensajes de error en español según `AudioStreamUnavailableException.reason`; recuerda 30 min las pistas que YouTube rechaza (salvo "requiere cuenta") y salta a la siguiente de la cola.
  - `FfmpegAudioDeck.kt` — reproducción con JavaCV/FFmpeg (MP4/AAC y WebM/Opus → PCM 16-bit estéreo 48 kHz → `javax.sound`). Hilo propio con stack de 64 MB, `threads=1`, **sin `FFmpegLogCallback`** (callbacks desde hilos nativos crashean la JVM en Windows).
  - `BrowserSignIn.kt` + `DesktopSignIn.kt` — login por DevTools Protocol con un perfil propio del navegador (`%APPDATA%\Convx\signin-profile`). `installedChromiumBrowsers()` (Edge primero) se comparte con `HeadlessChromium`.
  - `DesktopPlatform.kt` — rutas (`%APPDATA%\Convx`, o `convx.dataDir`) y `SecureSessionStore` con DPAPI.
  - `DesktopLyrics.kt` — letras en el reproductor grande: `LyricsStateHolder(desktopLyricsSources(innertube))`, posición como estado de Compose redibujada por fotograma (`SmoothPlaybackClock`), textos en español.
  - `DesktopSleepTimer.kt` — temporizador como diálogo de escritorio (no la hoja de iOS).
  - **Motor JS (Edge sin ventana)**:
    - `HeadlessChromium.kt` — lanza Edge/Chrome `--headless=new` con perfil temporal (`%TEMP%\convx-botguard-*`, se limpia) y `CdpConnection` (DevTools: llamadas por id, `Runtime.evaluate` con promesas, interceptación `Fetch`).
    - `DesktopWebPoTokenProvider.kt` — PO tokens de BotGuard con el mismo `po_token.html` que Android (copiado desde `clients/kmp/shared/.../composeResources/files/po_token.html` por `processResources`). Página servida en `https://www.youtube.com/convx-botguard` vía `Fetch`, sin red. Se cierra tras 5 min sin uso.
    - `DesktopSignatureSolver.kt` — resuelve `sig` y `n` de las URLs cifradas con **yt-dlp/ejs 0.8.0** (`src/main/resources/ejs/`, Unlicense, ver su README con hashes) dentro de un **Web Worker** (sin DOM: en la página el player toma otro camino y hasta navega). Usa la variante `tv` del player (`tv-player-ias.vflset/tv-player-ias.js`), como yt-dlp; la `main` falla al prepararse. Prepara el player una vez por versión (~0,9 s).
  - `DesktopDownloads.kt` — descargas para escuchar sin conexión: resuelve la pista igual que al reproducir, baja el audio en tramos de 2 MiB con `Range` (reanuda y vuelve a resolver si la URL caduca con 403/410), 2 a la vez, y guarda audio + portada + `index.json` en `%APPDATA%\Convx\downloads`. `OfflineAudioStreamResolver` (el primero de la cadena en `Main.kt`) reproduce el archivo del disco si la pista está descargada. UI: página «Descargas» (`ui/Downloads.kt`), «Descargar / Cancelar descarga / Quitar descarga» en los menús de canción, «Descargar» en álbumes y playlists, marca en las filas. Diagnóstico: `:desktopHost:diagDownload [-PvideoId=<id>]`.
  - `DesktopNetworkMusic.kt` + `ui/NetworkMusic.kt` — «Música en red»: servidores SMB/WebDAV (`network-storage`), credenciales con DPAPI (`network-sources.bin`), FFmpeg lee los archivos por `NetworkMediaHttpServer` en 127.0.0.1 con `Range`.
  - `DesktopIntegrations.kt` — estado en Discord (IPC por `\\.\pipe\discord-ipc-N`, todo en un hilo) y Last.fm (ahora suena + scrobbles, sesión en `integrations.bin` con DPAPI). Las claves de Last.fm se leen de `local.properties` (`LASTFM_API_KEY`/`LASTFM_SECRET`) solo en `run`; sin claves la opción aparece desactivada.
  - `DesktopPlayStats.kt` + `ui/Stats.kt` — «Estadísticas»: escuchas en `stats.jsonl`, periodos semana…todo, artistas y canciones más escuchados.
  - `DesktopListenTogether.kt` + `ui/ListenTogether.kt` — «Escuchar juntos» con el servidor `listen-together-server` (Worker de Cloudflare): crear/unirse, el anfitrión aprueba, sincroniza pista/play/pausa/salto (solo YouTube Music), corrige desfase > 1,5 s, reconecta. Servidor: `-Dconvx.listenTogether.server` o el selector de la página.
  - `WindowsMediaControls.kt` — System Media Transport Controls por COM/WinRT con JNA (vtables a mano, hilo MTA propio): título/artista/portada/estado en el panel multimedia de Windows y botones/teclas multimedia aunque la ventana no tenga foco. Probado con `diagSmtc` y en la app.
  - `SingleInstance.kt` — un Convx por carpeta de datos (lock + socket local); la segunda ejecución trae la ventana al frente y sale.
  - `DiagResolve.kt`, `DiagSmtc.kt` — diagnósticos (ver arriba).
  - **`ui/`** — interfaz propia de Windows (reemplaza a `ConvxMusicClientShell` + `MusicBrowserScreen`, que ya no se usan en escritorio):
    - `DesktopTheme.kt`, `DesktopSidebar.kt` (incluye Ajustes), `DesktopBrowser.kt`, `DesktopPlayer.kt` (`ThinSlider`, `QueuePanel`), `WindowsChrome.kt`.
    - `DesktopAppShell.kt` — navegación, búsqueda, reproductor completo con letras (💬), cola lateral dentro del reproductor, "Me gusta" del tema actual (`CatalogLibraryActionStateHolder` + estado `isInLibrary` recordado al encolar), página de Ajustes.
    - `DesktopSettings.kt` — Ajustes: cuenta, volumen, temporizador, carpeta de datos, registro, versión.
    - Ganchos de desarrollo: `CONVX_DEV_QUERY`, `CONVX_DEV_OPEN`, `CONVX_DEV_PAGE`, `CONVX_DEV_PAUSE`.
  - `build.gradle.kts` — deps (javacv/ffmpeg `windows-x86_64`, jna-platform, `lyrics-core`/`lyrics-data`), `javaHome` = toolchain JDK 21, `jvmArgs -Xmx1g -Xss16m`, nativeDistributions Exe/Msi, tareas `diagResolve`/`diagSmtc`, `convx.logDir`/`convx.dataDir` para tareas `JavaExec`.

### Cambios en código compartido (afectan también a Android/iOS)
- `core/innertube`:
  - `InnertubePlatform.desktop.kt` — **OkHttp en vez de Ktor CIO** (CIO rechaza cabeceras > 8 KiB de music.youtube.com → los invitados nunca obtenían `visitorData`). Respaldo `DesktopStreamChallenges` para firma/`n`/`signatureTimestamp` cuando NewPipe falla (y salta NewPipe 30 min tras un fallo).
  - `mappers/AccountMapper.kt` — `visitorData` se busca en profundidad en `sw.js_data` (YouTube cambió el anidamiento).
  - `InnertubeAudioStreamResolver.kt` — invitados piden `visitorData` antes del primer cliente; PO token de streaming ligado al **`dataSyncId` con sesión** (a `visitorData` sin sesión); `AudioStreamUnavailableException` con motivo; trace opcional `innertubeStreamTrace`.
  - `AudioStreamProbe.kt` — trace del código HTTP del probe. `pages/NewPipe.kt` — trace de errores de NewPipe.
  - `models/MusicResponsiveListItemRenderer.kt` + `YTItem.kt` + `pages/PlaylistPage.kt`/`AlbumPage.kt` — canciones en gris de YouTube (`MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT`) → `isPlayable = false`.
- `core/hig/CupertinoSlider.kt` — la animación interna se recrea si cambia `valueRange` (la barra quedaba llena al llegar la duración).
- `feature/playback/presentation`:
  - `PlaybackPlayerSurfaces.kt` — huecos opcionales en `PlaybackFullPlayer`: `lyricsContent`, `queueContent`, `isLiked/onToggleLike`; valor del slider siempre dentro del rango (crash `Size(… x 6) is out of range`).
  - `PlaybackLyrics.kt` — rediseño: estrofas en bloques, énfasis por línea, skeleton, bordes difuminados, recarga por icono, vuelta automática a la línea actual (4 s) con píldora de flecha dinámica, `LyricsStrings` para traducir.
  - `LyricsStateHolder.kt` — descarta documentos que no son letra (líneas > 300 caracteres o < 3 líneas).
  - `PlaybackSleepTimerSheet.kt` — el backdrop del slider ya no contiene al slider (recursión infinita en Skia → `0xC00000FD`).
- `feature/catalog/presentation/MusicBrowserScreen.kt` — claves únicas en `LazyColumn`; `textStyle` visible en los campos de texto.
- `clients/kmp/build.gradle.kts` — opción `convx.buildDirName`.

## Historial de problemas y estado
1. ✅ Compila en Windows (Gradle 9.8.2, Kotlin 2.4.20, Compose MP 1.12.1, JDK 21 por toolchain).
2. ✅ Crash `0xC00000FD`: no era NewPipe/Rhino sino el slider con efecto cristal del temporizador (backdrop que se contenía a sí mismo).
3. ✅ Búsqueda, letras, temporizador, cola, restauración al reabrir, "Me gusta", ajustes.
4. ✅ Reproducción **sin sesión** (VISIONOS con `visitorData`; respaldo WEB_REMIX + PO token + solver).
5. ✅ Pistas con URLs cifradas (p. ej. "OHH BABY") suenan con cuenta por WEB_REMIX a 256 kbps.
6. ✅ Controles multimedia de Windows e instancia única.
7. Conocido: si YouTube cambia el player de forma que ejs 0.8.0 no lo entienda, actualizar `resources/ejs/` a una versión nueva (yt-dlp fija la versión que soporta en su `pyproject.toml`). El camino invitado WEB_REMIX + PO token no se ha visto de punta a punta porque VISIONOS resuelve antes.
8. Avisos inofensivos: Skiko 0.9.4.2 (coil) vs 0.150.1, warnings de iOS/AGP, SLF4J sin proveedor.
9. ✅ Bloque 5 probado en la app (2026-12-08): WebDAV real (servidor Python local), Discord real, Estadísticas con escuchas reales, Escuchar juntos con un invitado Node contra `wrangler dev`. Sin probar de verdad: Last.fm (faltan claves de API) y SMB (sin permisos de administrador para crear un recurso compartido). Conocido: una pista ya precargada de un servidor que se acaba de quitar todavía suena.

10. ✅ Instalador (2026-12-08): `packageExe` → `Convx-2.0.4.exe` (~200 MB, WiX lo baja Compose). Probado: instalación silenciosa (`Convx-2.0.4.exe /qn INSTALLDIR=<carpeta>`), 508 archivos, accesos directos en el escritorio y el menú Inicio, desinstalación limpia (`msiexec /x {ProductCode} /qn`, que no borra `%APPDATA%\Convx`). La imagen de la app (`createDistributable`) arrancada con `-Dconvx.dataDir` añadido a `app/Convx.cfg`: busca, resuelve (VISIONOS), decodifica AAC con FFmpeg, SMTC conectado, log en la carpeta de datos. Lleva `po_token.html` y `ejs/`. Las claves de Last.fm entran como `lastfm.properties` (tarea `writeLastFmKeys`) solo si están en `local.properties`.
    - Gancho extra: `CONVX_DEV_PLAY=1` (con `CONVX_DEV_QUERY`) reproduce la primera canción de los resultados; con `CONVX_DEV_PAUSE=1` se pausa al empezar.

11. ✅ Primer QA (2026-12-10, v2.0.5): carátulas de música local (la URI `file:/C:/…` de `File.toURI` no la abre Coil; ahora `Path.toUri().toASCIIString()`, también en Descargas; más nombres e imágenes de carpeta), inicio de sesión con Opera GX (sin `--app`; si el navegador no muestra la página de Google, se abre por DevTools — probado con Edge simulado, no con Opera real), y segundo plano: la X oculta la ventana, icono en el área de notificación con mini reproductor (`DesktopBackground.kt`, `ui/MiniPlayer.kt`, ajuste en Ajustes → Ventana, `window.json`). La versión se define una sola vez (`appVersion` en `build.gradle.kts`) y la app la lee de `jpackage.app-version`.

12. ✅ Auto-actualización (`DesktopUpdater.kt`, `ui/Updates.kt`): consulta `api.github.com/repos/pokenick-dev/convx-windows/releases/latest` al abrir (15 s) y cada 6 h; si la etiqueta `vX.Y.Z` es mayor que `jpackage.app-version`, aparece «Actualizar» junto al logo. Descarga el `.exe` de la release a `%TEMP%\convx-update`, comprueba tamaño y el SHA-256 que da GitHub (`digest`), y al instalar escribe `install-update.ps1`: espera a que Convx se cierre, ejecuta el instalador con `/passive INSTALLDIR=<carpeta actual>` y vuelve a abrir Convx. Ajustes → Actualizaciones: estado, «Buscar ahora» y el interruptor automático (`updates.json`). En dev solo avisa (no hay `jpackage.app-path`).
    - **Publicar una versión**: subir `appVersion` en `clients/kmp/desktopHost/build.gradle.kts` (o `-PappVersion=X.Y.Z`), `packageExe`, crear la release con etiqueta `vX.Y.Z` (no pre-release) y adjuntar el `.exe`. Las apps instaladas la ven en ≤ 6 h.
    - Probado de punta a punta (2026-12-10): 2.0.5 instalada en una carpeta temporal + GitHub falso local que ofrecía 2.0.6 → descargó, se cerró, instaló encima (solo queda 2.0.6 registrada) y se reabrió; la 2.0.6 no volvió a actualizarse. Ayudas de prueba: `CONVX_UPDATE_API` (servidor), `CONVX_DATA_DIR` (carpeta de datos que hereda el reinicio), `CONVX_DEV_AUTOUPDATE=1` (descarga e instala sin clics).

13. ✅ Icono de la bandeja (2026-12-10, v2.0.6): Windows 11 deja los iconos nuevos dentro de la flecha «^», y al abrir el panel desde ahí perdía el foco al instante y se cerraba. Ahora: un clic abre/cierra el mini reproductor (espera el intervalo de doble clic de Windows, `awt.multiClickInterval`), doble clic abre la ventana sin que aparezca el panel (`TrayClickRouter`), clic derecho muestra el menú nativo (Abrir Convx, Reproducir/Pausar, Siguiente, Anterior, Salir; `TrayMenu`). Si el panel pierde el foco en su primer segundo, lo recupera en vez de cerrarse. Probado con el ratón real desde la flecha: un clic → panel que se queda y se cierra al hacer clic fuera; doble clic → ventana al frente, panel nunca visible; clic derecho → menú.
    - Publicada como release v2.0.6; la 2.0.5 instalada del usuario la encontró y se actualizó sola (primera actualización real desde GitHub).

14. ✅ Mini reproductor con la ventana cerrada (2026-12-10, v2.0.7): con la ventana escondida en la bandeja, el clic en el icono no abría nada. Causa: el icono y el panel se componían dentro de la ventana principal, y Compose deja de recomponer el contenido de una ventana oculta, así que `panelOpen = true` nunca creaba el diálogo. Ahora `BackgroundTray` se compone en `main()`, a nivel de `application`, fuera de la ventana (`ConvxDesktopApp` solo entrega `PlaybackSettingsStateHolder` con `onTrayReady`; abrir la ventana pasa por `showWindowAction`). Probado con la app con la ventana escondida: un clic → el panel aparece y se dibuja completo; doble clic → la ventana vuelve y el panel no aparece.
    - Publicada como v2.0.7. El gancho `CONVX_DEV_TRAY_CLICK` de esta corrección se sustituyó por la prueba de humo (punto 15).

15. ✅ Prueba de humo (2026-12-10): `scripts/smoke.ps1` + `DesktopSmoke.kt` (ver «Prueba de humo» arriba). Nace de cuatro bugs seguidos que los tests no veían porque estaban entre la app y Windows (Coil, foco, ventana oculta). Pasa entera en la app empaquetada, con `-Online` y en `-Target dev`. Visto de paso: la página «Música local» decía «1 canciones» (corregido en el punto 16).

16. ✅ Versión 2.0.8 (2026-12-10): singular con una sola canción (`Plurals.kt`: `count()` / `songs()`) en Música local, Descargas, el diálogo de borrar descargas, los avisos de la cola y de descarga y el progreso del escaneo; `PluralsTest`, y `EntryActionsTest` ya no da por bueno «1 ya estaban en la cola». Documentación: el README dice qué es la app (Kotlin/JVM con Compose Desktop, no Electron; Edge sin ventana como motor de JavaScript, no WebView2), este archivo y `AGENT_CONTRIBUTION_GUIDE.md` pasan a `docs/`, y el repo tiene *topics*. Prueba de humo con `-Online`: 12/12.
    - Alerta de *secret scanning* «Google API Key» (cerrada como *Won't fix*): es `GOOGLE_API_KEY` de los `*WebPoTokenProvider.kt` (y `PoTokenWebView.kt` de Android), la clave pública que usa la web de YouTube para BotGuard (`/api/jnn/v1/Create` y `GenerateIT`). Viene del proyecto original y va en el JavaScript que YouTube entrega a cualquier navegador; no es nuestra, no se puede revocar y sin ella no hay reproducción sin sesión. Lo mismo vale para la clave de `core/innertube/.../InnerTube.kt`. Si GitHub vuelve a avisar por estas claves, no es una filtración.

## Próximo paso
1. Spotify.
2. Opcional: firmar el `.exe` (sin firma, SmartScreen avisa al instalar).
