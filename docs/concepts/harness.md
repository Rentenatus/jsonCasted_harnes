# CONCEPT_Harness — WoodHarness: orchestrating small local models (Ollama)

**Product name:** **WoodHarness** — the harness layer is its own product/project between
jsonCasted_edit and WoodJsonJack (architecture: `jsonCasted → jsonCasted_edit → WoodHarness → WoodJsonJack`).
**Status:** concept decided, implemented and merged to `develop` (branch `feature/harness-impl` has been
absorbed into develop/main) (WoodHarness sources in `src/`, package `de.jare.harness`: engine, model +
codecs, prompts, metrics, tooling, RAG, skills, mindset, lineage/evolution, feedback loop, providers
ollama+hosted, SPI `spi/`; the Swing view lives host-side in WJJ under `de.jare.tree.ui.harness`;
wjj suite 309/309 green — progress see `docs/working/progress-harness.md`)
**Author:** concept from the session discussion
**Scope:** WoodHarness (product, sources in `src/`), package `de.jare.harness`; host-agnostic
(WJJ/Swing today, TUI later) via the SPI `de.jare.harness.spi`

---

## 1. Motivation and starting problem

Goal: a small "harness" (work gear) in the editor that processes tasks in a structured way while using
**local Ollama models**. These models are about 10% (or less) as strong as the hosted Mistral models.
The central problem: **small models forget their instructions** once the context gets long. From this
follows the core decision:

> **The AI never orchestrates.** The flow is deterministic Java code. The model answers exactly **one**
> encapsulated question per call and returns **structured JSON**. The state never lives in the prompt,
> always in the task tree.

## 2. Calculators: one interface, twelve purposes

All calculators implement **one global interface** (not one per purpose — the driver treats all
alike, `CalcResult` serializes polymorphically via `kind()`):

```java
interface HarnessCalculator {
    Kind kind();                        // purpose as discriminator
    CalcResult calculate(CalcContext ctx);
}
```

**`Kind` is not a closed enum but a registry class:** the built-in purposes are
`public static final Kind` constants (source-compatible), additional literals are declared by the user in
the model root as **`kinddefs[]`** and used in `quests[]`/`loops[]` without compiling. The codec
validates every kind literal against "built-ins ∪ kinddefs[]" — typos still fail with a clear message.
Custom kinds without a built-in impl get the generic deterministic fallback (`decision "done"`).

| Kind | Task |
|---|---|
| `RELEVANCE` | Sets the prompt list for a call (see §4) |
| `SPLIT` | Is the task splittable? Yes → create subtasks, rewrite the task as a summary task |
| `COMPLETE` | Only completeness of the ASSIGNMENT (user prompt: "Is our question complete?"), nothing else — never the answer (that is EVALUATE). The score is **not a stop criterion**: stopping happens exclusively via CHECK |
| `WORK` | Executes the task — deterministically (tool calls) **or** Ollama call |
| `EVALUATE` | Evaluates the result, sets status + score (0–100) on the task |
| `CHECK` | Depending on status: subtasks needed? Or retry with an improved task statement (prompt supplement on the task) |
| `ABORT` | Infinite-loop protection: max iterations/depth/retries, score stagnation, token budget — runs with every loop |
| `SUMMARIZE` | Merges child results into the parent answer (parent score = deterministic aggregation, LLM scores only leaves) |
| `CLOSE` | Finalizes the task, rolls status up, writes artifact |
| `RAG_STORE` | Writes a chunk into the project RAG (only at EVALUATE ≥ threshold) — details §11 |
| `RAG_RETRIEVE` | Searches relevant chunks → DATA segment of the prompt list — details §11 |
| `RAG_PRUNE` | Removes outdated RAG chunks (dedup, supersede, score, budget) — details §11 |

**Model binding per calculator:** every calculator instance binds via **`modelclass`** (e.g.
`"work": {"impl":"ai","modelclass":"edit"}`, `"abort": {"impl":"deterministic"}`) — the value is the
**purpose** (e.g. `"edit"`), not the model name; the resolution `purpose → [{provider, model, size,
costFactor, toolCapable}]` lives only in the top-level list `modelclasses[]` of the model (§5), never in
the slot. Several modelclasses may carry the same purpose — with multiple assignment the calculator
chooses by `size` (B, integer).
Provider `ollama` defaults to `http://localhost:11434`.
**Special purpose `scoring`:** the smallest model class allowed — policy floor **12B parameters** (`Modelclass.MIN_LLM_SIZE_B`; below that models are not reliable enough for critical judgments, guard/scoring verdicts included), currently `llama2:13b`, for fast assessments
without tooling — whether a topic belongs to domain X, which task type Y, score on a 0..1 scale or
just the number of tasks in a prompt. Cheap and fast, hence its own purpose.
**The deterministic implementation is always kept as fallback** — also for AI calculators on
JSON-schema violation (parse fail → fallback, event in the log).
**Merge loop (`loops[]` entry `"merge"`, driven by the jc `MergeAgent` SPI):** the phase-2 agent
for OPEN conflicts of the jc three-way merge (wjj generator-as-model.md §6.4). Payload = the
`MergeAgentRequest` as `merge.*` WorkCache keys; loop `merge` = abort(START) → `merge.diagnose`
(one conflict card per OPEN conflict plus signatures-only outlines of all three sides (`merge.outline.*`) and the signature-change list (`merge.signatureChanges`). **`merge.triage`** (scoring model, LLM) decides PER CARD whether the decide prompt needs the member bodies ("full") or the outlines suffice ("sig", bodies omitted) and steers the LoopSplit with the chosen variants - no size gate anymore; a triage failure falls back to all-full. Then a LoopSplit into the subloop **`merge_card`** — one
child per conflict) → `merge.apply` (KEEP_OURS grafts the generated member, COMBINE grafts the
agent's free mergedText, KEEP_THEIRS keeps the user member) → optional **`merge.repair`** (AI, only when diagnose flagged signature changes base→ours via `merge.needsRepair`: prompt = merged result + signature changes + outlines as DATA segments; answer = memberEdits grafted member-wise, fullFile only as fallback) → `merge.verify` (re-parse, DOMAIN →
CATCH) → `merge.fallback` (CATCH: default KEEP_THEIRS per card, or the deterministic result for the
whole file) → CLOSE. `merge_card` = abort → `merge.decide` (AI, investigation model, strict JSON
resolution KEEP_THEIRS|KEEP_OURS|COMBINE) → CATCH fallback. `HarnessMergeAgent` (package
`de.jare.harness.merge`) implements the jc SPI and is registered by the caller (wjj) via
`MergeEngine.setMergeAgent(...)` — harnes depends on jc, never the reverse. Model floor:
`Modelclass.MIN_LLM_SIZE_B` = 12B for every LLM purpose (scoring/evaluation included).
**Provider & concurrency:** `provider` in the modelclass is `ollama` (local), **`hosted`**
(e.g. Mistral API) **or `system`** — the pseudo-provider for built-in determinism:
a slot with `impl: "ai"` on a `system` modelclass calls no provider, the factory delivers the
deterministic calculator of the kind (same behavior as the catch-mapping fallback); with
`purpose: "rag"`, `system` is the declared hash embedding (`model` = store key, e.g.
`hash-embedding`). Comparison case-insensitive (`Modelclass.isSystem()`).
Concurrency is conceivable, **but not within Ollama** (a local model is served sequentially); allowed
is **running several models in parallel for the same quest** — e.g. an Ollama and a hosted model as
two candidates of the same task (evolution candidates may mix local and hosted providers).
**Provider failure:** a failed provider is **remembered and marked** (`available: false` +
timestamp of the last outage on the modelclass / in the metrics); affected calls fall back to the
deterministic fallback or another provider. **Cost limits in euros are not planned.**

## 3. Task tree as persisted projection (trace) of the run

**Prompt rule (decided, §10.13): prompts live EXCLUSIVELY as params in the config JSON**
(`assets/harness/harness-model.json` resp. `<project>/.wood/harness-model.json`) — never as
code defaults in calculators. If `systemPrompt` is missing, that is a PARAMETER error (PARAM_ERROR
metric), not a hidden hardcoded prompt. `HarnessService.defaultModel()` therefore loads the bundled
asset (missing kinds are deterministically supplemented without prompts).

The data of the harness window is **stored as a tree** and persisted via jsonCasted
(`<project>/.wood/harness.json`, §5). Every task node: `id, taskType, title, status, score, children, calculatorLog[]`.
The harness window shows the tree live (status colors, score badges); clicking a node shows its
calculator protocol. Per call a log entry is appended in the node: `kind, attempt, segmentRefs[], promptHash, result`.
**Important:** this tree is not the source of truth of the run, but its projection — the runtime
truth lives in the memory package (§3 below, §10).

**Tree structure = plain POJO (decided, revised — the earlier EditTree coupling was removed,
see progress-harness.md §10.11):** `TaskData` is a **simple data object** (id/taskType/title/status/
score/attempt/… + `children[]` + `calculatorLog[]` + `calls[]`) — **JSON is directly its persistence
form** (`TaskData.toJson/fromJson`, the codec builds nothing by hand). No EditNode, no registry, no
two-worlds problem; src no longer depends on jsonCasted_edit for this. The UI builds its JTree
directly from the TaskData objects. Per calculator call a **`CalcCall`** is appended to `calls[]`
(input prompts, CalcResult payload, LoopAction with type/flow/detail) — that is the **visible data
movement** of the run in the tree. **Mutations do not happen directly, but as commands via a
command history — decided in §18.**

**Two layers — runtime truth vs. persisted projection (decided):** the logic of the run lives
**independently** in the runtime layer — the package `de.jare.harness.memory` (`MemoryQuest` with
`WorkOrder`/`WorkCache`/`WorkResponse`) and the `HarnessInstance` (call log, metrics, call stack of the
engine). `TaskData`/EditTree is **only the projection** of this runtime state into the tree: the structure
(parent/children), an **overwritable "current" cell** (`status`, `score`, `attempt` — like a progress
bar that repaints itself at every step) and the **append-only call log** (`calculatorLog[]`, the
history of calculator calls — never overwritten, it is the memory for HISTORY segments and the
feedback loop). The engine writes its results into the runtime (`instance.logCall`, WorkOrder status);
a narrow bridge path (the write-through setters of the TaskData facade) projects them into the
EditTree and fires the change events, via which the host view and codec run. TaskData is thus the
**trace** of the run, not its state — the truth lies in the memory package, the projection in the tree.
**Result channel between calculators:** results are not passed via the tree, but via the
**WorkCache** (runtime truth) — the engine stores every atomic `CalcResult` after the call under the
calculator name and as `lastResult` in `ctx.workCache()`; a follow-up calculator of the same puzzle
sequence reads the predecessor result from there (e.g. `askai.decompose` reads the `questCount` from
the payload of `scoring.countQuests` to generate N sub-prompts/subtasks).
The Swing side copies nothing: `JackTreeModel` hangs the EditNode instances
directly as `userObject` into the `DefaultMutableTreeNode` — harness and JTree show **the same instances**.
Sync: the harness mutates the EditTree and fires the existing events (`TypeParserListener` /
`notifyChildAdded/Removed/…`); the host (WJJ) attaches as a listener and triggers
`rebuildFromDomain()`/`structureChanged` (EDT marshalling via `SwingUtilities.invokeLater`, since the
harness does not run on the EDT). **Protection against external interference:** harness trees are
read-only for the UI — either a `readOnly` flag on the EditTree that refuses every `CommandAvailability`,
or the harness panel executes no edit commands; the only mutation path is the TaskData facade. The
read-only also protects the node lifecycle (no deepCopy/Undo/Cut on harness trees, otherwise the
back-reference points into the void).
Discarded alternatives:
TaskNode-extends-EditNode (sealed interface, 4 permits), ViewNode as 5th permit (src must not use
it), ViewNode in jsonCasted as its own tree (editor would have to convert), TaskData as pure JsonNode
facade without back-reference (two mutation paths), TaskData as an instance in the Attributes (not
serializable, persistence would need a special codec).

Pipeline per task (deterministic driver): CHECK → COMPLETE/SPLIT → WORK → EVALUATE → CHECK
(retry with prompt supplement | subtasks) → SUMMARIZE → CLOSE. ABORT is consulted in every pass.

**Entry points (both):** (1) **tool call** — directly from the prompt window; (2) **selection in the
editor** — only indirectly: a prompt is constructed from the selection and continued in the prompt
window.

## 4. Prompt separation: list instead of single prompt, strictly regulated

A single prompt is not enough — every call gets an **ordered list of segments**:

```java
record PromptSegment(Category cat, String ref, String text, int maxTokens) {}
enum Category { SYSTEM, SKILL, HISTORY, DATA, AUFTRAG }   // order fixed
```

Rules (enforced hard by the driver, not negotiable):

- Order fixed: SYSTEM → SKILL → HISTORY → DATA → AUFTRAG.
- Budgets per category and total (e.g. max 2 SYSTEM, 1 SKILL, 3 HISTORY, 2 DATA, 1 AUFTRAG; hard token ceilings). Whoever exceeds is deterministically kicked out.
- Source per segment: `ref` (file-based, versioned, e.g. `prompts/system/orchestrator.v3.md`) or inline (only for generated content).
- **Anti-forgetting mechanism:** HISTORY is never raw history, but pre-condensed summaries from the
  task's `calculatorLog` (max 3 segments — **shared budget**, reserved for the two producers:
  SUMMARIZE of the previous round and the `compact` method on `ANSWER_VERBOSE`, §13; they compete
  for the same 3 segments). Plus a short **sticky facts** block (max ~150 tokens: project path,
  language, schema) in every prompt.
- Stateless within a run, but with a conversation entry: every `execute()`/loop iteration starts with
  exactly one AUFTRAG segment (`conversation`) carrying four labeled lines — `AUFTRAG:` (task prompt),
  `ANTWORT:` (leaf answers), `BEWERTUNG:` (EVALUATE results), `ZUSATZ:` (promptSupplement) — empty as
  long as nothing is there yet (`PromptFormatter.conversationLines`). Across calls/runs every call
  stays stateless — long-term memory only runs via ProjectMemory (§17).

The **RelevanceCalculator** (`kind() == RELEVANCE`) addresses the list via **task type × processing loop
(attempt) × model version**: `relevance(taskType, attempt, kind, modelVersion) → [segments]`. Default
implementation **deterministic** (registry/table in the repo — cheap, reproducible, versionable); the
Ollama implementation is optional, its proposal is validated by the driver against budgets + allowed
refs and hard-clipped.

## 5. Two levels: harness model (blueprint) vs. harness instance (run)

- **Harness model** = declarative blueprint: quests with kind + slots (one calculator per slot, with a
  `mutation` label), prompt categories + budgets, task types, loop rules, model bindings, abort limits,
  evolution points (`evolvable: true` on the quest). The model file (`harness-model.json`) is a
  **JsonItemDefinition-described JSON** — parseable, validatable, editable in the WJJ tree like any
  bundle.
- **Harness instance** = the running thing: task tree + call log + statistics, referencing exactly one
  model version by path. The instance file lives **locally in the project at `<project>/.wood/harness.json`**
  (local mutations + local use); the **trained master** lies analogously in the user directory
  (`~/.wood/harness/`, see Lessons §8). "Instance + model reference" is thus a plain WJJ modeling.
- **No explicit registration** of the harness in `.wood/project.json` — uniqueness is guaranteed by the
  `.wood/` paths themselves (`harness.json`, `harness/`, `rag/`, `skills/`).
- **Persistence atomic:** all harness files (`harness.json`, `lineage.json`, global `metrics.json`, RAG)
  are written via **write-temp-rename** (temp file + atomic rename).

### Model structure: example JSON and tree view

```json
{
  "name": "default-harness",
  "version": "1.0.0",
  "taskTypes": ["RESEARCH", "CODE_EDIT", "TEST_RUN", "SUMMARIZE"],
  "promptBudgets": { "SYSTEM": 2, "SKILL": 1, "HISTORY": 3, "DATA": 2, "AUFTRAG": 1, "maxTokensTotal": 4000 },
  "abortLimits": { "maxIterations": 50, "maxDepth": 5, "maxRetries": 3, "maxToolCalls": 10 },  // final defaults, decided in §15
  "modelclasses": [
    { "provider": "ollama", "model": "qwen3.8:27b",  "purpose": "investigation", "size": 27, "costFactor": 1.0, "toolCapable": true },
    { "provider": "ollama", "model": "devstral-small-2:24b", "purpose": "edit",   "size": 24, "costFactor": 2.0, "toolCapable": true },
    { "provider": "ollama", "model": "glm-4.7-flash:latest", "purpose": "plan",   "size": 30, "costFactor": 1.0, "toolCapable": true },
    { "provider": "ollama", "model": "wizard-math:13b", "purpose": "evaluation",     "size": 13, "costFactor": 0.6, "toolCapable": false },
    { "provider": "ollama", "model": "manutic/nomic-embed-code:latest", "purpose": "rag", "size": 0, "costFactor": 0.2, "toolCapable": false }
  ],
  "quests": [
    {
      "kind": "WORK",
      "evolvable": true,
      "slots": [
        { "id": "work.base", "mutation": null,
          "calculator": { "type": "atomic", "impl": "ai", "modelclass": "edit" } },
        { "id": "work.m1", "mutation": "Mutation-Resolve-01",
          "calculator": { "type": "puzzle", "strategy": "sequence",
            "children": [
              { "type": "atomic", "impl": "ai", "modelclass": "investigation" },
              { "type": "atomic", "impl": "deterministic", "tool": "fs.read" }
            ] } },
        { "id": "work.m2", "mutation": "Mutation-Resolve-02",
          "calculator": { "type": "atomic", "impl": "ai", "modelclass": "plan" } },
        { "id": "work.m3", "mutation": "Mutation-Resolve-03",
          "calculator": { "type": "atomic", "impl": "deterministic" } }
      ]
    },
    {
      "kind": "ABORT",
      "slots": [
        { "id": "abort", "mutation": null,
          "calculator": { "type": "atomic", "impl": "deterministic" } }
      ]
    }
  ],
  "loops": [
    { "id": "main", "items": [
      { "id": "abort", "kind": "ABORT",     "trigger": "START"   },
      { "id": "split", "kind": "SPLIT",     "trigger": "EXECUTE" },
      { "id": "work",  "kind": "WORK",      "trigger": "EXECUTE" },
      { "id": "eval",  "kind": "EVALUATE",  "trigger": "EXECUTE" },
      { "id": "rag",   "kind": "RAG_STORE", "trigger": "EXECUTE" },
      { "id": "check", "kind": "CHECK",     "trigger": "EXECUTE" },
      { "id": "sum",   "kind": "SUMMARIZE", "trigger": "EXECUTE" },
      { "id": "err",   "kind": "ABORT",     "trigger": "CATCH"   },
      { "id": "close", "kind": "CLOSE",     "trigger": "CLOSE"   }
    ] }
  ]
}
```

```
HarnessModel  (harness-model.json, JsonItemDefinition)
├── taskTypes[], promptBudgets{}, abortLimits{}
├── modelclasses[]   ← **list** (no more JsonMap key): value = { provider, model, purpose, size, costFactor, toolCapable }
│     `purpose` is the role (e.g. "investigation") and **not unique** — several modelclasses
│     may carry the same purpose; slots address the purpose, calculators choose by `size`
│     (parameter in B, integer, 0 = unknown; parseable from "27b" in the name) on multiple assignment.
│     Model names only here, never in slots; incl. purpose "rag" for the project RAG, §11
├── quests[]
│   └── Quest  (kind, evolvable)
│       └── slots[]
│           └── Slot  (id, mutation — default null/unassigned; names the evolution variant)
│               └── calculator: HarnessCalculator
│                   ├── "atomic"  → impl: deterministic | ai (+ modelclass: <class from modelclasses>)
│                   └── "puzzle"  → HarnessCalculatorPuzzle
│                       └── children: HarnessCalculator[]   ← recursive: every entry again atomic OR puzzle
└── loops[]          ← named loops (id unique); "main" is the entry of the run.
    └── Loop  (id)   if `loops[]` is missing, the legacy order applies as default "main" (§15.6)
        └── items[]  ← LoopItem: { id, kind, loop? (sub-loop ref), trigger: START|EXECUTE|CATCH|CLOSE (default EXECUTE) }
```

**Recursion rule (binding):** the element `HarnessCalculator` is either **atomic** (`impl` + optional
`modelclass`/`tool`) or a **`HarnessCalculatorPuzzle** carrying a list of `HarnessCalculator` — these
can themselves be composed (puzzle) or atomic. The driver reads the tree recursively; leaves are the
actual calls, puzzle nodes only orchestration (e.g. `strategy: sequence`).
**Quest/slot rule (binding):** `kind` and `evolvable` sit on the **quest**, not the slot; the slot
carries only `id`, `mutation` (default unassigned) and the `calculator`. The three
`Mutation-Resolve-*` slots in the example are the three parallel candidates of an evolution step (§7)
on an `evolvable` quest. §13 (composite calculators) is thus representable in the model itself: a slot
can carry a whole calculator subtree.

**Loop rule (binding, details in §15.6 and `docs/working/design-loops.md`):** `loops[]` defines named
flows. A **LoopItem** carries fixed attributes: `id` (log/debug label), `kind` (quest kind whose slots are
executed), optional `loop` (ref to another loop — sub-loop call instead of quest execution) and
`trigger` (`START` once on loop entry, `EXECUTE` per iteration in list order, `CATCH` on domain error,
`CLOSE` once on leaving in finally; default `EXECUTE`). Two namespaces stay cleanly separated:
`quests[]` defines per **kind** the "what" (slots), `loops[]` the "when/in which order" (lifecycle).
All domain decisions (guards, thresholds, control actions) stay in the calculators resp. their slot
params — the loop only executes according to the rules and evaluates the **LoopAction** of the
respective calculator.

## 6. Call log: metrics instead of texts

Per calculator call only the structured metrics set lands in the log — **never the prompt texts**
(those remain referenceable as hash + segment IDs):

```
{ callId, taskId, taskType, kind, slotId, modelVersion, attempt,
  durationMs, tokensIn, tokensOut, score, status, decision,
  loopId, loopItemId, trigger,         // loop context of the firing item (§15.6) — null outside configured loops
  paramError,                          // offending param key on PARAMETER errors, else null
  parent1: {callId, score, status},  // redundant (fast aggregation without join)
  parent2: callId                    // link suffices: parent3+ are reachable to any depth via the parent2 entry
                                       // (whose redundant parent1) by walking
}
```

**Loop structure and parameter errors are measured along (§6):** every call is additionally aggregated
under the key `loop:<loopId>/<itemId>@<trigger>` — loops are thus as evaluable as slots.
`PARAMETER` errors (unknown/invalid config param, e.g. `temperature` not parseable; strict builders
via `CalculatorBuilder.rejectUnknown`) land in the new category `PARAM_ERROR`, keyed per slot **and**
per param (`slotId@paramKey`). **Mutation inherits proportionally:** `cloneWithInheritance` carries the
old EMA as prior (count × priorWeight) instead of hard-resetting it; `cloneWithReset` remains available
as priorWeight=0. The structure evaluation is a computed view:
`structureScore = ema(SCORE) − 100·(wFail·ema(FAIL_RATE) + wParam·ema(PARAM_ERROR))`.

parent3 and deeper are **not** stored — the information is already available via the chain.

**ID assignment:** `taskId`/`callId` come from an **internal counter in WJJ**, persisted as `nextId` in
`<project>/.wood/harness.json`. After a WJJ restart the **persisted counter is loaded** (not the max ID
searched by scan — log/archive can be truncated); defensively `nextId = max(persisted nextId, highest
ID found in tree + log)`.

Statistics accumulate per slot over the instance: Ø score, Ø tokens, Ø duration, status shares,
grouped by task type × kind. The raw log stays local; **global** only the aggregated metrics list
(M × 3, with fade) lands — see §8.

## 7. The harness is alive: swap, evolution, lineage

1. **Swap only between runs (never in the middle of a run):** running tasks finish with the old
   version. There is a **feedback loop after the run** (after CLOSE of the root task): only when the
   statistics exceed certain thresholds (e.g. Ø score < 50 over the last N calls with the same task
   type) is a swap proposed and created as a **child version in the lineage** — effective from the
   next run (the old model is then unloaded). During the run the model version stays frozen.
2. **Evolution step:** at points marked `evolvable`, **3 alternative implementations** of the same
   slot may temporarily run in parallel. After a measurement window (e.g. 20 calls) two are discarded
   as soon as one alternative significantly beats the reliability threshold (e.g. Ø score +15 and
   fail rate halved). Losers go to the archive with their stats.
   **Selection rule (implemented, §10.13):** (a) hard gates first — a candidate only wins if it beats
   base by `SCORE_DELTA` AND pushes the fail rate to at most `FAIL_RATE_FACTOR`·base; (b) among the
   gate passers, **`structureScore`** ranks (`ema(SCORE) − 100·(wFail·ema(FAIL_RATE) + wParam·ema(PARAM_ERROR))`),
   not the raw Ø score — parameter errors are thus penalized; (c) with a thin measurement window
   (< `MIN_SAMPLES` = 3) the structureScore of a fresh node is 0-noise, then the raw Ø score ranks.
   **Origin of the 3 candidates — all three, weighted:**
   - **Main source: fixed candidate list** (versioned in the model/repo) — most candidates.
   - **Rarely: two random mutations** — if they turn out worse, they simply decay (into the archive).
   - **Proposed via Ollama** (e.g. 3rd proposal: `{in-prompt learning | guardrails | split into three calls per category}`) — higher complexity, needs its own logic world; optional, never without validation by the driver.
   - **Concrete example (manually prepared, will run automatically as evolution in the future):** mutation of the slot param `systemPrompt` of `scoring.countQuests` (phi4-mini, 3.8B — historical measurement, below today's 12B floor). The baseline prompt ("count how many distinct quests…") answered the benchmark prompt "how much is 2*4 and how much 7*8 ?" with only 7/12 correct (the joined clause was counted as 1). Mutation candidate: rule-based prompt without few-shot examples (every questioning/imperative clause = 1 quest, even joined with "and"; greetings = 0; strict JSON) — 12/12 on the benchmark, 8/8 on every control case (1s, 2s-de, greeting+task), because small models tend to reproduce few-shot examples rather than analyze the user prompt. Measured in the measurement window against a holdout prompt set, the winner is taken into the lineage as a child version (commit `d846a30`). The same measurement (scoring mutations of a slot param against each other) is exactly what the evolution step automates in operation.
3. **Lineage:** every model change (swap, evolution, manual edit) creates a new model version with a
   parent reference — persisted project-locally in `<project>/.wood/harness/lineage.json` (versionId,
   parentId, created, changeDescription, statsSnapshot, slots). Rollback = point the instance at an
   older version; continuing = child version from the current state.
4. **Parameter errors as a mutation measure (§6):** frequent `PARAM_ERROR` (category in the
   MetricsStore, keyed per slot **and** per param `slotId@paramKey`, plus under `loop:…` keys for the
   loop structure) are a separate threshold criterion of the feedback loop: if the PARAM_ERROR rate of
   a slot/loop item exceeds a threshold in the measurement window, that is a strong hint at wrong or
   too complex parameterization — the affected slot (resp. the loop item) becomes a **mutation
   candidate** (point 2), e.g. fix the param or mutate prompt/guardrails. The `structureScore` (§6)
   combines SCORE, FAIL_RATE and PARAM_ERROR into one structure evaluation that feeds evolution and
   swap alike.

## 8. Coupling local ↔ global: aggregated metrics, never harnesses, no event collection

No harness merge needed — the coupling unit is the **aggregated metric**, not the event. The global
store collects **no entries** (no append-only log, no retroactive generation filtering):

- Globally there is `~/.wood/harness/metrics.json`: per harness node (signature = model version + slot
  signature + projectIdHash) **exactly one inheritable metrics list of size M × 3** — M metric
  categories (e.g. score, tokensOut, durationMs, failRate, retryCount), each at **3 depths** of the
  call chain (parent1/2/3 from §6). Exactly one metric statement per bucket.
- **Update rule per local call:** count += 1, sum/max/min accumulate, and **fade**:
  `ema = 0.9 * ema_old + 0.1 * new_value`. Only add/maximize/minimize/fade — never stored which
  generation produced the value.
- **Local view** = the metrics list of one's own node (consistent with the local lineage);
  **global view** = aggregation over all nodes. No reconciliation, no conflict.
- Global → local flows read-only: **priors** (Ø score, EMA etc. from the global list) feed the
  reliability threshold and candidate choice of the 3 evolution alternatives. Decisions stay local.
- **Inheritance on cloning (evolution):** the child takes over the parent node's metrics list
  completely but resets the buckets of the **mutated quest/slot positions** (unmeasured) — the baseline
  remains the unmutated history.
- **Lessons learned** migrate to global in a controlled way: with a significant lead over the global
  prior, the winning **slot config** (not prompts, not task data) is exported as a lesson to
  `~/.wood/harness/lessons.json`; other projects import opt-in.

## 9. ML analogy (deliberately kept narrow)

- **Global lesson harness = pretraining/training** (general priors from many projects).
- **Project harness = fine-tuning** (small diffs on the slot config, measured on project tasks).
- Generations store only **diffs** (LoRA principle; interface and engine stay frozen).
- Measurement window + reliability threshold = **early stopping**; evolution selection (3 candidates,
  measure, discard 2) replaces the gradient (statistical/evolutionary, no backprop).
- **Catastrophic forgetting** = overfitting to project peculiarities; guard: global priors run along,
  rollback via lineage.
- **Holdout tasks** in the project: never for candidate choice, only for the final evaluation of a generation.
- **Explicitly excluded:** the Ollama models themselves are NOT fine-tuned.

## 10. Package layout and layer architecture (WoodHarness as its own product)

**Ecosystem layers:** `jsonCasted` (base lib) → `jsonCasted_edit` (editor framework) → **WoodHarness** → WoodJsonJack.
WoodHarness is host-agnostic: it lives in `src/` and must import **nothing** from the WJJ `src` and
**no Swing/AWT** — but it may use `jsonCasted` **and `jsonCasted_edit`** (verified: jsonCasted_edit has 0
Swing imports, it is a pure editor core; the layer order allows the dependency, and a TUI without Swing
can co-use jsonCasted_edit). The coupling to the host (WJJ Swing, settings, dialogs) runs exclusively
via the SPI:

```
src/de/jare/harness/          // WoodHarness (product), host-agnostic, no Swing, no WJJ-src
  HarnessCalculator.java, CalcContext.java, CalcResult.java, Kind.java
  TaskData.java, TaskTree.java, HarnessModel.java, HarnessInstance.java, HarnessEngine.java
  //   TaskData/TaskTree = persisted PROJECTION (trace) of the run, see §3
  memory/                  // MEMORY = runtime truth of a run (§3, design-quest-work-order.md):
                           //   MemoryQuest (WorkOrder + WorkCache + WorkResponse) — logic runs here independently
  CallLogEntry, metrics/, HarnessLineage.java, EvolutionRunner.java, GlobalWood.java, Lessons.java
  prompts/  rag/  skills/  tools/  signals/  mindset/  io/  model/
  impl/deterministic/  impl/ollama/  impl/hosted/
  spi/HarnessHost.java       // host SPI: hostedApiKey, harnessModelJson (JsonEdit handover), openInEditor,
                             // askUser, addRunListener — implemented by the host (WJJ or TUI)
  spi/HarnessView.java       // view SPI: bind(instance, engine) — implemented by the host (no Swing here)
```

The host starts the harness and hands over its JsonEdit structures:
**WoodJsonJack** (`src/`, Swing) provides `de.jare.tree.ui.harness.HarnessController` (host impl: WoodSettings API key,
`loadJsonFile` for editor.open, JOptionPane for askUser) and `HarnessViewPanel implements HarnessView` (dialog).
A **TUI** later implements only `HarnessHost` + `HarnessView` — without Swing.

**Plugin landscape (outlook, NOT in this concept):** WJJ is to become a plugin platform long-term
(further editors like a LaTeX editor loadable). WoodHarness is already detachable through the SPI
boundary; the TUI is the second host.

## 11. Project RAG (project-local, never global)

Every project gets its own RAG database under `<project>/.wood/rag/` (chunks + embedding index).
**Exclusively project-local — never global.** The global metric log stays metrics-only; RAG texts
never migrate to the global level (cf. §8).

- **Embedding:** small local Ollama embedding model (modelclass `rag`, e.g. `nomic-embed-text`) — all local, no external service.
- **Only one RAG model at a time:** always only **one** `rag` modelclass is active. **Model switch = reset:** when the embedding model is switched, the RAG is cleared and rebuilt — skills etc. are read again, the RAG history dies. A switch is **only possible when no prompt editing is running** (no active harness run / prompt window in progress); with a running edit the switch is refused.
- **Declared fallback:** the `system` modelclass with `purpose: "rag"` (e.g.
  `{ "provider": "system", "model": "hash-embedding", "purpose": "rag", "size": 0, "costFactor": 0.0, "toolCapable": false }`
  in the bundled model) is the hash embedding as its own persisted store
  (`.wood/harness/rag/hash-embedding.json`). `activeRag()` always prefers a real rag model
  (ollama/hosted); only if none is declared does the `system` fallback kick in.
- **Table columns of the embedding RAG (chunk table):**

| Column | Content |
|---|---|
| `id` / `contentHash` | unique ID + hash of the content (dedup, see `RAG_PRUNE` below) |
| `docType` | document type, e.g. `SKILL`, `RESULT`, `FILE` (§12) |
| `document` | the content itself (chunk text) |
| `meta` | `{taskId, callId, taskType, kind, score, ts, scope, source}` (for SKILL: `skillId, descIndex, scope, source`) |
| `embedding` | vector of the active `rag` modelclass |
| **RAG defaults** | global default columns/config per RAG: `topK`, `minScore` (threshold for STORE and retrieval), `maxChunks` (size budget), `ttl` |
- **Three RAG calculators** (new kinds, interface unchanged):

| Kind | Task |
|---|---|
| `RAG_STORE` | Store chunk: content + metadata `{taskId, callId, taskType, kind, docType, score, ts, contentHash}` |
| `RAG_RETRIEVE` | Search relevant chunks — **only via vector similarity** (embedding cosine), top-k with hard budget → lands as DATA segment in the prompt list of the RelevanceCalculator |
| `RAG_PRUNE` | Remove outdated: contentHash dedup, supersede chain (a newer chunk for the same taskId makes older ones obsolete), score pruning, size budget; runs e.g. after every CLOSE |

- **Write only on success:** RAG_STORE writes only if EVALUATE reports `score ≥ threshold` (configurable), otherwise the result only lands in the log.
- **Trust:** retrieval weights `score × similarity`; EVALUATE can co-evaluate "source was a RAG chunk with score X".

## 12. Skills: globally storable, project-locally imported/approved, description as RAG chunks

- **Storage:** skills can lie **globally** and are imported/approved **selectively or per project**; the
  project can also have its own skills. Concrete paths with type segment (the user has full control at
  file level — skills are normal files/folders, directly creatable/editable/deletable):
  - global: `~/.wood/skills/skill/`
  - project-local: `<project>/.wood/skills/skill/`

  The type folder `skill` is deliberately only the first under `.skills/` — further types (e.g. other
  doc kinds) can sit next to it later without changing the structure.
  **Visible in the left project tree:** the partition type `skill` mounts both folders in the sidebar
  tree (locally editable, global read-only for browsing/importing) — see `project-view.md` §2/§3.
- **Import = RAG entry:** when a skill is imported resp. locally approved, it is written into the
  **project RAG** with `docType = SKILL`.
- **N descriptions = N RAG chunks:** unlike usual harnesses, the skill need not keep its description
  in the window — every description is stored as its **own RAG chunk** (metadata: `{skillId,
  docType: SKILL, descIndex, scope, source}`). Example: desc 1 describes that the skill applies when
  the user **searches/analyzes** (scope `search`), desc 2 when the user wants to **make changes**
  (scope `edit`). Separate scopes, separate matching against the user prompt — but **one skill**.
- **Matching:** RAG_RETRIEVE matches the AUFTRAG segment (user prompt) against the SKILL chunks
  *per scope*; the RelevanceCalculator builds the SKILL segment of the prompt list from that — as a
  reference to the skill ID, not as full text (the full text lies in the RAG).
- **SKILL quest at the START of the main loop (§15.6):** puzzle sequence `[skill.collect, skill.match]`.
  `skill.collect` loads the SkillRegistry (global + project-local) and counts it into the WorkCache.
  `skill.match` matches the user prompt by cosine against **all** SKILL descriptions in the RAG of the
  chosen embedding model — optionally filtered by name (`filter`, comma-separated = OR) and with an
  acceptance threshold `minSimilarity` (default = RAG default). All hits land in the running memory
  (WorkCache: `skills.matched`, `skills.matched.count`, `skill.match.<skillId>`,
  `skills.matched.detail`). `embedModel` chooses the rag modelclass (e.g.
  `manutic/nomic-embed-code:latest`, fallback purpose `rag`).
- **One RAG store per embedding model:** the stores are keyed by `modelName` in the instance — **two rag
  models = two separate DBs**, persisted per model as `.wood/harness/rag/<model>.json`.
  `RagStore.retrieve(query, docType, topK, minScore)` filters the docType **before** top-k.

## 13. Tooling & composite calculators (WORK access)

The WORK calculator must be able to access tooling. Basic decision: the WJJ tooling is **by default an
MCP server — in the harness we bind it as a direct Java SST (in-process)**, no MCP hop. Later, MCP-backed
tools can also be hooked in via the same interface.

### Tool catalog with scopes

```java
interface HarnessTool {
    String name();          // e.g. "fs.read", "git.commit"
    String scope();         // domain: fs | git | process | search | editor
    JsonSchema args();      // hard schema
    ToolResult run(ToolArgs a);
}
```

Standard actions: `fs.*` (read/write/list/delete — sandboxed to the project), `process.*` (run
tests/builds), `git.*` (status/diff/log/add/commit), `search.*` (grep/semantic search), `editor.*`
(open in tab).

### Permission level for agents

- **All reading tools** may run in **`automode`** (never require approval).
- **Writing tools** are split by **category**: `editor` (locally in the editor), `disk-in` (disk inside
  the project), `disk-out` (disk outside the project), `external` (external services/network),
  `system` (system level).
- Per category there is a **setting: `nein` (no) | `fragen` (ask) | `automode`** (project config). With
  `fragen` a **UI approval prompt** appears (which tool, which category, which task).
- Every tool still carries a risk level (`read` / `write` / `destructive`); `destructive` (e.g.
  `git.commit`, deleting outside the project) is always at least `fragen`, even if the category is on
  `automode`.

### The "too many tools" problem: composite calculators + exposure budget

How the executor picks the right tools from the tooling is solved via **two mechanisms**:

1. **Composite calculators:** every calculator may itself appear as a **subtree of composite
   calculators** — calculators thus form a tree themselves (like the tasks). Tools are grouped by
   domain into composite calculators (`FsTools`, `GitTools`, `ProcessTools`, `SearchTools`); a
   composite exposes only the small, fixed sub-interface of its children. The driver treats a
   composite like a task decomposition: children are executed as sub-calculators.
2. **Exposure budget:** per WORK call at most **K tools (e.g. 5)** are serialized into the prompt as
   JSON schemas — selected by task type × scope (same addressing pattern as skills/RAG, see §12),
   hard-capped by the driver. The small model never sees the whole catalog, only the matching tools.

`CalcContext` thus carries a **facade** (`HarnessTools`), not the raw catalog:
`tools.allowed(taskType)` delivers the bounded selection, `tools.call(name, args)` executes with a
permission check.

### Tool-call loop, signals and compact (AI calculators)

- **Tool capability is declared by the modelclass:** `investigation`, `edit` (and `plan`) carry
  `toolCapable: true` in the `modelclasses` mapping; `evaluation`/`rag` typically not. The driver
  knows from this whether the exposure budget applies.
- **Bounded tool loop in the AI calculator:** a calculator with `impl: "ai"` runs a ReAct loop —
  the model names a tool from the exposed catalog (max K), the driver executes with permission check,
  the tool result comes back as the next prompt component. Capped by the new abort limit
  `maxToolCalls` (besides maxIterations/maxDepth/maxRetries).
- **Signals as modeled methods:** every `HarnessCalculator` in the model can carry an **`on` mapping**:
  `Signal → child calculator`. Fixed signal vocabulary of the driver: `TOOL_RESULT`, `TOOL_ERROR`,
  `ANSWER_RECEIVED`, `ANSWER_VERBOSE`, `RETRY`. Example: `TOOL_ERROR → CHECK` (retry), or an own ReAct
  method — configurable per slot, not hardcoded.
- **`compact` method:** on `ANSWER_VERBOSE` ("usable but verbose") an optional `compact` method on the
  calculator can retroactively condense the previous calls + answers via its own prompt. The result
  lands as a HISTORY segment marked **`[compacted]`** in the next attempt — hard-capped by the HISTORY
  budget (max 3 segments, §4).
- **Catch calculators (analogous to a catch block):** every `HarnessCalculator` in the model can
  optionally carry a **`catch` mapping**: error type → catch calculator. Error types (driver
  vocabulary): `MODEL_UNAVAILABLE` (provider failure, §2), `SCHEMA_VIOLATION` (JSON parse fail),
  `TOOL_ERROR`, `TIMEOUT`, `LIMIT`, `ABORTED`. The driver catches the leaf's error, logs it and calls
  the catch calculator (e.g. fallback to a deterministic slot, retry with another provider). The
  global infinite-loop protection quest (`ABORT`) remains unaffected and additionally runs in every
  loop.
- **`LIMIT` exception:** a calculator may, in an exceptional case, **approve up to 2 extra counters**
  (e.g. 2 additional tool calls beyond `maxToolCalls`) if it **justifies** them (justification lands in
  the log); alternatively it calls **`compact` + abort** (condense the answer, then stop in a
  controlled way).

## 14. Harness API — the operations calculators can call on the driver

Everything runs via `CalcContext ctx` (facades, never raw access). Named directly in §2–§13 or derived
there; marked with `*`: not yet explicitly mentioned, but needed.

```java
ctx.task        // TaskNode of the current call
  .getId() .getTaskType() .getStatus() .getScore() .getAttempt()
  .getCalculatorLog()                 // own history (HISTORY source, §4)
  .addSubtask(taskType, title)        // SPLIT / COMPLETE (reasoning subtask)
  .rewriteAsSummary()                 // SPLIT: task becomes a summary task
  .setStatus(status) .setScore(0..100)// EVALUATE
  .appendPromptSupplement(text)       // CHECK: retry with improved task statement
  .close(artifact)                    // CLOSE: finalize + roll status up
  .parent1() .parent2()               // call chain (§6)

ctx.prompts     // prompt list (§4)
  .relevance(taskType, attempt, kind, modelVersion)  → List<PromptSegment>   // RELEVANCE
  .current()                          // one's own, already assembled list

ctx.tools       // HarnessTools facade (§13)
  .allowed(taskType)                  // bounded selection (max K, exposure budget)
  .call(name, args)                   // permission check + execution → ToolResult
  .requestApproval(tool, category, reason) → boolean   // * UI approval when setting is "fragen" (ask)

ctx.signals     // signal vocabulary (§13)
  .emit(TOOL_RESULT | TOOL_ERROR | ANSWER_RECEIVED | ANSWER_VERBOSE | RETRY)  // → on mapping

ctx.catch       // catch calculators (§13)
  .handle(MODEL_UNAVAILABLE | SCHEMA_VIOLATION | TOOL_ERROR | TIMEOUT | LIMIT | ABORTED)
  .approveExtraCounters(n ≤ 2, justification) → boolean   // * LIMIT exception, justification into the log
  .compact()                          // * calls compact calculator, result as [compacted] HISTORY
  .abort(reason)                      // * initiate controlled abort

ctx.limits      // ABORT counters (§2, §5 abortLimits)
  .getCounter(iterations|depth|retries|toolCalls) .remaining(name) .isAborted()

ctx.rag         // project RAG (§11)
  .store(docType, document, meta)     // RAG_STORE (only at score ≥ minScore)
  .retrieve(embedding, topK)          // RAG_RETRIEVE — only vector similarity
  .prune()                            // RAG_PRUNE

ctx.skills      // skills (§12)
  .importSkill(source, scope)         // * import/approve → SKILL chunks into the RAG
  .skillChunks(skillId, scope)        // * read skill descriptions as chunks

ctx.mindset     // mindset of the AI (§16) — global, categorized
  .get(category)                      // * read a mindset category (e.g. "analysis", "answer")
  .set(category, text)               // * AI stores a user preference; max 1024 chars, only warning on overflow

ctx.metrics     // metrics (§6, §8)
  .logCall(metrics)                   // local raw log + global aggregate (count/sum/max/min/ema, M×3)
  .stats(slotSignature, depth)       // local view
  .globalPriors(slotSignature)        // * global view, read-only

ctx.lineage     // lineage / evolution (§7) — only after run end (feedback loop)
  .proposeSwap(slotId, newImpl, reason)   // create child version, effective from next run *
  .requestEvolution(questId, candidates[3])  // 3 parallel candidates on an evolvable quest *
  .cloneWithStats(resetSlots[])       // child inherits metrics, mutated buckets reset *
  .rollbackTo(versionId)              // * rollback to older version

ctx.model       // modelclass (§2, §5)
  .modelclass()                       // { provider, model, costFactor, toolCapable, available }
  .isProviderAvailable()              // * remember/mark provider failure (§2)

ctx.ids         // internal counters (§6)
  .nextTaskId() .nextCallId()       // persisted nextId

ctx.ui          // * new: harness window
  .notify(text) .focusTask(taskId) .askUser(question, options) → answer   // approval/info
```

## 15. Decided points (formerly open)

1. **Abort defaults — decided:** `maxIterations: 50`, `maxDepth: 5`, `maxRetries: 3`,
   `maxToolCalls: 10`. These final defaults stand in the bundled model
   (`assets/harness/harness-model.json`) and are the code defaults in `HarnessModel`; per project
   overridable via `abortLimits` in one's own `harness-model.json`.
   (The values in the §5 example were illustrative and are now exactly these final defaults.)
2. **UI of the harness window — decided:** own dialog `HarnessViewPanel` (live task tree with status
   colors/score badges, detail pane with calculator protocol per node), opened via the harness menu in
   `JackMainMenu` ("Show Harness Window"; "Run Task…" starts a run against the current project). No own
   dock panel.
3. **Task tree as plain POJO in the harness (decided, revised — formerly EditTree, §10.11):**
   `TaskData` is a plain data object; JSON (`toJson/fromJson`) is directly the persistence form. Every
   mutation fires change events (subtask events bubble to the root, which `HarnessInstance` forwards to
   the UI). Per atomic calculator step the engine appends a `CalcCall` to `calls[]` (input, payload,
   loopAction) — the data movement (input→output) is thus directly visible in the tree.
4. **Layering runtime vs. projection (decided, §3):** `de.jare.harness.memory` (MemoryQuest /
   WorkOrder / WorkCache / WorkResponse) + `HarnessInstance` are the **runtime truth** of a run;
   `TaskData` is the **persisted projection** — structure + overwritable status cell (status/score/attempt,
   progress-bar semantics) + append-only call log (`calculatorLog[]`) + projected calculator steps
   (`calls[]`). The engine mutates the runtime; TaskData mutations run as commands via the command
   history (§18), which fires the change events. TaskData is the trace, never the state.
5. **Control object-oriented via HarnessAction (decided):** a calculator does not steer the automaton via
   decision strings, but by creating a **`HarnessAction`** object in the `CalcResult`. The interface
   lies in `de.jare.harness`, the representatives in **`de.jare.harness.main.actions`** (`None`,
   `Split(prompts, parts)`, `ReasoningSubtask`, `Retry(reason)`, `Abort(reason)`; factory
   `Actions.fromDecision` for the legacy mapping) — new actions are added there as new
   implementations of the interface. The action carries the payload (e.g. the N atomic sub-prompts
   for Split). The driver executes it polymorphically: `action.execute(driver, task, result)` on the
   `HarnessDriver` (implemented by `HarnessEngine`) — no if-cascades on strings. The `decision` string
   remains only as the serialized log form; `HarnessAction.fromDecision` maps it back. Results between
   calculators of a puzzle sequence run via the WorkCache (`ctx.workCache()`).
6. **Free loop configuration (decided, details + implementation plan in `docs/working/design-loops.md`):**
   the driver's main loop is no longer hardcoded but configurable as named **loops** in the model JSON
   (`loops[]`, §5); if missing, the previous hard order applies as default `"main"`. Every loop is a
   list of **LoopItems** `{ id, kind, loop?, trigger, skipAfter? }` with a fixed attribute set;
   `trigger` ∈ `START | EXECUTE | CATCH | CLOSE` (default `EXECUTE`) controls the lifecycle: START once
   on entry, EXECUTE per iteration, CATCH on **domain** error, CLOSE once on leaving (finally — CLOSE
   always fires, also after CATCH and Break). **Main-START with GUARD + SKILL (only in `"main"`, not in
   the subloop):** the `"main"` loop starts with `{ kind: "GUARD", trigger: "START" }` (entry guard:
   blank prompt or no available model → DOMAIN `ErrorSignal`, CATCH fires) and
   `{ kind: "SKILL", trigger: "START" }` (slot with the named calculator `skill.collect`: checks and
   collects the current skills of the SkillRegistry (global + project-local) into the WorkCache —
   `skills.count`/`skills.ids`/`skills.descriptions`). The `"sub"` loop keeps its `ABORT` START. If
   `loops[]` is missing entirely, `defaultMainLoop()` builds GUARD+SKILL programmatically,
   `defaultSubLoop()` the old ABORT START.
   **Two action channels, clearly separated:** the domain `HarnessAction` (what happens to the task —
   Split/Retry/Abort, §15.5) and the new **LoopAction** (where the flow goes) in the `CalcResult` —
   `Continue` (next item), `Restart` (current loop again from the first EXECUTE item; START does not
   fire again), `Break` (leave current loop, CLOSE runs, return to caller), `SubLoop(loopId)` (push
   named loop onto the call stack, depth check), `ThrowError(errorSignal)`.
   **`LoopSplit(prompts, loopId)`** (default `loopId="sub"`): the split creates a **subloop start** per
   subtask — the `"sub"` loop configured in the JSON as a duplicate of `"main"` (fallback:
   programmatic default subloop) —, **no new main loop**; after the N subloops return, the consumption
   deltas (slot + N children) are summed and written as the current output.
   Interface `LoopAction` in `de.jare.harness`, representatives in `de.jare.harness.main.actions`.
   **Error channels as data, never as Throwable:** `ErrorSignal { kind: DOMAIN | TECHNICAL, reason,
   source }` — DOMAIN (calculator reports a domain error, e.g. no valid JSON from the model) fires
   CATCH; TECHNICAL (bug/infrastructure — provider unreachable, NPE, codec error) skips CATCH, hard-sets
   the quest to FAILED and unwinds all the way up. No `Throwable` crosses the loop boundary: the engine
   catches in exactly one place (calculator call in `runNode`) and wraps it in a TECHNICAL `ErrorSignal`
   (from `HarnessException` if needed, §13 types remain the vocabulary); an outermost catch in
   `HarnessEngine.run` guarantees this also for code outside the loop. `maxIterations` counts EXECUTE
   iterations globally across all nested loops, `maxDepth` limits subloop nesting. Guards (e.g.
   RAG_STORE only from `minScore`, SUMMARIZE only with children) sit in the calculators, thresholds as
   slot params — no longer constants in the engine.
   **`skipAfter` (decided):** optional item attribute `skipAfter: [itemIds]` — if one of the listed items
   fires in the same EXECUTE iteration and steers (non-CONTINUE LoopAction), this item is skipped in
   this iteration. The `steered` set is fresh per iteration (e.g. `main`: complete/work/rag_store/
   summarize with `"skipAfter": ["split"]`; evaluate/check deliberately not). **Per-iteration reset
   (decided):** at every EXECUTE iteration, transient values are reset (`ClearScore` command;
   `promptSupplement` remains as retry feedback), `ctx.iterationCallBase` = call index at iteration
   start. **Stagnation guard (decided):** from iteration 2 on, with exactly the same iteration signature
   (steered + child titles + last CHECK result) and no better score, a DOMAIN `ErrorSignal` fires
   ("stagnation: … I find this answer insufficient") → CATCH.

## 16. Mindset of the AI (global only, analogous to skills)

- **Storage only global:** `~/.wood/mindset/` (§12 pattern analogous to `.skills/skill/`) — **never
  project-local, never into the project RAG**. The user has full control at file level.
- **Content:** the mindset of the AI; the AI also stores the **user's preferences** in it.
- **Categories:** different categories that **different calculators** can read — addressed via
  `ctx.mindset.get(category)` (§14) resp. as a segment in the prompt list (the RelevanceCalculator can
  pull a mindset category as SKILL/SYSTEM segment). Examples:
  - category `analysis`: "Start the analysis in three roles: technical, creative, business"
  - category `answer`: "Answer like a mathematician" (**tested first**) / "like Captain Hook" /
    "Peter Pan" / "Jack Sparrow" …
- **Write right:** the AI itself stores preferences via `ctx.mindset.set(category, text)`.
- **Limit:** max **1024 chars** per entry — on overflow only a **warning**, no abort.

## 17. Project memory (ProjectMemory) + chat commands (decided)

**Three levels of memory, clearly separated:**

| Level | Content | Storage |
|---|---|---|
| Run memory | WorkOrder/WorkCache/WorkResponse of a run | RAM, volatile (`de.jare.harness.memory`) |
| Project memory | chat history + nuggets across runs | `<project>/.wood/harness/memory.json` (new, §17) |
| Global memory | metrics, lessons, mindset — metrics-only | `~/.wood/…` (§8, §16) |

- **Storage:** `<project>/.wood/harness/memory.json`, atomic via `AtomicFileWrite` (like `lineage.json`).
  `HarnessService` already knows `projectDir` — **no new host API needed**, the host passes the project
  path as before. Never global: chat texts and nuggets never migrate to `~/.wood` (§8 principle).
- **Entry (nugget):** `{ id, ts, kind: CHAT | NUGGET | DECISION, role?, text, source?, ttlMs?, uses, hits }`
  - `CHAT`: user/assistant pair of the chat history (`role: user|assistant`).
  - `NUGGET`: a fact extracted from the run by a dedicated calculator (own slot in the loop, §15.6);
    `source` = calculator name.
  - `DECISION`: a standing user decision (e.g. "no more commits", "commit after every step from now
    on"), e.g. via `/decide <text>`; long TTL (90 days), is injected as a **SYSTEM segment** into
    every follow-up prompt.
  - `uses` / `hits`: feedback fields — how often the nugget went into a follow-up prompt (`uses`) and
    how many of those runs ended with `score ≥ threshold` (`hits`). **This is the constructed first
    derivation of the cost function** (ML analogy §9): with it, not only the slot/loop but **every
    calculator** can be scored — nugget producers and consumers also run through the same metric
    pipeline as §7/§8.
- **Decay ("yesterday does not bother today"):** TTL per entry (`ttlMs`, default e.g. 7 days CHAT,
  longer NUGGET; `0` = never), plus explicit control via `/clear` and `/forget <id>`. Later optionally
  score-based displacement at size budget (low `hits/uses` ratio first).
- **Injection into prompts:** CHAT entries as **HISTORY segment** (budget `promptBudgets.HISTORY`
  applies automatically), NUGGETs as DATA segment, DECISIONs as **SYSTEM segment** — all also
  readable directly via `CalcContext`, **separate from the RAG** (RagStore remains its own cycle, §11).
- **Chat commands:** own service **`de.jare.harness.main.chat.ChatCommandService`** (tendency: more and
  more `/cmd`). Before every run the service checks whether the input starts with `/`: `/clear` (clear
  ProjectMemory), `/forget <id>`, `/decide <text>` (create DECISION), `/decisions` (list `<id> <text>`),
  `/memory` (list), `/help` … No `/` prefix → normal harness run. The UI stays dumb: Enter/Ask-AI →
  handler → `ChatCommandService.dispatch(input)` decides command vs. run. The popup menu of the AI pane
  (host-side) only calls the same service commands — no duplicated logic.

## 18. Command history for TaskData mutations (decided)

**Principle:** `TaskData` is **never mutated directly** — every change runs as a **`TaskCommand`**
(record, JSON-serializable) via a **command dispatcher**, which executes the command, records it in the
**command history** of the running MemoryQuest and fires exactly one change event. The history is a
pure audit/protocol (still **no undo**), commands are data — a later undo/redo only adds `undo()` to the
invertible commands, without redesign.

1. **Facade against circumvention (decided):** via `CalcContext.task()` calculators only see a read-only
   facade **`TaskView`** (getters: id/taskType/title/**prompt**/status/score/attempt/children/depth/
   promptSupplement/calls). `prompt` is the model prompt text (default = title; reasoning subtasks
   carry "reasoning about X" in the title, the original text in the prompt) — separate from the display
   title. The two external mutation calls are moved into commands: `appendCalcCall` (engine-side,
   HarnessEngine.runNode) and `close` (CLOSE calculator) run via a command channel on `CalcContext`
   (e.g. `ctx.commands().apply(new CloseTask(artifact))`). Thus "no direct changes" is not a
   convention but enforced by the interface.
2. **Composite commands (decided):** `handleSplit` creates **one** command `SplitInto(loopId, prompts[])`
   — atomic `rewriteAsSummary` + N×`addSubtask` + status change, **one** history entry, **one** `fire()`.
   The command covers only the tree mutation; executing the N subloops remains engine flow. The
   generated child IDs are carried in the command.
3. **No undo now (decided):** commands are recorded but not inverted. The prerequisite for a later
   undo is only that every command is a data record with an `invertible` field.
4. **Lifespan of the history (decided):** per **user call** on the `MemoryQuest` (RAM), gone with the
   WorkResponse. **No** full persistence in `<project>/.wood/harness/memory.json` — `calls[]` in the
   TaskData already stores every calculator result, a persistent command history would be double. At
   most a bounded tail (cap) is persisted later, if audit across sessions is needed.
5. **Invertible flag: default true, demotion via pull scan (decided):** every command starts with
   `invertible=true`. If the **trigger of a system mutation falls victim** (loop item removed/changed
   from the loop config by evolution), this is checked **lazily against the current loop config** during
   undo/validation evaluation (pull, never push event): the entry key is the triple
   **`loopId / loopItemId / trigger`** (the same key triple as `CallLogEntry`; loop item IDs are only
   unique per loop — `main` and `sub` share e.g. `"split"` — the triple makes them globally unique).
   If the loop or item is missing in the current config → `invertible=false`, persisted permanently in
   the entry. Engine-originated commands (e.g. `SplitInto`, Retry) have no loop item as origin and can
   additionally be **explicitly demoted by the engine dispatcher** — both use the same flag mechanics.
   On config load, each loop is checked for duplicate item IDs (PARAM_ERROR).

**Command catalog (start):** `SetStatus`, `SetScore`, `IncrementAttempt`, `AppendPromptSupplement`,
`AppendCalcCall`, `LogCall`, `AddSubtask`, `CloseTask`, `RewriteAsSummary`, `SplitInto` (composite).
Dispatcher + history live in the memory package; the `TaskData` setters become package-private and
move into the command implementations.

**Orator principle (§18.6):** neither controller nor service hold UI references. All orators (`TaskData`,
`HarnessInstance`, `CommandHistory`, `WorkResponse`) use the jsonCasted-core class
**`de.jare.tree.control.Orator`** (Swing-free, src may use jsonCasted) and hold their listeners
**only weakly** — every registrar must keep its listener as a **field**, otherwise the GC deregisters
it unnoticed (AI pane: `commandListener`/`responseListener` fields; TaskData bubble and
HarnessInstance root forwarder are such fields). The `CommandHistory` fires the new entry on every
`apply`, the `WorkResponse` on every `update`; `HarnessService` forwards registrations to the
respective MemoryQuest, the UI (AI pane) subscribes directly to the memory objects — loop actions as
gray rows (60% fg + 40% bg) during the run, the terminal answer in normal color. `HarnessEngine.addListener`
stays strong — the engine lives only one run.

## References (standards & research, 2025–2026) — agent protocols / harness

- Model Context Protocol (MCP), spec rev 2026-07-28 (stateless core): https://modelcontextprotocol.info/specification/ ; https://blog.modelcontextprotocol.io/posts/2026-07-28/
- A2A protocol (agent-to-agent, Linux Foundation): https://a2a-protocol.org/latest/ ; https://developers.googleblog.com/en/a2a-a-new-era-of-agent-interoperability/
- "Stop Comparing LLM Agents Without Disclosing the Harness" (2026): https://arxiv.org/abs/2605.23950

---

## 19. Research anchors — literature analysis of the harness design (2026-12-21)

Source: deep literature analysis "WoodHarness im Licht der Forschung" (27 sources, 2023–2026;
peer-reviewed TACL/COLM/ICLR/NAACL/EMNLP/NeurIPS + arXiv preprints + engineering blogs). Verdict in
short: the core decisions are **confirmed** by the literature — "LLM never orchestrates, control flow
in code" (StateFlow COLM 2024; LLM-as-Code 2026; Harness Engineering 2026; multi-agent failure analysis
ICLR 2025), context budgets and condensed history for small models (Lost in the Middle TACL 2024;
IFScale 2025; Acon 2025), deterministic fallbacks + structured JSON output (JSONSchemaBench NAACL
2024), evolution/lineage as state of the art (EvoPrompt ICLR 2024; Promptbreeder 2023). **Contradicted
or weakened:** self-reflection/self-judge at small-model operating point — "Sample More, Reflect Less"
(2026) shows repeated sampling beats Self-Refine at equal token cost on 1.5B–7B; LLM-as-Judge has
systematic biases and "reliability without validity" — EVALUATE on a 0–100 scale by one small model is
the weakest point of the design. **Open questions adopted from the analysis:** validity of
Granite-8B EVALUATE scores vs. human gold; `MIN_SAMPLES = 3` statistically tight for correlated calls;
constrained decoding (GBNF/JSON-schema) at the Ollama wrapper as preventive layer before parse-fail
fallback; deterministic pre-check for `toolCapable` slots (knowing-doing gap); `strategy: cascade`
next to `sequence` (routing/cascade literature).

### Bibliography

```bibtex
@article{liu2024lost,
  title   = {Lost in the Middle: How Language Models Use Long Contexts},
  journal = {TACL},
  year    = {2024},
  url     = {https://arxiv.org/abs/2307.03172}
}
@inproceedings{li2024stateflow,
  title     = {StateFlow: Enhancing LLM Task-Solving through State-Driven Interactions},
  booktitle = {COLM},
  year      = {2024},
  url       = {https://arxiv.org/abs/2403.11322}
}
@misc{llmascode2026,
  title = {LLM-as-Code: ...},
  year  = {2026},
  url   = {https://arxiv.org/html/2606.15874v1}
}
@misc{harnessengineering2026,
  title = {Harness Engineering: ...},
  year  = {2026},
  url   = {https://arxiv.org/html/2609.00006v1}
}
@misc{detcontrolplane2026,
  title = {A Deterministic Control Plane for LLM Coding Agents},
  year  = {2026},
  url   = {https://arxiv.org/pdf/2606.26924v1}
}
@inproceedings{mei2025multiagentfail,
  title     = {Why Do Multi-Agent LLM Systems Fail?},
  booktitle = {ICLR},
  year      = {2025},
  url       = {https://arxiv.org/abs/2503.13657}
}
@misc{ifscale2025,
  title = {IFScale: ...},
  year  = {2025},
  url   = {https://arxiv.org/abs/2507.11538}
}
@misc{acon2025,
  title = {Acon: Optimizing Context Compression},
  year  = {2025},
  url   = {https://arxiv.org/html/2510.00615v1}
}
@misc{activectx2026,
  title = {Active Context Compression},
  year  = {2026},
  url   = {https://arxiv.org/abs/2601.07190}
}
@inproceedings{jsonschemabench2024,
  title     = {Generating Structured Outputs / JSONSchemaBench},
  booktitle = {NAACL},
  year      = {2024},
  url       = {https://arxiv.org/abs/2501.10868}
}
@misc{cdsmall2026,
  title = {Constrained Decoding in Small LLMs},
  year  = {2026},
  url   = {https://arxiv.org/html/2609.23742v1}
}
@inproceedings{hiddencost2025,
  title     = {The Hidden Cost of Structure},
  booktitle = {RANLP},
  year      = {2025},
  url       = {https://acl-bg.org/proceedings/2025/RANLP%202025/pdf/2025.ranlp-1.124.pdf}
}
@misc{structse2026,
  title = {Empirical Study of Structured Output Control in Software Engineering},
  year  = {2026},
  url   = {https://arxiv.org/html/2606.09395v1}
}
@misc{judgesurvey2024,
  title = {Survey on LLM-as-a-Judge},
  year  = {2024},
  url   = {https://arxiv.org/abs/2411.15594}
}
@misc{judgingjudges2026,
  title = {Judging the Judges},
  year  = {2026},
  url   = {https://arxiv.org/abs/2604.23178}
}
@misc{reliability2026,
  title = {Reliability without Validity},
  year  = {2026},
  url   = {https://arxiv.org/html/2606.19544v1}
}
@inproceedings{selfrefine2023,
  title     = {Self-Refine},
  booktitle = {NeurIPS},
  year      = {2023},
  url       = {https://arxiv.org/abs/2303.17651}
}
@misc{samplemore2026,
  title = {Sample More, Reflect Less: Self-Refine and Reflexion Lose to Repeated Sampling at Equal Token Cost (1.5B--7B)},
  year  = {2026},
  url   = {https://www.researchgate.net/publication/411032314}
}
@misc{selfconsistency2026,
  title = {When Self-Consistency Hurts},
  year  = {2026},
  url   = {https://arxiv.org/abs/2611.11201}
}
@inproceedings{evoprompt2024,
  title     = {EvoPrompt},
  booktitle = {ICLR},
  year      = {2024},
  url       = {https://arxiv.org/abs/2309.08532}
}
@misc{promptbreeder2023,
  title = {Promptbreeder},
  year  = {2023},
  url   = {https://arxiv.org/abs/2309.16797}
}
@misc{routing2024,
  title = {A Unified Approach to Routing and Cascading},
  year  = {2024},
  url   = {https://arxiv.org/html/2410.10347v3}
}
@misc{multillm2025,
  title = {Multi-LLM Repeated Sampling},
  year  = {2025},
  url   = {https://arxiv.org/html/2504.00762v1}
}
@misc{knowingdoing2026,
  title = {Knowing-Doing Gap in Tool Use},
  year  = {2026},
  url   = {https://arxiv.org/abs/2605.14038}
}
@misc{tinyagent2024,
  title = {TinyAgent},
  year  = {2024},
  url   = {https://bair.berkeley.edu/blog/2024/05/29/tiny-agent/}
}
@misc{localfail2026,
  title = {Why Local LLMs Fail at Agentic Coding (practice report)},
  year  = {2026},
  url   = {https://capitalandcompute.net/blog/why-local-llms-fail-agentic-coding/}
}
@misc{shortcutfewshot2026,
  title = {Shortcut Biases and Pattern Mimicry in Few-Shot Learning},
  year  = {2026},
  url   = {https://lacuna.tiptreesystems.com/direction/shortcut-biases-and-pattern-mimicry-in-few-shot-learning/}
}
```
