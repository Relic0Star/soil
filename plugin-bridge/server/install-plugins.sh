#!/bin/sh
set -eu
cd "$(dirname "$0")"
if [ "$#" -gt 1 ]; then echo "Expected at most one plugin selection." >&2; exit 2; fi
case "${1:-}" in
    ""|--authme|--essentials|--common) ;;
    *) echo "Usage: sh install-plugins.sh [--essentials|--common|--authme]" >&2; exit 2 ;;
esac
JAVA=java
if [ -n "${JAVA17_HOME:-}" ]; then
    JAVA="$JAVA17_HOME/bin/java"
elif [ -n "${JAVA_HOME:-}" ]; then
    JAVA="$JAVA_HOME/bin/java"
fi
if ! "$JAVA" -jar regionforge-setup.jar --java17 >/dev/null 2>&1; then
    echo "Java 17 is required. Set JAVA17_HOME to the Java 17 installation folder." >&2
    exit 2
fi
test -f soil-plugins-installer.jar
FORGE=libraries/net/minecraftforge/forge/1.20.1-47.4.32
if [ ! -f "$FORGE/unix_args.txt" ] || [ ! -f "$FORGE/win_args.txt" ] ||
        [ ! -f "$FORGE/forge-1.20.1-47.4.32-server.jar" ]; then
    "$JAVA" -Dfile.encoding=UTF-8 -jar regionforge-setup.jar --install
fi
"$JAVA" -Dfile.encoding=UTF-8 -jar regionforge-setup.jar --verify
"$JAVA" -Dfile.encoding=UTF-8 -jar soil-plugins-installer.jar "$@" .
echo "Ready. Review eula.txt and server.properties before running sh start.sh."
