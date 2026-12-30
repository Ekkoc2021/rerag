#!/usr/bin/env bash
# Run in the stage 40 workspace only, no credential transport back to the developer computer.
set -euo pipefail
umask 077
export RERAG_STREAM_ON_HOST=1 RERAG_STREAM_PORT=19092
suite=$1 file=$2
[[ "$file" =~ ^[a-z0-9-]+\.jsonl$ && ! -e "$file" ]]
actor='^learner$'
case "$suite" in
  burst|max|soak) script=stress-live ;;
  crossover40) script=$suite ;;
  bill40|stream-live) script=$suite; actor='^(learner|curator)$' ;;
  outage40) script=$suite; [[ "$3" == --pilot-only ]] ;;
  *) exit 2 ;;
esac
invoke_client() {
  sudo -n awk -F= -v filter="$actor" '$1 ~ filter {print $0}' /etc/rerag/demo/lab.users |
    node "rerag-admin/tests/$script.mjs" "$@"
}
set -C
if [[ "$script" == stress-live ]]; then
  invoke_client "$suite" "$file" "${3:-60}"
else
  invoke_client "${3:-}" > "$file"
fi
