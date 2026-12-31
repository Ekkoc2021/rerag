#!/usr/bin/env bash
# Use the existing Stage 30 CPU image and pinned model. Only manage telecom-labelled containers.
set -euo pipefail
cd "$(dirname "$0")"
sha256sum --check model.sha256
sudo -n bash -s -- "$PWD" <<'SH'
set -euo pipefail
root="$1"
name=rerag-telecom-encoder
test -s /opt/rerag-local/lab.telecom.key
if docker inspect "$name" >/dev/null 2>&1; then
  test "$(docker inspect -f '{{index .Config.Labels "rerag.phase"}}' "$name")" = telecom
  docker stop "$name" >/dev/null
  docker rm "$name" >/dev/null
fi
docker run -d --pull never --name "$name" --label rerag.phase=telecom --restart unless-stopped \
  --security-opt no-new-privileges --cap-drop ALL --read-only --cpus 1 --memory=640m --pids-limit 48 \
  -v "$root/model:/lab/model:ro" -v "$root/encoder.py:/lab/encoder.py:ro" -v "$root/worker.py:/lab/worker.py:ro" -v "$root/rpc.py:/lab/rpc.py:ro" \
  -v /opt/rerag-local/lab.telecom.key:/run/secrets/lab.telecom.key:ro \
  -p 127.0.0.1:15445:8085 rerag-school:cpu worker.py
docker network connect rerag-demo_data "$name"
SH
for i in {1..30}; do
  if [[ $(curl -s -o /dev/null -w '%{http_code}' --max-time 1 -X POST http://127.0.0.1:15445/v1/encode || true) == 401 ]]; then
    echo 'Encoder ready, rejects unauthenticated requests'
    exit 0
  fi
  sleep 1
done
exit 1
