#!/usr/bin/env bash
# On the isolated test host only. Shell variables and credentials stay on this host.
set -euo pipefail
umask 077
cd "$(dirname "$0")"
export RERAG_PG_URL=jdbc:postgresql://127.0.0.1:15432/rerag_it RERAG_PG_USER=rerag_it
export RERAG_ES_URL=http://127.0.0.1:19200 RERAG_ES_USERNAME=elastic
unset RERAG_ES_API_KEY
RERAG_PG_PASSWORD=$(sudo -n cat /etc/rerag/it/pg_it_password)
RERAG_ES_PASSWORD=$(sudo -n cat /etc/rerag/it/es_it_password)
export RERAG_PG_PASSWORD RERAG_ES_PASSWORD
test -n "$RERAG_PG_PASSWORD" && test -n "$RERAG_ES_PASSWORD" || exit 2
java -Xmx320m -XX:ActiveProcessorCount=2 -cp 'classes:lib/*' Integration39 > junit-private.log 2>&1 || {
  grep '^IT39 ' junit-private.log
  exit 1
}
grep '^IT39 ' junit-private.log
