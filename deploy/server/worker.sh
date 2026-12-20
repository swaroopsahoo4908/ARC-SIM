#!/usr/bin/env bash
# Makes this Linux machine a helper ("worker") for an Arc-Sim server: it connects out to the server, takes jobs when
# the server's queue backs up, and sends the results back. Nothing listens on the network. For an extra machine
# that your own start/stop commands bring up and shut down (burst.startCommand / burst.stopCommand on the server).
#
# Run from a copy of the Arc-Sim folder on this machine:
#   sudo ./deploy/server/worker.sh --server https://arcsim.dpdns.org [--slots 2]
#
#   --server   the Arc-Sim server's public address
#   --slots    jobs at once (default: 1 per 4 cores, at least 1); each gets cores / slots threads
#   --heavy    take only Engine 2/3 and CFD finite volume (default: --burst, anything)
#
# It asks for the worker token (from the server: Hosting tab > New Worker Token, or java -jar ArcSim.jar worker-token
# there), keeps it in /etc/arcsim-worker.token (readable by the service only), and installs the arcsim-worker
# service, which starts with the machine. Safe to run again.
set -euo pipefail

SERVER=""; SLOTS=""; MODE="--burst"
while [ $# -gt 0 ]; do
  case "$1" in
    --server) SERVER="$2"; shift 2 ;;
    --slots) SLOTS="$2"; shift 2 ;;
    --heavy) MODE="--takes heavy"; shift ;;
    -h|--help) sed -n '2,16p' "$0"; exit 0 ;;
    *) echo "Unknown option $1"; exit 1 ;;
  esac
done
[ "$(id -u)" -eq 0 ] || { echo "Run with sudo."; exit 1; }
[ -n "$SERVER" ] || { echo "Give the server's address: --server https://..."; exit 1; }
SRC="$(cd "$(dirname "$0")/../.." && pwd)"
[ -f "$SRC/ArcSim.jar" ] || { echo "ArcSim.jar not found in $SRC. Run this from the Arc-Sim folder."; exit 1; }
CORES=$(nproc)
[ -n "$SLOTS" ] || SLOTS=$(( CORES / 4 > 0 ? CORES / 4 : 1 ))

echo "== Packages"
apt-get update -qq
DEBIAN_FRONTEND=noninteractive apt-get install -y -qq openjdk-21-jre-headless fontconfig fonts-dejavu-core ca-certificates rsync >/dev/null

echo "== Program in /opt/arc-sim, motors and designs in /srv/arcsim"
id arcsim >/dev/null 2>&1 || useradd --system --home /srv/arcsim --shell /usr/sbin/nologin arcsim
mkdir -p /opt/arc-sim /srv/arcsim/OpenRocket /srv/arcsim/motors
rsync -a --delete --exclude '.git' --exclude 'OpenRocket' --exclude 'target' --exclude '.arc-sim-access.properties' \
  --exclude '.arc-sim-config.properties' "$SRC/" /opt/arc-sim/
# The worker loads rockets with the same motor library and CAD parts as the server.
rsync -a --update --exclude 'Web Users' --exclude 'Engine 3' --exclude 'CFD' "$SRC/OpenRocket/" /srv/arcsim/OpenRocket/
rsync -a --update "$SRC/motors/" /srv/arcsim/motors/
[ -f /srv/arcsim/.arc-sim-config.properties ] || printf 'firstRunComplete=true\n' > /srv/arcsim/.arc-sim-config.properties
chown -R arcsim:arcsim /srv/arcsim

if [ ! -s /etc/arcsim-worker.token ]; then
  read -r -s -p "Worker token (input hidden): " TOK </dev/tty; echo
  [ -n "$TOK" ] || { echo "No token given."; exit 1; }
  umask 077; printf '%s\n' "$TOK" > /etc/arcsim-worker.token
fi
chown arcsim:arcsim /etc/arcsim-worker.token; chmod 600 /etc/arcsim-worker.token

RAM_MB=$(awk '/MemTotal/ {print int($2/1024)}' /proc/meminfo)
XMX=$(( RAM_MB * 75 / 100 ))
cat > /etc/systemd/system/arcsim-worker.service <<UNIT
[Unit]
Description=Arc-Sim worker (helps $SERVER)
After=network-online.target
Wants=network-online.target

[Service]
User=arcsim
Environment=ARCSIM_HOME=/srv/arcsim
WorkingDirectory=/srv/arcsim
ExecStart=/usr/bin/java -Xmx${XMX}m -XX:+UseG1GC -Djava.awt.headless=true -jar /opt/arc-sim/ArcSim.jar worker --server $SERVER --token-file /etc/arcsim-worker.token --name $(hostname -s) --slots $SLOTS $MODE
Restart=always
RestartSec=10
NoNewPrivileges=true
ProtectSystem=full
ReadWritePaths=/srv/arcsim /tmp

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable --now arcsim-worker
systemctl restart arcsim-worker
sleep 4
journalctl -u arcsim-worker --no-pager -n 5 || true
echo
echo "Done. This machine ($CORES cores, $SLOTS at once) helps $SERVER whenever it is running."
echo "Logs: journalctl -u arcsim-worker -f"
