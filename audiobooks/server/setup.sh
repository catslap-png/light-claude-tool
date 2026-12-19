#!/bin/bash
# Sets up the audiobook server on the droplet (Ubuntu 24.04), next to the Ask relay.
# Run with:  curl -fsSL https://raw.githubusercontent.com/catslap-png/light-claude-tool/audiobooks/audiobooks/server/setup.sh | sudo bash
#
# What it does (and doesn't):
# - installs ffmpeg (only to read audiobook lengths and chapter markers); restarts no other service
# - creates a locked-down user "audiobooks" and a library folder /home/audiobooks/library
# - runs the book server as the service "audiobooks" on 127.0.0.1:8790 (not open to the internet by itself)
# - publishes it with Tailscale Funnel on port 8443 of the SAME address as Ask
#   (Ask keeps port 443; Caddy, the firewall and the swim site are not touched)
# - prints the secret key the phone and the upload page need
# Safe to run again: it updates the server code and keeps your books and key.
set -euo pipefail

BRANCH="audiobooks"
RAW="https://raw.githubusercontent.com/catslap-png/light-claude-tool/${BRANCH}/audiobooks/server"
USER_NAME="audiobooks"
HOME_DIR="/home/${USER_NAME}"
CODE_DIR="/opt/audiobooks"
PORT=8790

if [ "$(id -u)" -ne 0 ]; then
  echo "Please run with sudo." >&2
  exit 1
fi

echo "== 1/5 Installing ffmpeg (reads lengths and chapters)"
export DEBIAN_FRONTEND=noninteractive
export NEEDRESTART_MODE=l   # list only: never restart other services (swim site, Ask)
apt-get update -qq
apt-get install -y -qq ffmpeg >/dev/null

echo "== 2/5 Creating user and library folder"
if ! id "${USER_NAME}" >/dev/null 2>&1; then
  useradd --system --create-home --home-dir "${HOME_DIR}" --shell /usr/sbin/nologin "${USER_NAME}"
fi
install -d -o "${USER_NAME}" -g "${USER_NAME}" -m 750 "${HOME_DIR}" "${HOME_DIR}/library"

echo "== 3/5 Downloading the book server"
install -d -m 755 "${CODE_DIR}"
curl -fsSL "${RAW}/book_server.py" -o "${CODE_DIR}/book_server.py.new"
python3 -m py_compile "${CODE_DIR}/book_server.py.new"
mv "${CODE_DIR}/book_server.py.new" "${CODE_DIR}/book_server.py"
chmod 644 "${CODE_DIR}/book_server.py"
rm -rf "${CODE_DIR}/__pycache__"

cat > /usr/local/bin/audiobooks-show-key <<EOF
#!/bin/bash
sudo -u ${USER_NAME} python3 ${CODE_DIR}/book_server.py --library ${HOME_DIR}/library --key-file ${HOME_DIR}/.book-key --show-key
EOF
chmod 755 /usr/local/bin/audiobooks-show-key
/usr/local/bin/audiobooks-show-key >/dev/null   # makes the key on the first run

echo "== 4/5 Starting the service"
cat > /etc/systemd/system/audiobooks.service <<EOF
[Unit]
Description=Audiobook server for the Light Phone Audiobooks tool
After=network-online.target
Wants=network-online.target

[Service]
User=${USER_NAME}
Group=${USER_NAME}
ExecStart=/usr/bin/python3 ${CODE_DIR}/book_server.py --library ${HOME_DIR}/library --key-file ${HOME_DIR}/.book-key --host 127.0.0.1 --port ${PORT}
Restart=on-failure
RestartSec=5
NoNewPrivileges=yes
ProtectSystem=strict
ReadWritePaths=${HOME_DIR}
PrivateTmp=yes
PrivateDevices=yes
ProtectKernelTunables=yes
ProtectControlGroups=yes
RestrictSUIDSGID=yes
MemoryMax=600M

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable audiobooks >/dev/null 2>&1
systemctl restart audiobooks   # restarts only the audiobook server
sleep 2
systemctl is-active --quiet audiobooks || { echo "The audiobooks service didn't start:"; journalctl -u audiobooks -n 20 --no-pager; exit 1; }

echo "== 5/5 Publishing on Tailscale Funnel port 8443"
tailscale funnel --bg --https=8443 "http://127.0.0.1:${PORT}"

DNS_NAME="$(tailscale status --json | python3 -c 'import json,sys; print(json.load(sys.stdin)["Self"]["DNSName"].rstrip("."))')"
echo
echo "================================================================"
echo " Done. Audiobook server address (for the phone and the browser):"
echo "   https://${DNS_NAME}:8443"
echo " Secret key:"
echo "   $(/usr/local/bin/audiobooks-show-key)"
echo " Keep the key private. Show it again any time with:"
echo "   sudo audiobooks-show-key"
echo "================================================================"
