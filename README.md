# BlackMarket

A Paper plugin for a roaming black market. Every few hours a merchant appears at a random, safe spot in your world.
A search circle on the live map shrinks while the market is open; players who find the merchant spend
**Dirty Money**, a separate currency earned through quests and minigames, on a rotating stock that staff manage
in game.

| | |
| --- | --- |
| Server | Paper 1.21.11, Java 21 or newer |
| Required plugins | none |
| Optional plugins | squaremap, FancyNpcs, FancyHolograms, Lands, WorldGuard, Multiverse-Core, PlaceholderAPI, Vault, Arcade, Skript |
| Storage | SQLite file in the plugin folder |

## Features

- **Market events.** One market at a time, every 3 to 5 hours, open for 30 minutes (all configurable). An open
  market survives a restart: same place, same circles, same stage.
- **Safe locations.** Never on Lands claims or WorldGuard regions, never in water, lava, caves, trees or on cliffs.
  The whole market area is checked. Places come from terrain already on disk, so pre-built maps work and no chunks
  are generated unless you allow it.
- **Spawn spread.** Every safe place is weighted by climate, configured areas and distance to recent markets.
- **Live map hunt.** With squaremap, a search circle shrinks in stages (2,000 → 200 blocks by default). Each circle
  contains the merchant and lies inside the previous one; the exact position is never published.
- **Shop.** Prices, global stock, per-player limits, rarities, categories, featured items and rotations. Purchases
  are single database transactions: no double charges, no duplicated or lost items, also across crashes.
- **In-game editors.** Staff add shop and auction items by clicking them in their own inventory; names, lore,
  enchantments, model data and plugin data are kept exactly.
- **Dirty Money.** Balances by UUID, history, daily earning limits, player transfers, optional exchange from Vault money.
- **Quests.** Daily and weekly quests with anti-farming rules; rewards can be claimed exactly once.
- **Minigame rewards.** Arcade matches pay automatically, once per match; other minigames and Skripts report results
  with a console command.
- **Market tiers.** Normal, Rare, Legendary and Mythic markets with their own stock rules and announcements. A tier
  that promises an item only appears when that item is in stock.
- **First finder reward** for the first player to reach a market.
- **Underground Auction.** A seated, cinematic auction in its own world with an auctioneer, camera introduction,
  item reveal and Dirty Money bids held in escrow. A ready-made hall is in [auction-house/](auction-house/README.md).
- **Teleport protection** around the merchant, spaced announcements, and an admin menu (`/blackmarket admin`)
  for day-to-day operation without editing files.

## Tested

Version 1.1.0 was run on Paper 1.21.11 (build 132) with Java 21, alone and together with Arcade: startup and shutdown,
`blackmarket admin selftest`, the commands, and the database across restarts. Not yet verified for this release: a
full market event and the auction with real players, and the optional plugins other than Arcade on a live server
(their integration code is covered by unit tests with stand-ins).

## Installation

1. Download `BlackMarket-<version>.jar` from this repository's Releases page (or build it, see below), put it in `plugins/`
   and start the server.
2. Run `blackmarket admin selftest` in the console; every line should start with `PASS`.
3. In game, open `/blackmarket admin` → *Location Settings* to choose the market world, then add shop items in
   *Shop Editor*.

Details: [docs/installation.md](docs/installation.md).

## Commands

| Command | Permission | |
| --- | --- | --- |
| `/blackmarket` (`/bm`) | everyone | Market status, `when`, `quests`, `claim`, `notify`, `auction` |
| `/dirtymoney` (`/dm`) | everyone | Balance, `pay`, `history`, `top` |
| `/blackmarket admin` | `blackmarket.admin.*` | Admin menu and staff subcommands |
| `bmreward`, `bmquest`, `bmannounce` | console only | For other plugins and scripts |

Player permissions (`blackmarket.shop`, `blackmarket.quests`, `blackmarket.money.pay`, ...) default to true; the
`blackmarket.admin.*` permissions to operators. The full list is in [docs/admin-guide.md](docs/admin-guide.md).

## Documentation

| | |
| --- | --- |
| [docs/installation.md](docs/installation.md) | Installing, first setup, pre-built maps, troubleshooting |
| [docs/admin-guide.md](docs/admin-guide.md) | The admin menu, shop items, commands, permissions |
| [docs/configuration.md](docs/configuration.md) | Every configuration file and setting |
| [docs/item-manager.md](docs/item-manager.md) | Adding many shop and auction items at once |
| [docs/auction-setup.md](docs/auction-setup.md) | Setting up the auction room |
| [docs/integrations.md](docs/integrations.md) | Other plugins, Skript, placeholders, the Java API and events |

Example Skripts are in [skript/](skript/).

## Building

```
./gradlew build
```

The jar is `build/libs/BlackMarket-<version>.jar`. The build runs the test suite; Gradle downloads a JDK 21 if none
is installed.

## License

MIT. See [LICENSE](LICENSE).
