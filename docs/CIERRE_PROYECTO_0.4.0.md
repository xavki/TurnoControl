# TurnoControl 0.4.0 — cierre del proyecto

Fecha: 2026-12-09. Autor: Xavi Martinez.

> **Actualización 2026-12-21:** la auditoría final dio lugar a la versión de mantenimiento final **0.4.1** (5 correcciones,
> sin funciones nuevas). Véanse [FINAL_AUDIT.md](FINAL_AUDIT.md), [QA_FINAL_REPORT.md](QA_FINAL_REPORT.md) y [MAINTENANCE.md](MAINTENANCE.md).
>
> **Actualización 2026-12-22:** ese mismo código se publica como **1.0.0**, primera versión estable oficial. El proyecto
> sigue en mantenimiento.

## 1. Estado definitivo

**TurnoControl 0.4.0 es la versión definitiva.** Es una app Android que funciona por completo **sin cuenta, sin Internet
y sin servidor**:

- el APK definitivo **no pide el permiso de Internet** (el único permiso es el interno de Android
  `com.turnocontrol.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`);
- todos los datos se guardan solo en el dispositivo;
- la sincronización con cuenta está implementada y probada (contra una pila local y en el Samsung A53), pero queda
  **inactiva**: por decisión del propietario al cerrar el proyecto **no hay servidor de producción**. Nada de la app
  depende de un servicio externo, así que funcionará igual durante años.

No hay errores críticos conocidos. Los requisitos que no se han podido verificar están en §9, separados entre lo que
bloquearía (nada) y lo opcional.

## 2. Funcionalidades

**Activas en el APK definitivo (locales):**
- Calendario mensual y semanal; días de trabajo, libres, vacaciones, baja médica y sin configurar; turnos normales y
  partidos, cruces de medianoche, extras declaradas por intervalo.
- Resumen por mes y año: horas normales y extras, días, historial de extras y estimación bruta de nómina con las
  tarifas configuradas.
- Importación de horarios desde una foto con OCR local (ML Kit con el modelo incluido, sin red), revisión y confirmación.
- Perfil, contrato, tarifas y tema claro/oscuro.
- Copia de seguridad en un archivo JSON elegido por el usuario y restauración, con copia automática previa
  ([COPIAS_DE_SEGURIDAD.md](COPIAS_DE_SEGURIDAD.md)).

**Implementadas e inactivas (necesitan un servidor y una compilación con su URL):** inicio de sesión con correo, alta
cerrada con código por correo, sincronización con conflictos sin sobrescrituras silenciosas, bajas médicas que nunca
salen del dispositivo, revisión tras restaurar, eliminación de cuenta y «quitar los datos de este dispositivo».
Diseño completo: [ARQUITECTURA_0.4.0.md](ARQUITECTURA_0.4.0.md). Backend autoalojado: [../backend/README.md](../backend/README.md).

## 3. Resultados reales de las pruebas (2026-12-09)

| Prueba | Resultado | Dónde |
|---|---|---|
| Tests unitarios JVM (debug / release / verification) | **439 / 397 / 439, 0 fallos** (9 omitidos en cada variante: los de integración, que necesitan la pila local y se ejecutan aparte) | `./gradlew test` |
| Tests de integración del cliente contra la pila local | **9/9** | `backend/deploy/oracle/tests/app-client-it.sh` |
| Tests instrumentados completos | **48/48** en emulador Android 15 (API 35) | `connectedVerificationAndroidTest` |
| Tests instrumentados en el Samsung A53 (Android 16) | `KeystoreSessionVaultTest` 9/9 con el Keystore real, `AccountStorageDirectoryTest` 1/1, persistencia 6/7 (el séptimo, `RestartPersistenceTest`, se niega fuera del paquete `.verification` por diseño) | app aparte `com.turnocontrol.syncdevice` |
| Tests SQL | **78/0**, borrado de cuenta **34/0**, retención **28/0**, concurrencia superada | `backend/scripts/run-local-tests.sh` |
| Pruebas HTTP del backend | Flujo de código 24/24 (incluye **tiempo constante de `/recover`: 1505 ms con cuenta frente a 1504 ms sin ella**), API 61/61, integridad 43/43, borrado de cuenta 27/27 (rastrea todas las columnas buscando el id y el correo), refresh tokens 26/26, resiliencia 9/9, privacidad de registros superada | `backend/deploy/oracle/tests/` |
| Checks estáticos del despliegue | **170/170** | `tests/static-checks.sh` |
| Lint | **0 errores** | `./gradlew lintDebug` |
| Compilación debug, verification y release (APK) y release (AAB) | Correcta | §7 |
| Firma | APK v2 verificado y AAB `jar verified`, certificado `cbc0537b…a10de7`, **el mismo que la 0.3.0 instalada en el A53** (comprobado copiando solo su APK) | `apksigner`, `jarsigner`, `keytool` |
| Actualización 0.3.0 → 0.4.0 | **Superada** en emulador con el APK 0.3.0 real del A53: datos (trabajo, vacaciones, baja) intactos tras `install -r` con el APK definitivo; también tras reiniciar el dispositivo | emulador |
| Instalación nueva sin Internet | **Superada** en emulador en modo avión: arranca, calendario, edición y resumen | emulador |
| Servidor apagado (instalación existente con cuenta) | **Superada** en emulador: arranque en 1,7–1,8 s, datos visibles, edición, reinicio de la app; el envío falla sin bloquear («fallo de red»); **0 peticiones en 90 s de reposo**; al volver el servidor y la app al primer plano, el cambio pendiente sube sin duplicados | emulador, app de pruebas |
| Volver al modo local conservando datos | **Superada**: exportar copia desde la cuenta → cerrar sesión → restaurar en los datos sin cuenta | emulador |
| Tráfico real de red | **Superada**: con la red encendida, las estadísticas por app de Android (`dumpsys netstats`) no registran ningún tráfico de la release ni de la app de pruebas; solo servicios del sistema. La app de pruebas solo habló con `127.0.0.1` (la pila del PC por `adb reverse`) | emulador |
| Sincronización en el A53 (sesión anterior, mismo día) | **Superada** de principio a fin: código por correo, contraseña, vinculación (la baja no se envió: comprobado en la base del servidor), sincronización automática y manual, sin conexión, conflicto real y resolución, baja con otra versión en la cuenta, quitar datos, eliminar cuenta | A53, app de pruebas |
| Texto al 200 % | **Superada** en emulador: calendario, detalle del día y cuenta legibles, sin recortes | emulador |
| TalkBack | **Parcial**: TalkBack activado en el emulador, la app funciona sin cierres y todos los elementos pulsables tienen etiqueta (calendario 43/43, detalle del día 7/7); no se ha recorrido la app escuchando la voz | emulador |
| Sincronización contra producción | **No realizada**: no hay servidor de producción (decisión del propietario) | — |
| Dos móviles físicos | **No realizada**: solo hay un móvil; se usó el A53 con el PC o el emulador como segundo dispositivo | — |

## 4. Errores encontrados y corregidos en la 0.4.0

1. `/recover` revelaba si un correo tenía cuenta por el código de estado (429/500 solo si existía) → el gateway responde siempre `200 {}`.
2. `/recover` lo revelaba también por el **tiempo** → guardián interno de tiempo constante (`gateway/recover-guard`).
3. `/logout` sin `scope` cerraba la sesión en todos los dispositivos → `scope=local`.
4. Al eliminar una cuenta creada por el operador quedaba su **correo en el registro de auditoría** → migración `20261209010000_account_deletion_operator_audit.sql`.
5. El aviso «Tu cuenta tiene otra versión de este día» no se actualizaba tras sincronizar → `SyncStore.passes`.
6. **No había sincronización automática en un arranque en frío** (se intentaba antes de restaurar la sesión) → `AuthCoordinator.ensureRestored`.
7. Tras entrar con código, «atrás» llevaba a pantallas con la base cerrada → bloqueado hasta guardar la contraseña.
8. Textos de la cuenta que prometían funciones no disponibles («Disponible en la versión 0.4.0», «Crear una cuenta es opcional») → corregidos.
9. El test de política de refresh tokens esperaba sesiones sin límite de inactividad → ajustado a la decisión D4-7 (90 días).

## 5. Limitaciones conocidas

- La sincronización está inactiva en el APK definitivo: activarla exige desplegar el servidor (§8), compilar con su URL y añadir el permiso de Internet, que no forma parte de esta versión.
- Las bajas médicas nunca se sincronizan (decisión D4-1), así que, si algún día se activa la sincronización, otros dispositivos verían esos días como estén en la cuenta.
- La copia de seguridad no se cifra: el archivo contiene los horarios y debe guardarse en un lugar privado.
- No registra fichajes reales ni calcula nóminas reales: la cifra económica es una estimación bruta.

## 6. Instalación

- **Actualizar la 0.3.0 conservando los datos:** instalar `TurnoControl-0.4.0-release-signed.apk` encima de la app
  actual (desde el móvil, abriendo el APK, o con `adb install -r TurnoControl-0.4.0-release-signed.apk`). **No
  desinstalar antes**: desinstalar borra los datos. La firma coincide con la de la 0.3.0 y el `versionCode` sube de 3 a 4.
- **Instalación nueva:** abrir el APK en el móvil (Android 8.0 o superior) y permitir la instalación desde esa fuente.
- Recomendado antes de actualizar: **Ajustes → Copia de seguridad → Exportar** y guardar el archivo fuera del móvil.

## 7. Ubicación de los artefactos definitivos

Carpeta local de entregables `TurnoControl-Entregables-0.4.0` (fuera del repositorio) y release `v0.4.0` de GitHub:

| Archivo | SHA-256 |
|---|---|
| `TurnoControl-0.4.0-release-signed.apk` | `bc24c9c261fa4fad0207965ede1d10ccf214c9e226b28a1368b62a16b2631314` |
| `TurnoControl-0.4.0-release-signed.aab` | `8f9a2c5cfa693251ef9f4d6a18b09176e495912bfd6bd31747fcc6c04ef11f17` |

`SHA256SUMS.txt` en la misma carpeta. La clave de firma se guarda fuera del repositorio y se configura en
`release-signing.properties` (ignorado por Git). **Guarda una copia de la clave y de sus contraseñas en un
lugar seguro: sin ella no se puede publicar ninguna actualización que se instale encima.**

## 8. Uso sin cuenta, copias y servidor

**Uso sin cuenta.** No hay que hacer nada: la app arranca sin cuenta y todas las funciones están disponibles. La
pantalla Ajustes → Opciones de cuenta lo indica («Sincronización no activada en esta versión»).

**Copia de seguridad y restauración.**
1. Ajustes → Copia de seguridad → **Exportar copia de seguridad** → elegir carpeta y guardar el `.json`.
2. Para recuperar: Ajustes → Copia de seguridad → **Restaurar desde una copia** → elegir el archivo → marcar
   «Entiendo que se sustituirán mis datos actuales» → Restaurar. La app guarda antes una copia automática de los datos
   actuales. Detalle del formato: [COPIAS_DE_SEGURIDAD.md](COPIAS_DE_SEGURIDAD.md).
3. Si una restauración se interrumpe, al abrir la app se ofrece conservar los datos actuales o recuperar la copia automática.

**Recuperación de datos tras cambiar de móvil:** exportar la copia en el móvil viejo, instalar el APK en el nuevo y
restaurarla.

**Volver al modo local desde una cuenta** (solo aplicaría si se activara la sincronización): exportar la copia
estando en la cuenta, cerrar sesión y restaurar la copia en los datos sin cuenta. Probado (§3).

**Servidor.** En producción no hay ninguno. Para apagar definitivamente cualquier pila que exista (por ejemplo, el
staging de la fase 5F.1C en el servidor de Oracle), en el servidor:
1. Si tuviera datos que conservar: `scripts/backup.sh` y `scripts/verify-backup.sh` ([BACKUP_PLAN.md](../backend/deploy/oracle/BACKUP_PLAN.md)).
2. `docker compose -p <proyecto> -f compose.yaml [-f compose.staging.yaml] --env-file .env down`.
3. Solo cuando ya no se quiera nada: borrar los volúmenes de ese proyecto (`docker volume ls`, comprobar el nombre
   exacto y `docker volume rm …`), su `.env` y el bloque del proxy si se añadió.
4. **La app no se ve afectada**: el APK definitivo nunca contacta con ningún servidor.

Si algún día se quisiera desplegar: [ARQUITECTURA_0.4.0.md](ARQUITECTURA_0.4.0.md) §11 y §15 (fase 7),
[DEPLOYMENT_PLAN.md](../backend/deploy/oracle/DEPLOYMENT_PLAN.md) y la receta de validación de
[VALIDATION_CHECKLIST.md](../backend/deploy/oracle/VALIDATION_CHECKLIST.md). Requiere un dominio propio con SPF, DKIM y
DMARC y un proveedor SMTP (OCI Email Delivery tiene 3.000 correos al mes gratis), sin ningún gasto autorizado hasta ahora.

## 9. Requisitos pendientes

**Bloqueos críticos: ninguno.** La app funciona sin servidor por diseño, y todas las pruebas obligatorias de la versión
local están superadas.

**No realizado (opcional o fuera del alcance decidido):**
- Fase 7 (dominio, HTTPS, SMTP, región, límites del proxy) y sincronización contra producción: sin servidor por decisión del propietario.
- Fase 8 (textos legales): no aplican a una app que no envía datos a ningún sitio y que no se publica en Google Play.
- Prueba con dos móviles físicos: solo hay uno.
- Recorrido completo con TalkBack escuchando la voz (hecha la auditoría de etiquetas y el arranque con TalkBack).
- Reiniciar el A53 personal y repetir en él las pruebas de servidor apagado: se hicieron en el emulador para no tocar el móvil personal (estaba bloqueado).

**Acción manual recomendada:** actualizar tu app del A53 con el APK definitivo cuando quieras (§6), tras exportar una copia.
