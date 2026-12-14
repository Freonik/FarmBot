# FarmBot in-game E2E tests

Workflow: `.github/workflows/e2e.yml` (name **E2E**). It runs a real vanilla dedicated server and a
real Fabric client (launched by [HeadlessMc](https://github.com/headlesshq/headlessmc)), connects the
client to the server as `FarmBotTest`, drives FarmBot through the server console and checks the
results in the server and client logs.

## How to run

- **Automatically**: every push to `ci/**` and `main`.
- **Manually**: Actions -> E2E -> *Run workflow* (pick the branch whose harness you want; the FarmBot
  jar can come from any other ref, see inputs). With `gh`:
  `gh workflow run E2E --ref ci/e2e -f farmbot=feature/core -f baritone=auto`
- Results: the job summary, and the branch **`e2e-logs-<branch>`** (`/` replaced by `-`), force-pushed
  on every run:

  | file | content |
  |---|---|
  | `summary.txt` | one line per scenario: PASS / FAIL / SKIPPED + reason, mods used, render mode |
  | `results.json` | the same, machine readable |
  | `steps.log` | every step, every RCON command and its output |
  | `server-console.log`, `server/logs/latest.log`, `server/crash-reports/` | dedicated server |
  | `client-attempt<N>-<mode>.log` | full stdout of HeadlessMc + the game (this is the log that is asserted on) |
  | `client/logs/latest.log`, `client/crash-reports/`, `client/options.txt` | the game directory after the run |
  | `client-attempt<N>-<mode>/` | game directory of a failed launch attempt |
  | `scenario-logs/<id>.client.log` | the client log lines written during that scenario |
  | `screenshots/` | PNGs of the Xvfb screen (only when the xvfb render mode was used) |
  | `setup.log`, `resolve-<role>.log`, `<role>-build.log`, `mods.txt` | preparation, jar resolution, builds |

  ```
  git fetch --depth=1 origin +refs/heads/e2e-logs-ci-e2e:refs/remotes/origin/e2e-logs-ci-e2e
  git archive origin/e2e-logs-ci-e2e | tar -x -C /tmp/e2e
  ```

The job fails when any scenario (or a pre-condition: server start, client join, an explicitly
requested jar) FAILs. SKIPPED does not fail the job.

## Inputs

Each input falls back to a repository variable (Settings -> Variables -> Actions), then to the default,
so push-triggered runs can be configured without editing the workflow.

| input | variable | default | meaning |
|---|---|---|---|
| `farmbot` | `E2E_FARMBOT` | `feature/core` | `<git ref>` (default `feature/core`; `main` later). `auto`: build the checked-out branch if it is a Fabric project, else build `feature/core`; a failing build in auto mode only SKIPs FarmBot scenarios. `self`: build the checked-out branch. `<git ref>` (e.g. `feature/core`, `main`, a sha): build that ref of this repo. `<https url>`: download. `<path>.jar`: a jar in the checkout. `none`. Explicit sources that fail make the run FAIL. |
| `baritone` | `E2E_BARITONE` | `auto` | `auto`: `ci/e2e/jars/baritone*.jar` if committed, else `libs/baritone-api-fabric.jar` if it is the full mod (it is on main since 8627b66: id `baritone-meteor`, unobfuscated API), else `libs/runtime/baritone*.jar`, else the newest `jars/baritone-api-fabric-<mc>*.jar` (then `-unoptimized-`, plain) from branch `ci-logs-port-26.4` of `Freonik/baritone-26.4` (published by the port's CI). `git:<ref>`: build that ref of the port. `<https url>`, `<path>.jar`, `none`. |
| `scenarios` | `E2E_SCENARIOS` | `all` | comma separated ids, e.g. `S1,S3`. S0 always runs. |
| `render` | `E2E_RENDER` | `auto` | `auto` = try `xvfb-egl`, `offscreen`, `xvfb`, `headless` in this order until the client joins; or a comma list of those. |
| `mc_version`, `fabric_loader`, `fabric_api`, `hmc_version` | `E2E_MC`, `E2E_FABRIC_LOADER`, `E2E_FABRIC_API`, `E2E_HMC` | 26.4, 0.20.1, 0.169.4+26.4, 3.0.0-RC9 | versions |

Secret **`BARITONE_TOKEN`** (optional): `Freonik/baritone-26.4` is private, and the workflow's
`GITHUB_TOKEN` cannot read other repositories. Add a fine-grained PAT with *Contents: read* on that
repository as secret `BARITONE_TOKEN`, or pass a jar URL/path via `baritone`. Without either, Baritone
scenarios are SKIPPED.

Jar safety rules (in `e2e.py stage_mods`):
- every jar must contain a readable `fabric.mod.json`;
- a jar whose `depends.minecraft` does not mention the target version is not staged (SKIPPED for
  auto-resolved jars, FAIL for explicit ones) - a 26.3 Baritone is never loaded into a 26.4 client;
- a jar whose non-platform dependency is not staged (e.g. FarmBot without Baritone) is not staged, so
  S0 still tests the rest instead of crashing on a missing dependency.

`capabilities` = the roles that got staged (`fabric-api`, `baritone`, `farmbot`). A scenario whose
`requires` are not all staged is SKIPPED with the reason.

## Scenarios (`ci/e2e/scenarios.json`)

| id | requires | what | pass condition |
|---|---|---|---|
| S0 smoke | - | client boots with all staged mods, joins, stays 30 s | joined as `FarmBotTest`; `Loading Minecraft <mc> with Fabric Loader <loader>`; every staged mod id in Fabric's mod list; still in `list` after 30 s, no `lost connection`/`left the game`; **no mixin problem lines** (`FAILED during APPLY`, `was not applied`, `Mixin apply ... failed`, `InvalidInjectionException`, `@Mixin target ... was not found`, ...); no crash/linkage lines (`NoSuchMethodError`, `NoClassDefFoundError`, crash report, ...) and no crash-report file; with Baritone staged: `Baritone world data dir:` logged (Baritone's world-join hooks ran) |
| S1 mining | farmbot, baritone | 3 diamond_ore next to the bot (1 and 2 blocks deep), diamond pickaxe, `!fb mine diamond_ore 2` | `FARMBOT_EVENT TASK_STARTED`, `FARMBOT_EVENT TASK_DONE`, `clear FarmBotTest minecraft:diamond 0` finds >= 2 |
| S2 wood | farmbot, baritone | 2 oak trees + 1 log column, iron axe, `!fb wood 4` | TASK_STARTED, TASK_DONE, >= 4 `#minecraft:logs` in inventory |
| S3 eat | farmbot | difficulty easy, 8 bread, Hunger 255 for 30 s | `FARMBOT_EVENT ATE`, <= 7 bread left |
| S4 combat | farmbot, baritone | difficulty easy, iron sword + chestplate, persistent fire-resistant zombie 5 blocks away | `FARMBOT_EVENT ATTACKED`, zombie gone (`execute if entity` -> `Test failed`), no `DIED` |
| S5 deposit | farmbot, baritone | `!fb sethome`, chest 3 blocks from home, logs/wheat/cobblestone, bot moved away, `!fb deposit` | `FARMBOT_EVENT DEPOSITED`, `data get block <chest> Items` lists an item |
| LOG | - | after all scenarios | the whole client log has no mixin/crash lines |

Every scenario except S0 starts with `defaults.setup`: survival mode, empty inventory, cleared effects,
the scenario's difficulty, all non-player entities killed, a fresh 25x25 arena (dirt/grass floor, air
above) at the origin `0 -60 0` (force-loaded), bot teleported to the origin, full health and food. In
every await step the lines `FARMBOT_EVENT TASK_FAILED` and `FARMBOT_EVENT DIED` fail the scenario
immediately (`defaults.fail_on`). After a scenario `!fb stop` is sent (`defaults.teardown`).

FarmBot receives its commands from the server console: `say !fb <cmd>` is written to the server's
stdin (so the sender is `Server`, not `Rcon`). `ci/e2e/farmbot-config.json` is written to
`<game>/config/farmbot.json` before launch (`allowConsole: true`).

## Adding a scenario

Append an object to `scenarios` in `ci/e2e/scenarios.json`:

```json
{
  "id": "S6", "name": "farm wheat", "requires": ["farmbot", "baritone"],
  "difficulty": "peaceful", "timeout": 240,
  "steps": [
    {"rcon": "fill ${X+2} ${Y-1} ${Z+2} ${X+4} ${Y-1} ${Z+4} minecraft:farmland"},
    {"rcon": "fill ${X+2} ${Y} ${Z+2} ${X+4} ${Y} ${Z+4} minecraft:wheat[age=7]"},
    {"chat": "farm wheat"},
    {"await_log": "FARMBOT_EVENT TASK_DONE", "timeout": 200},
    {"rcon": "clear ${BOT} minecraft:wheat 0", "count": "Found (?P<n>\\d+) matching", "min": 5, "until": 10}
  ]
}
```

Variables: `${BOT}` (joined name), `${X}` `${Y}` `${Z}` (scenario `origin`, default `0 -60 0`, the
bot's feet), offsets like `${X+3}` / `${Y-2}`, `${DIFFICULTY}`.

Scenario keys: `id`, `name`, `requires` (subset of `farmbot`, `baritone`, `fabric-api`), `difficulty`,
`origin`, `timeout` (whole scenario, seconds), `setup`/`teardown` (false to skip the defaults),
`continue_on_failure` (run all steps and report every failure, used by S0).

Steps (any step may carry `"requires": [roles]`; it is skipped when a role is not staged):

| step | meaning |
|---|---|
| `{"rcon": cmd}` | run a command via RCON; optional `expect` / `expect_not` (regex on the output), `count` (regex with a group `n`) + `min` / `max`, `until` (seconds to keep retrying every `interval`=2 s), `optional: true` |
| `{"console": cmd}` | write a command to the server's stdin (no output) |
| `{"chat": "mine x 2"}` | FarmBot command via `defaults.chat_template` (`say !fb {cmd}`); per-step `template` (e.g. `"tell {bot} !fb {cmd}"`) |
| `{"await_log": regex, "timeout": s}` | wait for a client log line written since the scenario started (`"from": "begin"`: anywhere in the log); `fail_on` overrides `defaults.fail_on` |
| `{"forbid_log": regex}` | fail if such a client log line was written since the scenario started |
| `{"wait": s}` | sleep (fails if the client process dies) |
| `{"check": name}` | built-ins: `username`, `loader_version`, `mods_loaded`, `connected`, `mixin_clean`, `no_crash` |
| `{"screenshot": name}` | PNG of the Xvfb display into `screenshots/` (xvfb mode only) |

Useful RCON outputs: `clear <p> <item> 0` -> `Found N matching item(s) on player ...` (counts without
removing); `execute if entity <sel>` -> `Test passed, count: N` / `Test failed`;
`data get block x y z Items`; `data get entity <p> Health`.

## Running the harness by hand

`ci/e2e/setup.sh` (downloads), `ci/e2e/resolve.sh <role> <spec>` (jars), then

```
python3 -I ci/e2e/e2e.py run --out /tmp/e2e-out --work /tmp/e2e-work --game-dir /tmp/e2e-work/game \
  --candidates /tmp/e2e-work/candidates --server-jar /tmp/e2e-work/server.jar \
  --hmc-jar /tmp/e2e-work/headlessmc.jar --render auto --only all --echo
```

`--server-cmd` / `--client-cmd` take a JSON argv to replace the real processes (used to test the
harness itself with fakes). `e2e.py inspect <jar>` prints a jar's fabric.mod.json facts.

Before the main run (when FarmBot is staged), the workflow runs a **baseline smoke** (S0 + log scan with Fabric API + Baritone,
FarmBot excluded, output in `baseline/`). It does not decide the job result, but tells at a glance
whether a failure comes from FarmBot or from the environment / Baritone.

## Headless client notes (Minecraft 26.4)

What was observed on `ubuntu-latest` (Mesa 26.2, llvmpipe/lavapipe) with HeadlessMc 3.0.0-RC9:

| mode | how | result on 26.4 |
|---|---|---|
| `headless` | `launch --headless` (HeadlessMc LWJGL no-render patch) | **fails**: renderpearl reports `No supported graphics backend was found` (Vulkan and OpenGL "not supported"); RC9 does not cover the 26.4 backend probe |
| `xvfb` | Xvfb `:99` + SDL x11 + GLX | **fails**: `Failed to create window for OpenGL context: Couldn't find matching GLX visual` |
| `xvfb-egl` | Xvfb + `SDL_VIDEO_DRIVER=x11 SDL_VIDEO_FORCE_EGL=1` + `LIBGL_ALWAYS_SOFTWARE=1 GALLIUM_DRIVER=llvmpipe` | **works**: `Using graphics backend OpenGL ... 4.6 (Core Profile) Mesa`, `Created window using SDL video driver: x11` |
| `offscreen` | `SDL_VIDEO_DRIVER=offscreen EGL_PLATFORM=surfaceless` (Xvfb still runs) | **works** (OpenGL via EGL pbuffer, no window system) |

Vulkan is never usable on the runner: renderpearl logs `Skipping CPU device: llvmpipe` and rejects
lavapipe (`No Vulkan capable devices`), then falls back to OpenGL by itself, so no options.txt
change (`preferredGraphicsBackend`) is needed. Xvfb is also needed in `offscreen` mode because
HeadlessMc forces its no-render patch onto offline accounts unless it sees an Xvfb process
(`-Dhmc.xvfb.check=true`). Launch command (built by `e2e.py client_cmd`):

```
java -Dhmc.jline.enabled=false -Dhmc.files.location=$HMC_FILES_LOCATION -Dhmc.xvfb.check=true \
  -jar headlessmc.jar launch --offline --resolution 1280x720 --server 127.0.0.1:25565 \
  --jvm "-Xmx3G -Xms1G -Djava.awt.headless=true" fabric 26.4 0.20.1
```

with `config.properties` from `setup.sh` (game dir `/tmp/e2e-work/game`, `hmc.assets.dummy=true`,
Java from `JAVA_HOME`). The offline account `FarmBotTest` is created by `login -p offline` with the
answers fed one line at a time. A launch attempt is abandoned at once (next mode) on
`No supported graphics backend`, `Failed to create window`, a crash report, or when the server logs
`<name> lost connection: ...` during the join wait.

26.4 server log formats: `System chat: FarmBotTest joined the game`, `FarmBotTest lost connection: ...`.
Game rules only accept the new ids (`minecraft:advance_time`, `minecraft:spawn_mobs`, ...).
The dedicated server needs `white-list=false` (otherwise `You are not white-listed on this server!`).

## Status

First full green run: ci/e2e fe2665c against FarmBot feature/core 357c532 and
`libs/runtime/baritone-api-fabric-26.4.jar` (render mode `xvfb-egl`): baseline S0 PASS, and
S0, S1, S2, S3, S4, S5 and LOG all PASS. The whole job takes about 8 minutes.
