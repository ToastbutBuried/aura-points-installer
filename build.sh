#!/bin/bash
# Builds aura-installer.jar and aura-updater.jar (Java 17 bytecode, no dependencies) into this folder,
# and MODS.md from modpack-neoforge.json. Commit all three and push.
set -e
cd "$(dirname "$0")"
for x in installer:Installer:aura-installer updater:AuraUpdater:aura-updater; do
	IFS=: read -r src main jar <<<"$x"
	rm -rf "build/$src" && mkdir -p "build/$src"
	javac -Xlint:all -Werror --release 17 -d "build/$src" src/common/*.java "src/$src"/*.java
	printf 'Main-Class: %s\n' "$main" >"build/$src.mf"
	# the updater also runs as a Java agent (-javaagent:aura-updater.jar=neoforge) where a launcher has no pre-launch hook
	[ "$src" = updater ] && printf 'Premain-Class: %s\n' "$main" >>"build/$src.mf"
	# the updater's own version (AuraUpdater.VERSION) - publish.sh reads it back out of the pushed jar
	[ "$src" = updater ] && printf 'Implementation-Version: %s\n' "$(grep -oP 'static final String VERSION = "\K[^"]+' src/updater/AuraUpdater.java)" >>"build/$src.mf"
	jar --create --file "$jar.jar" --manifest "build/$src.mf" -C "build/$src" .
done
java -jar aura-installer.jar --list-mods --modpack modpack-neoforge.json >MODS.md
echo "built aura-installer.jar, aura-updater.jar, MODS.md"
