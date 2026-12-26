#!/usr/bin/env bash
# Smoke-checks a deployed SellerScope server: API jar loaded, env vars set, API guard on, frontend served.
# Usage: scripts/verify-deploy.sh https://<service>.up.railway.app   (or https://sellerscopeai.app after DNS)
set -u
BASE="${1:?usage: $0 <base-url>}"; BASE="${BASE%/}"
fail=0
check() { # name, expected, actual
  if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1 (expected $2, got $3)"; fail=1; fi
}
code() { curl -s -o /dev/null -w '%{http_code}' --max-time 20 "$BASE$1"; }

ping=$(curl -s --max-time 20 "$BASE/api/ping")
check "api jar loaded (/api/ping)" '"ok":true' "$(echo "$ping" | grep -o '"ok":true')"
check "required env vars set" '"configured":true' "$(echo "$ping" | grep -o '"configured":[a-z]*')"
check "API guard refuses anonymous calls" 401 "$(code /api/integrations-status)"
check "home page" 200 "$(code /)"
check "seller panel page" 200 "$(code /admin)"
check "login page" 200 "$(code /login)"
check "frontend bundle" 200 "$(code /orderpanel.js)"
check "strings (tr)" 200 "$(code /resources/strings_tr.xml)"
[ $fail -eq 0 ] && echo "All checks passed." || { echo "Some checks failed."; exit 1; }
