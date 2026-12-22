# Changelog

Todas las versiones de TurnoControl. Fechas en formato AAAA-MM-DD.

## [1.0.0] — 2026-12-22 — primera versión estable

Primera versión estable oficial. **Mismo código que la 0.4.1:** solo cambian `versionName` (1.0.0) y `versionCode` (6).
Sin funciones nuevas ni cambios de lógica, de base de datos (Room 5) o de formato de copia. Sigue sin permiso de
Internet y con la sincronización inactiva. Mismo identificador (`com.turnocontrol`) y misma clave de firma
(`cbc0537b…a10de7`): se instala encima de la 0.4.1, la 0.4.0 y la 0.3.0. El proyecto sigue en mantenimiento.
APK: SHA-256 `11507677…1c3d1453` ([notas](RELEASE_NOTES_1.0.0.md)).

### Pruebas
- Unitarias 444 / 401 / 444 (debug / release / verification), 0 fallos. Lint: 0 errores.
- Actualización 0.4.1 → 1.0.0 en un Samsung Galaxy A53 con Android 16: datos y ajustes idénticos antes y después, sin
  cierres ni ANR. Detalle y pruebas no repetidas: [docs/QA_FINAL_REPORT.md](docs/QA_FINAL_REPORT.md) §5.

## [0.4.1] — 2026-12-21 — versión de mantenimiento final

Versión de mantenimiento surgida de la auditoría final ([docs/FINAL_AUDIT.md](docs/FINAL_AUDIT.md)). Sin funciones
nuevas, sin cambios de base de datos (Room 5) ni de formato de copia. Sigue sin permiso de Internet y con la
sincronización inactiva. Misma clave de firma (`cbc0537b…a10de7`), `versionCode` 5: se instala encima de la 0.4.0 y de
la 0.3.0 conservando los datos. APK: SHA-256 `95151bf5…99e99c79` ([notas](RELEASE_NOTES_0.4.1.md)).

### Corregido
- Una tarifa escrita en notación científica (por ejemplo `1e999999999`) pasaba la validación y **cerraba la app** al
  guardar; `1e30` daba una estimación absurda. Ahora solo se aceptan decimales normales entre 0 y 100000 EUR/h.
- Al salir de Ajustes sin guardar, los cambios seguían en pantalla al volver a entrar y **parecían guardados**. Ahora,
  al abrir Ajustes desde Calendario o Resumen, se descartan los cambios no guardados (lo guardado se conserva tal como
  se escribió, con coma decimal).
- Si el archivo de preferencias se corrompía, el tema no se podía leer y **exportar o restaurar copias fallaba
  siempre**. Ahora se reinicia con los valores por defecto (solo guarda el tema oscuro).
- En el editor de turnos, un toque accidental fuera del diálogo **descartaba las horas elegidas**. Ahora solo se cierra
  con «Cancelar registro» o con «Atrás».
- Restaurar un archivo con un anidamiento extremo (miles de niveles) **cerraba la app**. Ahora se rechaza como copia no
  válida antes de leerlo (límite de 32 niveles; una copia real tiene 5).

### Pruebas
- 5 pruebas de regresión nuevas: unitarias 444 / 401 / 444 (debug / release / verification), instrumentadas 48/48 en
  emulador API 35 (antes de la corrección de anidamiento, que solo afecta a la lectura de copias y cubren las unitarias),
  actualización 0.4.0 → 0.4.1 con datos en modo avión. Detalle: [docs/QA_FINAL_REPORT.md](docs/QA_FINAL_REPORT.md).
- Validación del APK definitivo en un Samsung Galaxy A53 con Android 16 (2026-12-22): actualización desde 0.3.0
  con los datos intactos, alta, edición y borrado de turnos, ajustes, exportación, uso sin conexión, persistencia y
  registros sin cierres. Limitaciones conocidas en [docs/QA_FINAL_REPORT.md](docs/QA_FINAL_REPORT.md) §3.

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
