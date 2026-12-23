#!/usr/bin/env bash
# Installs (or updates) the Switchboard server on Ubuntu, e.g. an Oracle Cloud "Always Free" VM.
#   Install:  curl -fsSL https://github.com/rickbesada-netizen/Switchboard/releases/latest/download/install-server.sh | sudo bash
#   Sign in again:  sudo switchboard-signin
#   Logs:     journalctl -u switchboard -f
set -euo pipefail

# Everything runs inside main(), so bash has read the whole script before it starts:
# the updater replaces this file while it runs.
main() {
REPO=rickbesada-netizen/Switchboard
MODE=${1:-install}
[ "$(id -u)" = 0 ] || { echo "Please run this with sudo."; exit 1; }
case "$(uname -m)" in aarch64|arm64) ARCH=arm64 ;; x86_64|amd64) ARCH=amd64 ;; *) echo "Unsupported processor: $(uname -m)"; exit 1 ;; esac
command -v apt-get >/dev/null || { echo "This needs Ubuntu (choose the Canonical Ubuntu image when creating the server)."; exit 1; }

# Checks for a new version every minute, and starts Switchboard again if it's ever stopped.
# The lock keeps both from running while an update is still being installed.
write_cron() {
  cat > /etc/cron.d/switchboard-update.new <<'CRON'
* * * * * root flock -n /run/lock/switchboard-update.lock /usr/local/bin/switchboard-install update >> /var/log/switchboard-update.log 2>&1
* * * * * root sleep 30; flock -n /run/lock/switchboard-update.lock sh -c 'systemctl is-active --quiet switchboard || systemctl start switchboard'
CRON
  if cmp -s /etc/cron.d/switchboard-update.new /etc/cron.d/switchboard-update; then rm -f /etc/cron.d/switchboard-update.new
  else mv /etc/cron.d/switchboard-update.new /etc/cron.d/switchboard-update; fi
}

# The download page's redirect says which version is newest. (GitHub's API allows only 60 questions an hour.)
latest=$(curl -fsS -m 30 -o /dev/null -w '%{redirect_url}' https://github.com/$REPO/releases/latest | sed -n 's#.*/tag/v\{0,1\}\([0-9][0-9.]*\)$#\1#p') || true
if [ -z "$latest" ]; then [ "$MODE" = update ] && exit 0; echo "Could not reach GitHub. Please try again."; exit 1; fi
current=$(node -p "require('/opt/switchboard/package.json').version" 2>/dev/null || echo none)
if [ "$MODE" = update ] && [ "$latest" = "$current" ]; then write_cron; exit 0; fi
echo "== Switchboard server $latest ($ARCH)"

# small servers (e.g. Oracle's free 1 GB AMD VM) get a swap file so the engines and the browser fit
if [ "$(awk '/MemTotal/{print $2}' /proc/meminfo)" -lt 3000000 ] && ! swapon --show | grep -q /swapfile; then
  echo "== Adding a 2 GB swap file (small server)"
  fallocate -l 2G /swapfile && chmod 600 /swapfile && mkswap /swapfile >/dev/null && swapon /swapfile
  grep -q /swapfile /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi

if ! command -v node >/dev/null || [ "$(node -p 'process.versions.node.split(".")[0]')" -lt 22 ]; then
  echo "== Installing Node.js"
  apt-get update -qq
  apt-get install -y -qq ca-certificates curl gnupg >/dev/null
  curl -fsSL https://deb.nodesource.com/setup_22.x | bash - >/dev/null
  apt-get install -y -qq nodejs >/dev/null
fi
id switchboard >/dev/null 2>&1 || useradd --system --create-home --home-dir /var/lib/switchboard --shell /usr/sbin/nologin switchboard

echo "== Downloading Switchboard"
tmp=$(mktemp -d)
curl -fsSL -o "$tmp/sb.tgz" "https://github.com/$REPO/releases/latest/download/switchboard-server-linux-$ARCH.tar.gz"
mkdir -p "$tmp/x" && tar -xzf "$tmp/sb.tgz" -C "$tmp/x" --strip-components=1
systemctl stop switchboard 2>/dev/null || true
trap 'systemctl start switchboard 2>/dev/null || true' EXIT
rm -rf /opt/switchboard && mv "$tmp/x" /opt/switchboard && rm -rf "$tmp"
chmod +x /opt/switchboard/engine/bin/engine

echo "== Installing the browser used for posting (takes a minute)"
mkdir -p /opt/switchboard-browsers
PLAYWRIGHT_BROWSERS_PATH=/opt/switchboard-browsers node /opt/switchboard/node_modules/playwright-core/cli.js install --with-deps chromium >/dev/null 2>&1 \
  || echo "   (browser install failed; messaging still works, posting won't until this is fixed)"
chmod -R a+rX /opt/switchboard-browsers

cat > /etc/systemd/system/switchboard.service <<UNIT
[Unit]
Description=Switchboard server
After=network-online.target
Wants=network-online.target
# never give up restarting
StartLimitIntervalSec=0

[Service]
User=switchboard
Environment=SB_HOME=/var/lib/switchboard
Environment=PLAYWRIGHT_BROWSERS_PATH=/opt/switchboard-browsers
ExecStart=/usr/bin/node /opt/switchboard/server/index.js
Restart=always
RestartSec=1
KillSignal=SIGTERM
TimeoutStopSec=20

[Install]
WantedBy=multi-user.target
UNIT

cat > /usr/local/bin/switchboard-signin <<'SIGN'
#!/usr/bin/env bash
[ "$(id -u)" = 0 ] || { echo "Please run: sudo switchboard-signin"; exit 1; }
systemctl stop switchboard 2>/dev/null || true
sudo -u switchboard env SB_HOME=/var/lib/switchboard node /opt/switchboard/server/index.js signin < /dev/tty
systemctl start switchboard
SIGN
chmod +x /usr/local/bin/switchboard-signin

# swapped in as a new file, so the copy that is running now stays intact
cp /opt/switchboard/server/install.sh /usr/local/bin/switchboard-install.new && chmod +x /usr/local/bin/switchboard-install.new
mv -f /usr/local/bin/switchboard-install.new /usr/local/bin/switchboard-install
write_cron

systemctl daemon-reload
systemctl enable switchboard >/dev/null 2>&1
if [ ! -f /var/lib/switchboard/data/cloud-session.bin ] && [ "$MODE" != update ]; then
  echo
  echo "== Sign in with your Switchboard account"
  sudo -u switchboard env SB_HOME=/var/lib/switchboard node /opt/switchboard/server/index.js signin < /dev/tty || true
fi
rm -f /var/lib/switchboard/data/link-code.txt
systemctl restart switchboard
if [ ! -f /var/lib/switchboard/data/cloud-session.bin ] && [ "$MODE" != update ]; then
  for _ in $(seq 1 30); do [ -f /var/lib/switchboard/data/link-code.txt ] && break; sleep 1; done
  if [ -f /var/lib/switchboard/data/link-code.txt ]; then
    echo
    echo "== To sign in from your phone: Switchboard app -> Connect my server, and enter this code"
    cat /var/lib/switchboard/data/link-code.txt
  fi
fi
echo
echo "Done. Switchboard is running and starts by itself whenever the server restarts."
echo "Logs: journalctl -u switchboard -f"
}
main "$@"; exit $?
