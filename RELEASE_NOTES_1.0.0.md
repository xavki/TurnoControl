# TurnoControl 1.0.0 — primera versión estable / first stable release

**Descarga / Download:** [TurnoControl-1.0.0-release-signed.apk](https://github.com/xavki/TurnoControl/releases/download/v1.0.0/TurnoControl-1.0.0-release-signed.apk)

| Archivo | Tamaño | SHA-256 |
|---|---|---|
| `TurnoControl-1.0.0-release-signed.apk` | 53 090 245 bytes | `11507677563a8abac02b34289500befe032fe7be1a2c9510e28c8b021c3d1453` |
| `TurnoControl-1.0.0-release-signed.aab` | 28 277 297 bytes | `040f4aaf7976dffb49432dba5389f4181726f87ee7b90c9b2d7b0eba78ff9b75` |

---

## Español

**Primera versión estable oficial de TurnoControl.** Es el mismo código que la 0.4.1, con el número de versión 1.0.0:
**no añade funciones ni cambia la lógica**, la base de datos o el formato de las copias de seguridad. Funciona por
completo sin cuenta, sin Internet y sin servidor. El proyecto sigue en mantenimiento: solo se publicarán correcciones
de errores que afecten a la estabilidad o a los datos.

### Qué incluye
- Calendario mensual y semanal con días de trabajo, libres, vacaciones y baja médica.
- Turnos normales, partidos y nocturnos, con horas extra declaradas.
- Resumen por mes y por año, y estimación bruta de nómina con tus tarifas.
- Importación de horarios desde una foto con OCR en el propio dispositivo, con revisión antes de guardar.
- Copia de seguridad y restauración en un archivo que eliges tú. Tema claro y oscuro.

### Instalación
- **Encima de la 0.4.1, la 0.4.0 o la 0.3.0, sin desinstalar:** misma firma y `versionCode` superior (6). Desinstalar
  borra los datos.
- Antes, por precaución: Ajustes › Copia de seguridad › Exportar.
- **Instalación nueva:** Android 8.0 o superior; abre el APK y permite la instalación desde esa fuente.

### Verificación
- Certificado de firma (SHA-256): `cbc0537bd1bfbcf2fce13d13e742141246455d8770522a4cb32d059996a10de7` (el mismo desde la 0.3.0).
- `com.turnocontrol` · `versionCode` 6 · `versionName` 1.0.0 · único permiso: `com.turnocontrol.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (interno de Android).
- Pruebas unitarias: 444 / 401 / 444 (debug / release / verification), 0 fallos. Android Lint: 0 errores.
- Actualización **0.4.1 → 1.0.0** probada con este APK en un **Samsung Galaxy A53 con Android 16** (22/12/2026): los
  datos y ajustes exportados antes y después son idénticos, y la app arranca sin cierres ni ANR.

### Limitaciones conocidas
- Las pruebas instrumentadas y las actualizaciones desde la 0.3.0 y la 0.4.0 no se repitieron con la 1.0.0: se
  hicieron al validar la 0.4.1.
- En el dispositivo físico no se han probado la restauración de una copia con la 0.4.1 ni la 1.0.0, el reinicio del
  teléfono, la vista semanal, la importación por OCR ni TalkBack. Solo se ha usado un dispositivo físico (Android 16) y
  un emulador (Android 15).

Pruebas: [docs/QA_FINAL_REPORT.md](https://github.com/xavki/TurnoControl/blob/v1.0.0/docs/QA_FINAL_REPORT.md) · Mantenimiento: [docs/MAINTENANCE.md](https://github.com/xavki/TurnoControl/blob/v1.0.0/docs/MAINTENANCE.md) · Cambios: [CHANGELOG.md](https://github.com/xavki/TurnoControl/blob/v1.0.0/CHANGELOG.md).

---

## English

**First official stable release of TurnoControl.** Same code as 0.4.1 under version number 1.0.0: **no new features and
no logic, database or backup format changes**. It works completely without an account, without Internet and without a
server. The project stays in maintenance: only fixes for bugs that affect stability or user data will be released.

Install on top of 0.4.1, 0.4.0 or 0.3.0 without uninstalling (same signing key, `versionCode` 6); uninstalling deletes
your data. New installs need Android 8.0 or later. Signing certificate SHA-256:
`cbc0537bd1bfbcf2fce13d13e742141246455d8770522a4cb32d059996a10de7`. The app interface is in Spanish.

Unit tests: 444 / 401 / 444 (debug / release / verification), 0 failures; Android Lint: 0 errors. The 0.4.1 → 1.0.0 upgrade was tested with this APK on a
**Samsung Galaxy A53 with Android 16** (2026-12-22): data and settings exported before and after are identical, with no
crashes or ANRs.

Known limitations: instrumented tests and upgrades from 0.3.0 and 0.4.0 were not repeated with 1.0.0; they were run
while validating 0.4.1. Backup restore with 0.4.1 or 1.0.0, a phone reboot, the week view, OCR import and
TalkBack have not been tested on the physical device. Only one physical device (Android 16) and one emulator
(Android 15) have been used.
