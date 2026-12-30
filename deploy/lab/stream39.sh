#!/usr/bin/env bash
# Usage: bash stream39.sh [all|a|b|gateway|limit]. Only stage-39 containers may be replaced.
set -euo pipefail
cd "$(dirname "$0")"
sha256sum -c s39.sha256
hash=$(cut -d' ' -f1 s39.sha256)
[[ "$hash" =~ ^[a-f0-9]{64}$ ]]
jar="/opt/rerag-demo/releases/stream-$hash.jar"
sudo -n install -o root -g root -m 0444 s39.jar "$jar"
conf="/opt/rerag-demo/releases/stream-$(sha256sum stream39.conf | cut -d' ' -f1).conf"
sudo -n install -o root -g root -m 0444 stream39.conf "$conf"
sudo -n bash -s -- "$jar" "$conf" "${1:-all}" <<'RUN'
set -euo pipefail
cd /opt/rerag-demo
jar=$1
conf=$2
replace_live39() {
  local name=$1
  if docker inspect "$name" >/dev/null 2>&1; then
    [[ "$(docker inspect -f '{{index .Config.Labels "rerag.stage"}}' "$name")" == 'stream39' ]]
    docker stop --timeout 30 "$name" >/dev/null
    docker rm "$name" >/dev/null
  fi
}
ready_live39() {
  local port=$1
  for count in {1..90}; do
    if curl --max-time 3 -fs "http://127.0.0.1:$port/actuator/health" >/dev/null; then
      echo "Ready on $port"
      return
    fi
    sleep 2
  done
  return 1
}
start_live39() {
  local node=$1 port=$2 budget=$3 name="rerag39-$1"
  replace_live39 "$name"
  docker compose --env-file images.env -p rerag-demo -f compose.demo.yaml run -d --no-deps \
    -e RERAG_LIVE_ENABLED=true -e "RERAG_LIVE_NODE=$node" -e "RERAG_LIVE_PRIMARY_MS=$budget" \
    --name "$name" --label rerag.stage=stream39 -p "127.0.0.1:$port:8080" \
    -v "$jar:/srv/app.jar:ro" app java -Xmx320m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC \
    -jar /srv/app.jar --spring.config.additional-location=file:/config/
  docker update --restart unless-stopped --memory 740m --memory-swap 1100m "$name" >/dev/null
  ready_live39 "$port"
}
start_edge39() {
  local img
  img=$(docker inspect -f '{{.Image}}' rerag-edge-gateway-1)
  docker run --rm --network rerag-demo_data --entrypoint nginx -v "$conf:/etc/nginx/nginx.conf:ro" "$img" -t
  replace_live39 rerag39-gateway
  docker run --restart unless-stopped --name rerag39-gateway --label rerag.stage=stream39 \
    -d --memory 64m --network rerag-demo_data -p 127.0.0.1:18089:8080 \
    -v "$conf:/etc/nginx/nginx.conf:ro" "$img"
  ready_live39 18089
}
case "$3" in
  all) start_live39 a 18090 14000; start_live39 b 18091 14000; start_edge39 ;;
  a) start_live39 a 18090 14000 ;;
  b) start_live39 b 18091 14000 ;;
  gateway) start_edge39 ;;
  limit) start_live39 b 18091 600 ;;
  *) exit 2 ;;
esac
RUN
