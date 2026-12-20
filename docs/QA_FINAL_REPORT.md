# TurnoControl 0.4.1 — informe QA final

Fechas: 2026-12-20 (auditoría) y 2026-12-21 (corrección de anidamiento y entregables definitivos). Los entregables
definitivos se compilaron desde `fe1799b` con el árbol de trabajo limpio; los commits posteriores solo cambian
documentación (comprobado con `git diff` sobre `app/`, `gradle/` y los scripts de Gradle, §4). Aquí solo figuran pruebas **ejecutadas de verdad** en esta auditoría. Los
resultados de la 0.4.0 (backend, Samsung A53, TalkBack) están en [CIERRE_PROYECTO_0.4.0.md](CIERRE_PROYECTO_0.4.0.md)
§3 y no se han repetido.

## 1. Entorno

- Windows 11 Pro, JDK 17.0.15 (Microsoft), AGP 8.9.0, Kotlin 2.1.20, build-tools 35.0.0.
- Emulador `tc_audit_api35`: Pixel 6, Android 15 (API 35, `google_apis` x86_64), creado para esta auditoría a partir
  de la imagen del sistema que ya estaba en el equipo. **Eliminado el 2026-12-21** al cerrar la auditoría.
- Dispositivo físico: **ninguno conectado** (`adb devices` vacío).

## 2. Resultados

| Prueba | Resultado | Comando o método |
|---|---|---|
| Unitarias, línea base 0.4.0 | 439, 0 fallos, 9 omitidas | `testDebugUnitTest` |
| Unitarias 0.4.1 (código final), debug / release / verification | **444 / 401 / 444, 0 fallos**, 9 omitidas en cada una (las de integración con la pila local del backend, que se ejecutan aparte) | `testDebugUnitTest testReleaseUnitTest testVerificationUnitTest` |
| Pruebas de regresión nuevas | 5/5 (fallaron antes de corregir y pasan después) | `ConfigurationTest`, `AppNavigationTest`, `PreferencesCorruptionTest` ×2, `BackupCodecTest.deeplyNestedFileIsRejectedWithoutCrashing` (`StackOverflowError` antes de la corrección) |
| Android Lint (código final) | **0 errores**, 50 avisos de mantenimiento. Un primer intento (20/12) falló con un error interno de lint; al repetirlo, correcto | `lintDebug` |
| Instrumentadas | **48/48** en `tc_audit_api35`, sobre el código **anterior** a la corrección de anidamiento (que solo cambia la lectura de copias, cubierta por las unitarias). El primer intento dio 47/48 por la primera versión de la corrección 2, rehecha después ([FINAL_AUDIT.md](FINAL_AUDIT.md) §3) | `connectedVerificationAndroidTest` |
| Compilación debug y verification (20/12); release APK y AAB definitivos (21/12) | Correcta. Los definitivos, en secuencia y con un solo worker (`--max-workers=1`); un intento anterior en lote se interrumpió por falta de memoria del sistema | `assembleRelease`, después `bundleRelease` |
| Firma del APK | v2 verificada, certificado `cbc0537b…a10de7` (el mismo que la 0.3.0 y la 0.4.0) | `apksigner verify --print-certs` |
| Firma del AAB | `jar verified`, mismo certificado | `jarsigner -verify`, `keytool -printcert` |
| Metadatos del APK | `versionCode` 5, `versionName` 0.4.1, target 35, un solo permiso (interno) | `aapt2 dump badging` |
| Integridad y contenido | ZIP íntegro (APK 579 entradas, AAB 588); sin secretos, rutas personales ni datos de prueba; el código de las correcciones (`nestedDeeperThan`, `discardUnsavedDraft`) está en el dex | `zipfile.testzip` y escaneo del ZIP |
| Actualización 0.4.0 → 0.4.1 con datos | **Superada**. Con la 0.4.0 publicada se creó un turno el 15/12/2026 (08:00 → 16:00) desde la interfaz y después se ejecutó `adb install -r` con la 0.4.1. `firstInstallTime` no cambió, el día sigue como «Trabajo», sin pantalla de datos incompatibles | emulador |
| Sin conexión | **Superada**. Actualización, arranque (0,8–1,0 s), detalle del día y resumen en modo avión | emulador |
| Persistencia tras reiniciar el dispositivo | **Superada**. Tras `adb reboot`: el turno 08:00 → 16:00 y el resumen («Horas normales: 8 h 0 min») siguen intactos | emulador |
| Corrección 4 (diálogo de turno) | **Superada a mano**. Un toque fuera mantiene el diálogo con «Entrada · 03:00» y «Atrás» lo cierra sin guardar | emulador |

Las pruebas de actualización, sin conexión y persistencia se hicieron con el APK 0.4.1 previo a la corrección de
anidamiento. El APK definitivo solo se diferencia en esa comprobación de las copias.

## 3. No ejecutado

| Prueba | Motivo |
|---|---|
| Pruebas en dispositivo físico (Samsung A53) con el APK definitivo | **Pendiente: la hace el propietario** antes de publicar |
| Pruebas de integración contra el backend (9 omitidas) y pruebas SQL/HTTP | Requieren la pila local de Docker. Además, la sincronización está inactiva y no se ha tocado código de servidor |
| Recorrido con TalkBack escuchando la voz | Sigue pendiente desde la 0.4.0 |
| Prueba de las correcciones 1 a 3 a mano en el emulador | Cubiertas por pruebas automáticas (unitarias, Robolectric e instrumentada `NavigationTest`) |

## 4. Artefactos

Carpeta local de entregables `TurnoControl-Entregables-0.4.1` (fuera del repositorio), y release `v0.4.1` de GitHub cuando se publique:

| Archivo | Tamaño | SHA-256 |
|---|---|---|
| `TurnoControl-0.4.1-release-signed.apk` | 53 090 249 bytes | `95151bf5afd2cb1454eb83b960910ba70407b7404e6b6e012d7127a799e99c79` |
| `TurnoControl-0.4.1-release-signed.aab` | 28 278 079 bytes | `5fb8194ac96a05bb948b932cde83d7f8850dc9436a6faf167ca209250db727c4` |

`SHA256SUMS.txt` está en la misma carpeta (comprobado con `sha256sum -c`). Compilados desde `fe1799b`. Sustituyen a
los entregables del 20/12 (`5cb8730b…` / `48afdaf7…`), anteriores a la corrección de anidamiento.
