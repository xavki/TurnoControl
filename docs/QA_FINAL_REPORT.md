# TurnoControl 0.4.1 — informe QA final

Fecha: 2026-12-20. Código: rama `audit/final-0.4.1`. El APK se compiló desde el código de `6ce5481`; los commits
posteriores solo cambian documentación. Aquí solo figuran pruebas **ejecutadas de verdad** en esta auditoría. Los
resultados de la 0.4.0 (backend, Samsung A53, TalkBack) están en [CIERRE_PROYECTO_0.4.0.md](CIERRE_PROYECTO_0.4.0.md)
§3 y no se han repetido.

## 1. Entorno

- Windows 11 Pro, JDK 17.0.15 (Microsoft), AGP 8.9.0, Kotlin 2.1.20, build-tools 35.0.0.
- Emulador `tc_audit_api35`: Pixel 6, Android 15 (API 35, `google_apis` x86_64), creado para esta auditoría a partir
  de la imagen del sistema que ya estaba en el equipo.
- Dispositivo físico: **ninguno conectado** (`adb devices` vacío).

## 2. Resultados

| Prueba | Resultado | Comando o método |
|---|---|---|
| Unitarias, línea base 0.4.0 | 439, 0 fallos, 9 omitidas | `testDebugUnitTest` |
| Unitarias 0.4.1, debug / release / verification | **443 / 400 / 443, 0 fallos**, 9 omitidas en cada una (las de integración con la pila local del backend, que se ejecutan aparte) | `testDebugUnitTest testReleaseUnitTest testVerificationUnitTest` |
| Pruebas de regresión nuevas | 4/4 (fallaron antes de corregir y pasan después) | `ConfigurationTest`, `AppNavigationTest`, `PreferencesCorruptionTest` ×2 |
| Android Lint | **0 errores**, 50 avisos de mantenimiento. Un primer intento falló con un error interno de lint; al repetirlo, correcto | `lintDebug` |
| Instrumentadas | **48/48** en `tc_audit_api35`. El primer intento dio 47/48 por la primera versión de la corrección 2, rehecha después ([FINAL_AUDIT.md](FINAL_AUDIT.md) §3) | `connectedVerificationAndroidTest` |
| Compilación debug, verification, release (APK) y release (AAB) | Correcta | `assembleDebug assembleVerification assembleRelease bundleRelease` |
| Firma del APK | v2 verificada, certificado `cbc0537b…a10de7` (el mismo que la 0.3.0 y la 0.4.0) | `apksigner verify --print-certs` |
| Firma del AAB | `jar verified`, mismo certificado | `jarsigner -verify`, `keytool -printcert` |
| Metadatos del APK | `versionCode` 5, `versionName` 0.4.1, target 35, un solo permiso (interno) | `aapt2 dump badging` |
| Secretos y datos de prueba en el APK | Ninguno en 579 entradas | Escaneo del ZIP (tokens, claves, IP de bucle local, correos, fixtures) |
| Actualización 0.4.0 → 0.4.1 con datos | **Superada**. Con la 0.4.0 publicada se creó un turno el 15/12/2026 (08:00 → 16:00) desde la interfaz y después se ejecutó `adb install -r` con la 0.4.1. `firstInstallTime` no cambió, el día sigue como «Trabajo», sin pantalla de datos incompatibles | emulador |
| Sin conexión | **Superada**. Actualización, arranque (0,8–1,0 s), detalle del día y resumen en modo avión | emulador |
| Persistencia tras reiniciar el dispositivo | **Superada**. Tras `adb reboot`: el turno 08:00 → 16:00 y el resumen («Horas normales: 8 h 0 min») siguen intactos | emulador |
| Corrección 4 (diálogo de turno) | **Superada a mano**. Un toque fuera mantiene el diálogo con «Entrada · 03:00» y «Atrás» lo cierra sin guardar | emulador |

## 3. No ejecutado

| Prueba | Motivo |
|---|---|
| Pruebas en dispositivo físico (Samsung A53) | No había ningún dispositivo conectado. **Acción manual pendiente** |
| Pruebas de integración contra el backend (9 omitidas) y pruebas SQL/HTTP | Requieren la pila local de Docker. Además, la sincronización está inactiva y no se ha tocado código de servidor |
| Recorrido con TalkBack escuchando la voz | Sigue pendiente desde la 0.4.0 |
| Prueba de las correcciones 1 a 3 a mano en el emulador | Cubiertas por pruebas automáticas (unitarias, Robolectric e instrumentada `NavigationTest`) |

## 4. Artefactos

Carpeta local de entregables `TurnoControl-Entregables-0.4.1` (fuera del repositorio), y release `v0.4.1` de GitHub cuando se publique:

| Archivo | Tamaño | SHA-256 |
|---|---|---|
| `TurnoControl-0.4.1-release-signed.apk` | 53 090 249 bytes | `5cb8730bdebfd324b8714bd705c638bbdc1e1070f7c5a42436800397f7b63b1a` |
| `TurnoControl-0.4.1-release-signed.aab` | 28 277 933 bytes | `48afdaf7039ab43d97846d25d9708bc293b5bb4eddafb885bb45beb63399fbfb` |

`SHA256SUMS.txt` está en la misma carpeta. El tamaño es igual al del APK 0.4.0 (53 090 249 bytes), como cabe esperar
de cambios pequeños de código.
