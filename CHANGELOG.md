# Changelog

All notable changes to this project will be documented in this file.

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