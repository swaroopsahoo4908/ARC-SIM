#!/usr/bin/env bash
# Puts a newer Arc-Sim on the server and restarts it. Visitors are signed out by the restart; their files stay.
#   sudo ./deploy/server/update.sh [path to the new Arc-Sim folder, default: the folder this script is in]
set -euo pipefail
[ "$(id -u)" -eq 0 ] || { echo "Run with sudo."; exit 1; }
SRC="${1:-$(cd "$(dirname "$0")/../.." && pwd)}"
[ -f "$SRC/ArcSim.jar" ] || { echo "No ArcSim.jar in $SRC"; exit 1; }
if [ -d "$SRC/.git" ] && [ "$SRC" != /opt/arc-sim ]; then (cd "$SRC" && sudo -u "$(stat -c %U "$SRC")" git pull --ff-only) || true; fi
rsync -a --delete --exclude '.git' --exclude 'OpenRocket' --exclude 'target' --exclude '.arc-sim-access.properties' \
  --exclude '.arc-sim-config.properties' "$SRC/" /opt/arc-sim/
rsync -a --update --exclude 'Web Users' --exclude 'Engine 3' --exclude 'CFD' "$SRC/OpenRocket/" /srv/arcsim/OpenRocket/
rsync -a --update "$SRC/motors/" /srv/arcsim/motors/
chown -R arcsim:arcsim /srv/arcsim
systemctl restart arcsim
sleep 3
systemctl --no-pager --lines=5 status arcsim | head -8
