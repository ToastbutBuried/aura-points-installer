#!/bin/bash
# Publishes an Aura Points release: GitHub Release vX.Y.Z on the mod's repo (ToastbutBuried/aura-points) with
# both jars, then the update manifests in that repo's root: latest-neoforge.json and latest-fabric.json. The
# installer, the server installer and the updater read the one for their loader. latest.json is a copy of
# latest-neoforge.json for updaters from before 2026-11-03 (they only know that path and can't update themselves).
# Extra manifest fields: "updater_version" (the updater jar on GitHub, so older updaters show "outdated") and
# "crash_webhook" (Discord webhook for opt-in crash reports, from the git-ignored crash-webhook.txt).
# Usage: ./publish.sh 5.2.0 "release notes"
#        ./publish.sh --manifests-only    just add/refresh those two fields in the current manifests (no release)
set -e
HERE="$(cd "$(dirname "$0")" && pwd)"
MOD=/home/toast/Downloads/aura-points-neoforge
REPO=ToastbutBuried/aura-points

# the version of the updater jar that is pushed (not the local build: never announce a jar players can't get yet)
git -C "$HERE" fetch -q origin main
UTMP=$(mktemp); git -C "$HERE" show origin/main:aura-updater.jar >"$UTMP"
UPDATER=$(unzip -p "$UTMP" META-INF/MANIFEST.MF | tr -d '\r' | sed -n 's/^Implementation-Version: //p'); rm -f "$UTMP"
HOOK=$(tr -d '[:space:]' <"$HERE/crash-webhook.txt" 2>/dev/null || true)
EXTRA=""
[ -n "$UPDATER" ] && EXTRA+="  \"updater_version\": \"$UPDATER\","$'\n'
[ -n "$HOOK" ] && EXTRA+="  \"crash_webhook\": \"$HOOK\","$'\n'

if [ "$1" = "--manifests-only" ]; then
	cd "$MOD"
	for f in latest-neoforge.json latest-fabric.json latest.json; do
		[ -f "$f" ] || continue
		sed -i '/^  "updater_version":/d; /^  "crash_webhook":/d' "$f"
		awk -v extra="$EXTRA" '/^  "requires":/ { printf "%s", extra } { print }' "$f" >"$f.tmp" && mv "$f.tmp" "$f"
		python3 -c 'import json,sys; json.load(open(sys.argv[1]))' "$f"
	done
	git add latest-neoforge.json latest-fabric.json latest.json
	git commit -q -m "update manifests: updater_version ${UPDATER:-none}, crash reports ${HOOK:+on}

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
	git push -q origin HEAD
	echo "manifests updated (updater $UPDATER, crash webhook ${HOOK:+set})"
	exit 0
fi

V="$1"; NOTES="${2:-Aura Points $1}"
JAR=$MOD/neoforge/build/libs/aura-points-neoforge-$V.jar
FJAR=$MOD/fabric/build/libs/aura-points-fabric-$V.jar
[ -f "$JAR" ] || { echo "no jar $JAR"; exit 1; }
[ -f "$FJAR" ] || { echo "no jar $FJAR"; exit 1; }
prop() { grep "^$1=" "$MOD/gradle.properties" | cut -d= -f2-; }
MC=$(prop minecraft_version)

# manifest <loader> <loader version> <jar> <requires file> <out>
manifest() {
	local f; f=$(basename "$3")
	cat > "$5" <<JSON
{
  "version": "$V",
  "file": "$f",
  "url": "https://github.com/$REPO/releases/download/v$V/$f",
  "sha256": "$(sha256sum "$3" | cut -d' ' -f1)",
  "loader": "$1",
  "minecraft": "$MC",
  "loader_version": "$2",
${EXTRA}  "requires": $(cat "$4")
}
JSON
}

cd "$MOD"
# the release tag must exist on GitHub first (tools/deploy.sh tags; push it here)
git push -q origin "v$V" 2>/dev/null || true
~/.local/bin/gh release create "v$V" "$JAR" "$FJAR" -R "$REPO" --verify-tag --title "Aura Points $V" --notes "$NOTES"
manifest neoforge "$(prop neoforge_version)" "$JAR" "$HERE/requires-neoforge.json" latest-neoforge.json
manifest fabric "$(prop fabric_loader_version)" "$FJAR" "$HERE/requires-fabric.json" latest-fabric.json
cp latest-neoforge.json latest.json
git add latest-neoforge.json latest-fabric.json latest.json
git commit -q -m "latest-neoforge.json + latest-fabric.json: Aura Points $V

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
git push -q origin HEAD
echo "published $V"
