#!/usr/bin/env bash
# 0.4.0 pre-verification (docs/ARQUITECTURA_0.4.0.md §4.2): closed sign-up + first password by e-mailed CODE (flow a:
# /recover + /verify type=recovery). Runs against a VALIDATION stack (tests/compose.validation.yaml) whose GoTrue sends
# to the FAKE SMTP server (Mailpit) and has TURNO_DISABLE_SIGNUP=true, TURNO_MAILER_OTP_EXP=900 and a high
# TURNO_RATE_LIMIT_EMAIL_SENT. Accounts are created with scripts/create-account.sh. Synthetic @example.invalid only.
#   usage: TURNO_TEST_BASE=http://127.0.0.1:18080 TURNO_TEST_ANON_KEY=... TURNO_TEST_MAILPIT=http://127.0.0.1:18025 \
#          TURNO_TEST_DB_CONTAINER=<validation db> TURNO_PROJECT=... TURNO_CONTAINER_PREFIX=... TURNO_ENV_FILE=... \
#          tests/code-flow-test.sh
# The verify rate-limit check runs LAST: it exhausts this IP's /verify budget for 5 minutes.
set -euo pipefail
PY=python3; "$PY" -c "" 2>/dev/null || PY=python
HERE=$(cd "$(dirname "$0")/.." && pwd)
BASE=${TURNO_TEST_BASE:?}; KEY=${TURNO_TEST_ANON_KEY:?}; MP=${TURNO_TEST_MAILPIT:?}; DB=${TURNO_TEST_DB_CONTAINER:?}
case "$BASE$MP" in http://127.0.0.1:*http://127.0.0.1:*) ;; *) echo "solo contra loopback" >&2; exit 2;; esac
case "$DB" in *validation*) ;; *) echo "TURNO_TEST_DB_CONTAINER solo puede ser de validación" >&2; exit 2;; esac
WORK=$(mktemp -d); trap 'rm -rf "$WORK"' EXIT; BODY="$WORK/body"
pass=0; fail=0
check() { if [ "$2" = "$3" ]; then echo "PASS  $1"; pass=$((pass + 1)); else echo "FAIL  $1 (esperado '$3', obtenido '$2')"; fail=$((fail + 1)); fi; }
note() { echo "INFO  $*"; }
http() { curl -s -o "$BODY" -w '%{http_code}' -m 15 "$@" || echo 000; }
field() { "$PY" -c 'import json,sys; d=json.load(open(sys.argv[1])); exec("print(" + sys.argv[2] + ")")' "$BODY" "$1"; }
db() { docker exec -i "$DB" psql -U supabase_admin -d postgres -XAt -c "$1" < /dev/null; }
addr() { echo "turno-code-$(openssl rand -hex 4)@example.invalid"; }
account() { local e; e=$(addr); "$HERE/scripts/create-account.sh" "$e" >/dev/null; echo "$e"; }
json_auth() { http -X POST "$BASE/auth/v1/$1" -H "apikey: $KEY" -H 'Content-Type: application/json' -d "$2"; }
recover() { json_auth recover "{\"email\":\"$1\"}"; }
verify() { http -X POST "$BASE/auth/v1/verify" -H 'Content-Type: application/json' -d "{\"type\":\"$1\",\"email\":\"$2\",\"token\":\"$3\"}"; }
login() { json_auth "token?grant_type=password" "{\"email\":\"$1\",\"password\":\"$2\"}"; }
mail_ids() { curl -s -m 10 "$MP/api/v1/messages?limit=500" | "$PY" -c 'import json,sys
want=sys.argv[1].lower()
for m in json.load(sys.stdin).get("messages", []):
    if any((t.get("Address") or "").lower() == want for t in (m.get("To") or [])): print(m["ID"])' "$1"; }
mail_count() { mail_ids "$1" | wc -l | tr -d ' '; }
wait_mail() { local i; for i in $(seq 1 30); do [ "$(mail_count "$1")" -ge "$2" ] && return 0; sleep 0.5; done; return 0; }
# The 6-digit code in the NEWEST message to $1 (and nothing that looks like a link).
mail_code() { local id; id=$(mail_ids "$1" | head -1); [ -n "$id" ] || { echo ""; return; }
  curl -s -m 10 "$MP/api/v1/message/$id" | "$PY" -c 'import json,re,sys
d=json.load(sys.stdin); t=(d.get("Text") or "") + " " + (d.get("HTML") or "")
codes=re.findall(r"(?<!\d)\d{6}(?!\d)", t); print(codes[0] if codes else "")'; }
mail_has_link() { local id; id=$(mail_ids "$1" | head -1)
  curl -s -m 10 "$MP/api/v1/message/$id" | "$PY" -c 'import json,sys
d=json.load(sys.stdin); t=(d.get("Text") or "") + (d.get("HTML") or ""); print("verify?" in t or "token=" in t)'; }
users() { db "select count(*) from auth.users"; }

check "GoTrue: alta cerrada (disable_signup=true)" "$(http "$BASE/auth/v1/settings" -H "apikey: $KEY"; field 'd["disable_signup"]')" "200True"

# ---------- 1. Flow (a) with closed sign-up; it never creates accounts
before=$(users)
check "alta pública rechazada (/signup)" "$(json_auth signup "{\"email\":\"$(addr)\",\"password\":\"$(openssl rand -hex 16)\"}"; field 'd.get("error_code")')" "422signup_disabled"
recover "$(addr)" >/dev/null; recover "$(addr)" >/dev/null
check "recuperación con correos inexistentes: no crea cuentas" "$(users)" "$before"
E1=$(account); P1="Clave-$(openssl rand -hex 8)"
check "recuperación de una cuenta creada por el operador: 200" "$(recover "$E1")" 200
wait_mail "$E1" 1; C1=$(mail_code "$E1")
check "el correo trae un código de 6 cifras" "$(echo "$C1" | grep -cE '^[0-9]{6}$')" 1
check "el correo no trae ningún enlace" "$(mail_has_link "$E1")" False
check "verificar con un código erróneo: rechazado" "$(verify recovery "$E1" 000000 | cut -c1)" 4
check "verificar el código (sin apikey, como en el gateway): sesión" "$(verify recovery "$E1" "$C1"; field '"access_token" in d and "refresh_token" in d')" "200True"
AT=$(field 'd["access_token"]')
check "el mismo código no sirve dos veces" "$(verify recovery "$E1" "$C1" | cut -c1)" 4

# ---------- 4. First password right after verifying, with REQUIRE_REAUTHENTICATION=true
check "cambiar la contraseña con la sesión recién verificada: 200 (sin nonce)" \
  "$(http -X PUT "$BASE/auth/v1/user" -H "apikey: $KEY" -H "Authorization: Bearer $AT" -H 'Content-Type: application/json' -d "{\"password\":\"$P1\"}")" 200
check "inicio de sesión con la contraseña nueva: 200" "$(login "$E1" "$P1")" 200
AT2=$(field 'd["access_token"]')
# A session older than 24 h needs the reauthentication nonce (GoTrue's rule; simulated by aging the session).
db "update auth.sessions set created_at = now() - interval '25 hours' where user_id = (select id from auth.users where email = '$E1')" >/dev/null
check "sesión de más de 24 h: cambiar la contraseña sin nonce se rechaza" \
  "$(http -X PUT "$BASE/auth/v1/user" -H "apikey: $KEY" -H "Authorization: Bearer $AT2" -H 'Content-Type: application/json' -d '{"password":"Otra-Clave-0001"}'; field 'd.get("error_code")')" "400reauthentication_needed"
n=$(mail_count "$E1")
check "pedir el código de reautenticación: 200" "$(http "$BASE/auth/v1/reauthenticate" -H "apikey: $KEY" -H "Authorization: Bearer $AT2")" 200
wait_mail "$E1" $((n + 1)); N1=$(mail_code "$E1")
check "el código de reautenticación llega por correo, sin enlace" "$(echo "$N1" | grep -cE '^[0-9]{6}$')$(mail_has_link "$E1")" "1False"
check "con el nonce, el cambio de contraseña funciona" \
  "$(http -X PUT "$BASE/auth/v1/user" -H "apikey: $KEY" -H "Authorization: Bearer $AT2" -H 'Content-Type: application/json' -d "{\"password\":\"Otra-Clave-0001\",\"nonce\":\"$N1\"}")" 200

# ---------- 3. The code expires after 15 minutes
E3=$(account); recover "$E3" >/dev/null; wait_mail "$E3" 1; C3=$(mail_code "$E3")
db "update auth.users set recovery_sent_at = now() - interval '14 minutes' where email = '$E3'" >/dev/null
check "código con 14 minutos: válido" "$(verify recovery "$E3" "$C3")" 200
E4=$(account); recover "$E4" >/dev/null; wait_mail "$E4" 1; C4=$(mail_code "$E4")
db "update auth.users set recovery_sent_at = now() - interval '16 minutes' where email = '$E4'" >/dev/null
check "código con 16 minutos: caducado (otp_expired)" "$(verify recovery "$E4" "$C4"; field 'd.get("error_code")')" "403otp_expired"

# ---------- 2. Identical answer whether or not the account exists (status, headers, body), also when rate-limited
shape() { curl -s -i -m 15 -X POST "$BASE/auth/v1/recover" -H "apikey: $KEY" -H 'Content-Type: application/json' -d "{\"email\":\"$1\"}" | tr -d '\r' | grep -viE '^(date|content-length):'; }
E2=$(account); NOBODY=$(addr)
shape "$E2" > "$WORK/a1"; shape "$NOBODY" > "$WORK/b1"; shape "$E2" > "$WORK/a2"; shape "$NOBODY" > "$WORK/b2"
check "misma respuesta (estado, cabeceras y cuerpo), exista o no" "$(cmp -s "$WORK/a1" "$WORK/b1" && echo igual)" igual
check "misma respuesta en el segundo intento antes de 60 s (GoTrue daría 429 solo si existe)" "$(cmp -s "$WORK/a2" "$WORK/b2" && cmp -s "$WORK/a1" "$WORK/a2" && echo igual)" igual
check "el límite de 60 s por usuario sigue aplicándose (un solo correo)" "$(mail_count "$E2")" 1
# Timing: the recover guard answers after a fixed delay whether or not the account exists (0.4.0 §4.2).
tex=""; tno=""
for i in 1 2 3 4 5 6; do
  e=$(account); tex="$tex $(curl -s -o /dev/null -w '%{time_total}' -m 15 -X POST "$BASE/auth/v1/recover" -H "apikey: $KEY" -H 'Content-Type: application/json' -d "{\"email\":\"$e\"}")"
  tno="$tno $(curl -s -o /dev/null -w '%{time_total}' -m 15 -X POST "$BASE/auth/v1/recover" -H "apikey: $KEY" -H 'Content-Type: application/json' -d "{\"email\":\"$(addr)\"}")"
done
med() { echo "$@" | tr ' ' '\n' | grep . | sort -n | awk '{a[NR]=$1} END {printf "%.0f", 1000 * (NR % 2 ? a[(NR+1)/2] : (a[NR/2] + a[NR/2+1]) / 2)}'; }
mex=$(med $tex); mno=$(med $tno)
check "tiempo de /recover igual exista o no la cuenta (diferencia de medianas < 25 ms)" "$(( (mex > mno ? mex - mno : mno - mex) < 25 ))" 1
check "tiempo de /recover no menor que el suelo fijo (1,5 s)" "$(( mex >= 1450 && mno >= 1450 ))" 1
note "tiempo de /recover (mediana, ms): cuenta existente $(med $tex), inexistente $(med $tno)"

# ---------- 5. /verify attempts per IP (LAST). Measured on v2.198: a fixed burst of 30 per IP, then the configured rate
# (GOTRUE_RATE_LIMIT_VERIFY=10 every 5 min). The earlier /verify calls of this run count too.
E5=$(account); codes=""
for i in $(seq 1 35); do codes="$codes$(verify recovery "$E5" 111111) "; done
check "35 intentos de /verify desde la misma IP: se cortan con 429" "$(case "$codes" in *429*) echo cortado;; *) echo "$codes";; esac)" cortado
check "  y no antes del intento 30 de la ejecución" "$(echo "$codes" | tr ' ' '\n' | grep -c '^403$' | awk '{print ($1 >= 25) ? "ok" : $1}')" ok

echo "RESULTADO: $pass superadas, $fail fallidas"
[ "$fail" -eq 0 ]
