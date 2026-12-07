#!/usr/bin/env bash
# Kobalt auf Linux Mint installieren / aktualisieren (ohne Root, außer für fehlende Pakete).
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
DEST="$HOME/.local/share/kobalt"

# Laufzeit-Bibliotheken: mpv (Audio) + SQLite (Datenbank)
need=""
dpkg -s libmpv2 >/dev/null 2>&1 || dpkg -s libmpv1 >/dev/null 2>&1 || need="$need libmpv2"
[ -e /usr/lib/x86_64-linux-gnu/libsqlite3.so ] || need="$need libsqlite3-dev"
command -v parec >/dev/null 2>&1 || need="$need pulseaudio-utils" # für das Wellenmuster
if [ -n "$need" ]; then
  echo "== Installiere benötigte Pakete:$need (Passwort nötig) =="
  sudo apt install -y $need
fi

echo "== Kopiere App nach $DEST =="
pkill -x musicplayer 2>/dev/null || true
rm -rf "$DEST"
mkdir -p "$DEST"
cp -r "$DIR/bundle/." "$DEST/"
chmod +x "$DEST/musicplayer"

mkdir -p "$HOME/.local/bin" "$HOME/.local/share/applications" "$HOME/.local/share/icons/hicolor/192x192/apps"
ln -sf "$DEST/musicplayer" "$HOME/.local/bin/kobalt"
cp "$DIR/kobalt.png" "$HOME/.local/share/icons/hicolor/192x192/apps/kobalt.png"

# Dateiname = App-ID, damit die Taskleiste das Fenster der App zuordnet (Name, Icon, Anheften)
rm -f "$HOME/.local/share/applications/kobalt.desktop"
cat > "$HOME/.local/share/applications/com.example.musicplayer.desktop" <<DESK
[Desktop Entry]
Type=Application
Name=Kobalt
Comment=Musik & Hörbücher offline
Exec=$DEST/musicplayer
Icon=kobalt
Terminal=false
Categories=AudioVideo;Audio;Player;
StartupWMClass=Kobalt
StartupNotify=true
DESK
# Autostart-Eintrag (falls vorhanden) auf den neuen Starter umstellen
if [ -f "$HOME/.config/autostart/kobalt.desktop" ]; then
  cp "$HOME/.local/share/applications/com.example.musicplayer.desktop" "$HOME/.config/autostart/kobalt.desktop"
fi
update-desktop-database "$HOME/.local/share/applications" >/dev/null 2>&1 || true
gtk-update-icon-cache "$HOME/.local/share/icons/hicolor" >/dev/null 2>&1 || true

echo
echo "FERTIG. Kobalt ist jetzt im Startmenü (Multimedia) – oder im Terminal: kobalt"
