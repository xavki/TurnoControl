# TurnoControl — auditoría final (0.4.0 → 0.4.1)

Fecha: 2026-12-20. Rama: `audit/final-0.4.1`, desde `main` en `3dc1790` (0.4.0 publicada).
Resultado: **sin errores CRITICAL ni HIGH**. Se corrigieron 5 errores (3 MEDIUM y 2 LOW que cerraban la app) con
pruebas de regresión. La versión pasa a **0.4.1, versión de mantenimiento final**.

## 1. Alcance y método

Cinco auditorías de solo lectura en paralelo (código y arquitectura, seguridad y privacidad, base de datos y
persistencia, interfaz y experiencia de uso, pruebas y documentación). Después, el agente principal verificó cada
hallazgo en el código antes de corregir. No se añadieron funciones, dependencias ni servicios externos, y la
sincronización sigue inactiva.

Se excluyeron los puntos ya aceptados en [PENDIENTES_FUTUROS.md](../PENDIENTES_FUTUROS.md) y en
[CIERRE_PROYECTO_0.4.0.md](CIERRE_PROYECTO_0.4.0.md) §5 y §9.

## 2. Estado inicial

| Aspecto | Estado |
|---|---|
| Git | `main` = `origin/main` (`3dc1790`), árbol limpio, tags `v0.1.0`, `v0.3.0`, `v0.4.0`, sin stash |
| Versión | 0.4.0 (`versionCode` 4), publicada en GitHub; APK `bc24c9c2…2631314` verificado contra `SHA256SUMS.txt` |
| Pruebas | 439 unitarias (debug) en verde; lint 0 errores y 50 avisos (25 `UseTomlInstead`, 22 `GradleDependency`, 2 `AndroidGradlePluginVersion`, 1 `KaptUsageInsteadOfKsp`) |
| TODO / FIXME | 0 (la única coincidencia es la palabra «TODOS» en un texto de la interfaz) |
| Funcionamiento sin red | Manifiesto sin `INTERNET` ni `ACCESS_NETWORK_STATE`; `BACKEND_URL` vacío en release |

## 3. Hallazgos corregidos

| # | Severidad | Defecto | Corrección | Prueba de regresión |
|---|---|---|---|---|
| 1 | LOW (cierre de la app) | `Configuration.kt`: una tarifa en notación científica pasaba la validación. `1e999999999` provocaba `OutOfMemoryError` en `toPlainString()` al guardar, un `Error` que no se captura, así que la app se cerraba. `1e30` daba una estimación absurda | Solo decimales normales (sin `e`/`E`), entre 0 y `MAX_RATE` = 100000 EUR/h, con un mensaje claro | `ConfigurationTest.rejectsScientificNotationAndAbsurdRates` |
| 2 | MEDIUM | Ajustes: el borrador vivía en un ViewModel de la Activity. Al salir sin guardar, los cambios seguían en pantalla al volver y parecían guardados | `ConfigurationState.saved` recuerda el último borrador leído o guardado. `discardUnsavedDraft()` lo restaura al abrir Ajustes desde Calendario o Resumen, sin leer la base de datos. Volver desde Importar o Cuenta conserva el borrador | `AppNavigationTest.unsavedSettingsAreDiscardedWhenAjustesIsOpenedAgain`; además `NavigationTest` (instrumentada) |
| 3 | MEDIUM | Preferencias (DataStore) sin manejador de corrupción. Con el archivo dañado, todas las lecturas fallaban para siempre: el tema, la exportación, la restauración y la recuperación de una restauración interrumpida | `ReplaceFileCorruptionHandler { emptyPreferences() }`, que solo reinicia el tema oscuro | `PreferencesCorruptionTest` (2 pruebas, incluida la de control sin manejador) |
| 4 | MEDIUM (parcial) | Editor de turnos: un toque fuera del diálogo descartaba las horas elegidas sin avisar | `dismissOnClickOutside = false`. **«Atrás» del sistema sigue cerrando sin preguntar**: se considera un gesto deliberado | Sin prueba automática: verificado a mano en el emulador (tocar fuera conserva «Entrada · 03:00»; «Atrás» cierra) |
| 5 | LOW (cierre de la app), corregido el 2026-12-21 | `BackupCodec`: un JSON con unos 100 000 niveles de anidamiento desbordaba la pila del analizador recursivo (`StackOverflowError`) y la app se cerraba al restaurar | `nestedDeeperThan`: recorrido lineal de `{}`/`[]` fuera de las cadenas (con escapes) antes de analizar; más de `MAX_DEPTH` = 32 niveles se rechaza como copia no válida (una real tiene 5) | `BackupCodecTest.deeplyNestedFileIsRejectedWithoutCrashing` |

**Incidencia durante la corrección 2.** La primera versión recargaba siempre desde la base de datos. Eso cambiaba
«7,17» por «7.17», un comportamiento que la prueba instrumentada `NavigationTest` protege, y la prueba falló (47/48).
Se rehizo comparando con el último borrador guardado, y ahora pasan 48/48. La prueba unitaria también comprueba ahora
que se conserva «7,17».

## 4. Hallazgos documentados sin cambios

| Severidad | Hallazgo | Motivo para no cambiarlo |
|---|---|---|
| MEDIUM | `AccountLinking.kt:97-103`: un `catch (e: Exception)` convierte una cancelación en `BackupFailed` | Es código de sincronización **inactivo** en el APK (sin `BACKEND_URL`). Corregirlo antes de activar la sincronización |
| LOW | Release sin R8 ni ofuscación (`isMinifyEnabled` sin activar) | No hay secretos en el código. Activarlo en mantenimiento exige reglas para Room, Hilt y serialización, y es un riesgo sin beneficio para el usuario |
| LOW | Componentes de `datatransport` de ML Kit declarados en el manifiesto de release | Están inertes sin `INTERNET`. Ya figura como abierto en [PRIVACIDAD_RED_MLKIT_0.3.0.md](PRIVACIDAD_RED_MLKIT_0.3.0.md) |
| LOW | `BackupRepository.kt:142-145`: un fallo de DataStore *después* de confirmar la restauración muestra «Tus datos no se han modificado» | Con la corrección 3 es mucho menos probable. No se pierden datos: el diario de restauración completa la operación al reabrir |
| LOW | Diálogos de confirmación y de ausencia que usan `remember`: se cierran al girar la pantalla | No destruye datos |
| LOW | Marcar libre o añadir un turno sobre un día de vacaciones o baja lo sustituye sin confirmar | Comportamiento de diseño. Se puede deshacer marcando de nuevo |
| LOW | `CalendarViewModel.kt:164`: entrada «día siguiente» con salida «mismo día» muestra un mensaje de error genérico | El turno se rechaza correctamente; solo el texto es menos preciso |
| LOW | `openDay()` navega aunque `select()` ignore el toque (guardado incierto pendiente de revisión) | Caso límite que solo aparece tras un fallo de escritura |
| LOW | Botón «Crear cuenta» desactivado en la pantalla de cuenta | Informativo. La pantalla ya dice «Sincronización no activada en esta versión» |
| LOW | «Horas extra» frente a «Horas extras» | Las dos formas son correctas |
| LOW | `WeeklyReportTest` no tiene un caso explícito de medianoche | La lógica está cubierta por `ScheduleSummaryTest` |
| INFO | Avisos de lint (versiones de dependencias, TOML, KSP) | Actualizar dependencias en una versión de cierre añade riesgo |
| INFO | Lint falló una vez con «Unexpected failure during lint analysis» en `AccountLinkingTest.kt` (error interno de la herramienta) al lanzarse en la misma ejecución de Gradle que tres suites de pruebas | Al repetir `lintDebug` solo: 0 errores. No afecta al código |

Todos estos puntos se han añadido a [PENDIENTES_FUTUROS.md](../PENDIENTES_FUTUROS.md).

## 5. Comprobaciones superadas (seguridad, privacidad y persistencia)

- **Manifiesto de release fusionado** (`aapt2`): permisos limitados a `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` y
  `allowBackup=false`, sin `debuggable` ni tráfico en claro. Solo hay dos componentes exportados: `MainActivity`
  (launcher) y `ProfileInstallReceiver` de AndroidX, protegido con `android.permission.DUMP` (solo el sistema).
- **Sin red:** `INTERNET` eliminado en el manifiesto, `BACKEND_URL` vacío en release y todas las entradas de red
  comprueban `isConfigured`. Las variantes con `INTERNET` solo existen con `-Pturnocontrol.netExperiment`.
- **Secretos:** ninguno en los archivos versionados. `release-signing.properties`, `local.properties` y `*.jks` están
  ignorados. El APK 0.4.1 (579 entradas) no contiene tokens, claves, `127.0.0.1`, `example.invalid`, correos ni datos de
  prueba.
- **Registros:** el único `Log.d` está condicionado a `BuildConfig.DEBUG` y pasa por un filtro que oculta datos
  sensibles.
- **Room 5:** las migraciones 1→2→3→4→5 coinciden con `app/schemas/`, no hay `fallbackToDestructiveMigration` y todos
  los pasos son aditivos. Actualizar desde 0.1.0, 0.2.0, 0.3.0 o 0.4.0 no pierde datos.
- **Copias de seguridad:** límite de 10 MB, validación completa, copia automática previa, diario de restauración y una
  sola transacción. Todos los campos de las 5 entidades hacen el viaje completo (exportar y restaurar).
- **Cálculos:** turnos nocturnos, cambio de mes y de año, años bisiestos, solapes y límite de 24 h, todos con pruebas.
- **Bóveda de sesión** (inactiva): AES-256-GCM con clave no exportable del Keystore, guardada en `noBackupFilesDir`.

## 6. Conclusión

La app es estable, funciona sin red y conserva los datos al actualizar. Con las correcciones de la 0.4.1 no queda
ningún defecto conocido de severidad MEDIUM o superior en el código activo. Resultados de las pruebas:
[QA_FINAL_REPORT.md](QA_FINAL_REPORT.md). Mantenimiento: [MAINTENANCE.md](MAINTENANCE.md).
