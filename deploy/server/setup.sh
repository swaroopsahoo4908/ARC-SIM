#!/usr/bin/env bash
# Arc-Sim server setup for a fresh Ubuntu 22.04/24.04 machine (Oracle Cloud Always Free Ampere A1, or any VPS).
# Runs the full web app as a service with no window, behind your existing Cloudflare tunnel, so the site stays up
# with your Mac off.
#
# Run from a copy of the Arc-Sim folder on the server (git clone, or copied over with scp):
#   sudo ./deploy/server/setup.sh --hostname arcsim.dpdns.org --credentials ~/fe6e6ac5-....json
#
#   --hostname     the public address the tunnel serves (default arcsim.dpdns.org)
#   --credentials  the tunnel's credentials file from your Mac (~/.cloudflared/<tunnel id>.json); leave it out to
#                  set the tunnel up later (or use --token)
#   --token        instead of --credentials: a tunnel token from the Cloudflare dashboard (Zero Trust > Networks >
#                  Tunnels > your tunnel > Install connector)
#   --port         port Arc-Sim listens on, on 127.0.0.1 only (default 8765)
#
# What it does: installs Java 21 (headless), fonts and cloudflared; makes an "arcsim" user; puts the program in
# /opt/arc-sim and the data (rockets, users' folders, settings, passwords) in /srv/arcsim; asks for the site
# password, the admin password and the WeatherAPI key; installs and starts two services, arcsim and cloudflared.
# Nothing listens on the internet: cloudflared connects out to Cloudflare. Safe to run again (it keeps the data).
set -euo pipefail

HOSTNAME_="arcsim.dpdns.org"; CREDS=""; TOKEN=""; PORT=8765
while [ $# -gt 0 ]; do
  case "$1" in
    --hostname) HOSTNAME_="$2"; shift 2 ;;
    --credentials) CREDS="$2"; shift 2 ;;
    --token) TOKEN="$2"; shift 2 ;;
    --port) PORT="$2"; shift 2 ;;
    -h|--help) sed -n '2,24p' "$0"; exit 0 ;;
    *) echo "Unknown option $1"; exit 1 ;;
  esac
done
[ "$(id -u)" -eq 0 ] || { echo "Run with sudo."; exit 1; }
SRC="$(cd "$(dirname "$0")/../.." && pwd)"
[ -f "$SRC/ArcSim.jar" ] || { echo "ArcSim.jar not found in $SRC. Run this from the Arc-Sim folder."; exit 1; }

echo "== Packages"
apt-get update -qq
DEBIAN_FRONTEND=noninteractive apt-get install -y -qq openjdk-21-jre-headless fontconfig fonts-dejavu-core curl ca-certificates rsync >/dev/null
if ! command -v cloudflared >/dev/null; then
  mkdir -p --mode=0755 /usr/share/keyrings
  curl -fsSL https://pkg.cloudflare.com/cloudflare-main.gpg -o /usr/share/keyrings/cloudflare-main.gpg
  echo "deb [signed-by=/usr/share/keyrings/cloudflare-main.gpg] https://pkg.cloudflare.com/cloudflared any main" > /etc/apt/sources.list.d/cloudflared.list
  apt-get update -qq && apt-get install -y -qq cloudflared >/dev/null
fi

echo "== Program in /opt/arc-sim, data in /srv/arcsim"
id arcsim >/dev/null 2>&1 || useradd --system --home /srv/arcsim --shell /usr/sbin/nologin arcsim
mkdir -p /opt/arc-sim /srv/arcsim
rsync -a --delete --exclude '.git' --exclude 'OpenRocket' --exclude 'target' --exclude '.arc-sim-access.properties' \
  --exclude '.arc-sim-config.properties' "$SRC/" /opt/arc-sim/
# Designs, CAD files and motor files: copied into the data folder; a newer copy in the repo replaces the server's,
# anything made on the server stays. Engine 3 and CFD results are skipped (big, and the server makes its own).
mkdir -p /srv/arcsim/OpenRocket /srv/arcsim/motors
rsync -a --update --exclude 'Web Users' --exclude 'Engine 3' --exclude 'CFD' "$SRC/OpenRocket/" /srv/arcsim/OpenRocket/
rsync -a --update "$SRC/motors/" /srv/arcsim/motors/
[ -f /srv/arcsim/sweep_grid.properties ] || cp "$SRC/sweep_grid.properties" /srv/arcsim/ 2>/dev/null || true
[ -f /srv/arcsim/.arc-sim-config.properties ] || printf 'firstRunComplete=true\n' > /srv/arcsim/.arc-sim-config.properties
chown -R arcsim:arcsim /srv/arcsim

# Memory: Java gets 70% of RAM. 25% is claimed up front so Oracle's idle check (CPU, network and memory all under
# 20% for a week) never sees an unused machine.
RAM_MB=$(awk '/MemTotal/ {print int($2/1024)}' /proc/meminfo)
XMX=$(( RAM_MB * 70 / 100 )); XMS=$(( RAM_MB * 25 / 100 ))
JAVA="java -Xms${XMS}m -Xmx${XMX}m -XX:+AlwaysPreTouch -XX:+UseG1GC -Djava.awt.headless=true"
run_as() { sudo -u arcsim env ARCSIM_HOME=/srv/arcsim "$@"; }

echo "== Passwords (input hidden)"
if ! grep -q '^web.passwordHash=' /srv/arcsim/.arc-sim-access.properties 2>/dev/null; then
  echo "Site password: what visitors type on the sign-in page (8+ characters)."
  run_as $JAVA -jar /opt/arc-sim/ArcSim.jar password </dev/tty
fi
if ! grep -q '^web.adminPasswordHash=' /srv/arcsim/.arc-sim-access.properties 2>/dev/null; then
  echo "Admin password: yours only, for https://$HOSTNAME_/admin (10+ characters)."
  run_as $JAVA -jar /opt/arc-sim/ArcSim.jar admin-password </dev/tty
fi
if ! grep -q '^weatherApiKey=.\+' /srv/arcsim/.arc-sim-config.properties; then
  read -r -p "WeatherAPI.com key for live weather (Enter to skip): " WKEY </dev/tty || true
  if [ -n "${WKEY:-}" ]; then echo "weatherApiKey=$WKEY" >> /srv/arcsim/.arc-sim-config.properties; chown arcsim:arcsim /srv/arcsim/.arc-sim-config.properties; fi
fi

echo "== Service: arcsim"
cat > /etc/systemd/system/arcsim.service <<UNIT
[Unit]
Description=Arc-Sim web app (server mode)
After=network-online.target
Wants=network-online.target

[Service]
User=arcsim
Environment=ARCSIM_HOME=/srv/arcsim
WorkingDirectory=/srv/arcsim
ExecStart=/usr/bin/$JAVA -jar /opt/arc-sim/ArcSim.jar server $PORT --address https://$HOSTNAME_
Restart=always
RestartSec=5
NoNewPrivileges=true
ProtectSystem=full
ReadWritePaths=/srv/arcsim

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable --now arcsim
systemctl restart arcsim

echo "== Tunnel: cloudflared"
if [ -n "$TOKEN" ]; then
  cloudflared service uninstall >/dev/null 2>&1 || true
  cloudflared service install "$TOKEN"
  echo "In the Cloudflare dashboard, give the tunnel a public hostname $HOSTNAME_ -> http://127.0.0.1:$PORT"
elif [ -n "$CREDS" ]; then
  TID=$(basename "$CREDS" .json)
  mkdir -p /etc/cloudflared
  install -m 600 "$CREDS" "/etc/cloudflared/$TID.json"
  cat > /etc/cloudflared/config.yml <<CFG
tunnel: $TID
credentials-file: /etc/cloudflared/$TID.json
ingress:
  - hostname: $HOSTNAME_
    service: http://127.0.0.1:$PORT
  - service: http_status:404
CFG
  cloudflared service install >/dev/null 2>&1 || true
  systemctl enable --now cloudflared
  systemctl restart cloudflared
else
  echo "No --credentials or --token given: Arc-Sim runs, but nothing points the public address at it yet."
fi

sleep 4
systemctl --no-pager --lines=0 status arcsim | head -3 || true
echo
echo "Done. Visitors: https://$HOSTNAME_/   You: https://$HOSTNAME_/admin"
echo "Turn off hosting through Cloudflare on the Mac, or both machines will answer the same address."
echo "Logs: journalctl -u arcsim -f    Update later: sudo /opt/arc-sim/deploy/server/update.sh /path/to/new/Arc-Sim"
