#!/usr/bin/env bash
# Adds the Aura Points updater to a Prism Launcher / MultiMC instance you already have, or updates it.
#
#   curl -fsSL https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main/add-updater.sh | bash
#   ... | bash -s -- "/path/to/instance"      (skips the question)
set -e
RAW=https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main
CMD='PreLaunchCommand=\"$INST_JAVA\" -jar \"$INST_DIR/aura-updater.jar\" \"$INST_MC_DIR/mods\"'
die() { echo "  $1" >&2; exit 1; }

# the launcher rewrites instance.cfg when it closes, which would undo the change
if pgrep -xi 'prismlauncher|multimc' >/dev/null 2>&1; then
	die "Close Prism Launcher / MultiMC first, then run this again."
fi

inst="$1"
if [ -z "$inst" ]; then
	found=()
	for root in "${XDG_DATA_HOME:-$HOME/.local/share}/PrismLauncher" \
		"$HOME/.var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher" \
		"$HOME/Library/Application Support/PrismLauncher" \
		"${XDG_DATA_HOME:-$HOME/.local/share}/multimc" "$HOME/MultiMC" /Applications/MultiMC.app/Data; do
		dir=
		for cfg in "$root/prismlauncher.cfg" "$root/multimc.cfg"; do
			[ -f "$cfg" ] && dir="$(sed -n 's/^InstanceDir=//p' "$cfg" | tr -d '\r"')" && break
		done
		dir="${dir:-instances}"
		case "$dir" in /*) ;; *) dir="$root/$dir" ;; esac
		for c in "$dir"/*/instance.cfg; do
			[ -f "$c" ] && found+=("${c%/instance.cfg}")
		done
	done
	[ ${#found[@]} -gt 0 ] || die "No Prism/MultiMC instances found. Give the instance folder as an argument."
	echo "  Which instance?"
	i=0
	for f in "${found[@]}"; do
		i=$((i + 1)) mark=
		ls "$f"/minecraft/mods/aura-points*.jar "$f"/.minecraft/mods/aura-points*.jar >/dev/null 2>&1 && mark="  (has Aura Points)"
		echo "    $i  ${f##*/}$mark"
	done
	printf '  Number: '
	if [ -t 0 ]; then read -r n; else read -r n </dev/tty; fi
	case "$n" in '' | *[!0-9]*) die "Not a number." ;; esac
	{ [ "$n" -ge 1 ] && [ "$n" -le ${#found[@]} ]; } || die "No instance $n."
	inst="${found[$((n - 1))]}"
fi
cfg="$inst/instance.cfg"
[ -f "$cfg" ] || die "No instance.cfg in $inst"

# never replace somebody's own pre-launch command
old="$(sed -n 's/^PreLaunchCommand=//p' "$cfg" | tr -d '\r')"
own=
if grep -q '^OverrideCommands=true' "$cfg"; then
	own=1
	case "$old" in
	'' | *aura-updater.jar*) ;;
	*) die "This instance already has its own pre-launch command, left as it is: $old" ;;
	esac
fi

curl -fsSL "$RAW/aura-updater.jar" -o "$inst/aura-updater.jar.tmp"
mv "$inst/aura-updater.jar.tmp" "$inst/aura-updater.jar"

case "$old" in
*aura-updater.jar*) [ -n "$own" ] && { echo "  Updater is up to date in $inst"; exit 0; } ;;
esac
cp "$cfg" "$cfg.bak"
# commands that were switched off stay off: they are cleared when the override is switched on
OWN="$own" CMD="$CMD" awk '
	/^(OverrideCommands|PreLaunchCommand)=/ { next }
	!ENVIRON["OWN"] && /^(PostExitCommand|WrapperCommand)=/ { next }
	{ print }
	/^\[General\]/ { print "OverrideCommands=true"; print ENVIRON["CMD"]; done = 1 }
	END { if (!done) exit 1 }
' "$cfg.bak" >"$cfg" || { cp "$cfg.bak" "$cfg"; die "Unexpected instance.cfg, nothing changed."; }
echo "  Done: ${inst##*/} now asks before installing a new Aura Points."
