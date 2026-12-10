# Contribuir a Convx para Windows

Gracias por querer ayudar. Esta guía explica cómo compilar el proyecto y cómo se manejan los issues y pull requests.

Al participar aceptas el [Código de conducta](../CODE_OF_CONDUCT.md).

Este repositorio es el **port para Windows**. Si el problema o la idea es de la app de Android, va al [proyecto original](https://github.com/cosmictaserdev-creator/Convx).

## Empezar

1. Haz un fork del repositorio y clónalo.
2. Instala **JDK 21**.
3. Desde la raíz del repositorio, en PowerShell:

   ```powershell
   # Abrir la app en modo desarrollo
   .\gradlew.bat -p clients/kmp :desktopHost:run

   # Pruebas automáticas (sin red)
   .\gradlew.bat -p clients/kmp :desktopHost:test

   # Generar el instalador .exe
   .\gradlew.bat -p clients/kmp :desktopHost:packageExe
   ```

[docs/DESKTOP_HANDOFF.md](../docs/DESKTOP_HANDOFF.md) tiene el resto: cómo abrir una segunda copia sin tocar tus datos, diagnósticos de reproducción, pruebas con red y la estructura del código.

## Dónde está cada cosa

| Ruta | Qué es |
| --- | --- |
| `clients/kmp/desktopHost/` | La app de Windows: ventana, interfaz (`ui/`), reproducción con FFmpeg, descargas, integraciones e instalador. |
| `core/`, `feature/` | Módulos compartidos con Android e iOS: cliente de YouTube Music, catálogo, cuenta, biblioteca, reproducción y letras. Un cambio aquí afecta también a esas apps. |
| `network-storage/` | Fuentes SMB y WebDAV. |
| `listen-together-server/` | Servidor de "Escuchar juntos" (Cloudflare Worker, TypeScript). |
| `app/` | La app original de Android. |

## Issues

Usa los formularios de bug o de idea, y busca antes para no repetir. Para un error, adjunta el registro de la app: **Ajustes → Registro** lo abre (está en `%APPDATA%\Convx\convx.log`).

## Ramas y commits

- Crea la rama desde `main`: `feature/descripcion-corta` o `fix/descripcion-corta`.
- Los mensajes de commit empiezan con un tipo y un resumen corto: `feat:`, `fix:`, `perf:`, `refactor:`, `docs:`, `chore:`, `build:`. Explica el porqué en el cuerpo cuando no es obvio.
- Un commit, un propósito. No mezcles cambios de formato con cambios de comportamiento.

## Pull requests

1. Ábrelo contra `main` y con un solo propósito.
2. Prueba el cambio en la app (`:desktopHost:run`) antes de abrirlo; casi todos los errores son visuales.
3. Corre `:desktopHost:test` y añade una prueba si cambias lógica.
4. Corre la prueba de humo: `.\scripts\smoke.ps1`. Abre la app empaquetada con datos de prueba y recorre lo básico (música local, reproducir, cerrar con la X, icono junto al reloj, menú, actualización). Si tu cambio añade algo que una persona hace, añádele un paso.
5. Adjunta capturas para cualquier cambio visible.
6. Los textos de la interfaz van en español, como el resto de la app.
7. No subas secretos, claves, `local.properties` ni carpetas de compilación.

## Publicar una versión

Solo para quien mantiene el repositorio. Las apps instaladas se actualizan desde la release marcada como «latest», así que:

1. Sube `appVersion` en `clients/kmp/desktopHost/build.gradle.kts` en el mismo PR del cambio (la app la compara con la etiqueta de la release).
2. Tras el merge, desde `main`: `.\scripts\smoke.ps1 -Online` (tiene que pasar entera) y `.\gradlew.bat -p clients/kmp :desktopHost:packageExe`.
3. Prueba a mano lo que la prueba de humo no puede, con el `.exe` nuevo:
   - Instalarlo encima de la versión anterior: se actualiza en su sitio y conserva la sesión y los ajustes.
   - Con el ratón, con el icono dentro de la flecha **^** y la ventana cerrada: un clic abre el reproductor (y se queda abierto), un clic fuera lo cierra, doble clic abre la ventana y el clic derecho muestra el menú.
   - Si el cambio toca el inicio de sesión: iniciar sesión con el navegador predeterminado.
4. Crea la release con la etiqueta `vX.Y.Z` (no pre-release, no borrador), adjunta `Convx-X.Y.Z.exe` y pon su SHA-256 en las notas.

Las copias instaladas la ven en un máximo de 6 horas (o al momento con «Buscar ahora»). La app rechaza el archivo si su tamaño o su SHA-256 no coinciden con los de GitHub.

## Seguridad

No abras un issue público para una vulnerabilidad. Sigue [SECURITY.md](../SECURITY.md).
