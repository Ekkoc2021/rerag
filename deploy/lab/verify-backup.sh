#!/usr/bin/env bash
# Run on the host from the private rerag-demo directory. Never target the IT volume.
set -euo pipefail
umask 077
compose="$PWD/compose.demo.yaml"
dc() { docker compose -f "$compose" "$@"; }
pg() { dc exec -T pg-demo "$@"; }
es() {
  printf 'header = "Authorization: ApiKey %s"\n' "$(cat /etc/rerag/demo/lab.es.key)" |
    curl -fsS --config - "$@"
}
stamp="$(date -u +%Y%m%d%H%M%S)_$(openssl rand -hex 3)"
scratch="restore_$stamp"
folder="/var/backups/rerag/$stamp"
install -d -m 700 "$folder"
pg pg_dump -Fc --no-owner -U rerag_demo rerag_demo > "$folder/pg.dump"
pg createdb -U rerag_demo "$scratch"
trap 'pg dropdb -U rerag_demo "$scratch"' EXIT
pg pg_restore -U rerag_demo --exit-on-error -d "$scratch" < "$folder/pg.dump"
query='select document_id,version,chunk_count from document_catalog order by 1,2'
pg psql -U rerag_demo -Atc "$query" > "$folder/catalog"
pg psql -U rerag_demo -d "$scratch" -Atc "$query" | cmp - "$folder/catalog"
pg psql -U rerag_demo -d "$scratch" -Atc 'select count(*),sum(chunk_count) from document_catalog'
idx="http://127.0.0.1:19201/rerag-demo-evidence-v1"
es "$idx/_search" -H "Content-Type: application/json" -d '{"size":5000,"track_total_hits":true,"query":{"match_all":{}}}' |
 python3 -c 'import json,sys
r=json.load(sys.stdin)["hits"]
assert 0 < len(r["hits"])==r["total"]["value"],"Use a paged backup for larger corpora"
for x in r["hits"]:
 print(json.dumps({"create":{"_id":x["_id"]}}))
 print(json.dumps(x["_source"]))' | gzip > "$folder/chunks.ndjson.gz"
es "$idx/_mapping" > "$folder/mapping.json"
test "$(wc -l < "$folder/catalog")" -gt 0
cd "$folder"
sha256sum pg.dump chunks.ndjson.gz mapping.json catalog > manifest
sha256sum -c manifest
target="http://127.0.0.1:19201/rerag-demo-evidence-restore-$stamp"
python3 -c 'import json
m=json.load(open("mapping.json"))["rerag-demo-evidence-v1"]
print(json.dumps({"settings":{"number_of_replicas":0},"mappings":m["mappings"]}))' |
  curl -fsS -X PUT -H "Content-Type: application/json" -H @<(printf 'Authorization: ApiKey %s\n' "$(cat /etc/rerag/demo/lab.es.key)") --data-binary @- "$target" >/dev/null
trap 'pg dropdb -U rerag_demo "$scratch"; es -X DELETE "$target" >/dev/null' EXIT
gzip -dc chunks.ndjson.gz | curl -fsS -H "Content-Type: application/x-ndjson" \
  -H @<(printf 'Authorization: ApiKey %s\n' "$(cat /etc/rerag/demo/lab.es.key)") --data-binary @- "$target/_bulk?refresh=true" |
  python3 -c 'import sys,json;d=json.load(sys.stdin);assert not d["errors"];print("ES restored",len(d["items"]))'
es "$target/_count?q=_exists_:vector"
echo
echo "$folder"
