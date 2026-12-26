# Companion — A Self-Sufficient AI Companion for Minecraft

A Minecraft **Forge** mod that adds a single AI **companion** NPC driven by a large language model
(via any OpenAI-compatible server such as **llama.cpp**, **Ollama**, **LM Studio**, OpenAI, or
OpenRouter). Unlike a typical "AI NPC" mod, the companion's **mechanics are pre-defined, reliable
code** — the LLM only handles **conversation, personality, and choosing which job to run**. It
doesn't fumble block-by-block mechanics; it sets a job and the code executes it reliably.

The companion is genuinely **self-sufficient**: it manages its own inventory, repairs its tools,
restocks supplies, dumps junk at home, remembers you across restarts, and keeps working (in loaded
chunks) even while you're away.

> **Why this design?** This mod is the successor to [MC-AI-Player-Mod](https://github.com/Santar120/MC-AI-Player-Mod)
> (archived). That project let the LLM control every mechanic (mine each block, place each block)
> and it fumbled — LLMs are bad at precise Minecraft mechanics. **The lesson:** mechanics = code,
> decisions = LLM. Companion flips the design: the LLM picks *which* job, and reliable code does the
> *how*. Built on that hard-won experience.

---

## The core idea

```
┌─────────────────────────────────────────────┐
│  LLM Layer (conversation + decisions)        │
│  personality, chat, chooses WHICH job        │
└───────────────────┬─────────────────────────┘
                    │ decides which job
                    ▼
┌─────────────────────────────────────────────┐
│  Job Orchestrator (code)                     │
│  navigates to the destination, runs the job  │
└───────────────────┬─────────────────────────┘
                    │ executes
                    ▼
┌─────────────────────────────────────────────┐
│  Pre-defined Job Processes (reliable code)   │
│  farm / fish / quarry / smelt / craft / ...  │
└─────────────────────────────────────────────┘
```

The LLM's entire surface is tiny: **chat**, **choose a job** (`set_job`/`view_job`), **designate
areas** ("this is our farm"), and **observe** (text `peek` + image `sight`). It never places a block
or swings a pickaxe — the code does that.

---

## Features

**12 autonomous jobs** (each runs reliably once set; the LLM only chooses):
- **Follow** — trails the player, keeps distance; auto-sprints when you run or get far apart
- **Guard** — proactive defense (fights hostiles, avoids creepers)
- **Wood** — chops nearby trees, collects wood, deposits to a chest (works anywhere)
- **Fish** — walks to water, casts, reels, deposits to a chest
- **Farm** — plants/harvests/replants at the farm, fills the chest
- **Smelt** — loads the furnace, fuels it, collects output
- **Animal** — breeds animals, collects wool/eggs
- **Village** — goes to the village (the player trades manually)
- **Organize** — sorts items into sign-labeled chests by category
- **Craft** — crafts missing/broken tools from inventory materials
- **Quarry** — digs a pit, stages the walls, mines target-driven with torches
- **Idle** — does nothing (the fallback)

**Self-sufficiency & gear economy:**
- **Job-aware loadouts** — on switching jobs, heads home, equips the gear that job needs (mining →
  torches + picks; fishing → rod; farming → hoe + seeds), stashes the rest at home
- **Tier-aware mining** — uses the cheapest suitable pickaxe (saves the diamond pick for diamond ore)
- **Tool repair** — repairs nearly-broken diamond/iron tools at the anvil instead of discarding them
- **Supply runs** — heads home to restock torches/pickaxes when low
- **Dump at home** — unloads excess into sign-labeled chests, keeping tools/armor/food/torches/material
- **Hunger** — gets hungry like a player (drains as it travels/works), eats from its inventory when
  hungry, never starves to death (just slows down at 0). Heads home to eat when very low, or asks
  you for food. Feed it by dropping food at its feet.
- **Item pickup** — picks up dropped items near it (tools, wood, drops) into its inventory. Give it
  items by dropping them at its feet (e.g. throw it an axe).

**Autonomy:**
- **Auto-coordinator** — chains jobs autonomously: quarry → inventory full → home → dump → cleared →
  quarry again. Inventory state is the trigger; no micromanagement needed.
- **Chunk loader** — keeps a 4x4-chunk area loaded so it works while you're away
- **Persistent memory** — conversation + personality survive restarts (crash-safe JSONL)
- **Bed/death** — designate a bed as its respawn point; on death it respawns there with memories intact

**Perception & conversation:**
- **Image `sight`** — a true first-person view from the companion's eyes (needs a vision model)
- **Text `peek`** — a textual sense of surroundings (positions, health, nearby entities)
- **Speech bubbles** — overhead bubbles, or paste into chat (configurable)
- **Proximity bubbles** — bubbles show for nearby players; farther players get it in chat
- **Conversation-driven designation** — "this is our farm", "follow me", "we're looking for diamonds"

**Voice (v0.3.0):**
- **Push-to-talk voice input (STT)** — hold a key to speak; your voice is transcribed offline via
  Vosk (auto-downloaded, no manual setup) and sent to the companion
- **Model accuracy tiers** — small (~40MB, fast) / medium (~130MB) / large (1.5GB+, best)
- **On-screen listening indicator** — a red XP-style bar fills with mic activity + live partial text
- **Review before sending** — preview the transcribed message with a countdown; hold to redo, tap to cancel
- **Text-to-speech (TTS)** — the companion speaks aloud using your OS's built-in voice (macOS/Windows/Linux)
- **TTS voice selection + 3D spatial audio** — pick your macOS voice; the companion's speech plays
  as a true 3D positional sound (walk around it and hear it on the left/right, louder/quieter by
  distance — headphones recommended)

> **⚠️ macOS microphone note:** The official Minecraft Launcher is not packaged with a microphone
> usage description / entitlement, so on macOS the game **cannot request mic access** — the mic
> returns silence and no permission prompt appears (this is a known Mojang packaging gap, not a bug
> in this mod). If you see "No microphone audio detected" while holding the push-to-talk key, that's
> the cause. **Workaround:** use a launcher that is a proper signed app bundle and can be granted mic
> access (e.g. [PrismLauncher](https://prismlauncher.org/)), grant it microphone permission in
> System Settings → Privacy & Security → Microphone, and STT will work. Windows and Linux are
> unaffected.

**Quality of life:**
- In-game **config screen** (Mods → Companion → Config) — LLM settings + auto-spawn, no file editing
- **Auto-spawn** — the companion spawns automatically on world load (configurable name/personality)
- **Custom skin** — drop a `skin.png` into `config/companion/` and the companion uses it
- `/companion spawn` / `/companion personality` commands (for debugging/creative)

---

## Planned / requested features

These are community-requested ideas that are **not yet implemented**. See [PLANNING.md](PLANNING.md)
for the full design discussion.

- **Multi-companion support** — run several companions at once. The open questions (which the
  community can weigh in on): multiple APIs/models per companion (e.g. one on OpenAI, one on
  Gemini), multiple companions sharing one API, or multiple machines each running their own.
  Open an issue if you'd like this — feedback on the design direction is welcome.
- **Whisper mode (proximity-based speech)** — the companion whispers to nearby players (quieter
  delivery / whisper TTS) and speaks publicly to those farther away, adapting to proximity (with
  maybe a manual `/whisper` override). Ties into the existing proximity bubbles + OS TTS.

---

## Requirements

- **Minecraft** 26.4
- **Forge** 26.4 (67.0.4+)
- **Java** 25
- An **OpenAI-compatible LLM server** (llama.cpp, Ollama, LM Studio, OpenAI, OpenRouter, ...).
  A **vision-capable model** is needed for the image `sight` tool (text works for everything else).

---

## Installation

1. Drop the jar into your `mods/` folder.
2. Launch Minecraft.
3. Go to **Mods → Companion → Config** and set your LLM server (base URL, API key, model).
4. (Optional) Enable **auto-spawn** on the Spawn page, or use `/companion spawn <name>`.
5. Talk to your companion!

---

## Skin

The companion's skin is configurable (Mods → Companion → Config → **Skin** page, or
`/companion skin <username>`):

- **Online mode (default):** set a username and the companion wears **that real player's skin**,
  fetched from Mojang (exactly how real players' skins work). Reliable.
- **Offline mode:** use a local `config/companion/skin.png`. The mod serves it over a **tight
  loopback-only HTTP server** (binds to `127.0.0.1` on a random port, serves only that one file,
  stops on world unload) so MC's skin downloader can fetch it natively. Nothing external can reach
  it; it exists only long enough to hand MC your skin.
- **Model:** `auto` (detect Steve vs Alex from the skin's arm width), or force `steve` (classic
  4px arms) / `alex` (slim 3px arms).

---

## Usage

Everything is **conversation-driven** — no command line needed for normal play:

- *"Follow me"* → it follows
- *"This is our farm"* → it designates the farm area
- *"Go farm"* / *"we're low on food"* → it farms
- *"We're looking for diamonds"* → it sets the quarry target
- *"Quarry here"* → it digs the quarry
- *"Do you see the beds? You take that one"* → it sets its respawn bed
- *"What are you doing?"* → it reports its current job

The companion also works **autonomously**: when its inventory fills or supplies run low, it heads
home to dump/restock on its own, then resumes its job.

---

## Building from source

```bash
./gradlew build
```

The jar is produced at `build/libs/companion-<version>.jar`.

---

## Credits & inspiration

Inspired by (and built on the lessons of) [MC-AI-Player-Mod](https://github.com/Santar120/MC-AI-Player-Mod),
the predecessor project. That mod proved the foundations (pathfinding, dual-entity rendering, the
LLM client, speech bubbles) and taught us exactly what LLMs can't do in Minecraft. Companion applies
that lesson: **mechanics = code, decisions = LLM.**

---

## License

MIT — see [LICENSE](LICENSE).

---

*Tested on Minecraft 26.4 / Forge 67.0.4 / Java 25. This is a passion project; feedback and
contributions welcome.*