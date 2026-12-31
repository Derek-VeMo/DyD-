# Pulso Media

**Pulso Media** es una aplicación Android sin anuncios integrados para descargar videos y extraer audio a **MP3 (320 kbps)** directamente en tu teléfono, sin servidores externos ni configuración previa. La extracción usa yt-dlp y depende de que cada sitio permita acceder al contenido.

## Descarga directa

Descarga siempre la última versión desde este enlace:

**[Descargar Pulso Media (última versión)](https://github.com/Derek-VeMo/DyD-/releases/latest/download/app-debug.apk)**

## Funciones principales

- **Todo directo en tu teléfono:** Descarga y convierte videos HD y MP3 desde tu propia red, sin servidores externos.
- **Compartir desde sitios compatibles:** Toca *Compartir* en una app de video, elige **Pulso Media** y configura tu descarga.
- **Extracción rápida a MP3:** Botón dedicado accesible entre secciones para extraer audio a `320 kbps` en un solo toque.
- **Calidad real configurable:** Los formatos, resoluciones, pistas de audio y subtítulos se obtienen del extractor; no se ofrecen calidades ficticias.
- **Listas de reproducción:** Selección individual o por lotes de videos disponibles.
- **Transmisiones en vivo:** Captura configurable desde el inicio (DVR) o desde el momento actual.
- **Cola y biblioteca local:** Las descargas esperan en orden FIFO según el límite de concurrencia elegido. La tarjeta muestra el porcentaje recibido de yt-dlp, velocidad y ETA cuando están disponibles, además de estados separados de preparación y conversión. Incluye cancelación, reintento y acceso rápido a tus archivos en `Descargas/PulsoMedia`.
- **Diagnóstico de red:** Los errores DNS se reintentan de forma acotada y distinguen entre falta de conexión validada y problemas del DNS privado, VPN o bloqueadores. Las descargas siguen siendo locales: la app no usa un proxy ni un DNS externo para eludir la configuración del dispositivo.
- **Actualizaciones integradas:** Comprueba e instala nuevas versiones directamente desde Ajustes.

## Instalación y actualización

1. Toca el enlace de descarga directa de arriba para obtener el archivo `app-debug.apk`.
2. Ábrelo desde tus descargas en Android y confirma la instalación (acepta permitir instalaciones desde esta fuente si Android lo solicita).
3. Para futuras versiones, actualiza directamente desde **Ajustes → Buscar actualizaciones** o usando el mismo enlace de descarga.

> **Contenido exclusivo para miembros:** Pulso Media respeta los controles de acceso de YouTube. Los videos que requieren una membresía activa se identifican claramente y se omiten de forma segura.
