#!/bin/bash
# Run on the mini PC via SSH. Only the initiating workstation may use these ports.
set -euo pipefail
read -r client _ host _ <<< "$SSH_CONNECTION"
[[ $host == 192.168.1.8 && $client =~ ^192\.168\.1\.[0-9]{1,3}$ && $client != "$host" ]] ||
  { echo 'Connect from the development PC on the lab LAN.' >&2; exit 1; }

name=rerag-local-lan
dir=/opt/rerag-local
file=$dir/nginx.conf
image=$(sudo -n docker inspect -f '{{.Image}}' rerag-edge-gateway-1)
sudo -n test -d "$dir"
telecom=""
if sudo -n test -s "$dir/lab.telecom.key"; then
    telecom="server { listen $host:15445; proxy_pass 127.0.0.1:15445; }"
fi
dispatch=""
if sudo -n test -s "$dir/lab.dispatch.key"; then
    dispatch="server { listen $host:15446; proxy_pass 127.0.0.1:15446; }"
fi
config=$(cat <<EOF
worker_processes 1;
pid /tmp/nginx.pid;
error_log /dev/stderr warn;
events { worker_connections 512; }
stream {
    allow $client;
    deny all;
    proxy_connect_timeout 3s;
    proxy_timeout 1h;
    server { listen $host:15441; proxy_pass 127.0.0.1:15441; }
    server { listen $host:15442; proxy_pass 127.0.0.1:15442; }
    server { listen $host:15443; proxy_pass 127.0.0.1:15443; }
    server { listen $host:15444; proxy_pass 127.0.0.1:19201; }
    $telecom
    $dispatch
}
EOF
)
options=(--network host --user 101:101 --cap-drop ALL --security-opt no-new-privileges
         --memory 32m --read-only --tmpfs /tmp:rw,noexec,nosuid,size=1m --entrypoint nginx)
# Validate first. Mount only this file, never the directory containing service credentials.
printf '%s\n' "$config" | sudo -n tee "$file.test" >/dev/null
sudo -n chmod 644 "$file.test"
sudo -n docker run --rm "${options[@]}" -v "$file.test:/etc/nginx/nginx.conf:ro" "$image" -t

if sudo -n docker inspect "$name" >/dev/null 2>&1; then
    [[ $(sudo -n docker inspect -f '{{index .Config.Labels "rerag.desktop"}}' "$name") == 1 ]] ||
      { echo 'Container name already in use.' >&2; exit 1; }
    if ! sudo -n cmp -s "$file.test" "$file"; then
        sudo -n cp "$file.test" "$file"
        # Restart to terminate any sessions previously authorized for the old address.
        sudo -n docker restart "$name"
    else
        sudo -n docker start "$name"
    fi
else
    sudo -n cp "$file.test" "$file"
    sudo -n docker run -d --name "$name" --label rerag.desktop=1 --restart unless-stopped \
        "${options[@]}" -v "$file:/etc/nginx/nginx.conf:ro" "$image" -g 'daemon off;'
fi
echo "Allowed workstation $client on $host development services"
