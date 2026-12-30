#!/usr/bin/env bash
# Run on the pilot host. Only the specific test identities go to a local unprivileged client.
# Do not send authentication material through the remote terminal or store it beside results.
set -euo pipefail
cd "$(dirname "$0")/../.."
umask 077
export RERAG_STREAM_ON_HOST=1 RERAG_STREAM_PORT=19089
suite=$1
file=$2
[[ "$file" =~ ^[a-z0-9-]+\.jsonl$ && ! -e "$file" ]] || exit 2
case "$suite" in
  stream-quota) identities='^reviewer$' ;;
  stream-live|stream-peer) identities='^(learner|curator)$' ;;
  stress-live|stream-budget|stream-abort|failover-live) identities='^learner$' ;;
  *) exit 2 ;;
esac
run_client39() {
  sudo -n awk -F= -v filter="$identities" '$1 ~ filter {print $0}' /etc/rerag/demo/lab.users |
    node "rerag-admin/tests/$suite.mjs" "$@"
}
case "$suite" in
  failover-live) [[ "$3" == "--pilot-only" ]]; run_client39 --pilot-only "$file" ;;
  stress-live) run_client39 "$3" "$file" "${4:-21}" ;;
  *) set -C; run_client39 > "$file" ;;
esac
