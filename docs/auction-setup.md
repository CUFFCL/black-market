# Setting up the Underground Auction

The Underground Auction runs in a room you build yourself, in its own Multiverse world. Players opt in,
are moved into the room, watch a short camera introduction, bid with Dirty Money and are sent back to
where they came from. This guide takes about twenty minutes.

Nothing here is generated for you: the plugin never builds, edits or creates worlds. Public auctions stay
switched off until the arena is valid and you enable it.

**A ready-made room:** The Secret Exchange is an auction hall with 100 real seats (players sit),
dynamic chairs, lighting cues and eight cameras, delivered as a world, a schematic and an arena file. Import it
with `/blackmarket setup import obsidian_exchange_v2`: see [auction-house/README.md](../auction-house/README.md).

## 1. The world

1. Create a world for the room with Multiverse-Core, for example a void or flat world:
   `/mv create auction normal -t FLAT` (or import a world you built elsewhere with `/mv import`).
2. Build or paste the room. Leave space for an audience, a stage for the auctioneer, a spot for the
   display stand and a few places from where the camera looks.
3. **Inventories.** With Multiverse-Inventories, decide which inventory group the auction world belongs
   to. Two safe choices:
   - its own group (or no group): players arrive with that world's inventory, usually empty, and get their
     own inventory back when they return. This is what the test server used.
   - the same group as the survival worlds: players keep their inventory in the room. The room is
     protected (no damage, no drops, no block changes), so nothing is lost there.

   The Black Market never reads, changes, saves or restores an inventory: Multiverse-Inventories does that
   on its own when a player changes world. Items won at the auction are only delivered after the player is
   back in the world they came from. If Multiverse-Inventories is installed but its `groups.yml` cannot
   be read, joining is refused (fail closed); see `inventory-safety` in `auction.yml`.
4. Give the auction world the game mode you want for visitors (Multiverse world settings), usually
   adventure or survival.

## 2. Positions

Stand on each spot, face the way the NPC or camera should look, and run the command. Every position uses
your exact position and facing and is saved immediately in `plugins/BlackMarket/auction.yml`.
Or use the menu: `/blackmarket setup` (or `/blackmarket admin` → Underground Auction → Arena setup).

| Command | What |
|---|---|
| `/blackmarket setup world` | This world is the auction world (stand in it) |
| `/blackmarket setup centre` | The middle of the room; protection is measured from here |
| `/blackmarket setup radius 40` | The protected radius around the centre |
| `/blackmarket setup audience add` | A seat. Arriving players are placed on the seats in turn. Add as many as you like (up to 64); `remove` takes the last one off, `clear` removes all |
| `/blackmarket setup auctioneer` | Where the auctioneer stands (face the audience) |
| `/blackmarket setup photographer add` | A photographer (face the display stand). Two or three look best |
| `/blackmarket setup display` | The display stand: the lot floats and turns here. Stand ON the stand, facing the audience; the camera's close-up looks at it from that side |
| `/blackmarket setup camera add` | A camera position, in order (camera 1, 2, ...). Stand where the view should be and look at what it should show |
| `/blackmarket setup extra guard` (or `guest`, `assistant`) | Extra NPCs for atmosphere |
| `/blackmarket setup entrance` / `exit` / `spectator` | Optional reference points (the entrance is used when there are no seats) |
| `/blackmarket setup safereturn` | Run this OUTSIDE the auction world: where players go if their own return world is gone |

Then:

```
/blackmarket setup validate
/blackmarket setup preview
/blackmarket setup test
/blackmarket setup enable
```

- `validate` checks that every required position is set, inside the protected radius, and that people
  can stand on the seats and the entrance (feet and head free, solid ground). It reads at most one chunk
  per position and never generates terrain.
- `preview` shows every position to you with particles for ten seconds.
- `test` plays the whole experience for you alone, from wherever you are:
  - you are seated in the first chair;
  - NPCs, camera, lights, photographers, then the reveal of the item in your hand and the opening of the bidding;
  - no announcement, no bids, no money;
  - afterwards you are taken back to where you stood;
  - `/blackmarket setup test stop` aborts it at any moment.
- `enable` switches the arena on (only when `validate` finds nothing).

### Repairing a renamed hall

When the hall world has another name on your server (for example `Secret_exchange_v2`), import its arena
with that name:

```
/blackmarket setup import obsidian_exchange_v2 Secret_exchange_v2
```

When `validate` says that chair positions "hold neither the chair nor the hidden block", the world differs
from the arena file at exactly those positions. Something changed them after the import: a builder, a
WorldEdit operation or another plugin. The shipped world ZIP and schematic are correct at every chair
position. The safe repair, with nothing deleted or rebuilt:

1. Run `/blackmarket setup validate`. It names every such position with the block found there.
2. Run `/blackmarket setup repair`. It shows each position and the block it would get, and changes nothing.
   - If a listed block is something you placed on purpose, stop here and move it first.
3. Run `/blackmarket setup repair confirm`.
   - The old blocks are saved to `plugins/BlackMarket/repairs/seating-<world>-<time>.yml`.
   - Only the listed positions are set back: air for a hidden chair, the chair for a group that is out.
   - It is refused during an auction or a cinematic test.
4. Run `/blackmarket setup validate` again. It should say "The arena is valid".
5. `/blackmarket setup repair undo` puts the saved blocks back if you change your mind.


### Arena files and dynamic seating

`/blackmarket setup import <name>` reads `plugins/BlackMarket/arenas/<name>.yml` (an `arena:`
section with every position, an optional `seating:` section and an optional `cinematic.timeline`) and
copies it into auction.yml. auction.yml is backed up first (`auction.yml.bak-<date>`), the arena stays
disabled and your safe return is kept. Then run safereturn (if not set), validate, preview, test, enable.

With `seating`, the room only shows the chairs it needs: the audience spots are grouped, a group's chairs
appear before its first seat is given out and disappear after the auction. A chair is never placed or
removed where a player stands. Players always get the lowest free spot. See configuration.md.

## 3. Items

**Many items at once:** `/blackmarket admin` → Secret Exchange → Auction Items → **Add Items**: click the
items in your inventory, press NEXT, check the suggested rarities (left-click = rarer, right-click = more common),
confirm. Starting bids and raises follow the rarity's defaults (Auction Settings) unless you set your own. See
[item-manager.md](item-manager.md).

**Which items become the lots:** Auction Items → **Selection Chances**. SEQUENTIAL (the default, as before):
the first enabled items in order. WEIGHTED_RANDOM: per lot a rarity by weight (Common 35, Uncommon 25, Rare 20,
Epic 12, Legendary 6, Mythic 2; empty rarities give their share to the others), then an item of that rarity by
its own weight; never the same item twice in one auction, the previous auction's items wait when others are
available.

**Automatic auctions** say what they are doing (`/blackmarket auction`, Scheduling and timing, `/blackmarket admin
status`): scheduled, waiting for players ("1/3 online"), waiting for items, arena not ready, starting, joining,
running, or retrying after a failed start. A due auction waits; its countdown never starts again.

One item at a time: hold an item and run `/blackmarket admin auction additem <start price> <minimum raise> [rarity]`, or
use the menu: `/blackmarket admin` → Underground Auction → Auction items, then click the item in your own
inventory. An exact copy is stored (name, lore, enchantments, custom model data, plugin data); your item
stays with you. In the menu: left-click to change the prices, rarity and whether it can be auctioned
again, right-click to switch it on or off, shift-right-click to delete it.

A one-off item (the default) is switched off once it is sold. An item that nobody bid on stays available.

## 4. Running an auction

- Now: `/blackmarket admin auction start` (the next enabled items) or `start <id> <id>` for given items.
- Automatically: Underground Auction → Scheduling and timing → Automatic auctions, with the waiting
  time and the players needed. `/blackmarket admin auction schedule <minutes>` sets the next one.
- Cancel: `/blackmarket admin auction cancel`. Every held bid is refunded and everybody is sent back.

What players see:

1. "The Underground Auction is opening! Use /blackmarket auction to join." (clickable), and a reminder.
   Nobody is moved without joining. `/blackmarket auction join` (or `leave`, `info`).
2. Joining players appear in their seat and sit down. When the join window ends, the introduction plays:
   - about 15 to 21 seconds;
   - always in full; a single sneak does nothing, and the reveal is never skipped;
   - `/blackmarket auction intro off` watches it from the seat instead of through the camera;
   - `/blackmarket auction effects low` turns off flashes and extra particles for that player.
3. "Bidding is now open!" `/blackmarket auction bid` (or right-click the auctioneer) opens the bidding
   menu with the lot, its rarity, the highest bid and bidder, the time left, the minimum next bid, the
   player's balance and quick-bid buttons. `/blackmarket auction bid <amount>` bids directly.
4. The winner is announced to everyone. Everybody is moved back to where they joined from, with their
   own game mode. The winner receives the item once they are back.

## 5. Money rules

- A bid takes the amount from the bidder at once (escrow). When someone bids higher, the whole amount
  goes back immediately. Only the highest bid is ever held.
- A bid is refused, and nothing is charged, when it is below the minimum, when the player cannot pay it,
  when the player already has the highest bid, when someone else bid first (the player saw an older
  price), or after the bidding has closed. Clicking or typing fast never bids twice.
- A bid in the last seconds extends the bidding (anti-sniping), at most `max-extensions` times.
- The winner pays exactly the held bid; the item is queued for delivery in the same database transaction.
- **Restarts:** when the plugin stops during an auction, the auction is cancelled and every held bid is
  refunded in full before the server goes down. After a crash, on the next start: a lot whose bidding had
  already ended is settled (the highest bid wins); any other unfinished lot is cancelled and refunded.
  Players who were in the room are sent back when they next join. Nothing is silently dropped.

## 6. The introduction

The default introduction (`auction.yml` → `cinematic.timeline`, 29.5 seconds) is five shots: camera 1
with the title "THE UNDERGROUND AUCTION"; the auctioneer from a little further back, who turns to the room, bows
and greets it; the first photographer, filmed a little lower and further away, taking two pictures; the stand
from a camera that stands still and looks a little below the lot (so the subtitle with name, rarity and price
does not cover it), then a short arc; the auctioneer presenting the lot and opening the bidding while the camera
comes down into every viewer's seat. The Secret Exchange's arena file brings its own 29.5-second cinematic with
positions chosen for that hall (storyboard: `auction-house/previews/cinematic-1.0.11-storyboard.jpg`). A `pacing` above 1 never makes an
introduction longer than `cinematic.max-seconds` (30).

Change it in the Cinematic editor (Underground Auction → Cinematic editor): click a step to change its
time, right-click to remove it, add steps by typing for example `120 CHAT text=<gold>Silence, please!`,
`60 CAMERA camera=2 move=40` or `30 TITLE title=<red>WELCOME subtitle=<gray>to the vault`. Step types:
CAMERA, TITLE, SOUND, CHAT, NPC (LOOK_DISPLAY, LOOK_AUDIENCE, SWING, BOW, PRESENT, PHOTO), FLASH, REVEAL, END. Times are in
ticks (20 = 1 second).

**How the camera works.**
- Each viewer has their own camera, created only on their own client (an invisible mannequin; it never
  exists on the server). Every tick the plugin sends it the exact position and direction for that moment; the
  client smooths between ticks. Nobody's game mode changes, nobody flies, players stay seated with their own HUD.
- Moves ease in and out and may take as long as they need. A move that is still under way when the next one
  starts is continued from where the camera is (it never jumps).
- `camera: seat` brings each viewer down into their own seat from above, facing the stage; the view is then
  handed back exactly there (their head is turned to the same direction in the same moment).
- The game does not draw a player's own body while their view is elsewhere, so each viewer sees a stand-in of
  themselves on their chair during the shots; only they see it.
- The view is given back at the end, when they leave, when the auction is cancelled and when the plugin stops.
  A client that reconnects always starts with its own view. A watchdog ends an introduction that runs too long.
- With `camera-mode: NONE`, on a server without the packets, or for a guest who chose `/bm auction intro off`,
  the show is watched from the seat.

**CAMERA step options.** `camera`: 1..n, `display`, `auctioneer`, `photographer-N`, `seat` or `"x y z yaw pitch"`;
`move`: ticks (0 = a cut); `ease`: smooth (default), in, out, linear; `look`: a point kept in frame (`display`,
`auctioneer`, `photographer-N`, `stage`, `audience`, a camera number or `"x y z"`; the subject stays at the same
place in the picture all through the move); `via`: a point the move curves through, or
`arc` (around the `look` point at a steady distance); `orbit`: degrees around the `look` point (+ = to the
camera's right); `forward`, `up`, `right` (blocks) and `turn`, `tilt` (degrees) shift the named position.
LIGHTS also takes `fade: <ticks>`. `cinematic.pacing` stretches every time of the timeline. NPC steps can name
one photographer (`npc: photographer-2`); `action: PHOTO` makes him raise his camera and take two pictures
(arm, soft flash at the lens, click), about 2.5 seconds. A REVEAL that comes while the camera is still
travelling waits until it has arrived.

**Checking a timeline.** `/blackmarket setup cinematic check` (also part of `validate`) lists overlapping
moves, moves cut short by the END, a REVEAL while the camera travels, turns or moves faster than
`cinematic.camera.max-turn-per-second` / `max-blocks-per-second`, anything the camera passes through (blocks,
or seated people in a full room), seats without a clear way down, two cuts within 2 seconds, a cut within
3 seconds after the reveal, a shot that cannot see what it keeps in frame and a shot with a wall or pillar
(blocks within 2.5 blocks) over more than 30% of the picture. The introduction still plays either way.

**Updating an imported arena.** `/blackmarket setup cinematic` shows which timeline is used; `apply` installs
the current cinematic (auction.yml is backed up first) and `undo` restores the backed-up timeline. An unchanged
timeline of an earlier version is replaced automatically on start (see installation.md).

## 7. NPCs and skins

With FancyNpcs, the auctioneer, photographers, guards, guests and assistant are FancyNpcs NPCs that are
never saved to FancyNpcs' own files. Without FancyNpcs they are vanilla mannequins with the default skin.
They are created when an auction opens and removed when it ends, have no AI and never move.

The plugin ships five original skins made for it (auctioneer, photographer, guard, guest, assistant).
They are copied once to `plugins/FancyNpcs/skins/blackmarket/`, and FancyNpcs loads, uploads and caches
them itself. Replace a file there with your own skin, or set a player name or skin URL per role in
Underground Auction → NPCs and skins. Third-party skin websites rarely state a licence that allows
redistribution, so none are bundled.

## 8. Protection

Inside the protected radius: no damage (also no PvP), no hunger, participants cannot drop items, and
blocks can only be changed by staff with `blackmarket.admin.auction`. Existing WorldGuard regions keep
working; nothing is overridden. For more rules (mob spawning, fire), add a WorldGuard region.

## 9. Performance

Budgets are in Underground
Auction and Performance and Effects: most participants, most camera viewers, most NPCs, particle budget
per second, effect range, low-effects mode, and the TPS/tick-time thresholds under which optional
effects pause. Money and bids never depend on these settings.
