## 2026.52.5 - 2026-12-27

### Before you update
- Nothing to do. No settings or data change.

### Fixes
- With RoyalItems 2026.52.2 or newer, the items a visitor asks for show the RoyalItems lines in the visitor menu, also when RoyalItems doesn't write them on the item.

## 2026.52.4 - 2026-12-27

### Before you update
- Back up `plugins/RoyalGarden/` and your database, as before any update. This version changes no settings and no saved data.
- Update RoyalSkyblock to 2026.52.6 first if other plugins listen to the Garden events. With an older RoyalSkyblock everything else works, and the console says once that other plugins get no events.

### Fixes
- **For developers of other plugins:** other plugins can now listen to the Garden events. They moved from `com.mystipixel.royalgarden.api` to `com.mystipixel.royalskyblock.api.garden` in RoyalSkyblock: plot unlocked, pest killed, visitor served, level up and milestone.
- RoyalGarden understands `world.slime-data-source: mariadb` in RoyalSkyblock's config. This needs RoyalSkyblock 2026.52.6.

## 2026.52.3 - 2026-12-27

A small reliability update for the Composter, visitors and database storage.

### Before you update
- Back up `plugins/RoyalSkyblock/`, your Garden worlds and your databases first.
- Update RoyalSkyblock to 2026.52.5 at the same time. Some of the changes need it.
- This version changes no settings and no saved data, so you can go back to 2026.52.2.
- Coming from a version older than 2026.52.2? Read the 2026.52.2 notes first.
- Servers that share one database have to be stopped and updated together.

### Fixes
- Composter and visitor progress is saved more reliably together with the player's inventory.
- With `storage.type: mysql`, buying, claiming and rewards now pause sooner, within about 3 seconds, when the database can't be reached. They start again by themselves a few seconds after it is back.

## 2026.52.2 - 2026-12-26

Gardens can now be saved in a MySQL database and shared by several servers. Files stay the default.

### Before you update
- Back up `plugins/RoyalSkyblock/`, your Garden worlds and your databases first.
- Update RoyalSkyblock to 2026.52.4 at the same time, and read its notes. Several servers and the command that copies worlds need it.
- **With files, nothing moves.** Every profile keeps the Garden it has, Ironman ones too.
- Your config files are not changed. New settings and messages use their built-in defaults until you add them by hand. For the database, add the `storage` block shown below.
- **Going back to an older version:** older versions only know files. If you switched to the database, run `/garden storage export` first, a minute after the last player left every server, set `storage.type: local`, and only then put the old jar back.

### Features
- **Gardens in a database.** Set this in RoyalGarden's `config.yml` and restart:
  ```yaml
  storage:
    type: mysql
  ```
  It uses the login from RoyalSkyblock's `storage.mysql` block. For another login, add `use-royalskyblock-login: false` and your own `mysql` block under `storage`. The first start moves all Gardens into the database and keeps the files with `.migrated` behind their names.
- **Several servers.** A Garden follows its player from server to server behind a proxy. After a change it opens within a few seconds, and `/garden` typed too early takes the player there as soon as it is ready. After a server crash it can take up to a minute and a half.
- For several servers you need, on every one: the same plugin versions and configs, RoyalSkyblock's `network.enabled`, `storage.type: mysql` in both plugins, and in RoyalSkyblock's `config.yml` `world.slime-data-source: mysql` and a `storage.server-id` of its own (the server's name in the proxy). Read "Several servers, one database" in the README first.
- If your worlds are still in files, copy them with RoyalSkyblock's `/is admin worlds copy file-to-mysql` before anyone joins.
- `/garden storage` shows where Gardens are saved. `/garden storage import` adds the Gardens of a second server. If a profile already has one in the database, that one stays.
- While the database can't be reached, players can go on in their open Garden. Buying, claiming and rewards wait until it is back.
- `/garden visit` only reaches players on the same server.
- Staff commands work on the server that has the Garden open, or on any server while it is open nowhere. Elsewhere they name that server.
- `/garden move` asks for `confirm` before a Garden goes to an Ironman profile.
- A player who leaves a coop is told when their coop Garden is kept but isn't on their profile. Staff can move it with `/garden move`.

### Fixes
- `/garden profiles` and `/garden move` work for offline players.
- Level rewards wait until the player is on the profile that Garden belongs to.
- Money owed for a preset that could not be finished follows the Garden when it moves to another profile, except to Ironman.
- Confirming a preset counts only for the Garden you clicked in.
- Compost, Composter items and visitor trades are saved together with the player.

### Not tested
- MariaDB on a real server (only MySQL 8.4), and BungeeCord (only Velocity).

## 2026.52.1 - 2026-12-25

### Before you update
- Back up your Garden worlds and data first.
- Your config files are not changed. New settings and messages use their built-in defaults until you add them by hand.
- With RoyalContests installed, the desk now shows a "Farming Contests" button. To hide it, add `enabled: false` under `menu.items.contests` in `config.yml`.
- If you go back to 2026.52.0, the friends lists are lost, and levels that cost medals are not for sale.
- RoyalGarden does not support several servers yet. RoyalSkyblock 2026.52.2 keeps its new `network.enabled` off while RoyalGarden is installed.

### Features
- Friends lists: `/garden access add <player>`, `remove <player>` and `list`. Friends may visit whatever the Garden's access is set to. Each Garden has its own list, with up to 50 friends (`visiting.max-friends`, 0 is no limit). Visiting itself is still off by default (`visiting.enabled`).
- The Farming Contests button opens the RoyalContests menu for players with `royalcontests.menu`.
- Crop and Composter upgrades can cost contest medals: write `2 gold_medals`, `5 silver_medals` or `10 bronze_medals` in their `costs`. This needs RoyalContests 2026.52.0 or newer; without it those levels are not for sale. Medals do not work for plots, presets, sprays and traps.
- `%royalgarden_level%` and `%royalgarden_xp%` also work for offline players, so leaderboards keep them.
- Coins paid by the Garden's reward commands are reported to EconGuard when it is installed.

## 2026.52.0 - 2026-12-24

### Before you update
- **Back up first.** Copy your Garden worlds and data. On the first start the plugin also copies every Garden to `backups/`, so make sure there is disk space for it. Gardens stay closed until that copy is done.
- **Every RoyalSkyblock profile now has its own Garden**, Ironman included. An existing Garden goes to the player's oldest profile that is not Ironman (or the oldest one if all are) when they next join; other profiles start a new one. Coop members each have their own Garden. `/garden move` gives one to another profile.
- **Deleting a profile now also deletes its Garden.** A copy stays in `deleted/` for 30 days (`profiles.keep-deleted-days`). `profiles.delete-garden-with-profile: false` keeps the Garden.
- Going back to the old version: put the old jar back and delete `profile-gardens.yml`. If you then update again while that file is still there, Gardens made on the old version in between are not carried over.
- **Sprays and traps are not added to an existing `pests.yml`.** Copy the whole `spray:` and `trap:` sections, `cost` included, from the `pests.yml` in the jar.
- The example Mite pest is a turtle now, because peaceful Gardens remove silverfish. If you copied the example, change the `mob:` line in `plugins/EcoMobs/mobs/pest_mite.yml` to `turtle health:6 scale:0.3`.
- Presets no longer paste crops, only the farm layout. `presets.paste-crops: true` in `config.yml` turns it back on (add the line if it is missing); use that only for presets players pay for.

### Features
- Visit other players' Gardens with `/garden visit` and choose who may come with `/garden access`. Off by default.
- Pest sprays and traps, sold per plot. Off by default.
- An optional confirm click before a plot is bought.
- `/garden profiles` and `/garden move` for staff.
- Triggers, events and progress placeholders for quests, battle passes and leaderboards.
- Costs can be written as `2.5k` or `1.2m`.
- Coins spent in the Garden are reported to EconGuard when it is installed.

### Fixes
- Pests work from the first start, not only after `/garden reload`.
- Pests brought by `/garden pests` are counted and paid for.
- A mistyped price makes something unavailable, never free.
- A broken file switches off only the feature it belongs to.
- Items, refunds and unfinished builds stay with the profile they belong to, and levels and tiers are never paid twice.

## 2026.50.2 - 2026-12-11

### Features
- mayor perks for visitor timer and pest rate (`33debe8`)

## 2026.50.1 - 2026-12-10

### Fixes
- ship current gamerule ids, keep old names working, restore the plot cooldown when a failed rebuild is refunded (`0977455`)
- /garden says why the Garden is disabled instead of Unknown command (`a4c5bf4`)
- Garden placeholders no longer fail while a Garden is changing (`a295df0`)
- a Garden that fails to open no longer stays stuck until restart (`a9ad2c4`)
- refund a paid preset rebuild that fails to build (`e475f57`)
- refund plot unlocks and crop upgrades that cannot be saved (`46c8ecc`)

## 2026.50.0 - 2026-12-10

### Features
- buy a visitor's missing items from RoyalBazaar (`ea910a1`)

### Fixes
- /garden reload says in chat which files were kept (`db0c3e1`)
- review follow-ups for the Garden unloader (`c5548f9`)
- unload empty Gardens, keep the last good config on a typo, restart timers after a host reload (`2399e9a`)
- throttle the milestone action bar and read the progress bar once per reload (`5ebe6d1`)
- build a new Garden's centre plot through the build queue (`75d30b9`)
- compile the milestone world patterns once per reload (`a4e8de0`)
- parse protection switches and spawn reasons once per reload (`b176b59`)
- read a chunk's placed-crop marks once per cane or cactus column (`0ebaa96`)
- keep Garden placeholders from loading state off the main thread (`20d4724`)
- write Garden YAML files on a background writer thread (`8069060`)
- stop parsing offline players' files on every placeholder (`1ea35ee`)
- check the visitor and the player's money before buying from the Bazaar (`03e24a0`)

### Other
- Fix %files% placeholder in reload warning (`55d33bd`)

## 2026.41.0 - 2026-10-10

### Features
- ship eight ready-made farm presets (`9941a3f`)
- ship farmbarn.schem as the default farmhouse (`9acf842`)
- expose garden level, xp and max level (`0079e23`)
- build the farmhouse from a WorldEdit schematic (`065dc36`)
- show the visitor's face at the top of their offer (`5088a92`)
- list wanted amounts on the accept button, one plain icon per item (`88c56c7`)
- show a request's real amount on the offer page (`93f9f03`)
- a drive-through window visitors queue and walk up to (`846a365`)
- %royalgarden_clearing_...% placeholders for plot progress (`fd8c60e`)
- overgrown locked plots that must be cleared before building (`ca203e7`)

### Fixes
- lay melon and pumpkin out as a snake of walkways (`2d5ef92`)
- fill the barn's margin so it meets the surrounding ground (`666a07f`)
- count farmable plots, not the farmhouse, in what players see (`9a71e72`)
- find served visitors anywhere in the Garden, not only at the spots (`ffa59f4`)
- turn Sam to face the desk instead of the back wall (`b1bbf06`)
- read clearing settings through the shipped defaults (`bd8d6f4`)

### Refactors
- read the captured preset name and description from config (`8b10888`)
- read all player-facing text from config (`daf558d`)

### Documentation
- add AGENTS.md with the suite's development standards (`6141cb1`)
- clearing tools for EcoItems and a Garden sidebar for TAB (`586dfb3`)

## 2026.39.1 — 2026-09-26

### ✨ Features
- pests that spawn while farming, infest plots and pay when killed (`26c287d`)
- the Composter, turning crops and fuel into Compost over time (`77aadba`)
- crop upgrades at the desk, granting libreforge effects (`8f81133`)
- serve visitor placeholders as %royalgarden_...% through a PlaceholderAPI expansion (`9348f4a`)
- visitor log page and visitor stat placeholders (`c661cc4`)
- visitors and Copper (`686550c`)
- garden levels (`1355771`)
- crop milestones (`467da7d`)
- configurable costs, rewards and presets; harden protection and saves (`7bdaccb`)

### 🐛 Fixes
- detect unknown item lookups without eco's internal empty-item class (`731a7d5`)
- rename a lambda parameter that shadowed a local in the preset picker (`ad4ed22`)
- use the ISO week-year for release versions (`aa8b15b`)

### ♻️ Refactors
- use eco's SlotProvider instead of the builder marked for removal (`2ce6f65`)

### 📝 Documentation
- document config, presets, permissions and admin commands (`79a6f16`)

## 2026.39.0 — 2026-09-23

### 📝 Documentation
- replace stale release-slot comment (`987653f`)

### 🔧 Other
- paper-api 26.2.build.121-stable -> 26.2.build.123-stable (`9d8d89b`)

## 2026.37.0 — 2026-09-13

_Maintenance release._

## 2026.36.0 — 2026-09-06

### ✨ Features
- bedrock base, and clear a plot before applying anything to it (`2885ca0`)
- pace preset pasting at 12 ticks per row, and guard against overlap (`ae32fa7`)
- named plot presets, replacing the single template (`73e11df`)
- capture a plot as a template and stamp it onto every other plot (`225c168`)
- coloured per-player border, exact plot blocking, no vanilla spawns (`c230fd9`)
- generate the whole board, and use a real world border instead of walls (`b376f6b`)
- plot GUI, unlock state, moving boundary walls, bedrock floor, protection (`7889602`)
- Phase 1 - per-player Garden worlds, farmhouse, Sam and the desk (`b0c585c`)
- RoyalGarden phase 0 - an eco extension skeleton of RoyalSkyblock (`388d6cd`)

### 🐛 Fixes
- open the desk once per click on Sam (`7957323`)
- judge plot generation by the bedrock course, not the surface (`8718d64`)
- resolve eco from repo.auxilor.io instead of the local repository (`4e12676`)
- keep extension data in its own folder, not the host folder (`419649c`)
- remove vanilla mobs already saved into a Garden (`84caa53`)
- declare permission nodes so /garden and /desk are not operators-only (`c8a8f9c`)

### 📝 Documentation
- state the Paper 26.2-or-newer requirement (`f73afd6`)
- align docs and desk text with the all-plots-generated design (`8d0a0c3`)
- record Phase 0 service resolution verified on ASP (`1ebfe96`)
- correct the libreforge claim - it is not bundled by CI either (`cf7bb0a`)

