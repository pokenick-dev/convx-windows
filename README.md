<div align="center">
  <h1>Convx para Windows</h1>
  <p><strong>Port para Windows de <a href="https://github.com/cosmictaserdev-creator/Convx">Convx</a>, el reproductor de música open source para Android.</strong></p>
  <p>
    <a href="https://github.com/pokenick-dev/convx-windows/releases/latest">
      <img src="https://img.shields.io/github/v/release/pokenick-dev/convx-windows?style=for-the-badge&logo=windows&label=Descargar&color=FF2D55" alt="Descargar la última versión para Windows">
    </a>
  </p>
  <p>
    <img src="https://img.shields.io/badge/Windows-10%20%2F%2011%20(64%20bits)-0078D4?style=flat&logo=windows&logoColor=white" alt="Windows 10 y 11 de 64 bits">
    <img src="https://img.shields.io/github/license/pokenick-dev/convx-windows?style=flat" alt="Licencia GPL-3.0">
  </p>
  <img src="assets/screenshot-windows.png" width="900" alt="Convx para Windows mostrando resultados de búsqueda y el reproductor">
</div>

Convx es una app de Android (Kotlin, Jetpack Compose y Media3). Este repositorio la lleva a Windows como **app de escritorio en Kotlin sobre la JVM, con interfaz Compose Desktop (no Electron)**: el audio se decodifica con FFmpeg y reutiliza la capa compartida de Kotlin Multiplatform de la app original. El instalador incluye su propio Java, así que no hay que instalar nada aparte.

## Funciones

**Reproducción**
- YouTube Music con o sin cuenta: inicio, novedades, listas, radio, búsqueda, álbumes, artistas y playlists.
- Cola, aleatorio, repetir, saltar silencios, calidad de audio y temporizador para dormir.
- Crossfade y AutoMix entre canciones.
- Descargas para escuchar sin conexión.
- Letras sincronizadas de varios proveedores, con ajuste de desfase.

**Tu biblioteca**
- Inicio de sesión con tu cuenta de YouTube Music: canciones que te gustan, álbumes, artistas, historial y tus playlists (crear, renombrar, reordenar, quitar canciones).
- Música local de carpetas del PC.
- Música en red: servidores SMB (carpetas compartidas) y WebDAV.
- Estadísticas de lo que escuchas por semana, mes o año.

**Integración con Windows y extras**
- Controles multimedia de Windows: panel de volumen, teclas multimedia y carátula, aunque la ventana no tenga foco.
- Estado "Escuchando" en Discord.
- Scrobbling a Last.fm (si la versión se compiló con clave de API).
- Escuchar juntos: crea una sala y escucha sincronizado con otras personas.
- Sigue sonando al cerrar la ventana: queda un icono junto al reloj (o dentro de la flecha **^**). Un clic abre un mini reproductor, doble clic vuelve a abrir Convx y clic derecho muestra un menú con reproducir/pausar, siguiente, anterior y salir. Se puede desactivar en Ajustes → Ventana.
- Se actualiza sola: busca nuevas versiones en las releases de este repositorio y, con un clic en «Actualizar» junto al logo, descarga, verifica e instala la nueva versión.
- Una sola instancia: abrir Convx de nuevo trae la ventana al frente.

## Instalación

1. Descarga `Convx-<versión>.exe` desde [Releases](https://github.com/pokenick-dev/convx-windows/releases/latest).
2. Ábrelo. Se instala solo para tu usuario (no pide administrador) y crea accesos directos en el escritorio y en el menú Inicio.
3. El instalador no está firmado, así que Windows SmartScreen mostrará un aviso: pulsa **Más información → Ejecutar de todas formas**.

Requisitos: Windows 10 u 11 de 64 bits y Microsoft Edge, que ya viene con Windows. Convx lo abre sin ventana como motor de JavaScript para los tokens y firmas que pide YouTube (no usa WebView2); el inicio de sesión se hace en tu navegador predeterminado.

Después no hace falta volver a descargar nada: Convx busca versiones nuevas al abrirse y cada 6 horas, y cuando hay una aparece el botón «Actualizar» junto al logo. Al pulsarlo descarga la versión nueva, comprueba su huella SHA-256, la instala y se vuelve a abrir. En **Ajustes → Actualizaciones** ves tu versión, puedes buscar a mano y desactivar la búsqueda automática.

Tus datos (sesión, ajustes, descargas y registro) se guardan en `%APPDATA%\Convx`. La sesión se cifra con la protección de datos de Windows (DPAPI).

## Compilar

Requisitos: JDK 21.

```powershell
# Abrir la app en modo desarrollo
.\gradlew.bat -p clients/kmp :desktopHost:run

# Generar el instalador (.exe) en clients/kmp/desktopHost/build/compose/binaries/main/exe/
.\gradlew.bat -p clients/kmp :desktopHost:packageExe

# Pruebas automáticas (sin red)
.\gradlew.bat -p clients/kmp :desktopHost:test

# Prueba de humo: abre la app empaquetada y recorre lo básico (no toca tus datos)
.\scripts\smoke.ps1
```

Para incluir Last.fm, pon `LASTFM_API_KEY` y `LASTFM_SECRET` en un `local.properties` en la raíz del repositorio (no se sube a git).

Más detalles (diagnósticos, cómo probar sin tocar tu instancia, estructura del código e historial de problemas) en [docs/DESKTOP_HANDOFF.md](docs/DESKTOP_HANDOFF.md).

## Estructura

| Ruta | Qué contiene |
| --- | --- |
| `clients/kmp/desktopHost/` | **La app de Windows**: ventana, interfaz de escritorio, reproducción con FFmpeg, controles multimedia, descargas, integraciones e instalador. |
| `clients/kmp/` | Build de Kotlin Multiplatform que reúne los módulos compartidos. |
| `core/`, `feature/` | Módulos compartidos: cliente InnerTube, catálogo, cuenta, biblioteca, reproducción y letras. |
| `network-storage/` | Fuentes SMB y WebDAV. |
| `listen-together-server/` | Servidor de "Escuchar juntos" (Cloudflare Workers). |
| `app/` | La app original de Android, tal como viene del proyecto base. |

## Créditos

Este proyecto es un port de [Convx](https://github.com/cosmictaserdev-creator/Convx), creado por [Aryan (Cosmic Taser)](https://github.com/cosmictaserdev-creator). Todo el mérito de la app original es suyo; si te gusta, considera [apoyarlo en Ko-fi](https://ko-fi.com/cosmictaser).

Convx incluye código de otros proyectos open source; ver [NOTICE](NOTICE).

## Aviso legal

Convx es un proyecto independiente y no está afiliado, respaldado ni relacionado con YouTube, Google, Discord, Last.fm ni sus filiales. Algunas funciones usan interfaces no oficiales de terceros que pueden cambiar o dejar de funcionar. Cada usuario es responsable de cumplir las leyes y los términos de servicio aplicables.

Licencia: GNU General Public License v3.0, igual que el proyecto original. Ver [LICENSE](LICENSE).
