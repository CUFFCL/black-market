# Integrations

Every integration is optional. Each one lives in its own adapter class that is only loaded when the
plugin is installed, so a missing or broken plugin switches off its own feature and nothing else.
`/blackmarket admin` → *Integration Status* (or `blackmarket admin status` in the console) shows what
is connected.

| Plugin | Compiled against | How it is used |
|---|---|---|
| squaremap | squaremap-api 1.3.12 | Public layer and marker API |
| FancyNpcs | 2.9.2 API (works with 2.10+ builds) | NPC API |
| FancyHolograms | 2.10.0 API | Hologram API |
| Lands | LandsAPI 7.25.4 | Claim lookup |
| WorldGuard | 7.0.17 | Region and flag lookup |
| Arcade | its event classes, by name | Bukkit events |
| PlaceholderAPI | 2.12.3 | Expansion |
| Vault | VaultAPI 1.7.1 | Optional exchange |

Nothing of any of these plugins is bundled in the jar, and none of their files is ever written.

## squaremap

- One layer, **Black Market Hunt**, registered through squaremap's layer API in the market's world
  only while a market is open. It can be switched on and off in the map's layer list.
- One circle marker for the current search zone. A new stage replaces the circle; there is never more
  than one. The layer and its marker are removed when the market closes and when the plugin is disabled.
- The map is only touched when a market opens, a stage changes, the market closes, and (by default
  once a minute) to refresh the times in the tooltip. Never per tick.
- squaremap publishes circle centres as whole blocks. The plugin plans whole-block centres and checks
  both rules on exactly those numbers: the merchant is inside every circle, and
  `distance(C1, C2) + R2 <= R1` for every stage.
- The merchant's coordinates are never part of the marker, its tooltip or any other field. The code
  that builds the public marker does not even receive them.
- squaremap's web frontend and its player markers are not modified.
- Players are pointed to the map with the server's own `/map` command: the spawn announcement, the
  zone-shrink announcements, `/blackmarket`, `/blackmarket when` and `/blackmarket help` contain a
  clickable **/map** (the `<map>` placeholder of `messages.yml`). The plugin never registers, replaces
  or intercepts `/map`; if the server has no `/map`, edit the `map-command` line.
- If squaremap is reloaded while a market is open, the zone is checked every 30 seconds and drawn
  again if it disappeared.

**Keep the auction world off the public map.** Auction participants would otherwise show up as player
markers in a world nobody should see. BlackMarket never edits squaremap's files; it reports the problem in
*Integration Status* while the auction world is shown. To hide it, add the world to
`plugins/squaremap/config.yml` and restart:

```yaml
world-settings:
  minecraft:obsidian_exchange_v2:   # the auction world's key, as /blackmarket admin status shows it
    map:
      enabled: false
```

Remove any tiles squaremap already rendered for that world from `plugins/squaremap/web/tiles/`, and purge
the cache of a CDN in front of the map if there is one.
- A separate layer, *Black Market Hunt (staff preview)*, exists only during a staff preview and is
  drawn around the staff member's own position.

## Multiverse-Core and Multiverse-Inventories

- The auction room lives in a world you create with Multiverse-Core. The plugin reaches it through the
  normal Bukkit world API and normal teleports, so Multiverse applies its own world rules (game mode,
  spawn, flags). No Multiverse API calls are made, so no method names had to be assumed.
- Multiverse-Inventories is read, never driven: its `plugins/Multiverse-Inventories/groups.yml` tells
  which worlds share inventories. The plugin never reads, changes, saves or restores an inventory; items
  won are delivered after the return. If the file cannot be read, joining is refused (fail closed)
  unless `inventory-safety.trust-unverified-inventory-plugin` is true.
- Without Multiverse-Core the auction still works with any loaded world; with no valid arena, public
  auctions are off and the normal Black Market is unaffected.
- Tested with Multiverse-Core 5.8.2 and Multiverse-Inventories 5.3.6.

## FancyNpcs and FancyHolograms

- The merchant is created through the FancyNpcs API with *save to file* off; the hologram through the
  FancyHolograms API as non-persistent. Neither plugin's files are changed, and leftovers from a
  plugin reload are removed at startup (names start with `blackmarket_merchant_` and
  `blackmarket_hologram_`).
- Skin: `config.yml` → `merchant.skin` (a player name or skin URL).
- If either plugin is missing or throws an error, the built-in merchant (a mob that cannot move, be
  hurt or traded with) or text display is used for that market.

## Lands

- A place is refused when any chunk touched by the market area plus `location.claim-buffer-blocks`
  belongs to a land (`LandWorld#getLandByUnloadedChunk`).
- If the Lands check itself fails with an error, the place is refused: the market never appears where
  claims could not be checked.
- Switch: `integrations.yml` → `lands.enabled` (restart needed).

## WorldGuard

`integrations.yml` → `worldguard`:

```yaml
worldguard:
  enabled: true
  deny-any-region: true        # any region overlapping the market area blocks it (__global__ does not count)
  allowed-regions: []          # region ids where a market is allowed anyway
  deny-flags: []               # extra rules, see below
```

**Claims marked by a WorldGuard flag.** If your server marks claimed land with a WorldGuard state flag
(for example one registered by a claim plugin or a Skript), add it:

```yaml
  deny-flags:
    - {flag: "the-flag-name", state: ALLOW}
```

A market is then refused wherever that flag has that state. The name is looked up in WorldGuard's own
flag registry on your server; a name WorldGuard does not know is reported in *Integration Status* and
ignored, never guessed. Ask whoever set up your claim system which flag it uses, add it here, and check with *Location Settings* → *Check where
I stand* inside and outside a claim.

## Arcade

Connected through the Arcade's public events; the Arcade is not modified and is not needed to build
this plugin.

- **`ArcadeMatchEndEvent`**: for a match that was *completed* and is not a test session, every
  participant gets the participation reward, the first of the ranking the victory reward, and the
  following places their placement reward (`rewards.yml`). The Arcade's match id is the key: a match
  pays each player once per result, however often the event arrives and across restarts.
- Matches with fewer than `arcade.min-players` players or shorter than `arcade.min-match-seconds`
  pay nothing.
- **`ArcadeRewardActionEvent`** (Reward Studio): staff can add a reward of the type *Custom action*
  with the id `dirtymoney` and the parameter `amount=<number>`. If two such rewards for the same
  placement have the same amount, give them a different `id=` parameter so both are paid.
- Playing and winning also count for the quest types `MINIGAME_PLAY` and `MINIGAME_WIN`.

## Skript and other minigames

Three commands exist for scripts. They work **only from the console**
(`execute console command "..."`). A player can never run them, whatever permissions they have, and
ordinary chat messages are never treated as results.

```
bmreward <player> <matchId> <participation|victory|place:N> <game> [source]
bmquest <player> <questId> [amount]
bmannounce <low|normal|high|critical> <MiniMessage text>
```

- `bmreward`: `matchId` must be unique per match (letters, digits, `_ . : -`, at most 64 characters).
  The same match, player and result is paid once. `source` (default `skript`) separates the id spaces
  of different systems.
- `bmquest`: progress for a quest of type `CUSTOM`; the player must be online.
- `bmannounce`: sends a line through the Black Market announcement queue (spacing, no repeats, the
  player's mute setting). Optional: nothing forces other scripts to use it.
- Balances: `dirtymoney admin give|remove|set <player> <amount>` also works from the console.

Example scripts are in [`skript/`](skript). They are examples: nothing is installed or changed on the
server automatically.

## PlaceholderAPI

| Placeholder | Value |
|---|---|
| `%blackmarket_active%` | `yes` / `no` |
| `%blackmarket_state%` | `INACTIVE`, `SCHEDULING`, `SPAWNING`, `ACTIVE`, `CLOSING`, `CLEANUP`, `RECOVERY` |
| `%blackmarket_time_remaining%` / `_seconds` | Time until the market closes (`-` / `0` when none) |
| `%blackmarket_next_spawn%` / `_seconds` | Time until the next market (`-` / `-1` when none is scheduled) |
| `%blackmarket_search_radius%` | Radius of the current search zone (`0` when none) |
| `%blackmarket_zone_phase%` / `%blackmarket_zone_phases%` | Current stage and number of stages |
| `%blackmarket_balance%` / `%blackmarket_balance_formatted%` | The player's Dirty Money |
| `%blackmarket_quests_completed%` | Finished quests of the current day and week |
| `%blackmarket_quests_claimable%` | Finished quests whose reward is waiting |
| `%blackmarket_found%` | `yes` when the player has found the current market |
| `%blackmarket_currency%` | The currency name |

All values come from memory; using them in scoreboards and tab lists costs nothing.

## Vault

Dirty Money is a separate currency and never touches the Vault economy. One optional link exists and
is **off** by default: `/dirtymoney exchange <amount>` lets players buy Dirty Money with server money.

```yaml
vault:
  exchange:
    enabled: false
    price-per-unit: 100      # server money for one Dirty Money
    max-per-exchange: 1000
```

If the Dirty Money cannot be added after the server money was taken, the server money is returned.

## Teleport plugins (Essentials and others)

The protection listens to the server's teleport event, not to command names, so it covers `/tpa`,
`/tpahere`, `/home`, `/back`, `/warp` and any other plugin teleport. No integration is needed.

## More events

`BlackMarketFirstFinderRewardEvent` (cancellable): the first finder is about to be paid. `getMoney()` /
`setMoney()`, `getTier()`. Fired after `BlackMarketDiscoverEvent` with `isFirst() == true`.

## Java API

```java
BlackMarketApi api = Bukkit.getServicesManager().load(BlackMarketApi.class);
if (api != null && api.isMarketActive()) { ... }
api.give(playerId, 50, "event prize");                       // CompletableFuture<Boolean>
api.rewardMinigame(playerId, "mygame", matchId, "spleef", "VICTORY", 1);
api.questProgress(playerId, "server_event", 1);
```

Add `softdepend: [BlackMarket]` to your plugin. Call the API from the server thread; futures
complete on the server thread.

### Events (`com.cuffcl.blackmarket.api.event`)

| Event | Fields | Notes |
|---|---|---|
| `BlackMarketSpawnEvent` | `eventId`, `location`, `endsAt`, `searchRadius` | Cancellable. `location` is the real, secret position: never show it to players |
| `BlackMarketZoneChangeEvent` | `eventId`, `phase`, `world`, `centerX`, `centerZ`, `radius` | The public circle, not the merchant's position |
| `BlackMarketDiscoverEvent` | `eventId`, `player`, `first` | A player reached the merchant for the first time |
| `BlackMarketPurchaseEvent` | `player`, `eventId`, `purchaseId`, `itemId`, `item`, `price` | After the purchase was paid and recorded |
| `BlackMarketDespawnEvent` | `eventId`, `reason` | `EXPIRED`, `ADMIN` |
| `DirtyMoneyBalanceChangeEvent` | `playerId`, `before`, `after`, `type`, `source` | After the change was saved |

All events are fired on the server thread and follow the usual getter names (`getEventId()`,
`isFirst()`...).
