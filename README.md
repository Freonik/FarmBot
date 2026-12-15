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
| `setfield [r]` / `farm [n]` | označí pole (2x v rozích nebo poloměr) / sklízí a sází |
| `setpen [r]` / `animals [druh]` | označí ohradu / množí a poráží přebytek |
| `webs [počet]` | těží pavučiny (nůžky → pavučina, meč → provázek) |
| `give <předmět\|all> [počet]` | připraví předání v obchodu (60 s) |

**Soukromí (pevně v kódu):** jediný vlastník je hráč `Freonik`. Bot přijímá příkazy **jen ze soukromé
zprávy** od Freonika (`/msg <bot> !fb ...`), veřejný chat a ostatní hráče tiše ignoruje a sám **nikdy
nepíše do veřejného chatu** - odesílá jen `/msg Freonik ...` a potvrzení žádostí o teleport/obchod od
Freonika (`acceptTpaFromOwner`, `acceptTradeFromOwner`). Sám `/tpa` neposílá.

Další příkazy: `setfield [poloměr]` + `farm [kola]` (sklizeň a znovuzasazení pšenice, mrkve, brambor,
řepy), `setpen [poloměr]` + `animals [druh]` (množení a porážka přebytku krav, ovcí, prasat, slepic),
`webs [počet]` (pavučiny - nůžky nebo meč), `give <předmět|all> [počet]` (do 60 s pošli botovi obchod).
U rud bot zná výšky výskytu (např. diamanty kolem Y -57) a když žádnou neví, kope tunel v té výšce.
Nástroje nikdy neopotřebuje do zničení (`minToolDurability`, `minToolDurabilityPercent`,
`minEnchantedToolDurability`).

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

### Privacy lock (fixed policy, compiled in)

- **The only owner is `Freonik`** (case-insensitive). The config `owners` list can only *narrow* this:
  keep `["Freonik"]` (default) or list other names only, which disables chat control entirely. Other
  names are never accepted. The local `/farmbot` client command works for whoever sits at the bot's PC.
- **Incoming:** commands are accepted **only from private messages** of Freonik: the vanilla signed
  `/msg` (player chat of type `msg_command_incoming`). Plugin `/msg` formats that arrive as unsigned system
  messages - `[Freonik -> ja] text`, `[Freonik -> me] text`, `Freonik -> ty: text` - are accepted only with
  `trustUnsignedChat=true` (anyone who can make the server print such a line could then command the bot).
  Public chat and all other players are ignored silently (no reply; the log gets a `MSG_IGNORED` line
  for command-looking messages). `allowConsole` (default false) is for automated tests only, and even then
console commands are only accepted as a private message from the console (`/tell <bot> !fb ...`, shown as
"Server whispers to you: ..."), never from a public `[Server] ...` (`/say`) line or a bare system message.
- **Outgoing:** every packet FarmBot sends goes through one `OutgoingGuard` that only allows
  `msg Freonik <text>` and whitelisted accept commands (below). **FarmBot never sends public chat.**
  Anything else is refused and logged as `OUTGOING_BLOCKED`. (The human at the PC can still type.)

### TPA and trade requests (accept only, owner only)

On a system message such as `Freonik ti poslal žádost o teleport! [✔] [✘]`,
`Obchodování » Hráč Freonik chce s vámi obchodovat.` + `[Přijmout | Odmítnout]`, or the EssentialsX
`Freonik has requested to teleport to you` / `... that you teleport to them`, FarmBot reads the message's
clickable "accept" part (Přijmout / ✔ / Accept) and runs its command - only if the guard accepts it: an
accept-type command (`tpaccept`, `tpyes`, `trade accept`, ...) whose arguments are only `Freonik` or an
opaque token/UUID; never deny, never anything else. Requests from other names are never accepted.
Hardening:
- only exact, anchored plugin formats are recognised (`Obchodování » Hráč … chce s vámi obchodovat`,
  `… ti poslal žádost o teleport`, the two EssentialsX English lines) - public chat relayed as a system
  message ("Mallory » Freonik ti poslal …") does not match;
- the name must be exactly `Freonik` (case too) inside one text run without formatting codes, and Freonik
  must be in the tab list with exactly that profile name;
- `namedAccept` (default true) turns a bare accept into the named form (`tpaccept Freonik`,
  `trade accept Freonik`), so plugins that accept "the latest request" cannot pick someone else's;
- every request of the same type from anyone is tracked: if another player's request arrived after
  Freonik's before the accept is sent, the accept is dropped (`OUTGOING_BLOCKED reason=race`) and Freonik is
  told "another … request arrived, resend yours"; accepts older than 10 s are dropped; accepts go out
  ahead of replies as soon as the rate limit allows;
- buttons that arrive in a separate follow-up message (e.g. `[Přijmout | Odmítnout]` after the trade line)
  are used for the pending Freonik request of the same type if their command names `Freonik`, or - with
  `namedAccept` - if it is a bare accept and the message contains nothing but accept/deny buttons; the bare
  accept is then sent as `… Freonik` and still race-checked. Deny-labelled buttons (Odmítnout, ✘, deny, …)
  are never used, nor commands naming someone else or carrying only a token. The full
component tree (text + click actions) of every recognised request is logged. Switches:
`acceptTpaFromOwner`, `acceptTradeFromOwner` (default true). FarmBot never sends `/tpa` itself.

Trade: whisper `!fb give <item|all> [count]` first; this arms a 60 s window. When Freonik's trade is
accepted and a window opens, FarmBot logs the full window layout (slot, item, name, lore) once,
shift-clicks the requested items (whole stacks only) from its own inventory into the trade, and presses a
confirm button only if exactly one is labelled Potvrdit/Confirm/Accept/Připraven/Ready; otherwise it
whispers "trade window open, confirm it". It never takes anything out of the trade and closes the window
after 60 s. Without a prior `give` it accepts but offers nothing. The window must name exactly
`Freonik` in its title or in a slot item's name (the title is logged); otherwise FarmBot offers nothing,
never confirms and closes it.

### Commands

Whisper from the owner: `/msg <bot> !fb <command>`, e.g. `/msg FarmBot !fb mine diamonds 5`.
Locally on the bot's PC: `/farmbot <command>`. Replies are whispered back to Freonik only while the tab list shows exactly `Freonik` (some
servers' `/msg` partial-matches names; otherwise the reply is only logged) (rate-limited to at
most one message per `chatIntervalMs`, minimum 1.5 s); replies to local commands appear only in the bot's
own chat.

| Command | Description |
|---|---|
| `mine <block_id\|alias> [count] [caves\|strip\|auto]` | Mine until `count` drop items were collected (default 64). Aliases: `diamonds`/`diamond` (both diamond ores), `iron`, `gold`, `coal`, `copper`, `lapis`, `redstone`, `emerald(s)`, `quartz`, `debris`/`netherite`/`ancient_debris`, `logs`. Any block id works (`deepslate_diamond_ore`, `minecraft:obsidian`, `othermod:ruby_ore`). |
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
| `setfield [radius]` | Mark the crop field: call twice at opposite corners, or once with a radius around you. |
| `farm [loops]` | Harvest fully grown wheat, carrots, potatoes and beetroots in the field, replant the same crop, pick up drops; deposits when full. `loops` passes (default 1), waiting for regrowth between passes. Crops are broken by hand (no tool wear); Baritone may not break/place blocks there and sprint-jumping is off (no trampling). Bone meal is never used. |
| `setpen [radius]` | Mark the animal pen (like `setfield`). |
| `animals [cow\|sheep\|pig\|chicken\|all]` | In the pen (or 16 blocks around home): feed pairs of adults that can breed (cooldown tracked per animal), kill only surplus adults above `keepAnimals` with the best usable weapon (never babies, named or tamed animals), collect drops. Never moves to targets outside the area. |
| `webs [count]` | Mine cobwebs (default 16); prefers shears (drops cobweb), else a sword (drops string). Counts cobweb + string, status shows each. If none are known, explores for up to `webExploreSeconds`. |
| `give <item\|all> [count]` | Arm a 60 s trade window (see above). |
| `help` | List commands. |

Key bindings (Options → Controls → FarmBot): **Stop everything** (default `End`; works like `pause`,
pressing it again works like `resume`; with its default binding it also works while a screen such as a
chest, chat or the pause menu is open), **Toggle HUD** (default `F8`). Closing a chest FarmBot is filling (Esc) interrupts the deposit.

### Smelting

`smelt [item|all] [count]` (e.g. `!fb smelt`, `!fb smelt raw_iron 20`, `!fb smelt sand`) smelts at home:

- **What:** `all` (default) = `smelt.items`: raw iron/gold/copper, iron/gold/copper ore blocks and raw food (beef,
  porkchop, chicken, mutton, rabbit, cod, salmon, potato, kelp). Also `ores`, `food`, `iron`, `gold`, `copper`,
  `meat`, `fish`, any input id (`raw_gold`, `ancient_debris`) or output name (`iron_ingot`, `cooked_beef`). Sand
  (`sand`/`glass`), cobblestone (`cobblestone` -> stone), `stone` (-> smooth stone), `clay_ball`, `cactus` only when
  named. `count` = input items in total (default: everything available).
- **From where:** the bot's inventory first, then the chests/barrels within `depositRadius` of home. It never uses
  the last (largest) stack of a `keepItems` item, of a replanting seed (potato) or of Baritone's throwaway blocks.
- **Furnaces:** every furnace, blast furnace and smoker within `depositRadius` of home (at most `smelt.maxFurnaces`
  in parallel). Ores prefer blast furnaces, food prefers smokers, anything else needs a furnace; items are split so
  that all furnaces finish at about the same time (26.4: 10 s per item in a furnace, 5 s in a blast furnace/smoker).
  Furnaces holding someone else's input are left alone; outputs already inside are taken first.
- **Fuel:** `smelt.fuel` in order of preference (default coal and charcoal only; add e.g. `"*_planks"`, `"*_log"`,
  `"*_wood"` to also burn wood - stored wood is never burnt otherwise). One fuel item smelts
  burn time / 200 items in every furnace kind (coal 8, planks/logs 1.5): the bot adds just enough (rounded up) for
  what is in the furnace. Tools, weapons, armor, chests, barrels, shulker boxes, buckets and saplings are never
  burnt, nor the last stack of a `keepItems` item.
- **Then:** it waits the estimated time without doing anything else (status shows the seconds left), takes the
  outputs (this also collects the furnace XP), waits again for furnaces that are still busy, takes the input back
  from a furnace that stopped (e.g. out of fuel), repeats while material is left, and finally runs the normal
  deposit (results go into the home chests). The normal deposit keeps good food, so afterwards cooked food beyond
  one stack of each kind is put into the home chests as well (`SMELT_STORED`).
- **After `deposit`:** with `smelt.autoAfterDeposit` (default true) the `deposit` command deposits as usual but keeps
  the default-set items it carries, then smelts exactly those if a furnace exists near home - it never takes items to
  smelt from the chests (only fuel); the results and leftovers are deposited afterwards. Only the explicit `smelt`
  command takes materials from the chests. The
  inventory-full auto-deposit during mining does not smelt.
- **No furnace:** the owner is told (for the deposit hook once per session). With `smelt.placeFurnace` (default
  false) and a furnace, blast furnace or smoker in the inventory it places one next to a home chest (inside the home
  zone, never in the field or pen) and uses it.
- Container clicks: one batch at a time with an empty cursor, then the furnace slots are compared with what was
  expected; on any mismatch (or if someone else closes the furnace) the bot closes it and stops the task. Survival
  actions pause smelting; it then re-opens the furnace and continues from its real contents.

Config (`smelt` object in `config/farmbot.json`):

| Key | Default | Meaning |
|---|---|---|
| `smelt.autoAfterDeposit` | `true` | Smelt after the `deposit` command (see above). |
| `smelt.placeFurnace` | `false` | Place a furnace from the inventory next to the home chests when none exists. |
| `smelt.fuel` | `["minecraft:coal", "minecraft:charcoal"]` | Fuels, best first: item ids, `*_suffix` or `prefix_*` (vanilla items). |
| `smelt.items` | raw ores, ore blocks, raw food | What `smelt` / `smelt all` / the deposit hook smelt. |
| `smelt.maxFurnaces` | `8` | Furnaces used at the same time (1-16). |

Events: `SMELT_FETCHED item=<id> count=<n> from=<x,y,z> [fuel=true]`, `SMELT_LOADED pos=<x,y,z> type=<furnace|blast_furnace|smoker>
item=<id> count=<added> input=<now> fuel=<id>x<n>|none`, `SMELT_WAIT seconds=<s> furnaces=<n>`,
`SMELT_COLLECTED pos=<x,y,z> item=<id> count=<n>`, `SMELT_STUCK pos=... item=... count=...`,
`SMELT_DONE loaded=<n> collected=<n> rounds=<n>`, `SMELT_NO_FURNACE radius=<r>`, `SMELT_FURNACE_PLACED pos=... type=...`,
`SMELT_STORED items=<n>`, `SMELT_ABORTED reason=<why> loaded=<n>`; deposits made by smelting log `DEPOSITED ... smelt=true`. A smelt task runs
under the `deposit` command type, so `resumeAfterDeath` resumes it as a deposit (which smelts again with
`autoAfterDeposit`).
### XP farming

`xp <levels> [ores|mobfarm|auto]` farms experience until the bot's experience level reaches `<levels>`
(1-1000; already there = done at once), or until `stop`. `setxpspot` saves the bot's current block +
dimension as the standing spot at your mob farm (config `xp.spot`); `setxpspot clear` removes it.
`status` shows the level, the progress to the next level and the mode.

- `auto` (default): `mobfarm` if `xp.spot` is set and in the current dimension, else `ores`.
- `ores`: one mining task (same caves/strip modes, deposits, durability rules as `mine`) over every XP
  ore the best usable pickaxe **without Silk Touch** can harvest here: overworld diamond, emerald, lapis,
  redstone, coal (wooden: coal; stone: coal + lapis; iron or better: all), nether quartz + nether gold. The
  search/strip-mining Y is the ore layer where these ores together give the most XP per mined layer
  (overworld iron+: diamonds' Y -53, which also has redstone and lapis; stone/wood: coal's Y 48; nether:
  Y 77); emerald is mined when found but never chosen as the layer (biome-limited). Silk Touch: if the only
  usable pickaxe has it, the task is refused (ores would drop as blocks, no XP); if another pickaxe exists,
  Baritone's tool switching (`autoTool`) is turned off for the task and the bot holds the non-Silk-Touch
  pickaxe itself (restored on pause/stop like every FarmBot Baritone setting). XP orbs that do not fly to the
  bot within 2 s are walked over (within 6 blocks, at most 5 s per orb). The ore plan is redone when the usable
  pickaxe tier changes.
- `mobfarm`: walks to the spot (near it - 6 blocks - Baritone may neither break nor place blocks, so the farm
  stays intact), stands still and hits hostile mobs in reach with DefendModule's rules (best usable weapon,
  no sword while its sweep would hit bystanders, attack at ≥ 90 % cooldown, turn one tick before hitting).
  Only `Enemy` mobs (neutral ones only while aggressive or after they hurt the bot) - never players, named,
  tamed or leashed mobs. It leaves the spot (≤ 2 blocks) only to fetch orbs lying within 4 blocks of it.
  While it holds the spot, a guard just above the defence module keeps the bot from walking toward mobs it
  cannot hit from there (behind glass, in the drop chute); a swelling creeper and low health (flee) still
  win. It needs a usable sword or axe; when none is left it stops (and walks home like other tasks without
  a tool).

Events: `XP_STARTED level=<n> target=<t> mode=<ores|mobfarm> requested=<mode> reason=...`,
`XP_ORES anchor=<ore> y=<Y> ores=<list> tier=<n> manualTool=<bool>`, `XP_LEVEL level=<n> target=<t>`,
`XP_REACHED level=<n> target=<t>`, `XP_REFUSED reason=<silk_touch_only|no_pickaxe|no_weapon|...>`,
`XP_ORB_FETCH id=<id> value=<xp> at=<x,y,z>`, `XP_AT_SPOT at=<x,y,z> dim=<dim>`,
`XP_LEFT_SPOT reason=<no_weapon|unreachable>`, `XP_SPOT_SET at=<x,y,z> dim=<dim>`, `XP_SPOT_CLEARED`; hits
are logged as `ATTACKED ... xp=true`. Config: `"xp": {"spot": {"x": 10, "y": 64, "z": -3, "dimension":
"minecraft:overworld"}}` (written by `setxpspot`).

### Item mob farm (`mobfarm`, `setmobspot`, `setmobchest`)

Farms the drops of a mob farm (gunpowder, bones, string, ender pearls, gold, ...).

| Command | Description |
|---|---|
| `setmobspot` | Save the bot's current block + dimension as the AFK spot of the mob farm (`mobfarm.spot`). |
| `setmobspot <x> <y> <z>` | Same with whole-block coordinates (dimension = the bot's current one). `setmobspot clear` removes it. |
| `setmobchest` | Save the nearest chest or barrel within 6 blocks of the bot as the deposit chest (`mobfarm.chest`). `setmobchest clear` = deposit into the home chests. |
| `mobfarm` | Farm until `stop`. |
| `mobfarm <minutes>` | Farm for 1-10080 minutes, e.g. `mobfarm 120`. |
| `mobfarm <item> <count>` | Farm until `count` of `item` were picked up, e.g. `mobfarm gunpowder 640`. |

Run: needs the spot in the current dimension and a usable sword or axe (else it stops like other tasks without a
tool; `craft.autoReplace` may craft one and restart it). It walks to the spot and stands there (it walks back when
pushed more than 2 blocks away) and hits mobs in reach with the XP mob farm's combat (attack at >= 90 % cooldown,
turn one tick before hitting, never a retired tool, no sword while its sweep would hit anything it must not hit -
then an axe or bare hands). Weapon: the best usable sword/axe, but a weapon with **Looting** is preferred when its
damage is at least 7/8 of the best one (e.g. a Looting diamond sword over a plain netherite sword, not a Looting iron
sword over a diamond sword). Targets:
- hostile mobs; neutral ones (spiders, ...) only while aggressive (or after they hurt the bot);
- never players, named, tamed or leashed mobs, iron/snow/copper golems, villagers or wandering traders;
- **endermen** only when they are already aggressive, or any in reach with `mobfarm.attackEndermen` (enderman farms).
  The bot never looks into the eyes of an enderman it is not attacking: when idle it looks at the ground (or, with an
  enderman below the spot, in another safe direction), and it aims at another mob only along a line that keeps a wide
  safety cone (4x vanilla's) away from every other enderman's eyes within 64 blocks - otherwise it waits;
- **zombified piglins** only when aggressive, or any in reach with `mobfarm.goldFarm` (gold farms; the owner is warned
  on every start that this angers their group); **piglins and piglin brutes** only when aggressive, never because of
  `goldFarm`. A sword sweep that would touch a calm zombified piglin/enderman/piglin (or any other non-target) is
  never done.

While it stands on the spot, the normal defence leaves the mobs there to the farm task (it never walks toward mobs
behind glass or in the chute); a creeper that is about to explode is still handled by the defence, and eating and
the low-health flee work as usual. Item drops lying for 1 s within 4 blocks of the spot are picked up (the bot never
goes more than 4.5 blocks from the spot, at most 5 s per drop, then the drop is ignored for 30 s) and it walks back.
When only `mobfarm.depositAtFreeSlots` (default 3) or fewer slots are free it walks to the mob chest (else the home
chests) and deposits everything except gear, good food, `keepItems`, one stack of Baritone's throwaway blocks and one
stack per replanting seed (same rules as `deposit`), then returns. If a deposit frees too little it deposits again
only when the inventory is full; still full after that = stop. Picked-up items are counted per item (inventory
increases while no container is open); the run stops at the item target or time limit. `status` shows the phase, minutes elapsed/left, the item
target, kills (mobs the bot hit that die within 10 s), the top 5 collected items and the deposits.

**Farm protection (never break or place at the farm).** While a mob-farm run is the current task, Baritone may neither
break nor place blocks anywhere (also during defence, flee, eating, the deposit walk and drop pickup), no parkour,
no water-bucket falls, no drops higher than one block. Inside the zone - `mobfarm.protectRadius` (default 24) blocks
horizontally and `mobfarm.protectHeight` (default 16) blocks vertically around the spot and around the mob chest -
the shared farm protection's hard guard (the client's MultiPlayerGameMode, used by FarmBot and Baritone alike) cancels every block break, every right-click on a block except
opening a chest/barrel (not sneaking), and every item use except food/drinks/shield (no buckets, blocks, torches,
spawn eggs) - whoever triggers it - and a break already in progress there is stopped. Each cancel logs
`MOBFARM_PROTECT_BLOCKED` and stops Baritone; 5 within a minute stop the run with a report. A drop that cannot be
reached without digging is skipped; when the spot (also after knockback) cannot be approached by 1 block for 60 s,
or the chest cannot be reached, the run stops and reports instead of digging.

| Key (`mobfarm.*`) | Default | Meaning |
|---|---|---|
| `spot` | `null` | `{x, y, z, dimension}`, written by `setmobspot`. |
| `chest` | `null` | `{x, y, z, dimension}`, written by `setmobchest`; `null` = home chests. |
| `depositAtFreeSlots` | `3` | Deposit when this many or fewer inventory slots are free (0-35; 0 = when full). |
| `attackEndermen` | `false` | Enderman farm: attack calm endermen in reach too. |
| `goldFarm` | `false` | Gold farm: attack calm zombified piglins in reach too (angers their group). |
| `protectRadius` | `24` | Protected zone, blocks horizontally around the spot and the chest (4-64). |
| `protectHeight` | `16` | Protected zone, blocks above/below (4-64). |

Events: `MOBFARM_STARTED spot= dim= minutes= item= count= deposit=chest x,y,z|home|none goldFarm= attackEndermen= zone=`,
`MOBFARM_AT_SPOT at= dim=`, `MOBFARM_KILL type= id= kills=`, `MOBFARM_PICKUP item= count= total=`,
`MOBFARM_DEPOSIT items= containers= to=chest|home deposits=`, `MOBFARM_DONE reason=<item_target|time|cancelled|...>
minutes= kills= collected= deposits= top=`, `MOBFARM_REFUSED reason=<no_spot|other_dimension|no_weapon|spot_unreachable|deposit_failed>`,
`MOBFARM_SPOT_SET at= dim=`, `MOBFARM_CHEST_SET at= dim= block=`, `MOBFARM_PROTECT_BLOCKED zone=<spot|chest> what=.. kind=<break|use_block|use_item|break_in_progress> pos=`;
`mobfarm.resumeAfterDeath` (default false) restarts a run after a death;
hits are logged as `ATTACKED ... mobfarm=true`, deposits also as `DEPOSITED ... mobfarm=true`.
Česky: `!fb setmobspot` (stůj na AFK místě farmy), `!fb setmobchest` (u truhly), `!fb mobfarm [minuty | předmět počet]`;
bot na farmě nikdy nic nerozbije ani nepoloží.

### Ore heights

FarmBot knows where each ore generates. The table (`dev.farmbot.logic.OreTable`) is generated from the
26.4 worldgen data in the client jar (`placed_feature/ore_*.json`: count + height range,
`feature/ore_*.json`: size + air-exposure discard; generator `tools/gen_oretable.py`):

| Ore | Dimension | Range | Peak | Strip-mines at |
|---|---|---|---|---|
| coal | overworld | 0..319 | 136 | 48 |
| iron | overworld | -64..319 | 232 | 16 |
| copper | overworld | -16..112 | 48 | 48 |
| gold | overworld | -64..32 | -16 | -16 |
| redstone | overworld | -64..15 | -64 | -58 (18 % better than -53, so below the lava level) |
| lapis | overworld | -64..64 | 0 | 0 |
| diamond | overworld | -64..16 | -64 | -53 (only 4 % better below the lava level) |
| emerald | overworld: meadow, cherry grove, grove, snowy slopes, frozen/jagged/stony peaks, windswept hills/forest/gravelly hills | -16..319 | 232 | 48 |
| quartz / nether gold | nether | 10..117 | flat | 77 |
| ancient debris | nether | 8..119 | 16 | 16 |

**Mining modes** (`mineMode`, default `auto`, or per command):
- `caves`: finds underground air (no sky above, loaded chunks only, sampled within `caveSearchRadius`
  blocks and the ore's best Y ± 16, spread over ticks), clusters it into cave regions, walks to the nearest
  unvisited one and mines ores there that are *exposed* (a face touches air or water; never next to lava,
  never in the home zone). Ends when the count is reached, after `caveExploreSeconds`, or when no regions
  are left ("no more caves"). Events `CAVE_REGION y=<y> size=<n>` and `ORE_FOUND <ore> exposed=true at <pos>`.
- `strip`: Baritone's normal search, then strip mining at the ore's Y (below).
- `auto`: caves first if any cave region exists in the band, then strip mining.
`status` shows the mode and the regions visited.

In `strip` mode `mine <ore>` keeps Baritone's normal search while it knows target blocks; when none are known, Baritone
strip-mines at that Y (`exploreForBlocks` + `legitMineYLevel`, restored afterwards), clamped to the
world's real build height, and FarmBot logs `ORE_LAYER <ore> y=<Y>`. Overworld strip-mining stays at most
Y 48 and at least 6 above the bottom (bedrock), and below the cave-lava level (-54) only when the data says
it is more than 15 % better; flat nether distributions prefer Ys well above the lava sea (Y 31). When the
starting column is ocean or river, the Y is at most 30 (Baritone itself does not break blocks next to
water). Nether ores are refused in the overworld (and vice versa); emerald only in the biomes whose 26.4
biome JSON places `ore_emerald` (listed above - more than `#is_mountain`), and while tunnelling the bot walks
back if it leaves them.

### Tool durability

One rule for every damageable item (pickaxe, axe, shovel, hoe, shears, weapons, shield, armor): an item
is retired when its remaining uses are at or below `max(minToolDurability, minToolDurabilityPercent % of
max)`, or `minEnchantedToolDurability` instead of `minToolDurability` for enchanted items. Retired tools
are never used, in combat neither (FarmBot then fights with a weaker weapon or bare hands, or flees);
armor only gets a warning. The owner is told once below 25 % (`TOOL_LOW`) and once at retirement
(`TOOL_RETIRED`), e.g. "diamond pickaxe has 79/1561 durability left, stopping using it" plus a Mending
hint. Baritone's single `itemSaverThreshold` is set every tick to the highest remaining-uses value of the
*retired* breaking tools (pickaxe/axe/shovel/hoe/sword/shears), so Baritone skips exactly those and can still
use cheaper healthy tools; FarmBot also stops any block break done with a retired tool. Culling animals
never uses a sword (axe or bare hands), and no sword is swung while its sweep could hit anything other than
the target and hostile mobs. When no usable tool is left for a task, the task stops, the bot walks home (if set) and
waits. `status` lists worn tools and Mending.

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

### Crafting

`craft <item> [count]` (e.g. `/msg FarmBot !fb craft stone_pickaxe`, `!fb craft sticks 16`). Items:
`wooden_`/`stone_`/`iron_`/`diamond_` + `pickaxe`/`axe`/`shovel`/`sword`, or just `pickaxe`/`axe`/`shovel`/`sword`
for the best tier the materials allow (up to `craft.maxTier`), `shears`, `planks` (any wood) or e.g.
`birch_planks`, `stick`/`sticks`, `crafting_table`/`table`, `torch`, `chest`, `furnace`, `bread`, `bucket`.
`count` (1-256) is the number of items wanted. Intermediates are made as needed (logs -> planks -> sticks,
a crafting table). If the inventory is not enough, FarmBot walks home once and takes exactly the missing
materials from the chests/barrels within `depositRadius` (single items, not whole stacks, when less than a
stack is needed). 2x2 recipes use the inventory grid; 3x3 recipes use a crafting table within 12 blocks, or
one from the inventory placed next to the bot (never in a field or pen; preferably outside the home zone)
and broken and picked up again afterwards - a table placed inside the home zone is left there, because
FarmBot never breaks blocks at home. Crafting is done with ordinary inventory clicks (no recipe book, works
without unlocked recipes); every grid is checked (exact items and counts, and the result slot) before the
result is taken, and on any mismatch the items go back into the inventory. `stop` or a survival action
(eating, defence, flee) closes the grid at once; the server returns the grid items.

**Auto-replace** (`craft.autoReplace`, default on): when a task stops because no usable tool is left
(the last pickaxe of the needed tier, or shears/sword for `webs`, was retired by the durability rules; also
`xp` without a non-Silk-Touch pickaxe (ores) or without a weapon (mob farm), and `breeze` without a usable
weapon - then at least a stone sword),
FarmBot crafts the best affordable replacement (at least the needed tier, at most `craft.maxTier`,
default `iron`, so diamonds are only spent with `"maxTier": "diamond"`) from the inventory / home chests and
then restarts the task (a breeze run continues with its counters). Tiers whose new tool would have fewer than 10
uses above the durability limit (e.g. a wooden pickaxe with a high `minToolDurability`) are skipped. At most 3
replacements per 10 minutes; if it cannot craft one it goes home and
waits as before. An explicit `craft diamond_pickaxe` is not limited by `maxTier`.

Config: `"craft": {"autoReplace": true, "maxTier": "iron"}` (`wooden`, `stone`, `iron`, `diamond`).
Events: `FARMBOT_EVENT CRAFT_DONE item=stone_pickaxe count=1 [auto=true]`,
`FARMBOT_EVENT CRAFT_FAILED item=iron_pickaxe reason=...`,
`FARMBOT_EVENT CRAFT_AUTO_REPLACE tool=pickaxe minTier=stone task=mine_iron_64`.
Česky: `!fb craft <předmět> [počet]` vyrobí nástroj/věc (chybějící materiál vezme z truhel u domova);
s `craft.autoReplace` bot sám vyrobí náhradu za opotřebovaný poslední krumpáč (nejvýš `craft.maxTier`).

### Raid farm (`raid`, `setraidspot`, `setraidchest`)

`setraidspot` saves the block the bot stands on (or `setraidspot x y z`) as the raid farm's trigger spot;
`setraidchest` saves the chest/barrel the bot looks at, or the nearest one within 6 blocks, for deposits (else
home is used). `raid [raids | <minutes>m]` loops until that many raids are won, the time is up, the ominous bottles
run out or `stop`:

1. walk to the spot and stand on it; wait until no raid bar is shown and no raider is within 32 blocks;
2. without Bad Omen / Raid Omen: drink an ominous bottle (the lowest level, or `raid.preferredLevel`) and check that
   the effect appeared (`RAID_DRINK`);
3. jump in place (one jump per landing) until Raid Omen appears or the raid starts (raid boss bar or raiders),
   at most `raid.triggerSeconds` (`RAID_TRIGGER_TIMEOUT`, then it stops and reports);
4. fight: never more than 2 blocks off the spot (knocked further: walk back, without breaking; impossible: stop
   and report); hit only raiders and vexes in reach (never villagers, iron golems, players, named or tamed mobs;
   sweep guard, best usable weapon, ToolGuard); shield up against pillager arrows while nothing is in reach. The
   normal defence leaves raiders to the task and never walks off the spot; the low-health flee only steps to a cell
   within 2 blocks of the spot (away from e.g. a ravager) or stays with the shield up; eating works as usual;
5. raid over (bar shows victory/defeat, or the bar is gone and no raider is left - won if Hero of the Village):
   pick up emeralds, totems, ominous bottles, saddles (crossbows with `raid.keepCrossbows`) within 5 blocks of the
   spot; a totem goes into an empty offhand (`raid.equipTotem`); at `raid.depositAt` % used slots deposit into the
   raid chest (or at home; ominous bottles are kept) and come back;
6. wait `raid.cooldownSeconds` and repeat.

**Kill order:** among raiders in reach the evoker dies first (a vex attacking the bot even before it), then vexes, the
witch (it heals the evoker), illusioner, vindicator, ravager, pillager; within one kind the one that dies in the fewest
full-strength hits with the chosen weapon. The weapon is the one with the most damage per hit (Sharpness counted, an
axe beats a sword of the same tier), never a retired tool. An evoker or witch within reach + 2 is aimed at before it
arrives, so the first hit lands the tick it is in reach. Only full-strength hits (95 %); with `raid.critHits` (default
true) the bot jumps on the spot and strikes while falling (a vanilla critical hit) unless the ceiling is low or it is
moving. **Raiders at 1 HP (fall into a hole onto a hopper next to the bot):** the expected damage at the current attack
strength (vanilla: base x (0.2 + 0.8 s^2) + enchantment bonus x s) is compared with the target's synced health; if it
kills, the bot strikes at once instead of waiting for full strength (a weak hit never sweeps). With a sweeping sword
and 2+ raiders in the sweep area it waits for one full-strength sweep when that comes sooner than one weak hit per
tick. Healthier targets (a healed evoker) still get full-strength hits by priority. Idle in a fight the bot looks at
`raid.killCell` (`setraidkill x y z`, or `setraidkill` next to the hopper - the hopper itself is taken, not the block in front of it; `setraidkill clear`), else where it last hit a raider.
**Sweeping Edge:** with a usable sword enchanted with Sweeping Edge the bot sweeps: it picks the raider in reach
whose sweep area (vanilla: its box grown by 1/0.25/1, within 3 blocks of the bot) holds the most other raiders (ties
by the kill order), prefers that sword over a stronger axe when the sweep hits 2+ raiders or the axe hits at most 2
harder, never jumps (a crit never sweeps), stops sprinting and waits until it stands still on the ground at full
strength (vanilla `isSweepAttack`). If a villager, golem, player or named/tamed mob is in the sweep area it hits the
priority target without sweeping (an axe, or the sword only as a crit). **Fight details:** a melee raider in reach is attacked first (the shield goes down only for the tick of the hit);
while the attack recharges, or whenever a pillager (charging crossbows first), illusioner or witch has line of sight
within 20 blocks and nothing is in reach, the shield stays up facing that shooter (it only blocks from the front).
With nothing in reach and nobody aiming the bot eats to full; below 10 health it never stands unshielded.
`raid.chaseRadius` (default 0 = never leave the spot) lets it step off the spot to melee raiders standing within that
radius (inside the zone, never breaking or placing) and come back. With `raid.equipTotem` and a shield in the offhand
a totem is kept in the hotbar and swapped into the offhand at 6 health or less (vanilla only uses a totem held in a
hand), the shield comes back at 14 - trade-off: while the totem is in the offhand the bot cannot block. After a death
the run stops (unless `raid.resumeAfterDeath`); without armour next to a farm with raiders around (e.g. after
respawning) the defence walks home or away instead of fighting.

`status` shows raids won/lost, waves, bottles left, emeralds and totems collected. After a death the run stops
(the death is reported); it restarts only with `raid.resumeAfterDeath`.

**Farm protection (never break or place blocks at the farm):** while `raid` runs Baritone never breaks or places
blocks anywhere (no parkour, no water-bucket falls, no multi-block drops), and the farm is a protection zone:
`raid.protectRadius` (32) blocks horizontally and `raid.protectRadiusY` (16) vertically around the spot, and
`raid.chestProtectRadius` (8) around the raid chest. In and within 16 blocks of a zone Baritone may neither break
nor place blocks, makes no parkour and no multi-block drops - for every module (defence, flee, eating, deposit
walks). Additionally every block break and every use-on-block click of the client (FarmBot and Baritone alike) is
checked: on a block in a zone it is cancelled, Baritone is stopped and `RAID_PROTECT_BLOCKED` is logged (opening a
chest/barrel or another menu block there without sneaking is still allowed); within 8 blocks of a zone any item use
except food, drinks (ominous bottles) and the shield is cancelled; a break in progress there is stopped. 5 refusals
within a minute stop the run; if the spot cannot be reached without breaking blocks the run stops with "can't reach
the raid spot without breaking blocks". **The zones come from the config, not from a running task:** the raid spot and raid chest, the mob spot and mob
chest are protected whenever they are set - idle, during any other task (crafting, going home, deposits), during
survival actions (defence, flee, eating) - from the first tick after startup until they are unset with
`setraidspot clear` / `unsetraidspot`, `setraidchest clear`, `setmobspot clear`, `setmobchest clear`. In or within 16
blocks of a zone Baritone never breaks or places blocks, makes no parkour, no water-bucket falls, no multi-block drops
and avoids trigger blocks (`blocksToAvoid`: doors, fence gates, trapdoors, buttons, levers, pressure plates, tripwire
and hooks, farmland, turtle eggs, sculk sensors/shriekers, dripleaf, target blocks, detector rails, observers, note
blocks, bells); a crafting table is never placed there (auto-replace crafts at home instead). The guard's five
handlers are verified at runtime: a farm task refuses to start ("protection not active") and the owner is told if
any is missing (`FARMBOT_EVENT PROTECT_MIXIN_MISSING`). The menu exception is limited to chests and barrels and
never applies with a block item in the hand. `setraidspot`/`setmobspot` refuse a spot on or next to farmland,
turtle eggs, pressure plates, tripwire or dripleaf. A human playing on the bot's account while a spot is set is
protected the same way - unset the spot to build at the farm.

**Endermen:** every FarmBot rotation (defence, deposit, pickup, crafting, the farms) skips a rotation that would look
at an enderman's eyes within 64 blocks (it keeps the current one or looks at the ground). Baritone's own rotations
while walking are NOT filtered - with `mobfarm.pumpkinHelmet` (default false) the bot wears a carved pumpkin from its
inventory during a mob-farm run when endermen are near; without one, walking past endermen can still anger them.

Raid and mob farm share this one system (event prefix = the farm:
`RAID_PROTECT_BLOCKED`, `MOBFARM_PROTECT_BLOCKED`); `debug zone x y z r [raid|mobfarm]` picks the owner. The same zones (`FarmProtection`) are
available to other farm features. When the client creates its game mode (joining a world) the log shows `FARMBOT_EVENT PROTECT_MIXIN_ACTIVE`,
proving the guard is installed. Test-only (JVM option `-Dfarmbot.e2e=true`; the commands do not exist otherwise):
`debug break x y z` / `debug place x y z` call the real break / use-on-block code on that block
(`FARMBOT_EVENT DEBUG_BREAK|DEBUG_PLACE pos=.. result=broken|placed|blocked|not_placed|timeout|no_block`), and
`debug zone x y z r` / `debug zone clear` set a test protection zone.

Config `"raid": {"spot": {...}, "chest": {...}, "preferredLevel": 0, "triggerSeconds": 60, "keepCrossbows": false,
"depositAt": 80, "equipTotem": true, "cooldownSeconds": 5, "resumeAfterDeath": false, "protectRadius": 32,
"protectRadiusY": 16, "chestProtectRadius": 8, "chaseRadius": 0, "critHits": true, "killCell": null}`. Events: `RAID_SPOT_SET`, `RAID_CHEST_SET`, `RAID_STARTED raid=<n>
bar=<state> raiders=<n>`, `RAID_WAVE wave=<n> raiders=<n>`, `RAID_WON`, `RAID_LOST`, `RAID_DRINK level=<n>
bottles_left=<n>`, `RAID_TRIGGER_TIMEOUT`, `RAID_LOOT emeralds=<n> totems=<n>`, `RAID_DEPOSIT`, `RAID_DONE won=..
reason=..`, `RAID_PROTECT_BLOCKED zone=<spot|chest> what=..`.

### Configuration (`config/farmbot.json`)

Missing or invalid fields keep their defaults (a warning is logged); a broken file never crashes the
game (the first save after a bad load keeps a `farmbot.json.bak`).

| Key | Default | Meaning |
|---|---|---|
| `owners` | `["Freonik"]` | Can only narrow the compiled-in owner Freonik (other names are ignored). |
| `commandPrefix` | `"!fb"` | Chat command prefix. |
| `trustUnsignedChat` | `false` | Accept owner commands from chat whose sender is not verified (unsigned player chat, plugin-formatted system messages such as `<Name> ...` or `[Name -> me] ...`). See *Security* below. |
| `acceptTpaFromOwner` / `acceptTradeFromOwner` | `true` | Accept TPA / trade requests from Freonik. |
| `namedAccept` | `true` | Send accepts in the named form (`tpaccept Freonik`). |
| `keepAnimals` | `4` | Adults of each type that `animals` never kills (minimum 2). |
| `webExploreSeconds` | `300` | Exploration time limit for `webs` when none are known (0 = don't explore). |
| `minToolDurabilityPercent` | `5` | Percentage part of the tool threshold. |
| `minEnchantedToolDurability` | `30` | Absolute threshold for enchanted tools. |
| `field`, `pen` | `null` | Areas written by `setfield` / `setpen`. |
| `mineMode` | `"auto"` | Default ore mining mode: `auto`, `caves` or `strip`. |
| `caveSearchRadius` | `96` | Radius for the cave search (16-160). |
| `caveExploreSeconds` | `600` | Time limit for cave mining before giving up / switching to strip mining. |
| `allowConsole` | `false` | Also accept commands from the server console (`/say !fb ...` → `[Server] !fb ...`, `[Rcon] ...`, console `/tell`, or system messages starting with the prefix). For automated tests. |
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

### Security notes

By default only **signed player chat** is trusted: the server names the sender in a player-chat packet
and the message carries a chat signature; of those only whispers (`/msg`) from Freonik count. Plain text
that merely looks like `<Owner> !fb ...` - system messages from chat plugins, `/nick`, Discord bridges,
unsigned chat - is ignored (and logged) unless `trustUnsignedChat` is `true`. Console lines
(`[Server] ...`, `[Rcon] ...`, bare `!fb ...` system messages) need `allowConsole`; any plugin that can
send system messages can imitate them, so keep `allowConsole` off outside test servers.

On **offline-mode** servers names are not authenticated at all: anyone can join as "Freonik",
and there are no chat signatures (so commands only work with `trustUnsignedChat`). Only run FarmBot
there if you trust everyone who can connect.

### Home protection

Inside the *home zone* (`depositRadius` blocks around home, at least 3 vertically) Baritone may not
break blocks while FarmBot is defending, fleeing, walking or depositing (`allowBreak` is switched off
temporarily). Inside a field or pen, and for `farm`/`animals`, Baritone may neither break nor place blocks,
sprint-jumping is off and `maxFallHeightNoWater` is 0 (no drops of more than one block onto farmland). When
FarmBot is idle every FarmBot Baritone tweak is restored. If any FarmBot-driven action starts breaking a block inside the zone (e.g. `mine logs`
picking a log of the house) it is stopped at once and the task fails with a message. All chests
(including trapped and copper chests), barrels, ender chests, shulker boxes, trial spawners and vaults
(normal and ominous) are on Baritone's never-break list while FarmBot drives Baritone. Deposits keep one stack of Baritone's throwaway blocks (cobblestone, dirt, ...) so it
can still pillar and bridge. FarmBot's Baritone setting changes are undone on `stop`, `pause`, the
stop key, disconnect, and when `baritoneTweaks` is off.

### Breeze rods (`breeze`, `setbreeze`)

Fights breezes at a trial chamber's breeze spawners and collects breeze rods (and trial / ominous trial keys).

| Command | Description |
|---|---|
| `setbreeze` | Save the breeze spawner area: where Freonik stands if the bot can see him, else where the bot stands (position + dimension, `breeze.spot`). Reports the trial spawners it can see within 24 blocks. |
| `setbreeze <x> <y> <z>` | Same with coordinates (dimension = the bot's current one). |
| `breeze [rods]` | Collect `rods` breeze rods (default 16, max 2304). |

Run: refuses to start without a chestplate, with fewer than `breeze.minArmor` armor points, without a usable (non-retired)
sword/axe/mace, below `breeze.minHealthToEngage`, with a full inventory, or when the spot is in another dimension. Walks
there with Baritone (distance + ETA reported when far), then scans the area for *safe cells*: standable, no hazard
(lava, fire, magma, powder snow, fluids, ...), and no drop of 4+ blocks within 2 blocks (unloaded = drop; a 3-high wall
counts as protection). It only ever walks to safe cells. Trial spawners within 24 blocks of the spot are read from the
client (`trial_spawner_state` + the spawner's displayed mob): spawners known to spawn other mobs are ignored and the bot
stays more than 15 blocks from them; unknown ones are engaged, but only breezes are ever targeted (other hostiles are
left to the normal defence). It stands 3-9 blocks from a breeze/unknown spawner to activate it, targets the nearest
landed breeze first, walks to a safe cell next to it, and hits it only when in reach, aimed for a tick and at >= 95 %
attack strength, with the best usable sword/axe (a mace only if nothing better). An offhand shield is raised while a
breeze inhales/shoots a wind charge and while waiting for the cooldown in melee. Never bows/crossbows (breezes deflect
projectiles). It does not fight while airborne, while within 2 blocks of a drop (it walks to the nearest safe cell
first) or below `breeze.minHealthToEngage` (backs off; the normal flee takes over at `fleeHealth`). Breeze rods and keys
lying on safe ground near the spot are picked up. All survival modules pre-empt the task as usual. While a breeze run is
active the normal defence ignores breezes (the task fights them) and, in the breeze area, walks only to the task's safe
cells (next to another hostile, or away from a creeper) or stays where it is. Trial spawners and vaults are never broken.
A breeze run restarts itself after a death (`breeze.maxDeaths`); `resumeAfterDeath` never adds a second restart. The low-health
flee (and the task's own back-off) retreats in the breeze area only to the task's safe cells, away from the threats,
or stays put with the shield up. Breezes nearby are always fought, even with no visible, known or active trial spawner
(summoned breezes); "no spawner", "other mobs only" and "spawners inactive" end the run only after about 30 s without a
living breeze in range.

When all breeze/unknown spawners are on cooldown (vanilla 30 min; the bot can only estimate the rest - exactly if it saw
the cooldown start, else "up to 30 min") it waits there if `breeze.waitForCooldown` and the estimate fits into the time
limit, otherwise it finishes. Finishing (target reached, time limit, cooldown, gear problem, no progress for
`taskStallSeconds`) means: deposit at home (`breeze.depositAtEnd`, existing deposit) or walk home, then report rods,
keys, kills and deaths. A death cancels the run (with the death position in the report); with `breeze.maxDeaths` > 0
and `autoRespawn` it restarts 5 s after respawning (start checks apply again, so lost gear stops it); any command except
`status`/`help`/`hud` cancels that restart.

| Key (`breeze.*`) | Default | Meaning |
|---|---|---|
| `spot` | `null` | `{x, y, z, dimension}`, written by `setbreeze`. |
| `waitForCooldown` | `false` | Wait at the spot while all spawners are on cooldown. |
| `depositAtEnd` | `true` | Deposit at home when done. |
| `minHealthToEngage` | `14` | No fighting below this health (1-20). |
| `maxDeaths` | `0` | Deaths tolerated per run (0 = stop after any death). |
| `timeLimitMinutes` | `30` | Time at the spot, from the first arrival (1-600). |
| `minArmor` | `10` | Minimum armor points (0-30); a chestplate is always required. |

Events: `BREEZE_SPOT_SET`, `BREEZE_STARTED`, `BREEZE_REFUSED`, `BREEZE_TRAVEL distance= eta_s=`, `BREEZE_ARRIVED`,
`BREEZE_SPAWNER pos= state= mob=`, `BREEZE_ENGAGE id=`, `BREEZE_KILLED`, `BREEZE_LOOT item= count= total=`,
`BREEZE_EDGE`, `BREEZE_RETREAT`, `BREEZE_COOLDOWN remaining= action=wait|leave`, `BREEZE_DEATH deaths= max=`,
`BREEZE_RESTART`, `BREEZE_DONE ok= rods= keys= kills= deaths= reason=` (hits are logged as `ATTACKED minecraft:breeze`).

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
FARMBOT_EVENT FARMED pass=1 harvested=40 replanted=40
FARMBOT_EVENT BRED type=cow id=812
FARMBOT_EVENT KILLED type=cow id=815
FARMBOT_EVENT TPA_ACCEPTED from=Freonik command=tpaccept
FARMBOT_EVENT TRADE_ACCEPTED from=Freonik command=trade_accept_Freonik
FARMBOT_EVENT MSG_IGNORED from=Mallory reason=public_chat
FARMBOT_EVENT OUTGOING_BLOCKED command=tpaccept_Mallory reason=argument_'Mallory'_is_not_the_owner_or_a_token
FARMBOT_EVENT ORE_LAYER diamond y=-53
FARMBOT_EVENT CAVE_REGION y=-40 size=37 at=120,-40,-35
FARMBOT_EVENT ORE_FOUND diamond exposed=true at 118,-41,-33
FARMBOT_EVENT TOOL_LOW minecraft:diamond_pickaxe 380/1561
FARMBOT_EVENT TOOL_RETIRED minecraft:diamond_pickaxe 79/1561 armor=false
```

`ATTACKED` is logged for each melee hit made by the bot. Cancelled tasks (stop, replacement, death,
disconnect, dimension change) are reported as `TASK_FAILED ... reason=cancelled: <why>`. Every reply is
also logged as `FarmBot reply [<target>]: <text>`.

### Building

`./gradlew build` (Java 25). Baritone is compiled against `libs/baritone-api-fabric.jar`
(`compileOnly`); the 26.4 Baritone mod must be installed at runtime.
