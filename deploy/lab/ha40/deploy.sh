#!/usr/bin/env bash
# Run inside the private pilot directory. Only labelled application and edge containers are replaced.
set -euo pipefail
cd "$(dirname "$0")"
sha256sum -c s40.sha256
hash=$(cut -d' ' -f1 s40.sha256)
[[ "$hash" =~ ^[0-9a-f]{64}$ && "$hash" == "$(sha256sum s40.jar | cut -d' ' -f1)" ]]
sudo -n bash db.sh status
sudo -n install -m 444 s40.jar "/opt/rerag40/$hash.jar"
sudo -n install -m 444 compose.yaml /opt/rerag40/compose.yaml
sudo -n install -m 444 edge.conf /opt/rerag40/edge.conf
sudo -n bash -s -- "$hash" "${1:-all}" "${2:-1408}" "${3:-8000}" <<'DEPLOY'
set -euo pipefail
cd /opt/rerag-demo
jar=/opt/rerag40/$1.jar
budget=$3
delay=$4
[[ "$budget" =~ ^[0-9]{3,4}$ && "$delay" =~ ^[0-9]{3,5}$ ]]
replace_peer() {
  local id
  if id=$(docker inspect -f '{{.Id}}' "$1" 2>/dev/null); then
    [[ $(docker inspect -f '{{index .Config.Labels "rerag.stage"}}' "$id") == ha40 ]]
    docker stop --timeout 30 "$id" >/dev/null
    docker rm "$id" >/dev/null
  fi
}
ready() {
  for _ in {1..85}; do
    if curl -sf --max-time 3 "http://127.0.0.1:$1/actuator/health" >/dev/null; then
      echo "Ready on $1"
      return
    fi
    sleep 2
  done
  return 1
}
app() {
  local node=$1 port=$2 name="rerag40-app-$1"
  replace_peer "$name"
  docker compose --env-file images.env -p rerag-demo -f compose.demo.yaml -f /opt/rerag40/compose.yaml \
    run -d --no-deps --name "$name" --label rerag.stage=ha40 -p "127.0.0.1:$port:8080" \
    -e "RERAG_LIVE_NODE=$node" -e "RERAG_LIVE_MAX_OUTPUT=$budget" -e "RERAG_LIVE_MAX_MS=$delay" \
    -v "$jar:/srv/app.jar:ro" app java -Xmx230m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC \
    -Dnetworkaddress.cache.negative.ttl=1 -jar /srv/app.jar --spring.config.additional-location=file:/config/
  docker update --restart unless-stopped --memory 560m --memory-swap 820m "$name" >/dev/null
  ready "$port"
}
edge() {
  local name="rerag40-edge-$1" conf img
  img=$(docker inspect -f '{{.Image}}' rerag-edge-gateway-1)
  conf=$(mktemp /opt/rerag40/edge-XXXXXXXX)
  sed "s/__NODE__/$1/g" /opt/rerag40/edge.conf > "$conf"
  chmod 444 "$conf"
  local flags=(--user 101:101 --network host --read-only --tmpfs /tmp:rw,nosuid,nodev,noexec,size=16m
    --cap-drop ALL --security-opt no-new-privileges --entrypoint nginx -v "$conf:/etc/nginx/nginx.conf:ro")
  docker run --rm "${flags[@]}" "$img" -t
  replace_peer "$name"
  docker run -d --name "$name" --label rerag.stage=ha40 --restart unless-stopped --memory 48m \
    "${flags[@]}" "$img" -g 'daemon off;'
  ready 18092
}
case "$2" in
 a) app a 18093 ;;
 b) app b 18094 ;;
 edge) edge a; edge b ;;
 all) app a 18093; app b 18094; edge a; edge b ;;
 *) exit 2 ;;
esac
DEPLOY
