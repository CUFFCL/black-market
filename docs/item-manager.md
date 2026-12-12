# Item manager: a guide for staff

The item manager puts many items into the Black Market or the Secret Exchange at once and sorts them into
rarities for you. You check the result, change what you disagree with, and confirm. Nothing is on sale or
auctioned before you press **CONFIRM AND SAVE**.

```
OPEN ITEM BOX -> ADD ALL ITEMS -> NEXT -> AUTOMATIC RARITY SORT -> REVIEW -> LEFT/RIGHT-CLICK TO ADJUST -> CONFIRM
```

It works the same for both catalogues. They stay separate: an item added to the Black Market is not
auctioned, and an item added to the Secret Exchange is not sold by the merchant.

| Where | Menu path | Permission |
|---|---|---|
| Black Market (the merchant) | `/blackmarket admin` -> **Black Market Items** -> **Add Items** | `blackmarket.admin.shop` |
| Secret Exchange (auctions) | `/blackmarket admin` -> **Secret Exchange** -> **Auction Items** -> **Add Items** | `blackmarket.admin.auction` |

## The six rarities

| Rarity | Colour |
|---|---|
| Common | white / grey |
| Uncommon | green |
| Rare | aqua |
| Epic | purple |
| Legendary | gold |
| Mythic | red |

Item rarities are not market tiers. A *Legendary market* is a kind of market event (see step 7); the items it
sells each have their own rarity.

## 1. Add many items to the Black Market

1. Put the items in your inventory. Anything works: renamed and enchanted gear, custom-model items, items of
   other plugins, stacks.
2. `/blackmarket admin` -> **Black Market Items** -> **Add Items**.
3. **Click each item in your own inventory** (the lower half of the screen). A copy is staged; the counter in
   the middle shows how many. **Stage my whole inventory** stages everything at once.
4. Press the big green **NEXT**.

Good to know:

- Your items stay with you. The plugin stores an exact copy (name, lore, enchantments, custom model data,
  attributes, plugin data); nothing is taken from you and nothing is duplicated into your inventory.
- Clicking the same item twice stages it once.
- Click a staged item to take it out again; **Clear the draft** takes all out (it asks first).
- The staging area has pages of 36. A draft holds up to 540 items.
- **Closing the menu keeps the draft**, also over a restart. *Add Items* continues where you stopped.

## 2. Add items to the Secret Exchange

The same steps under `/blackmarket admin` -> **Secret Exchange** -> **Auction Items** -> **Add Items**.

Each lot gets a **starting bid** and a **minimum raise**. Unless you set your own, the starting bid is the
rarity's default and the raise is 10% of it (both in **Auction Settings**). New lots are **one-off** (switched
off once sold) unless you make them repeatable, and they have the **weight** 10 (see step 6).

## 3. Review and adjust the rarities

After NEXT the items are read (enchantments, attributes, names, lore, custom models, plugin data) and sorted.
This happens off the main thread and takes a moment. Then **✦ REVIEW YOUR ITEMS** opens:

- The six rarities are always shown, also empty ones, with the number of items, how many are enabled, and the
  chance after saving (the chance now in brackets).
- **⚠ Needs review** (the bell in the middle) collects the items where the evidence was weak or close to the
  border between two rarities.

Open a rarity to see its items. Every item shows its suggested rarity and **why** (for example
"Netherite sword (+34), Sharpness X (+50)"), whether you changed it, its price, stock or bid, and whether it is
enabled.

| Click on an item | What it does |
|---|---|
| **Left-click** | one rarity higher (Mythic is the highest: nothing wraps around) |
| **Right-click** | one rarity lower (Common is the lowest) |
| **Shift-click** | its settings: choose an exact rarity, reset to the suggestion, price, stock and per-player limit (shop) or starting bid, raise and repeatable (auction), enabled, weight, keep a second copy, remove from the draft |

An item you move goes to that rarity's page. **Shift-click a rarity** on the review screen to give all of its
items one price or starting bid at once ("default" puts them back on the rarity's default).

Items that are **already saved** in the catalogue are marked "Already saved as #id: skipped on save". To add a
second copy on purpose, shift-click it and switch **keep a second copy** on.

## 4. Confirm, or cancel

Press **FINISH**. The summary shows how many items are ready, how many of each rarity, how many you changed and
how many still need review. Then:

- **✔ CONFIRM AND SAVE** adds all of them, or none: if anything goes wrong (a full disk, for example),
  nothing is added, your draft is kept and the message says why. Try again or cancel.
- **◀ BACK TO REVIEW** goes back.
- **CANCEL DRAFT** throws the draft away (it asks first). Nothing in the catalogue changes.

A rarity you chose by hand is **remembered for exactly that item**: the next time the same item is added, it
gets your choice as its suggestion.

## 5. Change the rarities of items that are already saved

**Rarity Categories** (in both hubs) shows the saved items by rarity, with each rarity's chance.

- Left- and right-click an item to move it one rarity up or down. This is saved at once and remembered.
- Shift-left-click edits the item in Manage Items; shift-right-click copies it into the other catalogue's
  draft (it asks first; you review and save it there).
- **Suggest rarities for saved items** sorts the saved items again with the current rules, as a preview. You
  see every suggested change; nothing changes until you press CONFIRM AND SAVE. **Reset all to suggestions**
  takes every suggestion at once. Items whose rarity was chosen by hand keep it as their suggestion.
- **Forget learned rarities** clears the remembered choices (saved items do not change).

The old one-item editors are still there as **Manage Items**.

## 6. Default prices and the auction's selection chances

- **Black Market Items -> Shop Settings -> Default prices per rarity** and **Secret Exchange -> Auction Items ->
  Auction Settings** set the default price, starting bid and raise per rarity. Saved items keep their own.
- **Secret Exchange -> Auction Items -> Selection Chances** decides which items become the lots:
  - **SEQUENTIAL**: the first enabled items in catalogue order.
  - **WEIGHTED_RANDOM**: for each lot a rarity is drawn by its weight (default Common 35, Uncommon 25, Rare 20,
    Epic 12, Legendary 6, Mythic 2), then an item of that rarity by its own weight. The menu shows the real
    chances: a rarity without enabled items gets 0% and its share goes to the others. The same item is never
    chosen twice for one auction, the previous auction's items wait when others are available, and a sold
    one-off item is never auctioned again.

## 7. Market tiers: Market Rarities & Spawns

`/blackmarket admin` -> **Market Rarities & Spawns** lists the market tiers (Normal 75, Rare 19, Legendary 5,
Mythic 1 by default). For each tier: the configured and the **effective** chance, the eligible items, the lowest
item rarity, the promise, whether it is available now, and the arrival cinematic. Left/right-click changes the
weight by one, shift-left types a weight, shift-right opens all of the tier's settings.

The effective chance is what really happens now: a tier that promises an item (a Mythic market promises a
Mythic item) is only used when such an item is in stock; otherwise its chance goes to its fallback. A market
never promises a missing Mythic, and its name, colours, announcement and map circle always follow the tier
it really is.

## 8. The automatic auction

`/blackmarket auction` (players and staff), **Secret Exchange** -> **Scheduling and timing**, and
`/blackmarket admin status` show what the automatic auction is doing:

| State | Meaning |
|---|---|
| DISABLED | `schedule.auto` is off (or auctions are switched off) |
| SCHEDULED | the next automatic auction is in ... |
| WAITING_FOR_PLAYERS | the wait is over, but too few players are online: "waits for players: 1/3 online". It starts as soon as enough are online; the countdown does not start again |
| WAITING_FOR_ITEMS | no auction item is enabled |
| ARENA_UNAVAILABLE | the arena is not ready (staff see why) |
| STARTING, JOINING, RUNNING | the auction is opening, open for joining, or running |
| RETRYING_AFTER_FAILURE | the last start failed; it tries again after 1, 2, 5, then every 10 minutes |

Players only see that it waits for players or is delayed; staff also see the reason. The log gets one line when
the reason changes, never one a second. **Players needed** (`schedule.min-players`) is in Scheduling and timing.

## How the suggestion is made (rarity.yml)

The suggestion is local and never random: the same item always gets the same suggestion.

1. A rarity staff chose before for exactly this item.
2. Otherwise the first matching **rule** of `plugins/BlackMarket/rarity.yml` (bundled: dragon egg
   Mythic, spawn eggs Epic, spawners Legendary).
3. Otherwise **points**: the material (netherite gear 34, elytra 45, ...), the game's own rarity, enchantments
   (3 per level, 8 per level above the game's maximum, 6 for treasure enchantments, minus 4 for curses, at most
   50), attributes, an own name, lore, a custom model, unbreakable, plugin data and keywords such as "mythic"
   or "legendary". 10 points is Uncommon, 22 Rare, 38 Epic, 58 Legendary, 80 Mythic.

A custom item with nothing but a model, plugin data, a name and lore is at most **Epic** and marked for review;
so is a renamed plain item whose name alone would make it rarer. Real stats (enchantments, attributes,
unbreakable) count fully. Edit rarity.yml and run `/blackmarket admin reload` to change any of this. The file
never changes saved items.

## Commands and files that still work

The older tools keep working: `/blackmarket admin auction additem`, the one-item editors
(now **Manage Items**), all settings files. The drafts live in their own database tables
(`item_drafts`, `item_draft_state`) and the remembered rarities in `rarity_memory`.
