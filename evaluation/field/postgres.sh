#!/usr/bin/env bash
# Disposable, unexposed PostgreSQL. No existing database is attached.
set -euo pipefail
case "${1:-}" in
  32) script=orders.py ;;
  34) script=capacity.py ;;
  *) exit 2 ;;
esac
image=docker.xuanyuan.run/pgvector/pgvector:pg16
net=school-"$1"-"$$"
db=
cleanup(){
  if [[ -n "$db" ]]; then docker stop -t 3 "$db" >/dev/null; fi
  docker network rm "$net" >/dev/null
}
mkdir -p records
docker network create --internal "$net" >/dev/null
trap cleanup EXIT
export POSTGRES_PASSWORD
POSTGRES_PASSWORD=$(openssl rand -hex 20)
db=$(docker run --pull never -d --rm --memory=300m --cpus=1 --network "$net" --network-alias school-db \
    -e POSTGRES_PASSWORD "$image")
for _ in {1..40}; do
    if docker exec "$db" pg_isready -h 127.0.0.1 -U postgres >/dev/null; then break; fi
    sleep 1
done
set -o noclobber
docker run --pull never --rm --memory=540m --cpus=1 --network "$net" -e POSTGRES_PASSWORD \
   -v "$PWD:/lab:ro" --read-only rerag-school:cpu "$script" > "records/stage$1.jsonl"
