# TurnoControl — mantenimiento

Estado: **MAINTENANCE**. Desarrollo activo cerrado: no se añaden funciones. El repositorio no se archiva, para poder
publicar correcciones de errores que afecten a la estabilidad o a los datos del usuario. Última versión: **1.0.0**
(primera versión estable oficial, 2026-12-22, `versionCode` 6:
[release v1.0.0](https://github.com/xavki/TurnoControl/releases/tag/v1.0.0)). Es el mismo código que la 0.4.1; el paso
a 1.0.0 no reabre el desarrollo. Las releases anteriores se conservan.

## 1. Qué hay

- App Android nativa (Kotlin, Jetpack Compose, Material 3, Room 5, Hilt, DataStore, ML Kit Text Recognition con el
  modelo incluido). `minSdk` 26, `targetSdk` y `compileSdk` 35, JDK 17.
- 100 % local: el manifiesto **elimina** `INTERNET` y `ACCESS_NETWORK_STATE`. Los datos viven en la base Room privada
  y las copias de seguridad son archivos JSON que elige el usuario.
- Funciones activas: calendario mensual y semanal; días de trabajo, libres, vacaciones y baja médica; turnos normales,
  partidos y nocturnos; extras; resumen mensual y anual; estimación bruta de nómina; importación por OCR local;
  copia de seguridad y restauración; tema claro y oscuro.
- Arquitectura: [ARQUITECTURA_0.4.0.md](ARQUITECTURA_0.4.0.md) (incluye cuentas y sincronización) y el README.

## 2. Sincronización: desactivada

La sincronización con cuenta está implementada y probada, pero **inactiva**, y debe seguir así salvo decisión expresa
del propietario. Tres barreras independientes la mantienen apagada:

1. `app/src/main/AndroidManifest.xml` elimina `INTERNET` (`tools:node="remove"`).
2. `app/build.gradle.kts` fuerza `BACKEND_URL` y `BACKEND_ANON_KEY` vacíos en `release`.
3. Toda entrada de red comprueba `BackendConfig.isConfigured`.

Además, `NetworkPrivacyTripwireTest` falla si `INTERNET` aparece en debug, release o verification.

Activarla exigiría un servidor desplegado ([backend/README.md](../backend/README.md)), un dominio con HTTPS y SMTP,
compilar con su URL, añadir el permiso de Internet y resolver antes los pendientes de
[PENDIENTES_FUTUROS.md](../PENDIENTES_FUTUROS.md) («Cuentas y sincronización»), incluido el MEDIUM de
`AccountLinking.kt` descrito en [FINAL_AUDIT.md](FINAL_AUDIT.md) §4. **No forma parte del mantenimiento.**

## 3. Compilar

Requisitos: Android SDK (platform 35, build-tools 35.0.0) y `local.properties` con `sdk.dir=...`.

```bash
./gradlew --no-daemon testDebugUnitTest testReleaseUnitTest testVerificationUnitTest   # JVM + Robolectric
./gradlew --no-daemon lintDebug                                                         # mejor en una ejecución aparte
./gradlew --no-daemon --max-workers=1 assembleRelease                                   # APK
./gradlew --no-daemon --max-workers=1 bundleRelease                                     # AAB, cuando termine el APK
```

- Release se firma solo si existe `release-signing.properties` en la raíz (ignorado por Git) con `storeFile`,
  `storePassword`, `keyAlias` y `keyPassword`. Sin ese archivo, el APK de release sale sin firmar.
- Salidas: `app/build/outputs/apk/release/app-release.apk` y `app/build/outputs/bundle/release/app-release.aab`.
- No ejecutes a la vez varias compilaciones pesadas ni varios emuladores: el APK y el AAB, siempre en secuencia. Un
  intento en lote de la 0.4.1 se interrumpió por falta de memoria.

## 4. Clave de firma (crítico)

- La clave de release se guarda fuera del repositorio. Solo la referencia `release-signing.properties`, que Git ignora.
  Sus copias cifradas y sus contraseñas también se guardan fuera del repositorio. Lista de comprobación:
  [LISTA_PUBLICACION.md](LISTA_PUBLICACION.md) §5.
- Certificado SHA-256: `cbc0537bd1bfbcf2fce13d13e742141246455d8770522a4cb32d059996a10de7`.
- **Sin esta clave no se puede publicar ninguna actualización que se instale encima conservando los datos.** No la
  regeneres ni la sustituyas. Conserva una copia de la clave y de sus contraseñas fuera de este equipo.

## 5. Validar una versión de mantenimiento

1. Rama nueva desde `main`. Prueba de regresión que falle primero y corrección mínima después.
2. Pruebas unitarias de las tres variantes y `lintDebug` (§3). Resultado esperado en 1.0.0: 444 / 401 / 444, 0 fallos
   (9 omitidas en cada una), y lint con 0 errores y 50 avisos.
3. Emulador: `emulator -avd tc_audit_api35`. Si no existe, se crea con
   `avdmanager create avd -n tc_audit_api35 -k "system-images;android-35;google_apis;x86_64" -d pixel_6`.
   Después, `adb shell settings put global hide_error_dialogs 1` y
   `./gradlew --no-daemon connectedVerificationAndroidTest` (esperado: 48/48). Mejor con ventana: algunas pruebas
   dependen del foco.
4. **Actualización:** instala el APK publicado anterior, crea datos desde la interfaz, ejecuta
   `adb install -r <nuevo APK>` y comprueba que los datos siguen y que `firstInstallTime` no cambia. Repite tras
   `adb reboot` y en modo avión.
5. Comprueba el APK: `apksigner verify --print-certs` (certificado del §4), `aapt2 dump badging` (versión y un solo
   permiso), y `sha256sum` hacia `TurnoControl-Entregables-<versión>\SHA256SUMS.txt`.
6. Sube `versionCode` (el próximo es el 7) y `versionName` (corrección: 1.0.1). **No cambies** la
   versión de Room ni `DataFormat` sin una migración y sus pruebas.
7. Actualiza CHANGELOG, las notas de versión y [QA_FINAL_REPORT.md](QA_FINAL_REPORT.md) **solo con resultados
   realmente ejecutados**.

Reinicio real con datos aislados: `scripts/verify-restart.ps1` (ver README, «Pruebas»).

## 6. Publicar (solo con autorización del propietario)

Publicar una versión en GitHub (la 1.0.0, por ejemplo), tras probar el APK definitivo en un dispositivo físico y por
este orden, para que el enlace del README nunca apunte a una release inexistente:

1. `git push origin v1.0.0`: sube el tag y los commits que contiene, sin mover todavía `main` en GitHub. Nombra siempre
   la referencia: **nunca** `--tags`, `--all` ni `--mirror`, que subirían ramas y tags locales de recuperación.
2. `gh release create v1.0.0 --verify-tag --latest --title "TurnoControl 1.0.0 — primera versión estable" --notes-file RELEASE_NOTES_1.0.0.md`
   con el APK y el AAB de la carpeta de entregables, más `SHA256SUMS.txt`.
3. `git push origin main` (solo avance rápido, **nunca** `--force`). Desde ese momento el README enlaza la nueva versión.
4. Comprobar la descarga del APK desde la release y su SHA-256.

## 7. Datos del usuario

- Al actualizar: instalar **encima, sin desinstalar** (desinstalar borra los datos). Antes, por precaución: Ajustes ›
  Copia de seguridad › Exportar.
- Cambio de móvil: exportar la copia, instalar el APK en el nuevo móvil y restaurarla.
- Formato de las copias y recuperación de restauraciones interrumpidas: [COPIAS_DE_SEGURIDAD.md](COPIAS_DE_SEGURIDAD.md).

## 8. Riesgos pendientes

- Release sin ofuscar (LOW) y componentes inertes de `datatransport` de ML Kit (LOW).
- Pruebas en un dispositivo físico limitadas: la 0.4.1 se validó en un Samsung A53 con Android 16
  ([QA_FINAL_REPORT.md](QA_FINAL_REPORT.md) §2.1) y la 1.0.0, con el mismo código, solo en la actualización desde la
  0.4.1 (§5). No se han probado en él la restauración con estas versiones, el reinicio del teléfono, la vista semanal,
  el OCR ni TalkBack (§3). No hay pruebas en otros dispositivos.
- Dependencias congeladas: hay avisos de versiones nuevas que se aceptan para no introducir riesgo.
- Lista completa: [FINAL_AUDIT.md](FINAL_AUDIT.md) §4 y [PENDIENTES_FUTUROS.md](../PENDIENTES_FUTUROS.md).
