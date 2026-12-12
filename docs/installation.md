# Installation

## Requirements

- Paper **1.21.11** (or a fork of it), running on **Java 21 or newer**.
- No other plugin is required. Everything in the table below is optional and found automatically.

| Plugin | What you get with it | Without it |
|---|---|---|
| squaremap | The shrinking search zone on the live map | No map zone; the market, chat hints and everything else still work |
| FancyNpcs | The merchant is a player-like NPC with a skin | A wandering trader that cannot move or be hurt |
| FancyHolograms | The text above the merchant | A built-in text display |
| Lands | Markets never appear on or next to claimed land | No claim check through Lands |
| WorldGuard | Markets never appear inside regions | No region check |
| Arcade | Matches pay Dirty Money automatically | Other minigames can still report results |
| PlaceholderAPI | `%blackmarket_...%` placeholders | No placeholders |
| Vault | Optional exchange of server money for Dirty Money (off by default) | Nothing is missing |
| LuckPerms | Managing the permissions | Any permission plugin works |
| Skript | Scripts can use the console commands and placeholders | - |

> **Java note.** Recent FancyNpcs (2.10 and newer) and FancyHolograms (2.11 and newer) builds need
> Java 25 themselves. The Black Market runs on Java 21 and newer and works with both the Java 21 and
> the Java 25 builds of these plugins.

## Steps

1. Stop the server, or be ready to restart it.
2. Copy `BlackMarket-<version>.jar` into the server's `plugins/` folder. Do not remove or replace
   any other file.
3. Start the server.
4. The folder `plugins/BlackMarket/` now contains `config.yml`, `messages.yml`, `shop.yml`,
   `quests.yml`, `rewards.yml`, `integrations.yml`, `map.yml` and the database `blackmarket.db`.
5. In the console, run `blackmarket admin selftest`. It checks the database, lossless item saving,
   the zone geometry and the live map on **your** server and removes its own test data again.
   Every line should start with `PASS`.
6. Run `blackmarket admin status` to see which plugins were connected.

The plugin does nothing visible until the first market opens. Markets start by themselves (after
3 to 5 hours by default) or when staff open one.

## First setup (about ten minutes, all in-game)

Give yourself `blackmarket.admin.*` (operators have it), then:

1. **Where markets may appear**: `/blackmarket admin` → *Location Settings*.
   - *Worlds*: type the name of the world markets appear in (default `world`).
   - *Fixed area for this world* if markets should stay inside a rectangle.
   - *Forbid the area around me* for spawn, event areas and cities (stand there, type a name and radius).
   - *Find a safe place (test)* runs the real search and tells only you the result.
2. **Shop items**: `/blackmarket admin` → *Shop Editor* → click items in your own inventory.
   See [admin-guide.md](admin-guide.md).
3. **Live map**: `/blackmarket admin` → *Map Integration* → *Preview on the map* draws all stages around
   your position for two minutes so you can check colours and sizes.
4. **Try it**: `/blackmarket admin spawn` opens a market now. `/blackmarket admin where` tells you
   (and only you) where the merchant is. `/blackmarket admin despawn` closes it.

Things to set once in the files (then `/blackmarket admin reload`):

- `config.yml` → `map-url`: the address of your live map, shown by `/blackmarket` while a market is open.
- `config.yml` → `timezone`: only if the server's clock is not in your community's time zone, so daily quests reset at local midnight.

## Claims: Lands and WorldGuard

- With **Lands** installed, a market never appears in a chunk that belongs to a land, or within
  `location.claim-buffer-blocks` (16) of one. Nothing needs configuring.
- With **WorldGuard** installed, a market never appears where a region overlaps the market area
  (the `__global__` region does not count). Exceptions and flag rules: `integrations.yml`.
- If your server marks claimed land with a WorldGuard **flag**, add that flag under
  `integrations.yml` → `worldguard.deny-flags`. See [integrations.md](integrations.md#worldguard).

## Pre-built maps (an Earth map, for example)

A pre-built map usually lives in a world whose own generator creates nothing or something else, and
the world border is often much larger than the map. Nothing needs to be configured for that: the
search takes its places from the chunks that are stored on disk.

- Set `location.worlds` to the name of the map's world. `/blackmarket admin terrain` lists the loaded
  worlds and says whether the world you stand in is one of the market worlds.
- **Leave `generate-chunks: false`.** With it on, the search may create chunks; in a map world those
  are empty or, worse, foreign terrain. The search protects itself (it stops generating when the new
  chunks are empty), but there is nothing to gain.
- `location.bounds` is optional. Use it to keep markets out of parts of the map, not to help the
  search find the map.
- If `/blackmarket admin search` reports mostly `EMPTY_CHUNK` or `KNOWN_EMPTY`, the world stores
  chunks without ground: check the world name. If it reports mostly `UNFINISHED_CHUNK` for the whole
  map, the map was imported in a form the server has not finished; send the output of
  `/blackmarket admin terrain` from a spot on the map.

## Updating

1. Stop the server.
2. Replace the old `BlackMarket-*.jar` with the new one (keep only one).
3. Start the server. The database is upgraded automatically; your configuration files are kept.
   New settings use their defaults until you add them to your files.

## Backup and removal

- Everything the plugin stores is in `plugins/BlackMarket/`. Back up that folder.
  `blackmarket.db` holds balances, shop items, quest progress and purchase records.
- To remove the plugin, delete the jar. It leaves nothing in the world: the merchant, hologram and
  decorations are temporary entities, the map layer exists only while a market is open, and no
  FancyNpcs or FancyHolograms file is ever written.

## Troubleshooting

| Symptom | What to check |
|---|---|
| No market ever opens | `/blackmarket admin status`: is the state `SCHEDULING`? Is *Automatic markets* on? Are enough players online (`market.min-players`)? |
| "No safe place" in the log | Run `/blackmarket admin search`: it repeats the search without opening a market and explains the result with measured examples. `/blackmarket admin terrain` (stand somewhere on the map) shows what the search sees at one position. See *Pre-built maps* above. |
| No circle on the map | `/blackmarket admin status` shows the map plugin and the last problem. The world must be enabled in squaremap. `map.yml` → `enabled` must be `true`. |
| The merchant is a wandering trader | FancyNpcs is not installed or could not be connected; see *Integration Status*. |
| A player paid but got no item | Their inventory was full or the server stopped in between. The item is delivered on their next join, or with `/blackmarket claim`. |
