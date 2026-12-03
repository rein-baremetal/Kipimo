#!/usr/bin/env bash
# End-to-end check of the real kipimod binary over TCP: auth, encrypted-blob sync, restart persistence, graceful shutdown.
# usage: tests/smoke.sh path/to/kipimod
set -euo pipefail
BIN="${1:?usage: smoke.sh path/to/kipimod}"
DATA="$(mktemp -d)"
PORT=$((20000 + RANDOM % 20000))
BASE="http://127.0.0.1:$PORT"
PID=""
cleanup() { [ -n "$PID" ] && kill "$PID" 2>/dev/null || true; rm -rf "$DATA"; }
trap cleanup EXIT
fail() { echo "SMOKE FAIL: $*" >&2; exit 1; }
json() { python3 -c "import sys,json; d=json.load(sys.stdin); print(d$1)"; }

start() {
  KIPIMO_ADMIN_TOKEN="smoke-admin-token-0123456789" "$BIN" --port "$PORT" --data "$DATA" --workers 4 2>"$DATA/log.txt" &
  PID=$!
  for _ in $(seq 1 50); do curl -fs "$BASE/healthz" >/dev/null 2>&1 && return 0; sleep 0.1; done
  cat "$DATA/log.txt" >&2; fail "server did not start"
}

start
[ "$(curl -s "$BASE/healthz")" = '{"status":"ok"}' ] || fail "healthz"

T0=$(date +%s.%N)
REG=$(curl -fs -X POST "$BASE/v1/auth/register" -H 'Content-Type: application/json' \
  -d '{"handle":"smoke@kipimo.test","password":"a long smoke password","device":"ci"}')
T1=$(date +%s.%N)
echo "register took $(python3 -c "print(round($T1-$T0,2))")s (includes 600000 PBKDF2 iterations)"
ACC=$(echo "$REG" | json "['access_token']")
REF=$(echo "$REG" | json "['refresh_token']")

# opaque ciphertext, like the app sends
BLOB=$(python3 -c "import os,base64;print(base64.urlsafe_b64encode(os.urandom(300)).decode().rstrip('='))")
P=$(curl -fs -X POST "$BASE/v1/sync/push" -H "Authorization: Bearer $ACC" -H 'Content-Type: application/json' \
  -d "{\"records\":[{\"coll\":\"readings\",\"id\":\"r1\",\"base\":0,\"data\":\"$BLOB\"}]}")
[ "$(echo "$P" | json "['results'][0]['status']")" = "ok" ] || fail "push: $P"

# hard stop (SIGKILL) then restart: data must still be there
kill -9 "$PID"; wait "$PID" 2>/dev/null || true; PID=""
start
L=$(curl -fs -X POST "$BASE/v1/auth/login" -H 'Content-Type: application/json' -d '{"handle":"SMOKE@kipimo.test","password":"a long smoke password"}')
ACC=$(echo "$L" | json "['access_token']")
G=$(curl -fs "$BASE/v1/sync/pull?since=0" -H "Authorization: Bearer $ACC")
[ "$(echo "$G" | json "['records'][0]['data']")" = "$BLOB" ] || fail "record lost after SIGKILL: $G"
# the refresh token issued before the crash still works exactly once
curl -fs -X POST "$BASE/v1/auth/refresh" -H 'Content-Type: application/json' -d "{\"refresh_token\":\"$REF\"}" >/dev/null || fail "refresh after restart"
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/v1/auth/refresh" -H 'Content-Type: application/json' -d "{\"refresh_token\":\"$REF\"}")
[ "$code" = "401" ] || fail "refresh token reused, got $code"

# wrong password
code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/v1/auth/login" -H 'Content-Type: application/json' -d '{"handle":"smoke@kipimo.test","password":"wrong wrong wrong"}')
[ "$code" = "401" ] || fail "wrong password gave $code"

# study stats
curl -fs -X POST "$BASE/v1/study/pairs" -H "Authorization: Bearer $ACC" -H 'Content-Type: application/json' \
  -d '{"pairs":[{"tool":"rr","tier":"mid","app":41,"ref":40,"q":86,"skin":3},{"tool":"rr","tier":"mid","app":39,"ref":40,"q":84,"skin":3}]}' >/dev/null
S=$(curl -fs "$BASE/v1/study/summary?tool=rr")
[ "$(echo "$S" | json "['overall']['n']")" = "2" ] || fail "study summary: $S"
code=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/v1/study/export.csv"); [ "$code" = "403" ] || fail "csv without admin token gave $code"
curl -fs "$BASE/v1/study/export.csv" -H "Authorization: Bearer smoke-admin-token-0123456789" | head -2 | grep -q "^day,tool" || fail "csv"
curl -fs "$BASE/metrics" | grep -q "kipimo_users 1" || fail "metrics"

# graceful shutdown on SIGTERM exits 0
kill -TERM "$PID"
for _ in $(seq 1 50); do kill -0 "$PID" 2>/dev/null || break; sleep 0.1; done
kill -0 "$PID" 2>/dev/null && fail "did not exit on SIGTERM"
wait "$PID"; RC=$?; PID=""
[ "$RC" = "0" ] || fail "exit code $RC"
echo "SMOKE OK"
