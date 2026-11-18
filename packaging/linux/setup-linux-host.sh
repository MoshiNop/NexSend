#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
APP_DIR="${XDG_DATA_HOME:-${HOME}/.local/share}/applications"
ICON_THEME_DIR="${XDG_DATA_HOME:-${HOME}/.local/share}/icons/hicolor"
NAUTILUS_SCRIPTS="${XDG_DATA_HOME:-${HOME}/.local/share}/nautilus/scripts"
KDE_SERVICEMENUS_KIO="${XDG_DATA_HOME:-${HOME}/.local/share}/kio/servicemenus"
KDE_SERVICEMENUS_LEGACY="${XDG_DATA_HOME:-${HOME}/.local/share}/kservices5/ServiceMenus"
AUTOSTART_FILE="${XDG_CONFIG_HOME:-${HOME}/.config}/autostart/app.nexsend.desktop"

if [ "${1:-}" = "--uninstall" ] || [ "${1:-}" = "-u" ]; then
  rm -f "${APP_DIR}/app.nexsend.desktop.desktop" "${APP_DIR}/app.nexsend.NexSend.desktop"
  rm -f "${NAUTILUS_SCRIPTS}/Send with NexSend"
  rm -f "${KDE_SERVICEMENUS_KIO}/nexsend-send.desktop" "${KDE_SERVICEMENUS_LEGACY}/nexsend-send.desktop"
  rm -f "${AUTOSTART_FILE}"

  if [ -d "${ICON_THEME_DIR}" ]; then
    find "${ICON_THEME_DIR}" -type f \( -name "app.nexsend.desktop.png" -o -name "app.nexsend.NexSend.png" \) -delete 2>/dev/null || true
    if command -v gtk-update-icon-cache >/dev/null 2>&1; then
      gtk-update-icon-cache -f -t "${ICON_THEME_DIR}" >/dev/null 2>&1 || true
    fi
  fi

  if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database "${APP_DIR}" >/dev/null 2>&1 || true
  fi

  echo "Uninstalled NexSend desktop launcher, icons, and GNOME Nautilus / KDE Dolphin integrations."
  exit 0
fi

mkdir -p "${APP_DIR}" "${ICON_THEME_DIR}" "${NAUTILUS_SCRIPTS}" "${KDE_SERVICEMENUS_KIO}" "${KDE_SERVICEMENUS_LEGACY}"

# Align installed desktop ID (`app.nexsend.desktop`) with `tauri.conf.json` identifier and remove legacy duplicate
rm -f "${APP_DIR}/app.nexsend.NexSend.desktop"
cp "${SCRIPT_DIR}/app.nexsend.NexSend.desktop" "${APP_DIR}/app.nexsend.desktop.desktop"

if [ -d "${SCRIPT_DIR}/icons/hicolor" ]; then
  for sz_dir in "${SCRIPT_DIR}"/icons/hicolor/*/apps; do
    [ -d "${sz_dir}" ] || continue
    rel_sz="$(basename "$(dirname "${sz_dir}")")"
    mkdir -p "${ICON_THEME_DIR}/${rel_sz}/apps"
    if [ -f "${sz_dir}/app.nexsend.desktop.png" ]; then
      cp "${sz_dir}/app.nexsend.desktop.png" "${ICON_THEME_DIR}/${rel_sz}/apps/app.nexsend.desktop.png"
    elif [ -f "${sz_dir}/app.nexsend.NexSend.png" ]; then
      cp "${sz_dir}/app.nexsend.NexSend.png" "${ICON_THEME_DIR}/${rel_sz}/apps/app.nexsend.desktop.png"
    fi
  done
  if command -v gtk-update-icon-cache >/dev/null 2>&1; then
    gtk-update-icon-cache -f -t "${ICON_THEME_DIR}" >/dev/null 2>&1 || true
  fi
fi

if command -v update-desktop-database >/dev/null 2>&1; then
  update-desktop-database "${APP_DIR}" >/dev/null 2>&1 || true
fi

# GNOME Nautilus context-menu script
cat > "${NAUTILUS_SCRIPTS}/Send with NexSend" << 'EOF'
#!/usr/bin/env bash
set -f
IFS=$'\n'
selected_paths=()
for p in ${NAUTILUS_SCRIPT_SELECTED_FILE_PATHS:-}; do
  [ -n "${p}" ] && selected_paths+=("${p}")
done
set +f
[ ${#selected_paths[@]} -gt 0 ] || exit 0
if command -v nexsend-desktop >/dev/null 2>&1; then
  exec nexsend-desktop --send "${selected_paths[@]}"
elif command -v NexSend >/dev/null 2>&1; then
  exec NexSend --send "${selected_paths[@]}"
else
  echo "NexSend executable not found on PATH." >&2
  exit 1
fi
EOF
chmod +x "${NAUTILUS_SCRIPTS}/Send with NexSend"

# KDE Dolphin ServiceMenu (installed for both Plasma 6 kio/servicemenus and Plasma 5 kservices5/ServiceMenus)
for kde_dir in "${KDE_SERVICEMENUS_KIO}" "${KDE_SERVICEMENUS_LEGACY}"; do
  cat > "${kde_dir}/nexsend-send.desktop" << 'EOF'
[Desktop Entry]
Type=Service
X-KDE-ServiceTypes=KonqPopupMenu/Plugin
MimeType=all/all;inode/directory;
Actions=SendWithNexSend;
X-KDE-Priority=TopLevel

[Desktop Action SendWithNexSend]
Name=Send with NexSend
Icon=app.nexsend.desktop
Exec=nexsend-desktop --send %F
EOF
  chmod +x "${kde_dir}/nexsend-send.desktop"
done

echo "Installed NexSend desktop launcher (app.nexsend.desktop), icons, GNOME Nautilus script, and KDE Dolphin ServiceMenu."
