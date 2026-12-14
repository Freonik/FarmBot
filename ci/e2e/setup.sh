#!/usr/bin/env bash
# Downloads and prepares HeadlessMc, the offline account, the Fabric client files and the vanilla server jar.
# Env: E2E_MC E2E_LOADER E2E_HMC E2E_USERNAME E2E_WORK E2E_OUT GAME_DIR HMC_FILES_LOCATION JAVA_HOME
set -euo pipefail
: "${E2E_MC:?}" "${E2E_LOADER:?}" "${E2E_HMC:?}" "${E2E_USERNAME:?}" "${E2E_WORK:?}" "${E2E_OUT:?}" "${GAME_DIR:?}"
: "${HMC_FILES_LOCATION:?}" "${JAVA_HOME:?}"
mkdir -p "$E2E_WORK" "$E2E_OUT" "$GAME_DIR" "$HMC_FILES_LOCATION"
LOG="$E2E_OUT/setup.log"
exec > >(tee -a "$LOG") 2>&1

retry() { # n cmd...
  local n="$1"; shift; local i
  for ((i = 1; i <= n; i++)); do
    "$@" && return 0
    echo "attempt $i/$n failed: $*" >&2; sleep $((i * 5))
  done
  return 1
}

echo "::group::HeadlessMc $E2E_HMC"
HMC_JAR="$E2E_WORK/headlessmc.jar"
DL="${E2E_DL:-$HOME/.cache/farmbot-e2e}"   # cached between runs (actions/cache)
mkdir -p "$DL"
if [ -s "$DL/headlessmc-$E2E_HMC.jar" ]; then
  echo "HeadlessMc $E2E_HMC from cache"
else
  retry 4 curl -fsSL -o "$DL/headlessmc-$E2E_HMC.jar.part" "https://github.com/headlesshq/headlessmc/releases/download/${E2E_HMC}/headlessmc.jar"
  mv "$DL/headlessmc-$E2E_HMC.jar.part" "$DL/headlessmc-$E2E_HMC.jar"
fi
cp "$DL/headlessmc-$E2E_HMC.jar" "$HMC_JAR"
cat > "$HMC_FILES_LOCATION/config.properties" <<EOF
hmc.java.versions=$JAVA_HOME
hmc.java.download=false
hmc.files.game=$GAME_DIR
hmc.files.game-for-each-version=false
hmc.files.mc=$HOME/.minecraft
hmc.jline.enabled=false
hmc.launcher.crash-report-watcher=true
hmc.assets.dummy=${E2E_DUMMY_ASSETS:-true}
hmc.updater.enabled=false
hmc.java.check-for-updates=false
hmc.net.retries=3
hmc.log.console-level=INFO
EOF
HMC=("$JAVA_HOME/bin/java" -Dhmc.jline.enabled=false "-Dhmc.files.location=$HMC_FILES_LOCATION" -jar "$HMC_JAR")
"${HMC[@]}" --version
"${HMC[@]}" debug || true
echo "::endgroup::"

if [ "${E2E_OWNER_SETUP:-1}" = 1 ]; then
echo "::group::Owner client (second offline account ${E2E_OWNER:-Freonik}, plain Fabric without mods)"
# A second client named like FarmBot's owner, so that the owner is in the tab list for the offer tests.
# Own HeadlessMc location (config + game dir), shared ~/.minecraft. Best effort: without it the
# scenarios that need it are SKIPPED.
OWNER="${E2E_OWNER:-Freonik}"
OWNER_HMC="${E2E_OWNER_HMC:-$E2E_WORK/HeadlessMC-owner}"
OWNER_GAME="${E2E_OWNER_GAME:-$E2E_WORK/game-owner}"
mkdir -p "$OWNER_HMC" "$OWNER_GAME/mods"
sed "s#^hmc.files.game=.*#hmc.files.game=$OWNER_GAME#" "$HMC_FILES_LOCATION/config.properties" > "$OWNER_HMC/config.properties"
sed -e 's/^maxFps:.*/maxFps:10/' -e 's/^renderDistance:.*/renderDistance:2/' "$(dirname "$0")/options.txt" > "$OWNER_GAME/options.txt"
HMC_OWNER=("$JAVA_HOME/bin/java" -Dhmc.jline.enabled=false "-Dhmc.files.location=$OWNER_HMC" -jar "$HMC_JAR")
{ sleep 4; echo "$OWNER"; sleep 2; echo ""; sleep 2; echo ""; sleep 2; echo ""; sleep 2; } \
  | HMC_FILES_LOCATION="$OWNER_HMC" timeout 120 "${HMC_OWNER[@]}" login -p offline || echo "owner login returned $?"
HMC_FILES_LOCATION="$OWNER_HMC" "${HMC_OWNER[@]}" account list | tee "$E2E_OUT/accounts-owner.txt"
if grep -q "$OWNER" "$E2E_OUT/accounts-owner.txt"; then
  echo "$OWNER" > "$OWNER_HMC/owner-ready.txt"
else
  echo "::warning::owner account $OWNER was not created; owner-client scenarios will be SKIPPED"
fi
echo "::endgroup::"
fi

echo "::group::Offline account $E2E_USERNAME (logged in last, so it is the last-used account)"
# 'login -p offline' asks: name, uuid (optional), token (optional), type (default msa).
# Feed the answers one at a time: HeadlessMc reads each answer with a fresh reader.
{ sleep 4; echo "$E2E_USERNAME"; sleep 2; echo ""; sleep 2; echo ""; sleep 2; echo ""; sleep 2; } \
  | timeout 120 "${HMC[@]}" login -p offline || echo "login command returned $?"
"${HMC[@]}" account list | tee "$E2E_OUT/accounts.txt"
if ! grep -q "$E2E_USERNAME" "$E2E_OUT/accounts.txt"; then
  echo "::error::offline account $E2E_USERNAME was not created (the client would join as 'Offline')"
fi
echo "::endgroup::"

echo "::group::Fabric $E2E_LOADER for $E2E_MC (dry run downloads client, libraries, assets)"
retry 3 "${HMC[@]}" launch --dry-run --offline fabric "$E2E_MC" "$E2E_LOADER"
"${HMC[@]}" version list | tee "$E2E_OUT/hmc-versions.txt" || true
echo "::endgroup::"

echo "::group::Vanilla server $E2E_MC"
SERVER_JAR="$E2E_WORK/server.jar"
MANIFEST="$(retry 4 curl -fsSL https://piston-meta.mojang.com/mc/game/version_manifest_v2.json)"
VURL="$(jq -r --arg v "$E2E_MC" '.versions[] | select(.id==$v) | .url' <<<"$MANIFEST")"
if [ -z "$VURL" ] || [ "$VURL" = null ]; then
  echo "::error::Minecraft $E2E_MC not in the version manifest"; exit 1
fi
VJSON="$(retry 4 curl -fsSL "$VURL")"
SURL="$(jq -r '.downloads.server.url' <<<"$VJSON")"
SSHA="$(jq -r '.downloads.server.sha1' <<<"$VJSON")"
echo "java version required: $(jq -r '.javaVersion.majorVersion' <<<"$VJSON")"
if [ -s "$DL/server-$E2E_MC.jar" ] && echo "$SSHA  $DL/server-$E2E_MC.jar" | sha1sum -c --quiet - 2>/dev/null; then
  echo "server jar from cache"
else
  retry 4 curl -fsSL -o "$DL/server-$E2E_MC.jar" "$SURL"
fi
cp "$DL/server-$E2E_MC.jar" "$SERVER_JAR"
echo "$SSHA  $SERVER_JAR" | sha1sum -c -
echo "::endgroup::"
