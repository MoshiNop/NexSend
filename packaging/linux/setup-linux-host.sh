#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
APP_DIR="${HOME}/.local/share/applications"
ICON_THEME_DIR="${HOME}/.local/share/icons/hicolor"
NAUTILUS_SCRIPTS="${HOME}/.local/share/nautilus/scripts"

mkdir -p "${APP_DIR}" "${ICON_THEME_DIR}" "${NAUTILUS_SCRIPTS}"
cp "${SCRIPT_DIR}/app.nexsend.NexSend.desktop" "${APP_DIR}/app.nexsend.NexSend.desktop"

if [ -d "${SCRIPT_DIR}/icons/hicolor" ]; then
  for sz_dir in "${SCRIPT_DIR}"/icons/hicolor/*/apps; do
    [ -d "${sz_dir}" ] || continue
    rel_sz="$(basename "$(dirname "${sz_dir}")")"
    mkdir -p "${ICON_THEME_DIR}/${rel_sz}/apps"
    cp "${sz_dir}/app.nexsend.NexSend.png" "${ICON_THEME_DIR}/${rel_sz}/apps/app.nexsend.NexSend.png"
  done
  if command -v gtk-update-icon-cache >/dev/null 2>&1; then
    gtk-update-icon-cache -f -t "${ICON_THEME_DIR}" >/dev/null 2>&1 || true
  fi
fi

if command -v update-desktop-database >/dev/null 2>&1; then
  update-desktop-database "${APP_DIR}" >/dev/null 2>&1 || true
fi

cat > "${NAUTILUS_SCRIPTS}/Send with NexSend" << 'EOF'
#!/usr/bin/env bash
IFS=$'\n'
exec nexsend-desktop --send $NAUTILUS_SCRIPT_SELECTED_FILE_PATHS
EOF
chmod +x "${NAUTILUS_SCRIPTS}/Send with NexSend"

echo "Installed NexSend desktop launcher, hicolor application icons, and Nautilus context menu script."
