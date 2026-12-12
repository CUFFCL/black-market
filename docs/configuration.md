# Configuration

All files are in `plugins/BlackMarket/`. They are created with comments on the first start.

| File | Contains |
|---|---|
| `config.yml` | Market timing, locations, merchant, teleport protection, economy, announcements, hints |
| `map.yml` | The live map search zone |
| `shop.yml` | Shop menu and rotation settings (the items themselves are in the database) |
| `quests.yml` | Quests |
| `rewards.yml` | Dirty Money for minigames |
| `integrations.yml` | Switches and options for other plugins |
| `messages.yml` | Every text players see |
| `events.yml` | Market tiers, first finder rewards, the Mythic arrival, effect budgets |
| `auction.yml` | The Underground Auction: schedule, timing, anti-sniping, inventory safety, arena, NPCs, cinematic |
| `blackmarket.db` | The database: balances, shop items, stock, purchases, quest progress, event state |

## Files and the in-game menu work together

- Almost every setting can be changed in `/blackmarket admin`. A change made there is written to the
  right file immediately and applied without a restart.
- After editing a file by hand, run `/blackmarket admin reload`.
- **A change in the menu never overwrites an edit you made by hand**: if the file changed on disk, it
  is read again first, and only the one setting you clicked is changed.
- **A file with a syntax error is never overwritten.** The menu reports the problem and keeps using the
  last good values until you fix the file.
- A setting that is missing from your file uses the default, so files from an older version keep working.
- Invalid values are reported in the console and in *Map Integration* / *Diagnostics*, and a safe
  default is used instead.

Formats: text uses [MiniMessage](https://docs.advntr.dev/minimessage/format.html)
(`<red>`, `<bold>`, `<gradient:#ff0055:#8a2be2>`). Minutes may be fractions (`0.5` = 30 seconds).

## config.yml

### General

| Setting | Default | Meaning |
|---|---|---|
| `timezone` | empty | Time zone of the daily and weekly quest resets and the market schedule. Any IANA zone (`Europe/London`, `America/New_York`...). Summer and winter time are handled automatically. Empty or invalid = the server's own time zone (an invalid value is reported at startup) |
| `map-url` | *(empty)* | Link shown by `/blackmarket` while a market is open |

### market

| Setting | Default | Meaning |
|---|---|---|
| `auto-events` | `true` | Markets appear by themselves |
| `interval-min-minutes` / `interval-max-minutes` | `180` / `300` | Time between two markets: random between these |
| `duration-minutes` | `30` | How long a market stays open |
| `min-players` | `1` | No market starts with fewer players online |
| `spawn-chance` | `1.0` | Chance that a timer really opens a market |
| `retry-minutes` | `5` | Wait after "no safe place found" |
| `closing-seconds` | `3` | Time between "closed" and the merchant disappearing |
| `discovery-radius` | `12` | How close counts as "found" |
| `announce-discovery` | `true` | Tell everyone who found it first (never where) |
| `resume-after-restart` | `true` | A running market continues after a restart |
| `show-next-spawn` | `false` | `/blackmarket` tells players when the next market is due |

### location

| Setting | Default | Meaning |
|---|---|---|
| `worlds` | `[world]` | Worlds where markets may appear |
| `use-world-border` / `border-margin` | `true` / `64` | Stay inside the world border, with a margin |
| `bounds.<world>` | none | Optional rectangle: `{min-x, max-x, min-z, max-z}` |
| `max-attempts` | `60` | Places tried before the event is postponed |
| `generate-chunks` | `false` | `false` (recommended, and right for any pre-built map): only chunks that are stored on disk are used, loaded or not. `true`: the search may also create chunks; only for worlds whose generator creates the real terrain |
| `max-new-chunks-per-search` | `48` | Most chunks one search may generate or finish (only with `generate-chunks: true`) |
| `footprint-radius` | `3` | Blocks around the merchant that must be free and safe (3 = 7×7) |
| `headroom` | `4` | Free blocks above the ground |
| `max-height-difference` | `2` | Largest height difference inside the market area |
| `max-drop` | `4` | Largest drop right next to the market area |
| `min-y` / `max-y` | `50` / `200` | Allowed ground height |
| `require-sky` | `true` | Open sky: no caves, overhangs or tree cover |
| `claim-buffer-blocks` | `16` | Distance kept to claims and protected regions |
| `min-distance-from-spawn` | `200` | Distance kept to the world spawn |
| `min-distance-from-players` | `0` | Distance kept to players (0 = no rule) |
| `denied-biomes` | oceans, rivers, beaches | `*ocean` matches every biome containing "ocean" |
| `exclusions` | none | Circles where markets never appear: `{name, world, x, z, radius}` |

**Where candidates come from.** The search lists the world's region files (`r.X.Z.mca`, off the
server thread, cached for ten minutes) and takes candidates from chunks that are really stored,
filled region files first. A map that covers a small part of a huge world border is found without any
setting. `bounds` and the world border still limit the search; they are not needed to find the map.

With `generate-chunks: true` half of the candidates may be new places: anywhere inside `bounds` or a
non-default world border, or, when neither is set, only next to existing terrain. If three newly
generated places in a row turn out to be empty, the world's generator evidently creates no terrain and
generation stops for that world for 30 minutes.

**Reasons a place is refused** (shown by `/blackmarket admin search`, `terrain` and in the log):

| Reason | Meaning |
|---|---|
| `EMPTY_CHUNK` | No ground at all in the column: an empty (void) chunk. No Y limit can change this |
| `KNOWN_EMPTY` | Only region files already found empty or unfinished were left to try |
| `TOO_LOW` / `TOO_HIGH` | There is ground, below `min-y` / above `max-y` (or too close to the build limit) |
| `NOT_GENERATED` | The chunk is not stored on disk and may not be generated |
| `UNFINISHED_CHUNK` | The chunk is stored but is not a finished chunk (the ring the server keeps around generated terrain) |
| `CHUNK_NOT_LOADED` | A chunk was not in memory when the place was examined; nothing was concluded |
| `HEIGHTMAP_INVALID` | The stored heightmaps contradict the blocks and the surface could not be established |
| `WEIGHT_ZERO` | The place is safe, but its spawn weight is 0 (a biome rule, category, weighted area or recent-market rule set to 0) |
| `WEIGHED_OUT` | The place is safe but has a weight below 1 and lost its draw this time; it is kept aside as a fallback |
| `CLAIMED` / `PROTECTED_REGION` | Lands claim / WorldGuard region, or closer than `claim-buffer-blocks` |
| `OUT_OF_BOUNDS`, `EXCLUDED`, `NEAR_SPAWN`, `NEAR_PLAYER` | Outside the search area, in a forbidden zone, too close to spawn or a player |
| `BIOME`, `UNEVEN`, `LIQUID`, `HAZARD`, `UNSAFE_GROUND`, `OBSTRUCTED`, `COVERED`, `CLIFF` | The terrain itself |

The surface of a column is taken from the stored heightmap only when the blocks agree with it;
otherwise the column is read from the top. Imported maps with missing or wrong heightmaps therefore
work, and `/blackmarket admin terrain` shows both values.

A place is refused when any block of the market area is water, lava, a hazard (magma, cactus, fire,
campfire, powder snow, berry bush, dripstone, cobweb), not solid, leaves, ice or farmland, when
something blocks the headroom, when lava is next to it, or when there is a deep drop beside it.

### location: spawn spread

Taking the first safe place found would make a region's chance simply its share of the safe land, and on
an Earth map that favours the poles: an equirectangular map stretches Antarctica over the full width of the
map, and flat, treeless, dry snow passes every safety check. Instead every safe place gets a
**spawn weight**, and the weight decides how likely it is chosen:

```
weight = climate x weighted areas x recent markets
```

| Setting | Default | Meaning |
|---|---|---|
| `spawn-weights.snowy-biomes` | `0.10` | Climate weight of biomes matching `snowy-patterns` |
| `spawn-weights.frozen-biomes` | `0.10` | Climate weight of biomes matching `frozen-patterns` |
| `spawn-weights.ice-covered-ground` | `0.10` | Climate weight when snow or ice covers the ground, whatever the biome is called |
| `spawn-weights.ice-covered-share` | `0.5` | Share of the market area that must be snow or ice to count as ice-covered |
| `spawn-weights.other-biomes` | `1.0` | Climate weight of everything else |
| `spawn-weights.snowy-patterns` | `*snow*`, `grove`, `jagged_peaks` | Biome names that count as snowy |
| `spawn-weights.frozen-patterns` | `*frozen*`, `*ice*`, `*glacier*`, `*polar*`, `*arctic*`, `*tundra*` | Biome names that count as frozen |
| `spawn-weights.biomes` | none | Staff rules for single biomes: `"pattern": weight`. The first matching rule decides the climate weight, before the categories |
| `weighted-areas` | none | Rectangles with their own weight: `{name, world, min-x, max-x, min-z, max-z, weight}`. Overlapping areas multiply |
| `recent-locations.remember` | `8` | How many of the last markets are remembered (read from the market history, so it survives restarts) |
| `recent-locations.min-distance` | `1000` | A place within this many blocks of a remembered market... |
| `recent-locations.weight` | `0.05` | ...gets this weight. `0` = never there; `min-distance: 0` switches the rule off |
| `selection.pool-weight` | `2.0` | Places are collected until their weights add up to this, then one is drawn |
| `selection.max-candidates` | `8` | At most this many places are collected per search |
| `selection.fallback` | `ACCEPT` | When every safe place found weighs less than `fallback-min-weight`: `ACCEPT` chooses among them anyway (by weight); `POSTPONE` tries again after `market.retry-minutes` |
| `selection.fallback-min-weight` | `0.5` | See `fallback` |
| `selection.max-postpones` | `2` | With `POSTPONE`: after this many postponements in a row the next search accepts |

A weight of `1` is normal, `0` disables, `0.1` means ten times less likely than a normal place of the
same size. Weights above 1 (up to 100) make a place more likely. Everything can also be changed
in-game: `/blackmarket admin` -> **Location Settings** -> **Spawn spread**. All keys are optional: a
config file without them uses the defaults above.

**Biome patterns.** `*` stands for any text. A pattern without `namespace:` matches the biome name in
every namespace (`minecraft:`, `terralith:`, a map's own), so `*glacier*` matches `minecraft:glacier`
and `earthmap:south_glacier`. A pattern with a namespace must match the whole key:
`"earthmap:antarctica": 0.02`. When a biome matches several categories the lowest weight applies; a
staff rule in `biomes` always wins. `denied-biomes` still works as before: those biomes are refused
outright.

**Ice-covered ground.** Imported Earth maps often give snowy land an ordinary biome such as `plains`.
The market area is therefore also checked for snow and ice blocks (snow, snow blocks, powder snow, ice,
packed and blue ice) on the surface or the block above it. When at least `ice-covered-share` of it is
snow or ice, `ice-covered-ground` applies.

**How the weight is used.** A place with a weight below 1 takes part with a probability equal to its
weight; otherwise it is set aside (`WEIGHED_OUT`). Places that take part are collected until their
weights add up to `pool-weight` or `max-candidates` were collected, and one of them is drawn in
proportion to its weight. The probability of a region therefore becomes its safe area times its
weight: with the defaults, snowy land is about ten times less likely than other land of the same
size. It stays possible: a weight above 0 never turns into "never". When the attempts run out first,
the choice is made among the places found, including those set aside. A search still examines at most
`max-attempts` places, and candidates are spread over all stored region files, not the first ones.

**Weights never bypass safety.** Claims, WorldGuard regions, exclusions, spawn distance and every
terrain rule are checked first; the weight only chooses among places that already passed.

**Weighted areas** are for maps whose biomes do not tell. Use coordinates confirmed on your own map
(stand at the edge and read F3, or use the in-game buttons "everything south/north of me"), never
coordinates guessed from another map.

`/blackmarket admin terrain` shows, for the place where you stand: the biome key, the snow share and
the weight with the rule that produced it, for example
`Spawn weight: 0.005 = climate 0.1 (snow- or ice-covered ground (100% of the market area)) x area 0.05 (antarctica x0.05) x recent 1 (no recent market nearby)`.
`/blackmarket admin search 20` runs 20 searches without opening a market and summarises where they
would have gone: by climate rule, by weighted area, and in bands from north to south.

### merchant

| Setting | Default | Meaning |
|---|---|---|
| `name` | The Underground Merchant | Name above the merchant |
| `skin` | *(empty)* | FancyNpcs skin: a player name or skin URL |
| `fallback-entity` | `WANDERING_TRADER` | Mob used without FancyNpcs |
| `turn-to-player` | `true` | The NPC looks at players (FancyNpcs) |
| `hologram.enabled` / `height` / `update-seconds` | `true` / `2.05` / `5` | The title above the merchant; `height` is where its lowest line starts, in blocks above the feet |
| `hologram.background` | `none` | `none` (no box), `soft` (a faint dark glass), `default` (Minecraft's grey box) or `#AARRGGBB` |
| `hologram.shadow` | `true` | A thin shadow under the letters (readable on sand and snow) |
| `hologram.lines` | three lines | Top to bottom, `{text: "...", scale: 0.9}`; `scale` 1.0 = a name tag's size; `<time>` is the time left, `<tier>` the tier. Plain text lines also work (the first at 0.9, the rest at 0.65). The text is always fully lit |
| `effects.particles` / `particle` / `particle-count` | `true` / `WITCH` / `8` | Particles, once a second, only while a player is within `range` |
| `effects.range` | `32` | Distance for particles and sounds |
| `effects.ambient-sound` / `ambient-interval-seconds` | portal ambient / `8` | Ambient sound; interval 0 = off |
| `effects.spawn-sound` / `despawn-sound` | | Sound keys; empty = none |
| `effects.spawn-lightning` | `false` | A harmless lightning effect on arrival (visible from far away) |
| `decorations.enabled` | `true` | Props around the merchant |
| `decorations.blocks` | barrels, lantern, chest, carpet | `{block, x, y, z, scale}`, at most 16. Display entities: no block in the world is changed |

### teleport-protection

| Setting | Default | Meaning |
|---|---|---|
| `enabled` | `true` | |
| `radius` | `150` | Protected distance around the merchant |
| `block-into` | `true` | Block teleports into the area |
| `block-out-of` | `false` | Block teleports out of the area |
| `causes` | `[COMMAND, PLUGIN, UNKNOWN]` | Kinds of teleport covered. Ender pearls, chorus fruit and portals are not listed on purpose |
| `allow-return` | `true` | Players who found the market, or were taken away by a teleport, may come back |

### buyer-reveal (off by default)

| Setting | Default | Meaning |
|---|---|---|
| `enabled` | `false` | Announce a buyer's rough position after a valuable purchase |
| `min-rarity` | `LEGENDARY` | Only for items of this rarity or higher |
| `delay-seconds` | `30` | Delay before the announcement |
| `accuracy-blocks` | `150` | The announced position is off by up to about two thirds of this |
| `respect-protection` | `true` | Nothing is announced while the buyer is in claimed or protected land |

### economy

| Setting | Default | Meaning |
|---|---|---|
| `currency-name` | Dirty Money | |
| `max-balance` | `1000000000` | No balance can pass this |
| `daily-earn-cap` | `500` | Most Dirty Money a player can earn per day from minigames (and from quests when `quests.yml` → `count-towards-daily-cap` is on). 0 = no limit |
| `history-size` | `10` | Lines shown by `/dirtymoney history` |
| `transfers.enabled` | `true` | `/dirtymoney pay` between players |
| `transfers.min-amount` | `1` | Smallest transfer |
| `transfers.max-amount` | `100000` | Largest single transfer; 0 = only the recipient's maximum balance limits it |
| `transfers.cooldown-seconds` | `10` | Pause between two transfers of one player (kept when they leave and join again) |
| `transfers.daily-limit` | `0` | Most one player may send per day in total, counted in the database; 0 = no limit |

### announcements and hints

| Setting | Default | Meaning |
|---|---|---|
| `announcements.chat` / `actionbar` / `bossbar` | `true` / `false` / `false` | Where announcements appear |
| `announcements.bossbar-update-seconds` | `5` | |
| `announcements.sound` / `sound-volume` | chime / `0.7` | Empty = no sound |
| `announcements.min-gap-seconds` | `3` | Black Market lines are at least this far apart |
| `announcements.duplicate-seconds` | `30` | The same line is not repeated within this time |
| `announcements.stale-seconds` | `60` | A line that waited longer is dropped |
| `announcements.max-queue` | `8` | More waiting lines: the least important is dropped |

Only the Black Market's own lines are managed. Chat from other plugins and Skripts is never touched.

A `hints:` section from older files is ignored.

## themes.yml and merchant.themes

The merchant's regional looks. config.yml `merchant.themes`: `enabled` (true), `fallback` (default), `props` (true),
`override` ("" or "none" = chosen by region; a look's name = every merchant gets it). `merchant.skin` is used when
regional looks are off.

| themes.yml key | Meaning |
|---|---|
| `themes.<name>` | `name` (shown to staff), `climate` (ANY, COLD, TEMPERATE, WARM, HOT: what the clothing is for), `skins` (FancyNpcs skins, one per market), `props` (at most 8 display entities: `block`, `x`, `y`, `z`, `scale`) |
| `earth-map` | `world`, `west-x`, `east-x`, `north-z`, `south-z`: the map's edges in blocks (equirectangular); `world: ""` = not used |
| `earth-regions` | `{name, lat: [south, north], lon: [west, east], theme}` in degrees; the first match wins |
| `regions` | `{name, world, min-x, max-x, min-z, max-z, theme}`: your own rectangles, checked first |
| `climate.<cold, hot-dry, hot-wet, savanna>` | `biomes` (patterns, `*` = any text) and the `theme` for that climate; snow or ice under the merchant is always cold |

## events.yml

Every key is explained in the file itself; everything is also in the admin menu.

| Section | What |
|---|---|
| `tiers.<name>` | `enabled`, `display-name`, `color`, `weight` (chance = weight / sum of enabled weights), `duration-minutes` (0 = normal), `rotation` ("" = normal cycle), `min-item-rarity`, `guaranteed-rarity` (NONE or a rarity), `merchant-name`, `merchant-skin`, `announcement` (message key), `sound`, `effects`, `arrival-cinematic`, `map-color`, `fallback` |
| `first-finder` | `enabled` (true), `money` (25), `announce` (true), `commands` ([]; `<player>`, `<uuid>`, `<tier>`), `daily-limit` (3), `cooldown-minutes` (0), `staff-placed-markets` (false), `tiers.<name>.money` / `.commands` |
| `mythic-arrival` | `enabled`, `title`, `subtitle`, `sound`, `delay-seconds` (3), `particles` (60, in total) |
| `performance` | `low-effects` (false), `min-tps` (18.0), `max-mspt` (45), `particle-budget-per-second` (200), `effect-range` (48) |

Defaults of the tiers: normal 75 (no promise), rare 19 (a Rare item), legendary 5 (a Legendary item,
nothing below Uncommon), mythic 1 (a Mythic item, nothing below Rare, arrival cinematic). Fallbacks:
mythic → legendary → rare → normal.

## rarity.yml

The automatic rarity suggestions of the item manager (see [item-manager.md](item-manager.md)). It never changes
saved items.

| Key | Meaning |
|---|---|
| `thresholds` | points for uncommon (10), rare (22), epic (38), legendary (58), mythic (80); must increase |
| `review-margin` | a suggestion within this many points of a border is marked "Needs review" (3) |
| `rules` | `{material, name, lore, plugin, model, rarity}`; the first match wins; `*` is a wildcard in `material` |
| `materials` | points per material pattern (the highest matching pattern counts) |
| `vanilla-rarity` | points for the game's own item rarity |
| `enchantments` | `per-level` 3, `over-max` 8 per level above the game's maximum, `treasure` 6, `curse` -4, `max-points` 50 |
| `custom` | `attribute-modifier` 6 (`max-attribute-points` 24), `custom-name` 3, `lore-line` 1, `custom-model` 6, `unbreakable` 8, `plugin-data` 4, `unknown-custom-cap` EPIC |
| `keywords` | words in the name or lore and their points (mythic 16, legendary 12, ...) |
| `default-prices` | `shop.<rarity>` (50 ... 6000), `auction-start.<rarity>` (100 ... 12000), `auction-raise-percent` (10) |

## auction.yml `selection`

| Key | Meaning |
|---|---|
| `selection.mode` | `SEQUENTIAL` (default: the first enabled items in order) or `WEIGHTED_RANDOM` |
| `selection.rarity-weights.<rarity>` | common 35, uncommon 25, rare 20, epic 12, legendary 6, mythic 2; only used by WEIGHTED_RANDOM |

## auction.yml

| Section | What |
|---|---|
| `enabled` | Public auctions (also needs a valid, enabled arena) |
| `schedule` | `auto` (false), `interval-min-minutes` / `interval-max-minutes` (360/720), `min-players` (3) |
| `join` | `window-seconds` (90), `reminders` ([30]), `max-participants` (40), `blocked-worlds` |
| `timing` | `bidding-seconds` (60), `winner-seconds` (5), `cooldown-seconds` (10), `lots-per-auction` (1), `going-at-seconds` ([10]) |
| `anti-sniping` | `enabled` (true), `window-seconds` (10), `extend-seconds` (10), `max-extensions` (6) |
| `bidding` | `show-highest-bidder` (true), `quick-raises` ([1, 2, 5, 10] times the minimum raise) |
| `inventory-safety` | `trust-unverified-inventory-plugin` (false: fail closed), `require-separate-group` (false) |
| `arena` | Positions as `"x y z yaw pitch"`, set with `/blackmarket setup`; `radius`, `protect`, `enabled` |
| `npcs` | `use-fancynpcs`, `max` (8), per role `name` and `skin`, photographer `prop` |
| `cinematic` | `enabled`, `camera-mode` (CAMERA or NONE; SPECTATOR = CAMERA), `hide-hands` (true: the participant's own first-person arm and held items are not drawn on their screen at the auction; false: they stay visible), `pacing` (1.0; 1.25 = a quarter slower and longer), `max-seconds` (30: a pacing above 1 never makes the introduction longer), `camera` (`max-turn-per-second` 75, `max-blocks-per-second` 10: limits for the checks), `max-camera-viewers` (100), `skip` (`enabled` false, `gesture` DOUBLE_SNEAK, `double-sneak-ms` 450), `effects` (`enabled`, `beam`, `beam-height`, `max-particles-per-event` 900), `display-turn-seconds`, `display-scale`, `flash-interval-seconds`, `timeline` |
| `hud` | `style`: BOSSBAR (lot, highest bid, next bid, time; once a second) or ACTIONBAR |
| `bidding` | `major-bid` (0 = off): bids from this amount get a short highlight for the room |

See auction-setup.md for the room and the timeline.

### auction.yml `seating.sit` and `lights`

```yaml
seating:
  sit: true            # the audience positions are chairs; players ride an invisible mount on them
  sit-height: 0.475    # mount height above the chair block (0.475 = on the seat of a bottom-half stair)
lights:                # lighting cues for the LIGHTS timeline step
  stage:
    rest: "off"        # the state the room returns to after every presentation
    blocks:
      - "0 72 -9 minecraft:light[level=15,waterlogged=false] | minecraft:light[level=11,waterlogged=false]"
```

Both come from an imported arena file. A light group changes at most 128 blocks, without block physics.

### auction.yml `seating`

```yaml
seating:
  enabled: true
  groups:
    - name: "Row 1 centre (inner)"   # shown in messages and diagnostics
      seats: 6                       # the next 6 audience spots, in arena.audience order
      always: true                   # shown also when nobody is there
      blocks:                        # "x y z <shown block state> | <hidden block state>"
        - "-2 64 -4 minecraft:dark_oak_stairs[facing=south,half=bottom,shape=straight,waterlogged=false] | minecraft:air"
```

Groups take the audience spots in order: the first group the first `seats` spots, the next group the
spots after those, and so on. Usually written by `/blackmarket setup import` from an arena file (see
auction-house/README.md), not by hand. Without a `seating` section, or with `enabled: false`, nothing
changes in the room.

## map.yml

| Setting | Default | Meaning |
|---|---|---|
| `enabled` | `true` | Show the search zone on the live map |
| `layer.label` | Black Market Hunt | Name in the map's layer list |
| `layer.show-controls` / `default-hidden` | `true` / `false` | Players can switch the layer; visible by default |
| `layer.priority` / `z-index` | `50` / `250` | Order in the list and drawing order |
| `stages` | 0: 2000, 10: 1000, 20: 450, 25: 200 | `{at-minutes, radius}` |
| `style.fill-color` / `fill-opacity` | `#8A2BE2` / `0.25` | |
| `style.stroke-color` / `stroke-opacity` / `stroke-weight` | `#FF3355` / `0.9` / `3` | |
| `randomization.min-center-offset` / `max-center-offset` | `0.15` / `0.85` | The merchant is between these shares of the radius away from the circle centre |
| `tooltip.title` | Black Market search zone | |
| `tooltip.show-remaining-time` / `show-next-reduction` | `true` / `true` | |
| `tooltip.refresh-seconds` | `60` | How often the times in the tooltip are refreshed. 0 = never |
| `reveal-exact-location` | `NEVER` | `NEVER`, `FINAL_MINUTES` or `AFTER_DISCOVERY` |
| `reveal-final-minutes` | `2` | For `FINAL_MINUTES` |
| `announce-zone-changes` | `true` | Chat line when the zone shrinks |
| `preview-seconds` | `120` | How long a staff preview stays on the map |

Stage rules: the first stage starts at minute 0; each later stage starts later and has a smaller
radius. A list that breaks the rules is not used (the defaults are used and the problem is reported).
A stage that starts after the market has closed is never shown. Stages apply to the next market.

## shop.yml

| Setting | Default | Meaning |
|---|---|---|
| `gui.title` | Black Market | |
| `gui.confirm-purchases` | `true` | Ask before buying |
| `gui.click-cooldown-ms` | `300` | Shortest time between two shop clicks |
| `rotation.slots` | `14` | Items on sale in one market |
| `rotation.featured-slots` | `3` | Places reserved for featured items |
| `rotation.names` | `[default]` | Named rotations |
| `rotation.order` | `SEQUENTIAL` | or `RANDOM` |
| `editor.default-price` | `100` | Starting price of an item added in-game |

## quests.yml

`settings`:

| Setting | Default | Meaning |
|---|---|---|
| `daily-active` / `weekly-active` | `3` / `2` | How many quests are active (the same for everyone). 0 = all enabled ones |
| `count-towards-daily-cap` | `false` | Quest rewards use up the daily earning limit |
| `ignore-farm-mobs` | `true` | Mobs from spawners and eggs give no progress |

Each quest under `quests`:

```yaml
quests:
  miner:                       # id: lowercase letters, digits, _
    name: "Dig deep"
    description: "Mine 96 ore blocks"
    type: MINE                 # see below
    targets: [IRON_ORE, DEEPSLATE_IRON_ORE]   # optional; empty = anything
    amount: 96                 # goal
    reward: 30                 # Dirty Money
    period: DAILY              # DAILY or WEEKLY
    icon: IRON_PICKAXE
    permission: ""             # optional: only players with this permission get the quest
    enabled: true
    max-progress-per-minute: 0 # optional speed limit against automated farms
```

| Type | Counts | Targets |
|---|---|---|
| `MINE` | Breaking natural blocks (blocks placed by players do not count) | Block materials |
| `HARVEST` | Harvesting fully grown crops | Crop materials |
| `FISH` | Catching something with a rod | Item materials |
| `KILL` | Killing mobs (not from spawners or eggs) | Entity types |
| `EXPLORE` | Entering chunks you have not been in during this period | - |
| `MINIGAME_PLAY` / `MINIGAME_WIN` | Minigame results | Game ids |
| `MARKET_FIND` | Finding the merchant | - |
| `MARKET_BUY` | Buying at the market | - |
| `CUSTOM` | Progress reported by a Skript or plugin: `bmquest <player> <questId> [amount]` | - |

Only survival and adventure mode count, and actions cancelled by Lands or WorldGuard never count.
Daily quests reset at midnight, weekly quests on Monday (in the configured time zone).

## rewards.yml

| Setting | Default | Meaning |
|---|---|---|
| `minigames.enabled` | `true` | |
| `minigames.daily-cap` | `200` | Most Dirty Money per player per day from minigames |
| `minigames.cooldown-seconds` | `0` | Pause between two rewards of the same kind |
| `minigames.default.participation` / `victory` | `5` / `25` | |
| `minigames.default.placements.<place>` | 2: `12`, 3: `6` | Extra for other places |
| `minigames.games.<game>...` | none | The same keys per game id |
| `minigames.arcade.enabled` | `true` | Reward Arcade matches automatically |
| `minigames.arcade.min-players` / `min-match-seconds` | `2` / `20` | Smaller or shorter matches pay nothing |
| `minigames.arcade.reward-action-id` | `dirtymoney` | Reward Studio custom action id |

## integrations.yml

See [integrations.md](integrations.md). Changing an `enabled` switch needs a restart.

## messages.yml

Every text, in MiniMessage format. `<prefix>` works everywhere; the other placeholders of each line
are already in the default text (`<player>`, `<radius>`, `<time>`, `<amount>`, `<currency>`...).
Values such as player names are always inserted as plain text.

`<map>` also works everywhere. It is replaced by the line `map-command`: by default a bold, underlined,
aqua **/map** that runs `/map` when clicked and shows "Click to open the live map" on hover.
Change its look in one place by editing `map-command`. The plugin never registers or changes `/map`;
it only points players to the command the server already has.

The `when:` section holds the texts of `/blackmarket when`, plus `time-format` (`HH:mm`),
`date-format` (`EEEE d MMMM, HH:mm`, used when the market is on another day) and `locale` (`en`; `nl`
gives Dutch day and month names). The formats are Java `DateTimeFormatter` patterns.

**Updates and your edits.** When a new version changes a default text, a line in your file that is
still exactly an old default is shown with the new text; a line you edited is always kept. The file
itself is not rewritten. To keep an old default on purpose, change it slightly (one space is enough).
