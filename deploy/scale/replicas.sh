#!/usr/bin/env bash
# Test only throwaway objects on a private, unpublished network. No connections to lab databases.
set -euo pipefail
required=3100
if [[ ${1:-} == pg-only ]]; then required=1150; fi
if (( $(awk '/^MemAvailable:/ {print int($2/1024)}' /proc/meminfo) < required )); then
  echo "Insufficient memory headroom for isolated replicas" >&2
  exit 2
fi
lab() { sudo -n docker "$@"; }
run="rerag-replica-$$"
es=$(lab inspect -f '{{.Image}}' rerag-it-es-it-1)
pg=$(lab inspect -f '{{.Image}}' rerag-it-pg-it-1)
owned=()
cleanup() {
  if [[ $? != 0 ]]; then
    for name in primary replica; do
      lab logs --tail 18 "$run-$name" 2>&1 | grep -E 'FATAL|ERROR|error:|Permission denied|ready to accept connections' | cut -c 1-200 || true
    done
  fi
  for id in "${owned[@]}"; do
    lab rm -fv "$id" >/dev/null
  done
  lab network rm "$run" >/dev/null
}
launch() {
  local name=$1
  shift
  owned+=("$(lab run -d --name "$run-$name" --network "$run" --network-alias "$name" \
             --label "rerag.drill=$run" --security-opt no-new-privileges "$@")")
}
lab network create --internal "$run" >/dev/null
trap cleanup EXIT

# This single-use cluster has no host ports and accepts only synthetic evidence.
if [[ ${1:-} != pg-only ]]; then
for n in 1 2 3; do
  launch "es$n" --memory=744m --memory-swap=744m --cpus=0.65 --ulimit nofile=65535:65535 \
    -e cluster.name="$run" -e node.name="es$n" -e discovery.seed_hosts=es1,es2,es3 \
    -e cluster.initial_master_nodes=es1,es2,es3 -e node.store.allow_mmap=false \
    -e xpack.security.enabled=false -e xpack.ml.enabled=false -e ingest.geoip.downloader.enabled=false \
    -e 'ES_JAVA_OPTS=-Xms256m -Xmx256m -XX:ActiveProcessorCount=1' "$es"
done
query() { lab exec "$run-es3" curl -fsS --max-time 16 "http://localhost:9200/$1" "${@:2}"; }
for i in {1..90}; do
  if query _cluster/health 2>/dev/null | grep -q '"number_of_nodes":3'; then break; fi
  sleep 2
done
query _cluster/health | grep -q '"number_of_nodes":3'
query evidence -XPUT -H 'Content-Type: application/json' \
  -d '{"settings":{"number_of_shards":1,"number_of_replicas":2}}' >/dev/null
query '_cluster/health/evidence?wait_for_status=green&timeout=10s' | grep -q '"status":"green"'
query 'evidence/_doc/R126?refresh=true&wait_for_active_shards=all' -XPUT -H 'Content-Type: application/json' \
  -d '{"scene":"installation","evidence":"power-led"}' >/dev/null
query 'evidence/_search?q=_id:R126' | grep -q 'power-led'
echo 'ES before: 3 nodes, 1 primary shard + 2 replicas, green, R126 present'
lab stop -t 10 "$run-es1" >/dev/null
for i in {1..20}; do
  if query _cluster/health 2>/dev/null | grep -q '"number_of_nodes":2'; then break; fi
  sleep 1
done
query _cluster/health | grep -q '"number_of_nodes":2'
query 'evidence/_search?q=_id:R126&allow_partial_search_results=false' | grep -q 'power-led'
echo 'ES after: 2 nodes, R126 present with partial results disabled'
lab stop -t 12 "$run-es2" "$run-es3" >/dev/null
fi

# Physical streaming replication. Fence the only writer before promotion.
password=$(openssl rand -hex 24)
launch primary --memory=256m -e POSTGRES_PASSWORD="$password" "$pg" -c wal_level=replica
sql() { lab exec -u postgres "$run-$1" psql -v ON_ERROR_STOP=1 -Atqc "$2"; }
for i in {1..40}; do
  if lab exec "$run-primary" pg_isready -h 127.0.0.1 -U postgres >/dev/null; then break; fi
  sleep 1
done
lab exec -u postgres "$run-primary" sh -ec 'echo "host replication postgres samenet scram-sha-256" >> "$PGDATA/pg_hba.conf"'
sql primary 'select pg_reload_conf()' >/dev/null
launch replica --memory=256m --user postgres -e PGPASSWORD="$password" --entrypoint sh "$pg" -ec \
  'export PGDATA=/tmp/standby; mkdir -m 700 "$PGDATA"; pg_basebackup -h primary -U postgres -D "$PGDATA" -R -X stream; exec postgres -D "$PGDATA"'
for i in {1..40}; do
  if [[ $(sql primary "select count(*) from pg_stat_replication where state='streaming'") == 1 ]]; then break; fi
  sleep 1
done
sql primary "create table drill(id text primary key); insert into drill values('R201')"
for i in {1..30}; do
  if [[ $(sql replica 'select id from drill' 2>/dev/null) == R201 ]]; then break; fi
  sleep 1
done
[[ $(sql replica 'select pg_is_in_recovery()') == t && $(sql replica 'select id from drill') == R201 ]]
echo 'PG before: standby in recovery, R201 replicated'
lab stop -t 8 "$run-primary" >/dev/null
[[ $(lab inspect -f '{{.State.Running}}' "$run-primary") == false ]]
[[ $(sql replica 'select pg_promote(true,15)') == t ]]
sql replica "insert into drill values('R038')"
[[ $(sql replica 'select count(*) from drill') == 2 ]]
echo 'PG after: old writer stopped, standby promoted, old R201 and new R038 both present'
