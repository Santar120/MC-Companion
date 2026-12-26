# MC-Companion — Planning Notes (Companion NPC Architecture)

> **Status:** Planning for MC-Companion. The predecessor project (**MC-AI-Player-Mod**) is
> archived on GitHub as a learning artifact and a **source of reusable pieces**.
>
> **Predecessor repo:** https://github.com/Santar120/MC-AI-Player-Mod (archived, read-only)
>
> These notes capture the vision, the strengths/weaknesses learned, the proposed architecture,
> and **which pieces of the old project to reuse or reinterpret** (see "Reusable pieces" below).

---

## Reusable pieces from MC-AI-Player-Mod (the archived predecessor)

The old project isn't wasted — much of it is **proven, working code** to reuse or reinterpret.
When building MC-Companion, pull from these (all in the archived repo):

### Strongly reuse (proven, reliable)
- **Built-in pathfinding** — `NpcMob` + `AmphibiousPathNavigation` (swims, no drift, handles
  water/land). Reuse as-is for the movement layer.
- **The build process** — `BuildShelterTool` (3D-printer layer order, door placement,
  ground-snap, building-site lock). Reuse the build logic.
- **The farm process** — `FarmTool` `tend` action (autonomous till/plant/water/harvest/replant).
  Reuse as the farming job.
- **Perception system** — `describeNearbyInView` / `describePassiveState` (passive nearby-view
  with direction + distance labels). Reuse to give the LLM concrete spatial facts.
- **Combat/defense** — proactive defense (`tickProactiveDefense`), damage-scaled response
  (`respondToAttacker`), auto-equip armor. Reuse for the "protect" job.
- **JSONL crash-safe memory** — `NpcMemory` (JSONL storage, legacy-compatible). Reuse.

### Reuse the concept, reinterpret the implementation
- **A/B/C memory architecture** — the *idea* is sound (reconciler flags events, consolidator
  compresses, briefing gives context). Reuse the concept; you may simplify/reinterpret for the
  companion model (the LLM layer is smaller now).
- **Synchronous movement** — `startSyncWalk` / `tickWalking` (move waits for arrival). Reuse the
  concept for reliable destination travel.
- **Self-healing brain** — `ensureBrainAndState` (recover from lost state). Reuse if keeping a
  similar entity setup.

### Learn from (don't reuse the approach)
- **Full LLM control of mechanics** — the old project let the LLM control mining/building per-step;
  it fumbled. DON'T repeat this. Mechanics = code, decisions = LLM.
- **LLM spatial reasoning** — the LLM can't build a persistent mental map well. Give it concrete
  perception facts instead.

### DECIDED: keep the dual-entity architecture
The dual-entity (Mannequin "face" + NpcMob "brain") is a **proven, working pattern** — the
drift/sync issues were real but got fixed (persistence, sync, self-healing). Once working, it
wasn't actually a problem. **Reuse the dual-entity architecture** for MC-Companion rather than
fighting the Avatar/Mob split for a single entity. (A single entity can't easily be both
player-looking AND have built-in pathfinding; the dual-entity sidesteps that.)

### Where to find them in the archived repo
- Tools/mechanics: `npcmod/src/main/java/com/example/aiplayer/NpcToolRegistry.java`
- Entity/movement: `NpcMob.java`, `NpcManager.java`
- Memory: `NpcMemory.java`, `NpcReconciler.java`, `NpcConsolidator.java`, `NpcSession.java`
- Perception: `NpcAgent.java` (`describeNearbyInView`, `describePassiveState`)
- Combat: `NpcManager.java` (`tickProactiveDefense`, `respondToAttacker`, `autoEquipArmor`)
- Building: `NpcToolRegistry.java` (`BuildShelterTool`), `NpcBlueprint.java`

---

## The core lesson (why we're pivoting)

**LLMs are bad at precise, reliable mechanics but good at conversation and high-level decisions.**

The first mod gave the LLM *full control* over everything (movement, mining, building, perception).
The result: the NPC fumbled mechanics (mined a few logs then left trees incomplete, wandered,
couldn't sustain goals, struggled with spatial reasoning). It asked the LLM to do things it's
genuinely bad at.

**The pivot:** Stop giving the LLM full freedom over mechanics. Instead:
- **Mechanics are pre-defined and reliable** (code, not LLM-decided each time)
- **The LLM's role shrinks** to what it's actually good at: conversation, personality, and
  high-level job decisions ("I'll farm")

---

## The vision: a Companion NPC

A companion that has **pre-defined, reliable jobs** and **designated destinations**, where the
LLM is the **personality + decision-maker**, not the mechanic.

### Key design decisions (so far)

- **SINGLE companion, full context window.** Only ONE AI companion (not multiple), so it gets the
  entire context window to itself — no parallel-NPC coordination or window-splitting. Simplifies
  everything.
- **Drop B (reconciler), keep A + C.** The process is much simpler now (the LLM isn't juggling
  mechanics), so the "subconscious noticer" (B) may not be needed. Keep **A** (conscious actor) and
  **C** (consolidator/memory compression). Re-evaluate B once the simplified flow is built.
- **Jobs only exist if designated.** A job isn't free-floating — it requires a **designated
  destination** (home, farm, mine). How designation works is an open question (see below).
- **Dual-entity architecture** (face + brain) — proven, reuse it.

### The priority-objective model (the adventure vision)

A companion isn't just "one job at a time" — it runs a **priority stack** of objectives. Example:
you and the companion go cave-diving for iron.

| Priority | Objective | Type |
|----------|-----------|------|
| 1 (primary) | Follow the player (the adventure) | Active job |
| 2 | Get iron (the targeted resource) | Passive/active objective |
| 3 | Gather other materials | Secondary passive |
| 4 | Whatever else | Tertiary |
| Always | Defense / protection | Passive background |

So the companion has:
- A **primary job** (follow / farm / mine / adventure)
- **Prioritized resource objectives** (iron first, then other materials) — gathered passively as
  opportunities arise
- **Always-on passive behaviors** (defense, protection) running continuously in the background

The LLM selects the **primary job**; the resource priorities and passives are more automated.

### The atomized-job philosophy (the core principle)

**The AI doesn't do the work — it sets the job and watches it happen. Everything is atomized.**

The LLM's entire job is tiny:
1. **Set the job** (via a tool or inferred from conversation)
2. **Observe** what's happening (passive perception)
3. **Converse** (personality, responses)

The **actual work** (planting, mining, building, defending) is **fully atomized into reliable,
deterministic code processes** that run automatically once the job is set. The LLM never places a
sapling or swings a pickaxe — it just says "I'm farming" and the code does the farming.

### Conversation-driven, NO command line

- The player talks to the companion **conversationally** (even via text-to-speech → text). No
  `/commands` — too unfriendly.
- The companion **infers jobs from conversation:** "Hey, we're going to the caves" → it switches
  to follow. "We need diamonds" → sets diamond as a secondary objective.
- If there's no specific objective ("just going to the caves"), it's just following — no forced
  objective.
- The companion can also use **tools** to change jobs (the AI model calls a tool, not the player
  typing a command).

### Designation via marked areas (the "red zone circle")

A designated area (e.g. a marked farming perimeter) triggers a job when the companion is in/near
it. Example — a 5x5 farming perimeter:
- A **checkerboard pattern** of sapling spots (alternate spots so trees have room to grow)
- The farming job: **confirm each checkerboard spot has a sapling** — if not, walk up and place one
- When a sapling **grows into a tree** → walk to it and **harvest the material** (the gather
  function), passively and automatically
- The AI does NONE of this — it just set the job ("I'm farming") and the atomized process runs

This is the model for ALL jobs: **a designated area + a deterministic algorithm = a job the code
runs while the LLM just observes and converses.**

### The job catalog

The companion has these jobs, each designated by the player (conversation or marked area) and run
by atomized code:

**1. Farming**
- Designate the area (marked perimeter / "this is the farming area"). The AI doesn't need exact
  coords — it selects the job and automatically heads to the marked area.
- The area is pre-tilled by the player (dirt tilled, water spot in the middle, fenced). On the
  backend the AI **detects the tilled dirt** and persists each spot as "till area" (saved in the
  program, not hard-coded).
- **Secondary objective (what to plant):** "let's grow potatoes" → potatoes; "potatoes and corn" →
  both; or "whatever's lowest in the chest."
- **Farm chest:** a chest next to the tilled dirt = the farm output chest (put food in it).

**2. Fishing**
- Walk to the water (dock/deck/port) and say "this is the fishing area." The AI finds the
  closest/largest water and walks there.
- A 3x3/5x5 walking area; when on it and seeing water, it **casts the line** (animation is code).
- The AI just **changes the job to fishing** — casting/reeling is automated.
- **Catch chest:** a chest next to the fishing area = storage for catchings (fish AND whatever
  else fishing yields).

**3. Adventure / Following**
- "Follow me" → the companion follows (adventures, cave-diving, gathering).
- The only job that might NOT have a chest (you're out and about).
- At home, designate a **"dump your junk" chest** (a subroom) — the companion dumps unwanted items
  (collected ore, things not needed) there when it returns home.
- **Exception:** the companion keeps its **tools and armor** (never dumps those).

**4. Animal farming**
- Inside a fence with gates. "This is the cattle destination" / "this is the chicken destination" →
  it knows the animal type. Walk to the pen/coop, designate the type, and it tends them.

**5. Crafting (self-sufficiency)**
- The companion can **craft its own tools** (open the chest, grab materials, make an iron pickaxe
  if there's iron). If it can't (no materials), it just **asks the player** — not a big deal.

**6. Quarrying**
- "Follow me to a spot" → designate a quarry area (5x5 or 10x10).
- The companion **creates a staircase down** against the wall, mining down **one layer at a time**.
- When the quarry is done → it follows you again, or does strip-mining.

**7. Strip-mine mirroring (under follow/adventure)**
- "Follow my lead on the left/right side" → the companion **mirrors your mining** on the opposite
  side (you mine north, it mirrors south).
- It **queues your actions** and copies them on its side.
- **Safety:** if lava is near, it **retreats from the lava** (doesn't walk all the way back to
  start — just backs off the danger).
- NOTE: this is the most mechanically involved job — consider it a later/additional job.

**8. Smelting**
- "This is the smelting destination area" → it detects the furnaces ("I see 16 furnaces in our
  home") and smelts. Or recognizes a smelting room.

**9. Trading / villager-tagging**
- "This is the villager area" → tags it as the trading/villager destination.
- On an adventure: "hey, look, we're in a village" → it **tags the village**.
- Override: "forget the last village, this is our new one" (closer/better).

**10. Guarding**
- At the home area, if it detects a hostile (zombie, skeleton — NOT a creeper, since creepers
  explode), it **kills them** to protect the home.
- The player can walk freely inside the 5x5 safe space around home.

**11. Organizing (chest-room sorting)**
- A **chest room with signs** labeling each chest ("food", "ores", etc.).
- The companion **sorts items autonomously** by the sign labels — whatever item type goes to its
  labeled chest.
- **Completion condition:** the job is DONE when the chest room / chests are full — there's no
  further work. (Don't want chests full of potatoes everywhere.)

### Job priority model (single primary job)

The companion is a **companion, not an enemy** — it has **one primary job at a time**:

1. **Follow/adventure is king:** once "follow me" is on, that means we're on an adventure —
   **everything else is on pause**.
2. **Guarding is the LAST RESORT / default:** the least important job — it's the basics. When
   nothing has been designated, or everything else is done (chests full, inventory full, no more
   smelting opportunities), it just **guards**. It's the fallback state.
3. **Proactive autonomous work:** most of the time the companion is proactive on its own —
   - Has a fishing rod → does fishing.
   - A farm exists → does farming **until the chest is full or its gear breaks**.
   - Smelting is always an opportunity: "let me check the chest and see what to smelt."
   - When the player leaves (chunk loader on) and gives no directive → it **heads back to the
     home destination** and does any of the above autonomously.
4. **Light reporting:** if it has something to say, it says it casually — "oh, by the way, I was
   doing the farming and the chest is full." No forced status spam.

### Home designation

- Walk inside the home structure and say **"this is our home"** (or "we're inside the home, do
  you see it?") → it detects the **enclosed space** and tags it as home.
- **5x5 outside the home = the safe space** — the companion is free to walk/wander there, and the
  player can walk in it too.
- Home anchors: guarding zone, junk chest, chunk-loader center, and the "head back home" default
  when the player leaves.

### Horses / stables — NOT MVP (deferred, like building)
- "Let's get on our horses" → the companion **mounts its own horse** (it knows which one it tamed)
  and rides along. Build stables.
- Not a bad idea, but **no redstone / too complex for MVP** — same category as building. Defer.

### Elytra / mountain travel — NOT MVP (niche)
- Elytra are really hard to get; mountain travel with horses is nice but niche. Defer.

### Village detection — use Minecraft's built-in system
- Minecraft **already has village detection**: the game tracks villages via **POIs (points of
  interest)** — beds, bells, and job-site blocks. A `Village` object per chunk section counts the
  POIs, and villagers use this to claim beds and link to job sites.
- For the companion's "we're in a village" tagging, we can **leverage the game's own village/POI
  tracking** instead of writing our own detector. (Verify the exact API against the target MC
  version's source at implementation time.)

### Job switching — `set_job` / `view_job` tools
- The LLM switches jobs with a **`set_job(job)` tool** — called based on conversation
  ("let's grow potatoes" → farming; "follow me" → follow).
- A **`view_job` tool** lets the LLM (and player) see the current job and its status.
- **Guard rails:** if the LLM tries to set a job that **hasn't been designated/set up yet**, the
  tool returns an error ("that job hasn't been set up yet" / "not properly created") — the
  companion can't run a job whose destination doesn't exist.

### Gear & tools — craft only what's needed
- The companion **crafts its own gear as long as materials exist**, and **only what it needs**:
  if its axe breaks, it crafts an axe — it won't just build axes endlessly.
- Same for pickaxes, swords, etc. No materials → ask the player.

### Beds & death — beds are the spawn point
- Once the home is set up and **beds are placed**, the player says **"do you see the beds?"** and
  assigns them: "you take the left one, I'll take the right one" — or for bunk beds, "I'll take the
  top bed, you take the bottom."
- **The assigned bed becomes the companion's spawn point.**
- **On death:** the companion respawns at its bed/spawn point, but **all memories and data stay
  intact** — the player can just walk back: "oh man, I died, that was a long journey back."

### Perception — image "peek" only (no continuous world-view)
- The companion does **NOT** have a full continuous view of the world — everything runs
  autonomously in code, so it doesn't need to "see" to work.
- Perception is an **on-demand image peek**: the LLM can take a screenshot of what's around it to
  get an **idea** of the world ("what do I see?"). Since it's not building or doing fine mechanics,
  a single image is enough — easiest and perfect for the job.
- This replaces the old project's structured text perception grid: **perception = image.**

### Minimal LLM surface (DECIDED)
- **Chat** (conversation, TTS/STT when player is near)
- **Jobs** (`set_job` / `view_job`)
- **A bit of observation** (the image peek)
- That's it. No movement control, no block-level actions, no command line.

### Mod loader (DECIDED): Forge

### Building — SKIPPED (deliberate compromise)
- The AI can't build effectively; the **human builds their dream home** (they have the mental
  compute). Clean division of labor: human builds, companion assists with jobs.

### Cross-cutting features

**Proximity-based TTS/STT**
- **Player nearby** → TTS/STT kicks in (voice conversation).
- **Player away** → the AI works **autonomously** on its current job (if the job can be done alone
  and it has materials — e.g. fishing needs a rod; farming collects until the chest is full).

**Chunk loader**
- The companion has a **chunk loader** so it can work autonomously even when the player is away.
- Small: **4x4 chunks** (not a crazy 8x8) — keeps it manageable.

### The chest convention (elegant, consistent)

**A chest next to a designated area = that area's output/storage chest.** No complex config — the
companion "sees" the chest next to the area and knows its purpose:
- Farm chest (next to tilled dirt) → farm output
- Fishing chest (next to fishing area) → catchings
- Junk chest (a subroom at home) → dumped unwanted items
- The companion keeps its tools/armor (never dumps those)

### Job catalog summary

| Job | Designation | Mechanics (all code) |
|---|---|---|
| Farming | Redstone circle, or "this is the farming area" (detects tilled dirt + water + chest) | Plant checkerboard, harvest, replant, deposit to chest |
| Fishing | "This is the fishing area" (detects water + chest/boat) | Walk to water, cast, reel, deposit to chest |
| Adventure / Follow | "Follow me" (auto-switches on conversation) | Follow player, defend, gather resources (priority objectives) |
| Animal farming | "This is the cattle/chicken destination" (fence + gate) | Feed, breed, collect (eggs/wool), tend pen |
| Crafting | Self-sufficiency | Craft own tools/armor from chest materials; ask player if short |
| Quarrying | "Follow me to a spot" (5x5/10x10) | Staircase down, mine layer by layer |
| Strip-mine mirroring | "Follow my lead on the left/right" | Mirror player's mining, retreat from lava |
| Smelting | "This is the smelting destination area" | Detect furnaces, smelt, deposit |
| Trading / villager-tag | "This is the villager area" / "we're in a village" | Tag village, trade; "forget the last village" overrides |
| Guarding | Home area (5x5 safe space) | Kill hostiles (zombies/skeletons, not creepers); the LAST-RESORT/default job |
| Organizing | Chest room with signs ("food", "ores") | Sort items by label; done when chests are full |
| Building | — | **SKIPPED** — human builds |
| Horses / stables | — | **NOT MVP** — deferred (too complex, no redstone) |

**Cross-cutting:** proximity-based TTS/STT (voice when player near, autonomous when away),
chunk loader (4x4 chunks) for autonomous work, single-primary-job priority model
(follow pauses everything; guarding is the fallback; proactive work when player is away),
light casual reporting ("by the way, the chest is full").

### Why this matters

This is the antidote to the old project's failure mode. The old NPC had to *decide and execute*
every micro-action (place this block, mine that log) — and fumbled. The new model **removes the
mechanics from the LLM entirely.** The LLM sets a job; code executes it reliably. The LLM's only
jobs are conversation, observation, and high-level job selection.

### Designation (open question — how do objectives get set?)

- **Player command:** `/companion sethome`, `/companion objective iron` — explicit designation
- **Conversation:** "let's go get some iron" → companion infers the objective
- **Both:** player designates key spots (home/farm/mine); conversation sets temporary objectives

### How it works

1. **Pre-defined jobs** (reliable code processes, not LLM-fumbled):
   - **Farming** — till → plant → water → harvest → replant (works every time)
   - **Mining** — mine the WHOLE tree/vein (not "a few logs then stop")
   - **Building** — the defined build process
   - **Following** — follow a player (parameterized, automatic)
   - **Protecting** — defend against hostiles

2. **Designated destinations** (by player or NPC):
   - "This is the farming area"
   - "This is your home"
   - "This is the mining spot"
   - The NPC travels to a destination and runs the pre-defined job there

3. **The LLM's role (what it's good at):**
   - **Conversational** — talking, personality, responding to the player
   - **Job orientation** — "we're low on food → I'll switch to farming"
   - **Context/awareness** — seeing for context, NOT for controlling movement
   - The LLM decides **WHICH job**, not **HOW** to execute it

### The flow (example)

- Player: "follow me" → NPC switches to follow mode (parameterized, automatic)
- Player: "we're low on food" → NPC decides "I'll farm" → **automatically** navigates to the
  farming destination → runs the pre-defined farming process → protects itself → resumes
- The **pathfinder handles movement** (to the destination), the **pre-defined process handles the
  job**, the **LLM handles the conversation and the job choice**

---

## Strengths to KEEP from this project

These pieces work and can be reused/adapted for the next mod:

- **Built-in pathfinding** (AmphibiousPathNavigation) — reliable movement, swims, no drift
- **The build process** (build_shelter) — 3D-printer order, door, ground-snap, building-site lock
- **The farm process** (farm tend) — autonomous tending
- **The A/B/C memory architecture** — reconciler (B) flags memorable events, consolidator (C)
  compresses, briefing (to A) gives context. This is sound and reusable.
- **Perception system** — passive nearby-view with directions/distances (gives the LLM concrete
  spatial facts to reason over, compensating for its spatial weakness)
- **Combat/defense** — proactive defense, damage-scaled response
- **JSONL crash-safe memory**, **synchronous movement**, **self-healing brain**

---

## Weaknesses to AVOID in the next mod

- **Don't let the LLM control mechanics** (mining each log, placing each block) — it fumbles
- **Don't rely on LLM spatial reasoning** — it can't build a persistent mental map well
- **Don't give "full freedom"** — it leads to wandering, flailing, incomplete actions
- **Don't make the LLM sustain goals through pure prompting** — it drifts; use structure
- **Avoid the dual-entity complexity** if possible (the Mannequin+NpcMob split caused drift/sync
  issues; a single well-designed entity is cleaner)

---

## Proposed architecture for the next mod

```
┌─────────────────────────────────────────────────────────┐
│  LLM Layer (conversation + decisions)                    │
│  - Personality, chat, responses                          │
│  - Job CHOICE: "I'll farm" / "I'll follow" / "I'll mine" │
│  - Context awareness (sees for context, not control)     │
└────────────────────────┬────────────────────────────────┘
                         │ decides WHICH job
                         ▼
┌─────────────────────────────────────────────────────────┐
│  Job Orchestrator (code)                                 │
│  - Switches to the chosen job                            │
│  - Navigates to the job's destination                    │
│  - Runs the pre-defined job process                      │
│  - Protects itself / resumes when done                   │
└────────────────────────┬────────────────────────────────┘
                         │ executes
                         ▼
┌─────────────────────────────────────────────────────────┐
│  Pre-defined Job Processes (reliable code)               │
│  - Farming: till/plant/water/harvest/replant             │
│  - Mining: mine whole tree/vein                          │
│  - Building: build_shelter process                       │
│  - Following: follow player (parameterized)              │
│  - Protecting: defend against hostiles                   │
└────────────────────────┬────────────────────────────────┘
                         │ uses
                         ▼
┌─────────────────────────────────────────────────────────┐
│  Foundations (reusable from this project)                │
│  - Pathfinding (AmphibiousPathNavigation)                │
│  - Perception (passive nearby-view)                      │
│  - Memory (A/B/C: reconciler/consolidator/briefing)      │
│  - Combat (proactive defense)                            │
└─────────────────────────────────────────────────────────┘
```

### Key design principles

1. **Mechanics = code, decisions = LLM.** The LLM picks the job; code executes it reliably.
2. **Destinations are designated.** Jobs run at specific places (home, farm, mine), not wherever
   the NPC wanders.
3. **The LLM sees for context, not control.** Perception informs the LLM's decisions; it doesn't
   drive movement block-by-block.
4. **Jobs are stateful and resumable.** "Low on food → farm → resume" — the job system manages
   the flow, the LLM just initiates it.
5. **Reuse the working foundations.** Pathfinding, memory (A/B/C), perception, combat — these work.

---

## Open questions to resolve when starting the next mod

- [x] ~~Single entity vs. dual-entity?~~ → **DECIDED: keep dual-entity** (AvatarRenderer requires
  `Avatar & ClientAvatarEntity`; PathNavigation requires `Mob`; Java has no multiple inheritance —
  a single entity with both player look AND pathfinding is impossible).
- [x] ~~How does the LLM switch jobs?~~ → **DECIDED: `set_job` / `view_job` tools** with guard
  rails (can't set a job whose destination isn't designated).
- [x] ~~How are destinations designated?~~ → **DECIDED: conversation-driven** ("this is the X
  area" / "this is our home") + marked areas (redstone circle for farm, chest convention). No
  command line.
- [x] ~~Death handling?~~ → **DECIDED: beds are spawn points**; on death, respawn at bed with
  memories intact; player walks back.
- [x] ~~How does the LLM "see for context"?~~ → **DECIDED: image "peek" only** — on-demand
  screenshot for an idea of the world; no continuous world-view (everything runs in code).
- [x] ~~Minimal LLM surface?~~ → **DECIDED: chat + jobs (set_job/view_job) + observation (image
  peek).** Nothing else.
- [x] ~~Mod loader?~~ → **DECIDED: Forge.**
- [x] ~~Generic area-detection vs. per-job detectors?~~ → **DECIDED: per-job detectors** — each
  job scans for its own signature blocks, marks the area + range, and saves it (see "Area
  detection" below).

### Area detection — DECIDED: per-job detectors

When the player designates an area ("hey, do you see our farm area?"), the **job's own detector**
scans for that job's signature blocks, marks the area, and saves it. Each detector:

1. **Scans** for its signature blocks around the current position (within a detection range).
2. **Marks** the found blocks as the area, and computes a **range/center** from them.
3. **Saves** it — so the companion knows where the area is **even if it's 1000 blocks away** (it
   just navigates back when the job runs).

**Farming detector (the worked example):**
- While following the player to the farm field (dirt already tilled, 5x5 except the middle water
  spot), the player asks "do you see our farm area? Do you see all the tilled dirt?"
- The detector finds the tilled dirt, marks those blocks as the farm area, and marks the chunk /
  range from the center of the farm → now it knows where the farm is.
- When the farming job runs, it walks all the way over (distance doesn't matter).
- If dirt has reverted to untilled → it **grabs the hoe and re-tills**.
- Then it plants (per the secondary objective). If there's a **fence**, the pathfinder finds the
  path, **opens the gate** (or a pressure plate makes it easier), goes inside, does the farm work,
  closes the gate, and goes back out.

**Fishing detector:**
- Wherever the companion is standing + the agreed range **in the direction of the water** = the
  fishing area. If it detects a **chest** next to it / inside the designated range → that's the
  catch chest.

**Smelting detector:**
- Quick **3D scan** for furnaces → marks the furnaces + a range → done.

**Home detector:**
- Same pattern: detect the home structure → then set the **range of the safe space outside the
  perimeter** → done.

**Why per-job (not one generic scanner):** each detector is simple, self-contained, and easy to
reason about — and the "scan → mark → save range" pattern is identical across jobs, so it's really
one shared *pattern* with per-job signatures.

---

## Community feature requests (planned, not built)

These are ideas the community has asked for. They are **not implemented** — recorded here so they
can be picked up later, and so the design questions are captured before any work starts.

### 3D positional TTS (spatial audio) — investigated, not working yet

**The idea:** the companion's voice plays as a *positional* 3D sound, so volume and left/right
panning react to where the player is relative to the companion (walk around it and you hear it
louder/quieter and on the left/right accordingly). Minecraft already does this for all its own
sounds (via OpenAL), so the infrastructure exists — the hard part is getting *dynamically-generated
TTS speech* into that positional pipeline.

**What we tried (and why it crashed):** generating the speech to a file (macOS `say -o speech.caf`
→ `afconvert` → 16-bit PCM WAV works), then loading it into an OpenAL buffer and calling
`alGenBuffers`/`alBufferData`/`alSourcePlay` directly via LWJGL. This **crashed the game** (native
segfault, no Java exception — uncatchable). Root cause (confirmed via research): OpenAL's context is
**thread-local** and Minecraft's audio system (`Library`/`Channel`/`SoundEngine`) **owns** it. Calling
OpenAL directly either has no current context (→ segfault) or races with Minecraft's audio thread
(→ crash). The experimental code is kept but gated behind `ttsSpatial` (default **false**); plain OS
TTS is the stable default.

**The canonical solution (used by Simple Voice Chat, TouhouLittleMaid, and Numen/MineAI — a TTS
companion mod):** DON'T touch OpenAL directly. Instead:
1. Generate the TTS audio (we already have the `say` → WAV → PCM pipeline in `MacTtsFile`).
2. Create a **custom `SoundInstance`** (subclass `AbstractTickableSoundInstance`, or
   `EntityBoundSoundInstance` to auto-follow the companion) with `attenuation = LINEAR`,
   `relative = false`, and x/y/z set to the companion's position (updated in `tick()`).
3. Provide the PCM via a custom **`AudioStream`** (`getFormat()` returns 16-bit mono LE; `read(int)`
   returns a **direct** ByteBuffer, empty when exhausted).
4. Register a placeholder sound in `sounds.json` with `"stream": true` (the stream flag makes the
   `SoundEngine` take the streaming path and call the instance's stream hook). The referenced ogg is
   never actually read.
5. Play via `Minecraft.getInstance().getSoundManager().play(instance)` on the client thread — letting
   Minecraft's `SoundEngine` manage the OpenAL context and positional audio.
6. Bake gain into the PCM (the engine clamps instance volume to 1.0).

**The Forge-specific catch:** the easy Fabric hook (`SoundInstance.getAudioStream(...)` override, used
by geckolib/TouhouLittleMaid) is **Fabric-only** (added via mixin/interface injection) and does NOT
exist in vanilla/Forge 26.4. In Forge, streaming is resolved via `SoundBufferLibrary.getStream(Identifier,
boolean)`, which loads from the **resource pack system** by Identifier. So to inject custom PCM in
Forge, you'd need to register a **custom resource** (a custom `ResourcePack`/resource provider) that
the `SoundBufferLibrary` can resolve by your sound's Identifier. That's the substantial remaining
piece — it's doable but requires custom resource-pack infrastructure.

**Status:** *Investigated — plain TTS is stable; 3D positional TTS needs the custom-resource-pack
streaming approach above. Revisit as a focused project.* The `MacTtsFile` PCM-generation pipeline and
the `OpenAlPositionalPlayer`/`OsTts` scaffolding are already in the codebase as a starting point.

### Whisper mode (proximity-based speech) — requested

**The idea:** the companion's speech mode adapts to how far the listener is:
- **Nearby (within proximity):** the companion **whispers** — a quieter, more intimate delivery
  (and the TTS would use a whisper/quiet voice instead of a public one).
- **Far away:** the companion speaks **publicly** (normal volume / the configured voice), or the
  message goes to chat.

This ties into the existing proximity speech bubbles (which already fade by distance) and the OS
TTS. The interesting design questions:
- What counts as "whisper distance" vs "public distance"? (Could reuse the bubble fade-near/far
  config, or be its own setting.)
- For TTS: macOS `say` supports different voices/rates; a "whisper" could be a lower rate/volume or
  a specific whisper-capable voice. Windows/Linux equivalents vary.
- Should it be a `/whisper` command the player uses, or automatic based on proximity? (The request
  leans toward automatic proximity, with maybe a manual `/whisper` override.)
- Multiplayer: each player's proximity is independent, so "whisper vs public" would be per-listener.

**Status:** *Requested — not started.* Future plan; add it if the community wants proximity-aware
whispering.

### Multi-companion support (requested)

**The idea:** support more than one companion at the same time. The current single-companion design
was a deliberate MVP choice (full context window, no crosstalk), but the LLM surface is now small
enough that running several companions in parallel is feasible.

**The open design questions (community input wanted):**

1. **Multiple APIs / multiple models?** Some server owners may want companions backed by *different*
   providers — e.g. one companion on OpenAI, another on Gemini, another on a local model. That means
   per-companion LLM endpoint + API key + model selection, not one global setting.
2. **Multiple companions on the SAME API?** If the provider supports parallel requests, several
   companions could share one endpoint/key (simpler config, but they share rate limits).
3. **Multiple machines?** Two very powerful models may warrant two separate servers/machines, each
   running its own companion. This is really a deployment question (run two server instances) rather
   than a mod feature, but worth noting.
4. **Naming:** companions should be individually renameable (the name is already per-companion via
   the spawn config / `set_name`), so "rename it respectively" is mostly solved — but the LLM
   *profile* (which API/model) would need to be per-companion too.
5. **Shared topology / hybrid?** The community may want a *shared* setup — e.g. all companions on
   one shared API pool (one endpoint, round-robin or per-companion assignment), or a *combination*
   of the routes above (some companions on a shared API, others on dedicated endpoints/machines).
   A flexible "companion profile" system (each companion picks any profile: shared pool, dedicated
   endpoint, or local model) would cover all of these at once. We're curious which route the
   community actually gravitates toward before committing to a design.

**The scale problem (and why "bring your own model" matters):** if a server has, say, 30 players
each with their own companion, and they all share one API endpoint, the context window spins up and
down per request — meaning each person waits ~5 minutes for their turn, and replies get extremely
slow. The fix is **distributed inference**: if server admins allow custom NPCs, players can run
their *own* models from their own computers (local LLMs), filling the compute gap and freeing up the
shared endpoint for everyone else. So the winning design is likely **hybrid**: a shared pool for
those who want it, plus "bring your own model/endpoint" for players who'd rather run their own
compute. Either way, the per-companion profile system (above) is the flexible foundation that makes
all of these topologies possible.

**What it would take (rough):**
- Per-companion state: each companion already has its own `CompanionAgent` + `CompanionState` +
  conversation memory, so the conversation layer is already per-companion. The main work is making
  the **LLM endpoint/model configurable per companion** instead of globally.
- Spawn management: a way to spawn/name/assign multiple companions (currently one auto-spawn).
- Avoiding crosstalk: each companion's conversation stays separate (already true), but job
  coordination (e.g. two companions mining the same quarry) would need care.
- Config: a list of companion profiles (name, personality, API endpoint, key, model) rather than a
  single set of LLM settings.

**Status:** *Requested — not started.* Depends on community interest and which of the above routes
they prefer.

---

## Summary

The first mod was a **successful experiment** — it taught us exactly what LLMs can and can't do
in a Minecraft context. The next mod applies that lesson: **pre-defined reliable mechanics +
LLM for conversation and job decisions.** The pieces we built aren't wasted; they become the
reliable mechanics layer, and the LLM layer shrinks to what it does best.

This isn't "giving up" — it's **graduating to a better design** based on real evidence.