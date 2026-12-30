#!/usr/bin/env bash
# Single-host, fail-closed supervisor. No remote elections or assumptions about network partitions.
set -euo pipefail
umask 077
root=/opt/rerag40
keys=$root/keys
net=rerag40-db
label=rerag.stage=ha40
[[ $EUID == 0 ]]
install -d -m 700 "$root"
exec 9>"$root/lock"
flock -w 8 9
name() { printf 'rerag40-pg-%s' "$1"; }
sql() { docker exec "$(name "$1")" psql -XAtq -v ON_ERROR_STOP=1 -U postgres -d rerag_demo -c "$2"; }
# Pin the container id as well as the label. Never promote on a refused TCP connection.
check() {
  local id
  id=$(cat "$root/$1.id")
  [[ $(docker inspect -f '{{.Id}} {{index .Config.Labels "rerag.stage"}}' "$(name "$1")") == "$id ha40" ]]
}
running() { docker inspect -f '{{.State.Status}}' "$(name "$1")"; }
wait_role() {
  for _ in {1..75}; do
    if [[ $(sql "$1" 'select pg_is_in_recovery()' 2>/dev/null) == "$2" ]]; then return; fi
    sleep 1
  done
  return 1
}
start_pg() {
  local peer=$1 volume=$2
  docker run -d --name "$(name "$peer")" --label "$label" --network "$net" \
    --memory 260m --memory-swap 380m --restart=no \
    -v "$volume:/var/lib/postgresql/data" -v "$keys:/run/ha:ro" \
    -e POSTGRES_PASSWORD_FILE=/run/ha/admin -e POSTGRES_DB=rerag_demo \
    "$(cat "$root/pg.image")" postgres -c shared_buffers=32MB -c max_connections=72 \
    -c wal_keep_size=96MB -c synchronous_commit=on -c idle_in_transaction_session_timeout=30000 \
    > "$root/$peer.id"
}
replicated() {
  [[ $(sql "$1" "select count(*) from pg_stat_replication where application_name='ha40_$2' and state='streaming' and sync_state='sync'") == 1 ]]
}
clone() {
  local p=$1 s=$2 volume
  volume=$(docker volume create --label "$label")
  # A fresh volume per rebuild. The old WAL and data remain available for forensics.
  docker run --rm --label "$label" --network "$net" -v "$volume:/var/lib/postgresql/data" \
    -v "$keys:/run/ha:ro" "$(cat "$root/pg.image")" sh -ec '
      chown postgres:postgres "$PGDATA"; chmod 700 "$PGDATA"
      exec su-exec postgres pg_basebackup -D "$PGDATA" -X stream -R -w --checkpoint=fast -d "$1"
    ' sh "host=$(name "$p") port=5432 user=replica40 dbname=postgres passfile=/run/ha/pass application_name=ha40_$s"
  start_pg "$s" "$volume"
  wait_role "$s" t
  sql "$p" "alter system set synchronous_standby_names='ha40_$s'"
  sql "$p" "select pg_reload_conf()" >/dev/null
  for _ in {1..45}; do
    if replicated "$p" "$s"; then
      printf '%s %s\n' "$p" "$s" > "$root/state.tmp"
      mv "$root/state.tmp" "$root/state"
      echo "SYNCHRONOUS writer=$p standby=$s"
      return
    fi
    sleep 1
  done
  return 1
}
init_pair() {
  [[ ! -e "$root/state" && ! -e "$keys" ]]
  docker network create --internal --label "$label" "$net" >/dev/null
  docker inspect -f '{{.Image}}' rerag-demo-pg-demo-1 > "$root/pg.image"
  uid=$(docker run --rm "$(cat "$root/pg.image")" id -u postgres)
  install -d -m 700 -o "$uid" "$keys"
  openssl rand -hex 32 > "$keys/admin"
  openssl rand -hex 32 > "$keys/replication"
  printf '*:5432:*:replica40:%s\n' "$(cat "$keys/replication")" > "$keys/pass"
  install -m 0400 /etc/rerag/demo/lab.pg.password "$keys/app"
  chown "$uid" "$keys"/*
  start_pg a "$(docker volume create --label "$label")"
  wait_role a f
  # Wait for initdb's temporary unix-socket-only process to exit.
  until docker exec rerag40-pg-a pg_isready -h 127.0.0.1 -U postgres -q; do sleep 1; done
  sql a "do \$\$ begin
    execute format('create role replica40 replication login password %L',btrim(pg_read_file('/run/ha/replication'),E'\r\n'));
    execute format('create role rerag_demo login password %L',btrim(pg_read_file('/run/ha/app'),E'\r\n'));
  end \$\$; alter database rerag_demo owner to rerag_demo; grant create on schema public to rerag_demo;"
  docker exec rerag40-pg-a sh -c 'echo "host replication replica40 all scram-sha-256" >> "$PGDATA/pg_hba.conf"'
  sql a 'select pg_reload_conf()' >/dev/null
  docker exec rerag-demo-pg-demo-1 pg_dump -U rerag_demo -d rerag_demo -O -x --no-comments |
    docker exec -i rerag40-pg-a psql -Xq -U rerag_demo -d rerag_demo -v ON_ERROR_STOP=1 >/dev/null
  clone a b
}
if [[ "$1" == init ]]; then init_pair; exit; fi
read -r p s < "$root/state"
[[ "$p$s" == ab || "$p$s" == ba ]]
check "$p"
check "$s"
case "$1" in
  status)
    [[ $(sql "$p" 'select pg_is_in_recovery()') == f ]]
    [[ $(sql "$s" 'select pg_is_in_recovery()') == t ]]
    replicated "$p" "$s"
    sql "$p" "select application_name,state,sync_state,pg_wal_lsn_diff(pg_current_wal_flush_lsn(),replay_lsn) from pg_stat_replication"
    ;;
  drill)
    [[ ${2:-} == --pilot-only ]]
    replicated "$p" "$s"
    [[ $(sql "$s" 'select pg_is_in_recovery()') == t ]]
    docker kill --signal KILL "$(cat "$root/$p.id")" >/dev/null
    echo "KILLED $p"
    ;;
  reconcile)
    if [[ $(running "$p") == running ]]; then
      if [[ $(running "$s") == exited ]]; then docker start "$(cat "$root/$s.id")" >/dev/null; fi
      exit 0
    fi
    [[ $(running "$p") == exited && $(running "$s") == running ]]
    [[ $(sql "$s" 'select pg_is_in_recovery() and not pg_is_wal_replay_paused()') == t ]]
    [[ $(sql "$s" "select pg_last_wal_replay_lsn() >= pg_last_wal_receive_lsn()") == t ]]
    # Remove only the stopped, pinned container (not its volume). No writer can restart it.
    docker rm "$(cat "$root/$p.id")" >/dev/null
    echo "FENCED $p"
    sql "$s" 'select pg_promote(true,20)' | grep -qx t
    wait_role "$s" f
    echo "PROMOTED $s"
    clone "$s" "$p"
    ;;
  *) exit 2 ;;
esac
