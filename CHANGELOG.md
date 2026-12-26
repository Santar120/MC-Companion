# Changelog

All notable changes to this project will be documented in this file.

## [Unreleased]

### Added
- **Auto-sprint while following** — the companion breaks into a sprint (with dust particles at its
  feet) when you're running or when you get far enough apart that walking would visibly fall behind
  (8+ blocks). It uses Minecraft's own sprint speed boost (1.3x), so it runs at the same relative
  speed you do, and drops back to a walk as it closes in.
- **Woodcutter job** (`wood`) — chops nearby trees and collects the wood. Works anywhere (scans for
  logs within ~8 blocks), uses an axe if it has one, and deposits collected wood into a nearby chest.
  Set it with `set_job('wood')` near some trees. It now **looks at the log, walks toward it, swings
  its arm, and plays the break particles + sound** so the chopping is visible/audible instead of the
  block instantly vanishing. Chopping speed now depends on the tool, like a player: a diamond axe is
  much faster than a wooden one, an Efficiency-enchanted axe is faster still, and bare hands are the
  slowest.
- **Progressive wood-chopping animation** — the woodcutter now mines logs *progressively* like a
  player: the block shows cracking stages over time (instead of instantly vanishing), and bare hands
  are genuinely slow (~3s per log) while good tools are fast. It swings its arm while mining and plays
  the break effects when the log finally gives way.
- **General item pickup** — the companion picks up dropped items near it (tools, wood, mob drops,
  food) into its inventory, like a player. This is how you give it items: just drop them at its feet
  (e.g. throw it an axe and it'll grab it).
- **Tool-dependent speed & damage across all jobs** — tools now matter everywhere, like a player:
  the **quarry** mines faster with a better pickaxe, the **farm** tends faster with a better hoe, and
  the **guard** hits harder with a better sword (diamond sword > wooden sword; bare hands are weakest).
  Efficiency-enchanted tools are faster/stronger still. Tools also take wear and tear from use.
- **`inventory` tool** — the companion can now see what it's carrying (items + counts), so it can
  answer "how much wood do you have?" accurately instead of guessing.
- **`give` tool** — the companion can hand you its items: ask for "your wood" (or a specific item) or
  "everything," and it drops the item(s) at your feet for you to pick up. Supports an optional
  **quantity** ("give me 20 oak logs" drops exactly 20); with no number it gives a single stack
  instead of dumping the whole haul.
- **`snap_to_block` tool** — centers the companion on the block it's standing on (and faces the
  player) so you can build around it without it being off-center.
- **Real combat** — the companion is now a target hostiles actually attack (a lightweight taunt makes
  nearby monsters target it), so guarding is a real fight. The guard job now **fights creepers** too
  (approaching + striking fast to kill them before they detonate) instead of avoiding them — it only
  backs off from a creeper whose fuse is already lit (about to explode).
- **Death message in chat** — when the companion is defeated, a chat message announces it and where
  it's respawning (so it's not confusing when it vanishes and reappears elsewhere). Its memory is
  intact — it keeps the same ID and conversation, so you can pick up where you left off.
- **Personal, always-on chunk loader** — the companion now has his own chunk loader that's **always
  on** (not tied to jobs/roles) and **follows him as he moves**, so he's "his own entity": his chunks
  stay loaded whether he's working, idle, or traveling, even when you're far away. (Replaces the old
  job-based chunk loading.)
- **Fixed duplicate-spawn on world re-entry** — when the companion was far away (e.g. respawned at its
  bed after dying) and you logged in elsewhere, a second companion could spawn because the first wasn't
  in a loaded chunk. Now the companion's position is persisted, his chunk is force-loaded on world
  start so he's found and restored, and auto-spawn won't create a duplicate when a companion already
  exists in this world.
- **TTS queue** — speech messages now play one at a time in order instead of overlapping, so the
  companion's voice is clean even when several messages arrive quickly.
- **Water-edge hop while following** — the companion now hops out of the water at a same-level
  water→land edge (it used to stall swimming into the ledge). Uses the pathfinder's own built-in
  stuck detector (`isStuck()`) and gives a single small hop (with a cooldown) rather than fighting
  the pathfinder, so there's no weird back-and-forth.
- **`/dm` direct messages** — privately message a companion with `/dm <name> <message>`; the reply
  comes back as a **DM only you see** (not a public speech bubble), and it works at **any distance**
  (no hearing limit). Nearby public chat still works as before — `/dm` is the explicit private option.
- **Personality-driven secret-keeping** — the companion treats private things you tell it as
  confidential, and its **personality** decides what to do with them: a mischievous one might let a
  secret slip as a joke or piece of gossip (occasionally, playfully), a loyal one guards them and
  never reveals them, and a neutral one keeps them reasonably. Secrets are inferred from context — no
  special command needed.
- **STT model preloads on game start** — the speech model now preloads as soon as the game is active
  (and the prefetch is coordinated with first use so there's no duplicate load), plus the recognizer
  is warmed up in the background so your **first push-to-talk is instant** (no frame hitch).
- **Reliable replies** — if the AI responds with plain text instead of using its "say" tool, the
  reply is still delivered (DM for `/dm`, public bubble/chat otherwise), so the companion always
  answers.
- **`whisper` tool (contextual private replies)** — during a conversation the companion can now
  choose to reply **publicly** (`say`, a speech bubble) or **privately** (`whisper`, only you see it)
  based on context — e.g. it'll whisper when confirming a secret or sharing something personal, even
  if you asked publicly. Pairs with the personality-driven secret-keeping.
- **Push-to-talk no longer triggers while typing** — the mic/indicator no longer lights up when you
  have a screen open (chat, inventory, pause menu), so typing a letter that happens to be your
  push-to-talk key won't accidentally start a recording.
- **Proximity chat (NPC-style)** — public chat is now **open to everyone**: the companion hears your
  chat from anywhere (no 32-block cutoff) and replies based on proximity — nearby players get the
  overhead speech bubble + 3D voice, farther players get the reply in chat. The companion's **voice
  and speech bubble now fade smoothly with distance** (NPC-style "gradually quieter as you walk
  away"): the voice attenuates and is gone by ~32 blocks, and the bubble fades out by ~24.
- **Hunger system** — the companion gets a player-like hunger bar that drains as it travels and
  works (faster when sprinting or working a job). It eats food from its inventory automatically when
  hungry. It will **never starve to death** — at 0 hunger it just moves slower (slowness effect) and
  stops healing. When hunger gets very low and it has no food, it heads home to eat from the home
  chests, or asks you for food in chat if there's none. **Feed it by dropping food at its feet** —
  dropped food nearby is absorbed straight into its inventory. Its hunger is visible via the `peek`
  tool, and it can mention being hungry to you.

## [0.3.0] - 2026-12-26

The **voice update** — push-to-talk speech-to-text input and text-to-speech output, including true
3D positional audio.

### Added — Speech-to-Text (push-to-talk voice input)
- **Hold a key to talk** to the companion — your voice is transcribed offline via Vosk and sent as a
  chat message, so the companion hears and replies to it.
- **Auto-download** — enabling voice input automatically downloads the Vosk engine + speech model
  into `config/companion/stt/` (no manual setup). A "Download model now" button with a live
  percentage is on the Voice config page.
- **Model accuracy tiers** — small (~40MB, fast) / medium (~130MB) / large (1.5GB+, best), via a
  cycling toggle button. Languages without a medium/large model fall back to small.
- **On-screen listening indicator** — a red XP-style bar that fills with mic activity (growing from
  the center outward) while you hold the key, plus the live partial transcription above it.
- **Review before sending** — transcribed messages are previewed with a countdown (default 5s):
  hold the key to redo, tap once to cancel, or **double-tap to send immediately**.
- **Configurable** — language, push-to-talk key, model size, review delay, and preview text position,
  all on the Voice config page.

### Added — Text-to-Speech
- **The companion speaks aloud** using your OS's built-in voice (macOS `say`, Windows SAPI, Linux
  espeak), with voice selection (macOS) and a configurable speech bubble sync.
- **3D positional audio** — the companion's voice plays through Minecraft's own audio pipeline
  (`ChannelAccess` + `SoundBuffer`), so volume and left/right panning react to your position: walk
  around it and hear it on the left/right, louder/quieter by distance (headphones recommended).

### Added — Other
- **Animated "Thinking..." bubble** — shown above the companion while it processes, with cycling
  dots, extending through the whole pipeline until it actually speaks.
- **Proximity speech bubbles** — bubbles show for nearby players (fading by distance) and farther
  players get the message in chat, so nothing is lost. Configurable bubble range + fade distances.
- **macOS microphone patch** (opt-in) — the official launcher lacks mic permission; an opt-in patch
  adds the usage description + re-signs the launcher so macOS prompts for mic access.

### Fixed
- **"NPC" nametag** — hid the vanilla Mannequin's default "NPC" description line (a second line
  below the nametag) so only the companion's name shows.
- **Companion actually follows** — strengthened the system prompt so the companion calls the
  `set_job` tool when asked to follow/guard/etc. (instead of just talking about it).
- **Chat crash** — transcribed messages are truncated to the 256-char chat limit (a long message
  previously threw "String too big" and crashed the connection).
- **TTS sample rate** — fixed a WAV-header offset bug that played the voice 2x fast/squeaky.
- **Audio stops on quit** — the voice no longer keeps playing after leaving a world.

### Notes
- 3D positional audio is macOS-first for the TTS generation (`say`/`afconvert`); the playback
  pipeline is cross-platform. Windows/Linux would only need their own TTS-to-PCM path.
- See PLANNING.md for the full design discussion and the 3D-audio journey (the separate-OpenAL-device
  approach vs. the winning Minecraft-pipeline approach).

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