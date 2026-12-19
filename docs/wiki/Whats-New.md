# What's New in 5.14

5.14.1 is a **stable** release. GitHub Actions builds it with a signed [build-provenance attestation](https://docs.github.com/actions/security-for-github-actions/using-artifact-attestations) and publishes it on the Aquarius Launcher's **`java.1.21.4`** channel. The full notes and the version history are on the [AquariusProxy wiki](https://github.com/aquariusnetwork9/AquariusProxy/wiki/Whats-New).

## Changes in 5.14.1

| Change | Status |
| --- | --- |
| **Anvil shift-click** — shift-clicks in an anvil now match what the server does (left input first, never into the result, taking the result fills the hotbar first and empties both inputs), so the Enchanter no longer gets its anvil window resent after every combine. | ✅ 27/27 matched, no Grim flags on a test server |

## Changes in 5.14.0

| Change | Status |
| --- | --- |
| **ZenithProxy 3.8.3** — AquariusProxy is now based on ZenithProxy 3.8.3 for Java 1.21.4. | ✅ |
| **E-bounce reworked for Grim** — the new default `jumptoggle` style deploys the elytra only on a fresh jump press, flies the fastest pitch for each tick of the hop, and re-deploys the same tick the server ends the glide. `fly bouncestyle legacy` restores the old style. | ⚠️ ~36 b/s with no Grim flags on a test server; not yet confirmed on 2b2t |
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
| **⚠️ ElytraPilot multi-leg long-haul** | Chains several flight / highway / portal legs across dimensions to a far destination. Single-leg nether and overworld flight are validated. |

## Installing / updating

Use the **Aquarius Launcher** — it pulls the latest `java.1.21.4` build automatically. See [Setup](Setup.md).
