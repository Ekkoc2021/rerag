#!/usr/bin/env bash
# Dedicated, disposable storage for the operator exercise. Run on the lab host only.
set -euo pipefail
candidate=
if [[ "${1:-}" == start && -n "${2:-}" ]]; then
    candidate=$(realpath -e "$2")
    [[ "$candidate" == *.jar && -f "$candidate" && "${3:-}" =~ ^[0-9a-f]{64}$ ]]
    [[ "$(sha256sum "$candidate" | cut -d' ' -f1)" == "$3" ]]
fi
cd /opt/rerag-demo
state=/run/rerag-telecom27
project=rerag-telecom27
label=rerag.telecom27.session
cache=rerag-telecom27-cache
pg=rerag-telecom27-pg
es=rerag-telecom27-es
app=rerag-telecom27-app
port=18089
export COMPOSE_PROJECT_NAME=rerag-demo

stop_lab() {
    local name id
    [[ -f "$state/session" ]] || return 0
    for name in "$app" "$es" "$pg" "$cache"; do
        id=$(docker inspect -f '{{.Id}}' "$name" 2>/dev/null) || continue
        [[ "$(docker inspect -f '{{index .Config.Labels "rerag.telecom27.session"}}' "$id")" == "$(cat "$state/session")" ]] || return 1
        docker stop -t 20 "$id"
    done
    for file in redis redis.conf pg es es-app application-lab.yaml override.json session; do
        if [[ -f "$state/$file" ]]; then unlink "$state/$file"; fi
    done
    rmdir "$state"
}

case "${1:-}" in
    stop) stop_lab; exit ;;
    start) ;;
    *) echo 'Usage: bash lab27.sh start [candidate.jar sha256] | stop'; exit 2 ;;
esac

# All run-specific files are in a private tmpfs directory. Refuse to reuse a namespace.
test "$(awk '/^MemAvailable/ {print $2}' /proc/meminfo)" -gt 2100000
mkdir -m 700 "$state"
umask 077
openssl rand -hex 12 > "$state/session"
trap stop_lab ERR
session=$(cat "$state/session")
openssl rand -hex 24 > "$state/pg"
openssl rand -hex 24 > "$state/es"
cp "$state/es" "$state/es-app"
chown 1000:0 "$state/es"
chmod 400 "$state/es"
openssl rand -hex 24 > "$state/redis"
printf 'requirepass %s\nappendonly no\nsave ""\n' "$(cat "$state/redis")" > "$state/redis.conf"
chmod 444 "$state/es-app" "$state/pg" "$state/redis" "$state/redis.conf"

# Same deployed JAR and model profile. No writes to the demo database, index or shared cache.
python3 - "$state" "$candidate" <<'PY'
from pathlib import Path
import json,sys
state = Path(sys.argv[1])
config = Path("application-lab.yaml").read_text()
for old,new in [
    ("jdbc:postgresql://pg-demo:5432/rerag_demo","jdbc:postgresql://rerag-telecom27-pg:5432/rerag_demo"),
    ("api-key: ${lab.es.key}","username: elastic\n    password: ${lab.es.key}"),
    ("index: rerag-demo-evidence-v1","index: telecom27-evidence-v1"),
    ("host: cache","host: rerag-telecom27-cache"),
    ("  milvus-url: http://vector:19530",""),
]:
    if config.count(old)!=1:
        raise RuntimeError("Unexpected lab profile, check template")
    config=config.replace(old,new)
p=state/"application-lab.yaml"
p.write_text(config)
p.chmod(0o444)
overlay = {
    "services":{"app":{"volumes":[str(p)+":/config/application-lab.yaml:ro"],
        "environment":{"RERAG_DEMO_ES_URL":"http://rerag-telecom27-es:9200","RERAG_QUALITY_WORKERS":"false"}}},
    "secrets":{"lab.redis.password":{"file":str(state/"redis")},"lab.pg.password":{"file":str(state/"pg")},"lab.es.key":{"file":str(state/"es-app")}},
}
if sys.argv[2]:
    overlay["services"]["app"]["volumes"].append(sys.argv[2]+":/srv/app.jar:ro")
(state/"override.json").write_text(json.dumps(overlay))
PY

flags=(--rm -d --network rerag-demo_data --label "$label=$session")
docker run "${flags[@]}" --name "$cache" --memory 96m --cpus 0.5 \
    -v "$state/redis.conf:/tmp/redis.conf:ro" "$(docker inspect -f '{{.Image}}' rerag-demo-cache-1)" redis-server /tmp/redis.conf
docker run "${flags[@]}" --name "$pg" --memory 288m --cpus 1 \
    -e POSTGRES_PASSWORD_FILE=/run/secrets/pg -e POSTGRES_USER=rerag_demo -e POSTGRES_DB=rerag_demo \
    -v "$state/pg:/run/secrets/pg:ro" "$(docker inspect -f '{{.Image}}' rerag-demo-pg-demo-1)"
docker run "${flags[@]}" --name "$es" --memory 1050m --cpus 2 \
    -e discovery.type=single-node -e cluster.name="$project" -e node.store.allow_mmap=false \
    -e xpack.security.enabled=true -e xpack.security.autoconfiguration.enabled=false \
    -e xpack.security.http.ssl.enabled=false -e xpack.security.transport.ssl.enabled=false \
    -e 'ES_JAVA_OPTS=-Xms320m -Xmx320m' -e ELASTIC_PASSWORD_FILE=/run/secrets/es \
    -v "$state/es:/run/secrets/es:ro" "$(docker inspect -f '{{.Image}}' rerag-demo-es-demo-1)"
for i in {1..60}; do
    if docker exec "$es" curl -s -o /dev/null -w '%{http_code}' http://localhost:9200/ | grep -q 401; then break; fi
    sleep 2
done
docker exec "$es" curl -s -o /dev/null -w '%{http_code}' http://localhost:9200/ | grep -q 401
docker exec "$pg" pg_isready -U rerag_demo -d rerag_demo
docker compose -f compose.demo.yaml -f "$state/override.json" run --rm -d --no-deps \
    --name "$app" --label "$label=$session" -p "127.0.0.1:$port:8080" app
for i in {1..75}; do
    if curl --max-time 3 -sf "http://127.0.0.1:$port/actuator/health" | grep -q '"status":"UP"'; then
        sha256sum "${candidate:-app.jar}"
        exit
    fi
    test "$(docker inspect -f '{{.State.Running}}' "$app")" = true
    sleep 2
done
echo 'Health timeout'
false
