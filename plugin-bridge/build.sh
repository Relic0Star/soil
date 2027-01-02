#!/bin/sh
set -eu
if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
    echo "Usage: sh plugin-bridge/build.sh <Forge directory> [fixtures|test|build]" >&2
    exit 2
fi
server=$(CDPATH= cd -- "$1" && pwd -P)
target=${2:-build}
cd "$(dirname "$0")/.."
mkdir -p plugin-bridge/build/driver
javac -encoding UTF-8 -proc:none --release 17 -d plugin-bridge/build/driver tools/Build.java plugin-bridge/BridgeLibraries.java plugin-bridge/Install.java plugin-bridge/BridgeBuild.java
exec java -Duser.language=en -Dfile.encoding=UTF-8 -XX:ActiveProcessorCount=3 -cp plugin-bridge/build/driver BridgeBuild "$server" "$target"
