# The Secret Exchange

The Underground Auction hall of BlackMarket. Its world, files and import name are `obsidian_exchange_v2`. It is a
single grand chamber with nothing around it: no cavern, no foyer and no corridors. Players appear in their
seats and sit down, and the presentation starts.

The hall is an original build, written block by block in `build_hall.py`.

## Contents

| Path | What it is |
|---|---|
| `world/obsidian_exchange_v2-world.zip` | The ready-made void world (753 KB). Lock and uid files are left out. |
| `out/obsidian_exchange_v2.schem` | WorldEdit schematic (Sponge v2, Minecraft 1.21.11). The paste origin is 0 64 0. |
| `out/obsidian_exchange_v2-arena.yml` | Arena file: seats, chair groups, lighting cues, NPCs, cameras and the timeline. It is also bundled in the jar. |
| `out/venue_v2.json` | Every position, for documentation and QA. |
| `previews/` | Renders of all 8 cameras and of the views from front, back, side and VIP seats. Includes 5, 40, 80 and 100 seated guests, the ceiling and a plan. |
| `build_hall.py` | The generator. It writes everything in `out/` and stops on any block without support. |
| `render_hall.py`, `render_hall_set.py`, `tools/mcrender.py` | The preview renderer. It reads textures from your own Minecraft client jar; nothing from the jar is stored here. |

Integrity checks:

| File | sha256 |
|---|---|
| Schematic | `a6fb6cdb874d67e11754c060277262a07a1944b5a7a31a2e4235de3aaf172396` |
| World zip | `c8fc4f21c092d750ce37023961101956c09e0fde2e4ebbb3a2df35ea58615fbd` |

## The hall

North (-z) is the stage. The hall measures 37 × 45 × 57 blocks and fits in 20 chunks (x -2..1, z -3..1).
The world is void, with no terrain anywhere.

### Stage
- Under a 25-wide elliptical great arch whose apex is at y 88.
- Behind the arch:
  - red proscenium curtains with a banner valance;
  - a backdrop niche of purple velvet with the Black Market star, 15 blocks tall, in gold, gilded blackstone and amethyst;
  - flanking columns and drapes, and a stage-lighting truss.
- The tympanum above the arch carries the star again.
- **Pedestal:** on the curved apron, a two-block column with gilded corners and candles. The item floats at about eye height of the seated rows.
- **Podium:** at stage right, with a lectern and candles.
- **Photographers:** two press platforms at the stage corners and one position on stage.

### Seating
- **Stalls:** 7 stepped rows of 12 crimson chairs, as two blocks of 6 on either side of a carpeted centre aisle, with side aisles.
- **VIP balcony:** at the back, 2 rows of 8 in pairs, with candle tables and draped banners on the front.

### Walls and ceiling
- **Walls:** giant pilasters with gilded bands. Each bay has framed dark oak panelling, a sconce, and a decorative opera box with a canopy, purple drapes and a lantern. Above them are backlit clerestory windows, and a cornice runs along the top.
- **Rear wall:** panelling, drapes and a rose window.
- **Ceiling:** a coffered barrel vault rising to y 100. Transverse ribs line up with the pilasters, there are gilded bosses on the spine, and golden rosettes glow in the central coffers.
- **Chandeliers:** three two-tier chandeliers with candles and lanterns.

## Capacity and seating

The hall has **100 seats** in 16 groups, filled from the front:

| Groups | Seats |
|---|---|
| Rows 1 to 7, left and right | 6 per group, 84 in total |
| VIP rows A and B | 8 per group, 16 in total |

- The first group is always shown.
- Chairs come out per group as people join: 8 participants show 12 chairs, 20 show 24, 40 show 42, 80 show 84 and 81 or more open the balcony.
- An audience position **is** the chair block: `x.5 <chair y> z.5`, facing the stage (yaw 180).

### How players sit
- Each participant rides an invisible block display placed 0.475 above the chair block (`seating.sit-height`).
- The client then draws the vanilla sitting pose with the thighs on the stair seat, and the movement keys cannot walk them away.
- Players keep their own game mode and can look around, open the bidding menu and use commands.

### Positions

| What | Position (x y z yaw pitch) |
|---|---|
| Centre (protection radius 40) | 0.5 68 -2.5 |
| Display stand | 0.5 69 -11.5 |
| Auctioneer | 6.5 68 -15.5, yaw 18.9 |
| Photographers | -11.5 65 -9.5; 12.5 65 -9.5; -8.5 67 -18.5 |
| Assistant | -3.5 67 -15.5 |
| Guards | -13.5 71 10.5; 14.5 71 10.5 |
| Standing room / staff view (`arena.spectator`) | 0.5 71 10.5 |
| World spawn (safe, on the rear promenade) | 0 71 10 |
| Stalls rows | chairs at z -4, -2, 0, 2, 4, 6, 8 and y 64 to 70; x -7..-2 and 2..7 |
| VIP rows | z 13 (y 76) and z 15 (y 77); x -10, -9, -6, -5, 5, 6, 9, 10 |

No position refers to an entrance or a foyer; those no longer exist.

## Cameras

The view moves with the camera packet. The game mode never changes.

| # | Shot | Position | Yaw / pitch |
|---|---|---|---|
| 1 | The hall | -9.5 87.5 15.5 | -159.9 / 26.2 |
| 2 | The vault (59-tick glide from 1) | 6.5 78.0 12.5 | 165.1 / -35.4 |
| 3 | The audience | 0.5 75.0 -17.5 | 0.0 / 19.2 |
| 4 | The auctioneer | 3.2 69.6 -10.8 | -144.9 / 2.0 |
| 5 | The photographers | -13.0 67.4 -7.6 | -106.1 / -10.5 |
| 6 | The lot (30-tick glide from 5) | 1.9 69.3 -9.2 | 148.7 / -14.6 |
| 7 | Bidding opens | 8.5 72.8 -18.5 | 20.4 / 13.0 |
| 8 | The stage (45-tick glide from 7) | 0.5 66.4 -2.6 | -180.0 / -28.9 |

Every camera, every glide and the space around the item were checked with all 100 chairs out, and all are clear.

### The presentation

The arena file's timeline runs 29.5 seconds (`build_hall.py` → `TIMELINE`; storyboard
`previews/cinematic-1.0.11-storyboard.jpg`, measurements `previews/cinematic-1.0.11-metrics.json`).

| Time | Shot | Camera | What happens |
|---|---|---|---|
| 0-4 s | The hall | high in the corner by the rose window, across the whole hall to the stage; a slow push of 2.5 blocks | title THE SECRET EXCHANGE |
| 4-10 s | The auctioneer | from the front, a little to his right, 4.6 blocks away: the whole figure, the lectern and the stage; a slow push to 3.9 blocks that keeps him in frame while he speaks | he has turned to the room before the cut, bows at 4.4 s, then two lines |
| 10-14 s | The photographer | the right-hand photographer, low (at his chest height, looking slightly up), 4.5 blocks away from the south; the stage behind him | the stage lights come up; he raises his camera and takes two pictures (arm, flash at the lens, click); the house lights dim at the end |
| 14-22 s | The reveal | straight at the pedestal from 5.5 blocks, standing still; from 17.5 s a slow 30-degree arc | the empty pedestal in the light, sparkle, the lot rises at 15 s (the stage photographer's flash), its name and glow; from 17 s the subtitle with name, rarity and price, below the lot: the camera looks below the lot so the lot sits in the upper third |
| 22-29.5 s | The lot is presented | the auctioneer and the lot in one frame, the stage behind them; from 23.25 s one move down into every viewer's own seat | he presents the lot, then opens the bidding; the house lights return; bidding opens |

The shots were chosen with `render_cinematic.py` and `cands.py`-style candidate renders. Final values: the subject
is 88 to 100% visible in every keyframe, the auctioneer 19 to 24% and the photographer 22 to 23% of the picture
high, the lot at +0.3 (upper third) during the reveal, and no keyframe has more than 6.4% of its picture filled by
blocks closer than 3 blocks. Every path, for all 100 seats, is clear of blocks and seated guests; the fastest turn
is 18 degrees a second, the fastest travel 9.7 blocks a second.

```
SHOTS='{"2":"auctioneer","3":"auctioneer","4":"photographer-2","5":"photographer-2","6":"lot","7":"lot","8":"auctioneer","9":"auctioneer"}' \
  python render_cinematic.py <client.jar> path.csv previews/storyboard 40 --players 60 --reveal 300 0 79 80 140 199 200 240 279 280 340 349 395 439 440 464 530 589
```

The shots were chosen with `render_cinematic.py`, which draws the auctioneer, the photographers with their
camera props, the guests and the lot, and measures every keyframe. Final values: the subject is 94 to 100%
visible in every keyframe, 17 to 34% of the picture high in the close shots, and no keyframe has more than 8%
of its picture filled by blocks closer than 3 blocks. Every path, for all 100 seats, is clear of blocks and
seated guests; the fastest turn is 22 degrees a second.

To render it again:

```
javac -cp <build/classes/java/main>;<snakeyaml.jar> -d out tools/PathDump.java
java -cp <same>;out PathDump out/obsidian_exchange_v2-arena.yml path.csv 40
SHOTS='{"2":"auctioneer","3":"auctioneer","4":"photographer-3","5":"photographer-3","6":"lot","7":"lot"}' \
  python render_cinematic.py <client.jar> path.csv previews/storyboard 40 --players 60 --reveal 262 0 60 160 240 280 380 559
```

### Lighting cues

These are invisible light blocks. Each cue changes at most 8 to 20 blocks and the room returns to rest afterwards.

| Group | Blocks | At rest | During the cue |
|---|---|---|---|
| `house` | 20 over the stalls | level 15 | level 7 when dimmed |
| `stage` | 8 around the pedestal and podium | level 11 | level 15 |

## Installing

The hall is a separate world called `obsidian_exchange_v2`. Try it on a test server first if you can.

1. **Back up** `plugins/BlackMarket/` and the server's world folders.
2. Install BlackMarket (stop the server, add the jar, start).
3. Run `/mv list` and make sure no world called `obsidian_exchange_v2` exists yet.
4. Stop the server. Unzip `world/obsidian_exchange_v2-world.zip` into the server folder; this gives a folder called `obsidian_exchange_v2`. Start the server.
5. Run `/mv import obsidian_exchange_v2 normal`. The void generator and the game rules are stored in the world, so new chunks stay void.
6. Apply the Multiverse settings:
   ```
   /mv modify obsidian_exchange_v2 set gamemode adventure
   /mv modify obsidian_exchange_v2 set pvp false
   /mv modify obsidian_exchange_v2 set hunger false
   /mv modify obsidian_exchange_v2 set allow-weather false
   /mv modify obsidian_exchange_v2 set difficulty peaceful
   /mv modify obsidian_exchange_v2 set keep-spawn-in-memory false
   ```
   With Multiverse-Inventories, give the world its own group, as for the first hall.
7. Run `/blackmarket setup import obsidian_exchange_v2`. This step:
   - backs up auction.yml;
   - copies the positions, seating, lighting cues and timeline;
   - keeps the arena disabled and keeps your safe return;
   - raises `cinematic.max-camera-viewers` to 100;
   - turns an old `camera-mode: SPECTATOR` into `CAMERA`.
8. Finish the setup:
   - `/blackmarket setup safereturn`, standing outside the auction world, if it is not set yet;
   - `/blackmarket setup validate`; it must say "The arena is valid";
   - `/blackmarket setup test`, to sit, watch the whole show and see the reveal; `/blackmarket setup test stop` aborts it;
   - `/blackmarket setup enable`.
9. Set `join.max-participants: 100` in auction.yml (new files already have 100), then run `/blackmarket admin reload`.

To go back to the first hall at any time, run `/blackmarket setup import obsidian_exchange`, then validate
and enable. The old world was never touched.

### Building it from the schematic instead of the zip

1. Create a void world:
   ```
   /mv create obsidian_exchange_v2 normal --world-type FLAT --generator-settings {"layers":[{"block":"minecraft:air","height":1}],"biome":"minecraft:the_void","features":false,"lakes":false,"structure_overrides":[]} --no-structures --no-adjust-spawn
   ```
2. Set the game rules in that world. In 1.21.11 their names are snake_case:
   ```
   /execute in minecraft:obsidian_exchange_v2 run gamerule advance_time false
   /execute in minecraft:obsidian_exchange_v2 run gamerule advance_weather false
   /execute in minecraft:obsidian_exchange_v2 run gamerule spawn_mobs false
   /execute in minecraft:obsidian_exchange_v2 run gamerule spawn_monsters false
   /execute in minecraft:obsidian_exchange_v2 run gamerule random_tick_speed 0
   /execute in minecraft:obsidian_exchange_v2 run gamerule spawn_patrols false
   /execute in minecraft:obsidian_exchange_v2 run gamerule spawn_wandering_traders false
   /execute in minecraft:obsidian_exchange_v2 run gamerule spawn_phantoms false
   /execute in minecraft:obsidian_exchange_v2 run gamerule spawn_wardens false
   /execute in minecraft:obsidian_exchange_v2 run gamerule mob_griefing false
   /execute in minecraft:obsidian_exchange_v2 run gamerule fire_spread_radius_around_player 0
   ```
3. Set the spawn: `/execute in minecraft:obsidian_exchange_v2 run setworldspawn 0 71 10`.
4. Put `obsidian_exchange_v2.schem` in `plugins/WorldEdit/schematics/`. In the new world, run `//schem load obsidian_exchange_v2.schem`, then `//paste`; the origin is 0 64 0.
5. Continue with the Multiverse settings in step 6 above.

The paste works in vanilla-compatible order. Every lantern, candle, carpet and banner has game-valid
support (the generator checks this), so nothing drops when WorldEdit applies neighbour updates.

## A renamed world, and chair positions that differ

- **A renamed world:** import with the name your server uses, for example `/blackmarket setup import obsidian_exchange_v2 Secret_exchange_v2`. Positions do not depend on the world's name.
- **Positions that differ:** if `validate` reports chair positions holding another block, follow "Repairing a renamed hall" in [auction-setup.md](../docs/auction-setup.md): `repair` lists them, `repair confirm` fixes them with a backup, and `repair undo` restores it.
- **Checked:** the shipped ZIP holds the expected block at all 100 chair and 28 light positions.

## Performance (measured on a test server)

The test server ran Paper 1.21.11 with view distance 6 and simulation distance 4.
FancyNpcs, Multiverse-Core 5.8.2, Multiverse-Inventories 5.3.6 and WorldEdit 7.4.2 were installed.

Tick time (Paper `/mspt`, 5-second windows, average / maximum in ms):

| Real clients | Gathering (seated) | Introduction | Bidding |
|---|---|---|---|
| 1 | 0.8 / 3.6 | 0.1 / 0.4 | 0.2 / 1.3 |
| 5 | 1.3 / 11.3 | 0.2 / 0.5 | 0.4 / 12.9 |
| 20 | 2.1 / 67.9 (one spike) | 0.4 / 1.1 | 0.4 / 2.6 |
| 40 | 1.5 / 7.7 | 0.6 / 1.5 | 0.7 / 3.6 |
| 80 | 2.1 / 10.2 | 1.1 / 2.4 | 1.4 / 16.2 |

- **The 67.9 ms tick:** this single spike in the 20-client gathering window is not attributed to anything. The same window at 40 and 80 clients stayed at or below 10.2 ms.
- **Entities in the hall:**
  - one seat mount per seated participant;
  - during the introduction: one camera, the NPCs (7 FancyNpcs, packet-based) and two beam displays;
  - the stand (two displays) while a lot is shown;
  - after the auction: 0.
- **Loaded chunks:** 0 while the hall is empty. With players present, 168 to 180 full chunks; that is the view distance around the hall.
- **Disconnects:** clients all disconnecting in the same tick cost 0.36 s (20 clients), 0.38 s (40) and 0.70 s (80). This happens with or without an auction: it is the server saving players.
- **Client frame rate:** not measured. The test clients do not render.

## Limitations

- **Not checked in a real game client:** it is not verified how the sitting pose, the camera glides, the beam, the reveal, the flashes or the lighting look in a rendered client. The renders here are my own approximation, and the sitting height was computed from the game's riding offsets.
- **Without the camera packet:** on a server where the packet is unavailable, the startup log says so and everyone watches the presentation from their seat.
- **The opera boxes are decoration only.** Players cannot enter them.
