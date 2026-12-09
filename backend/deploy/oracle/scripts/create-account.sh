#!/usr/bin/env bash
# Creates ONE account for the closed sign-up of 0.4.0 (docs/ARQUITECTURA_0.4.0.md §4.2, decision D4-6). Run it ON THE
# SERVER. The account is created confirmed and with a random password that is generated, sent and discarded: nobody
# knows it. The user then sets their own with "¿Primera vez o has olvidado la contraseña?" in the app (code by e-mail).
#
# How (SECURITY.md §5): a service_role JWT valid for 5 minutes is minted inside python3 from TURNO_JWT_SECRET and handed
# to curl through stdin (never on a command line, so never in /proc/<pid>/cmdline); the call goes to GoTrue's /admin/users from
# inside the internal network (the gateway container), never through the gateway, which blocks /admin.
# Prints only the new account id.
#   usage: scripts/create-account.sh <correo>
set -euo pipefail
. "$(dirname "$0")/lib.sh"
require_cmd docker python3
email=${1:?uso: create-account.sh <correo>}
[[ "$email" =~ ^[^[:space:]@]+@[^[:space:]@]+\.[^[:space:]@]+$ ]] || die "correo no válido"
load_env_file "$TURNO_ENV_FILE"; require_vars TURNO_JWT_SECRET

gateway=$TURNO_CONTAINER_PREFIX-gateway
project=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project"}}' "$gateway" 2>/dev/null) || die "no existe el contenedor $gateway"
[ "$project" = "$TURNO_PROJECT" ] || die "$gateway no pertenece al proyecto $TURNO_PROJECT"

response=$(TURNO_NEW_EMAIL=$email python3 - <<'PY' | docker exec -i "$gateway" curl -s -m 15 -K - -w '\n%{http_code}'
import base64, hashlib, hmac, json, os, secrets, time

def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()

now = int(time.time())
header = b64url(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
payload = b64url(json.dumps({"role": "service_role", "iss": "turnocontrol-operator", "iat": now, "exp": now + 300},
                            separators=(",", ":")).encode())
secret = os.environ["TURNO_JWT_SECRET"].encode()
token = f"{header}.{payload}.{b64url(hmac.new(secret, f'{header}.{payload}'.encode(), hashlib.sha256).digest())}"
body = json.dumps({"email": os.environ["TURNO_NEW_EMAIL"], "email_confirm": True, "password": secrets.token_hex(32)})

def quoted(value: str) -> str:
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'

print("url = " + quoted("http://turnocontrol-auth:9999/admin/users"))
print("request = " + quoted("POST"))
print("header = " + quoted("Authorization: Bearer " + token))
print("header = " + quoted("Content-Type: application/json"))
print("data = " + quoted(body))
PY
) || die "no se pudo contactar con GoTrue desde $gateway"
status=${response##*$'\n'}; body=${response%$'\n'*}
case "$status" in
  200|201) ;;
  422) die "GoTrue rechazó el alta (¿la cuenta ya existe?)";;
  *) die "GoTrue respondió $status";;
esac
printf '%s' "$body" | python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])'
