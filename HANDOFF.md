# HANDOFF — MC-Companion scaffold (pick up here)

> **Purpose of this file:** This chat session is ending because the workspace folder is changing.
> This doc tells the next session (opened in the `MC-Companion` folder) exactly what was done,
> what's left, and the key facts needed to continue without re-deriving anything.
>
> **Read this first, then read `PLANNING.md`** (the full design blueprint — all design decisions
> are locked in there).

---

## 1. What this project is

**MC-Companion** is the successor to the archived **MC-AI-Player-Mod** (a sibling folder:
`../AI Player Minecraft`, GitHub repo `Santar120/MC-AI-Player-Mod`, now archived read-only).

The old mod let an LLM drive a Minecraft NPC with full freedom (mine each block, place each block)
and it fumbled. The lesson: **LLMs are bad at Minecraft mechanics.** So MC-Companion flips the
design:

- **Mechanics = code.** All jobs are pre-defined, atomized, reliable processes.
- **LLM = conversation + job selection only.** It chats, takes an image "peek" of the world, and
  calls `set_job` / `view_job`. It does NOT control movement or block-level actions.
- **One companion** (not multiple — avoids crosstalk). Full context window.
- **Conversation-driven, no command line.** "This is the farming area" / "follow me" / "this is
  our home" — the LLM infers and sets the job.

**Full design details, job catalog, and every locked-in decision are in `PLANNING.md`.** Don't
re-litigate design; it's all decided. The open-questions section at the bottom of PLANNING.md is
fully resolved.

---

## 2. Environment / build facts (critical — don't re-derive)

- **OS:** macOS (Apple Silicon). Homebrew at `/opt/homebrew`.
- **Java:** Java 25 (Homebrew). Path used by gradle:
  `/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home`
  (already set in `gradle.properties` → `org.gradle.java.installations.paths`).
- **Mod loader:** **Forge** (DECIDED). Forge `26.4-67.0.4`, Minecraft `26.4`.
- **Gradle:** wrapper 9.7.1 (already copied into this repo).
- **Build command:** `./gradlew compileJava` (or `./gradlew build` for the jar).
- **Deploy:** copy the built jar to `~/Library/Application Support/minecraft/mods/`.
  - **Workflow rule:** before deploying, check for a running Minecraft instance:
    `pgrep -fl "Minecraft.app" | grep -v launcher-Helper`. The user must fully restart MC to load
    a new jar.
- **Logs:** `~/Library/Application Support/minecraft/logs/debug.log`.

### Key Forge 26.4 constraints discovered in the old project (hard-won — trust these)

- **Dual-entity is REQUIRED.** `AvatarRenderer<T extends Avatar & ClientAvatarEntity>` vs
  `PathNavigation(Mob, Level)` — Java has no multiple inheritance, so a single entity with both a
  player look AND pathfinding is impossible. Keep the dual-entity pattern: an invisible `Mob`
  "brain" (pathfinding/movement) + a visible `Mannequin` "face" that follows it.
- **Forge 26.4 has NO `RegisterRenderers` event.** Only `RegisterLayerDefinitions` / `AddLayers` /
  `CreateSkullModels`. Entity renderer registration requires a **reflective field swap** on
  `EntityRenderDispatcher.renderers` (see `NpcMobRenderer.init()` in the old repo for the exact
  working code).
- **`merge-source-sets=true`** is required in `gradle.properties` for the dev-server classpath.
- **Hostiles target `Player` only** (`asValidTarget` checks `instanceof Player`) — so the companion
  needs **proactive defense** (it won't be attacked by default).
- **`setBlock(pos, state, 3, 512)`** is the 4-arg signature. `ScheduledTick(T, BlockPos, long, long)`.
- **Ore tags are limited:** `ORES`, `IRON_ORES`, `GOLD_ORES`, `COPPER_ORES` — there is NO separate
  `COAL_ORES` / `DIAMOND_ORES` tag.
- **`Item.getBlock()` does not exist** — use the `BLOCK` registry instead.
- **`Level.getAllEntities()` only returns loaded chunks.**
- **Event bus style in 26.4:** `SomeEvent.BUS.addListener(handler)` (e.g.
  `TickEvent.ServerTickEvent.Pre.BUS.addListener(...)`). Import
  `net.minecraftforge.eventbus.api.listener.SubscribeEvent` where needed.
- **Entity registration:** use `DeferredRegister<EntityType<?>>` created against
  `Registries.ENTITY_TYPE`, registered during mod construction; it fires at `RegisterEvent` when
  the registry is writable.
- **Config GUI:** Forge 26.4 ships no built-in config screen — the old mod built its own
  (`AIPlayerConfigScreen`) and registered it via `ConfigScreenHandler.ConfigScreenFactory`. The
  Forge config (TOML) must include the `.toml` extension in the file name or loading fails with
  "No suitable format".

---

## 3. What's ALREADY DONE in this repo (committed)

The repo is initialized (git, branch `main`, remote NOT set up yet — user said don't upload yet).

Committed so far:
- `PLANNING.md` — the complete design blueprint (all decisions locked).
- `.gitignore`
- `build.gradle` — Forge gradle build (version `0.1.0`, group `com.example.companion`, Java 25,
  Forge `26.4-67.0.4`, `merge-source-sets`, version injected into mods.toml).
- `settings.gradle` — `rootProject.name = 'companion'`.
- `gradle.properties` — caching, config-cache, `merge-source-sets=true`, Java 25 path.
- `gradle/wrapper/` + `gradlew` + `gradlew.bat` — copied from the old project (Gradle 9.7.1).

Directories created (empty, ready for source):
- `src/main/resources/META-INF/`  ← **mods.toml still needs to be written here**
- `src/main/java/com/example/companion/`
- `src/main/java/com/example/companion/client/`
- `src/main/java/com/example/companion/llm/`
- `src/main/java/com/example/companion/job/`

---

## 4. What's LEFT TO DO (the scaffold — tasks 1–3 from the plan)

The user asked to "do 1, 2, 3" = scaffold the project, build the foundation layer, then jobs.
Right now we're mid-way through **step 1 (scaffold)**. Concretely, next:

### A. Finish the scaffold (step 1)
1. **`src/main/resources/META-INF/mods.toml`** — model it on the old repo's (modId `companion`,
   loaderVersion `[67,)`, MC `[26.4,27.1)`, version `${mod_version}` placeholder). The old one is
   at `../AI Player Minecraft/npcmod/src/main/resources/META-INF/mods.toml`.
2. **`src/main/resources/pack.mcmeta`** — `pack_format: 99` (copy old).
3. **Main mod class** `com.example.companion.CompanionMod` — `@Mod("companion")`, registers the
   Forge config, client init (dist-guarded), network channel, and the manager. Model on the old
   `AIPlayerMod.java`.
4. **Config** `CompanionConfig.java` — Forge `ForgeConfigSpec` with the LLM settings (baseUrl,
   apiKey, model, maxTokens, timeout, contextWindow, speechBubbles, debugTicks, turnPacing). This
   is the user's explicit ask: **"make sure the setting config is available on the mod page."**
   Port/adapt from the old `AIPlayerConfig.java`. NOTE: the old config had multi-NPC default-spawn
   settings — **drop those** (single companion now). Keep it simpler.
5. **Config screen** `CompanionConfigScreen.java` (client-only) — port from old
   `AIPlayerConfigScreen.java` but simplify (no "Default Spawns" page — single companion).
6. **LLM client** `com.example.companion.llm.LlmClient` — copy the old `LlmClient.java` almost
   verbatim (OpenAI-compatible chat completions, tool calls, context-window detection, listModels).
   It's self-contained and proven.
7. **Dual-entity companion** — `CompanionMob` (the invisible Mob brain) + reuse vanilla `Mannequin`
   as the face. Port the entity registration (`DeferredRegister<EntityType<?>>`), the no-op
   renderer (`CompanionMobRenderer` with the reflective registration), and `GentleSwimGoal`.
8. **Job orchestrator + jobs** — this is step 2/3. Start minimal: a `Job` enum/interface, a
   `set_job`/`view_job` tool pair, and ONE simple job (fishing or farming) to prove the
   detector + job pattern. Per-job area detectors (scan → mark → save range).

### B. Build & verify
- `./gradlew compileJava` must pass before considering the scaffold done.
- Then `./gradlew build` to produce the jar.

---

## 5. Where to find the reference implementation (the old repo)

Everything proven lives in `../AI Player Minecraft/npcmod/src/main/java/com/example/aiplayer/`:

| Need | Old file |
|---|---|
| Main mod class | `AIPlayerMod.java` |
| Forge config (TOML spec) | `AIPlayerConfig.java` |
| Config GUI screen | `AIPlayerConfigScreen.java` |
| LLM client (copy verbatim) | `llm/LlmClient.java` |
| Mob "brain" entity | `NpcMob.java` |
| Swim assist goal | `GentleSwimGoal.java` |
| No-op renderer + reflective registration | `client/NpcMobRenderer.java` |
| Client init (dist-guarded) | `client/ClientModInit.java` |
| Entity registration / spawn / event wiring | `NpcManager.java` (3228 lines — the big one) |
| Tools (set_job analogue, gather, fishing, etc.) | `NpcToolRegistry.java` |
| Memory (JSONL) | `NpcMemory.java` |
| mods.toml / pack.mcmeta | `../AI Player Minecraft/npcmod/src/main/resources/` |

**Strategy:** copy the proven, self-contained pieces (LlmClient, GentleSwimGoal, the renderer
registration trick, the config pattern) and **reinterpret** the rest for the single-companion,
job-based design. Don't drag over the A/B/C memory architecture or the multi-NPC machinery unless
needed — the new design is simpler.

---

## 6. Conventions

- **Package:** `com.example.companion` (client under `.client`, LLM under `.llm`, jobs under `.job`).
- **Mod id:** `companion`. Display name: "Companion".
- **Version:** `0.1.0` in `build.gradle` (single source of truth; injected into mods.toml).
- **Commit trailer:** when committing, include
  `Co-authored-by: Copilot <223556219+Copilot@users.noreply.github.com>`.
- **Git:** repo is initialized locally; **do NOT push/upload yet** (user's instruction).
- **Code style:** only comment code that needs clarification. Surgical changes. Validate with the
  smallest command that covers the change.

---

## 7. Immediate next action

Open this folder in VS Code, then: **finish the scaffold (section 4.A items 1–7), run
`./gradlew compileJava`, fix any compile errors, commit.** Then move to step 2 (foundation) and
step 3 (one job to prove the pattern).

When in doubt about a design question, **`PLANNING.md` is the source of truth** — every decision
is already made there.