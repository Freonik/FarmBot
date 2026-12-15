#!/usr/bin/env bash
# Diagnostics for the 26.x graphics stack, written to $E2E_OUT/diag (best effort, never fails).
# Dumps the renderpearl backend classes and the option class holding preferredGraphicsBackend,
# the graphics-related strings of the client jar, and what the runner's Mesa / Vulkan offer.
set -uo pipefail
: "${E2E_OUT:?}" "${E2E_MC:?}"
D="$E2E_OUT/diag"; mkdir -p "$D"
MCDIR="$HOME/.minecraft"
X="$(mktemp -d)"

CLIENT_JAR="$(find "$MCDIR/versions" -name "$E2E_MC.jar" 2>/dev/null | head -n1)"
[ -z "$CLIENT_JAR" ] && CLIENT_JAR="$(find "$MCDIR" -path '*versions*' -name "*$E2E_MC*.jar" 2>/dev/null | head -n1)"
find "$MCDIR/versions" -maxdepth 2 > "$D/versions-tree.txt" 2>&1
echo "client jar: $CLIENT_JAR" > "$D/info.txt"
find "$MCDIR/libraries" -iname '*renderpearl*.jar' -o -iname '*blaze3d*.jar' -o -iname 'lwjgl-sdl*.jar' \
  -o -iname 'lwjgl-vulkan*.jar' -o -iname 'lwjgl-opengl*.jar' | sort >> "$D/info.txt"

CP="$CLIENT_JAR"
for j in $(find "$MCDIR/libraries" -name '*.jar' | sort); do CP="$CP:$j"; done

dump_matching() { # jar pattern outfile-prefix
  local jar="$1" pat="$2" pre="$3" dir="$X/$(basename "$jar")"
  mkdir -p "$dir"; unzip -q -o "$jar" '*.class' -d "$dir" 2>/dev/null
  grep -rlaE "$pat" "$dir" --include='*.class' | sed "s#^$dir/##; s#\.class\$##; s#/#.#g" | sort -u | head -n 40 \
    | while read -r c; do
        echo "== $c" >> "$D/$pre-classes.txt"
        javap -cp "$CP" -p -c -constants "$c" > "$D/$pre-$c.javap.txt" 2>&1
      done
}

[ -n "$CLIENT_JAR" ] && dump_matching "$CLIENT_JAR" 'preferredGraphicsBackend|Skipping CPU device|No supported graphics backend' client
for c in com.mojang.blaze3d.platform.InputConstants net.minecraft.client.KeyMapping; do
  javap -cp "$CP" -p -c -constants "$c" > "$D/class-$c.javap.txt" 2>&1
done
# what makes a position a "village" for raids (S22): ServerLevel.isVillage / PoiManager.sectionsToVillage
{ javap -cp "$CP" -p -c -constants net.minecraft.server.level.ServerLevel | awk '/isVillage|sectionsToVillage/{p=1} p{print} /^$/{p=0}'
  echo "== PoiManager"; javap -cp "$CP" -p -c -constants net.minecraft.world.entity.ai.village.poi.PoiManager | awk '/sectionsToVillage|isVillage|VILLAGE/{p=1} p{print} /^$/{p=0}'
  echo "== PoiTypeTags"; javap -cp "$CP" -p -c -constants net.minecraft.tags.PoiTypeTags
  echo "== Raids"; javap -cp "$CP" -p -c -constants net.minecraft.world.entity.raid.Raids | awk '/createOrExtendRaid|isVillage/{p=1} p{print} /^$/{p=0}'
  echo "== poi_type tags in the client jar"; unzip -p "$CLIENT_JAR" 'data/minecraft/tags/point_of_interest_type/*.json' 2>/dev/null
} > "$D/village-raid.javap.txt" 2>&1
for j in $(find "$MCDIR/libraries" -iname '*renderpearl*.jar' -o -iname '*blaze3d*.jar' | grep -v natives); do
  dump_matching "$j" 'Skipping CPU device|Couldn.t find|BackendCreationException|PHYSICAL_DEVICE_TYPE|getProperty|getenv' "lib-$(basename "$j" .jar)"
done
# string constants of the renderpearl/blaze3d libraries (system properties, env vars, hints)
for j in $(find "$MCDIR/libraries" -iname '*renderpearl*.jar' -o -iname '*blaze3d*.jar' | grep -v natives); do
  unzip -p "$j" '*.class' 2>/dev/null | strings -n 6 | grep -iE 'renderpearl\.|blaze3d\.|vulkan|opengl|sdl_|cpu|software|backend' \
    | sort -u > "$D/strings-$(basename "$j" .jar).txt"
done
# SDL natives: which video drivers are compiled in
for j in $(find "$MCDIR/libraries" -name 'lwjgl-sdl-*natives-linux.jar'); do
  unzip -p "$j" '*.so' 2>/dev/null | strings -n 5 | grep -iE '^(offscreen|dummy|evdev|x11|wayland|kmsdrm)$|SDL_VIDEO_|FORCE_EGL|offscreen' \
    | sort -u > "$D/sdl-strings.txt"
done
{ echo "== vulkaninfo --summary"; vulkaninfo --summary 2>&1 | head -60
  echo "== eglinfo"; eglinfo -B 2>&1 | head -80
  echo "== glxinfo under Xvfb"; xvfb-run -a -s "-screen 0 1280x720x24 +extension GLX +render" glxinfo -B 2>&1 | head -40
  echo "== glxinfo -v visuals under Xvfb"; xvfb-run -a -s "-screen 0 1280x720x24 +extension GLX +render" glxinfo -v 2>&1 | grep -iE "visual|fbconfig|srgb" | head -40
  echo "== vulkaninfo under Xvfb"; xvfb-run -a vulkaninfo --summary 2>&1 | head -40 ; } > "$D/host-graphics.txt" 2>&1
rm -rf "$X"
ls -la "$D"
exit 0
