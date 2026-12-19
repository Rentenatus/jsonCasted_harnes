# DESIGN_Loops — Free Loop Configuration of the Harness (Implementation Spec + Plan)

Decided in `harness.md` §5 (loop rule) and §15.6. This document is the
execution spec: data model, lifecycle semantics, error channels, and the step-by-step
implementation plan. **Status: implemented** (commits `c05f360` model+codec, `3a2d13e` LoopAction/ErrorSignal,
`28cdf1a` engine `runLoop`, `8786625` asset migration; tests `LoopConfigCodecNGTest`,
`LoopActionNGTest`, `LoopEngineNGTest`) — supplemented with `skipAfter` steering, per-iteration reset, and
stagnation guard (uncommitted, see `progress-harness.md` §10.18).

## 1. Goal

The main loop of the `HarnessEngine` is currently hardcoded (`ABORT → SPLIT → COMPLETE → WORK →
EVALUATE → RAG_STORE → CHECK → SUMMARIZE → CLOSE`, bounded by `abortLimits`). It should be configurable as
**named loops** in `assets/harness/harness-model.json`, including nested subloops. Separation of responsibilities:

- **Loop (config/data)** = "only execution as prescribed": when does which item fire (trigger),
  in which order, which loop is called when.
- **Calculator** = all domain decisions: guards (count==null, score thresholds,
  hasChildren), results into the WorkCache, domain `HarnessAction` (Split/Retry/…), and the
  **LoopAction** (flow control).

## 2. Data Model (JSON)

```json
"loops": [
  { "id": "main", "items": [
    { "id": "abort", "kind": "ABORT",     "trigger": "START"   },
    { "id": "split", "kind": "SPLIT",     "trigger": "EXECUTE" },
    { "id": "work",  "kind": "WORK",      "trigger": "EXECUTE" },
    { "id": "eval",  "kind": "EVALUATE",  "trigger": "EXECUTE" },
    { "id": "rag",   "kind": "RAG_STORE", "trigger": "EXECUTE" },
    { "id": "check", "kind": "CHECK",     "trigger": "EXECUTE" },
    { "id": "sub",   "kind": "WORK", "loop": "resolve", "trigger": "EXECUTE" },
    { "id": "sum",   "kind": "SUMMARIZE", "trigger": "EXECUTE" },
    { "id": "err",   "kind": "ABORT",     "trigger": "CATCH"   },
    { "id": "close", "kind": "CLOSE",     "trigger": "CLOSE"   }
  ]},
  { "id": "resolve", "items": [ ... ] }
]
```

**LoopItem — fixed attribute set:**

| Attribute | Required | Meaning |
|---|---|---|
| `id` | yes | log/debug label (calculatorLog, Harness Tree); with the same `kind` multiple times in a loop is needed |
| `kind` | yes | quest kind whose slots are executed |
| `loop` | no | ref to another loop ID → subloop call instead of quest execution |
| `trigger` | no (default `EXECUTE`) | `START` \| `EXECUTE` \| `CATCH` \| `CLOSE` |
| `skipAfter` | no (default empty) | list of item IDs: if one of them fires in the same EXECUTE iteration and steers (non-CONTINUE LoopAction), this item is skipped in that iteration. The `steered` set is fresh per iteration. Example `main`: complete/work/rag_store/summarize with `"skipAfter": ["split"]`; evaluate/check deliberately untagged |

**Validation on load (codec, fail-fast):** unknown `kind` (not in `quests[]` and not
in `Kind`), unknown `loop` ref, duplicate loop `id`, duplicate item `id` within a loop,
unknown `trigger` → load error with a clear message. Circular subloop references are
allowed but bounded by `maxDepth`.

**Backward compat:** if `loops[]` is missing entirely, the codec builds the legacy default `"main"` with the
previously hardcoded order (START: ABORT; EXECUTE: SPLIT, COMPLETE, WORK, EVALUATE,
RAG_STORE, CHECK, SUMMARIZE; CLOSE: CLOSE).

## 3. Lifecycle Semantics (iron rules)

`runLoop(task, loopId)`:

1. **START** items fire exactly once on entering this loop (order as in the list).
2. Iteration loop: `limits.countIteration()`; `limits.isAborted(depth)` → hard stop.
   Per iteration the **EXECUTE** items fire in list order. Per iteration:
   - the `steered` set (items with non-CONTINUE LoopAction) is **fresh** — `skipAfter` only
     applies within the same iteration;
   - transient values are reset (`ClearScore` command at the start of the iteration — score starts
     fresh per pass; `promptSupplement` deliberately persists, it is the retry feedback);
   - `ctx.iterationCallBase` = `task.getCalls().size()` at the start of the iteration (e.g.
     `evaluate.aggregate` only evaluates the EVALUATE calls from this index on).
3. After each item the calculator's **LoopAction** is evaluated (see §4).
4. **CATCH** items fire only on DOMAIN `ErrorSignal` (see §5); a throw *inside* CATCH
   unwinds one loop level higher (no repeated CATCH in the same loop).
5. **CLOSE** items fire exactly once when leaving the loop — in the `finally`, i.e. also after
   break, CATCH, and technical error (cleanup guaranteed).
6. `maxIterations` counts EXECUTE iterations **globally across all nested loops**;
   `maxDepth` limits subloop nesting (besides the task depth).
7. **Stagnation guard:** after each iteration a signature is formed (steered IDs + children +
   last CHECK decision — NOT answer/score, those jitter). Child titles are **normalized**
   (strip `^(?:reasoning about )+`) and **deduplicated**, otherwise the signature changes with every
   RESTART that appends another reasoning child and the guard would never fire; the CHECK reason
   text jitters with AI and is therefore left out. From iteration 2 on, with the same
   signature **and** no better score, a DOMAIN `ErrorSignal` fires
   ("stagnation: iteration N repeats without change - I have worked out this answer, I find it
   insufficient: <answer>") → CATCH (§5).

## 4. LoopAction — the Flow Channel (alongside HarnessAction)

Two channels in the `CalcResult`, never mixed:

- `action` (`HarnessAction`, §15.5) — domain action on the task (Split creates children, Retry, Abort).
- `loopAction` (`LoopAction`, default `Continue`) — where the loop flow goes.

| LoopAction | Effect |
|---|---|
| `Continue` | next item (default, also on `None` action) |
| `Restart` | restart current loop at the first EXECUTE item; START does **not** fire again |
| `Break` | leave the current loop; CLOSE fires; return to the calling loop (next item) |
| `SubLoop(loopId)` | push the named loop onto the call stack and `runLoop(task, loopId)` recursively; depth check against `maxDepth` |
| `ThrowError(errorSignal)` | DOMAIN → CATCH items of the current loop; TECHNICAL → skip CATCH, quest FAILED, unwind to the top |
| `Split(prompts, loopId)` | create N subtasks (task starts) from the prompts, start a **subloop** per subtask (`runLoop(child, loopId)`, default `"sub"` — duplicate of `main` in the JSON, never a new main loop); after return: sum consumption deltas (slot + N children) → WorkCache `consumption` |

Placement: interface `LoopAction` in `de.jare.harness` (next to `HarnessAction`), representatives
in `de.jare.harness.main.actions` (`LoopContinue`, `LoopRestart`, `LoopBreak`, `LoopSubLoop`,
`LoopThrowError`). The old `HarnessAction.Control` enum is transferred into `LoopAction`
(`Continue/Restart/Break` correspond to `CONTINUE/LOOP/STOP`); `Actions.fromDecision` maps the
legacy decision string onto **both** channels (action + loopAction), so existing calculators
keep running.

## 5. Error Channels: ErrorSignal as Data, Never Throwable Across the Loop

- **`ErrorSignal`** (new, `de.jare.harness`): `{ kind: DOMAIN | TECHNICAL, reason: String, source: calculatorName }`.
  Carried by `LoopAction.ThrowError`.
- **DOMAIN** (domain): calculator actively reports an error — count==null, provider JSON not
  parseable (SCHEMA_VIOLATION), quest not solvable in domain terms. → CATCH fires, quest can be fixed
  or cleanly aborted.
- **TECHNICAL** (disturbance/bug): provider unreachable (MODEL_UNAVAILABLE), NPE, codec error,
  violated invariant. → CATCH is **skipped**, CLOSE runs (finally), quest hard FAILED,
  reason into the calculatorLog, no further loop.
- **Iron rule: no `Throwable` crosses the loop boundary.** Safety net 1: calculator call
  in `HarnessEngine.runNode` — every `Throwable` is wrapped into `ErrorSignal(TECHNICAL)` and passed
  through as LoopAction `ThrowError`. Safety net 2 (outermost): `HarnessEngine.run` — guarantees
  clean FAILED even for code outside the loop (e.g. creating the MemoryQuest).
- **`HarnessException`** (exists, §13) remains the internal vocabulary: its `Type` values
  (MODEL_UNAVAILABLE, SCHEMA_VIOLATION, TOOL_ERROR, TIMEOUT, LIMIT, ABORTED) are mapped to
  DOMAIN/TECHNICAL when wrapping: SCHEMA_VIOLATION, LIMIT, ABORTED → DOMAIN (domain-treatable);
  MODEL_UNAVAILABLE, TIMEOUT, TOOL_ERROR, anything unknown → TECHNICAL.
- Provider-layer distinction: "Ollama unreachable" = TECHNICAL; "Ollama answers with
  garbage JSON" = DOMAIN.

## 6. Implementation Plan (steps, each compile + tests green, no commit until approval)

1. **Model + Codec**
   - `model/Loop.java`, `model/LoopItem.java`, `Trigger` enum (`de.jare.harness.model`).
   - `io/def/HarnessModelBeans.java`: `LoopBean`, `LoopItemBean` (id, kind, loop, trigger).
   - `io/def/JsonHarnessModelDefinition.java`: add `loops`.
   - `io/HarnessModelCodec.java`: parse + validate (see §2); default `"main"` when `loops` is missing.
   - `model/HarnessModel.java`: `Map<String, Loop> getLoops()`, `getLoop(id)`, `defaultMainLoop()`.
   - Test: `LoopConfigCodecNGTest` — round-trip, defaults, all validation errors.
2. **Flow types**
   - `de.jare.harness/LoopAction.java` (interface, carries `Control` semantics), `ErrorSignal.java`.
   - `main/actions/LoopContinue|LoopRestart|LoopBreak|LoopSubLoop|LoopThrowError.java`.
   - `CalcResult`: additional field `loopAction` (default `LoopContinue`); `HarnessAction.Control`
     deprecated/remapped — `Actions.fromDecision` fills both channels.
   - Test: `LoopActionNGTest` — factory mapping, defaults.
3. **Engine**
   - `HarnessEngine.processLoop` → `runLoop(task, loopId)` per §3 (START once, EXECUTE loop,
     CATCH on DOMAIN, CLOSE in finally, subloop recursive with depth check).
   - Safety net 1 in `runNode` (Throwable → TECHNICAL ErrorSignal), safety net 2 in `run`.
   - Remove guards from the engine: `RAG_STORE_MIN_SCORE` and the hasChildren check move into the
     RAG_STORE/SUMMARIZE calculators (thresholds as slot params, e.g. `minScore`).
   - Test: `LoopEngineNGTest` with fake calculators — START fires exactly once (also on Restart),
     EXECUTE order, Restart, Break with CLOSE, subloop nesting + maxDepth, CATCH on
     DOMAIN, TECHNICAL bypasses CATCH and sets FAILED, CLOSE fires in all exit paths.
4. **Asset migration**
   - `assets/harness/harness-model.json`: enter `loops[]` with `"main"` (legacy order,
     see §2 backward compat), incl. a CATCH item on ABORT.
   - Adjust/extend `HarnessServiceNGTest` (guard: default model contains loops.main).
5. **Docs**
   - progress-harness.md §4: link this plan as an open point; tick it after implementation.

## 7. Open Points / Risks

- **Guard convention:** every calculator must abort before the expensive provider call
  (idempotent guard-capable, never blindly return `Restart`) — document, count in tests.
- **No configurable re-entry** on Restart (always index 0 of the EXECUTE group) —
  no need today; if needed later, as a LoopAction variant.
- Re-split after RESTART can create duplicate children — bounded by the stagnation guard (§3.7);
  behavior still being observed.
