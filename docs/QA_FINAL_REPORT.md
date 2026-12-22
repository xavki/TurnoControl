# TurnoControl 0.4.1 y 1.0.0 — informe QA final

> Los apartados 1 a 4 corresponden a la **0.4.1**. La **1.0.0**, con el mismo código, está en el §5.

Fechas: 2026-12-20 (auditoría), 2026-12-21 (corrección de anidamiento y entregables definitivos) y 2026-12-22
(validación del APK definitivo en un dispositivo físico, §2.1). Los entregables
definitivos se compilaron desde `34d75ba` con el árbol de trabajo limpio; los commits posteriores solo cambian
documentación (comprobado con `git diff` sobre `app/`, `gradle/` y los scripts de Gradle, §4). Aquí solo figuran pruebas **ejecutadas de verdad** en esta auditoría. Los
resultados de la 0.4.0 (backend, Samsung A53, TalkBack) están en [CIERRE_PROYECTO_0.4.0.md](CIERRE_PROYECTO_0.4.0.md)
§3 y no se han repetido.

## 1. Entorno

- Windows 11 Pro, JDK 17.0.15 (Microsoft), AGP 8.9.0, Kotlin 2.1.20, build-tools 35.0.0.
- Emulador `tc_audit_api35`: Pixel 6, Android 15 (API 35, `google_apis` x86_64), creado para esta auditoría a partir
  de la imagen del sistema que ya estaba en el equipo. **Eliminado el 2026-12-21** al cerrar la auditoría.
- Dispositivo físico (2026-12-22): Samsung Galaxy A53 (SM-A536B), Android 16 (API 36), con el APK definitivo.
  Durante la auditoría del 20–21/12 no había ninguno conectado.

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

### 2.1 Validación física del APK definitivo (2026-12-22)

En un Samsung Galaxy A53 con Android 16, con el APK publicado (`95151bf5…`) instalado mediante `adb install -r`
sobre una instalación 0.3.0 con datos: perfil, contrato, 15 días y 13 intervalos. Esos datos se restauraron desde una
copia de seguridad para preparar la prueba. Se comprobó con ADB, UI Automator y capturas, que no se publican porque
contienen datos personales. Los turnos de prueba se crearon en fechas sin datos y se eliminaron al terminar.

| Prueba | Resultado |
|---|---|
| Actualización 0.3.0 → 0.4.1 | **Superada**. `versionCode` 5, `versionName` 0.4.1. El APK instalado tiene el mismo SHA-256 que el publicado y la misma firma. `firstInstallTime` y el directorio de datos no cambian: es una actualización en el mismo sitio |
| Inicio | **Superada**. Arranque en frío correcto (≈0,3 s) |
| Conservación de datos | **Superada**. La copia exportada antes de actualizar y la exportada con la 0.4.1 tienen el mismo bloque `data` y la misma suma de integridad. Calendario y resumen mensual coinciden |
| Conservación de ajustes | **Superada**. Perfil, zona horaria, jornada, horas pactadas y tema sin cambios |
| Crear, editar y eliminar un turno | **Superada**. Turno de prueba 08:00 → 14:00, editado a 08:00 → 15:00 y eliminado dejando el día «Sin configurar» |
| Corrección: tarifa en notación científica | **Superada**. `1e999999999` se rechaza («Tarifa no válida») sin cerrar la app ni guardar |
| Corrección: cambios de Ajustes sin guardar | **Superada**. Se descartan al volver a abrir Ajustes |
| Corrección: toque fuera del editor de turnos | **Superada**. Las horas elegidas se conservan |
| Tema oscuro | **Superada**. Se aplica y se mantiene tras cerrar y abrir la app |
| Exportación de copias | **Superada**. Dos exportaciones, una de ellas sin conexión: «Copia guardada y comprobada» |
| Sin conexión | **Superada**. Modo avión y WiFi desactivado, sin ninguna red activa: arranque, calendario, detalle, resumen, edición, eliminación, ajustes y exportación |
| Persistencia | **Superada**. Tras salir con «Atrás», tras `am force-stop` y al volver a arrancar en frío |
| Registros | **Superada**. Búfer `crash` de logcat vacío, sin `FATAL EXCEPTION` ni ANR. `exit-info` solo registra la actualización y las paradas forzadas de la prueba. Único aviso propio: `OnBackInvokedCallback` no activado (gesto Atrás predictivo), sin efecto funcional |

## 3. No ejecutado (limitaciones conocidas)

| Prueba | Motivo |
|---|---|
| Restaurar una copia con la 0.4.1 en el dispositivo físico | No se restauró sobre datos reales. La restauración se probó con la 0.3.0 en el A53 y la cubren las pruebas automáticas |
| Reiniciar el dispositivo físico (`adb reboot`) | Solo se hizo en el emulador (§2). En el A53 se probaron el cierre de la app y `force-stop` |
| Otros dispositivos y versiones de Android | Solo un dispositivo físico (Android 16) y el emulador (Android 15) |
| Vista semanal, importación por OCR y hallazgos de accesibilidad P2 en el dispositivo físico | No se repitieron con la 0.4.1. La 0.4.1 no cambia ese código |
| Pruebas de integración contra el backend (9 omitidas) y pruebas SQL/HTTP | Requieren la pila local de Docker. Además, la sincronización está inactiva y no se ha tocado código de servidor |
| Recorrido con TalkBack escuchando la voz | Sigue pendiente desde la 0.4.0 |
| Prueba de las correcciones 1 a 3 a mano en el emulador | Cubiertas por pruebas automáticas (unitarias, Robolectric e instrumentada `NavigationTest`) |

## 4. Artefactos

Carpeta local de entregables `TurnoControl-Entregables-0.4.1` (fuera del repositorio), y release [`v0.4.1`](https://github.com/xavki/TurnoControl/releases/tag/v0.4.1) de GitHub:

| Archivo | Tamaño | SHA-256 |
|---|---|---|
| `TurnoControl-0.4.1-release-signed.apk` | 53 090 249 bytes | `95151bf5afd2cb1454eb83b960910ba70407b7404e6b6e012d7127a799e99c79` |
| `TurnoControl-0.4.1-release-signed.aab` | 28 278 079 bytes | `5fb8194ac96a05bb948b932cde83d7f8850dc9436a6faf167ca209250db727c4` |

`SHA256SUMS.txt` está en la misma carpeta (comprobado con `sha256sum -c`). Compilados desde `34d75ba`. Sustituyen a
los entregables del 20/12 (`5cb8730b…` / `48afdaf7…`), anteriores a la corrección de anidamiento.

## 5. Versión 1.0.0 (2026-12-22)

Compilada desde `dfb9645` con el árbol limpio. Respecto al tag `v0.4.1`, solo cambian `versionCode` (5 → 6) y
`versionName` (0.4.1 → 1.0.0) en `app/build.gradle.kts`; los commits posteriores solo cambian documentación. Mismo
entorno de compilación que en el §1, sin emulador.

| Prueba | Resultado | Comando o método |
|---|---|---|
| Unitarias, debug / release / verification | **444 / 401 / 444, 0 fallos**, 9 omitidas en cada una (integración con el backend) | las tres tareas `test*UnitTest` con `--rerun-tasks` |
| Android Lint | **0 errores**, los mismos 50 avisos que en la 0.4.1 | `lintDebug` |
| APK y AAB firmados | Correcta, en secuencia y con un solo worker | `assembleRelease`, después `bundleRelease` |
| Firma | APK v2 verificado y AAB `jar verified`, certificado `cbc0537b…a10de7` (el mismo) | `apksigner`, `jarsigner`, `keytool` |
| Metadatos del APK | `com.turnocontrol`, `versionCode` 6, `versionName` 1.0.0, target 35, un solo permiso (interno) | `aapt2 dump badging` |
| Contenido | ZIP íntegros (579 y 588 entradas, las mismas que en la 0.4.1); sin secretos, rutas personales ni correos | comparación de CRC y escaneo del ZIP |
| Copia previa en el Samsung A53 (Android 16) | **Superada**. Exportada con la 0.4.1 publicada: 15 días y 13 intervalos | Ajustes › Copia de seguridad |
| Actualización 0.4.1 → 1.0.0 en el A53 | **Superada**. El APK instalado tiene el SHA-256 del entregable. `firstInstallTime` y el directorio de datos no cambian | `adb install -r` |
| Conservación de datos y ajustes | **Superada**. La copia exportada con la 1.0.0 tiene el mismo bloque `data` y la misma suma de integridad que la previa. Calendario, resumen de diciembre, perfil y contrato coinciden | exportación y UI Automator |
| Arranque y persistencia | **Superada**. Arranque en frío en 0,3–0,6 s; los turnos siguen tras `am force-stop` | `am start -W` |
| Registros | **Superada**. Búfer `crash` vacío, sin `FATAL EXCEPTION` ni ANR | `logcat` |

El código compilado no es idéntico byte a byte al de la 0.4.1. Además de las constantes de versión, cambian
instrucciones que genera el compilador de Compose para decidir qué se vuelve a dibujar (lecturas de `$stable`). El
código fuente es el mismo; la causa probable es que la 1.0.0 se compiló entera y la 0.4.1 de forma incremental.

**No repetido con la 1.0.0:** pruebas instrumentadas, actualización desde la 0.3.0 y la 0.4.0, alta, edición y borrado de
turnos en el dispositivo y uso sin conexión (hechos con la 0.4.1, §2). Siguen además sin probar los puntos del §3.

| Archivo | Tamaño | SHA-256 |
|---|---|---|
| `TurnoControl-1.0.0-release-signed.apk` | 53 090 245 bytes | `11507677563a8abac02b34289500befe032fe7be1a2c9510e28c8b021c3d1453` |
| `TurnoControl-1.0.0-release-signed.aab` | 28 277 297 bytes | `040f4aaf7976dffb49432dba5389f4181726f87ee7b90c9b2d7b0eba78ff9b75` |

Release: [`v1.0.0`](https://github.com/xavki/TurnoControl/releases/tag/v1.0.0), con `SHA256SUMS.txt`.
