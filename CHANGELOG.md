# Changelog

Todas las versiones de TurnoControl. Fechas en formato AAAA-MM-DD.

## [0.4.0] — 2026-12-09 — versión definitiva

Versión de cierre del proyecto. **Funciona por completo sin cuenta, sin Internet y sin servidor.** El APK definitivo
no pide el permiso de Internet. La sincronización con cuenta está implementada y probada, pero queda **inactiva**: no
hay servidor de producción (decisión del propietario al cerrar el proyecto). Detalle: [docs/CIERRE_PROYECTO_0.4.0.md](docs/CIERRE_PROYECTO_0.4.0.md).

### Añadido
- Sincronización opcional con cuenta (inactiva en el APK definitivo): sesión con renovación de tokens, cliente HTTP
  mínimo (OkHttp 4.12.0 y kotlinx-serialization 1.8.1), alta cerrada con código por correo, conflictos sin
  sobrescrituras silenciosas, revisión tras restaurar una copia, eliminación de cuenta y «quitar los datos de este
  dispositivo».
- Las bajas médicas nunca salen del dispositivo: no se pueden enviar (error de programación) y el servidor las rechaza.
- Backend autoalojado (PostgreSQL, GoTrue, PostgREST y Caddy) con alta cerrada, script de operador para crear cuentas,
  plantillas de correo con código y respuesta de tiempo constante en `/recover`.

### Corregido
- `/recover` revelaba si un correo tenía cuenta (por el código de estado y por el tiempo de respuesta).
- `/logout` sin `scope` cerraba la sesión en todos los dispositivos.
- Al eliminar una cuenta creada por el operador quedaba su correo en el registro de auditoría del servidor.
- El aviso «Tu cuenta tiene otra versión de este día» no se actualizaba tras sincronizar.
- Textos de la pantalla de cuenta que prometían funciones no disponibles.

### Seguridad y privacidad
- El APK definitivo solo declara el permiso interno de Android `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`.
- Firmado con la misma clave de release que la 0.3.0 (`cbc0537b…a10de7`): se instala encima sin perder datos.

## [0.3.0] — 2026-11-25
Cuentas y sincronización en preparación (sin activar), copias de seguridad y estabilización. Ver
[RELEASE_NOTES_0.3.0.md](RELEASE_NOTES_0.3.0.md).

## [0.2.0]
Rediseño de la interfaz, vacaciones y baja médica. Ver [RELEASE_NOTES_0.2.0.md](RELEASE_NOTES_0.2.0.md).

## [0.1.0]
Primera versión: calendario de turnos, OCR local y estimación de nómina. Ver [RELEASE_NOTES_0.1.0.md](RELEASE_NOTES_0.1.0.md).
