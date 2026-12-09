#!/usr/bin/env bash
# Runs the Android app's real HTTP client (app/src/test/.../data/remote/BackendIntegrationTest.kt) on the JVM against a
# VALIDATION stack (tests/compose.validation.yaml, Mailpit as SMTP, migrations applied). 0.4.0 phase 3.
# Creates three synthetic accounts with scripts/create-account.sh and gives each a password through the real code flow
# (/recover -> code from Mailpit -> /verify -> PUT /user), exactly as the app does. Account C is deleted by the test.
#   usage: TURNO_TEST_BASE=http://127.0.0.1:18080 TURNO_TEST_ANON_KEY=... TURNO_TEST_MAILPIT=http://127.0.0.1:18025 \
#          TURNO_PROJECT=... TURNO_CONTAINER_PREFIX=... TURNO_ENV_FILE=... tests/app-client-it.sh
set -euo pipefail
PY=python3; "$PY" -c "" 2>/dev/null || PY=python
HERE=$(cd "$(dirname "$0")/.." && pwd)
REPO=$(cd "$HERE/../../.." && pwd)
BASE=${TURNO_TEST_BASE:?}; KEY=${TURNO_TEST_ANON_KEY:?}; MP=${TURNO_TEST_MAILPIT:?}
case "$BASE$MP" in http://127.0.0.1:*http://127.0.0.1:*) ;; *) echo "solo contra loopback" >&2; exit 2;; esac
case "${TURNO_PROJECT:-}" in *validation*) ;; *) echo "TURNO_PROJECT solo puede ser de validación" >&2; exit 2;; esac

newest_code() { # 6-digit code of the newest message to $1, waiting up to 15 s
  local i id
  for i in $(seq 1 30); do
    id=$(curl -s -m 10 "$MP/api/v1/messages?limit=200" | "$PY" -c 'import json,sys
want=sys.argv[1].lower()
for m in json.load(sys.stdin).get("messages", []):
    if any((t.get("Address") or "").lower() == want for t in (m.get("To") or [])): print(m["ID"]); break' "$1")
    if [ -n "$id" ]; then
      curl -s -m 10 "$MP/api/v1/message/$id" | "$PY" -c 'import json,re,sys
d=json.load(sys.stdin); c=re.findall(r"(?<!\d)\d{6}(?!\d)", d.get("Text") or ""); print(c[0] if c else "")'
      return
    fi
    sleep 0.5
  done
}
field() { "$PY" -c 'import json,sys; print(json.load(sys.stdin)[sys.argv[1]])' "$1"; }

account() { # $1 letter -> exports E_<letter>, P_<letter>
  local email password code token
  email="turno-it-$1-$(openssl rand -hex 4)@example.invalid"; password="It-$(openssl rand -hex 12)"
  "$HERE/scripts/create-account.sh" "$email" >/dev/null
  curl -s -o /dev/null -m 15 -X POST "$BASE/auth/v1/recover" -H "apikey: $KEY" -H 'Content-Type: application/json' -d "{\"email\":\"$email\"}"
  code=$(newest_code "$email"); [ -n "$code" ] || { echo "no llegó el código a $email" >&2; exit 1; }
  token=$(curl -s -m 15 -X POST "$BASE/auth/v1/verify" -H 'Content-Type: application/json' \
    -d "{\"type\":\"recovery\",\"email\":\"$email\",\"token\":\"$code\"}" | field access_token)
  curl -sf -o /dev/null -m 15 -X PUT "$BASE/auth/v1/user" -H "apikey: $KEY" -H "Authorization: Bearer $token" \
    -H 'Content-Type: application/json' -d "{\"password\":\"$password\"}"
  printf -v "E_$1" '%s' "$email"; printf -v "P_$1" '%s' "$password"
}
account a; account b; account c
echo "cuentas sintéticas listas (a, b, c)"

cd "$REPO"
./gradlew testDebugUnitTest --console=plain -q --tests 'com.turnocontrol.data.remote.BackendIntegrationTest' \
  -Pturnocontrol.it.base="$BASE" -Pturnocontrol.it.anonKey="$KEY" \
  -Pturnocontrol.it.aEmail="$E_a" -Pturnocontrol.it.aPassword="$P_a" \
  -Pturnocontrol.it.bEmail="$E_b" -Pturnocontrol.it.bPassword="$P_b" \
  -Pturnocontrol.it.cEmail="$E_c" -Pturnocontrol.it.cPassword="$P_c"
"$PY" - "$REPO/app/build/test-results/testDebugUnitTest/TEST-com.turnocontrol.data.remote.BackendIntegrationTest.xml" <<'PY'
import sys, xml.etree.ElementTree as E
r = E.parse(sys.argv[1]).getroot()
bad = int(r.get("failures")) + int(r.get("errors"))
print(f"RESULTADO CLIENTE: {int(r.get('tests')) - bad - int(r.get('skipped'))} superadas, {bad} fallidas, {r.get('skipped')} omitidas")
sys.exit(1 if bad or int(r.get("skipped")) else 0)
PY
