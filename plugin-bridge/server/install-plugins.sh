#!/bin/sh
set -eu
cd "$(dirname "$0")"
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
if [ ! -f libraries/net/minecraftforge/forge/1.20.1-47.4.32/unix_args.txt ]; then
    "$JAVA" -Dfile.encoding=UTF-8 -jar regionforge-setup.jar --install
fi
"$JAVA" -Dfile.encoding=UTF-8 -jar regionforge-setup.jar --verify
"$JAVA" -Dfile.encoding=UTF-8 -jar soil-plugins-installer.jar .
echo "Ready. Review eula.txt and server.properties before running sh start.sh."
