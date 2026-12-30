#!/usr/bin/env bash
# Install an isolated lab application, sharing the primary pilot tenant, without replacing app.jar.
set -euo pipefail
cd "$(dirname "$0")"
sha256sum -c s38.sha256
hash=$(cut -d' ' -f1 s38.sha256)
[[ "$hash" =~ ^[a-f0-9]{64}$ ]]
jar="/opt/rerag-demo/releases/live-$hash.jar"
sudo -n install -o root -g root -m 0444 s38.jar "$jar"
sudo -n bash -s -- "$jar" <<'RUN'
set -euo pipefail
cd /opt/rerag-demo
if docker inspect rerag-s38 >/dev/null 2>&1; then
  [[ "$(docker inspect -f '{{index .Config.Labels "rerag.stage"}}' rerag-s38)" = 'live38' ]]
  docker stop --timeout 25 rerag-s38
fi
docker compose --env-file images.env -p rerag-demo -f compose.demo.yaml run --rm -d --no-deps -e RERAG_LIVE_ENABLED=true \
  --name rerag-s38 --label rerag.stage=live38 -p 127.0.0.1:18088:8080 \
  -v "$1:/srv/app.jar:ro" app
for i in {1..90}; do
  if curl -fs http://127.0.0.1:18088/actuator/health >/dev/null; then echo 'Live preview ready on 18088'; exit 0; fi
  sleep 2
done
exit 1
RUN
