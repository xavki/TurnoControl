# TurnoControl 0.4.1 — versión de mantenimiento final / final maintenance release

**Descarga / Download:** [TurnoControl-0.4.1-release-signed.apk](https://github.com/xavki/TurnoControl/releases/download/v0.4.1/TurnoControl-0.4.1-release-signed.apk)

| Archivo | Tamaño | SHA-256 |
|---|---|---|
| `TurnoControl-0.4.1-release-signed.apk` | 53 090 249 bytes | `95151bf5afd2cb1454eb83b960910ba70407b7404e6b6e012d7127a799e99c79` |
| `TurnoControl-0.4.1-release-signed.aab` | 28 278 079 bytes | `5fb8194ac96a05bb948b932cde83d7f8850dc9436a6faf167ca209250db727c4` |

---

## Español

Versión de mantenimiento surgida de la auditoría final y **última versión de TurnoControl**: el proyecto queda en
mantenimiento. **No añade funciones** ni cambia la base de datos o el formato de las copias de seguridad. Sigue
funcionando por completo sin cuenta, sin Internet y sin servidor.

### Correcciones
- Una tarifa escrita en notación científica (por ejemplo `1e999999999`) cerraba la app al guardar. Ahora solo se
  aceptan importes normales entre 0 y 100000 EUR/h, con hasta 4 decimales.
- Los cambios de Ajustes que no se guardaban parecían guardados al volver a entrar. Ahora se descartan al abrir
  Ajustes de nuevo.
- Un archivo de preferencias dañado impedía para siempre exportar o restaurar copias. Ahora se reinicia solo el tema.
- Un toque accidental fuera del editor de turnos borraba las horas elegidas. Ahora solo se cierra con «Cancelar
  registro» o «Atrás».
- Restaurar un archivo con un anidamiento extremo cerraba la app. Ahora se rechaza como copia no válida.

### Instalación
- **Encima de la 0.4.0 o la 0.3.0, sin desinstalar:** conserva todos los datos (misma firma, `versionCode` 5).
- Antes, por precaución: Ajustes › Copia de seguridad › Exportar.
- **Instalación nueva:** Android 8.0 o superior; abre el APK y permite la instalación desde esa fuente.

### Verificación
- Certificado de firma (SHA-256): `cbc0537bd1bfbcf2fce13d13e742141246455d8770522a4cb32d059996a10de7` (el mismo que la 0.3.0 y la 0.4.0).
- `versionCode` 5 · `versionName` 0.4.1 · único permiso: `com.turnocontrol.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (interno de Android).
- Probada en un **Samsung Galaxy A53 con Android 16** (22/12/2026): instalación encima de una 0.3.0 con datos,
  conservación de turnos y ajustes, alta, edición y borrado de turnos, ajustes, exportación de copias, uso sin conexión,
  persistencia tras cerrar la app y registros sin cierres ni ANR.

### Limitaciones conocidas
- En el dispositivo físico no se probaron: la restauración de una copia con la 0.4.1, el reinicio del teléfono, la
  vista semanal, la importación por OCR ni TalkBack. El reinicio y la restauración se cubrieron en el emulador y en
  las pruebas automáticas.
- Solo se probó en un dispositivo físico (Android 16) y en un emulador (Android 15).

Auditoría y pruebas: [docs/FINAL_AUDIT.md](docs/FINAL_AUDIT.md) · [docs/QA_FINAL_REPORT.md](docs/QA_FINAL_REPORT.md) · Cambios: [CHANGELOG.md](CHANGELOG.md).

---

## English

Maintenance release from the final audit and **the last TurnoControl release**: the project is now in maintenance.
**No new features**, no database or backup format change. It still works completely without an account, without
Internet and without a server.

Fixes: a rate typed in scientific notation crashed the app on save; unsaved settings looked saved when Ajustes was
reopened; a corrupt preferences file blocked backup export/restore for good; a stray tap outside the shift editor
discarded the chosen times; restoring an extremely nested file crashed the app.

Install on top of 0.4.0 or 0.3.0 without uninstalling: data is kept (same signing key, `versionCode` 5).
Signing certificate SHA-256: `cbc0537bd1bfbcf2fce13d13e742141246455d8770522a4cb32d059996a10de7`. The app interface is in Spanish.

Tested on a **Samsung Galaxy A53 with Android 16** (2026-12-22): upgrade over 0.3.0 with data, shifts and settings
kept, shift create/edit/delete, settings, backup export, offline use, persistence after closing the app, and no
crashes or ANRs in the logs. Known limitations: backup restore with 0.4.1, a phone reboot, the week view, OCR import
and TalkBack were not tested on the physical device; only one physical device (Android 16) and one emulator
(Android 15) were used.
