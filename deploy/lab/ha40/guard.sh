#!/usr/bin/env bash
# Install only after checking the pair. The system service never executes code in a user-writable directory.
set -euo pipefail
cd "$(dirname "$0")"
sudo -n bash db.sh status
sudo -n install -m 0500 -o root -g root db.sh /opt/rerag40/db.sh
sudo -n install -m 0644 -o root -g root rerag40-db.timer rerag40-db.service /etc/systemd/system/
sudo -n systemctl daemon-reload
sudo -n systemctl enable --now rerag40-db.timer
systemctl is-active rerag40-db.timer
