#!/bin/sh
# Pack Create Legacy+ MCP-named classes into libs/ (compile only, never shipped). Default ref: branch pnp-hooks
# (the core hooks this add-on needs, worktree ~/mc-mods/create-legacy-pnp).
set -e
REF=${1:-pnp-hooks}
OUT="$(cd "$(dirname "$0")/.." && pwd)/libs"; W=${TMPDIR:-/tmp}/cl-pnp-wt
cd ~/mc-mods/create-legacy && rm -rf "$W" && git worktree prune && git worktree add --detach -f "$W" "$REF"
cd "$W" && chmod +x gradlew && JAVA_HOME=/usr/lib/jvm/java-8-openjdk ./gradlew compileJava -q --offline
mkdir -p "$OUT" && (cd build/classes/java/main && jar cf "$OUT/create-legacy-plus-dev.jar" .) && (cd build/classes/java/vsapi && jar cf "$OUT/vsapi-stubs.jar" .)
cd ~/mc-mods/create-legacy && git worktree remove --force "$W"
