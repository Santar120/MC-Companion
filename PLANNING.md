# Next Mod — Planning Notes (Companion NPC Architecture)

> **Status:** Planning for the NEXT mod. This project (MC-AI-Player-Mod) is archived on GitHub
> as a learning artifact. These notes capture the vision, the strengths/weaknesses learned, and
> the proposed architecture for the next iteration.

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

- [ ] Single entity vs. dual-entity? (Lean: single, well-designed, to avoid drift/sync issues)
- [ ] How are destinations designated? (Player command? NPC decides? Both?)
- [ ] How does the LLM "see for context" without controlling movement? (Passive perception feed?)
- [ ] Job-switching mechanics: how does "I'll farm" trigger the auto-navigate + run?
- [ ] What's the minimal LLM surface? (Maybe just: chat + a few job-choice decisions?)
- [ ] Mod loader / MC version for the next mod? (Forge again, or Fabric?)

---

## Summary

The first mod was a **successful experiment** — it taught us exactly what LLMs can and can't do
in a Minecraft context. The next mod applies that lesson: **pre-defined reliable mechanics +
LLM for conversation and job decisions.** The pieces we built aren't wasted; they become the
reliable mechanics layer, and the LLM layer shrinks to what it does best.

This isn't "giving up" — it's **graduating to a better design** based on real evidence.