# AquariusProxy

<p align="center">
  <img src="https://img.shields.io/badge/MC-1.21.4-brightgreen.svg" alt="Minecraft"/>
  <img src="https://img.shields.io/badge/version-6.2.0-blue.svg" alt="Version"/>
  <img src="https://img.shields.io/badge/release-stable-brightgreen.svg" alt="Stable"/>
  <img src="https://img.shields.io/badge/license-AGPL--3.0-orange.svg" alt="License"/>
  <a href="https://github.com/aquariusnetwork9/AquariusProxy/releases"><img src="https://img.shields.io/github/downloads/aquariusnetwork9/AquariusProxy/total.svg?label=downloads&color=success" alt="Downloads"/></a>
  <a href="https://github.com/aquariusnetwork9/AquariusProxy/stargazers"><img src="https://img.shields.io/github/stars/aquariusnetwork9/AquariusProxy?label=stars&style=flat" alt="Stars"/></a>
  <a href="https://github.com/aquariusnetwork9/AquariusProxy/commits/1.21.4"><img src="https://img.shields.io/github/last-commit/aquariusnetwork9/AquariusProxy/1.21.4" alt="Last commit"/></a>
</p>

**AquariusProxy** is a headless Minecraft proxy/bot for [2b2t.org](https://www.2b2t.org/) (works on any server), built as a fork of [ZenithProxy](https://github.com/rfresh2/ZenithProxy) by rfresh2.

It keeps everything ZenithProxy does — an always-online account you can also log into and control in-game, driven remotely from Discord, a terminal, or in-game chat — and adds a fix to the inventory engine plus a set of **native automation modules** baked directly into the proxy (no plugin jars to manage): an AFK quarry miner, a packet sniffer, a stasis-pearl loader and filler, a villager trader, a kit-shulker filler, a one-shot regear, an autopilot elytra flyer, an anvil auto-enchanter, an auto-crafter (banners, potions, fireworks included), a schematic builder, a nether highway builder, and a **Postgres-backed stash scanner + payment-gated order picker**. AquariusSentry and World Saver ship inside the jar as built-in plugins.

> 📖 **Setup guides, configuration, and the full command reference live on the [AquariusProxy Wiki](https://github.com/aquariusnetwork9/AquariusProxy/wiki).** This README is just an overview of what's here.

> 🖥 **Run and control your bots from your browser with [Aquarius Bot Manager](https://github.com/aquariusnetwork9/Aquarius-Bot-Manager) (ABM).** It installs Java and AquariusProxy for you, runs as many bots as you like on one machine, and gives each one a live 3D view, a map, its inventory, a console, and switches and settings for the modules on its [Control Surface](https://github.com/aquariusnetwork9/Aquarius-Bot-Manager/wiki/Control-Surface), with their own tabs for the builder, the AutoCrafter, the Renamer and the BundleMaker. It's the easiest way to run AquariusProxy.

> AquariusProxy implements only the Minecraft network protocol (no rendering / lighting / world-gen). It reads, modifies, cancels, and injects packets in either direction. See the original [ZenithProxy](https://github.com/rfresh2/ZenithProxy) project for the proxy fundamentals and the [wiki](https://github.com/aquariusnetwork9/AquariusProxy/wiki) for guides and every command.

---

## Contents

- [What's new in 6.2](#whats-new-in-62)
- [What's new in 6.1](#whats-new-in-61)
- [What's new in 6.0](#whats-new-in-60)
- [What's new in 5.14](#whats-new-in-514)
- [What's different from ZenithProxy](#whats-different-from-zenithproxy)
- [Quick start](#quick-start)
- [Built-in modules](#built-in-modules)
- [Plugins](#plugins)
- [Credits & license](#credits--license)

---

## What's new in 6.2

6.2.0 is a stable release, built by GitHub Actions with a signed build-provenance attestation. It comes as the Java jar (launcher channel `java.1.21.4`) and, for the first time, as native builds for Windows and Linux (`windows.1.21.4`, `linux.1.21.4`). Full notes: **[What's New →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Whats-New)**.

| Change | Status |
| --- | --- |
| **Native builds for Windows and Linux** — run without Java and with less memory; everything built in works the same, plugin jars can't be loaded. [Guide →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Installation#native-build) | ✅ one bot ran on 2b2t with each |
| **Travel** (`travel to <place>`) — from inside one building to inside another: walks, flies, lands softly, opens doors, gates and hatches, never breaks a block. [Guide →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Movement-and-Transport#travel-door-to-door) | ✅ trips between bases on 2b2t |
| **Routines, daily tasks and job reports** — jobs in a row that survive a restart, `tasks add daily`, and a message when a job finished or stopped early and why. [Guide →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Commands-Everyday#routine) | ⚠️ Grim test server |
| **Sorter** (`sorter`) — puts items into the chests they belong in, by signs and item frames, and packs shulkers. [Guide →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Sorter) | ⚠️ Grim test server |
| **Villager Roller** — rolls villagers until they sell the books you want. [Guide →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/VillagerRoller) | ⚠️ Grim test server |
| **Pearl channel** — members pull their own pearl from Discord with `/pearl`. [Guide →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/PearlChannel) | ⚠️ tested with real Discord on a test server |
| **AutoAmethyst built in** — harvests an amethyst geode around the clock. | ⚠️ Grim test server |
| **Faster crafting and kit making** — 10% under 2b2t's click limit, nothing to set. | ✅ measured on 2b2t |
| **Smarter pathfinder** — finds more ways, searches faster, says so when a place can't be reached; `pathfinder walk` never breaks or places a block. | ⚠️ Grim test server; safe walk used on 2b2t |
| **Disconnects say why** — the likely cause under every disconnect, and slow retries when a proxy refuses the bot. [Guide →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Disconnects) | ⚠️ tested against a stand-in server |

---

## What's new in 6.1

6.1.0 is a stable release, built by GitHub Actions with a signed build-provenance attestation and published on the Aquarius Launcher's `java.1.21.4` channel. Full notes: **[What's New →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Whats-New)**.

| Change | Status |
| --- | --- |
| **Litematica builder for big builds** — reads WorldEdit `.schem` / `.schematic` and converts between formats; splits a huge schematic into parts that several bots build together from one storage; fast placing of plain blocks (about 3× faster); elytra travel; take-what's-needed, hand-back, crafting and ender chest storage options; `.litematica check` material check. [Guide →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Litematica) | ⚠️ Grim test server, set to the placement limits measured on 2b2t |
| **Renamer** (`.rename`) — names items at an anvil from an input chest to an output chest. | ⚠️ Grim test server |
| **BundleMaker** (`.bundlemaker`) — crafts, dyes and packs bundles, automatically from supply chests. | ⚠️ Grim test server |
| **KitMaker bundles** — kits can hold bundles with exact contents. | ⚠️ Grim test server |
| **AutoCrafter shulker recolouring** — `.autocraft add recolor <color>` keeps contents and names and crafts the dye from flowers. | ⚠️ Grim test server |

---

## What's new in 6.0

6.0.0 is a stable release, built by GitHub Actions with a signed [build-provenance attestation](https://docs.github.com/actions/security-for-github-actions/using-artifact-attestations) and published on the Aquarius Launcher's `java.1.21.4` channel. Full notes and the version history are on the wiki: **[What's New →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Whats-New)**.

| Change | Status |
| --- | --- |
| **E-bounce works on 2b2t and looks ahead** — changes lanes around blocks in the road, stops and walks through walls and 2-high doorways, follows the road down a step, bounces over slabs and short holes. | ✅ 35-39 b/s with no setbacks on 2b2t |
| **AutoCrafter** — every 1.21.4 crafting recipe to a target count with exact batch sizing and chest / shulker output, plus banners and shields from saved designs, potions (normal, splash, lingering), firework rockets, map and book copies, dyed leather, pots, trims, stonecutter, smithing, cartography and repair-combining. | ✅ crafting + shulker output confirmed on 2b2t; specials tested on a Grim test server |
| **Litematica builder rework** — supported placement order, neighbour clicks, restock from shulkers and storage, signs, item frames and water. | ⚠️ Grim test server |
| **HighwayBuilder rework** — floor width, guardrails, diagonals, lava sealing, ender chest farming. | ⚠️ Grim test server |
| **Enchanter** — ~43% fewer XP bottles, faster throws, exact anvil cost. | ⚠️ Grim test server |
| **Multiple Discord manager roles** — `discord role <id>,<id>` / `role add` / `role del`. | ✅ |

---

## What's new in 5.14

| Change | Status |
| --- | --- |
| **ZenithProxy 3.8.3** — AquariusProxy is now based on ZenithProxy 3.8.3 for Java 1.21.4. | ✅ |
| **E-bounce reworked for Grim** — a new `jumptoggle` input style deploys the elytra only on a fresh jump press, uses the fastest pitch for each tick of the hop, and re-deploys the same tick the server ends the glide. | ⚠️ ~36 b/s with no Grim flags on a test server; not yet confirmed on 2b2t |
| **PearlPlus 2.2.1** — Grim-safe trapdoor clicks, chamber-claim release and restock from a container. | ✅ |
| **PearlPlus web API built in** — the [PearlPlusWebAPI](https://github.com/aquariusnetwork9/PearlPlusWebAPI) HTTP API (`ppApi`) for the PearlPlus client mod, with per-player tokens. | ✅ |
| **AquariusSentry and World Saver built in** — both ship inside the jar; no plugin jars to install. | ✅ |
| **Viewer feed for the Aquarius Bot Manager** — raw block feed, richer entity data, armor trims and enchantment glint for the textured 3D view. | ✅ |
| **6b6t support** — cracked accounts, the login-lobby relay, `/tpa` auto-accept and an elytra hover-flight mode. | ⚠️ not yet tested on 6b6t |

---

## What's different from ZenithProxy

AquariusProxy is ZenithProxy with the following changes:

| Area | Change |
| --- | --- |
| **Package / branding** | Renamed `com.zenith` → `com.aquarius`; the product identifies as **AquariusProxy** (banner, jar, Discord). |
| **Inventory engine** | Fixed `ShiftClick` quick-move so shift-clicking actually moves items on 2b2t / Grim-protected servers. Every container-using module depends on it. |
| **+ Module** | **AquariusMiner** — AFK single-block quarry with ender-chest storage, auto-restock, tool/food management, anti-stall self-healing. |
| **+ Module** | **AquariusSniffer** — live/buffered packet capture with scenario templates + substring filters. |
| **+ Module** | **PearlPlus** — stasis-pearl loader (whisper-to-load), baked in from the PearlPlus 2.2.1 plugin, with the PearlPlusWebAPI HTTP API built in for the PearlPlus client mod. |
| **+ Built-in plugin** | **AquariusSentry** — logs and alerts on what players do around the bot (blocks, containers, combat, entities, chunk history, changes made while the bot was away). |
| **+ Built-in plugin** | **World Saver** — saves the world the bot loads into a singleplayer save. |
| **+ Module** | **VillagerTrader** — fully automatic villager buy/sell/restock/store, baked in from the ZenithProxyVillagerTrader 2.0.3 plugin. |
| **+ Module** | **PearlDrop** — throws ender pearls **into** stasis chambers to stock them (the deposit counterpart to PearlPlus). |
| **+ Module** | **KitMaker** — mass-produces filled kit shulkers from a template shulker + a floor of supply chests. |
| **+ Module** | **Regear** — one-shot resupply: pulls a named kit shulker from an ender chest, empties it, and gears up. |
| **+ Module** | **ElytraPilot** — autopilot elytra flight (climb/glide travel, 2b2t nether-highway bounce, overworld↔nether trip planner). |
| **+ Module** | **Enchanter** — auto-builds max-template gear in an anvil station via the **cheapest anvil combine order**. |
| **+ Module** | **AutoCrafter** — crafts anything to a target count: every crafting recipe, banners, potions, fireworks, trims, stations, shulker packing. |
| **+ Module** | **Litematica builder** — builds `.litematic` / `.nbt` schematics block for block, restocking itself. |
| **+ Module** | **HighwayBuilder** — digs nether highways with an obsidian floor, guardrails and lava sealing. |
| **+ Stash system** | **StashScanner** + **OrderFiller** + native **Order System** — a Postgres/Redis-backed stash census, payment-gated order picker, and Discord order intake/manifest. Reuses the proxy's existing database + Discord layers. See the [Order System wiki](https://github.com/aquariusnetwork9/AquariusProxy/wiki/OrderSystem). |
| **+ Access control (RBAC)** _(beta, new in 5.1.0)_ | Per-user **roles + tokens** that replace the whitelist — gating login, commands, movement, and a localhost HTTP API — with a Discord panel and an in-game mod GUI. Ships **off** (zero behavior change until enabled). See the [Access Control wiki](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Access-Control). |
| **+ Members channel** | An optional **read-only** Discord channel that mirrors a **coordinate-scrubbed** subset of notifications (online/offline/queue/prio/pearl-pulled/visual-range) for non-admin members. RBAC-gated by an **audience role** — coords + proxy IP stripped below their threshold (visual-range coords have a dedicated off-switch); commands never accepted there. Ships **off**. |

These modules are **native built-ins**: no plugin jars, no separate config files. They all default to **off** and add no overhead until enabled. Every setting lives in the main `config.json` under `client.extra.<module>` and is configured entirely through commands ([full reference on the wiki](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Command-Reference)).

Everything from upstream ZenithProxy (AntiAFK, AutoEat, KillAura, AutoTotem, AutoArmor, VisualRange, Spammer, AutoFish, the Discord/terminal/in-game control surfaces, ViaVersion multi-version support, etc.) is still present and unchanged.

---

## Quick start

**Easiest:** install [Aquarius Bot Manager](https://github.com/aquariusnetwork9/Aquarius-Bot-Manager/wiki/Installation), click **🚀 Deploy** and pick **AquariusProxy**. ABM downloads Java and the jar for you, and you control the bot from the dashboard. To run it by hand instead, read on.

> **Platforms & specs.** The **Java build** (the `.jar`, on **Java 21+**) runs on **Windows, Ubuntu/Linux and macOS** and can load plugin jars. The JVM + ViaVersion need roughly **600 MB on top of the OS**, so run it on a host with **at least 1 GB of RAM (2 GB recommended)**. The **[native build](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Installation#native-build)** (new in 6.2) is a normal Windows or Linux program for 64-bit Intel/AMD: no Java and less memory, but no plugin jars. On Linux it needs a system from 2022 or later, such as Ubuntu 22.04.

AquariusProxy runs on **Java 21+**. Build it:

```bash
git clone https://github.com/aquariusnetwork9/AquariusProxy.git
cd AquariusProxy
./gradlew shadowJar          # Windows: gradlew.bat shadowJar
java -jar build/libs/AquariusProxy.jar
```

Or download `AquariusProxy.jar` from the [Releases](https://github.com/aquariusnetwork9/AquariusProxy/releases) page and `java -jar AquariusProxy.jar`. On first start it opens a server on `localhost:25565`; use the `connect` command to log the bot into the destination server.

Release jars are published with a signed [build-provenance attestation](https://docs.github.com/actions/security-for-github-actions/using-artifact-attestations). Verify a downloaded jar against this repo with the [GitHub CLI](https://cli.github.com/):

```bash
gh attestation verify AquariusProxy.jar --repo aquariusnetwork9/AquariusProxy
```

➡️ **Full install, hosting, the ZenithProxy launcher, and the control surfaces (terminal / Discord / in-game) are on the [Installation wiki page](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Installation).**

---

## Built-in modules

Each module below links to its wiki page for the setup guide and commands.

> **Validation status (6.2.0):** every feature is live-validated on 2b2t **except** the ones marked ⚠️ — **PearlDrop**, the **Litematica builder**, the **HighwayBuilder**, the **Renamer**, **BundleMaker**, the **Sorter**, the **Villager Roller**, **routines**, **AutoAmethyst**, the Discord **pearl channel** and ElytraPilot's **multi-leg long-haul** trip planner — which are built and tested on a Grim server but not yet fully run live.

### AquariusMiner — AFK quarry

An autonomous single-block quarry. It clears a rectangular area top-down, layer by layer, mines with the right tool, eats, dodges hazards, banks the haul into shulkers via an ender chest, and self-heals the stalls that normally kill AFK miners on a laggy server.

- Top-down, layer-major clearing of a finite area or an unlimited outward spiral, within a configurable Y band.
- Ender-chest **buffer storage**: places an ender chest, fills/stores shulkers, and silk-touch-recovers the chest; filled shulkers are never carried while mining. (Optionally deposits to physical chests instead.)
- Tool handling that breaks with the best non-silk tool while reserving a silk pick for chest recovery; food restock; junk dropping at an anticheat-safe rate.
- Anti-stall self-healing: reach floor + manual-break assist, verify-and-retry of uncleared sub-boxes, and a tool tug-of-war fix.

📖 [AquariusMiner wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/AquariusMiner)

### AquariusSniffer — packet sniffer

A live/buffered packet inspector for debugging behaviour against the destination server, a **separate toggle** from the miner.

- Observe-only — registers a codec at the head of the pipeline that never alters packets, with **zero per-packet overhead when off**.
- Rolling buffer that survives enable/disable (so `dump` works after you turn it off), plus one-shot timed verbose captures.
- Filter captures by **scenario template** (movement, combat, inventory, blocks, chunks, chat, entities, keepalive) and/or a free-text substring, AND-ed together.

📖 [AquariusSniffer wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/AquariusSniffer)

### PearlPlus — stasis pearl loader

A stasis-pearl loader baked in from the [PearlPlus 2.2.1](https://github.com/duccss/PearlPlus) plugin (by duccss / steve2b2t / Leonetic). Players whisper the bot to teleport themselves home via a stored ender pearl trapped in a stasis chamber. Coexists with ZenithProxy's separate `PearlLoader`.

- Per-player stored pearls (several each, by id + trigger location), an optional default, and a whitelist.
- Whisper `load` / `load <id>` to fire (the word is configurable with `pp loadcommand`); auto-detect of newly placed pearls, optional return-to-start and drop-after-load.
- Grim-safe loading: the bot looks at the trapdoor before clicking, aims at its real interaction box, and releases the chamber claim after a load.
- Optional restock from a configured container after a load, when the bot runs out of pearls.

#### PearlPlus web API

The [PearlPlusWebAPI](https://github.com/aquariusnetwork9/PearlPlusWebAPI) HTTP API is part of AquariusProxy, so the [PearlPlus client mod](https://github.com/aquariusnetwork9/PearlPlusMod-NG) can load pearls without whispering. It is off by default: `ppApi on`, then `ppApi port <port>` / `ppApi bindHost <host>`.

- `POST /pearlplus/status` and `POST /pearlplus/load` with an `Authorization` token; `POST /pearlplus/auth/challenge` + `/verify` for Mojang-verified self-service tokens.
- Per-player tokens that only work for that player's pearls (`ppApi user add|reset|remove <player>`), an optional master token, per-token and failed-login rate limits.
- Settings live in `config.json` under `client.extra.pearlPlus.webApi`. A `PearlPlusWebAPI` or `PearlPlus` jar in `plugins/` is ignored.

📖 [PearlPlus wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/PearlPlus)

### VillagerTrader — automatic trading

Fully automatic villager trading baked in from the [ZenithProxyVillagerTrader 2.0.3](https://github.com/rfresh2/ZenithProxyVillagerTrader) plugin (by rfresh2). It runs your configured trades one at a time, continuously: **restock** inputs from a chest (crafting emerald blocks as needed) → **trade** the nearest matching villager → **store** the output.

- One- or two-input trades, per-trade price caps, restock thresholds/amounts.
- Enchantment filters (only buy a book with the desired enchant at the desired level) and Discord trade-completion notifications.
- The natural way to mass-produce the single-enchant books the [Enchanter](#enchanter--anvil-auto-enchanting) consumes.

📖 [VillagerTrader wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/VillagerTrader)

### AquariusSentry and World Saver — built-in plugins

[AquariusSentry](https://github.com/aquariusnetwork9/AquariusSentry) and [World Saver](https://github.com/aquariusnetwork9/World-Saver) ship inside the jar and load like plugins: same `sentry` / `worldsaver` commands, same config files in `plugins/config/`. A copy of either jar in `plugins/` is ignored, so remove it after updating.

📖 [Built-in plugins wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Built-in-Plugins)

### PearlDrop — stasis pearl filler *(⚠️ not yet validated live)*

The **deposit** counterpart to PearlPlus: instead of pulling a trapped pearl, PearlDrop **throws pearls into** stasis chambers to stock them. It walks to the rim, sneak-overhangs the column, aims at the soul-sand centre, throws a pearl in, and backs off.

- Scans loaded chunks for chambers and lists them with a ready/occupied verdict.
- Deposits by coordinate, by scan index, or into every empty chamber; configurable pearls-per-chamber.
- Exposes a service API so other automation (e.g. a stash-mover) can drive deposits.

📖 [PearlDrop wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/PearlDrop)

### KitMaker — kit shulker filler *(validated live on 2b2t)*

Mass-produces filled "kit" shulkers from one example template shulker — same items, counts, and slots — over and over, until it runs out of shulkers or materials.

- Reads the template from a **placed example shulker box** (read in place — `.km template auto` auto-detects the nearest one) or from a shulker held in a designated chest.
- Auto-discovers and classifies the floor-level containers around it (empty-shulker source, finished-kit deposit that may already hold kits, item sources) — handles any mix of single/double chests in any rotation.
- Configurable match strictness (item type / ignore cosmetics / exact components); **partial kits** when sources run short; never digs the floor.

📖 [KitMaker wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/KitMaker)

### Regear — resupply from a kit shulker

A one-shot resupply: place an ender chest, pull a named **kit shulker** out of it, empty the kit into your inventory, return the empty shulker, optionally equip the armor and offhand a totem — then turn itself off.

- Matches the kit shulker by custom name or by colour; falls back to a placed ender chest within a radius.
- Optional armor equip, offhand totem, return-the-shulker, player-pause, and disable-when-done.

📖 [Regear wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Regear)

### Boat — open-water autopilot *(validated live on 2b2t)*

Drives a boat the bot is seated in across open water to a coordinate. There is no real client in a proxy, so it **reimplements Minecraft's `AbstractBoat` physics server-side** — the bot becomes the boat's controlling client and reports its motion via `MoveVehicle`, exactly like a vanilla client rowing.

- `.boat mount` seats the bot in the nearest empty boat; `.boat goto <x> <z>` steers to the target (turn-to-heading + thrust) and stops on arrival; manual `fwd / back / left / right` for hand control.
- The simulated motion is accepted by 2b2t's vehicle anti-cheat — smooth travel, no rubber-banding.

### Bubble-column transport *(validated live on 2b2t)*

A Baritone pathfinder addition: the planner treats **bubble columns as a movement**, so it rides the bot **up a soul-sand column** (and down a magma column, with a magma-guard) as part of a normal path — `.pathfinder goto <x> <y> <z>` can take a water elevator to a higher floor and exit laterally. Works with **sign-held water columns** (the common no-flood build). Exit-timing is functional but not yet smoothed.

### ElytraPilot — autopilot elytra flight

Autonomous elytra flight: deploys, steers, fires fireworks, simulates its own physics to stay on course, routes through the nether, and lands itself — covering long-haul travel, the 2b2t nether-highway bounce, and a full overworld↔nether trip planner.

- **No-firework highway bounce (e-bounce) — confirmed on 2b2t at 35-39 b/s with no setbacks.** Grim rejects an elytra deploy unless it comes from a fresh jump press and is not repeated on the next tick. The default `jumptoggle` style holds jump on the road, releases it while gliding and taps it while airborne, flies the fastest pitch for each tick of the hop, and re-deploys the same tick the server ends the glide. It looks 8-32 blocks ahead: changes lane around blocks in the road, stops and walks through walls and 2-high doorways, follows the road down a step, and bounces over slabs and short holes. Use `fly highway <dir>` on the 2b2t highways for centre-line steering. Steering uses Minecraft yaw: `fly heading 0` is south, `90` west, `180` north, `-90` east.
- **Baritone-style nether flight** — a per-tick **physics-simulation solver** flies the route the way a human "constantly corrects," and native [nether-pathfinder](https://github.com/babbaj/nether-pathfinder) routing plans a path through *unloaded* chunks in ~1s from seed terrain. `fly trip nether <x> <z>` has flown the full leg and **landed on target at full HP, no totems**; 700-block trips proven, plus lava recovery and totem-pop abort.
- **Overworld flight from spawn** — `fly trip <x> <z>` gears up from nothing (no-line-of-sight container open + self-kill relocation + contents-match kit), then flies a distance-scaled **climb / free-glide** cruise and lands dead-on. A full naked-spawn → 25k → on-target landing is done.
- A chunk-loading governor (won't outrun 2b2t's slow streaming), AutoEat fire/heal integration, and a ~40 b/s speed cap throughout.
- ⚠️ *Not yet fully validated:* the **multi-leg saved-route long-haul** — chaining several flight/highway/portal legs across dimensions to a far destination. The individual legs above are flown-and-proven; a complete multi-leg long-haul run is still pending (a first attempt was cut short by a flight-time cap).

📖 [ElytraPilot wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/ElytraPilot)

### Enchanter — anvil auto-enchanting *(validated live on 2b2t)*

Auto-builds fully-enchanted "max template" gear in an anvil station: pulls un-enchanted gear and pre-made enchanted books from chests and turns them into god gear one piece at a time, in the **cheapest possible anvil order**, funding the XP itself from a chest of bottles.

- **Cheapest anvil order** — an exact search over all binary combine-trees finds the minimum-XP order that keeps every step under the survival "Too Expensive!" cap (a god sword is ~72 levels optimally vs ~171 naively).
- **XP-bottle charging** — tops up to the anvil's real cost just before each step, throwing a bottle every other tick and stopping once the orbs in flight cover it.
- **Gravity-fed anvil pillar** handling: waits for the next anvil to fall + settle when one shatters.
- Built-in **max templates** for swords, tools, all armor, bow/crossbow/trident/mace/fishing rod/elytra/shield, each with variant picks (damage type, fortune vs silk, protection type, …) — plus shears, flint & steel, brush, and carrot/warped-fungus-on-a-stick, covering **every vanilla enchantable item**. Auto-discovers the station layout within 32 blocks.
- **Optional curses** — Curse of Vanishing (any item) and Curse of Binding (worn gear) are independent per-family opt-ins, **never on by default**.

📖 [Enchanter wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Enchanter)

### AutoCrafter — craft anything to a target count

Crafts items until there are as many as you asked for, using every 1.21.4 crafting table recipe. It uses the 2x2 grid when it can, crafts the in-between parts itself, pulls ingredients from nearby chests, and sizes each batch so the inventory and output never overflow. Output goes to the inventory, a chest, or empty shulkers it places, fills, breaks and stores. Also: banners and shields from saved designs (loom + duplication), every potion in normal/splash/lingering form at a brewing stand, firework rockets, map and book copies, dyed leather, decorated pots, tipped arrows, stonecutter and smithing recipes (netherite, trims), cartography, and repair-combining of plain gear. First 2b2t run: three shulkers of 27 diamond armor pieces in about 90 seconds.

📖 [AutoCrafter wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/AutoCrafter)

### Litematica builder — schematic building *(⚠️ not yet validated live)*

Builds a `.litematic` or `.nbt` schematic in the exact block states, in an order that keeps every block supported, with real neighbour clicks. Restocks from shulkers and storage chests, breaks wrong blocks instead of building around them, climbs with a scaffold block it removes at the end, and handles signs, item frames and water.

📖 [Litematica wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Litematica)

### HighwayBuilder — nether highway digger *(⚠️ not yet validated live)*

Tunnels and paves obsidian highways in all 8 directions with adjustable width and guardrails, seals lava the dig exposes (and sources just past the walls), and farms ender chests for obsidian when it runs low.

📖 [HighwayBuilder wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/HighwayBuilder)

### Stash system — scanner + order picker

A stash-organisation bot + payment-gated order picker, built on the proxy's existing Postgres/Redis + Discord layers (no separate Node bot).

- **StashScanner** (`.ss`) — walks a stash of kit shulkers read-only, reads each shulker's contents from its CONTAINER component (never placing one), classifies it as a kit by content signature, and snapshots stock to Postgres. Unreachable chests are skipped + logged; `allowBreak`/`allowPlace` stay off the whole walk.
- **OrderFiller** (`.of`) — pops one **paid** order at a time, withdraws the reserved shulkers (ShiftClick fix), deposits them into the order's outgoing chest, and writes a manifest. Stock drift / unreachable chests surface as shortfalls.
- **Order System** (`.order`) — native order intake (`catalog` / `stock` / `order` / `status` / `cancel`), atomic soft-hold with a TTL reaper, an `orders:paid` Redis adapter for an external shop / TicketTool bot, and a Discord manifest. Stash coordinates never leave the database — customers see only the outgoing chest.

Enable with `database stash on` + `database on`. Tables self-provision on start.

📖 [Order System wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/OrderSystem)

### Access control (RBAC)

A role-based access-control system that **replaces the whitelist** with per-user roles and permissions — so a public
pearl bot, a shared base bot, and an admin can all share one proxy with the right access each.

- **Roles** (`guest` / `user` / `operator` / `admin`, hierarchical) gate connecting, commands, movement, modules, and pearl pulls; **capability presets** (`combat`, `crafting`, `movement`, …) grant abilities in one go.
- **Tokens + a localhost HTTP command API** drive remote control — used by the Discord panel (`perms panel`) and the [ProxyBridge](https://github.com/aquariusnetwork9/ProxyBridge) mod's in-game admin GUI (`/pb admin`) and muted-whisper bypass.
- **Default-deny** (unassigned = no access), a one-command whitelist importer (`perms migrate`), and the owner is always admin (no token, can't be locked out).
- Ships **off** (`permissions.enabled=false`) — zero behavior change until you enable it.

📖 [Access Control wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Access-Control)

---

## Plugins

The modules above are native built-ins, but AquariusProxy also keeps ZenithProxy's **plugin** system: drop-in jars that add your own modules and commands without rebuilding the proxy. Put plugin jars in the `plugins` folder next to the launcher and restart (supported on the **`java`** channel only — the native builds can't load jars at runtime).

Build your own from the **[AquariusProxy Plugin Template](https://github.com/aquariusnetwork9/aquariusproxy-plugin-template)** — the AquariusProxy counterpart to rfresh2's example plugin.

> **Porting note:** a plugin compiled for ZenithProxy will **not** load as-is — AquariusProxy renamed the API package `com.zenith.*` → `com.aquarius.*` (and `ZenithProxyPlugin` → `AquariusProxyPlugin`). Recompiling against AquariusProxy is mechanical; the API shape is unchanged.

📖 [Plugin Development wiki →](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Plugin-Development)

---

## Development

Java 21+ to run; Gradle installs the toolchain it needs to compile.

- `./gradlew run` — build and run a local dev instance
- `./gradlew shadowJar` — build the executable jar to `build/libs/AquariusProxy.jar`
- `./gradlew nativeCompile` — build a GraalVM native image (requires a GraalVM JDK)

---

## Credits & license

- **Original project:** [ZenithProxy](https://github.com/rfresh2/ZenithProxy) by **rfresh2** — AquariusProxy is a fork and would not exist without it.
- **VillagerTrader** module: ported from [ZenithProxyVillagerTrader](https://github.com/rfresh2/ZenithProxyVillagerTrader) by **rfresh2**.
- **PearlPlus** module: ported from [PearlPlus](https://github.com/duccss/PearlPlus) by **duccss / steve2b2t / Leonetic**.
- **PearlPlus web API**: ported from [PearlPlusWebAPI](https://github.com/duccss/PearlPlusWebAPI) by **duccss / rfresh2**.
- **E-bounce**: the jump-toggle input pattern follows [Hyperglide](https://github.com/Ark223/Hyperglide) by **Ark223**; the bounce pitch optimizer is ported from [Musheor](https://github.com/musheck/musheor-addon) by **musheck** (GPL-3.0).

AquariusProxy is licensed under the [GNU Affero General Public License v3.0](https://www.gnu.org/licenses/agpl-3.0.en.html), the same license as ZenithProxy. The original copyright and license are retained — see [LICENSE](LICENSE). As an AGPL work, the full source is available in this repository.

### Special thanks (inherited from ZenithProxy)

[odpay](https://github.com/odpay/) ·
[DaPorkchop_'s Pork2b2tBot](https://github.com/PorkStudios/Pork2b2tBot) ·
[MCProtocolLib](https://github.com/GeyserMC/MCProtocolLib) ·
[Baritone](https://github.com/cabaletta/Baritone) ·
[Netty](https://github.com/netty/netty) ·
[GraalVM](https://graalvm.org/) ·
[ViaVersion](https://github.com/ViaVersion/ViaVersion) ·
[RaphiMC's MinecraftAuth](https://github.com/RaphiMC/MinecraftAuth) ·
[JDA](https://github.com/DV8FromTheWorld/JDA) ·
[JLine](https://github.com/jline/jline3) ·
[Adventure](https://github.com/PaperMC/adventure) ·
and many more open-source libraries.
