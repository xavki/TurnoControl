# TurnoControl 0.4.0: cuentas y sincronización

Estado: **diseño aprobado por fases; el avance de cada fase está en §17.** Fecha: 2026-11-26 (actualizado el 2026-12-09).
Base: `main` en `6a99e59` (tag `v0.3.0` en `4c7c15b`). Sustituye, para la 0.4.0, a `docs/ARQUITECTURA_0.3.0_AUTENTICACION.md`, que se conserva como historial.

Marcas: **[V]** verificado en el código o en las pruebas; **[NV]** pendiente de verificar; **[P]** propuesta.

## 1. Punto de partida (verificado el 2026-11-26)
- Hecho y probado en local, sin red **[V]**:
  - dominio de autenticación (`AuthManager`), sesión cifrada (`EncryptedSessionVault`) y coordinación con el almacenamiento (`AuthCoordinator`);
  - una base por cuenta, cambio de base con journal y vuelta segura a invitado;
  - motor de sincronización con conflictos, tombstones, cuarentena e idempotencia (contra un servidor falso);
  - captura de cambios en la misma transacción cuando la base está vinculada (Room 5);
  - pantallas de cuenta, primera vinculación y conflictos (estas dos sin navegación);
  - backend: RLS forzado, RPC `sync_push`, `sync_pull` y `delete_my_account`, retención y gateway que deniega todo por defecto.
- Tests: 384 JVM en verde; lint sin errores.
- No existía (al empezar la 0.4.0): cliente HTTP, proveedor de inicio de sesión, permiso de Internet, sincronización periódica, borrado de cuenta en la app. El avance está en §17.
- El servidor no está desplegado con las migraciones de la 0.3.0. No hay dominio, HTTPS público ni SMTP.

## 2. Decisiones del propietario (2026-11-26)
| # | Decisión | Consecuencia en el diseño |
|---|---|---|
| D4-1 | Las **bajas médicas no se sincronizan** en la 0.4.0. Se quedan en el dispositivo y la UI las marca «solo en este dispositivo». El consentimiento explícito se estudiará más adelante | §8. El servidor nunca recibe esas fechas; además las rechaza (defensa en profundidad) |
| D4-2 | **Internet no se activa** hasta validar el OCR aislado (estrategia A) en emulador, tener la captura de tráfico y la aprobación expresa del propietario | §10. La fase 2 es una puerta: sin ella, las fases de red solo se prueban en la JVM contra la pila local |
| D4-3 | Solo **correo y contraseña** en la 0.4.0. Google, más adelante | §4. No se añaden Credential Manager ni `googleid` |
| D4-4 | **D-A1 se mantiene como está implementado**: al cerrar sesión se vuelve a la base de invitado | §7. Se actualiza la decisión del documento de la 0.3.0 |
| D4-5 | Cliente **OkHttp + kotlinx.serialization**, mínimo, solo con los endpoints que deja pasar el gateway. **Sin supabase-kt** | §6 |
| D4-6 | **Alta cerrada**: las cuentas las crea el propietario o van por invitación. `TURNO_DISABLE_SIGNUP=true` | §4.2. La app no tiene pantalla de registro |
| D4-7 | La sesión **caduca tras 90 días de inactividad**; sin duración máxima absoluta por ahora | §5.4 y §11 |
| D4-8 | El servidor sigue en **Oracle Cloud**. La región la confirma el propietario. **Si no es de la UE, se para antes de subir datos reales** | §12 |
| D4-9 | Dominio y proveedor de correo: pendientes, antes de la fase 7. Hasta entonces, **pila local de Docker** | §6.4 y §13 |
| D4-10 | `REVIEW_REQUIRED` se resuelve **reutilizando la vista previa de la primera vinculación** | §9 |
| D4-11 | **Sin pinning** de certificados. Network Security Config con `cleartextTrafficPermitted="false"` | §6.3 |
| D4-12 | La 0.4.0 debe **instalarse encima de la 0.3.0 sin desinstalar** | §14. Se mantiene la clave de release actual |

## 3. Alcance
**Dentro:** inicio y cierre de sesión con correo, recuperación de contraseña, sincronización del calendario, tarifas, perfil y contrato, conflictos, primera vinculación, revisión tras restaurar, borrado de cuenta desde la app, «cerrar sesión y quitar los datos de este dispositivo».

**Fuera:** Google, registro público, sincronización de bajas, App Links (sin dominio aún), pinning, bloqueo propio de la app, exportación desde el servidor (la copia JSON local cubre la portabilidad de lo que hay en el dispositivo).

## 4. Autenticación con correo y contraseña
### 4.1 Endpoints (los únicos que enruta `gateway/Caddyfile`) [V]
| Uso | Endpoint | Cabeceras |
|---|---|---|
| Iniciar sesión | `POST /auth/v1/token?grant_type=password` | `apikey` |
| Renovar | `POST /auth/v1/token?grant_type=refresh_token` | `apikey` |
| Pedir recuperación | `POST /auth/v1/recover` | `apikey` |
| Verificar código | `POST /auth/v1/verify` | ninguna (ruta abierta en el gateway) |
| Usuario y cambio de contraseña | `GET`/`PUT /auth/v1/user` | `apikey`, `Authorization` |
| Reautenticación (código para operaciones sensibles) | `GET /auth/v1/reauthenticate` | `apikey`, `Authorization` |
| Cerrar sesión en el servidor | `POST /auth/v1/logout` | `apikey`, `Authorization` |
| Sincronización y borrado | `POST /rest/v1/rpc/sync_push`, `sync_pull`, `delete_my_account` | `apikey`, `Authorization` |

`/signup` sigue enrutado, pero GoTrue lo rechaza con `TURNO_DISABLE_SIGNUP=true`. La app no lo llama.

### 4.2 Alta cerrada y primera contraseña [V]
Sin dominio no hay enlaces que abran la app (App Links). Por eso todo el flujo usa **códigos de un solo uso por correo**, que se escriben en la app:
1. El propietario crea la cuenta en el servidor con un script de operador (fuera del gateway, con un `service_role` de corta duración, como ya hace `SECURITY.md` §5), confirmada y **sin contraseña conocida**.
2. El usuario, en la app, pulsa «¿Primera vez o has olvidado la contraseña?» y escribe su correo.
3. Recibe un correo con un **código** (plantilla con `{{ .Token }}`, no con enlace) y lo escribe en la app; la verificación devuelve una sesión.
4. La app pide la contraseña nueva: `PUT /user`.

**Flujo a usar.** Se prueban los dos en la pila local y se elige el que funcione con `TURNO_DISABLE_SIGNUP=true`:
- **(a, preferido)** recuperación: `POST /recover` y `POST /verify` con `type=recovery`, `email` y `token`. Las dos rutas ya están en el gateway.
- **(b)** código de inicio de sesión: `POST /otp` con `create_user=false` (el equivalente de `signInWithOtp` con `shouldCreateUser=false`) y `POST /verify` con `type=email`. **`/otp` no está enrutado hoy en el gateway**: habría que añadirlo, solo con `apikey`.

**Verificación previa, obligatoria antes de construir encima (primer paso de la fase 3)** **[V, resultado abajo]**, en la pila local con GoTrue v2.198 y SMTP falso:
1. el flujo elegido funciona con el alta cerrada y **no crea cuentas**;
2. **la respuesta es idéntica exista o no el correo**: mismo código de estado, mismo cuerpo y sin diferencias de tiempo apreciables (se mide);
3. el código caduca a los **15 minutos** (`GOTRUE_MAILER_OTP_EXP=900`; hoy es 3600 s y afecta también a los demás correos de GoTrue, lo que se acepta);
4. **cambiar la contraseña justo después de verificar** frente a `GOTRUE_SECURITY_UPDATE_PASSWORD_REQUIRE_REAUTHENTICATION=true` **[V: está activado en `compose.yaml`]**:
   - si la sesión recién creada por la verificación basta para `PUT /user`, el flujo queda como arriba;
   - si GoTrue exige además el `nonce` de reautenticación, la app llama a `GET /reauthenticate`, el usuario recibe un segundo código y `PUT /user` lo envía como `nonce`. Se documenta el resultado y la pantalla lo explica («Te hemos enviado otro código para confirmar el cambio»);
   - no se desactiva la reautenticación para el resto de casos.
5. Si ninguno de los dos flujos funciona: contraseña temporal entregada por el propietario y cambio obligatorio al entrar.

**Resultado de la verificación (2026-12-09)** — `backend/deploy/oracle/tests/code-flow-test.sh`, 22/22 en la pila local (GoTrue v2.198, Mailpit, `TURNO_DISABLE_SIGNUP=true`):
- **Flujo elegido: (a) recuperación.** `/otp` no se añade al gateway. Las cuentas las crea `scripts/create-account.sh` (operador, `service_role` de 5 min, contraseña aleatoria descartada).
- **Código, no enlace:** la plantilla por defecto de GoTrue solo trae el enlace. Se añaden `gateway/mail-templates/recovery.html` y `reauthentication.html` con `{{ .Token }}`, que GoTrue descarga del gateway por su puerto interno 8001 (no publicado).
- **No crea cuentas:** `/signup` da `422 signup_disabled` y `/recover` con correos inexistentes no añade filas a `auth.users`.
- **Misma respuesta, exista o no:** GoTrue **sí** revelaba la existencia: un segundo `/recover` antes de 60 s daba `429` solo si la cuenta existía, y un fallo de SMTP daba `500` solo si existía. **Corregido en el gateway:** `/recover` responde siempre `200 {}`. El test compara estado, cabeceras y cuerpo.
- **Tiempo: corregido (2026-12-09).** GoTrue envía el correo dentro de la petición, así que tardaba más si la cuenta existía (40–50 ms frente a 12–16 ms con Mailpit). `/recover` pasa ahora por `turnocontrol-recover-guard` (`gateway/recover-guard/guard.py`, Python estándar, solo red interna): responde `200 {}` siempre tras un suelo fijo de 1,5 s (`TURNO_RECOVER_FLOOR_MS`) y entrega la petición a GoTrue en segundo plano. Medido: mediana de 1505 ms con cuenta frente a 1504 ms sin ella; `code-flow-test.sh` lo comprueba (24/24).
- **Caducidad:** el código vale 14 min y a los 16 da `403 otp_expired` (`GOTRUE_MAILER_OTP_EXP=900`, ya en `compose.yaml`).
- **Contraseña justo después de verificar:** la sesión recién creada basta para `PUT /user`, **sin nonce**. GoTrue exige el nonce cuando la sesión tiene más de 24 h: entonces `400 reauthentication_needed`, `GET /reauthenticate` envía un código y `PUT /user` con `nonce` funciona. La app usa el nonce para cambiar la contraseña desde Ajustes, no en el primer acceso.
- **Intentos de `/verify`:** GoTrue v2.198 aplica una **ráfaga fija de 30** por IP y después la recarga configurada (`GOTRUE_RATE_LIMIT_VERIFY=10` cada 5 min). Con 6 cifras y 15 min de validez son unos 60 intentos por IP y código. El límite propio del gateway sigue en la fase 7.

**Límites:**
- **Intentos de `/verify`:** hoy GoTrue limita a 30 por IP cada 5 min (`GOTRUE_RATE_LIMIT_VERIFY`) **[V]**. Se baja a 10. Además, límite por IP en el gateway para `/auth/v1/verify`, `/recover` y `/otp`: Caddy no lo trae de serie, así que hace falta el módulo `caddy-ratelimit` (imagen propia del gateway) o aplicarlo en el proxy de entrada **[P, decisión en la fase 7]**.
- **Envíos por correo:** GoTrue espera 60 s entre correos al mismo usuario (`GOTRUE_SMTP_MAX_FREQUENCY`) **[V]** y limita los correos totales por hora (`GOTRUE_RATE_LIMIT_EMAIL_SENT`, 10 por defecto) **[V]**. Se comprueba en la pila local que el límite por usuario se aplica también cuando el correo no existe, sin revelarlo.
- La pantalla de la app espera 60 s antes de permitir «Reenviar código».

**SMTP y dominio.** Aunque no haya enlaces, **hace falta SMTP igualmente** para enviar los códigos. Sin un dominio propio con SPF, DKIM y DMARC, los correos pueden acabar en spam. Por eso **el dominio sigue siendo necesario antes de usar las cuentas de verdad**, aunque las App Links no lo sean.

### 4.3 Mensajes y privacidad
- Los errores de credenciales no distinguen «no existe» de «contraseña incorrecta».
- `/recover` siempre responde igual, exista o no la cuenta.
- La contraseña es un `CharArray` que se borra tras el intento **[V]** (`AuthManager.attempt`).

## 5. Sesión
### 5.1 Qué se guarda [V] (corrige el hallazgo A1 de la auditoría)
`EncryptedSessionVault` pasa al formato `VERSION = 2`. El contenido cifrado incluye, además de lo actual:
- `accessToken` y su caducidad (`expiresAt`);
- `refreshToken`;
- `sessionId` (claim del JWT), para diagnóstico y para operaciones sensibles.

Un archivo de `VERSION = 1` se trata como «inicia sesión de nuevo», sin tocar los datos. En producción no existe ninguno: la 0.3.0 no tiene proveedor.

### 5.2 Validez [V] (corrige A2)
`SessionValidity` pasa a ser:
- `VALID`: token de acceso vigente;
- `NEEDS_REFRESH`: token de acceso caducado o a punto de caducar, refresh token aún no rechazado. **La sesión sigue activa y los datos visibles**; la sincronización renueva antes de llamar;
- `EXPIRED`: el servidor rechazó el refresh token por caducidad o inactividad;
- `REVOKED`: el servidor rechazó el refresh token por revocación o reutilización.

Solo una respuesta del servidor puede producir `EXPIRED` o `REVOKED`. El paso del tiempo sin conexión nunca cierra la sesión.

### 5.3 Renovación (contrato de `ACCOUNT_LIFECYCLE.md` §1)
- Una sola renovación a la vez por cuenta (mutex en `AuthManager`).
- El par nuevo se **guarda antes de usarlo**.
- Si la respuesta es incierta (timeout, corte), se reintenta con el **mismo** refresh token.
- `401` en una RPC: una renovación y un reintento; si vuelve a fallar, `SessionExpired`.

### 5.4 Inactividad de 90 días
En el servidor: `GOTRUE_SESSIONS_INACTIVITY_TIMEOUT=2160h` (`TURNO_SESSIONS_INACTIVITY_TIMEOUT`, obligatorio, sin valor por defecto). **[V, 2026-11-26]** Validado en la pila local con GoTrue v2.198 y un valor de 60 s: renovar a los 20 s da 200; renovar tras 75 s sin actividad da `400` con `error_code: session_expired` («Session Expired (Inactivity)»). El cliente HTTP (fase 3) traduce `session_expired` a `RefreshResult.Rejected(EXPIRED)`. La app no aplica un límite propio: obedece al rechazo del refresh token.

### 5.5 Transporte
`SyncTransport.push` y `pull` pasan a ser `suspend`, cancelables y con timeout (corrige M1). `AuthManager.bind` comprueba la validez y renueva si hace falta antes de cada llamada.

## 6. Cliente HTTP
### 6.1 Dependencias [V]
`com.squareup.okhttp3:okhttp` y `org.jetbrains.kotlinx:kotlinx-serialization-json` (más su plugin de Gradle), con versiones fijadas y verificadas en Maven Central antes de añadirlas. `mockwebserver` solo en tests. Nada más.
- **Versiones (comprobadas en Maven Central el 2026-12-09):** OkHttp **4.12.0** y mockwebserver 4.12.0; kotlinx-serialization-json **1.8.1**; plugin `org.jetbrains.kotlin.plugin.serialization` 2.1.20. OkHttp 5.x (5.5.1) exige `kotlin-stdlib` 2.2.21 y el proyecto compila con Kotlin 2.1.20; la 1.8.1 es la de serialization compilada con 2.1.20. Subir de versión va junto con subir Kotlin.
- **Implementación:** `data/remote/BackendHttp.kt` (configuración, cliente, logger), `GoTrueAuthProvider.kt` y `RpcSyncTransport.kt` (`sync_push`, `sync_pull` y `delete_my_account`).

### 6.2 Configuración
- Timeouts: conexión 10 s, lectura 20 s, llamada completa 30 s.
- Sin caché, sin cookies, sin seguir redirecciones a otro host.
- `apikey` es la clave `anon`, pública por diseño, inyectada por variante de compilación.
- **Sin interceptor de logs en release.** En debug, un logger propio que elimina `Authorization`, `apikey`, cuerpos de `/token`, `/verify`, `/user` y cualquier campo `*_token`. Un test lo comprueba.
- Los errores de red se traducen a `AuthError.Network` o `SyncTransportException`; nunca se muestran textos del servidor tal cual.
- **Sin reintentos ocultos de OkHttp** (`retryOnConnectionFailure(false)`): los reintentos los hacen las capas de arriba a propósito (mismo refresh token, `operation_id` idempotente).

### 6.3 Seguridad de red
- `res/xml/network_security_config.xml` con `cleartextTrafficPermitted="false"` y solo anclas del sistema.
- Sin pinning (D4-11).
- `NetworkPrivacyTripwireTest` se actualiza a propósito para permitir esa config y nada más.

### 6.4 Entornos
- Hasta la fase 7: **pila local de Docker**. Los tests de integración del cliente corren en la **JVM** contra esa pila (no necesitan el permiso de Internet de Android).
- La URL base y la clave `anon` vienen de `BuildConfig` por variante. Producción no tiene URL hasta que exista el dominio.

## 7. Almacenamiento y cuentas
- **Cierre de sesión en el servidor:** `POST /logout?scope=local` (corregido en la fase 6). Sin `scope`, GoTrue usa `global` y cerrar sesión en un dispositivo la cerraría en todos. Verificado en la pila local (`BackendIntegrationTest.signingOutOnOneDeviceKeepsTheOthersSignedIn`).
- **D-A1 (decidida, D4-4):** al cerrar sesión se vuelve a la base de invitado; la base de la cuenta queda cerrada en disco **[V]** (`AccountStorage.kt`).
- **Reinicio controlado:** se reinicia la tarea (`AccountSwitchRestart`), no el proceso **[V]**. Hoy solo se lanza al cerrar sesión. En la 0.4.0 también tras iniciar sesión y cambiar de cuenta (corrige A3).
- **«Cerrar sesión y quitar los datos de este dispositivo»** [V en datos y UI]: solo con la cola vacía y la última sincronización correcta, o tras confirmar que se perderán los cambios no enviados. Ofrece antes exportar una copia. Borra la base de la cuenta, su directorio de recuperación, su archivo de sesión y su clave de Keystore.
- **Borrado de cuenta** [V en datos y UI; `data/accounts/AccountRemoval.kt`] (corrige A4 y A5):
  1. **pedir de nuevo correo y contraseña** (corregido el 2026-12-09): `delete_my_account` comprueba el claim `amr` del token, que es la hora del **inicio de sesión**, y `/reauthenticate` no lo renueva. La identidad local solo guarda el correo enmascarado, por eso se pide también el correo. `AuthManager.reauthenticate` solo acepta la misma cuenta;
  2. frase de confirmación;
  3. `delete_my_account`;
  4. lo mismo que «quitar los datos» y vuelta a invitado.
  - Si la llamada falla, no se borra nada local.
- Los datos de invitado nunca se modifican ni se borran por ninguna de estas operaciones **[V]**.

## 8. Bajas médicas solo en el dispositivo (D4-1) [V en dominio, datos y servidor; UI en §17]
### 8.1 Modelo
- `LocalRecord` gana una variante `LocalOnly(day)`. Un día con `kind = SICK_LEAVE` es siempre `LocalOnly`.
- `SyncCodecs` deja de poder codificar `SICK_LEAVE` en un payload sincronizable: es un error de programación, con test.
- `SyncCapture` no encola nada para un `LocalOnly`.

### 8.2 Transiciones (el servidor nunca recibe la fecha de una baja)
| En este dispositivo | Qué se envía | Por qué |
|---|---|---|
| Día sin versión en el servidor → baja | Nada | Nada que contar |
| Día sincronizado (p. ej. WORK) → baja | **Nada** | Un borrado justo en esa fecha también revelaría que «algo pasó». Los otros dispositivos siguen viendo la versión anterior |
| Baja → otro tipo (WORK, FREE…) | Un `UPSERT` normal, con `baseVersion` = última versión conocida de esa fecha (si la hay) | Si otro dispositivo cambió esa fecha mientras tanto, sale un conflicto VERSION normal, nunca uno inventado |
| Baja → borrar el día | Nada si el servidor no tenía versión; si la tenía, nada tampoco (la baja ya la ocultaba localmente) | El usuario solo quitó un dato local |

**Efecto que hay que asumir.** Si se marca como baja un día que ya estaba sincronizado, **el servidor y los otros dispositivos siguen viendo la versión anterior** (por ejemplo, «trabajo» de 08:00 a 15:00). En consecuencia, **las horas, las extras y las estimaciones de nómina pueden no coincidir entre dispositivos** para esos días. Es el precio de no enviar nada sobre una baja.
- En el dispositivo con la baja, ese día muestra «Este día no se sincroniza» (texto y descripción accesible), además de «Solo en este dispositivo».
- El Resumen de ese dispositivo indica, si el periodo tiene alguna baja con versión distinta en la cuenta, que los totales pueden no coincidir con otros dispositivos.

### 8.3 Cambios que llegan del servidor para una fecha con baja local
- **No sustituyen** la baja y no hay conflicto. **Desviación respecto al diseño (2026-12-09):** no se guardan en `known`, sino aparte (`Replica.hidden`, persistido en `SyncQuarantine` con su propio motivo, sin cambiar el esquema de Room). Si se guardaran en `known`, al quitar la baja el `UPSERT` llevaría esa versión como base y **sobrescribiría en silencio** el cambio del otro dispositivo, contra la regla del motor y contra el test 3 de §8.5. Así, en cuanto la fecha deja de ser baja, esas versiones pasan por el camino normal de entrada al empezar la siguiente sincronización: si el usuario puso otro valor, conflicto VERSION; si borró el día, aparece la versión de la cuenta.
- En la UI, el día muestra la baja y un aviso discreto: «Tu cuenta tiene otra versión de este día».
- `SyncRules` valida el **estado efectivo** del dispositivo (bajas locales incluidas). **Matiz verificado:** el validador del calendario solo rechaza intervalos solapados; un día de baja no tiene intervalos, así que un turno nocturno del día anterior que termina en la baja es válido (igual que si terminara en un día libre) y se aplica sin conflicto. Un solape real sigue dando INVARIANT.

### 8.4 Otros flujos
- **Primera vinculación:** las bajas del invitado se copian a la base de la cuenta como `LocalOnly` (nunca `IMPORT` al servidor). La vista previa las cuenta aparte: «N bajas se quedan solo en este dispositivo».
- **Copia de seguridad:** se exportan y restauran como siempre; tras restaurar en una base vinculada siguen siendo locales.
- **Servidor (defensa en profundidad):** una migración nueva hace que `turno.day_error` rechace `SICK_LEAVE`. Los registros `SICK_LEAVE` que pudiera haber se borran en la misma migración; hoy no hay ninguno porque nunca se ha sincronizado.
- **UI:** con una cuenta vinculada, los días de baja muestran «Solo en este dispositivo» (texto y descripción accesible).

### 8.5 Tests obligatorios
Con dos dispositivos simulados (`FakeSyncServer`), comprobando en todos que ninguna petición contiene `SICK_LEAVE` ni la fecha de una baja, y que no aparecen conflictos espurios:
1. **Marcar como baja un día ya sincronizado:** la cola queda vacía y el siguiente `push` no envía nada para esa fecha; el otro dispositivo sigue con la versión anterior.
2. **Quitar la baja sin cambio remoto entretanto:** se envía un `UPSERT` con la última versión conocida y se aplica sin conflicto.
3. **Quitar la baja con cambio remoto entretanto:** el otro dispositivo cambió esa fecha; aparece un conflicto VERSION normal con las dos versiones reales.
4. **Llega una versión remota de un día que aquí es baja:** se guarda como versión conocida, la baja se mantiene, no hay conflicto y la UI marca «Tu cuenta tiene otra versión de este día».
5. **Rechazo en el servidor:** un test SQL comprueba que `sync_push` rechaza un día `SICK_LEAVE` (sin escribir nada) tras la migración de §11.
6. Primera vinculación y restauración con bajas (§8.4 y §9): se quedan locales y la vista previa las cuenta aparte.

## 9. Revisión tras restaurar (`REVIEW_REQUIRED`, D4-10) [V en datos: `data/RestoreReview.kt`; UI en §17]
Al restaurar una copia en una base vinculada (`restoreReviewRequired = true`), la sincronización se detiene. Para reanudarla:
1. Se descarga el estado del servidor (pull completo).
2. `LinkMergePlanner` compara **lo restaurado** (en el papel de «invitado») con **el servidor** (en el de «cuenta»).
3. Se muestra la misma vista previa que en la primera vinculación, con las mismas decisiones y la misma confirmación reforzada para sustituir datos de la cuenta.
4. Al confirmar, se aplican los cambios, se reconstruye la cola y se borra el indicador en una sola transacción.

**Bajas en una vinculación nueva o una restauración en otro dispositivo.** Las bajas solo existen en el dispositivo donde se marcaron (y en sus copias de seguridad). Por tanto:
- **En otro dispositivo** que se vincule a la cuenta, o que restaure desde el servidor, esos días aparecen **con la versión del servidor** (por ejemplo, «trabajo»), **no como baja**.
- Solo una **copia de seguridad JSON** hecha en el dispositivo original lleva las bajas a otro dispositivo. Al restaurarla en una base vinculada, se quedan como bajas locales (`LocalOnly`) y la vista previa de esta revisión las cuenta aparte: «N bajas se quedan solo en este dispositivo».
- La pantalla de vinculación lo explica antes de confirmar: «Las bajas médicas no se guardan en tu cuenta. En otros dispositivos esos días aparecerán como estén en la cuenta».

## 10. Puerta de privacidad de red (D4-2)
Condiciones para añadir `INTERNET` al manifiesto de producción (`PRIVACIDAD_RED_MLKIT_0.3.0.md` §10):
1. `IsolatedOcrServiceTest` en verde en un emulador; el OCR de producción pasa al proceso aislado.
2. Captura de tráfico en el emulador con la app usando OCR, inicio de sesión y sincronización contra la pila local: **solo tráfico hacia el host propio**.
3. `NetworkPrivacyTripwireTest` actualizado a propósito.
4. Network Security Config de §6.3.
5. **Aprobación expresa del propietario.**

Hasta entonces, el cliente HTTP se compila y se prueba en la JVM, pero producción sigue sin permiso de Internet.

## 11. Cambios en el servidor
| Cambio | Fase |
|---|---|
| `GOTRUE_JWT_EXP: ${TURNO_JWT_EXPIRY:?…}` y `TURNO_JWT_EXPIRY=900` (sin valor por defecto; hallazgo B5) | 1 (preparado en el repo; desplegado en la 7) |
| `GOTRUE_SESSIONS_INACTIVITY_TIMEOUT=2160h` (D4-7) | 1 (preparado y validado en la pila local; desplegado en la 7) |
| Migración: `day_error` rechaza `SICK_LEAVE` (D4-1) | 5 |
| Límite de peticiones a las RPC en el proxy (M2) | 7 |
| `GOTRUE_MAILER_OTP_EXP=900` y `GOTRUE_RATE_LIMIT_VERIFY` a 10 (§4.2) | 3 (hecho y validado en la pila local) |
| Plantillas de recuperación y reautenticación con código, servidas por el gateway en el puerto interno 8001 (§4.2) | 3 (hecho) |
| `/recover` responde siempre `200 {}` en el gateway (enumeración, §4.2) | 3 (hecho) |
| Ruta `/auth/v1/otp` en el gateway, solo si se elige el flujo (b) de §4.2 | 3 |
| Límite por IP en el gateway o el proxy para `/verify`, `/recover` y `/otp` (§4.2) | 7 |
| SMTP, dominio con SPF/DKIM/DMARC y HTTPS | 7 |
| Script de operador para crear cuentas (§4.2): `scripts/create-account.sh` | 4 (adelantado a la 3; hecho) |

## 12. Privacidad y RGPD
- **Qué recibe el servidor:** por cada día sincronizado, la fecha, el tipo (trabajo, libre, vacaciones), los intervalos con extras y el origen; tarifas, nóminas, perfil (nombre visible, alias, zona) y contrato; correo y metadatos de sesión en GoTrue.
- **Qué no recibe nunca:** las fechas de baja (D4-1), imágenes, texto del OCR ni diagnósticos.
- **EIPD:** debe dejar constancia de:
  - que el servidor nunca recibe las fechas de baja, cómo se garantiza (§8 y la migración de §11) y los tests de §8.5 que lo comprueban;
  - **el riesgo residual de inferencia por huecos:** si un día de baja nunca había llegado al servidor, la falta de datos en una serie de días de trabajo también puede insinuar una ausencia. Si ya estaba sincronizado, el servidor conserva la versión anterior y no hay hueco, pero sí una discrepancia entre dispositivos (§8.2). **Se acepta**, porque el servidor no recibe ni el motivo ni la naturaleza de la ausencia, y no distingue una baja de un día que el usuario simplemente no rellenó;
  - el efecto en las horas y nóminas entre dispositivos (§8.2), que se explica al usuario.
- **Región:** pendiente de confirmar (D4-8). Si no es de la UE, no se suben datos reales.
- **Antes de publicar:** política de privacidad (datos, finalidad, conservación, copias, derechos y cómo ejercerlos desde la app), registro de actividades, contrato de encargado con Oracle y con el proveedor de correo, formulario Data safety.

## 13. Pendiente del propietario
- Región de Oracle Cloud (D4-8).
- Dominio y proveedor de correo, antes de la fase 7 (D4-9).

## 14. Firma
- La 0.4.0 se firma con la **clave de release actual** (certificado `cbc0537b…a10de7`), así que se instala encima de la 0.3.0 con `install -r`.
- No se prevé rotar la clave. Si alguna vez hiciera falta, se haría con APK Signature Scheme v3 (`apksigner rotate` y lineage) y con un plan aprobado antes.

## 15. Fases
| Fase | Contenido | Criterio de «hecho» |
|---|---|---|
| 0 | Este documento | Aprobado por el propietario |
| 1 | Sesión real en el dominio (§5): formato de sesión v2, `NEEDS_REFRESH`, renovación serializada, transporte `suspend`; preparar B5 y la inactividad en `compose.yaml` | Tests JVM: caducar sin conexión no cierra la sesión; una renovación incierta reintenta con el mismo token; dos renovaciones simultáneas se serializan; la cancelación funciona. Los tests existentes siguen en verde. Lint sin errores |
| 2 | Puerta de privacidad de red (§10) | Las condiciones 1–4 de §10 cumplidas y la aprobación del propietario |
| 3 | Primero, la verificación previa de §4.2 en la pila local. Después, el cliente HTTP (§6) | Resultado de §4.2 documentado (flujo elegido, respuesta idéntica, caducidad, reautenticación). Tests de integración en la JVM: inicio de sesión, renovación, `401`, sin conexión, `sync_push`/`sync_pull`; test de redacción de logs |
| 4 | Pantallas de inicio de sesión y recuperación con código (§4), reinicio tras iniciar sesión (§7), primera vinculación conectada, script de operador | Inicio y cierre de sesión con cuentas sintéticas en emulador contra la pila local; TalkBack, texto al 200 % y tema oscuro revisados |
| 5 | Sincronización en la app: planificación en primer plano (al abrir, al volver y tras guardar), conflictos conectados, bajas locales (§8), revisión tras restaurar (§9). **WorkManager pasa a la fase 2:** añade `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED` y `FOREGROUND_SERVICE` al manifiesto, y cambiar la lista exacta de `NetworkPrivacyTripwireTest` es la condición 3 de §10 | Dos emuladores con la misma cuenta: conflicto y resolución, borrados y reintentos sin duplicados; los tests de §8.5 en verde |
| 6 | Borrado de cuenta y «quitar los datos» (§7) | Tras borrar: ni base, ni sesión, ni clave en el dispositivo; ninguna fila en el servidor |
| 7 | Servidor (§11): staging actualizado, dominio, HTTPS, SMTP, límites | Suites del backend en verde en ARM64; healthcheck HTTPS correcto |
| 8 | Legal (§12) | Documentos publicados y enlazados desde la app |
| 9 | Prueba de extremo a extremo con dos dispositivos de prueba (nunca el A53 personal) y lista de publicación | Checklist completa; APK firmada con la clave actual que se instala encima de la 0.3.0 |

## 16. Cambios respecto al documento de la 0.3.0
- D-A1: decidida como está implementada (vuelta a invitado), no como recomendaba aquel documento.
- §7.2: reinicio de la tarea, no del proceso.
- §9: no hay Edge Function ni clave privilegiada en ningún servicio permanente; el backend es Supabase autoalojado en Oracle con RPC propias. El token de acceso dura 15 min, no 1 h.
- D-A6: supabase-kt descartado (D4-5).
- D-A8: el borrado de cuenta entra en la 0.4.0.
- Google (§3 de aquel documento): fuera de la 0.4.0.

## 17. Registro de implementación
| Fase | Estado | Evidencia |
|---|---|---|
| 1 | **Hecha (2026-12-09)** | `AuthManagerTest`: `expiringOfflineNeverEndsTheSession`, `anUncertainRefreshIsRetriedWithTheSameRefreshToken`, `concurrentCallsShareASingleRefresh`, `callsAreBoundedByATimeoutAndCancellable`, `a401IsRefreshedAndRetriedOnceAndASecondOneEndsTheSession`, `theNewPairIsPersistedBeforeItIsUsed`. Sesión en formato 2 (`EncryptedSessionVault`). `compose.yaml` sin valores por defecto para `TURNO_JWT_EXPIRY` y `TURNO_SESSIONS_INACTIVITY_TIMEOUT`. 391 tests JVM en verde; lint sin errores |
| 3 | **Hecha (2026-12-09)** | §4.2 verificado (`tests/code-flow-test.sh`, 22/22): flujo (a), plantillas con código, `/recover` normalizado en el gateway, `scripts/create-account.sh`. Cliente: `GoTrueAuthProviderTest`, `RpcSyncTransportTest` y `RedactingLoggerTest` (MockWebServer, 15/15); `BackendIntegrationTest` contra la pila local con `tests/app-client-it.sh` (7/7: inicio de sesión, rotación y reutilización del refresh token, `401` con renovación y reintento, `sync_push`/`sync_pull`, aislamiento entre cuentas, sin servidor, borrado de cuenta). `tests/static-checks.sh` 158/158. Producción sigue sin permiso de Internet ni URL |
| 5 | **Dominio, datos y servidor hechos (2026-12-09); UI pendiente** | Bajas `LocalOnly` (`SyncModel`, `SyncCodecs`, `SyncEngine`, `SyncStore`, `ScheduleRepository`); §8.5 tests 1–4 y 6 en `SyncEngineTest` (con `FakeSyncServer.forbidden`, que hace fallar cualquier petición con la fecha de una baja), `SyncStoreTest` y `AccountLinkingTest`; test 5: migración `20261209000000_sick_leave_local_only.sql` (SQL 78/0, borrado 33/0, retención 28/0, concurrencia) y `BackendIntegrationTest` 8/8, `api-security-test.sh` 61/0, `data-integrity-test.sh` 43/0. Revisión tras restaurar (`RestoreReview`, test de Room). `SyncRunner` y `ForegroundSyncScheduler`. Sin cambio de esquema de Room. 425 tests JVM (debug), lint sin errores, `static-checks.sh` 160/160 |
| 4 | **Código hecho (2026-12-09); QA en emulador pendiente de la puerta (fase 2)** | Pantalla de cuenta con inicio de sesión por correo, «¿Primera vez o has olvidado la contraseña?» con código (reenviar a los 60 s), elegir y cambiar contraseña (con el código de reautenticación si la sesión tiene más de 24 h), sin «Crear cuenta» (D4-6). Reinicio de la tarea tras iniciar sesión (A3). Vinculación conectada (`AccountServices.linkingBackend`). Proveedor real solo si la compilación tiene servidor (`-Pturnocontrol.backendUrl`); release, sin URL. `AccountFlowsTest` (6/6, Robolectric). **Pendiente:** inicio y cierre de sesión en emulador contra la pila local, TalkBack, texto al 200 % y tema oscuro: requieren el permiso de Internet (D4-2) |
| 5 | **UI hecha (2026-12-09); QA con dos emuladores pendiente de la puerta** | Sincronizar ahora, al abrir, al volver y tras guardar (`ForegroundSyncScheduler`); conflictos conectados; revisión tras restaurar reutilizando la pantalla de vinculación (`RestoreReviewBackend`); «Solo en este dispositivo. Este día no se sincroniza» y «Tu cuenta tiene otra versión de este día» en el detalle del día; aviso en el Resumen; aviso de bajas antes de vincular. **Pendiente:** la prueba con dos emuladores (criterio de la fase) y WorkManager (fase 2) |
| 6 | **Hecha en datos y UI (2026-12-09); QA en emulador pendiente de la puerta** | `AccountRemoval` (servidor primero; si falla no se borra nada local; después invitado y borrado del directorio de la cuenta, su sesión y su clave de Keystore), `AccountRemovalTest` 4/4; frase de confirmación y contraseña en la UI. `BackendIntegrationTest` 9/9 (incluye borrado con inicio de sesión reciente y `scope=local`). Tests JVM: 437 debug, 395 release, 437 verification; lint sin errores; APK debug y release construidos y sin `INTERNET` en sus manifiestos |
| Prueba en dispositivo | **Hecha el 2026-12-09 en el Samsung A53 (SM-A536B, Android 16)** por decisión expresa del propietario: excepción a «nunca el A53 personal» y **aprobación de `INTERNET` solo para una compilación de pruebas** (D4-2 sigue cerrada para debug, verification y release) | Compilación `syncDeviceVerification` (`-Pturnocontrol.netExperiment=syncDeviceVerification`): app aparte `com.turnocontrol.syncdevice` instalada junto a la 0.3.0 sin tocarla; `INTERNET` solo en su manifiesto; telemetría de ML Kit quitada (como la estrategia B); texto sin cifrar solo hacia `127.0.0.1`, la pila local por `adb reverse`. Cuentas sintéticas. **Recorrido superado:** datos de invitado → código por correo → contraseña → reinicio sin «atrás» → vinculación (la baja no se envía: comprobado en la base del servidor) → sincronización automática tras guardar → edición sin conexión (fallo de red limpio, cambio conservado) → conflicto real con el «otro dispositivo» y resolución → versión de la cuenta bajo una baja → quitar la baja da conflicto, nunca sobrescritura → quitar los datos del dispositivo (directorio y sesión borrados, invitado intacto) → volver a entrar recupera la cuenta del servidor → eliminar la cuenta (servidor y dispositivo a cero). Log de depuración sin tokens ni correos. Tests instrumentados en el A53: `KeystoreSessionVaultTest` 9/9 con el Keystore real, `AccountStorageDirectoryTest` 1/1, persistencia 6/6 (`RestartPersistenceTest` se niega fuera de `.verification`, por diseño). **Fallos encontrados y corregidos:** (1) «Tu cuenta tiene otra versión» no se actualizaba tras sincronizar hasta reiniciar → `SyncStore.passes` y `CalendarSyncInfoTest`; (2) **privacidad:** al borrar una cuenta creada por el operador quedaba su correo en `auth.audit_log_entries` (el alta tiene como actor a `service_role` y la cuenta en `traits`) → migración `20261209010000_account_deletion_operator_audit.sql` y prueba SQL (borrado 34/0; falla sin la migración); (3) texto de invitado que hablaba de «crear una cuenta». **No medido:** tráfico de red del móvil (captura de la fase 2), TalkBack, texto al 200 % y la prueba con dos dispositivos físicos |
| Cierre (2026-12-09) | **Proyecto cerrado sin servidor de producción** (decisión del propietario) | La 0.4.0 definitiva es local: sin `INTERNET`, sin URL de servidor; la sincronización queda implementada, probada e inactiva. Fases 2, 7, 8 y 9 no aplican a esa versión. Corregidos en el cierre: tiempo constante de `/recover` (guardián interno) y sincronización en arranque en frío. Resultados y procedimientos: [CIERRE_PROYECTO_0.4.0.md](CIERRE_PROYECTO_0.4.0.md) |

