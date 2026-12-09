#!/usr/bin/env bash
# Updater task: after a release is published, make the update manifest (api.yumeiro.click/v1/updates/<channel>.json)
# pick it up now (instead of at the next 10-minute cron), then check that it lists this tag for every edition the
# release has, and that every listed file URL answers. Usage: check-update-manifest.sh <stable|beta> <tag>
# Fails loudly (non-zero) when the manifest doesn't show the release within ~5 minutes. No stored secret: the job's
# short-lived Actions token (UPDATE_REFRESH_TOKEN) goes along so the Worker's GitHub call isn't blocked by the shared
# Cloudflare IP's anonymous limit; the Worker uses it once and never stores it.
set -euo pipefail
CH="$1"; TAG="$2"; BASE="${YUMEIRO_CLOUD:-https://api.yumeiro.click}"
for i in $(seq 1 30); do
  curl -s -o /dev/null -X POST ${UPDATE_REFRESH_TOKEN:+-H "X-GitHub-Token: $UPDATE_REFRESH_TOKEN"} "$BASE/v1/updates/refresh" || true
  if curl -sf "$BASE/v1/updates/$CH.json" -o /tmp/manifest.json && python3 - "$TAG" <<'PY'
import json, sys
m = json.load(open("/tmp/manifest.json")); tag = sys.argv[1]
eds = {e: v["tag"] for e, v in m["editions"].items()}
print("manifest:", eds)
sys.exit(0 if eds.get("phone") == tag and eds.get("tv", tag) == tag else 1)
PY
  then
    python3 -c 'import json;m=json.load(open("/tmp/manifest.json"));[print(a["urls"][0]) for e in m["editions"].values() for a in e["assets"]]' |
    while read -r u; do
      code=$(curl -s -o /dev/null -I -L -w '%{http_code}' "$u")
      echo "  $code $u"
      [ "$code" = 200 ] || { echo "::error::Update manifest lists a file that doesn't answer: $u ($code)"; exit 1; }
    done
    echo "Update manifest ($CH) serves $TAG."
    exit 0
  fi
  sleep 10
done
echo "::error::The $CH update manifest still doesn't show $TAG after 5 minutes. Apps keep the previous release (or ask GitHub directly). Check the Worker: $BASE/v1/updates/$CH.json"
exit 1
