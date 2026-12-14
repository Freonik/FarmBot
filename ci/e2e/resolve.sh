#!/usr/bin/env bash
# Resolves one mod jar for the E2E run and records the outcome for e2e.py.
#
#   resolve.sh <role> <spec>
#
# role: fabric-api | farmbot | baritone
# Writes $E2E_CANDIDATES/<role>.jar and $E2E_CANDIDATES/<role>.status, the status being one line
#   OK|<auto|explicit>|<description>
#   UNAVAILABLE|<auto|explicit>|<reason>      -> dependent scenarios are SKIPPED
#   FATAL|<auto|explicit>|<reason>            -> the run FAILS (an explicitly requested jar could not be produced)
# This script itself always exits 0, so that the logs of the run are always published.
#
# spec (farmbot):  auto | none | self | <git ref of this repo> | <https url> | <path in the repo>
# spec (baritone): auto | none | git:<ref of Freonik/baritone-26.4> | <https url> | <path in the repo>
# spec (fabric-api): <version>, e.g. 0.169.4+26.4
set -uo pipefail

ROLE="$1"
SPEC="${2:-auto}"
: "${E2E_CANDIDATES:?}" "${E2E_OUT:?}" "${E2E_WORK:?}" "${GITHUB_WORKSPACE:=$PWD}"
MC="${E2E_MC:-26.4}"
BARITONE_REPO="${E2E_BARITONE_REPO:-Freonik/baritone-26.4}"
BARITONE_BRANCH="${E2E_BARITONE_BRANCH:-port/26.4}"
PY="python3 -I ${GITHUB_WORKSPACE}/ci/e2e/e2e.py"
mkdir -p "$E2E_CANDIDATES" "$E2E_OUT" "$E2E_WORK"
JAR="$E2E_CANDIDATES/$ROLE.jar"
STATUS="$E2E_CANDIDATES/$ROLE.status"
LOG="$E2E_OUT/resolve-$ROLE.log"
rm -f "$JAR" "$STATUS"
exec > >(tee -a "$LOG") 2>&1

status() { echo "$1|$2|$3" > "$STATUS"; echo "==> $ROLE: $1 [$2] $3"; }

kind=explicit
[ "$SPEC" = "auto" ] && kind=auto

download() { # url dest
  curl -fsSL --retry 4 --retry-delay 3 --retry-all-errors -o "$2" "$1"
}

gradle_build() { # dir -> builds, prints log to $E2E_OUT/<role>-build.log
  local dir="$1"
  local attempt
  for attempt in 1 2 3; do  # Maven Central answers 429 (Too Many Requests) now and then
    if ( cd "$dir" && chmod +x ./gradlew && timeout 25m ./gradlew assemble --no-daemon --stacktrace --console=plain ) \
         >> "$E2E_OUT/$ROLE-build.log" 2>&1; then
      return 0
    fi
    echo "gradle build attempt $attempt failed" | tee -a "$E2E_OUT/$ROLE-build.log"
    grep -q "status code 429" "$E2E_OUT/$ROLE-build.log" && echo "::warning::Maven repository rate limit (HTTP 429) during the $ROLE build"
    [ "$attempt" -lt 3 ] && sleep $((attempt * 60))
  done
  return 1
}

has_fabric_project() { # dir
  [ -f "$1/gradlew" ] && find "$1" -path '*/src/main/resources/fabric.mod.json' -not -path '*/build/*' \
    -not -path '*/.git/*' | grep -q .
}

fetch_ref_tree() { # repo-url ref dest [token]
  local url="$1" ref="$2" dest="$3"
  rm -rf "$dest"; mkdir -p "$dest"
  local g="$E2E_WORK/git-$ROLE"
  rm -rf "$g"; git init -q "$g"
  git -C "$g" fetch -q --depth=1 "$url" "$ref" || return 1
  git -C "$g" archive FETCH_HEAD | tar -x -C "$dest" || return 1
  echo "fetched $ref at $(git -C "$g" rev-parse FETCH_HEAD)"
  git -C "$g" rev-parse --short FETCH_HEAD > "$dest/.e2e-sha"
}

build_and_pick() { # dir prefer desc
  local dir="$1" prefer="$2" desc="$3"
  if ! gradle_build "$dir"; then
    tail -n 40 "$E2E_OUT/$ROLE-build.log"
    return 1
  fi
  local picked
  picked="$($PY pick-jar "$dir" --prefer "$prefer")" || { echo "no mod jar found under $dir/**/build/libs"; return 1; }
  cp "$picked" "$JAR"
  echo "picked $picked"
  return 0
}

case "$ROLE" in
  fabric-api)
    v="$SPEC"
    url="https://maven.fabricmc.net/net/fabricmc/fabric-api/fabric-api/${v}/fabric-api-${v}.jar"
    if download "$url" "$JAR" && download "$url.sha1" "$JAR.sha1"; then
      want="$(tr -d '[:space:]' < "$JAR.sha1")"; got="$(sha1sum "$JAR" | cut -d' ' -f1)"
      if [ "$want" = "$got" ]; then status OK explicit "fabric-api $v from maven.fabricmc.net (sha1 ok)"
      else status FATAL explicit "fabric-api $v sha1 mismatch ($got != $want)"; fi
    elif download "https://github.com/FabricMC/fabric-api/releases/download/${v}/fabric-api-${v}.jar" "$JAR"; then
      status OK explicit "fabric-api $v from GitHub releases"
    else
      status FATAL explicit "could not download fabric-api $v"
    fi
    ;;

  farmbot)
    case "$SPEC" in
      none|"") status UNAVAILABLE explicit "disabled (farmbot=none)" ;;
      http://*|https://*)
        if download "$SPEC" "$JAR"; then status OK explicit "downloaded $SPEC"
        else status FATAL explicit "download failed: $SPEC"; fi ;;
      *.jar)
        if [ -f "$GITHUB_WORKSPACE/$SPEC" ]; then cp "$GITHUB_WORKSPACE/$SPEC" "$JAR"; status OK explicit "repo file $SPEC"
        else status FATAL explicit "jar $SPEC not found in the checkout"; fi ;;
      self|auto)
        if has_fabric_project "$GITHUB_WORKSPACE"; then
          src="$E2E_WORK/farmbot-src"; rm -rf "$src"; mkdir -p "$src"
          git -C "$GITHUB_WORKSPACE" archive HEAD | tar -x -C "$src"
          if build_and_pick "$src" farmbot "checked-out branch"; then
            status OK "$kind" "built from checked-out ${GITHUB_REF_NAME:-HEAD} ($(git -C "$GITHUB_WORKSPACE" rev-parse --short HEAD))"
          else
            status "$( [ "$kind" = auto ] && echo UNAVAILABLE || echo FATAL )" "$kind" \
              "build of checked-out branch failed, see $ROLE-build.log"
          fi
        elif [ "$SPEC" = self ]; then
          status FATAL explicit "checked-out branch has no buildable Fabric project (gradlew + fabric.mod.json)"
        else
          # auto: fall back to the FarmBot development branch
          ref="${E2E_FARMBOT_FALLBACK_REF:-feature/core}"
          src="$E2E_WORK/farmbot-src"
          if fetch_ref_tree "https://x-access-token:${GH_TOKEN}@github.com/${GITHUB_REPOSITORY}.git" "$ref" "$src"; then
            if ! has_fabric_project "$src"; then
              status UNAVAILABLE auto "$ref has no buildable Fabric project yet"
            elif build_and_pick "$src" farmbot "$ref"; then
              status OK auto "built from $ref ($(cat "$src/.e2e-sha"))"
            else
              status UNAVAILABLE auto "build of $ref ($(cat "$src/.e2e-sha")) failed, see $ROLE-build.log"
            fi
          else
            status UNAVAILABLE auto "branch $ref not found"
          fi
        fi ;;
      *)
        src="$E2E_WORK/farmbot-src"
        if ! fetch_ref_tree "https://x-access-token:${GH_TOKEN}@github.com/${GITHUB_REPOSITORY}.git" "$SPEC" "$src"; then
          status FATAL explicit "git ref $SPEC not found in ${GITHUB_REPOSITORY}"
        elif build_and_pick "$src" farmbot "$SPEC"; then
          status OK explicit "built from $SPEC ($(cat "$src/.e2e-sha"))"
        else
          status FATAL explicit "build of $SPEC ($(cat "$src/.e2e-sha")) failed, see $ROLE-build.log"
        fi ;;
    esac
    ;;

  baritone)
    auth=""
    [ -n "${BARITONE_TOKEN:-}" ] && auth="x-access-token:${BARITONE_TOKEN}@"
    burl="https://${auth}github.com/${BARITONE_REPO}.git"
    case "$SPEC" in
      none|"") status UNAVAILABLE explicit "disabled (baritone=none)" ;;
      http://*|https://*)
        if download "$SPEC" "$JAR"; then status OK explicit "downloaded $SPEC"
        else status FATAL explicit "download failed: $SPEC"; fi ;;
      *.jar)
        if [ -f "$GITHUB_WORKSPACE/$SPEC" ]; then cp "$GITHUB_WORKSPACE/$SPEC" "$JAR"; status OK explicit "repo file $SPEC"
        else status FATAL explicit "jar $SPEC not found in the checkout"; fi ;;
      git:*)
        ref="${SPEC#git:}"; src="$E2E_WORK/baritone-src"
        if ! fetch_ref_tree "$burl" "$ref" "$src"; then
          status FATAL explicit "cannot fetch $ref of $BARITONE_REPO (private repo? set the BARITONE_TOKEN secret)"
        elif ! gradle_build "$src"; then
          tail -n 40 "$E2E_OUT/$ROLE-build.log"
          status FATAL explicit "baritone build of $ref failed, see $ROLE-build.log"
        else
          j="$(ls "$src"/fabric/build/libs/baritone-api-fabric-*.jar "$src"/fabric/build/libs/baritone-unoptimized-fabric-*.jar \
               "$src"/dist/baritone-api-fabric-*.jar 2>/dev/null | grep -v -e sources -e '\-dev' | head -n1)"
          if [ -n "$j" ]; then cp "$j" "$JAR"; status OK explicit "built $(basename "$j") from $ref ($(cat "$src/.e2e-sha"))"
          else status FATAL explicit "baritone build of $ref produced no fabric jar"; fi
        fi ;;
      auto)
        # 1) a jar committed for the E2E run
        # 1) a jar committed for the E2E run, 2) libs/runtime (the runtime jar on main), 3) the full-mod 'api'
        # build in libs/ (unobfuscated API). e2e.py rejects jars whose API is obfuscated ('standalone' builds).
        j="$(ls "$GITHUB_WORKSPACE"/ci/e2e/jars/baritone*.jar 2>/dev/null | head -n1)"
        [ -z "$j" ] && j="$(ls "$GITHUB_WORKSPACE"/libs/runtime/baritone*.jar 2>/dev/null | head -n1)"
        if [ -z "$j" ] && unzip -l "$GITHUB_WORKSPACE/libs/baritone-api-fabric.jar" 2>/dev/null | grep -q ' baritone/Baritone.class$' \
           && unzip -l "$GITHUB_WORKSPACE/libs/baritone-api-fabric.jar" | grep -q ' fabric.mod.json$'; then
          j="$GITHUB_WORKSPACE/libs/baritone-api-fabric.jar"
        fi
        if [ -n "$j" ]; then
          cp "$j" "$JAR"; status OK auto "repo file ${j#$GITHUB_WORKSPACE/}"
        else
          # 2) the jars the port's CI publishes to its ci-logs-<branch> branch
          logs_branch="ci-logs-${BARITONE_BRANCH//\//-}"
          g="$E2E_WORK/baritone-logs"; rm -rf "$g"; git init -q "$g"
          if git -C "$g" fetch -q --depth=1 "$burl" "$logs_branch" 2>/dev/null; then
            git -C "$g" checkout -q FETCH_HEAD
            echo "baritone $logs_branch: commit $(cat "$g/commit.txt" 2>/dev/null) result $(cat "$g/result.txt" 2>/dev/null)"
            ls -la "$g/jars" 2>/dev/null
            j=""
            for pat in "baritone-api-fabric-${MC}*.jar" "baritone-unoptimized-fabric-${MC}*.jar" "baritone-fabric-${MC}*.jar"; do
              j="$(ls "$g"/jars/$pat 2>/dev/null | grep -v -e '\-dev' -e sources | head -n1)"
              [ -n "$j" ] && break
            done
            if [ -n "$j" ]; then
              cp "$j" "$JAR"
              status OK auto "$(basename "$j") from $BARITONE_REPO@$logs_branch (port commit $(cut -c1-10 "$g/commit.txt" 2>/dev/null), build $(cat "$g/result.txt" 2>/dev/null))"
            else
              status UNAVAILABLE auto "$BARITONE_REPO@$logs_branch has no ${MC} fabric jar yet"
            fi
          else
            if [ -z "${BARITONE_TOKEN:-}" ]; then
              status UNAVAILABLE auto "cannot read $BARITONE_REPO@$logs_branch (private repo: set the BARITONE_TOKEN secret, or pass baritone=<url|path>)"
            else
              status UNAVAILABLE auto "$BARITONE_REPO has no $logs_branch branch yet (port not built)"
            fi
          fi
        fi ;;
      *) status FATAL explicit "unsupported baritone spec '$SPEC' (auto|none|git:<ref>|<url>|<path>.jar)" ;;
    esac
    ;;
  *) echo "unknown role $ROLE"; status FATAL explicit "unknown role $ROLE" ;;
esac

if [ -f "$JAR" ] && [ -f "$STATUS" ] && grep -q '^OK|' "$STATUS"; then
  sha256sum "$JAR"
  $PY inspect "$JAR" || true
fi
exit 0
