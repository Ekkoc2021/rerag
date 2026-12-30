#!/usr/bin/env bash
# Read-only samples during the soak. Run locally on the pilot host. Never print env or logs.
set -euo pipefail
minutes=$1
[[ "$minutes" =~ ^[0-9]+$ ]] && (( minutes>=1 && minutes<=120 )) || exit 2
end=$((SECONDS+minutes*60))
echo 'epoch,node,cpuPercent,containerMiB,pids,restarts,health,availableMiB,swapFreeMiB'
while true; do
  t=$(date +%s)
  mem=$(awk '/MemAvailable:/ {print int($2/1024)}' /proc/meminfo)
  swap=$(awk '/SwapFree:/ {print int($2/1024)}' /proc/meminfo)
  for node in a b; do
    name="rerag39-$node"
    status=$(sudo -n docker inspect --format '{{.RestartCount}},{{.State.Health.Status}}' "$name")
    sudo -n docker stats --no-stream --format '{{.CPUPerc}} {{.MemUsage}} {{.PIDs}}' "$name" |
      awk -v t="$t" -v node="$node" -v state="$status" -v free="$mem" -v swap="$swap" \
      '{gsub(/%/,"",$1);m=$2+0;if($2~/GiB/)m=m*1024;printf "%s,%s,%s,%.1f,%d,%s,%s,%s\n",t,node,$1,m,$NF,state,free,swap}'
  done
  (( SECONDS>=end )) && break
  sleep 25
done
