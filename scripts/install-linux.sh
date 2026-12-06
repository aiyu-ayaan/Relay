#!/bin/sh
# Install, update or remove the Relay desktop app on Linux (x86_64), for this user, no root.
#
#   curl -fsSL https://raw.githubusercontent.com/aiyu-ayaan/Relay/master/scripts/install-linux.sh | sh
#   ... | sh -s -- --channel beta     beta builds (and stable ones)
#   ... | sh -s -- --version 0.1.0    a specific release
#   ... | sh -s -- --uninstall        remove it (pairings and settings stay in ~/.local/share/relay)
#
# The app goes to ~/.local/share/relay-app, a place this user owns (~/.local/share/relay is its data),
# with a menu entry carrying the Relay logo (hicolor theme, scalable and 512 px) and a `relay`
# command. The entry is named relay.desktop because the window's app id and WM_CLASS are `relay`
# (apps/desktop/src/main.rs): that is how the dock and taskbar find the logo. Re-running it updates;
# a running Relay picks the new build up at its next start.
#
# POSIX sh: it is piped into whatever `sh` is, which on Debian and Ubuntu is dash.
set -eu

API="${RELAY_RELEASES_URL:-https://api.github.com/repos/aiyu-ayaan/Relay/releases?per_page=100}"
DATA_HOME="${XDG_DATA_HOME:-$HOME/.local/share}"
DIR="$DATA_HOME/relay-app"
APP="$DIR/relay"
BIN="$HOME/.local/bin/relay"
DESKTOP_FILE="$DATA_HOME/applications/relay.desktop"
ICON_PNG="$DATA_HOME/icons/hicolor/512x512/apps/relay.png"
ICON_SVG="$DATA_HOME/icons/hicolor/scalable/apps/relay.svg"

CHANNEL=stable
VERSION=""
FROM_FILE=""
UNINSTALL=0

die() { printf 'error: %s\n' "$*" >&2; exit 1; }

while [ $# -gt 0 ]; do
  case "$1" in
    --channel) CHANNEL="${2:?--channel needs a value}"; shift 2 ;;
    --version) VERSION="${2:?--version needs a value}"; VERSION="${VERSION#v}"; shift 2 ;;
    --from-file) FROM_FILE="${2:?--from-file needs a path}"; shift 2 ;;
    --uninstall) UNINSTALL=1; shift ;;
    -h | --help) sed -n '2,7p' "$0" 2>/dev/null || true; echo "  --from-file PATH   install a local Relay-*-linux-x86_64.tar.gz"; exit 0 ;;
    *) die "unknown option: $1" ;;
  esac
done
case "$CHANNEL" in stable | beta | alpha) ;; *) die "--channel must be stable, beta or alpha" ;; esac
[ "$(id -u)" -ne 0 ] || die "run this as the user who will use Relay, not as root."

refresh_menus() {
  command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database -q "$DATA_HOME/applications" 2>/dev/null || true
  command -v gtk-update-icon-cache >/dev/null 2>&1 && gtk-update-icon-cache -q -t "$DATA_HOME/icons/hicolor" 2>/dev/null || true
}

if [ "$UNINSTALL" -eq 1 ]; then
  rm -f "$APP" "$APP.part" "$DIR/relay.png" "$DIR/relay.svg" "$DESKTOP_FILE" "$ICON_PNG" "$ICON_SVG"
  # Only our own link.
  if [ -L "$BIN" ] && [ "$(readlink "$BIN")" = "$APP" ]; then rm -f "$BIN"; fi
  # Start at login, if it was turned on in Settings: it would point at the removed program.
  rm -f "${XDG_CONFIG_HOME:-$HOME/.config}/autostart/relay.desktop"
  rmdir "$DIR" 2>/dev/null || true
  refresh_menus
  echo "Relay is removed. Its pairings and settings are kept in $DATA_HOME/relay."
  exit 0
fi

case "$(uname -m)" in x86_64 | amd64) ;; *) die "Relay for Linux is built for x86_64 only; this machine is $(uname -m)." ;; esac
command -v tar >/dev/null 2>&1 || die "tar is needed to unpack Relay."

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"; rm -f "$APP.part"' EXIT INT TERM
archive="$tmp/relay.tar.gz"

if [ -n "$FROM_FILE" ]; then
  cp "$FROM_FILE" "$archive" || die "cannot read $FROM_FILE"
  label="$(basename "$FROM_FILE")"
else
  if command -v curl >/dev/null 2>&1; then
    fetch() { curl -fsSL --retry 3 "$1"; }
    fetch_to() { curl -fL --retry 3 --progress-bar -o "$2" "$1"; }
  elif command -v wget >/dev/null 2>&1; then
    fetch() { wget -qO- "$1"; }
    fetch_to() { wget -q --show-progress -O "$2" "$1"; }
  else
    die "curl or wget is needed to download Relay."
  fi

  echo "Looking up Relay releases..."
  releases="$(fetch "$API")" || die "could not reach GitHub. Try again in a while."
  # Every Linux archive URL as "<sort key> <version> <url>"; the newest is last after a sort. The key
  # orders by number, then alpha < beta < stable, then the pre-release number (plain `sort -V`
  # puts 0.1.0 before 0.1.0-alpha.1). A channel takes its own builds and every steadier one.
  newest="$(printf '%s\n' "$releases" | grep -oE 'https://[^"]*/Relay-[0-9][^"/]*-linux-x86_64\.tar\.gz' | sort -u |
    awk -v channel="$CHANNEL" -v want="$VERSION" '{
      v = $0; sub(/.*\/Relay-/, "", v); sub(/-linux-x86_64\.tar\.gz$/, "", v)
      if (v !~ /^[0-9]+\.[0-9]+\.[0-9]+(-(alpha|beta)\.[0-9]+)?$/) next
      split(v, p, /[.-]/)
      stage = 2; n = 99999
      if (p[4] == "alpha") { stage = 0; n = p[5] } else if (p[4] == "beta") { stage = 1; n = p[5] }
      if (want != "" ? v != want : (stage == 0 && channel != "alpha") || (stage == 1 && channel == "stable")) next
      printf "%08d.%08d.%08d.%d.%08d %s %s\n", p[1], p[2], p[3], stage, n, v, $0
    }' | sort | tail -n 1)"
  [ -n "$newest" ] || die "no Linux build found for ${VERSION:-the $CHANNEL channel}. Try --channel alpha, or see the releases page."
  label="$(printf '%s' "$newest" | cut -d' ' -f2)"
  echo "Downloading Relay $label..."
  fetch_to "$(printf '%s' "$newest" | cut -d' ' -f3)" "$archive" || die "the download failed. Nothing was changed."
fi

# Only the three files we expect, by name, so nothing else in the archive is written anywhere.
tar -xzf "$archive" -C "$tmp" relay/relay relay/relay.png relay/relay.svg 2>/dev/null ||
  die "that is not a Relay archive. Nothing was changed."
# An error page saved under the right name must not become the app.
[ "$(head -c 4 "$tmp/relay/relay" | od -An -c | tr -d ' \n')" = '177ELF' ] || die "the archive holds no Linux program. Nothing was changed."

mkdir -p "$DIR"
cp "$tmp/relay/relay" "$APP.part"
chmod 755 "$APP.part"
# A rename within one directory: a running copy keeps running from the old file until restarted.
mv -f "$APP.part" "$APP"

# The logo, from this build's archive, into the icon theme at both sizes.
mkdir -p "$(dirname "$ICON_PNG")" "$(dirname "$ICON_SVG")"
cp "$tmp/relay/relay.png" "$ICON_PNG"
cp "$tmp/relay/relay.svg" "$ICON_SVG"

# The icon is an absolute path so it shows without waiting for the icon theme cache.
mkdir -p "$(dirname "$DESKTOP_FILE")"
cat >"$DESKTOP_FILE" <<ENTRY
[Desktop Entry]
Type=Application
Name=Relay
GenericName=Phone continuity
Comment=Your phone and computer, one continuity layer
Exec="$APP"
TryExec=$APP
Icon=$ICON_PNG
Terminal=false
Categories=Utility;
Keywords=phone;android;clipboard;notifications;calls;
StartupWMClass=relay
StartupNotify=true
ENTRY
refresh_menus

mkdir -p "$(dirname "$BIN")"
if [ ! -e "$BIN" ] || [ -L "$BIN" ]; then ln -sf "$APP" "$BIN"; fi

echo "Relay $label is installed: find it in your applications menu, or run 'relay'."
case ":$PATH:" in *":$HOME/.local/bin:"*) ;; *) echo "note: ~/.local/bin is not on your PATH; the menu entry still works." ;; esac
