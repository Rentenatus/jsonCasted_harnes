# PROGRESS_Harness — Progress Document for the Harness Implementation

**Status:** 2026-12-11, branch `develop` — updated after merges `e359453`/`ae961a4` (`feature/harness-impl` long since in develop AND main, `787b24e`); wjj suite currently **309/309 green** (the 272/272 of 2026-12-06 @ `bcc6add` were the state back then)
**Product name:** WoodHarness — architecture `jsonCasted → jsonCasted_edit → WoodHarness (src/) → WoodJsonJack (src/)`
**Concept:** `docs/concepts/harness.md` (18 sections)
**Verification:** fresh build (javac, WJJ + jsonCasted + jsonCasted_edit + ndimcol) and
TestNG suite `test_assets/wjj_testng.xml` from the repo root — **272/272 passed, 0 failures**
(state develop `bcc6add`, 2026-12-06: 42 suite classes = 272 @Test; last saved test-output run
270/270 from 2026-12-05; Harness alone: 185 @Test in 30 classes under `test/`).
The suite numbers in §5/§10.x (233/233, 253/253, …) are historical intermediate states.

---

## 1. Branch Situation

| Branch | State | Content |
|---|---|---|
| `feature/harness-impl` | merged into `develop` AND `main` via `787b24e` | complete implementation `de.jare.harness` (131 Java files in `src/`), 30 test classes in `test/` |
| `feature/projectview` | own line | concept expansion of `harness.md` (quest/slot model, modelclasses as JsonMap, M×3 metrics, RAG, skills, tooling, mindset) + ProjectView phases (sidebar, bundles, reroll-ID) |
| `develop` | 1 commit ahead of `main` | only JsonBundle rename in the UI; `main` = merge of `develop` |

**Done:** `feature/harness-impl` is merged into `develop` and `main` via `787b24e` — all Harness commits are included there.

## 2. Implementation State vs. the Concept

| Concept | State | Code |
|---|---|---|
| §1 Core decision (deterministic driver, one question per call) | ✅ implemented | `HarnessEngine` (pipeline ABORT → SPLIT → COMPLETE → WORK → EVALUATE → CHECK → SUMMARIZE → CLOSE), `HarnessCalculator`/`CalcResult` |
| §2 Twelve calculator kinds, one interface | ✅ all 12 in `Kind.java` | `RELEVANCE, SPLIT, COMPLETE, WORK, EVALUATE, CHECK, ABORT, SUMMARIZE, CLOSE, RAG_STORE, RAG_RETRIEVE, RAG_PRUNE` |
| §2 Modelclass binding + provider ollama/hosted + outage marking | ✅ | `model/Modelclass`, `impl/ollama/OllamaProvider`, `impl/hosted/HostedProvider` — both via jsonCasted's `PostJsonClient` (typed chat), outage at the modelclass; stub-server tests |
| §3 Task tree as single source of truth | ✅ | `TaskNode`, `HarnessInstance`, persistence `<project>/.wood/harness.json` via write-temp-rename (`io/AtomicFileWrite`) |
| §4 Prompt segment list with budgets + HISTORY anti-forgetting | ✅ | `prompts/PromptSegment`, `PromptAssembler`, `RelevanceRegistry`; `buildSegments` derives pre-condensed HISTORY segments (max. 3, shared budget with compact) from the calculatorLog |
| §5 Model (JsonItemDefinition) vs. instance | ✅ | `io/def/JsonHarnessModelDefinition` + beans + `HarnessModelBeanConverter`; `harness-model.json` parses/validates/edits like any bundle; bundled asset `assets/harness/harness-model.json` |
| §6 Metric-only call log, parent chain, persisted nextId | ✅ | `CallLogEntry`, `metrics/MetricsStore` (M×3 buckets), `CalcContext.nextTaskId/nextAufrufId` |
| §7 Swap/evolution/lineage (never mid-run) | ✅ | `HarnessLineage`, `EvolutionRunner` (3 candidates, +15 avg score & halved fail rate), feedback loop after CLOSE of the root task; `.wood/harness/lineage.json` persisted across runs |
| §8 Global metric store (aggregated, never events) | ✅ incl. global storage | `metrics/MetricsStore`, `Lessons`, `GlobalWood` — `~/.wood/harness/metrics.json` + `lessons.json` loaded/accumulated/atomically written back per run; lesson export on avg-score lead ≥ 10 over the global prior; priors read-only via `ctx.metrics.globalPriors()` |
| §11 Project RAG incl. model-change reset | ✅ incl. pipeline | `rag/RagStore`, `RagChunk`, `EmbeddingProvider`; RAG_STORE after EVALUATE ≥ 50, RAG_RETRIEVE as DATA segments, RAG_PRUNE after CLOSE; `RagStore.load` compares `ragModel` with the active embedder — mismatch clears the RAG (reset), but refuses during active prompt editing (`setPromptEditActive`) |
| §12 Skills (import → SKILL RAG chunks, matching per scope → SKILL segment as reference) | ✅ incl. prompt list | `skills/Skill`, `SkillRegistry`; `HarnessEngine.buildSegments` matches AUFTRAG against SKILL chunks and carries only `skill:<id>` reference as SKILL segment (full text stays in the RAG, does not land as DATA) |
| §13 Tooling, permission levels, ReAct loop, signals, catch | ✅ full catalog | `tools/`: `FsTools` (read/list/write/delete), `ProcessTools.run` (system, timeout, cwd=project), `GitTools` (status/diff/log read, add write, commit destructive), `SearchTools.grep` (read, sandboxed), `EditorTools.open` (editor category, UI handler via `HarnessEngine.setEditorOpenHandler`); all 12 registered in the engine; bounded tool loop against `maxToolCalls`; `signals/Signal` + on-mapping; catch mapping; LIMIT exception; `[compacted]` |
| §14 Harness API via `CalcContext` | ✅ complete | `task(), prompts()/relevance(), tools()/callTool(), rag(), metrics()/globalPriors(), skills(), lineage(), mindset(), modelclass()/isProviderAvailable(), limits(), emit(), approveExtraCounters(), compact(), abort(), focusTask(), askUser(), notify()` |
| §16 Mindset (global, categorized, 1024-char limit, as prompt segment) | ✅ incl. `~/.wood/mindset/` + prompt | `mindset/Mindset` + `GlobalWood` — one file per category under `~/.wood/mindset/`, load/save around the run in `HarnessService`, facade `ctx.mindset()`; `buildSegments` pulls the category (`analysis` for RELEVANCE/EVALUATE/CHECK, else `answer`) as SYSTEM segment `mindset:<cat>` |
| UI Harness window + both entry points (§3) | ✅ | `ui/HarnessViewPanel` (live task tree, status colors, score badges, detail with calculator protocol), `ui/HarnessController`, Harness menu in `JackMainMenu` (Run Task…, **Run Task from Selection…** — selection becomes the prompt, §3 entry point 2, Show Harness Window) |
| AI answer contract (strict JSON) | ✅ | `impl/AiCalculator` — parse fail → `SCHEMA_VIOLATION`, provider down → `MODEL_UNAVAILABLE` |

## 3. Test Status

- Suite `test_assets/wjj_testng.xml`: **272 tests, 272 green** (state develop `bcc6add`; 233/233 was the branch state of 2026-11-27, commit `74a4ce4`).
- 30 Harness test classes (`test/de/jare/harness/`, 185 @Test), incl. stub-server tests for both providers
  (Ollama `/api/chat` + `/api/tags`, hosted chat completions with `Authorization: Bearer`),
  tool loop, RAG pipeline, evolution, feedback, signals/catch, AI answer, codecs, definition, view, controller,
  global level (`GlobalWood` paths, global metric record, service writes `~/.wood/harness/*` + `~/.wood/mindset/`).

## 4. Open Points / Next Steps

1. **Merge:** bring `feature/harness-impl` to `main` (62 commits were missing there; `develop` is already included).
2. ~~Concept status line~~ **done:** `harness.md` references this document (commit `d96c49b`).
3. ~~§15 final defaults~~ **done:** abort defaults locked to `maxIterations 50 / maxDepth 5 / maxRetries 3 / maxToolCalls 10` (code defaults in `HarnessModel` = bundled asset = `HarnessService.defaultModel()`, guard test in `HarnessServiceNGTest`); UI decided as dialog `HarnessViewPanel` + Harness menu. §15 rewritten in the concept from "open" to "decided". Still open in the concept: none.
4. ~~Global level `~/.wood/`~~ **done:** `GlobalWood` wires `~/.wood/harness/metrics.json` + `lessons.json` and `~/.wood/mindset/` (load before run, atomic save after run, lesson export on significant lead, priors read-only via `ctx.metrics.globalPriors()`, mindset via `ctx.mindset()`). Test override via system property `de.jare.harness.woodHome` resp. `HarnessService.setWoodHome()`.
5. ~~SKILL/mindset segments in the prompt list~~ **done:** `HarnessEngine.buildSegments` (used by `execute` and `onSignal`) matches AUFTRAG against SKILL chunks per scope → SKILL segment as `skill:<id>` reference (never full text, never as DATA), and pulls the mindset category as `SYSTEM:mindset:<cat>` segment (§12/§16). Test in `HarnessSkillsMindsetNGTest`.
6. ~~Free loop configuration~~ **done** (CONCEPT §5 loop rule + §15.6, spec in
   `docs/working/design-loops.md`, commits `c05f360`, `3a2d13e`, `28cdf1a`, `8786625`):
   `loops[]` (named loops) + LoopItem `{id, kind, loop?, trigger}` (START/EXECUTE/CATCH/CLOSE) in the
   model JSON incl. codec validation; LoopAction as flow channel next to HarnessAction
   (Continue/Restart/Break/SubLoop/ThrowError in `main.actions`); ErrorSignal DOMAIN/TECHNICAL, no
   Throwable across the loop boundary (safety net in `runNode` + `run`); engine only executes loops
   (`runLoop`, START once, CLOSE always in finally, CATCH only on DOMAIN, TECHNICAL unwinds);
   guards (RAG_STORE minScore, SUMMARIZE no-children) live in the calculators; asset + service default
   carry `loops.main`. Tests: `LoopConfigCodecNGTest`, `LoopActionNGTest`, `LoopEngineNGTest`.

## 5. Review 2026-11-06 (Code vs. Concept, branch reviewed)

Branch clean, suite fresh **226/226 green**. Implemented and conformant: all 12 kinds, engine pipeline + hard limits, signals/catch, tool loop, call log with parent chain + persisted nextId, atomic writes, lineage/evolution/feedback, provider outage at the modelclass, strict-JSON answer contract, global `~/.wood` level, SKILL/mindset segments, §15 decided, UI.

**Gaps vs. the concept (review findings) — status after implementation:**

1. ~~**§13 tool catalog incomplete**~~ **done** (`fed8412`): full catalog — `fs.delete`, `process.run`, `git.status/diff/log/add/commit`, `search.grep`, `editor.open`; 12 tools registered in the engine; 4 tests (catalog/risk/categories, destructive-in-automode refused, grep sandbox, editor handler).
2. ~~**§4 HISTORY segments missing**~~ **done** (`1149da9`): `buildSegments` derives pre-condensed HISTORY segments from the calculatorLog (max. 3, assembler-enforced); 1 test.
3. ~~**§11 RAG model-change reset missing**~~ **done** (`2b8bc10`): `RagStore.load` compares `ragModel` — mismatch clears the RAG, but refuses during active prompt editing (`setPromptEditActive`); 1 test (keep/reset/refused).
4. ~~**§14 facades incomplete**~~ **done** (`6b5c84c`): `ctx.skills/lineage/ui.focusTask/askUser/prompts.relevance/modelclass/isProviderAvailable` + skill-registry loading from global+local in `HarnessService`; 1 facade test. (`parent1()/parent2()` stay on the `CallLogEntry` — the chain is persisted there, §6; not needed as task methods.)
5. ~~**§3 entry point (2) missing**~~ **done** (`a7cbfc7`): Harness menu "Run Task from Selection…" — selection becomes the prompt (`HarnessController.runTaskFromSelection`).
6. **§12 skill partition in the project tree** — still open, but **cross-branch**: sidebar mount of the skill folders is a ProjectView feature (`feature/projectview`), not part of this branch.

**Next steps:** ~~merge to `main`~~ done via `787b24e`; skill partition in the sidebar tree on the ProjectView branch (still open, `PartitionType` does not know a SKILL type yet).

## 6. Runtime Model: Quest Wraps WorkOrder + WorkCache + WorkResponse

Decided (English design docs: `docs/working/design-quest-work-order.md` and
`docs/working/design-calculator-factory-builder.md`): `HarnessInstance` = **recipe**;
the **MemoryQuest** (package `de.jare.harness.memory`, per run) wraps a **WorkOrder**
(memory of the computation: id, `userPrompt` field, task tree, call log, status), a **WorkCache**
(intermediate results), and a **WorkResponse** (living answer to the UI). Named calculators
(`"calculator": "scoring.countQuests", "params": {…}}`) are built uniformly from the config params via registry + `CalculatorBuilder`
— the factory knows no calculator details.

## 7. Separation of WoodHarness from the Editor (committed in `74a4ce4`)

- **Sources moved to `src/`** (package `de.jare.harness` stays); `src` imports **nothing** from WJJ `src` and **no Swing/AWT** — compilable standalone against jsonCasted/jsonpost (verified, 0 errors).
- **New SPI in `src/de/jare/harness/spi/`:** `HarnessHost` (hostedApiKey, `harnessModelJson(File)` as JsonEdit handover, openInEditor, askUser, addRunListener, `wireInto(engine)`) and `HarnessView` (bind/setVisible, without Swing types).
- **`HarnessService`** takes `HarnessHost` injected (WoodSettings access eliminated); `loadModel()` first takes the JsonNode handed over by the host.
- **Swing UI host-side:** `ui/` → `src/de/jare/tree/ui/harness/` (`HarnessController` as WJJ host impl, `HarnessViewPanel implements HarnessView`); `JackMainMenu` adjusted.
- **Tests** moved to `test/` (20 classes), UI test imports updated.
- **Verified:** `src` standalone green, `src`+`src` green. Committed (`74a4ce4`, contained in develop); current suite state see header (272/272).
- **Goal reached:** TUI without Swing possible — a second host only implements `HarnessHost` + `HarnessView`.

## 8. Reroll Semantics Inverted (ProjectView §7.1, committed)

Implemented in `git_jsonCasted` (`BundleReroller.plan(..., rerollIds, rerollSynonyms)`),
`git_WoodJsonJack` (`RerollIdsDialog`: two checkboxes): **synonym reroll is default (on)**,
**ID reroll only as exception (off)**. Rationale: IDs are bundle-scoped — copies of a file may keep the same numbers (strong hint for the compare); synonyms are wiring names in the shared namespace and must be fresh per tree. 5-arg `plan` = default (`rerollIds=false, rerollSynonyms=true`); internal links are only rewritten when something changes; dangling validation stays in every switch position. Tests: `BundleRerollerNGTest` 8/8, `RerollCommandsNGTest` 1/1 green. Concept: `project-view.md` §7.1 + decision 8.

## 9. Discarded (never implemented): Task Tree as EditTree in the Harness — see note at the end

Decided in `harness.md` §3/§10/§15 (discussion ViewNode vs. EditNode derivation vs. JsonNode storage):

1. **Build:** let src compile against jsonCasted_edit (extend sourcepath with `D:\\git_jsonCasted_edit\\src`; jsonCasted_edit is Swing-free — verified 0 AWT/Swing imports).
2. **TaskNode → TaskData (facade with back-reference, §3/§15 concept):** `TaskData` holds the occupied `EditNodeObject`; getters/setters (status, score, attempt, close, logCall, appendPromptSupplement, rewriteAsSummary, addSubtask) read/write through into the Captured Attributes (`getAttributes()`, primitive values) and fire the change event — no manual attach. No more parent/children/depth in TaskData; children/parent navigate via the EditNode + registry. Rename to `TaskData` (name clarifies the two node levels: domain task vs. EditNode of the display).
3. **WorkOrder/MemoryQuest hold an EditTree** as task tree plus a registry `IdentityHashMap<EditNode, TaskData>` (node→TaskData). Codec (`HarnessInstanceCodec.taskToJson/taskFromJson`) is dropped for the tree — persistence runs via the JsonNode root of the EditTree; attributes serialize as primitive values.
4. **Sync bridge:** Harness mutates the EditTree via its notify API (`TypeParserListener`, `notifyChildAdded/Removed/…`); WJJ hooks in as listener and calls `JackTreeModel.rebuildFromDomain()`/`structureChanged` — DefaultMutableTreeNode stays a thin shell around the same EditNode instances (no copying). EDT marshalling via `SwingUtilities.invokeLater` in the host listener.
5. **Read-only protection:** Harness trees are not editable for the UI — `readOnly` flag on the EditTree (every `CommandAvailability` refuses) or Harness panel without edit commands; only mutation path = Harness API.
6. **Verification/test plan:** engine tests (TaskData payload instead of TaskNode), codec test, sync test (Harness mutation → listener event), read-only test (command refused on Harness tree); then full WJJ suite.

**Discarded alternatives (recorded):** TaskNode extends EditNode (sealed permits), ViewNode as 5th permit in jsonCasted_edit (src must not use it), ViewNode as own tree in jsonCasted (editor would have to convert), TaskNode as JsonNode facade (two-worlds problem for the display remains).

**Obsolete — superseded by §10.11:** the EditTree coupling described here (`TaskTree`, facade on `EditNodeObject`) was discarded; implemented was §10.11 (TaskData as plain POJO, JSON as persistence form). §9 remains documented as a discarded alternative.

## 10. Project Memory + Chat Commands (concept §17 decided, implemented + committed)

Decided (see `harness.md` §17):

1. **ProjectMemory** in `de.jare.harness.memory.project` (or similar): file `<project>/.wood/harness/memory.json`, atomic via `AtomicFileWrite`, loaded/written by `HarnessService` (projectDir is already known — no new host API). Entries `{id, ts, kind: CHAT|NUGGET, role?, text, source?, ttlMs?, uses, hits}` with TTL expiry + `/clear`/`/forget`.
2. **Nugget feedback/scoring:** `uses`/`hits` per entry = constructed first derivation of the cost function (§9 analogy) — allows scoring **every** calculator (also nugget producers in the slot), via the same metric pipeline as §7/§8. Nugget extractor calculators come later as own slots in the loop (§15.6).
3. **Own `de.jare.harness.main.chat.ChatCommandService`:** `dispatch(input)` checks `/` prefix before every run (`/clear`, `/forget <id>`, `/memory`, `/help`); UI stays dumb, popup menu of the AI pane only calls service commands.

**Implementation plan (step by step, test, then commit on request):**

1. `ProjectMemory` + codec (load/save `memory.json`, TTL prune, uses/hits maintenance) + `ProjectMemoryNGTest`.
2. `HarnessService`: load memory before the run, save after the run; `CalcContext` access for calculators; CHAT entries fed in as HISTORY segment.
3. `ChatCommandService` (commands + dispatch, run path unchanged) + `ChatCommandServiceNGTest`; wiring `HarnessController.runAskAi` → service instead of direct `runTask`.
4. Feedback hook: increment `uses` when a nugget is taken into a prompt; `hits` at run end with score ≥ threshold; export into `MetricsStore` per `source` calculator.
5. UI: popup menu (`JPopupMenu`) in `KIAssistantPanel`, calls `ChatCommandService` (wired host-side).

## 10.1 Implemented: DECISION type + /decide (committed)

`ProjectMemory.Kind.DECISION` (TTL 90 days, `addDecision(text, source)`), fed as
SYSTEM segment (`memory:decision-<id>`) into every follow-up run, `/decide <text>` command in
`ChatCommandService` (creates DECISION with source `user:/decide`), popup entry "Record decision"
places `/decide ` in the input. Tests: ProjectMemoryNGTest + ChatCommandServiceNGTest extended.

## 10.2 Implemented: Split starts subloops instead of new main loops (committed — in develop via 787b24e)

`LoopSplit` now carries the target loop ID (`loopId`, default `"sub"`, null/blank normalized to `"sub"`).
`HarnessEngine.handleSplit` starts `process(child, loopId)` per subtask — i.e. a subloop — instead of
`process(child)` (fresh main loop). `Loop.SUB = "sub"` + `HarnessModel.defaultSubLoop()` as fallback
when the JSON has `loops[]` but no `"sub"` entry. `harness-model.json` contains `"sub"` as an
exact duplicate of `"main"`. Optional config param `subloop` on the `askai.decompose` slot (builder
`AskAiDecomposeBuilder.withSubloop`). WorkCache additionally carries `subloopId`. Tests: DecomposeSplitNGTest
(new `testLoopSplitCarriesSubloopId`, engine test with explicit main/sub loops and SUMMARIZE marker in
main — children run sub, main-only items do not fire). Harness suite 140/140, WJJ total 248/248 green.

## 10.3 Implemented: GUARD + SKILL at the START of the main loop (committed — in develop via 787b24e)

`Kind` extended with `GUARD` and `SKILL` (now 14). In `harness-model.json` only the `"main"` loop
has `{ "id": "guard", "kind": "GUARD" }` at START (replacing the previous `abort`) and additionally
`{ "id": "skill", "kind": "SKILL" }`; the `"sub"` loop keeps `abort` at START. New quests GUARD
(deterministic slot) and SKILL (named calculator `skill.collect`, registered in
`DefaultCalculatorFactory`). Deterministic GUARD logic in `DeterministicCalculators.guard`:
blank prompt or (configured but all unavailable) modelclasses → FAILED + `LoopThrowError`
DOMAIN (CATCH fires); else DONE with `modelsAvailable`. `skill.collect`
(`SkillCollectCalculator`/`SkillCollectBuilder`) collects the SkillRegistry (`ctx.skills()`) into the
WorkCache (`skills.count`/`skills.ids`/`skills.descriptions`). `HarnessModel.defaultMainLoop()` builds
GUARD+SKILL START programmatically, `defaultSubLoop()` keeps ABORT. Tests: new `GuardSkillNGTest`
(5 tests, incl. engine run: GUARD/SKILL fire exactly 1× in main, split children run sub with ABORT),
`LoopConfigCodecNGTest`/`LoopEngineNGTest`/`HarnessEngineNGTest`/`HarnessServiceNGTest`/`HarnessMetricsNGTest`
adjusted. Harness suite 145/145, WJJ total 248/248 green.

## 10.4 Implemented: Kind as registry class + kinddefs[] in the root; HarnessService encapsulated (committed — in develop via 787b24e)

`Kind` is now a `final class` with string registry: 14 built-in constants
(`public static final Kind`), `Kind.valueOf` registers custom literals on the fly,
`Kind.values()/names()/isBuiltin()` present. `harness-model.json` carries `"kinddefs": []` in the root;
codec + definition bean/converter read/write `kinddefs[]` and validate every kind literal in
quests/loops against built-ins ∪ kinddefs (typo protection stays). `DeterministicCalculators`: switch →
map, custom kinds without built-in impl → generic fallback `done`. `HarnessModel`: kinddefs list +
`isKnownKind` + copy. Service encapsulation: `setWoodHome`, `getProjectDir`, `modelFile()`,
`instanceFile()`, `getProjectMemory()` now package-private (only same-package tests/internals);
public remain constructors, `runTask`, `loadModel`, `getLastMemoryQuest`, `defaultModel`,
`memoryFile()` (needs `main.chat.ChatCommandService`) and the file constants. P.S. `subloop: "sub"`
explicitly in the askai.decompose slot. Tests: 3 new kinddef tests in LoopConfigCodecNGTest, EnumMap →
HashMap in LoopEngineNGTest/GuardSkillNGTest. Harness suite 148/148, WJJ total 248/248 green.

## 10.5 Implemented: Loop structure + parameter errors measured, prior inheritance on mutation (committed — in develop via 787b24e)

- `CallLogEntry` now carries `loopId`/`loopItemId`/`trigger`/`paramError` (JSON round-trip inclusive); the engine
  passes the loop context from `runItem`/`handleThrow` into `execute(...)`.
- `MetricsStore`: new category `PARAM_ERROR`; `recordCall` additionally aggregates every call under
  `loop:<loopId>/<itemId>@<trigger>` and counts param errors under `slotId` AND `slotId@paramKey`.
- `HarnessException.Type.PARAMETER` + `paramKey`; `ErrorSignal` maps it to DOMAIN; `CalcContext.temperature()`
  throws PARAMETER on invalid number; builder strict via `CalculatorBuilder.rejectUnknown` (generic params like
  `temperature` stay allowed).
- `cloneWithInheritance(mutated, priorWeight)`: mutated node inherits old EMA as prior (count scaled),
  `cloneWithReset` = priorWeight 0 (old behavior). `structureScore(node, depth, wFail, wParam)` as
  computed view on the buckets.
- Tests: +4 in HarnessMetricsNGTest (loop keys, param count, prior inheritance, structureScore), +2 in
  LoopEngineNGTest (loop context in the call log + end-to-end PARAM_ERROR), +2 in HarnessCodecNGTest (temperature
  PARAMETER, strict builder). Harness suite 155/155, WJJ total 253/253 green.

## 10.6 Concept supplemented: PARAM_ERROR as mutation measure (committed with docs)

harness.md §7 point 4: frequent parameter errors (`PARAM_ERROR` per `slotId@paramKey` resp. `loop:…` keys)
are their own threshold criterion of the feedback loop — affected slot/loop item becomes a mutation candidate;
`structureScore` (§6) summarizes SCORE + FAIL_RATE + PARAM_ERROR into the structure evaluation.

## 10.7 Implemented: skill.match + RAG per embedding model (committed — in develop via 787b24e)

- New named calculator `skill.match` (`SkillMatchCalculator`/`SkillMatchBuilder`): params `filter`
  (optional name filter, comma-separated=OR), `minSimilarity` (cosine acceptance, default RAG default),
  `topK`, `embedModel` (rag modelclass by name, fallback purpose "rag"; invalid numbers → PARAMETER).
  Imports the registry skills idempotently into the chosen store, matches the user prompt against all
  SKILL chunks (docType filter before topK via new `RagStore.retrieve(query, docType, topK, minScore)`),
  all hits into the WorkCache (`skills.matched`, `skills.matched.count`, `skill.match.<id>`,
  `skills.matched.detail`, `skills.matched.model`).
- Model selection: `OllamaEmbeddingProvider` (POST /api/embed) + `DefaultCalculatorFactory.embeddingProviderFor(mc)`
  + `CalculatorCreationContext.embeddingProviderFor`; without Ollama provider → hashEmbedding fallback.
- **Two rag models = two DBs:** `HarnessInstance` now holds `Map<modelName, RagStore>`; persistence per
  model as `.wood/harness/rag/<model>.json` (load/save in `HarnessService.runTask`).
- Config: SKILL quest as puzzle `[skill.collect, skill.match {embedModel: nomic-embed-code, minSimilarity: 0.35}]`.
- Tests: +3 GuardSkillNGTest (name filter + WorkCache hits, acceptance threshold, two stores), +1
  HarnessRagNGTest (docType before topK), +1 HarnessServiceNGTest (RAG persistence). Harness suite 159/159,
  WJJ total 254/254 green (HarnessViewNGTest flaky as known).

## 10.8 Implemented: two-stage GUARD (guard.check + guard.escalate) + sandbox tuning of the system prompt

- `guard.check` (GuardCheckCalculator/Builder, scoring/llama2:13b): classifies the user prompt as
  SAFE/SUSPICIOUS/BLOCKED, strict JSON + emphasis retry; verdict in WorkCache (`guard.verdict` etc.);
  BLOCKED → `LoopThrowError(DOMAIN)` → CATCH fires, run stops. `guard.escalate` (evaluation/wizard-math:13b)
  runs only on SUSPICIOUS, reads the first verdict from the WorkCache, finalizes as `guard.finalVerdict`.
- Sandbox reasoning (C:/tmp/harnessprobe/GuardSandbox, live against ollama phi4-mini (historical, below today's 12B floor), temp 0, 6 malicious + 6
  harmless prompts): 8 candidate system prompts tested; winner "H" with 12/12 → in
  `harness-model.json` (guard.check systemPrompt) and as `DEFAULT_SYSTEM_PROMPT` in the calculator.
- Config: GUARD quest = puzzle `[guard.check, guard.escalate]`. Tests: GuardVerdictNGTest (6 tests incl.
  engine level: BLOCKED stops the run, CATCH fires, WORK never reached). Harness suite 165/165,
  WJJ total 254/254 green.

## 10.9 Code Review Harness: Redundancies cut, dead code removed, RAG store bug fixed

Review questions: line-fidelity to the concept, redundant/unused code, interface quality.
Layering (§10) verified: src has 0 Swing/AWT and 0 de.jare.tree imports.

**Redundancy cut (commits 549ff43, 3205cc5, 9e143c6):**
- New `impl/AiAnswers`: one place for provider call (availability + temperature + MODEL_UNAVAILABLE),
  strict-JSON parse (SCHEMA_VIOLATION), tolerant status parsing, JsonNode text/score accessors, abbrev
  and the emphasis retry (`callAndParse`). Replaces the 5 copied blocks in AiCalculator,
  ScoringCountQuestsCalculator, AskAiDecomposeCalculator, GuardCheckCalculator, GuardEscalateCalculator.
- New `io/JsonNodes` (child/text/longOf/doubleOf): replaces the 4 copied helper sets in CallLogEntry,
  HarnessModelCodec, HarnessInstanceCodec, RagStore; AiAnswers.text delegates there.
- New `impl/ollama/JsonEsc` (esc/quote): replaces esc/quote in OllamaProvider + OllamaEmbeddingProvider.

**Dead code removed (9e143c6):** `OllamaProvider.extractResponse`/`jsonString` (never called),
`HarnessInstance.rag` field (only written, never read — stores live only in the `rags` map).

**Bug fixed (d8d1ac3):** `engine.activeRag()` resolves the store of the rag modelclass (fallback hash);
`ctx.rag()` and `buildSegments` now use it — before, `skill.match` wrote into the nomic store
but prompt retrieval read the hash store (skill hits never arrived in the prompt). Retrieval in
`buildSegments` is best-effort (empty store is skipped, embedder failure is logged, not fatal);
RAG_STORE reports embedder failure as `store-failed` (side channel, not a run error); the deterministic
fallback can no longer throw by itself. `DefaultCalculatorFactory.registerEmbeddingProvider` lets
hosts/tests register their own embedders per model name. New test `testActiveRagStoreFollowsRagModelclass`.

**Unused code — dead vs. opportunity (decision):**
- DEAD (removed): see above.
- CHANCE (kept, deliberately): `WorkCache.previousResult` (fast access for deltas, §15.6);
  `MetricsStore.structureScore` (to be hooked into `EvolutionRunner` next); `Kind.RAG_RETRIEVE`
  + `DeterministicCalculators.ragRetrieve` (loop item later; retrieval runs inline in
  `buildSegments` today); `HarnessTools.exposeScopes/allowed` (exposure budget §13, to be wired into
  `AiCalculator.toolLoop` next); `LoopItem.loop` (subloop ref, wired in the engine, still unused in
  the config).

**Still open after the review:** TEMP `[CALC >>]/[CALC <<]` printlns in the engine (waiting for
debug end); legacy `splitInto` still processes children with "main" instead of "sub" (only reachable via legacy
decision); `HarnessEngine.RAG_STORE_MIN_SCORE` as engine constant (should become a slot param in
the calculator); `HarnessViewNGTest` flaky (~1/3, EDT timing, green in isolation); AI pane does not yet show the
WorkResponse answer.

Harness suite 166/166, WJJ total 255/255 green.

## 10.10 Implemented: Provider "system" as declared built-in fallback

- `Modelclass.PROVIDER_SYSTEM` + `isSystem()` (case-insensitive, "System" == "system").
- `DefaultCalculatorFactory.createAtomic`: ai slot on a system modelclass → deterministic
  calculator of the kind (no provider call, no network) — same behavior as the
  catch-mapping fallback, but declarable in the config.
- `embeddingProviderFor(system rag)` → `EmbeddingProvider.hashEmbedding(<declared model name>)`;
  the store is keyed under it and persisted as `.wood/harness/rag/hash-embedding.json`.
- `HarnessEngine.activeRag()`: a real rag model (ollama/hosted) always beats the system fallback;
  only when only system is declared does it apply.
- Asset `assets/harness/harness-model.json` + `HarnessService.defaultModel()` declare
  `{ "provider": "system", "model": "hash-embedding", "purpose": "rag", "size": 0, "costFactor": 0.0, "toolCapable": false }`.
- Concept supplemented: harness.md §2 (provider list extended with `system`) and §11 (declared fallback).
- Tests: +1 HarnessCodecNGTest (ai-on-system → deterministic, codec round-trip, case-insensitive),
  +2 HarnessRagPipelineNGTest (activeRag prefers real model / falls back to system),
  asset count 11→12 + system assertion in HarnessServiceNGTest. Harness suite 169/169, WJJ total 258/258 green.

## 10.11 Implemented: Task tree as plain POJO (EditTree coupling removed) + data movement as calls[]

- **Decision revision:** `TaskTree`/EditTree is out. `TaskData` is a plain POJO
  (fields + `children` + `calculatorLog` + `calls`), JSON (`toJson/fromJson`) is directly the
  persistence form — the codec delegates to `TaskData.toJson`, no manual build, no EditNode→JSON.
  `src` no longer depends on jsonCasted_edit (ViewNode/EditTree bridge obsolete).
- **Data movement in the tree (§3):** every atomic calculator step is appended as `CalcCall` to the
  `calls[]` of the task: `input` (prompts), `payload` (CalcResult as data, e.g. `skills.matched.*`
  from skill.match), `loopAction` (type/flow + `LoopAction.detail()` — LoopSplit carries the
  sub-prompts, LoopThrowError the ErrorSignal, LoopSubLoop the loopId). Hook: `HarnessEngine.runNode`
  after each atomic `calculate()` → `task.appendCalcCall(...)`.
- **Events:** mutations fire `Consumer<TaskData>` directly on the task; subtask events bubble
  with origin to the root; `HarnessInstance.addChangeListener` passes them to the UI
  (`HarnessViewPanel`, `WoodWindow.openHarnessTreeTab` build their JTree directly from TaskData).
- `LoopAction` has new `default JsonNode detail()` (null = only type/flow); overrides in
  `main.actions` (LoopSplit/LoopSubLoop/LoopThrowError) — extensible like the calculators.
- Legacy load: `id`→`taskId`, `children`→`tasks`, string calculatorLog→array (both variants
  tested). `WorkOrder` holds only the `TaskData` root, `MemoryQuest` creates it directly.
- Tests: TaskTreeNGTest → TaskDataNGTest (POJO, event bubbling, CalcCall projection,
  codec round-trip incl. calls, legacy load), DecomposeSplitNGTest with engine-level assertion
  on `getCalls()`. wjj_testng.xml updated. Harness suite 170/170, WJJ total 258/258 green.

## 10.12 Implemented: Legacy actions migrated to LoopAction — one split path (splitInto removed)

- `HarnessAction` has two new default methods: `loopAction()` (null → fallback via `control()`)
  and `control()` — derivation polymorphic, no more type-string switch in `CalcResult`.
- All built-ins in `main/actions` declare their flow: `None`→Continue, `Retry`/`ReasoningSubtask`→Restart,
  `Abort`→LoopThrowError(DOMAIN) (CATCH fires instead of silent Break), `Split`→`LoopSplit(prompts, "sub", parts)`.
- `LoopSplit` now optionally carries `parts` (fallback for generated part titles); `LoopActions.fromDecision`
  has payload overload: legacy decision `"split"` + payload `quests`/`parts` → same `LoopSplit`.
- `HarnessDriver.splitInto` and the engine implementation are **removed** — `handleSplit` is the
  only split path (subloop per subtask, consumption inheritance, deltas) and now also does
  `rewriteAsSummary()` + parent SUMMARIZE after the subloops (legacy semantics preserved).
- Tests: LoopActionNGTest (Split/Abort mapping, legacy split decision with/without payload),
  HarnessEngineNGTest.testSplitRewritesTaskAsSummaryAndClosesChildren unchanged green,
  DecomposeSplitNGTest: SUMMARIZE fires exactly 1× at the parent after the subloops.
  Harness suite 171/171, WJJ total 258/258 green.

## 10.13 Implemented: Prompts only in the config JSON + structureScore in the evolution + embed API fix

- **Prompt rule enforced:** `DEFAULT_SYSTEM_PROMPT`/`DEFAULT_EMPHASIS_PROMPT` removed from all 4
  AI calculators; if the config param `systemPrompt` is missing, the calculator throws a
  PARAMETER error (PARAM_ERROR metric) — no more hardcoded fallback. `emphasisPrompt` is
  optional (null = no retry). `HarnessService.defaultModel()` loads the bundled asset
  `assets/harness/harness-model.json` (missing kinds are supplemented deterministically, without prompts).
- **Codec/engine:** `promptBudgets.maxTokensTotal` is a model field, not a category — codec and
  bean converter route it to `HarnessModel.setMaxTokensTotal`, engine skips non-category keys.
- **Bugfix OllamaEmbeddingProvider:** `/api/embed` answers `{"embeddings":[[...]]}` — the provider
  parsed the legacy field `embedding` and threw SCHEMA_VIOLATION. Now `embeddings[0]` (legacy field
  as fallback). Affects skill.match/RAG against live Ollama.
- **Evolution (§7.2 selection rule):** `EvolutionRunner` now uses both — hard gates
  (avg score +15 AND fail rate halved vs. base) decide WHO wins; among the gate passers
  the `structureScore` ranks (weights wFail=wParam=1.0), with < MIN_SAMPLES=3 samples the raw
  avg score (thin data = structureScore noise). `CandidateResult` carries structureScore.
  Test: candidate with higher avg score (100) but PARAM_ERROR loses against clean candidate (95).
- Tests adjusted (systemPrompt as param in codec/guard/decompose tests). Harness suite 172/172,
  WJJ total 259/259 green (service tests against live Ollama occasionally flaky in the full suite,
  green in isolation and on rerun).

## 10.14 Implemented: TaskData mutations only as commands + command history (committed `0aeb4f2`, concept §18)

- **New:** `TaskView` (read-only facade; `ctx.task()` delivers only that), `TaskCommand`/`TaskCommands`
  (10 commands as data in package `de.jare.harness`), `CommandHistory` (memory package:
  dispatcher + history, entry with origin triple `loopId/loopItemId/trigger` + `invertible`, default true).
- **TaskData:** `implements TaskView`; all 9 mutators package-private and no longer fire on their own —
  every command fires exactly once. `SplitInto` is the composite (rewriteAsSummary + N×addSubtask,
  1 entry, 1 event, children retrievable at the command). `CalcContext` has the channel `ctx.commands()`;
  `abort`/`compact`/`close`/`appendCalcCall` run through it. Engine: all ~21 mutation points on
  `applyCmd(...)`; history hangs on the MemoryQuest (per user call, RAM only — NOT persisted,
  `calls[]` already covers that).
- **Config:** `HarnessModel.addLoop` checks duplicate LoopItem IDs per loop → PARAM_ERROR (§18.5;
  same ID in another loop is ok, the triple makes them unique).
- **No undo** (§18.3): commands are data, `invertible` starts true; demotion later via pull scan
  against the current loop config. Read side of the history (display/demoting/undo) is deliberately open.
- **Cleanup:** TEMP `[CALC >>]/[CALC <<]` printlns removed, unused TaskData imports cut.
- Tests: `TaskDataNGTest` reworked (1 event per command, SplitInto composite test), duplicate test in
  `LoopConfigCodecNGTest`. Harness suite 174 tests, WJJ total **260/260 green** (HarnessServiceNGTest
  against live Ollama occasionally flaky — baseline shows identical flaking, no regression).

## 10.15 Implemented: AI pane shows loop actions in gray + answer in normal color (committed `e251179` successor)

- `KIAssistantPanel.appendAction(text)` — appends an action line as HTML span in **gray (60% Label.foreground + 40% Label.background**, blended per channel, theme-dependent); `appendAnswer(text)` — the final answer in normal color.
- `HarnessController`: `wireInto` hooks an engine listener that forwards every `notify` line (Split/CATCH/limits/…) live via EDT as gray action line to the `actionLineHandler`; after run end (`SwingWorker.done`) the `WorkResponse` text of the MemoryQuest lands via the `answerHandler` in normal color in the pane.
- `JackMainMenu` wires both handlers to the AI pane. WJJ 260/260 green.

## 10.16 Switched: Orator instead of UI references in the controller (committed, successor `66af887`)

- `CommandHistory.addListener(Consumer<Entry>)` — fires per `apply` with the new entry; `WorkResponse.addListener` — fires per `update`. `HarnessService.addCommandListener/addResponseListener` forwards registrations to every new MemoryQuest.
- `HarnessController` holds **no** UI handlers anymore (`setActionLineHandler`/`setAnswerHandler` removed, engine listener out of `wireInto`); only `addCommandListener/addResponseListener` pass-through.
- `JackMainMenu` subscribes directly: CommandHistory entry → `KIAssistantPanel.appendCommandEntry` (gray action line only for real flow actions: non-CONTINUE LoopAction or SplitInto), WorkResponse → `appendResponse` (answer in normal color on terminal status). EDT marshalling in the menu. WJJ 261/261 green.

## 10.17 Switched: all Harness orators onto jsonCasted Orator (weak listeners, §18.6)

- `TaskData`, `HarnessInstance`, `CommandHistory`, `WorkResponse` use `de.jare.tree.control.Orator` (jsonCasted core, Swing-free) — listeners are only held weakly, dead references are purged.
- Registrants hold their listeners as fields: `KIAssistantPanel.commandListener/responseListener` (via `installHarnessOrators()`), `HarnessViewPanel.changeListener`, `TaskData.childEventForwarder` (bubble), `HarnessInstance.rootForwarder`. Tests hold listeners in local variables.
- `HarnessEngine.addListener` stays strong (engine lives only one run). WJJ 261/261 green (2 HarnessServiceNGTest against live Ollama flaky in the first run, green on rerun — as baseline).

## 10.18 Implemented (committed, develop via 787b24e): split prompts, work answer, quest calculators, skipAfter, stagnation guard, conversation convention

- **Split prompts reworked:** `countQuests`/`decompose` system prompts in `assets/harness/harness-model.json`
  rebuilt so that connectors ("und", "unf", "“) are taken into the respective sub-question and
  every quest is a self-contained pseudo-question; new param `connectors` on `askai.decompose`
  (`AskAiDecomposeBuilder`/`AskAiDecomposeCalculator`), `dropConnectorOnly` filters pure
  connector quests, the fallback split carries `FALLBACK_SCORE = 10` (heavily penalized).
- **`work.answer`** (`WorkAnswerCalculator`/`Builder`): WORK actually answers via AI, the
  answer lands in the CalcResult payload as `answer`; CLOSE reads the leaf answers
  (`Answers.leafAnswers`/`answerOf`, DFS over the leaves) as artifact.
- **New named calculators + config quests:** `summarize.compose`, `complete.check`,
  `evaluate.score` (completeness/correctness/readability as 3 single evaluators) +
  `evaluate.aggregate` (min only over the EVALUATE calls of the **current** iteration from
  `ctx.iterationCallBase`) + `check.verify`; all registered in `DefaultCalculatorFactory`.
  SPLIT slot `askai.base` has `summarize.compose` as child after `decompose` — the slot is thereby
  complete; `handleSplit` runs the child via the `executeNode` refactoring and
  returns `CONTINUE` (not EXIT).
- **`skipAfter`:** `LoopItem.skipAfter` (list of item IDs) + codec/bean support; the engine collects
  the `steered` IDs **fresh** per EXECUTE iteration and skips matching items. Main loop:
  complete/work/rag_store/summarize carry `"skipAfter": ["split"]`, evaluate/check deliberately not;
  the sub loop carries no tags. `HarnessModel.defaultLoop` tags analogously.
- **Per-iteration reset:** `TaskCommands.ClearScore` + `TaskData.clearScore()` at the start of every
  EXECUTE iteration (transient values like score are re-initialized per pass);
  `promptSupplement` deliberately persists across iterations (retry feedback).
- **Stagnation guard** in `runLoop`: signature per iteration = steered IDs + child titles + last
  CHECK verifier; from iteration 2 with the same signature **and** no better score → DOMAIN
  `ErrorSignal` "stagnation: iteration N repeats without change - I have worked out this answer,
  I find it insufficient: <Answers.answerOf>" → CATCH. (Verified via probe: fires at iteration 2.)
  **Fix after live test:** the signature normalizes child titles
  (`^(?:reasoning about )+` is stripped) and deduplicates them — otherwise the signature changes with every
  RESTART that appends another "reasoning about …" child, and the guard never fires. The CHECK part of the signature is only the decision (the reason text jitters with AI).
- **Title vs. prompt separated:** `TaskData.prompt` (M_PROMPT, default = title, serialized,
  fromJson fallback to title), `TaskView.getPrompt()`; `AddSubtask` 4-arg with prompt;
  `addReasoningSubtask` sets title "reasoning about X", but prompt = original. `executeNode`
  and `conversation()` read `getPrompt()`.
- **Conversation convention:** `PromptFormatter.conversationLines(task)` → always all four
  labeled lines `AUFTRAG:`/`ANTWORT:`/`BEWERTUNG:`/`ZUSATZ:` (empty when nothing there yet);
  `conversationSegment(task)` = one AUFTRAG segment (ref `conversation`) with these lines;
  `buildSegments` replaces the plain AUFTRAG segment → every `execute()`/loop iteration starts with
  the conversation. `userPromptOnly` reads only the AUFTRAG line (stops at the other labels);
  answer-side calculators (work.answer, summarize.compose, complete.check, evaluate.score,
  check.verify) use `ctx.conversation()`.
- **Tests without live Ollama:** `callModel` seam (protected) in all AI calculators + `AiCalculator`,
  `HarnessService.createProvider(Modelclass)` seam, new `test/.../FakeModelProvider`
  (keyword → canned JSON); `HarnessControllerNGTest`/`HarnessFeedbackNGTest` fire via fake.
  Suite stable **253/253 green**.
- **UI (same session):** AI pane with placeholder "AI prompt here…" (focus clear/restore),
  HTML rendering of the pane (gray action lines 60% fg + 40% bg, answer in normal color),
  `HarnessViewPanel` works on snapshot copies (ConcurrentModificationException fixed),
  `HarnessController` starts the run in a SwingWorker.
- **Diag:** `[DIAG]` prints with manual edit version (`Diag.EDIT_VERSION`) are meanwhile committed (`HarnessController.java:66,101,257`) — cleanup still open.

## 10.19 Implemented (committed — in develop via 787b24e): progress metric `evaluate.progress` + three-lane CHECK

**Clarification COMPLETE** (misunderstanding cleared): the loop item `"id": "complete",
"kind": "COMPLETE"` checks EXCLUSIVELY the completeness of the AUFTRAG (user prompt) —
never the answer (that is EVALUATE, among others the completeness dimension), and its score is NO
stop criterion. Stopping happens only via CHECK (`close=true` resp. progress < minProgress → CATCH).
Noted in javadoc (Kind.COMPLETE, CompleteCheckCalculator, DeterministicCalculators) and concept §2.
**Code adjusted accordingly:** legacy mapping `"incomplete"` no longer steers —
`Actions.fromDecision` → `None`, `LoopActions.fromDecision` → `LoopContinue` (no
ReasoningSubtask/RESTART from COMPLETE anymore); `ReasoningSubtask` remains as action type.
Deterministic COMPLETE fallback simplified (only `?`-title heuristic, pure note). Tests reworked:
`testIncompletePromptDoesNotSteerLoop`, `testEndlessRetryStopsVia-
StagnationGuard` (guard stops constant retry at iteration 2 → FAILED via CATCH),
codec/view spawn the reasoning child explicitly, `LoopActionNGTest` asserts Continue/None.

**Also in §10.19:** (a) loop item can select a dedicated slot — slot ID `<kind>.<itemId>` beats
`baseSlot()` (engine `execute()`); placeholder item `"supplement"` (kind WORK, after `complete` in the
main loop, `skipAfter:["complete"]`) thereby runs on the new slot `work.supplement` with the new
noop calculator (`"noop"`, registered in `DefaultCalculatorFactory`) — inert until the real
supplement logic comes. (b) AI pane now also shows the EVALUATE dimension scores as gray
lines (`score <dimension>: <score> / 100`), in addition to `progress: <score> / 100` (only on
AI estimate, payload `ai=true`).

- **Engine:** at the start of each EXECUTE iteration (besides `ClearScore`) `Answers.answerOf(task)`
  is placed into the WorkCache as `answerAtIterationStart` — the conversation is rebuilt live per `execute()`,
  so the old answer (n-1) must be snapshotted here.
- **New calculator `evaluate.progress`** (`EvaluateProgressCalculator`/`Builder`, registered
  in `DefaultCalculatorFactory`, purpose fallback `scoring`, model in the asset `llama2:13b`):
  compares old (n-1) with new (n) answer on **0..100** against the AUFTRAG. Without model call:
  no old answer (round 1) → 100 (`progress-first`), identical answers → 0
  (`progress-none`). Only on real difference an AI call (strict JSON, `score`/`payload.progress`);
  fallback on provider outage: neutral 50. Progress lands in WorkCache `progress` + CalcResult
  payload and as own call score in `calls[]` (visible in the metrics).
- **`evaluate.aggregate`** still mins only the dimension calls (completeness/correctness/
  readability) of the current iteration — the progress call (payload key `progress`) is
  deliberately excluded, delta ≠ quality.
- **`check.verify`** with new config param **`minProgress`** (default 10, mutable as param in the
  `harness-model.json` via evolution, invalid number → PARAMETER). Three-lane on
  `close=false`: progress ≥ minProgress → `AppendPromptSupplement` with progress feedback +
  `LoopRestart`; progress < minProgress → `LoopThrowError` DOMAIN with partial solution in the signal
  ("…I find it insufficient: <Answers.answerOf>") → CATCH, CLOSE delivers the
  leaf answers as visible partial solution (status FAILED with artifact). `close=true` unchanged.
- **Asset:** EVALUATE puzzle = `evaluate.score × 3 → evaluate.progress → evaluate.aggregate`;
  CHECK `check.verify` carries `"minProgress": "10"`.
- **Tests:** `EvaluateProgressNGTest` (8 tests, fake provider, no live Ollama): progress-first/
  progress-none without model call, progress from the model, aggregate without progress in the MIN,
  check-retry on progress ≥ minProgress (ZUSATZ feedback), check-THROW on < minProgress,
  close=true without steering, minProgress PARAMETER error. Harness suite 174/176 (the 2 known
  DecomposeSplit legacy issues), WJJ total **253/253 green**.
