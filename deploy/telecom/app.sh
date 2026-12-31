#!/usr/bin/env bash
# Temporary validation server. Reuse the lab's secret mounts without copying them out.
set -euo pipefail
cd "$(dirname "$0")"
sha256sum -c app.sha256
sudo -n bash -s -- "$PWD" "${HOLDOUT51:-0}" "${HOLDOUT52:-0}" "${LINE59:-0}" <<'SH'
set -euo pipefail
jar="$1/rerag-boot-0.1.0-SNAPSHOT.jar"
cd /opt/rerag-demo
name=rerag-telecom-check
if docker inspect "$name" >/dev/null 2>&1; then
  test "$(docker inspect -f '{{index .Config.Labels "rerag.phase"}}' "$name")" = telecom
  docker stop -t 25 "$name" >/dev/null
  docker rm "$name" >/dev/null
fi
chmod 444 "$jar"
# Only the synthetic multi-topic releases. Other documents keep strict conflict detection.
manuals=$(printf 'main46-%03d@1,' {1..60})
if [[ "$2" == 1 ]]; then
  manuals+=$(printf 'hold51-%03d@1,' {1..15})
elif [[ "$2" == confirm ]]; then
  manuals+=$(printf 'hold51-%03d@1,' {1..21})
fi
if [[ "$3" == 1 ]]; then
  manuals+=$(printf 'hold52-%03d@1,' {1..12})
elif [[ "$3" == confirm ]]; then
  manuals+=$(printf 'hold52-%03d@1,' {1..18})
elif [[ "$3" == locked ]]; then
  manuals+=$(printf 'hold52-%03d@1,' {1..30})
fi
if [[ "$4" == 1 ]]; then
  manuals+=$(printf 'line59-%03d@1,' {1..3})
fi
docker compose --env-file images.env -p rerag-demo -f compose.demo.yaml run -d --no-deps --name "$name" \
  --label rerag.phase=telecom -p 127.0.0.1:18095:8080 \
  -e RERAG_MULTI_TOPIC_VERSIONS="${manuals%,}" \
  -e RERAG_LIVE_ENABLED=true -e RERAG_LIVE_NODE=telecom-validation \
  -e RERAG_TELECOM_DISPATCH=http://rerag-telecom-dispatch:8085 \
  -v /opt/rerag-local/lab.dispatch.key:/run/secrets/lab.dispatch.key:ro \
  -e RERAG_TELECOM_URL=http://rerag-telecom-encoder:8085 \
  -v /opt/rerag-local/lab.telecom.key:/run/secrets/lab.telecom.key:ro \
  -v "$jar:/srv/app.jar:ro" app java -Xmx320m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC \
  -jar /srv/app.jar --spring.config.additional-location=file:/config/
SH
for i in {1..60}; do
  if curl -fs --max-time 2 http://127.0.0.1:18095/actuator/health; then echo; exit 0; fi
  sleep 1
done
exit 1
