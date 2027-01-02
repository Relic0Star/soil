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
    echo "Java 17 required. Set JAVA17_HOME to your Java 17 folder." >&2
    exit 2
fi
"$JAVA" -Dfile.encoding=UTF-8 -jar regionforge-setup.jar "$@"
case "${1:-}" in
    --java17|--install|--verify) exit 0 ;;
    --forge-only) exec "$JAVA" @user_jvm_args.txt -Dregionforge.bypass=true @libraries/net/minecraftforge/forge/1.20.1-47.4.32/unix_args.txt nogui ;;
esac
exec "$JAVA" @user_jvm_args.txt @libraries/net/minecraftforge/forge/1.20.1-47.4.32/unix_args.txt nogui
