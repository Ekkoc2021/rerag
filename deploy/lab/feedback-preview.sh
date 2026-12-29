#!/usr/bin/env bash
# Install an isolated lab application, sharing the primary pilot tenant, without replacing app.jar.
set -euo pipefail
cd "$(dirname "$0")"
sha256sum -c s37.sha256
hash=$(cut -d' ' -f1 s37.sha256)
[[ "$hash" =~ ^[a-f0-9]{64}$ ]]
jar="/opt/rerag-demo/releases/feedback-$hash.jar"
sudo -n install -o root -g root -m 0444 s37.jar "$jar"
sudo -n bash -s -- "$jar" <<'RUN'
set -euo pipefail
cd /opt/rerag-demo
if docker inspect rerag-s37 >/dev/null 2>&1; then
  [[ "$(docker inspect -f '{{index .Config.Labels "rerag.stage"}}' rerag-s37)" = 'feedback37' ]]
  docker stop --timeout 25 rerag-s37
fi
docker compose --env-file images.env -p rerag-demo -f compose.demo.yaml run --rm -d --no-deps \
  --name rerag-s37 --label rerag.stage=feedback37 -p 127.0.0.1:18087:8080 \
  -v "$1:/srv/app.jar:ro" app
for i in {1..90}; do
  if curl -fs http://127.0.0.1:18087/actuator/health >/dev/null; then echo 'Feedback preview ready on 18087'; exit 0; fi
  sleep 2
done
exit 1
RUN
