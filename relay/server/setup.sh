#!/usr/bin/env bash
# Sets up the Ask relay on a fresh Ubuntu server (e.g. a DigitalOcean droplet).
# Run as root:  bash setup.sh
# Safe to run again; it skips what is already done.
#
# It does NOT handle any secrets. You do these yourself afterwards:
#   tailscale up --hostname=ask-relay      (sign in to Tailscale)
#   sudo -iu relay claude                  (sign in to Claude, then /exit)
#   ask-relay-set-key                      (paste your relay key)
#   sudo -iu relay python3 ~/light-claude-tool/relay/espn_scores.py --setup
#   tailscale funnel --bg 8787
set -euo pipefail

BRANCH="${BRANCH:-espn-fantasy-scores}"
REPO="https://github.com/catslap-png/light-claude-tool"
USER_NAME=relay
USER_HOME=/home/$USER_NAME
CODE="$USER_HOME/light-claude-tool"

if [ "$(id -u)" != 0 ]; then echo "Run this as root."; exit 1; fi
say() { echo; echo "==> $*"; }

say "Installing updates and basic tools"
export DEBIAN_FRONTEND=noninteractive
apt-get update -q
apt-get upgrade -yq
apt-get install -yq python3 git curl ufw unattended-upgrades

say "Turning on automatic security updates"
dpkg-reconfigure -f noninteractive unattended-upgrades

say "Adding 2 GB of swap (spare memory on disk)"
if ! swapon --show | grep -q /swapfile; then
  fallocate -l 2G /swapfile
  chmod 600 /swapfile
  mkswap /swapfile
  swapon /swapfile
  grep -q '^/swapfile' /etc/fstab || echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi

say "Firewall: block everything coming in except SSH (the web console uses it)"
ufw default deny incoming
ufw default allow outgoing
ufw allow OpenSSH
ufw --force enable

say "SSH: no password logins"
mkdir -p /etc/ssh/sshd_config.d
echo 'PasswordAuthentication no' > /etc/ssh/sshd_config.d/50-no-passwords.conf
systemctl reload ssh || systemctl reload sshd || true

say "Creating the '$USER_NAME' user that runs the relay"
id "$USER_NAME" >/dev/null 2>&1 || useradd --create-home --shell /bin/bash "$USER_NAME"

say "Getting the relay code (branch $BRANCH)"
if [ -d "$CODE/.git" ]; then
  sudo -u "$USER_NAME" git -C "$CODE" pull --ff-only
else
  sudo -u "$USER_NAME" git clone --depth 1 -b "$BRANCH" "$REPO" "$CODE"
fi

say "Installing Claude Code for the '$USER_NAME' user"
if [ ! -x "$USER_HOME/.local/bin/claude" ]; then
  sudo -iu "$USER_NAME" bash -c 'curl -fsSL https://claude.ai/install.sh | bash'
fi
grep -q '.local/bin' "$USER_HOME/.bashrc" || \
  echo 'export PATH="$HOME/.local/bin:$PATH"' >> "$USER_HOME/.bashrc"

say "Installing Tailscale"
command -v tailscale >/dev/null || curl -fsSL https://tailscale.com/install.sh | sh

say "Adding the ask-relay-set-key command"
cat > /usr/local/bin/ask-relay-set-key <<'KEYEOF'
#!/usr/bin/env bash
# Saves the relay's secret key without showing it on screen.
set -euo pipefail
read -rsp "Paste the secret key, then press Enter: " KEY; echo
KEY="$(printf '%s' "$KEY" | tr -d '[:space:]')"
if [ ${#KEY} -lt 20 ]; then echo "That looks too short. Nothing saved."; exit 1; fi
install -d -m 700 -o relay -g relay /home/relay/.claude-relay
printf '%s\n' "$KEY" > /home/relay/.claude-relay/key
chown relay:relay /home/relay/.claude-relay/key
chmod 600 /home/relay/.claude-relay/key
echo "Key saved. Restarting the relay..."
systemctl restart ask-relay
KEYEOF
chmod 755 /usr/local/bin/ask-relay-set-key

say "Setting the relay to start on every boot"
cat > /etc/systemd/system/ask-relay.service <<SVCEOF
[Unit]
Description=Ask relay for the Light Phone
After=network-online.target
Wants=network-online.target

[Service]
User=$USER_NAME
WorkingDirectory=$CODE/relay
Environment=PATH=$USER_HOME/.local/bin:/usr/local/bin:/usr/bin:/bin
Environment=PYTHONUNBUFFERED=1
ExecStart=/usr/bin/python3 $CODE/relay/claude_relay.py
Restart=always
RestartSec=5

[Install]
WantedBy=multi-user.target
SVCEOF
systemctl daemon-reload
systemctl enable ask-relay
systemctl restart ask-relay

echo
echo "Setup finished. Next steps are in the guide (sign in to Tailscale and Claude,"
echo "paste the key, ESPN setup, turn on Funnel)."
