#!/usr/bin/env bash
# Controlled fault injection for the isolated pair only. Keep the SSH pipe open until recovery.
set -euo pipefail
[[ "$#" -eq 1 && "$1" == "--pilot-only" ]] || exit 2
for peer in a b; do
  label=$(sudo -n docker inspect -f '{{index .Config.Labels "rerag.stage"}}' "rerag39-$peer")
  [[ "$label" == 'stream39' ]] || exit 3
done
echo READY
read -rt 90 -r action node
[[ "$action" == STOP && "$node" =~ ^[ab]$ ]] || exit 4
port=18091
[[ "$node" == b ]] && port=18090
curl -fsS --max-time 3 "http://127.0.0.1:$port/actuator/health" >/dev/null
name="rerag39-$node"
# Pin the container id, so a concurrent deployment cannot cause a replacement to be stopped.
id=$(sudo -n docker inspect -f '{{.Id}}' "$name")
[[ "$(sudo -n docker inspect -f '{{index .Config.Labels "rerag.stage"}}' "$id")" == 'stream39' ]]
restore_live39() {
  sudo -n docker start "$id" >/dev/null
}
trap restore_live39 EXIT
sudo -n docker stop --signal KILL "$id" >/dev/null
echo STOPPED
read -rt 75 -r answer || true
restore_live39
trap - EXIT
for try in {1..90}; do
  if [[ "$(sudo -n docker inspect -f '{{.State.Health.Status}}' "$id")" == healthy ]]; then
    echo RESTORED
    exit 0
  fi
  sleep 2
done
exit 5
