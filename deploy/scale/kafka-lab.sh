#!/usr/bin/env bash
# Disposable single KRaft broker for the existing isolated lab. No topics with business data.
set -euo pipefail
read -r client _ host _ <<< "$SSH_CONNECTION"
[[ $host == 192.168.1.8 && $client =~ ^192\.168\.1\.[0-9]{1,3}$ && $client != "$host" ]]
docker_lab() { sudo -n docker "$@"; }
image=docker.xuanyuan.run/apache/kafka@sha256:4ceccc577f03f51f6af8dbfda55194d0d892f4fa7913ffbded567ce3895622ed
ensure_existing() {
  docker_lab inspect "$1" >/dev/null 2>&1 || return 1
  [[ $(docker_lab inspect -f '{{index .Config.Labels "rerag.scale"}}' "$1") == "$client" ]] || exit 2
  docker_lab start "$1" >/dev/null
}
if ! ensure_existing rerag-scale-broker; then
  docker_lab run -d --name rerag-scale-broker --label "rerag.scale=$client" --memory=640m \
    -p 127.0.0.1:19092:9092 --security-opt no-new-privileges \
    -e KAFKA_HEAP_OPTS="-Xms128m -Xmx256m" -e KAFKA_NODE_ID=1 \
    -e KAFKA_PROCESS_ROLES=broker,controller \
    -e KAFKA_LISTENERS=EXTERNAL://:9092,CONTROLLER://localhost:9093,INTERNAL://localhost:9094 \
    -e KAFKA_LISTENER_SECURITY_PROTOCOL_MAP=EXTERNAL:PLAINTEXT,CONTROLLER:PLAINTEXT,INTERNAL:PLAINTEXT \
    -e KAFKA_CONTROLLER_LISTENER_NAMES=CONTROLLER -e KAFKA_INTER_BROKER_LISTENER_NAME=INTERNAL \
    -e KAFKA_ADVERTISED_LISTENERS="EXTERNAL://$host:15447,INTERNAL://localhost:9094" \
    -e KAFKA_CONTROLLER_QUORUM_VOTERS=1@localhost:9093 \
    -e KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR=1 -e KAFKA_LOG_RETENTION_HOURS=24 \
    -e KAFKA_AUTO_CREATE_TOPICS_ENABLE=false -e KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS=0 "$image"
fi
for i in $(seq 1 15); do
  if docker_lab exec rerag-scale-broker /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9094 \
    --create --if-not-exists --topic rerag.ingestion.v1 --partitions 3 --replication-factor 1; then break; fi
  sleep 2
done
docker_lab exec rerag-scale-broker /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9094 \
    --describe --topic rerag.ingestion.v1
if ! ensure_existing rerag-scale-access; then
  path=/opt/rerag-local/kafka-lab.conf
  printf '%s\n' 'worker_processes 1; pid /tmp/nginx.pid; error_log stderr; events { worker_connections 128; }' \
   "stream { server { listen $host:15447; allow $client; deny all; proxy_pass 127.0.0.1:19092; } }" \
   | sudo -n tee "$path" >/dev/null
  sudo -n chmod 644 "$path"
  docker_lab run -d --name rerag-scale-access --label "rerag.scale=$client" \
    --network host --read-only --user 101:101 --cap-drop ALL --security-opt no-new-privileges \
    --memory=32m --tmpfs /tmp:rw,noexec,nosuid,size=2m -v "$path:/etc/nginx/nginx.conf:ro" \
    --entrypoint nginx "$(docker_lab inspect -f '{{.Image}}' rerag-local-lan)" -g 'daemon off;'
fi
