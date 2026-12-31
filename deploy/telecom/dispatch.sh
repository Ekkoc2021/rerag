#!/usr/bin/env bash
# Use the existing Stage 30 CPU image. Only manage telecom-labelled containers.
set -euo pipefail
cd "$(dirname "$0")"
sudo -n bash -s -- "$PWD" <<'SH'
set -euo pipefail
root="$1"
name=rerag-telecom-dispatch
test -s /opt/rerag-local/lab.dispatch.key
if docker inspect "$name" >/dev/null 2>&1; then
  test "$(docker inspect -f '{{index .Config.Labels "rerag.phase"}}' "$name")" = telecom
  docker stop "$name" >/dev/null
  docker rm "$name" >/dev/null
fi
install -d -m 700 -o 65534 -g 65534 /opt/rerag-local/dispatch-state
docker run -d --pull never --name "$name" --label rerag.phase=telecom --restart unless-stopped \
  --security-opt no-new-privileges --cap-drop ALL --read-only --cpus 0.4 --memory=96m --pids-limit 32 --user 65534:65534 \
  -v /opt/rerag-local/dispatch-state:/state -v "$root/dispatch.py:/lab/dispatch.py:ro" -v "$root/rpc.py:/lab/rpc.py:ro" \
  -v /opt/rerag-local/lab.dispatch.key:/run/secrets/lab.dispatch.key:ro \
  -p 127.0.0.1:15446:8085 rerag-school:cpu dispatch.py
docker network connect rerag-demo_data "$name"
SH
for i in {1..30}; do
  if [[ $(curl -s -o /dev/null -w '%{http_code}' --max-time 1 -X POST http://127.0.0.1:15446/v1/status || true) == 401 ]]; then
    echo 'Dispatch ready, rejects unauthenticated requests'
    exit 0
  fi
  sleep 1
done
exit 1
