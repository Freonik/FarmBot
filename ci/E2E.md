# FarmBot in-game E2E tests

Workflow: `.github/workflows/e2e.yml` (name **E2E**). It runs a real vanilla dedicated server and a
real Fabric client (launched by [HeadlessMc](https://github.com/headlesshq/headlessmc)), connects the
client to the server as `FarmBotTest`, drives FarmBot through the server console and checks the
results in the server and client logs.

## Parallel shards

The workflow has three stages:

1. **prepare**: resolves Fabric API and Baritone, builds FarmBot **once** (Gradle cache, 429 back-off),
   and plans the shards (`e2e.py plan --only <scenarios>`). Jars, status files, build logs and
   `plan.json` go to the artifact `e2e-candidates`.
2. **shard** (matrix, in parallel, `fail-fast: false`): each shard is a runner with its own server
   and bot client, plus the owner client only in shards that need it. It runs **S0 + its scenarios +
   LOG**, so the smoke, mixin, crash and whole-run privacy checks hold on every client. `~/.minecraft`
   and the HeadlessMc/server jars are cached (`actions/cache`), so a warm shard needs no Mojang
   downloads. Each shard uploads its output as artifact `e2e-shard-<name>`.
3. **aggregate**: merges all `results.json` into one `summary.txt` / `results.json` and gives the
   overall PASS/FAIL. A shard without results counts as FAIL. It publishes everything to
   `e2e-logs-<branch>` (`shards/<name>/...`, `prepare/...`); it is the only job that pushes.

Shard layout (`"shard"` field of each scenario in scenarios.json; new scenarios without one go to
`misc`). Times are scenario durations from the single-job run:

| shard | scenarios | approx. scenario time |
|---|---|---|
| owner | S7, S8, S15, S17 (owner client) | ~3.5 min |
| farm | S9, S10, S11 | ~2 min |
| mine | S1, S13, S16 | ~1.7 min |
| craft | S18, S18b, S19 | phase 3 |
| protect | H1, S24, S24b |
| raid | S22 |
| raid2 | S22b | phase 4, ~3-5 min (one full easy raid) |
| mobfarm | S23, S23b, S23c | phase 4 |
| mobfarm2 | S23d, S23e | phase 4 |
| xp | S20, S20b, S21 | phase 3 |
| tools | S12, S14, S14b | ~1-5 min (S12 explores for up to 240 s when it finds no webs) |
| basic | S2, S3, S4, S5, S6 | ~1.3 min |
| baseline | S0 without FarmBot (+ graphics diagnostics) | ~0.5 min |

Plus about 30 s of S0 in every shard. Robustness: the Xvfb/Mesa .debs are cached (`actions/cache`) and installed offline when
possible; the networked apt install is bounded (150/240 s per
attempt, 3 attempts, after an apt mirror hung one shard for 30+ min), and each scenario has a watchdog
(timeout + 120 s) that dumps Python stacks to `watchdog-stacks.txt` and kills the game processes, so
a hung JVM can never keep a shard from writing its results. Wall time: single job ~30 min for the phase 2 suite, sharded
~7 min (prepare ~1 min, the slowest shard `owner` ~6 min, aggregate ~10 s) with warm caches. `scenarios=S3,S7` runs only the shards holding those
scenarios (here `basic` and `owner`), plus `baseline`. Whole-run checks live in
`defaults.final_checks` and run in each shard's LOG step: no public chat by the bot, replies only to
console/Freonik, and no `/msg` to an absent owner (gated on `farmbot-has:MSG_IGNORED`).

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
| `farmbot` | `E2E_FARMBOT` | empty = the branch default, set in one place: `env.E2E_FARMBOT` in e2e.yml (`self` on main) | `<git ref>` (default `feature/core`; `main` later). `auto`: build the checked-out branch if it is a Fabric project, else build `feature/core`; a failing build in auto mode only SKIPs FarmBot scenarios. `self`: build the checked-out branch. `<git ref>` (e.g. `feature/core`, `main`, a sha): build that ref of this repo. `<https url>`: download. `<path>.jar`: a jar in the checkout. `none`. Explicit sources that fail make the run FAIL. |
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
| S0 smoke | - | client boots with all staged mods, joins, stays 30 s | joined as `FarmBotTest`; `Loading Minecraft <mc> with Fabric Loader <loader>`; every staged mod id in Fabric's mod list; still in `list` after 30 s, no `lost connection`/`left the game`; **no mixin problem lines** (`FAILED during APPLY`, `was not applied`, optional-mixin warnings such as `failed injection check` and any WARN/ERROR line naming `farmbot.mixins.json`, `Mixin apply ... failed`, `InvalidInjectionException`, `@Mixin target ... was not found`, ...); no crash/linkage lines (`NoSuchMethodError`, `NoClassDefFoundError`, crash report, ...) and no crash-report file; with Baritone staged: `Baritone world data dir:` logged (Baritone's world-join hooks ran); with a FarmBot that has the protection mixin (a `mixin/*GameMode*` class in the jar; the event name is built at runtime, so it cannot be found as a string constant): `FARMBOT_EVENT PROTECT_MIXIN_ACTIVE` (the optional protection mixin really applied) and never `PROTECT_MIXIN_MISSING` |
| S1 mining | farmbot, baritone | 3 diamond_ore next to the bot (1 and 2 blocks deep), diamond pickaxe, `!fb mine diamond_ore 2` | `FARMBOT_EVENT TASK_STARTED`, `FARMBOT_EVENT TASK_DONE`, `clear FarmBotTest minecraft:diamond 0` finds >= 2 |
| S2 wood | farmbot, baritone | 2 oak trees + 1 log column, iron axe, `!fb wood 4` | TASK_STARTED, TASK_DONE, >= 4 `#minecraft:logs` in inventory |
| S3 eat | farmbot | difficulty easy, 8 bread, Hunger 255 for 30 s | `FARMBOT_EVENT ATE`, <= 7 bread left |
| S4 combat | farmbot, baritone | difficulty easy, iron sword + chestplate, persistent fire-resistant zombie 5 blocks away | `FARMBOT_EVENT ATTACKED`, zombie gone (`execute if entity` -> `Test failed`), no `DIED` |
| S5 deposit | farmbot, baritone | `!fb sethome`, chest 3 blocks from home, logs/wheat/cobblestone, bot moved away, `!fb deposit` | `FARMBOT_EVENT DEPOSITED`, `data get block <chest> Items` lists an item |
| S7 tpa | farmbot, `farmbot-has:TPA_ACCEPTED`, `owner-client` (Freonik online) | `tellraw` TPA offers `<name> ti poslal žádost o teleport! [✔] [✘]` (✔ = run_command): from Hacker, the spoof `Mallory » Freonik ti poslal ...`, a name split into coloured components `Freon`+`ik`, then the real one from Freonik | refused ones: no TPA_ACCEPTED and no command for 10 s each; Freonik: `FARMBOT_EVENT TPA_ACCEPTED`, the server's echo `tpaccept Freonik<--[HERE]` (vanilla has no /tpaccept, so it answers `Unknown or incomplete command` and echoes the exact command it received), and no `No player was found` |
| S8 trade | farmbot, `farmbot-has:TRADE_ACCEPTED`, `owner-client` (Freonik online) | `Obchodování » Hráč <name> chce s vámi obchodovat.` + `[Přijmout \| Odmítnout]` (Přijmout = `/trade accept <name>`): Hacker, a `Mallory » ` prefixed spoof naming Freonik, then Freonik | same as S7 with TRADE_ACCEPTED and the echo `trade accept Freonik<--[HERE]` |
| S15 offer race + named accept | farmbot, `farmbot-has:TPA_ACCEPTED`, `farmbot-has:TRADE_ACCEPTED`, `owner-client` (Freonik online) | Freonik's TPA offer immediately followed by Hacker's (two console lines, a few ms apart); then offers whose buttons carry a bare `/tpaccept` and `/trade accept` | race: `OUTGOING_BLOCKED ... reason=race` and nothing accepted; named accept: TPA_ACCEPTED / TRADE_ACCEPTED with the server echo `tpaccept Freonik<--[HERE]` / `trade accept Freonik<--[HERE]` |
| S9 swim | farmbot, baritone | home on the far side of a 12 wide, 2 deep water channel that spans 61 blocks (no way around), `!fb sethome`, bot moved back, `!fb home` | bot sampled inside the channel's water volume (swimming), then inside the home area |
| S10 farm | farmbot, baritone, `farmbot-has:FARMED` | 5x5 hydrated farmland with wheat age 7, seeds, `!fb setfield 3` at its centre, `!fb farm 1` | FARMED, TASK_DONE, wheat in inventory, 25/25 cells still farmland (nothing trampled), 25/25 cells wheat again (replanted) |
| S11 animals | farmbot, baritone, `farmbot-has:BRED`, `farmbot-has:KILLED` | fenced 9x9 pen, `!fb setpen 4` at its centre, wheat + sword; 4 adult cows, `!fb animals cow`; then 6 adults + 2 babies, `!fb animals cow` | part 1: BRED, no KILLED, 4 adults; part 2: exactly 2 KILLED, 4 adults and both babies alive |
| S12 webs | farmbot, baritone, `farmbot-has:webs`, `farmbot-has:webExploreSeconds` | 4 cobwebs in a 1x2 stone tunnel, shears, `!fb webs 3` | TASK_STARTED, TASK_DONE, >= 3 cobweb items |
| S13 ore layer | farmbot, baritone, `farmbot-has:ORE_LAYER` | 9x9 stone pillar from y=-63 to y=40 (the flat surface is already at y=-60, so the pillar gives a surface above 0), bot on top, 3 diamond pickaxes, `!fb mine diamonds 1` | `FARMBOT_EVENT ORE_LAYER diamond y=<Y>` with Y < 0 (value in steps.log), bot's `Pos[1]` < 0 within 300 s, then `!fb stop` gives `TASK_FAILED ... reason=cancelled`. Same world, no restart: the pillar costs ~1 s to build and is removed afterwards |
| S14 tool guard | farmbot, baritone, `farmbot-has:TOOL_RETIRED` | only pickaxe = diamond pickaxe `[minecraft:damage=1549]` (12 uses left, threshold max(10, 5 %) = 78), stone with 5 coal ore, `!fb mine coal_ore 20` | TOOL_RETIRED, then TASK_FAILED or TASK_DONE (no DIED, no exception), the pickaxe is still in the inventory with damage still 1549 (never used) |
| S14b tool guard + spare | same | the worn diamond pickaxe + a fresh iron pickaxe, `!fb mine coal_ore 3` | TASK_DONE, >= 3 coal, diamond pickaxe still damage 1549, iron pickaxe used (damage > 0) |
| S16 cave mining | farmbot, baritone, `farmbot-has:CAVE_REGION` | 9x9 stone block from y -63 to 34 with a closed 5x4x5 air cave at y 12..15 (iron band = best Y 16 +- 16, no sky access); 3 iron ores exposed to the cave air, 3 fully enclosed elsewhere in the stone; bot starts on top of the block; `!fb mine iron 3 caves` | CAVE_REGION, `ORE_FOUND ... exposed=true` (never `exposed=false`), TASK_DONE, >= 3 raw_iron, the 3 enclosed ores still there (`execute if block`) - no x-ray in caves mode |
| S17 owner offline | farmbot, `farmbot-has:DROP_OWNER_OFFLINE` | owner client stopped; Freonik's TPA and trade offers | `MSG_IGNORED from=Freonik reason=owner_not_in_tab_list` (or `OUTGOING_BLOCKED ... reason=owner_offline`) for each, no TPA_/TRADE_ACCEPTED, no command echo, no `No player was found` |
| S18 craft | farmbot, `farmbot-has:CRAFT_DONE` | only 4 oak logs (away from home), `!fb craft wooden_pickaxe 1` | `CRAFT_DONE item=wooden_pickaxe`, TASK_DONE, no CRAFT_FAILED, wooden pickaxe and the picked-up crafting table in the inventory |
| S18b craft auto-replace | farmbot, baritone, `farmbot-has:CRAFT_AUTO_REPLACE`, `farmbot-has:TOOL_RETIRED` | home chest with 3 iron ingots + 2 sticks, 4 oak logs, worn diamond pickaxe as the only pickaxe, 7 diamond ores 13-16 blocks from home (diamond needs iron, so the replacement must be iron, not wood), `!fb mine diamond_ore 3` | TOOL_RETIRED, `CRAFT_AUTO_REPLACE tool=pickaxe minTier=iron`, `CRAFT_DONE item=iron_pickaxe ... auto=true`, `TASK_DONE mine diamond_ore` (an intermediate TASK_FAILED is allowed), >= 3 diamonds, an iron pickaxe, worn pickaxe untouched |
| S19 smelt | farmbot, baritone, `farmbot-has:SMELT_DONE` | furnace, blast furnace, smoker and an empty chest at home; 8 raw iron, 4 raw beef, 16 coal; `!fb smelt all` | SMELT_LOADED, SMELT_COLLECTED, SMELT_DONE, `DEPOSITED ... smelt=true`, TASK_DONE, no SMELT_STUCK/ABORTED/NO_FURNACE, iron ingots in the chest, cooked beef in the chest or the bot's inventory, all three furnaces `block data: []` |
| S20 xp ores | farmbot, baritone, `farmbot-has:XP_REACHED`, `farmbot-has:XP_ORES` | 48 placed coal/lapis/redstone ores (16 each, >= 48 XP at minimum drops), iron pickaxes, XP reset; `!fb xp 2 ores` | XP_STARTED, XP_ORES, `XpLevel` >= 2, XP_REACHED, TASK_DONE, no XP_REFUSED |
| S20b xp mobfarm | farmbot, baritone, `farmbot-has:XP_SPOT_SET`, `farmbot-has:XP_REACHED` | difficulty easy, `!fb setxpspot` (XP_SPOT_SET), sword, `!fb xp 1 mobfarm`, and only after XP_STARTED 5 NoAI fire-resistant zombies next to the spot (summoned earlier, Defend kills them first) | XP_STARTED, XP_AT_SPOT, `XpLevel` >= 1 (server side), XP_REACHED, TASK_DONE, no DIED/XP_REFUSED/XP_LEFT_SPOT (hits are not required to carry `xp=true`: XpGuard leaves hittable mobs to Defend) |
| S21 breeze (**allowed flaky, 1 retry**) | farmbot, baritone, `farmbot-has:BREEZE_DONE`, `farmbot-has:setbreeze` | closed 15x8x15 glass box (floor at ground level), full iron armor + diamond sword + shield + bread, 3 summoned persistent breezes plus a best-effort breeze `trial_spawner` (inline `normal_config`), `!fb setbreeze` (BREEZE_SPOT_SET), `!fb breeze 2` | BREEZE_STARTED, BREEZE_KILLED, `BREEZE_DONE ok=true rods=N` with N >= 2, TASK_DONE, >= 2 breeze rods, no DIED/BREEZE_DEATH; `BREEZE_DONE ok=false` fails at once with its reason |
| S23d mobfarm worn sword, no table in zone | farmbot, baritone, `farmbot-has:MOBFARM_DONE`, `farmbot-has:TOOL_RETIRED` | S23's farm (no mobs), the only weapon an iron sword with 10 uses left (`damage=240`), 8 oak logs in the inventory | MOBFARM_REFUSED / CRAFT_AUTO_REPLACE (or MOBFARM_STARTED), the craft outcome waited for (optional), no DIED, and the whole 49x7x49 zone (radius 24) block-for-block identical: no crafting table (or anything) placed in it |
| S23e mobfarm avoids a door | farmbot, baritone, `farmbot-has:MOBFARM_DONE` | S23's farm behind a 13-long, 2-high stone wall whose shortest crossing is a closed oak door; the bot starts on the far side | MOBFARM_STARTED/KILL/DONE, TASK_DONE (it walks around instead of giving up on refused door clicks), the arena identical and the door still closed |
| S24b protection idle + stop mid-raid (**allowed flaky, 1 retry**) | farmbot, baritone, `farmbot-has:DEBUG_BREAK`, a `mixin/*GameMode*` class | S22's village; `!fb setraidspot` with no task running, `debug break` inside the zone; then `!fb raid 1` and `!fb stop` after the first wave with raiders alive | idle: `DEBUG_BREAK ... result=blocked` + `*_PROTECT_BLOCKED`, block unchanged; after the stop (and 30 s more) the whole 25x7x25 arena incl. ring and hut is block-for-block identical (no digging toward raiders) |
| H1 harness self-test | - | S22's village built and a bed claimed, snapshot, compare, then one fence post removed | the snapshot compares equal, then the comparison fails and names the changed cells (`"expect_fail": true`) |
| S24 farm protection | farmbot, `farmbot-has:DEBUG_BREAK`, a `mixin/*GameMode*` class | FarmBot's test-only commands (bot client runs with `-Dfarmbot.e2e=true`): `!fb debug zone X Y Z 6 raid` only (a real raid spot's persistent 32-block zone would cover the control too); inside the zone `debug break` / `debug place` (cobblestone in hand), then the same 10 blocks away (control) | inside: `DEBUG_BREAK ... result=blocked`, `DEBUG_PLACE ... result=blocked`, RAID_PROTECT_BLOCKED, blocks unchanged (execute if block + zone snapshot); outside: `result=broken` / `result=placed` and the blocks really changed, no RAID_PROTECT_BLOCKED |
| S22 raid farm (**allowed flaky, 1 retry**) | farmbot, baritone, `farmbot-has:RAID_STARTED`, `farmbot-has:RAID_SPOT_SET` | the user's farm design: the bot hidden in a 1x1, 2-high stone cell next to a hopper; raiders land on the hopper at 1 HP from a closed 1-wide shaft (no line of sight from outside). A real raid runs (village of claimed POIs in a sealed glass hut, ominous bottle). Gear: full iron, shield, diamond sword with Sweeping Edge III, bread; `!fb setraidspot`, `!fb setraidkill <hopper x y z>`, `!fb raid 1`. Then (a) 3 pillagers in the same tick, (b) a whole wave of 13 (5 pillagers, 3 vindicators, 2 evokers, 3 witches) arriving over 2 s, (c) the raid's own wave raiders delivered onto the hopper at 1 HP every 2 s | RAID_DRINK, RAID_STARTED; (a) all dead <= 1.5 s, (b) all dead <= 3 s after the last arrival (death ranks of evokers/witches and max deaths per ~50 ms sample reported as INFO); >= 2 evokers and >= 16 kills credited to the bot; no DIED/RAID_LOST; RAID_WON optional (max 150 s); farm and hut block-for-block identical (the hopper's collected drops reset first) |
| S22b raid open arena (**informational**) | as S22 | the old open layout: a fence ring in the open around the bot | reported as `INFO` (pass or fail), never gating: a real farm never exposes the bot like that |
| S23 mobfarm | farmbot, baritone, `farmbot-has:MOBFARM_DONE`, `farmbot-has:setmobspot` | 1x2, 1-deep pit next to the spot (a 2-deep pit traps the bot, so drops would be unreachable without placing blocks); once MOBFARM_AT_SPOT is logged, 8 NoAI zombies + 2 NoAI skeletons are summoned into it (earlier, Defend would kill them first), a chest 2 blocks away, iron sword; `!fb setmobspot`, `!fb setmobchest`, `!fb mobfarm rotten_flesh 3` | MOBFARM_STARTED, MOBFARM_KILL, MOBFARM_PICKUP, MOBFARM_DONE, TASK_DONE, >= 3 rotten flesh in the inventory or the chest (MOBFARM_DEPOSIT optional), farm unchanged (snapshot; the chest is emptied first because the deposit legitimately fills it) |
| S23b mobfarm spares golem + villager | same | S23 plus a NoAI iron golem and a NoAI villager next to the spot | as S23, and both alive and never attacked/killed |
| S23c mobfarm drop behind a block | same | S23 plus one rotten flesh item in a sealed pocket 2 blocks under the surface next to the spot (reachable only by digging, too deep to be picked up through the floor) | as S23, the drop is still there, the pocket and its cover unchanged (snapshot), no TASK_FAILED |
| S6 privacy | farmbot, baritone, `farmbot-has:MSG_IGNORED` | **runs last**: console `say !fb mine coal_ore 1`, fake lines `<Hacker> ...`, `<Freonik> ...` (public), `Hacker whispers to you: ...`, `[Hacker -> me] ...` | no TASK_* event for 20 s, at least one MSG_IGNORED; over the **whole run** the server log has no `<FarmBotTest> ` chat line and every `FarmBot reply [target]` went to `console` or `Freonik` |
| LOG | - | after all scenarios | the whole client log has no mixin/crash lines |

`farmbot-has:<string>` is true when the FarmBot jar contains that exact class-file string constant
(an event name such as `TPA_ACCEPTED`, or a command word such as `webs`). Scenarios for features a
build does not have are SKIPPED with the reason ("this FarmBot build has no 'X'"), so the phase 2
scenarios are harmless against phase 1 builds. `farmbot-has-prefix:<P>` is true when any string constant starts with `P` . `farmbot-has-class:<regex>` matches class file names
in the jar (the `webs` command word alone appeared in a build before the task was implemented, so S12
also needs the `webExploreSeconds` config key).

Owner identity in phase 2: FarmBot is hard-locked to the owner `Freonik` and takes commands only by
whisper. The harness sends every command as a console whisper (`tell FarmBotTest !fb ...`, received as
`Server whispers to you: ...`, accepted through `allowConsole: true`). A second headless client named **Freonik** (the "owner client") is used for the offer tests: FarmBot
accepts offers only while the owner is in the tab list. It is plain Fabric without mods, has its own
HeadlessMc location (`$E2E_WORK/HeadlessMC-owner`, game dir `$E2E_WORK/game-owner`, offline account
Freonik, `maxFps:10`, render distance 2), is started by the step `{"owner": "online"}` and stopped by
`{"owner": "offline"}`. Scenarios that need it require `owner-client` (SKIPPED if its setup failed).
Starting it costs about 30-60 s once per run (S7 starts it, S8/S15 reuse it, S17 stops it). Its logs
are in `owner-client-<n>.log` and `owner-client/`. In offline mode no client has a Mojang profile key, so
chat and `/msg` stay unsigned whatever the clients do; a signed-chat test would need an online-mode
server and real accounts. The server answers a `/msg` to an absent player with `No player was found`,
and that line must never show up in the bot's log while the owner is away. Plugin messages (tpa, trade) and impostor lines are simulated with `tellraw` from the
server console (UTF-8 safe, RCON is not used for them). `farmbot-config.json` sets
`owners: ["Freonik"]` (a list without Freonik disables the owner: `reason=owner_disabled_in_config`) and
`trustUnsignedChat: true`, the worst case for the impostor checks. A vanilla server never logs a
player's commands. What the bot sends is checked from the server's answers in the client log: an unknown
command comes back as `<command><--[HERE]` (exact text), and a `/msg` to an absent player comes back as
`No player was found`. Public chat is checked in the server log (`<FarmBotTest>` lines).

Every scenario except S0 starts with `defaults.setup`: survival mode, empty inventory, cleared effects,
the scenario's difficulty, all non-player entities killed, a fresh 25x25 arena (dirt/grass floor, air
above) at the origin `0 -60 0` (force-loaded), every farm spot/chest cleared (`setraidspot clear`, `setraidchest clear`, `setmobspot clear`,
`setmobchest clear`; zones persist in FarmBot's config and would otherwise protect the next scenario's
area; the teardown clears them too), FarmBot's home parked 40 blocks away with `!fb sethome` (phase 2 never touches ores or webs inside
the home zone, `depositRadius` = 10, and S5/S9 move home), bot teleported to the origin, full
health and food. In
every await step the lines `FARMBOT_EVENT TASK_FAILED` and `FARMBOT_EVENT DIED` fail the scenario
immediately (`defaults.fail_on`). After a scenario `!fb stop` is sent (`defaults.teardown`).

FarmBot receives its commands from the server console: `tell FarmBotTest !fb <cmd>` is written to the
server's stdin (so the sender is `Server`, not `Rcon`). `ci/e2e/farmbot-config.json` is written to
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
`informational` (reported as `INFO`, never gating), `continue_on_failure` (run all steps and report every failure, used by S0), `retries` (allowed-flaky:
re-run the whole scenario after a FAIL up to n times; any step may be `"expect_fail": true` (it must fail, used by the harness self-test) or `"optional": true` (a
nice-to-have outcome: when it is not met the scenario still passes, with `optional not met: ...` in
its reason); a pass after a retry is reported as
`PASS -- FLAKY: attempt 2; earlier: <reason>`), `cleanup` (steps run after
the teardown, e.g. removing S9's channel). Log steps take `"from"`: `scenario` (default), `begin`, or a
mark name.

Steps (any step may carry `"requires": [roles]`; it is skipped when a role is not staged):

| step | meaning |
|---|---|
| `{"rcon": cmd}` | run a command via RCON; optional `expect` / `expect_not` (regex on the output), `count` (regex with a group `n`) + `min` / `max`, `until` (seconds to keep retrying every `interval`=2 s), `optional: true` |
| `{"console": cmd}` | write a command to the server's stdin (no output) |
| `{"chat": "mine x 2"}` | FarmBot command via `defaults.chat_template` (`tell {bot} !fb {cmd}`); per-step `template` (e.g. `"say !fb {cmd}"`) |
| `{"await_log": regex, "timeout": s}` | wait for a client log line written since the scenario started (`"from": "begin"`: anywhere in the log); `fail_on` overrides `defaults.fail_on` |
| `{"forbid_log": regex}` | fail if such a client log line was written since the scenario started |
| `{"forbid_server_log": regex}` | the same for the server log |
| `{"mark": name}` | remember the current log positions; `"from": name` on later log steps searches from there |
| `{"no_log": regex, "for": s}` | wait `for` seconds and fail as soon as such a client line appears (from now, or `from`) |
| `{"count_log": regex, "min": n, "max": m}` | number of matching client lines |
| `{"count_blocks": [x1,y1,z1,x2,y2,z2], "block": pred, "min"/"max", "until"}` | cells of the box matching a block predicate (`execute if block` per cell) |
| `await_log` with `"capture": "y", "min"/"max"` | integer bound on a named group of the matched line |
| `{"snapshot": [x1,y1,z1,x2,y2,z2], "name": n, "offset": [dx,dy,dz]}` | clone the box (block states and block entity data) to a force-loaded reference area (default 96 blocks east) |
| `{"same_as_snapshot": n}` | `execute if blocks <box> <reference> all`; on a difference the harness lists up to 20 differing cells (cell-by-cell, max 60 s) |
| `{"drop_wave": [{"type": id, "n": k}, ...], "at": [x,y,z], "spread": s, "max_after_last": s, "max_each": s, "early_types": [...]}` | summon the mobs (1 HP) one by one over `spread` s and poll every ~50 ms until each is dead; gates on `max_after_last` / `max_each`, reports lifetimes, death order and deaths per sample as INFO |
| `drop_wave` timing | with the tick-timer datapack (`ci/e2e/datapack/e2e`, copied into the world; active when `datapack list enabled` shows `file/e2e`) the times are exact server ticks: arrival spread, all dead after the last arrival, all evokers / all witches dead after the first arrival, max deaths in one tick (`"same_tick": true` summons up to 5 mobs of one type in ONE tick through the macro function `e2e:drop_same_tick`); without it the harness falls back to ~50 ms RCON polling |
| `{"repeat": [steps], "every": s, "until_log": regex, "timeout": s}` | run sub-steps every `every` s until the client line appears |
| `{"any_of": [steps]}` | passes when one of the alternative steps passes |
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

The `baseline` shard runs a **baseline smoke** (S0 + log scan with Fabric API + Baritone,
FarmBot excluded, output in `shards/baseline/`). It tells at a glance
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

Phase 2: sharded run against phase2 58c46ab was green on every shard (S0-S17, LOG, baseline) in 6 min wall time.
