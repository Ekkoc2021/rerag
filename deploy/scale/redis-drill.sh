#!/usr/bin/env bash
# One throwaway internal network. No published ports or existing data volumes.
set -euo pipefail
lab() { sudo -n docker "$@"; }
run="rerag-redis-drill-$$"
image=$(lab inspect --format '{{.Image}}' rerag-local-cache)
nodes=()
addresses=()
cleanup() {
  for id in "${nodes[@]}"; do
    lab unpause "$id" >/dev/null 2>&1 || true
    lab rm -fv "$id" >/dev/null
  done
  lab network rm "$run" >/dev/null
}
lab network create --internal "$run" >/dev/null
trap cleanup EXIT
for n in {1..6}; do
  id=$(lab run -d --network "$run" --name "$run-$n" --memory=64m --label "rerag.drill=$run" \
    "$image" redis-server --cluster-enabled yes --cluster-node-timeout 2000 --save "" --appendonly no)
  nodes+=("$id")
  addresses+=("$(lab inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$id"):6379")
done
cli() { lab exec "${nodes[3]}" redis-cli "$@"; }
cli --cluster create "${addresses[@]}" --cluster-replicas 1 --cluster-yes | tail -1
for i in {1..20}; do
  if cli cluster info | grep -q 'cluster_state:ok'; then break; fi
  sleep 1
done
# Select a key owned by the first master. Write there and wait for replication before pause.
for i in {1..256}; do
  key="rerag:{trial-$i}:version"
  slot=$(cli cluster keyslot "$key")
  if ((slot < 5461)); then break; fi
done
redis() { lab exec "${nodes[0]}" redis-cli "$@"; }
for i in {1..30}; do
  if redis info replication | grep -q 'state=online'; then break; fi
  sleep 1
done
old=$(redis cluster myid)
ack=$(printf 'SET %s 66\nWAIT 1 5000\n' "$key" | lab exec -i "${nodes[0]}" redis-cli --raw)
[[ "$ack" == $'OK\n1' ]]
echo "before: masters=3 replicas=3 replicated=1 slot=$slot value=$(cli -c get "$key")"
lab pause "${nodes[0]}" >/dev/null
for i in {1..30}; do
  promoted=$(cli cluster nodes | awk -v old="$old" '$1!=old && $3 ~ /master/ && $3 !~ /fail/ && $9=="0-5460" {print $1}')
  if [[ -n "$promoted" ]]; then break; fi
  sleep 1
done
[[ -n "$promoted" ]]
value=$(timeout -k 2 6 sudo -n docker exec "${nodes[3]}" redis-cli -c get "$key")
[[ "$value" == 66 ]]
echo "after: original primary paused, promoted replica returned value=$value"
cli cluster info | grep -E '^cluster_(state|slots_ok|slots_fail):'
