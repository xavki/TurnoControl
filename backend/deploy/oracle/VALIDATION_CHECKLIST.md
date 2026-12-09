# Lista de validación

Estados: **✔ superado** (ejecutado, con evidencia) · **◐ parcial** · **☐ pendiente** (necesita el servidor real o una decisión).

**Entorno de la fase 5F.1C, etapa 0 (2026-11-24):**
- Docker Desktop en un PC **x86_64**. Se usaron las variantes **amd64** de las mismas imágenes fijadas por digest de índice.
- Pila aislada con el proyecto `turnocontrol-validation-5f1c0` (`tests/compose.validation.yaml`), secretos sintéticos y cuentas sintéticas.
- **No se ha ejecutado nada en ARM64 ni en Oracle.**

## Configuración
| Comprobación | Estado | Evidencia |
|---|---|---|
| `tests/static-checks.sh` (configuración resuelta, secretos, scripts, finales de línea y regresiones) | ✔ | 113 superadas, 0 fallidas |
| db, auth y rest sin puertos publicados; el gateway solo en `127.0.0.1` | ✔ | Configuración resuelta y `docker ps` en ejecución |
| `caddy validate` con la imagen fijada | ✔ | `Valid configuration` |
| Las imágenes funcionan juntas | ✔ amd64 / ☐ arm64 | Pila healthy en 23–25 s |
| Las 4 imágenes publican arm64 | ✔ | Metadatos de Docker Hub |

## Base de datos
| Comprobación | Estado | Evidencia |
|---|---|---|
| 75 pruebas SQL y concurrencia en `postgres:16` | ✔ | 75/0, concurrencia superada. **0.4.0 (2026-12-09):** 78/0 con la migración de las bajas (D4-1), concurrencia superada |
| 75 pruebas SQL y concurrencia en `supabase/postgres:17.6.1.136` (sin shim) | ✔ / ☐ 0.4.0 | 75/0, concurrencia superada. Las 78 de la 0.4.0 no se han repetido con esta imagen |
| `migrate.sh`: simulación, `--apply --first-install` y nueva simulación sin pendientes | ✔ | 3 aplicados, después 0 pendientes |
| `verify_deployment.sql` y `verify_runtime_settings.sql` | ✔ | 15/15 y 3/3 |
| Migración interrumpida (error o backend terminado) sin dejar nada a medias | ✔ | Sin esquema, rol ni RPC; el reintento limpio funciona |
| `migrate.sh` y `backup.sh` rechazan contenedores ajenos (otro proyecto, imagen PostgreSQL normal o inexistente) | ✔ | Dos señuelos desechables |

## Autenticación (JWT reales de GoTrue)
| Comprobación | Estado |
|---|---|
| Token válido aceptado; `role` y `aud` = `authenticated` | ✔ |
| Firma alterada, otro secreto, token basura, `alg=none` o payload cambiado a B: 401 | ✔ |
| Token caducado, audiencia incorrecta, sin `exp`, sin `sub` o `sub` que no es UUID: denegado | ✔ |
| Sin token, o clave anon como sesión: denegado | ✔ |
| Roles `service_role`, `supabase_admin`, `turno_owner`, `postgres`, `authenticator` o `supabase_auth_admin` falsificados: denegados | ✔ |
| Claims extra con la cuenta de B: se sigue viendo exactamente lo de A | ✔ |
| `iss` ajeno: **aceptado** (PostgREST no valida `iss`; documentado) | ◐ limitación |
| Tras cerrar sesión, GoTrue rechaza la sesión; el token de acceso sigue valiendo en las RPC hasta que caduca | ◐ limitación (documentada, con controles propuestos) |
| Enumeración de cuentas y límites por IP de GoTrue | ☐ (manual, con SMTP real) |

## Escalada de privilegios (pruebas negativas directas con las credenciales de `authenticator`)
| Comprobación | Estado |
|---|---|
| `SET ROLE` a `supabase_admin`, `service_role`, `turno_owner`, `postgres`, `supabase_auth_admin`, `pg_read_all_data`, `pg_write_all_data` o `pg_execute_server_program`: denegado | ✔ |
| `authenticator` o `authenticated` leyendo `turno.*`, `auth.users` o `turno_deploy`: denegado | ✔ |
| `CREATE TABLE`, `CREATE ROLE` o `COPY … TO PROGRAM`: denegado | ✔ |
| Roles sin contraseña (`pgbouncer`, `supabase_storage_admin`, …): no pueden iniciar sesión | ✔ |

## Autorización y sincronización por HTTP (`api-security-test.sh`, 60/60)
| Comprobación | Estado |
|---|---|
| El gateway devuelve 404 para tablas, otras funciones, `/admin`, `/authorize`, peticiones sin `apikey` o con una incorrecta, y GET a las RPC | ✔ |
| A no ve los datos de B; B no alcanza el registro de A, y el conflicto no revela nada | ✔ |
| Idempotencia, reenvío tras «timeout», conflicto, reintento con la versión remota, lápidas y paginación | ✔ |
| `user_id` o `p_user_id` inyectados, inyección SQL en la clave y en el cursor, `operation_id` no UUID, lote de 101, JSON malformado, cuerpo de más de 2 MB (413) | ✔ |
| Concurrencia sobre el mismo día: una aplicada y otra en conflicto; un único registro | ✔ |
| Resiliencia (`resilience-test.sh`, 9/9): desconexión antes y después del commit, dos cuentas a la vez, reinicio de PostgREST con tráfico | ✔ |

## Privacidad
| Comprobación | Estado |
|---|---|
| Baja con texto adicional: REJECTED; baja con fecha y estado: APPLIED | ✔ |
| Registros sin secretos, JWT, correos ni contenido sincronizado (`log-privacy-scan.sh`, también después de las desconexiones de `resilience-test.sh`) | ✔ (tras poner GoTrue en `warn` y filtrar el registro de errores del gateway) |
| Revisión legal (art. 9 del RGPD), EIPD y política de privacidad | ☐ |
| Veredicto de privacidad de la app | **PRIVACY NOT VERIFIED** (sin cambios) |

## Copias y restauración
| Comprobación | Estado |
|---|---|
| Fallo seguro sin destinatario, sin destino externo, con un destinatario que no es age, con un directorio no válido o relativo, sin rclone, con retención inferior a 2 días o con una línea inyectada | ✔ |
| Copia cifrada (sin texto en claro), con suma de comprobación y con la base correcta | ✔ |
| Detección de byte alterado, truncado, vacío, falta de sha o de roles, sha alterado, archivo sin cifrar y nombre inesperado | ✔ |
| Clave equivocada: el simulacro falla antes de crear nada | ✔ |
| Copia interrumpida (fallo de cifrado o SIGTERM): sin restos | ✔ |
| Simulacro: 20/20 comprobaciones y recuentos más huella idénticos al origen | ✔ (tras corregir los privilegios posteriores a la restauración) |
| Simulacro interrumpido: el contenedor se elimina | ✔ |
| Subida externa con rclone | ☐ (rclone no instalado en el PC; destino sin decidir) |

## Operación
| Comprobación | Estado |
|---|---|
| Apagado controlado (PostgreSQL limpio) y arranque con los datos persistidos | ✔ |
| `healthcheck.sh` y control negativo (gateway parado) | ✔ (en Windows con un sustituto de `free`) |
| Tiempo de espera de cabeceras del gateway (cliente lento cortado) | ✔ 10,0 s |
| Estabilidad de `api-security-test.sh` | ✔ 6 ejecuciones seguidas con 60/60 (tras corregir la prueba de firma alterada, que fallaba de forma intermitente) |
| Consumo: reposo ~108 MiB y pico ~158 MiB entre los 4 servicios, sin OOM | ✔ (amd64) |

## Staging privado en ARM64 (5F.1C etapa 1, Oracle VM.Standard.A1.Flex)
Proyecto `turnocontrol-staging` (`compose.staging.yaml`), gateway solo en `127.0.0.1:18080`, cuentas y datos sintéticos.

| Comprobación | Resultado |
|---|---|
| Imágenes `linux/arm64` con los digests fijados; PostgreSQL 17.6 en `aarch64` | ✔ |
| Arranque en secuencia (db, auth, rest, gateway), todo healthy; ningún puerto en `0.0.0.0`; sin respuesta desde la IP privada ni desde Internet | ✔ |
| `migrate.sh`: simulación, aplicación, sin pendientes, checksums registrados iguales a los archivos; un segundo `--first-install` se rechaza | ✔ |
| `verify_deployment.sql` 15/15 y `verify_runtime_settings.sql` 3/3 | ✔ |
| Escalada con las credenciales reales de `authenticator`: 23/23 denegadas; `authenticator` solo es miembro de `anon` y `authenticated` | ✔ |
| Suite SQL en la imagen arm64: 75/75, y concurrencia | ✔ |
| `api-security-test.sh`: 60/60 (×4, también tras reiniciar `auth`, `rest` y la pila completa) | ✔ |
| `resilience-test.sh` 9/9 · `data-integrity-test.sh` 42/42 · `log-privacy-scan.sh` superado | ✔ |
| `session-lifecycle-test.sh` 14/14: caducidad real a los 900 s, recuperación con el refresh token, rotación y revocación de familia (con la ventana de 10 s documentada) | ✔ / ◐ ventana |
| Copias: fallo seguro, rechazo de contenedores ajenos, copia cifrada, detección de alteración y truncado | ✔ |
| Simulacro arm64: 20/20 y recuentos más huella idénticos; con una clave equivocada falla antes de crear nada | ✔ |
| Purga simulada de `applied_mutations`: reenviar una operación devuelve CONFLICT y nunca la duplica | ✔ |
| Parada y arranque controlados de toda la pila: datos idénticos | ✔ |
| Alta y autoconfirmación cerradas al terminar (`422 signup_disabled`) | ✔ |
| Contenedores existentes intactos (ID, inicio, 0 reinicios) | ✔ |

## Fase 5F.1D, cierre del backend (local, x86_64; regresión final única desde cero)
Ver `ACCOUNT_LIFECYCLE.md`. **No desplegado** en el staging de Oracle.

| Comprobación | Resultado |
|---|---|
| `static-checks.sh` | ✔ 146/146 |
| SQL en `postgres:16` y en `supabase/postgres:17.6.1.136`: sincronización 75, borrado 33 y retención 28, más concurrencia y 4 órdenes de borrado frente a push | ✔ en los dos |
| Migraciones: 2 nuevas (borrado y retención) más la base de privilegios re-ejecutable; `verify_deployment` 20/20 | ✔ |
| `refresh-token-policy-test.sh` con intervalos 0, 2 y 10 s | ✔ 26/27/27 → intervalo 0 por defecto |
| `account-deletion-test.sh` con GoTrue real, incluido el barrido de todas las columnas de `auth`, `turno` y `turno_ops` | ✔ 27/27, 0 restos |
| Regresión: HTTP 60/60, resiliencia 9/9, integridad 42/42, sesión 8/8 y registros sin datos sensibles | ✔ |
| Simulacro de restauración con la base de privilegios y las tablas nuevas | ✔ 25/25, recuentos idénticos |
| `backup-destination-test.sh` (almacenamiento falso) | ✔ 34/34 |
| Adaptador rclone con la imagen `rclone/rclone` v1.76.0 y un remoto `:local:` | ✔ marcador, subida, status y fetch (la subida interrumpida solo se probó con `dir`) |
| `email-auth-test.sh` con Mailpit | ✔ 41/41; tope global 1/1 |
| Propuesta HTTPS validada con Caddy v2.11.4 (mismo digest que el proxy existente) y v2.11.9 | ✔ |
| ARM64 de lo nuevo | ☐ no ejecutado (necesita desplegar en el staging, con un manifiesto nuevo) |
| Correo real, dominio, bucket real, HTTPS público | ☐ decisiones del propietario |

## Pila de validación de la 0.4.0 (2026-12-09)
Receta reproducible en el PC de desarrollo (Docker Desktop, Git Bash). Solo secretos y cuentas sintéticas; la pila escucha en `127.0.0.1`.

1. **Secretos sintéticos** en una carpeta temporal fuera del repositorio (el archivo no sobrevive a esa carpeta; se regenera cuando haga falta):
   - En Windows, `python3` es el alias de la Store: crear un envoltorio `python3` que ejecute `python` y ponerlo delante en el `PATH` (con rutas `/c/...`, no `C:/...`).
   - `bash scripts/generate-secrets.sh <tmp>/v.env` y después fijar: `TURNO_API_EXTERNAL_URL` y `TURNO_SITE_URL` = `http://127.0.0.1:18080`; `TURNO_DISABLE_SIGNUP=true`; `TURNO_SMTP_HOST=turnocontrol-mailpit`, `TURNO_SMTP_PORT=1025`, `TURNO_SMTP_ADMIN_EMAIL=noreply@example.invalid`; **`TURNO_SMTP_USER` y `TURNO_SMTP_PASS` vacíos** (GoTrue rechaza la autenticación PLAIN sin cifrar contra Mailpit: «unencrypted connection»); añadir `TURNO_RATE_LIMIT_EMAIL_SENT=1000`.
2. **Arranque:** `docker compose -p turnocontrol-validation-5f1c0 -f compose.yaml -f tests/compose.validation.yaml --env-file <tmp>/v.env up -d --wait`.
3. **Migraciones:** `TURNO_PROJECT=turnocontrol-validation-5f1c0 TURNO_CONTAINER_PREFIX=turnocontrol-validation-5f1c0 TURNO_ENV_FILE=<tmp>/v.env bash scripts/migrate.sh --apply --first-install`. Para aplicar una migración nueva sin copia previa: `down`, borrar **solo** los volúmenes `turnocontrol-validation-5f1c0_pgdata` y `_db_config`, y repetir 2 y 3.
4. **Pruebas** (mismas variables más `TURNO_TEST_BASE=http://127.0.0.1:18080`, `TURNO_TEST_MAILPIT=http://127.0.0.1:18025`, `TURNO_TEST_ANON_KEY` y `TURNO_TEST_DB_CONTAINER=turnocontrol-validation-5f1c0-db`):
   - `tests/code-flow-test.sh` (§4.2, 24/24, incluye el tiempo constante de `/recover`) y `tests/app-client-it.sh` (cliente de la app en la JVM, 9/9). Los límites de GoTrue están en memoria: `docker restart turnocontrol-validation-5f1c0-auth` antes de repetirlas seguidas.
   - `tests/api-security-test.sh` (61/61, con `TURNO_TEST_JWT_SECRET`) y `tests/data-integrity-test.sh` (43/43) necesitan **modo staging**: una copia del entorno con `TURNO_DISABLE_SIGNUP=false` y `TURNO_MAILER_AUTOCONFIRM=true`, `up -d --wait turnocontrol-auth` con ella, y al terminar volver a `v.env`.
   - `bash backend/scripts/run-local-tests.sh` es independiente de la pila (contenedor desechable): SQL 78/0, borrado 34/0, retención 28/0 y concurrencia.
5. **App contra la pila:** `-Pturnocontrol.backendUrl=http://127.0.0.1:18080 -Pturnocontrol.anonKey=<anon>` en una compilación debug o verification. Sin el permiso de Internet (puerta D4-2) la app instalada no puede conectar; los tests de integración corren en la JVM.
6. **Limpieza:** `down` del proyecto y borrado de sus volúmenes `turnocontrol-validation-5f1c0_*`; borrar la carpeta temporal.

| Comprobación 0.4.0 | Estado | Evidencia |
|---|---|---|
| Alta cerrada con código (flujo a), plantillas con código, `/recover` sin enumeración por estado | ✔ | `code-flow-test.sh` 22/22 |
| Diferencia de tiempo de `/recover` con y sin cuenta | ✔ corregida con `turnocontrol-recover-guard` (1505 ms frente a 1504 ms) | `code-flow-test.sh` 24/24 |
| Política de refresh tokens con inactividad de 90 días (D4-7) | ✔ | `refresh-token-policy-test.sh` 26/26 |
| Cliente de la app: sesión, rotación, `401`, RPC, aislamiento, borrado de cuenta, `logout` local, rechazo de bajas | ✔ | `app-client-it.sh` 9/9 |
| Bajas rechazadas por el servidor (D4-1) | ✔ | SQL 78/0, `api-security-test.sh` 61/0, `data-integrity-test.sh` 43/0 |
