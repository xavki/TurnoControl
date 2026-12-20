# TurnoControl 0.4.1 — candidata final de mantenimiento / final maintenance candidate

**Estado: sin publicar.** El APK firmado está solo en local, en `TurnoControl-Entregables-0.4.1\` (fuera del
repositorio). La versión publicada en GitHub sigue siendo la [0.4.0](RELEASE_NOTES_0.4.0.md).

| Archivo | Tamaño | SHA-256 |
|---|---|---|
| `TurnoControl-0.4.1-release-signed.apk` | 53 090 249 bytes | `5cb8730bdebfd324b8714bd705c638bbdc1e1070f7c5a42436800397f7b63b1a` |
| `TurnoControl-0.4.1-release-signed.aab` | 28 277 933 bytes | `48afdaf7039ab43d97846d25d9708bc293b5bb4eddafb885bb45beb63399fbfb` |

---

## Español

Versión de mantenimiento surgida de la auditoría final. **No añade funciones** y no cambia la base de datos ni el
formato de las copias de seguridad. Sigue funcionando por completo sin cuenta, sin Internet y sin servidor.

### Correcciones
- Una tarifa escrita en notación científica (por ejemplo `1e999999999`) cerraba la app al guardar. Ahora solo se
  aceptan importes normales entre 0 y 100000 EUR/h, con hasta 4 decimales.
- Los cambios de Ajustes que no se guardaban parecían guardados al volver a entrar. Ahora se descartan al abrir
  Ajustes de nuevo.
- Un archivo de preferencias dañado impedía para siempre exportar o restaurar copias. Ahora se reinicia solo el tema.
- Un toque accidental fuera del editor de turnos borraba las horas elegidas. Ahora solo se cierra con «Cancelar
  registro» o «Atrás».

### Instalación
- **Encima de la 0.4.0 o la 0.3.0, sin desinstalar:** conserva todos los datos (misma firma, `versionCode` 5).
  Probado en emulador: 0.4.0 → 0.4.1 con un turno guardado, en modo avión y tras reiniciar el dispositivo.
- Antes, por precaución: Ajustes › Copia de seguridad › Exportar.

### Verificación
- Certificado de firma (SHA-256): `cbc0537bd1bfbcf2fce13d13e742141246455d8770522a4cb32d059996a10de7` (el mismo que la 0.3.0 y la 0.4.0).
- `versionCode` 5 · `versionName` 0.4.1 · único permiso: `com.turnocontrol.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` (interno de Android).

---

## English

Maintenance release from the final audit. **No new features**, no database or backup format change. It still works
completely without an account, without Internet and without a server. **Not published**: the signed APK is local only.

Fixes: a rate typed in scientific notation crashed the app on save; unsaved settings looked saved when Ajustes was
reopened; a corrupt preferences file blocked backup export/restore for good; a stray tap outside the shift editor
discarded the chosen times.

Install on top of 0.4.0 or 0.3.0 without uninstalling: data is kept (same signing key, `versionCode` 5).
