# What's New in 6.0

6.0.0 is a **stable** release. GitHub Actions builds it with a signed [build-provenance attestation](https://docs.github.com/actions/security-for-github-actions/using-artifact-attestations) and publishes it on the Aquarius Launcher's **`java.1.21.4`** channel. The full notes and the version history are on the [AquariusProxy wiki](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Whats-New).

## Changes in 6.0.0

| Change | Status |
| --- | --- |
| **E-bounce obstacle lookahead** — scans 8-32 blocks ahead while bouncing: changes lane around blocks in the road (highway mode), stops and walks through full walls and 2-high doorways, follows the road down a 1-block step, bounces over slab bumps and short holes, and walks past anything that causes a setback loop. `fly heading` snaps to the spawn highway's centre line when the bot is on one. | ✅ jumptoggle bounce confirmed on 2b2t: 35-39 b/s, no setbacks; lane changes and stops confirmed on 2b2t. Road-level following tested on a Grim test server |
| **AutoCrafter** (`autocraft`) — every 1.21.4 crafting table recipe to a target count: 2x2 grid when possible, intermediates crafted, ingredients pulled from nearby containers, exact output-fit sizing, output to inventory, a chest, or filled shulkers. Banners and shields from saved designs (`banner`), loom and duplication; firework rockets (`firework`); map/book copies, dyed leather, decorated pots, tipped arrows; stonecutter, smithing (netherite + trims) and cartography; brewing-stand potions in every form; one-shot repair-combining of plain gear. | ✅ crafting + shulker output confirmed on 2b2t (3 × 27 diamond armor). Banners, potions, stations and repair tested on a Grim test server |
| **Litematica builder rework** — support-ordered placement with neighbour clicks and an airplace fallback, redstone order, restock from shulkers and storage chests, wrong blocks broken instead of accepted, scaffold cleanup, signs (text/dye/glow/wax), item frames and water. | ⚠️ tested on a Grim test server |
| **HighwayBuilder rework** — adjustable floor width, guardrails, cardinal and diagonal directions, lava-source sealing past the walls, ender chest farming inside a netherrack box, shulker and ender chest restock, fall recovery. | ⚠️ tested on a Grim test server |
| **Enchanter** — throws XP bottles every other tick and tops up to the anvil's real cost (~43% fewer bottles); pulls only the bottles it needs. | ⚠️ tested on a Grim test server |
| **Multiple Discord manager roles** — `discord role <id>,<id>`, `discord role add <id>`, `discord role del <id>`. Any listed role counts as manager; manager pings mention every role. A single role ID keeps working. | ✅ |
| **Viewer** — inventory, sign text and map image updates for the Aquarius Bot Manager. | ✅ |

## Changes in 5.14.1

| Change | Status |
| --- | --- |
| **Anvil shift-click** — shift-clicks in an anvil now match what the server does (left input first, never into the result, taking the result fills the hotbar first and empties both inputs), so the Enchanter no longer gets its anvil window resent after every combine. | ✅ 27/27 matched, no Grim flags on a test server |

## Changes in 5.14.0

| Change | Status |
| --- | --- |
| **ZenithProxy 3.8.3** — AquariusProxy is now based on ZenithProxy 3.8.3 for Java 1.21.4. | ✅ |
| **E-bounce reworked for Grim** — the new default `jumptoggle` style deploys the elytra only on a fresh jump press, flies the fastest pitch for each tick of the hop, and re-deploys the same tick the server ends the glide. `fly bouncestyle legacy` restores the old style. | ✅ confirmed on 2b2t (35-39 b/s, no setbacks) |
| **PearlPlus 2.2.1** — Grim-safe trapdoor clicks, chamber-claim release and restock from a container. | ✅ |
| **PearlPlus web API built in** — `ppApi`, the HTTP API the PearlPlus client mod uses, with per-player tokens. Off by default. | ✅ |
| **AquariusSentry and World Saver built in** — both ship inside the jar. A copy of either jar in `plugins/` is ignored. | ✅ |
| **Viewer feed** — raw block feed, richer entity data, armor trims and enchantment glint for the Aquarius Bot Manager's textured 3D view. | ✅ |
| **6b6t support** — cracked accounts, the login-lobby relay, `/tpa` auto-accept and an elytra hover-flight mode. | ⚠️ not yet tested on 6b6t |

## Not yet fully run live

| Module | What it does |
| --- | --- |
| **⚠️ PearlDrop** | Throws ender pearls *into* stasis chambers to stock them — the deposit counterpart to PearlPlus. |
| **⚠️ Enchanter** (`/enc`) | Auto-builds god gear in an anvil station in the cheapest anvil-combine order, self-funding XP from bottles. |
| **⚠️ Litematica builder / HighwayBuilder** | Reworked in 6.0.0; run on a test server, not yet on 2b2t. |
| **⚠️ ElytraPilot multi-leg long-haul** | Chains several flight / highway / portal legs across dimensions to a far destination. Single-leg nether and overworld flight are validated. |

## Installing / updating

Use the **Aquarius Launcher** — it pulls the latest `java.1.21.4` build automatically. See [Setup](Setup.md).
