#!/usr/bin/env bash
# Read two freshly generated passwords on stdin inside the SSH session.
set -euo pipefail
read -r client _ host _ <<< "$SSH_CONNECTION"
[[ $host == 192.168.1.8 && $client =~ ^192\.168\.1\.[0-9]{1,3}$ && $client != "$host" ]]
lab() { sudo -n docker "$@"; }
tag="rerag-contract-$1"
[[ "$tag" =~ ^rerag-contract-[a-f0-9]{12}$ ]]
if [[ "$2" == stop ]]; then
  for suffix in access pg es; do
    name="$tag-$suffix"
    if [[ "$(lab inspect -f '{{index .Config.Labels "rerag.contract"}}' "$name" 2>/dev/null || true)" == "$tag" ]]; then
      lab rm -fv "$name" >/dev/null
    fi
  done
  exit
fi
[[ "$2" == start && "$pg" =~ ^[a-f0-9]{48}$ && "$es" =~ ^[a-f0-9]{48}$ ]]
pgimage=$(lab inspect -f '{{.Image}}' rerag-it-pg-it-1)
esimage=$(lab inspect -f '{{.Image}}' rerag-it-es-it-1)
edge=$(lab inspect -f '{{.Image}}' rerag-local-lan)
lab run -d --name "$tag-pg" --label "rerag.contract=$tag" --memory=256m \
  -p 127.0.0.1:19451:5432 -e POSTGRES_USER=rerag_it -e POSTGRES_DB=rerag_it \
  -e POSTGRES_PASSWORD="$pg" "$pgimage" >/dev/null
lab run -d --name "$tag-es" --label "rerag.contract=$tag" --memory=1260m \
  -p 127.0.0.1:19452:9200 -e discovery.type=single-node -e cluster.name=rerag-it \
  -e xpack.security.enabled=true -e xpack.security.autoconfiguration.enabled=false \
  -e xpack.security.http.ssl.enabled=false -e xpack.security.transport.ssl.enabled=false \
  -e node.store.allow_mmap=false -e 'ES_JAVA_OPTS=-Xms512m -Xmx512m' -e ELASTIC_PASSWORD="$es" "$esimage" >/dev/null
lab run -d --name "$tag-access" --label "rerag.contract=$tag" \
  --network host --read-only --user 101:101 --cap-drop ALL --security-opt no-new-privileges \
  --memory=32m --tmpfs /tmp:rw,noexec,nosuid,size=2m --entrypoint sh "$edge" \
  -c 'printf "%s\n" "$1" >/tmp/test.conf && exec nginx -c /tmp/test.conf -g "daemon off;"' sh \
  "worker_processes 1; pid /tmp/nginx.pid; error_log stderr; events { worker_connections 128; }
   stream { allow $client; deny all;
     server { listen $host:15451; proxy_pass 127.0.0.1:19451; }
     server { listen $host:15452; proxy_pass 127.0.0.1:19452; }
   }" >/dev/null
for i in {1..90}; do
  if lab exec "$tag-pg" pg_isready -U rerag_it >/dev/null && \
     [[ $(lab exec "$tag-es" curl -s -o /dev/null -w '%{http_code}' http://localhost:9200/ || true) == 401 ]]; then
    echo "Isolated PostgreSQL and Elasticsearch ready"
    exit 0
  fi
  sleep 1
done
exit 1
