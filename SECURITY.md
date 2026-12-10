# Política de seguridad

## Versiones con soporte

Solo la [última versión publicada](https://github.com/pokenick-dev/convx-windows/releases/latest) recibe correcciones de seguridad. Antes de reportar algo, comprueba que el problema sigue ocurriendo en ella.

## Reportar una vulnerabilidad

**No abras un issue público** para una vulnerabilidad.

Repórtala en privado desde [GitHub Security Advisories](https://github.com/pokenick-dev/convx-windows/security/advisories/new).

Incluye:
- Una descripción de la vulnerabilidad y de su impacto.
- Los pasos para reproducirla (basta con un ejemplo mínimo).
- La versión de Convx para Windows y de Windows en la que la probaste.

Los reportes se responden en unos días, y la idea es publicar la corrección antes de hacer público el problema.

## Alcance

Cubre la app de escritorio para Windows (`clients/kmp/desktopHost`) y el código compartido de este repositorio. No cubre los servicios externos con los que habla la app (YouTube Music, Discord, Last.fm, etc.): los problemas de esos servicios se reportan a sus dueños. Los problemas de la app de Android van al [proyecto original](https://github.com/cosmictaserdev-creator/Convx).

La app guarda tu sesión y contraseñas de servidores cifradas con la protección de datos de Windows (DPAPI), en `%APPDATA%\Convx`.
