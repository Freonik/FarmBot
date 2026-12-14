- `baritone-api-fabric.jar`: Baritone API (LGPL-3.0) for Minecraft 26.4, compile-only dependency.
- `runtime/baritone-api-fabric-26.4.jar` (= `baritone-api-fabric-26.4-SNAPSHOT.jar`): full Baritone mod for 26.4 with the
  readable API (mod id `baritone-meteor`), used by the E2E tests and installed by the player next to FarmBot. Do not use
  the standalone jar: its API is obfuscated.
Both are built from Freonik/baritone-26.4 (branch port/26.4 @ 22413d3).
