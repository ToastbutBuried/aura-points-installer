#!/usr/bin/env bash
# Aura Points installer - Linux and macOS.
#
#   Players:  curl -fsSL https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main/install.sh | bash
#   Servers:  ... | bash -s -- --server       (in the server's folder; same as install-server.sh)
#
# Finds Java (yours, or the one that came with Prism / the Minecraft Launcher / the Modrinth App) or downloads
# Eclipse Temurin 21, then runs aura-installer.jar. Players: the downloaded Java is deleted afterwards.
# Servers: it goes into <server>/java and stays, the server runs on it. Extra arguments go to the installer.
set -e
RAW=https://raw.githubusercontent.com/ToastbutBuried/aura-points-installer/main
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

SERVER= DIR=. prev=
for a in "$@"; do
	[ "$a" = --server ] && SERVER=1
	[ "$prev" = --dir ] && DIR="$a"
	prev="$a"
done
if [ -n "$SERVER" ]; then
	mkdir -p "$DIR" && DIR="$(cd "$DIR" && pwd)"
	NEED=21 KEEP="$DIR/java"
else
	NEED=17 KEEP=
fi

# major version of a java binary (8 for "1.8.0", 21 for "21.0.7")
major() {
	"$1" -version 2>&1 | awk -F'"' '/version/ {print $2; exit}' | awk -F. '{ if ($1 == "1") print $2; else print $1 }'
}

find_java() {
	local sup="$HOME/Library/Application Support" c v
	for c in ${KEEP:+"$KEEP"/bin/java "$KEEP"/*/bin/java "$KEEP"/*/Contents/Home/bin/java} \
		"$JAVA_HOME/bin/java" "$(command -v java 2>/dev/null)" \
		"$HOME"/.local/share/PrismLauncher/java/*/bin/java \
		"$HOME"/.var/app/org.prismlauncher.PrismLauncher/data/PrismLauncher/java/*/bin/java \
		"$sup"/PrismLauncher/java/*/bin/java "$sup"/PrismLauncher/java/*/Contents/Home/bin/java \
		"$HOME"/.minecraft/runtime/java-runtime-*/*/java-runtime-*/bin/java \
		"$sup"/minecraft/runtime/java-runtime-*/*/java-runtime-*/jre.bundle/Contents/Home/bin/java \
		"$HOME"/.local/share/ModrinthApp/meta/java_versions/*/bin/java \
		"$sup"/ModrinthApp/meta/java_versions/*/Contents/Home/bin/java \
		/usr/lib/jvm/*/bin/java /Library/Java/JavaVirtualMachines/*/Contents/Home/bin/java; do
		[ -n "$c" ] && [ -x "$c" ] || continue
		v="$(major "$c" 2>/dev/null)"
		if [ -n "$v" ] && [ "$v" -ge "$NEED" ] 2>/dev/null; then
			echo "$c"
			return 0
		fi
	done
	return 1
}

echo "  Looking for Java $NEED+ ..."
if ! JAVA="$(find_java)"; then
	JRE="${KEEP:-$WORK/jre}"
	echo "  No Java $NEED+ found - downloading Eclipse Temurin 21 into $JRE ..."
	case "$(uname -s)" in Darwin) os=mac ;; *) os=linux ;; esac
	case "$(uname -m)" in arm64 | aarch64) arch=aarch64 ;; *) arch=x64 ;; esac
	curl -fsSL "https://api.adoptium.net/v3/binary/latest/21/ga/$os/$arch/jre/hotspot/normal/eclipse" -o "$WORK/jre.tar.gz"
	mkdir -p "$JRE" && tar -xzf "$WORK/jre.tar.gz" -C "$JRE"
	JAVA="$(find "$JRE" -path '*/bin/java' -type f | head -1)"
	[ -x "$JAVA" ] || { echo "Couldn't get Java. Install Java 21 (https://adoptium.net) and run this again."; exit 1; }
fi

curl -fsSL "$RAW/aura-installer.jar" -o "$WORK/aura-installer.jar"
set -- ${SERVER:+--dir "$DIR" --java "$JAVA"} "$@"
# read answers from the keyboard even when this script itself came in through a pipe
if [ ! -t 0 ] && (exec </dev/tty) 2>/dev/null; then
	"$JAVA" -jar "$WORK/aura-installer.jar" "$@" </dev/tty
else
	"$JAVA" -jar "$WORK/aura-installer.jar" "$@"
fi
