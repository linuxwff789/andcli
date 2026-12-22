#!/data/data/com.termux/files/usr/bin/sh
# Install andcli on a Termux device. Usage: sh install.sh [classes.dex]
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
DEX="${1:-$HERE/classes.dex}"
[ -f "$DEX" ] || { echo "missing $DEX"; exit 1; }
mkdir -p "$HOME/.local/share/andcli" "$HOME/bin"
cp "$DEX" "$HOME/.local/share/andcli/classes.dex"
cp "$HERE/andcli" "$HOME/bin/andcli"
chmod +x "$HOME/bin/andcli"
echo "installed: ~/bin/andcli  (~/.local/share/andcli/classes.dex)"
echo "run: andcli start && andcli observe"
