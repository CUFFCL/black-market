# Admin guide

Everything staff need for daily operation is in one menu: **`/blackmarket admin`** (short: `/bm admin`).
No file editing and no Java are needed to run the Black Market or to manage its shop.

Changes made in the menu are saved at once and work without a restart.

## How the menus work

| Button | How to use it |
|---|---|
| ON / OFF switch (green or grey dye) | Click to switch |
| Number | Left-click = more, right-click = less, hold Shift = ten times the step. Press **Q** (the drop key) while pointing at it to type an exact value in chat |
| Text or colour | Click, then type the new value in chat. Type `cancel` to stop |
| Choice | Click for the next option |
| Arrow | Back |

When the menu asks you to type something, only you see the question and your answer; it is not sent
to chat.

## The categories

`/blackmarket admin` has seven categories. A category opens for staff with any of its permissions; every page
inside still checks its own permission.

| Category | What is in it | Permissions |
|---|---|---|
| **Market Control** | start, stop and time markets; Location Settings; Map Integration; Announcements; Merchant NPC; Merchant Looks | market, location, map, announcements, npc |
| **Black Market Items** | Add Items (the item manager), Manage Items (the shop editor), Rarity Categories, Shop Settings (with default prices), Stock Preview | shop |
| **Market Rarities & Spawns** | the market tiers with configured and effective chances, weights, all tier settings | events |
| **Secret Exchange** | status, Auction Items (Add, Manage, Rarity Categories, Selection Chances, Auction Settings), scheduling and timing, start or cancel, history | auction |
| **Dirty Money** | economy, player balances, player transfers | economy |
| **Rewards** | quests, First Finder rewards | quests, events |
| **Advanced Settings** | cinematic editor, auction NPCs and skins, arena setup, Mythic Arrival, performance, integration status, diagnostics, the rarity rules | auction, events, debug, status |

The item manager is described in [item-manager.md](item-manager.md). The pages:

1. **Market Control**: open a market now (at a safe random place, or exactly where you stand), close
   the running market, set the time of the next one, and change how often and how long markets run.
2. **Shop Editor**: all shop items. See below.
3. **Dirty Money**: daily earning limit, maximum balance, economy overview (money created and spent in
   the last 24 hours and 7 days, richest players), managing one player, minigame rewards.
4. **Quests**: switch quests on and off, change rewards and goals, how many quests are active.
5. **NPC Settings**: merchant name and skin, hologram, particles, sounds, decorations.
6. **Map Integration**: the search zone on the live map. See below.
7. **Announcements**: chat, action bar, boss bar, sound, spacing between lines, hint times.
8. **Location Settings**: where markets may appear. See below.
9. **Integration Status**: which other plugins are connected, and what is missing without them.
10. **Debugging and Diagnostics**: current state, performance numbers, the self-test, reload.
11. **Special Markets**: the market tiers, their chances, promises and looks; create a tier; preview a
    tier's stock privately.
12. **First Finder Rewards**: money (also per tier), reward items (click them in your inventory),
    commands, announcement, daily limit, cooldown.
13. **Underground Auction**: arena setup, auction items, scheduling and timing, the cinematic editor,
    NPCs and skins, history, start or cancel. See auction-setup.md.
14. **Player Transfers**: `/dirtymoney pay` on/off, smallest and largest transfer, the pause between two
    transfers and an optional daily sending limit (also under Dirty Money -> Player transfers).
15. **Mythic Arrival**: on/off, title, sound, delay, particles; how often it played or was skipped and why.
16. **Performance and Effects**: low-effects mode, particle budget, effect range, the TPS and tick-time
    thresholds, NPC / camera / participant limits, and the measurements.

Each category has its own permission, so helpers can be given only what they need (see the end of
this page).

## The merchant's title

The three lines above the merchant: its name, "Right-click to trade" and the time left, each at its own size, close
above the head, without a box behind the text. `/blackmarket admin` -> Market Control -> **Merchant NPC**: Hologram
(on/off), Hologram refresh, Hologram height (where the lowest line starts; 2.05 = just above the head) and
**Hologram background** (`none`: no box; `soft`: a faint dark glass; `default`: Minecraft's grey box). The texts,
colours and sizes are in config.yml, `merchant.hologram.lines` (`{text: "...", scale: 0.7}`, 1.0 = the size of a
player's name tag). There is no name tag or heart display on the merchant itself.

## Merchant looks

The merchant wears clothing that fits the region and climate where the market opens, with a few matching props.
`/blackmarket admin` -> **Market Control** -> **Merchant Looks** (permission `blackmarket.admin.npc`):

| Button | What it does |
|---|---|
| Regional looks | on: the look follows the region; off: always the fallback look |
| Regional props | on: props in the look's style; off: the classic props of config.yml |
| Fallback look | the look when nothing certain is known (normally the Black Market Trader) |
| Test look | every merchant gets this look, to try them out; **none** = chosen by region |
| Which look here? | the look a merchant would get where you stand, and why |
| Earth map | where the Earth lies on your map (see below) |
| Your regions | your own rectangles with a look of their own (mark corner 1, walk to the opposite corner, mark corner 2, type e.g. `old port europe`) |

The looks:

| Look | Where (Earth regions) | Clothing | Props |
|---|---|---|---|
| **Black Market Trader** (`default`, the fallback) | anywhere nothing else fits | a dark hooded travelling coat with violet trim | barrels, chest, soul lantern, violet rug |
| **Northern Traveller** (`northern`) | the Arctic, Antarctica, Greenland, Siberia, the far north of America; snow or ice anywhere | a heavy lined coat with a fur-edged hood, gloves, scarf, high boots | spruce crate, barrel, lantern, brown rug |
| **Desert Trader** (`desert`) | North Africa, the Middle East; desert and badlands biomes | a long light robe-coat with a sash and a light hood against sun and sand | decorated pot, sandstone, lantern, orange rug |
| **European Merchant** (`europe`) | Europe | a tailored travelling coat over a waistcoat, polished boots | barrel, crate, chest, lantern, red rug |
| **East Asian Merchant** (`east_asia`) | East Asia | a structured long jacket with a standing collar and side closure, muted colours | cherry and dark oak crates, barrel, lantern, dark rug |
| **South Asian Merchant** (`south_asia`) | South Asia | a long fitted coat with fine trim over light trousers | decorated pot, copper box, chest, lantern, red rug |
| **Steppe Trader** (`steppe`) | Central Asia, Mongolia | a warm belted long coat, sturdy boots | barrel, spruce crate, chest, lantern, brown rug |
| **Tropical Trader** (`tropical`) | Southeast Asia, the Caribbean, the Pacific islands; jungle biomes | light linen, rolled sleeves, a canvas satchel | bamboo, jungle crate, barrel, lantern, green rug |
| **Savanna Trader** (`savanna`) | Africa south of the Sahara; savanna biomes | an earth-toned travel coat with a woven band at the hem | acacia crate, decorated pot, chest, lantern, orange rug |
| **North American Trader** (`north_america`) | North America | a canvas work jacket, a neckerchief, jeans, boots | barrel, crate, chest, lantern, brown rug |
| **Latin American Trader** (`latin_america`) | Mexico, Central and South America | a travelling jacket with a woven striped band, warm colours | decorated pot, acacia crate, chest, lantern, red rug |
| **Oceania Traveller** (`oceania`) | Australia, New Zealand | light outdoor gear, a khaki shirt, a brimless cap | barrel, acacia crate, chest, lantern, grey rug |

**Setting up the Earth map (recommended on an Earth map).** Without it the climate decides (snow, desert, jungle,
savanna) and everything else gets the Black Market Trader. With it, the broad region decides. For a map in the
usual (equirectangular) projection, open **Earth map** and set the block X of the map's west edge (180 degrees
west) and east edge (180 degrees east), and the block Z of its north edge (90 degrees north) and south edge (90
degrees south): stand at each edge and press "Use my X / Z as the ... edge", or type the numbers (Q). Use edges
confirmed on your own map, never guesses. Then check a few places with **Which look here?**. The regions are coarse
on purpose; for exact borders add your own regions. Everything is also in `themes.yml` (looks, skins, props,
regions, climate rules), followed by `/blackmarket admin reload`.

The merchant has no name tag of its own (the hologram shows the name), so health hearts or other scores that
plugins show under player names do not appear over it either.

## Managing shop items (no code, no files)

### Adding an item

For many items at once, sorted by rarity for you, use **Black Market Items -> Add Items** (see
[item-manager.md](item-manager.md)). One item at a time still works in **Manage Items**:

1. Put the item in your inventory. It can be anything: a renamed and enchanted sword, an ItemEdit
   item, a custom-model item, a stack of 16 golden apples.
2. `/blackmarket admin` → **Black Market Items** → **Manage Items**.
3. **Click the item in your own inventory** (the lower half of the screen).
4. An exact copy is added to the shop and its editor opens. You keep your item.

The copy is complete: name, lore, enchantments, custom model data, attributes, "unbreakable" and data
stored by other plugins are all kept. A stack is sold as that stack: one purchase gives the whole stack.

### Editing an item

Click the item in the Shop Editor list:

| Button | Meaning |
|---|---|
| **Price** | Dirty Money for one purchase |
| **Stock per market** | Units for all players together in one market. Refilled for every market. Type `unlimited` for no limit |
| **Limit per player** | How many one player may buy in one market. Type `none` for no limit |
| **Rarity** | Common, Uncommon, Rare, Epic, Legendary, Mythic. Rarer items appear less often in a market and are shown in their rarity colour |
| **Category** | Players can filter the shop by category |
| **Enabled** | Disabled items are never sold, but stay in the list |
| **Featured** | Featured items are chosen first for a market and shown with a star |
| **Chance weight** | Higher = appears more often (together with the rarity) |
| **Rotation: ...** | Which rotations the item belongs to. Nothing selected = every rotation |
| **Replace with the item in my hand** | Swaps the item itself, keeps price and the rest |
| **Give me a copy** | Puts a copy in your inventory to check it |
| **Delete this item** | Removes it for good (asks first) |

A change applies immediately. If a market is open, the remaining stock of that market is not changed,
and a player who is looking at an old price cannot buy at that old price: the purchase is refused and
they see the new offer.

### Which items are on sale?

Each market sells a selection: **Shop settings** (button in the Shop Editor) → *Items per market*
(default 14) and *Featured places* (default 3). Featured items fill the featured places, the rest is
drawn at random by chance weight and rarity.

**Rotations** are named groups, for example `weekday` and `weekend`. Set the names in *Shop settings* →
*Rotation names*, then tick the rotations in each item's editor. Every market uses one rotation, in
turn or at random (*Rotation order*).

### What players see

Right-clicking the merchant opens the shop: their balance, the time left, the items with price, stock
left, their own limit and rarity. Sold-out items are shown as a barrier with "SOLD OUT". Buying asks
for confirmation (can be switched off in *Shop settings*).

If an item cannot be handed over (the server stopped at that moment), the player gets it on their
next join or with `/blackmarket claim`. Nobody pays without getting the item, and nobody gets an item
twice.

## The live map

`/blackmarket admin` → **Map Integration**.

- **Search zone stages**: each stage has a minute and a radius. Click a stage and type, for example,
  `10 1000` (from minute 10, radius 1,000). *Add a stage* and *Reset to the defaults* are below.
  A list that breaks the rules (a later stage must start later and be smaller) is refused.
- Colours, transparency and border width.
- **Show the exact place**: `NEVER` (default), `FINAL_MINUTES` or `AFTER_DISCOVERY`.
- **Preview on the map** draws all stages around **your own position** on a separate layer for two
  minutes. It never uses a real market, so it cannot give one away.

The centre of every circle is random. The merchant is always inside, never in the middle and never
on the edge. The real position is never sent to the map, to chat or to players.

Staff with `blackmarket.admin.location` can see the real position with `/blackmarket admin where`
(only they see the answer).

## Where markets may appear

`/blackmarket admin` → **Location Settings**.

- **Worlds** and an optional **fixed area** per world.
- **Forbid the area around me**: stand at spawn or in an event area, click, type a name and a radius.
- Size of the market area, headroom, allowed height difference, lowest and highest ground,
  *open sky required* (no caves or tree cover), distance to claims, spawn and players.
- **Find a safe place (test)** runs the real search and tells only you where it would be and how
  many places were refused, and why, with measured examples when it fails.
- **Check where I stand** shows what the search sees at your position: the world and its generator,
  whether the chunk is stored on disk, the heightmaps and the real surface, the blocks, Lands and
  WorldGuard, and whether a market would be allowed there and why not.

Lands claims and WorldGuard regions are always respected; there is no switch to ignore them in-game.

### Spawn spread (how often snowy land, a continent or the last spot is chosen)

**Location Settings** -> **Spawn spread**. Every safe place gets a weight; 1 is normal, 0.1 is ten
times less likely, 0 is never. Click a value to type a new one; it is saved in `config.yml` at once.

- **Snowy / frozen / ice-covered ground / other biomes**: the climate weights (default 0.1, 0.1, 0.1
  and 1). *Ice-covered ground* catches snowy land whose biome has an ordinary name, as on many
  imported Earth maps, by looking at the snow and ice blocks themselves.
- **Weighted areas**: rectangles with their own weight. *Everything south of me* and *Everything north
  of me* create one from where you stand (to the edge of the search area), so the edge of Antarctica
  is taken from your own map instead of a guess. *Add by coordinates* takes
  `name min-x max-x min-z max-z weight`. Click an area to change its weight, right-click to remove it (with a confirmation).
- **Biome rules**: your own weight for one biome or a pattern (`earthmap:antarctica 0.02`,
  `*glacier* 0.05`). *A rule for the biome where I stand* fills in the biome you stand in.
- **Recent markets**: how many are remembered, the distance to keep, and the weight inside it.
- **Pool weight, maximum candidates, fallback**: how many safe places are compared per search and
  what happens when only low-weight places exist (`ACCEPT` or `POSTPONE`).
- **Weight of where I stand**: the weight of your position and the rule behind each factor.
- **Spawn preview (10 searches)**: runs ten real searches without opening a market and tells only you
  where they went, by climate rule, by weighted area and from north to south.
- **Where the last markets were**: the market history with biome and weight.

A good way to tune: stand in Antarctica, click *Weight of where I stand*. If it does not say
`snow- or ice-covered ground` or a snowy/frozen biome, add a weighted area or a biome rule. Then run
the spawn preview (or `/blackmarket admin search 25` in the console) and look at the north-to-south
bands.

## Commands

### Players

| Command | What it does |
|---|---|
| `/blackmarket` | Is a market open? Search radius and time left, and how to use `/map` |
| `/blackmarket when` (`/bm when`) | How long until the next market, or until the open one closes (a countdown only, for everybody), and whether it is guaranteed |
| `/blackmarket auction [join\|leave\|info\|bid [amount]\|skip\|intro on\|off\|effects low\|normal]` | The Underground Auction |
| `/blackmarket quests` | Daily and weekly quests; click a finished quest to collect the reward |
| `/blackmarket claim` | Collect paid items that could not be delivered |
| `/blackmarket notify on\|off` | Black Market announcements on or off for yourself |
| `/blackmarket help` | Command list |
| `/dirtymoney` | Your balance and what you earned today |
| `/dirtymoney pay <player> <amount>` (`/dm pay`) | Send your own Dirty Money to another player (online, or offline if they played here before) |
| `/dirtymoney help` | The Dirty Money commands |
| `/dirtymoney history` | Your latest balance changes |
| `/dirtymoney top` | Highest balances |
| `/dirtymoney exchange <amount>` | Buy Dirty Money with server money. Only when staff switched the exchange on |

There is deliberately no command to send Dirty Money to another player.

### Staff

| Command | Permission | What it does |
|---|---|---|
| `/blackmarket admin` | `blackmarket.admin` | The admin menu |
| `/blackmarket admin spawn [tier]` | `blackmarket.admin.market` | Open a market at a safe random place (of a given tier) |
| `/blackmarket admin spawn here` | `blackmarket.admin.market` | Open a market exactly where you stand (no safety checks) |
| `/blackmarket admin despawn` | `blackmarket.admin.market` | Close the running market |
| `/blackmarket admin schedule <minutes>` | `blackmarket.admin.market` | Next market in that many minutes |
| `/blackmarket admin where` | `blackmarket.admin.location` | The merchant's real position, told only to you |
| `/blackmarket admin preview` | `blackmarket.admin.map` | Preview the search zones on the live map |
| `/blackmarket admin shop` | `blackmarket.admin.shop` | Open the shop (market open) or the Shop Editor |
| `/blackmarket admin search [n]` | `blackmarket.admin.location` | Run the real location search without opening a market, and explain the result. With `n` (up to 25): a spawn preview of n searches, summarised by climate rule, weighted area and north-to-south band |
| `/blackmarket admin history [n]` | `blackmarket.admin.location` | The last markets with date, place, biome, spawn weight and how they ended (staff only: it shows positions) |
| `/blackmarket admin terrain [world x z]` | `blackmarket.admin.location` | What the search sees where you stand (or at a position): stored chunks, heightmaps, blocks, biome key, snow share, claims, the spawn weight with the rule that applies, and the verdict |
| `/blackmarket admin auction start [ids]\|cancel\|schedule <minutes>\|history [n]\|items\|additem <start> <raise> [rarity]` | `blackmarket.admin.auction` | The auction |
| `/blackmarket setup ...` | `blackmarket.admin.auction` | The auction arena (see auction-setup.md) |
| `/blackmarket setup import <name> [world]` | `blackmarket.admin.auction` | Copy a prepared arena (into `[world]` when the world has another name) (positions, seating, lighting cues, timeline) from `arenas/<name>.yml`; backs up auction.yml, keeps the arena disabled. Bundled: `obsidian_exchange_v2`, `obsidian_exchange` |
| `/blackmarket setup repair [confirm\|undo]` | `blackmarket.admin.auction` | Chair positions that differ from the arena file: list them (changes nothing), repair them with a backup, or undo |
| `/blackmarket setup test [stop]` | `blackmarket.admin.auction` | The whole auction experience for you alone (seated, camera, reveal, bidding opens; no money); `stop` aborts it |
| `/blackmarket setup cinematic [check\|apply\|undo]` | `blackmarket.admin.auction` | Which timeline is used; `check` the camera path in your hall (overlaps, rushed moves, anything in the way); `apply` the current cinematic (auction.yml backed up first); `undo` it |
| `/blackmarket admin status` | `blackmarket.admin.debug` | State, performance, plugin timings, entities, tasks, connected plugins |
| `/blackmarket admin selftest` | `blackmarket.admin.debug` | Checks storage, item saving, zone maths and the live map |
| `/blackmarket admin reload` | `blackmarket.admin.debug` | Read all files again. A running market keeps running |
| `/dirtymoney balance <player>` | `blackmarket.money.others` | Another player's balance |
| `/dirtymoney admin give <player> <amount>` | `blackmarket.admin.economy` | Add Dirty Money |
| `/dirtymoney admin remove <player> <amount>` | `blackmarket.admin.economy` | Remove Dirty Money (refused if the balance is too low) |
| `/dirtymoney admin set <player> <amount>` | `blackmarket.admin.economy` | Set a balance |
| `/dirtymoney admin history <player>` | `blackmarket.admin.economy` | A player's latest balance changes |

Amounts are whole numbers from 1 to 1,000,000,000. Every staff change is written to the server log
with the name of the staff member, and to the player's history.

### Console only (for Skripts and other plugins)

`bmreward`, `bmquest` and `bmannounce` only work from the console. See [integrations.md](integrations.md).

## Permissions

All permissions are normal Bukkit permissions; manage them with LuckPerms.

| Permission | Default | Meaning |
|---|---|---|
| `blackmarket.shop` | everyone | Trade with the merchant |
| `blackmarket.quests` | everyone | Open the quest menu |
| `blackmarket.notify` | everyone | Receive announcements |
| `blackmarket.when` | everyone | `/blackmarket when` |
| `blackmarket.auction` | everyone | Join and bid at the auction |
| `blackmarket.firstfinder.exempt` | op | Never takes a first finder reward |
| `blackmarket.admin.events` | op | Special Markets, First Finder Rewards, Mythic Arrival |
| `blackmarket.admin.auction` | op | The auction (setup, items, start/cancel) and building in the auction room |
| `blackmarket.money.exchange` | everyone | Use the exchange, when it is switched on |
| `blackmarket.money.pay` | everyone | `/dirtymoney pay` |
| `blackmarket.money.others` | op | See other players' balances |
| `blackmarket.teleport.bypass` | op | Teleport into the protected area around the merchant |
| `blackmarket.reveal.exempt` | nobody | Never announced by the optional buyer reveal |
| `blackmarket.admin` | op | Open the admin menu |
| `blackmarket.admin.market` | op | Market Control |
| `blackmarket.admin.shop` | op | Shop Editor |
| `blackmarket.admin.economy` | op | Dirty Money and `/dirtymoney admin` |
| `blackmarket.admin.quests` | op | Quests |
| `blackmarket.admin.npc` | op | NPC Settings |
| `blackmarket.admin.map` | op | Map Integration |
| `blackmarket.admin.announcements` | op | Announcements |
| `blackmarket.admin.location` | op | Location Settings, and seeing the merchant's real position |
| `blackmarket.admin.status` | op | Integration Status |
| `blackmarket.admin.debug` | op | Diagnostics, self-test, reload |
| `blackmarket.admin.*` | op | All of the above |

Example for a shop manager who may only edit items:

```
/lp group shopmanager permission set blackmarket.admin true
/lp group shopmanager permission set blackmarket.admin.shop true
```

## Good to know

- **Only one market exists at a time.** Opening a second one is refused.
- **Restart during a market**: it continues afterwards at the same place with the same circles
  (switch: *Market Control* → *Resume after restart*). If the market's time ran out while the server
  was down, it is closed instead.
- **Teleport protection**: `/tpa`, `/home`, `/warp`, `/back` and other plugin teleports to within 150
  blocks of the merchant are blocked. Players who already found the merchant, and players a minigame
  took away from there, can teleport back. Ender pearls and portals are normal gameplay.
- **Buyer reveal** is off. If you switch it on in `config.yml`, a buyer of a Legendary or Mythic item
  has their rough position (within about 150 blocks) announced once, 30 seconds later, and never while
  they stand in claimed or protected land.
- **Daily limits** stop farming: by default a player can earn at most 200 Dirty Money per day from
  minigames. A second, overall limit (500 per day) also covers quest rewards when that is switched on
  in *Quests*. Money given by staff never counts.
