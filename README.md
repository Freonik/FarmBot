# FarmBot

A Fabric **client** mod for Minecraft **26.4** that turns a normal Minecraft client (logged in with the
bot's own account) into an autonomous survival farming bot. Pathfinding and mining use
[Baritone](https://github.com/cabaletta/baritone) (required, mod id `baritone-meteor`).

> Use FarmBot only on servers whose rules explicitly allow bots. FarmBot does not try to hide that it
> is a bot: it uses plain vanilla client actions and contains no anti-cheat evasion.

## Česky (stručně)

FarmBot je klientský mód (Fabric, MC 26.4), který z běžného klienta udělá samostatného farmicího bota.
Potřebuje Baritone pro 26.4 - soubor `baritone-api-fabric-26.4-SNAPSHOT.jar` (ne „standalone“ jar,
ten má zamaskované API). Bot poslouchá **jen hráče uvedené v `owners`** v souboru
`config/farmbot.json`, a to ve veřejném chatu i v soukromé zprávě (`/msg Bot !fb ...`); standardně jen
podepsaný chat (`trustUnsignedChat` povolí i nepodepsaný - pozor, na offline-mode serverech jména nic
nezaručují). V okolí domova (`depositRadius`) bot nic nerozbíjí. U počítače
s botem lze použít i lokální příkaz `/farmbot ...`. Klávesa **End** okamžitě zastaví vše a vypne
automatiku (další stisk ji zase zapne).

Příkazy (prefix `!fb`, např. `!fb mine diamonds 5`):

| Příkaz | Význam |
|---|---|
| `mine <blok\|alias> [počet]` | těží (např. `diamonds`, `iron`, `coal`, `gold`, `debris`, `deepslate_diamond_ore`), počet = sebrané předměty |
| `wood [počet]` | kácí stromy (všechny druhy kmenů), pokud má sazenice, zasadí je |
| `stop` | okamžitě zruší vše (včetně Baritone) |
| `pause` / `resume` | zastaví vše a vypne i automatické jídlo/obranu / znovu zapne |
| `status` | úkol, zdraví, jídlo, inventář, pozice |
| `sethome` / `home` | uloží domov / dojde domů |
| `deposit` | dojde domů a uloží věci do truhel u domova (nechá si nástroje, jídlo, brnění) |
| `follow <hráč>` / `come` | následuje hráče / přijde k tobě |
| `hud`, `help` | přepne HUD / nápověda |

Bot sám jí, brání se monstrům, nasazuje lepší brnění, při nízkém zdraví ustoupí, při plném inventáři
odnese věci domů (je-li nastaven domov) a po smrti to ohlásí (volitelně se oživí a pokračuje).

## English

### Installation

1. Install Fabric Loader 0.20.1+ and Fabric API for Minecraft 26.4.
2. Put **`baritone-api-fabric-26.4-SNAPSHOT.jar`** (Baritone for 26.4 with the readable API, mod id
   `baritone-meteor`; this repo ships it as `libs/runtime/baritone-api-fabric-26.4.jar`) and
   `farmbot-<version>.jar` into `mods/`. Do **not** use the `baritone-standalone` jar: its API is
   obfuscated and FarmBot cannot call it (FarmBot then logs "Baritone is missing or the wrong jar is
   installed" and disables movement/mining).
3. Start the game once; `config/farmbot.json` is created. Add your player name to `owners`.
4. Log the bot account into a server that allows bots.

### Commands

In chat (public or whispered), from an owner: `!fb <command>`, e.g. `/msg FarmBot !fb mine diamonds 5`.
Locally on the bot's PC: `/farmbot <command>`. Replies are whispered back to the owner who sent the
command (rate-limited to at most one message per `chatIntervalMs`, minimum 1.5 s); replies to local
commands appear only in the bot's own chat.

| Command | Description |
|---|---|
| `mine <block_id\|alias> [count]` | Mine until `count` drop items were collected (default 64). Aliases: `diamonds`/`diamond` (both diamond ores), `iron`, `gold`, `coal`, `copper`, `lapis`, `redstone`, `emerald(s)`, `quartz`, `debris`/`netherite`/`ancient_debris`, `logs`. Any block id works (`deepslate_diamond_ore`, `minecraft:obsidian`, `othermod:ruby_ore`). |
| `wood [count]` | Chop any overworld logs (default 32); replants matching saplings if it carries some. |
| `stop` | Immediately cancel everything: task, current survival action, a pending resume-after-death, Baritone (hard `forceCancel`), held keys. Survival automation (eating, defence) stays on. |
| `pause` | Like `stop`, and additionally switches off all automation (eating, defence, flee, armor, auto-deposit) until `resume` or a new task. |
| `resume` | Re-enable automation after `pause`. |
| `status` | Task and progress, survival state, health, food, position, inventory summary, home. |
| `sethome` | Save the current position + dimension as home (persisted in the config). |
| `home` | Walk home. |
| `deposit` | Walk home and shift-click items into chests/barrels within `depositRadius` of home. Keeps tools, weapons, armor, shield, safe food, saplings, torches, buckets and `keepItems`. |
| `follow <player>` | Follow a player until `stop`. |
| `come` | Walk to the owner who sent the command (owner must be visible to the bot). |
| `hud` | Toggle the HUD. |
| `help` | List commands. |

Key bindings (Options → Controls → FarmBot): **Stop everything** (default `End`; works like `pause`,
pressing it again works like `resume`; with its default binding it also works while a screen such as a
chest, chat or the pause menu is open), **Toggle HUD** (default `F8`). Closing a chest FarmBot is filling (Esc) interrupts the deposit.

### Automatic behaviour

Survival modules run every tick while connected and always pre-empt (pause) the current task:

1. **Flee** (highest): at health ≤ `fleeHealth` work pauses until health ≥ `resumeHealth`; with hostiles
   near it walks home (if home is in this dimension and ≤ 256 blocks away) or runs away from them.
2. **Defend**: nearest hostile within `defendRadius` (8 right after taking damage) - equips the best
   weapon (sword > axe of the same material), faces it, attacks only when the attack cooldown is ≥ 90 %,
   raises an offhand shield while waiting. Creepers that are swelling (or if no stone sword or better is
   available) are evaded, but a creeper in reach is always hit (that interrupts its fuse); after 4
   approach/evade cycles the creeper is ignored for 30 s and the owners are told. Neutral mobs,
   piglins and spiders are only fought when aggressive or after they hurt the bot. A target that
   cannot be hit for 10 s is ignored for 30 s. The bot turns to a target one tick before it hits or
   uses a block, so the server has the new rotation.
3. **Eat**: at food ≤ `eatAtFood`, or when hurt below half health with food < 18. Picks the best food;
   never pufferfish or chorus fruit; rotten flesh / spider eye / poisonous potato / raw chicken /
   suspicious stew only when starving with nothing else; golden apples only in emergencies.
4. **Auto deposit**: when a mining/wood task fills the inventory and a home is set (same dimension),
   walk home, deposit, then resume. Without a home the task stops with "inventory full".
5. **Armor**: equips better armor pieces from the inventory when idle.

Tools: Baritone's `itemSaver` keeps tools above `minToolDurability`; a mining task stops with a message
when no pickaxe of the required tier (e.g. iron for diamonds, diamond for ancient debris) with enough
durability is left. FarmBot does not craft.

Death: owners get a message with position, dimension and the death message; with `autoRespawn` the bot
respawns, and with `resumeAfterDeath` it restarts the previous task (only if it respawned in the same
dimension). Disconnects and dimension changes cancel the current task.

### Configuration (`config/farmbot.json`)

Missing or invalid fields keep their defaults (a warning is logged); a broken file never crashes the
game (the first save after a bad load keeps a `farmbot.json.bak`).

| Key | Default | Meaning |
|---|---|---|
| `owners` | `[]` | Player names allowed to command the bot. |
| `commandPrefix` | `"!fb"` | Chat command prefix. |
| `trustUnsignedChat` | `false` | Accept owner commands from chat whose sender is not verified (unsigned player chat, plugin-formatted system messages such as `<Name> ...` or `[Name -> me] ...`). See *Security* below. |
| `allowConsole` | `false` | Also accept commands from the server console (`/say !fb ...` → `[Server] !fb ...`, `[Rcon] ...`, console `/tell`, or system messages starting with the prefix). For automated tests. |
| `whisperCommand` | `"msg"` | Command used for replies (`msg`, `tell`, `w`...). |
| `chatIntervalMs` | `1500` | Minimum time between outgoing chat lines (never below 1500). |
| `autoRespawn` | `true` | Respawn automatically after death. |
| `resumeAfterDeath` | `false` | Restart the previous task after respawning. |
| `eatAtFood` | `14` | Eat when food ≤ this. |
| `fleeHealth` / `resumeHealth` | `6` / `14` | Low-health retreat thresholds. |
| `defendRadius` | `5.0` | Hostile detection radius for melee defence. |
| `fightBack` | `true` | Enable melee defence. |
| `autoArmor` | `true` | Equip better armor automatically. |
| `autoDeposit` | `true` | Deposit at home when the inventory is full during a task. |
| `depositRadius` | `10` | Search radius for chests/barrels around home. |
| `minToolDurability` | `10` | Never use a tool below this many remaining uses. |
| `hudEnabled`, `hudX`, `hudY` | `true`, `4`, `4` | HUD toggle and position. |
| `taskStallSeconds` | `600` | Fail a task that makes no progress for this long. |
| `baritoneTweaks` | `true` | Apply FarmBot's Baritone settings (itemSaver, allowInventory, protect chests/barrels from breaking, no parkour). |
| `keepItems` | `[]` | Extra item ids never deposited. |
| `home` | `null` | `{x, y, z, dimension}`; written by `sethome`. |

### Security: who counts as an owner

By default only **signed player chat** is trusted: the server names the sender in a player-chat packet
and the message carries a chat signature (public chat or a vanilla `/msg`/`/tell` whisper). Plain text
that merely looks like `<Owner> !fb ...` - system messages from chat plugins, `/nick`, Discord bridges,
unsigned chat - is ignored (and logged) unless `trustUnsignedChat` is `true`. Console lines
(`[Server] ...`, `[Rcon] ...`, bare `!fb ...` system messages) need `allowConsole`; any plugin that can
send system messages can imitate them, so keep `allowConsole` off outside test servers.

On **offline-mode** servers names are not authenticated at all: anyone can join under an owner's name,
and there are no chat signatures (so commands only work with `trustUnsignedChat`). Only run FarmBot
there if you trust everyone who can connect.

### Home protection

Inside the *home zone* (`depositRadius` blocks around home, at least 3 vertically) Baritone may not
break blocks while FarmBot is defending, fleeing, walking or depositing (`allowBreak` is switched off
temporarily). If any FarmBot-driven action starts breaking a block inside the zone (e.g. `mine logs`
picking a log of the house) it is stopped at once and the task fails with a message. All chests
(including trapped and copper chests), barrels, ender chests and shulker boxes are on Baritone's
never-break list. Deposits keep one stack of Baritone's throwaway blocks (cobblestone, dirt, ...) so it
can still pillar and bridge. FarmBot's Baritone setting changes are undone on `stop`, `pause`, the
stop key, disconnect, and when `baritoneTweaks` is off.

### Test-harness events

Every important action writes one machine-readable line to the game log (logger `FarmBot`):

```
FARMBOT_EVENT TASK_STARTED mine diamonds 5
FARMBOT_EVENT TASK_DONE mine diamonds 5 collected=5
FARMBOT_EVENT TASK_FAILED mine diamonds 5 reason=cancelled: stop command
FARMBOT_EVENT ATE bread food=13->18
FARMBOT_EVENT ATTACKED minecraft:zombie id=123 hp=20 weapon=iron_sword
FARMBOT_EVENT DIED pos=10,64,-3 dim=minecraft:overworld task=mine_diamonds_5 cause=...
FARMBOT_EVENT DEPOSITED items=128 containers=1
```

`ATTACKED` is logged for each melee hit made by the bot. Cancelled tasks (stop, replacement, death,
disconnect, dimension change) are reported as `TASK_FAILED ... reason=cancelled: <why>`. Every reply is
also logged as `FarmBot reply [<target>]: <text>`.

### Building

`./gradlew build` (Java 25). Baritone is compiled against `libs/baritone-api-fabric.jar`
(`compileOnly`); the 26.4 Baritone mod must be installed at runtime.
