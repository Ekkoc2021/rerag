#!/usr/bin/env bash
# On the isolated host: run from ~/rerag40. Start as the operator, not as root.
set -euo pipefail
umask 077
set -C
prefix=$1
[[ "$prefix" =~ ^[a-z0-9-]+$ && ! -e "$prefix.jsonl" && ! -e "$prefix.csv" ]]
names=(rerag40-app-{a,b} rerag40-pg-{a,b} rerag40-edge-{a,b})
verify() {
  sudo -n bash db.sh status
  for node in a b; do
    digest=$(sudo -n docker exec "rerag40-app-$node" sha256sum /srv/app.jar | cut -d' ' -f1)
    [[ "$digest" == "$(cut -d' ' -f1 s40.sha256)" ]]
    echo "$node $digest"
  done
}
sample() {
  local epoch free swap replica status metrics
  epoch=$(date +%s)
  free=$(awk '/MemAvailable:/ {print int($2/1024)}' /proc/meminfo)
  swap=$(awk '/SwapFree:/ {print int($2/1024)}' /proc/meminfo)
  replica=$(sudo -n bash db.sh status | tr '|' ':') || replica=unconfirmed
  status=$(sudo -n docker inspect --format '{{.Name}} {{.RestartCount}} {{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "${names[@]}")
  metrics=$(sudo -n docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}} {{.PIDs}}' "${names[@]}")
  awk -v t="$epoch" -v free="$free" -v swap="$swap" -v replica="$replica" '
    NR==FNR {sub(/^\//,"",$1); state[$1]=$2","$3;next}
    {gsub(/%/,"",$2);m=$3+0;if($3~/GiB/)m=m*1024; if($3~/KiB/)m=m/1024;
     printf "%s,%s,%s,%.2f,%d,%s,%s,%s,%s\n",t,$1,$2,m,$NF,state[$1],free,swap,replica}
  ' <(echo "$status") <(echo "$metrics") >> "$prefix.csv"
}
verify
echo 'epoch,node,cpuPercent,containerMiB,pids,restarts,health,availableMiB,swapFreeMiB,replication' > "$prefix.csv"
sample
bash deploy/lab/ha40/run.sh soak "$prefix.jsonl" 60 &
client=$!
while kill -0 "$client" 2>/dev/null; do
  sleep 26
  sample
done
wait "$client"
sample
verify
echo "SOAK_OK $prefix"
