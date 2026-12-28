#!/data/data/com.termux/files/usr/bin/bash
# Installs the ocapp bridge in Termux and starts it. Run: curl -fsSL https://raw.githubusercontent.com/Thebored1/ocapp-android/main/scripts/termux/install.sh | bash
set -e
BASE="https://raw.githubusercontent.com/Thebored1/ocapp-android/main/scripts/termux"
if [ -z "$PREFIX" ]; then echo "Run this inside Termux."; exit 1; fi
command -v python >/dev/null 2>&1 || pkg install -y python
curl -fsSL "$BASE/ocapp-bridge.py" -o "$PREFIX/bin/ocapp-bridge"
chmod 700 "$PREFIX/bin/ocapp-bridge"
mkdir -p "$HOME/ocapp-work"
# Let ocapp start the bridge by itself (Termux RUN_COMMAND).
mkdir -p "$HOME/.termux"
touch "$HOME/.termux/termux.properties"
if ! grep -q '^allow-external-apps *= *true' "$HOME/.termux/termux.properties"; then
  sed -i '/^#\? *allow-external-apps/d' "$HOME/.termux/termux.properties"
  echo 'allow-external-apps = true' >> "$HOME/.termux/termux.properties"
  command -v termux-reload-settings >/dev/null 2>&1 && termux-reload-settings || true
fi
# Optional: start automatically with Termux:Boot if it's installed.
if [ -d "$HOME/.termux/boot" ] || [ -n "$OCAPP_BOOT" ]; then
  mkdir -p "$HOME/.termux/boot"
  printf '#!/data/data/com.termux/files/usr/bin/sh\ntermux-wake-lock\n(while :; do python3 -u $PREFIX/bin/ocapp-bridge --feed >> ~/.ocapp-bridge.log 2>&1 \&\& break; sleep 3; done) &\n' > "$HOME/.termux/boot/ocapp-bridge"
  chmod 700 "$HOME/.termux/boot/ocapp-bridge"
fi
command -v termux-wake-lock >/dev/null 2>&1 && termux-wake-lock || true
echo
echo "Installed. Starting the bridge (later, start it again with: ocapp-bridge)"
echo
exec ocapp-bridge --pair
