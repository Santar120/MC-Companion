# Changelog

All notable changes to this project will be documented in this file.

## [0.2.0] - 2026-12-25

### Added
- **Fully-local custom skins** — drop a `skin.png` into `config/companion/` and the companion wears
  it, with **no third-party service and no URL**. The skin is loaded as a local GPU texture and
  swapped in via a `PlayerSkinRenderCache` mixin (covering `getOrDefault`, `createLookup`, and
  `lookup` — the method the Mannequin actually uses). Steve/Alex model auto-detected from the skin's
  arm width, with a manual override.
- **Spawn near the player** — the companion auto-spawns in a 5x5 area around the player on login
  (not on top of them, and not at the far-away world spawn).

### Fixed
- **Offline skin loading** — the skin texture loads and the mixin swaps it in. Fixed the resolution
  path (the Mannequin uses `PlayerSkinRenderCache.lookup`, not `getOrDefault`/`createLookup`), set a
  UUID-matching profile so the mixin can identify the companion, and send the load-skin packet to all
  players (so it isn't dropped right after spawn).
- **Auto-spawn in new worlds** — per-world state is now cleared on world unload, so a new world
  starts fresh and auto-spawns correctly.
- **World-load crash** — fixed `Invalid argument type: string()` by using Minecraft's serializable
  `StringArgument` for command arguments.

### Notes
- Custom skins are fully local/offline (no mineskin upload, no external service). The skin pipeline
  hooks MC's `PlayerSkinRenderCache` (a mixin-able MC class) rather than authlib (which isn't
  mixin-able and validates skin URLs against Mojang's domain).
- Online username skins still work (fetched from Mojang) for those who prefer them.

## [Unreleased]

### Added
- **Skin system:** online username skin mode (fetches a real player's skin from Mojang by
  username — the reliable path), configurable via the config Skin page or `/companion skin
  <username>`. Steve/Alex model auto-detection (from arm width) with a manual `steve`/`alex`
  override. Offline local-skin mode is stubbed (MC's skin pipeline is HTTP-only; local rendering
  is a future enhancement).
- **Debug-tick chat messages:** when `debugTicks` is on, each autonomous cycle announces in chat
  (`[Companion cycle] <name> — job: <job>, conversation: <N> msgs`), so you can see the loop
  running.

### Fixed
- **Speech bubbles config** now actually toggles: bubbles ON → overhead bubble; OFF → message
  pasted into chat (prefixed with the companion's name).
- **Idle over-cycling:** idle companions no longer run autonomous LLM turns every 2s (which was
  spamming the conversation and wasting calls). They only cycle when they have a working job.
- **Custom skin loading:** fixed the `UnsupportedOperationException` (pre-populate the property
  multimap before constructing the PropertyMap).
- **World-load crash:** fixed `Invalid argument type: string()` by using Minecraft's serializable
  `StringArgument` (not Brigadier's) for command arguments.

- **Offline local skins now work:** the mod serves `config/companion/skin.png` over a tight
  loopback-only HTTP server (binds `127.0.0.1` on a random port, serves only that one file, stops
  on world unload) so MC's skin downloader fetches it natively. Safe (nothing external can reach
  it), cheap (one small request, then idle), no dependencies (built-in `HttpServer`).

### Notes
- MC's skin pipeline is HTTP-only (fetches from a URL). The loopback server bridges the local skin
  file into that pipeline cleanly, without a mixin or cache-hack.

## [0.1.0] - 2026-12-24

Initial release. A self-sufficient AI companion for Minecraft 26.4 / Forge 26.4.

### Foundation
- LLM-driven conversation agent (off-thread, tool use) via any OpenAI-compatible server
- Dual-entity companion (invisible Mob "brain" + visible Mannequin "face")
- In-game config screen (LLM settings + auto-spawn)
- Persistent memory (conversation + personality survive restarts, crash-safe JSONL)
- Chunk loader (4x4 chunks) so it works while the player is away
- Bed/death handling (respawn at bed with memories intact)
- True first-person image `sight` tool (needs a vision model) + text `peek`
- Speech bubbles (or chat, configurable)

### 11 autonomous jobs
- Follow, Guard, Fish, Farm, Smelt, Animal, Village, Organize, Craft, Quarry, Idle
- Each runs reliably once set; the LLM only chooses which job

### Self-sufficiency & gear economy
- Job-aware loadouts (gear swaps per job, stashed at home)
- Tier-aware mining (cheapest suitable pickaxe; saves diamond for diamond ore)
- Tool repair at the anvil (diamond/iron metal tools)
- Supply runs (restock torches/pickaxes when low)
- Dump at home (sign-labeled chest sorting, keeps tools/armor/food/torches/material)

### Autonomy
- Auto-coordinator chains jobs: quarry → full → home → dump → cleared → resume
- Conversation-driven area designation ("this is our farm/home")
- Auto-spawn on world load

### Credits
- Built on the lessons of [MC-AI-Player-Mod](https://github.com/Santar120/MC-AI-Player-Mod)
  (archived predecessor): mechanics = code, decisions = LLM.