#!/usr/bin/env bash
# Run as administrator in /opt/rerag-demo on a bootstrapped host.
set -Eeuo pipefail
cd /opt/rerag-demo
exec 9> .release.lock
flock -n 9 || { echo "A deployment is already running"; exit 1; }
name=${1:?unique release label}
expected=${2:?jar sha256}
config=${3:?config sha256}
[[ $name =~ ^[a-z0-9-]{1,60}$ && $expected =~ ^[0-9a-f]{64}$ && $config =~ ^[0-9a-f]{64}$ ]]
dc(){ docker compose -f compose.demo.yaml "$@"; }
edge(){ docker compose -f compose.edge.yaml "$@"; }
check(){
    curl --fail --silent --max-time 10 "$1/actuator/health" | grep -q '"status":"UP"'
}
start(){
    dc up -d --no-deps --force-recreate --wait --wait-timeout 145 app
    check http://127.0.0.1:18080
    if [[ ${VERIFY_MODEL:-1} == 1 ]]; then python3 release-smoke.py 18080; fi
    edge exec -T gateway nginx -s reload
    edge up -d --no-deps --force-recreate --wait --wait-timeout 180 replica blue
    check http://127.0.0.1:18081
    check http://127.0.0.1:18082
    if [[ ${VERIFY_MODEL:-1} == 1 ]]; then python3 release-smoke.py 18082; fi
    edge exec -T gateway nginx -s reload
    sleep 2
    curl --fail --silent --cacert /etc/rerag/demo/edge.crt https://127.0.0.1:18443/actuator/health | grep -q '"status":"UP"'
}
rollback(){
    trap - ERR
    echo 'Deployment failed, restoring saved application and configuration'
    rescue="${ROLLBACK_FOLDER:-$folder}"
    (cd "$rescue" && sha256sum -c SHA256SUMS)
    cp "$rescue/app.jar" restore.jar
    cp "$rescue/application-lab.yaml" restore.yaml
    mv restore.jar app.jar
    mv restore.yaml application-lab.yaml
    VERIFY_MODEL=0 start
    exit 1
}
printf '%s  app.next\n%s  application.next\n' "$expected" "$config" | sha256sum -c -
dc config -q
edge config -q
folder="releases/before-$name"
mkdir "$folder"
cp app.jar application-lab.yaml "$folder/"
(cd "$folder" && sha256sum app.jar application-lab.yaml >SHA256SUMS)
chmod 444 app.next application.next
trap rollback ERR
mv app.next app.jar
mv application.next application-lab.yaml
start
trap - ERR
sha256sum app.jar application-lab.yaml
printf 'Release %s verified\n' "$name"
