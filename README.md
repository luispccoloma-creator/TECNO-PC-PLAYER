# TecnoPC Media
Reproductor Android de música y vídeos locales con LibVLC, interfaz oscura verde neón y enlace a GitHub Releases para buscar actualizaciones.

## Subir a GitHub
Sube el contenido de esta carpeta a la raíz de TECNO-PC-PLAYER. Conserva los secretos KEYSTORE_BASE64 y KEYSTORE_PASSWORD existentes. Para firmar la versión release agrega KEY_ALIAS (alias real de la clave) y, si difiere de la contraseña del almacén, KEY_PASSWORD. Nunca subas el .jks.

En Actions ejecuta Android APK. El resultado se descarga desde Artifacts. Para publicar una versión crea una etiqueta v1.0.0 y ejecuta el workflow.

## Estado
Proyecto fuente inicial, no compilado ni probado en un dispositivo. El botón de actualización abre la página de la última Release, no instala actualizaciones automáticamente. La interfaz aún no implementa el fondo dinámico desenfocado ni reproducción en segundo plano. El icono hacker está integrado como recurso Android a partir de la ilustración aprobada.

## Dependencia
LibVLC 3.7.8, licencia LGPL-2.1. Respeta sus condiciones de distribución.
