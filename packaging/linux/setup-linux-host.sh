#!/usr/bin/env bash
set -euo pipefail

APP_DIR="${HOME}/.local/share/applications"
NAUTILUS_SCRIPTS="${HOME}/.local/share/nautilus/scripts"

mkdir -p "${APP_DIR}" "${NAUTILUS_SCRIPTS}"
cp "$(dirname "$0")/app.nexsend.NexSend.desktop" "${APP_DIR}/app.nexsend.NexSend.desktop"

cat > "${NAUTILUS_SCRIPTS}/Send with NexSend" << 'EOF'
#!/usr/bin/env bash
IFS=$'\n'
exec nexsend-desktop --send $NAUTILUS_SCRIPT_SELECTED_FILE_PATHS
EOF
chmod +x "${NAUTILUS_SCRIPTS}/Send with NexSend"

echo "Installed NexSend desktop launcher and Nautilus context menu script."

