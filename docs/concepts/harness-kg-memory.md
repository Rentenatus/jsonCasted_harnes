# Concept: Harness KG Memory — quest experience as a knowledge graph

**Status:** idea / analysis stage — not implemented. Grounded in 2026 research on graph-based agent
memory: "Graph-based Agent Memory: Taxonomy, Techniques, and Applications" (arXiv 2602.05665),
MRAgent "Memory is reconstructed, not retrieved" (arXiv 2606.06036), trainable graph memory
(arXiv 2511.07800), ICLR 2026 MemAgents workshop, AgentMemBench (arXiv 2608.00009); MCP tools as
deterministic, provenance-carrying memory operations (Perseus Vault, Project Noosphere); trend to
local open models for verifiable reasoning.

## 1. Motivation

The WoodHarness runs quests (tool calls, decisions, results, full `calls[]` trace) — today the trace
is a log, not a reusable knowledge structure. A **knowledge graph as the harness memory** turns past
quests into queryable, verifiable experience: "how was a similar merge conflict / model error solved
before?" becomes a graph query instead of a grep over logs. This directly serves the phase-2 agent
for OPEN conflicts of the generator merge (wjj `generator-as-model.md` §6.4): base/ours/theirs plus
past conflict resolutions as context.

## 2. Content — memory graph schema

| Node label | Meaning | Properties |
|---|---|---|
| `:Quest` | one harness run | id, goal, model, timestamp, outcome |
| `:ToolCall` | one tool invocation | tool name, args hash, result hash, duration, ok |
| `:Decision` | a choice point (e.g. conflict resolution) | rule, alternatives, chosen, confidence |
| `:Artifact` | file/content involved | path, woodId, content hash (sidecar base, gen report) |
| `:Rule` | learned or hand-written rule | source (AGG rule / SHACL shape / human), confidence |

Relationships: `[:RAN]`, `[:CALLED]`, `[:PRODUCED]`, `[:RESOLVED_WITH]`, `[:SIMILAR_TO {score}]`,
`[:VERIFIED_BY]` (which validator/tool confirmed the result). **Provenance is first-class**: every
edge carries source + timestamp + confidence (RDF 1.2 triple-terms equivalent; in LPG: edge
properties) — matching our whitebox/offline principle (local, auditable, no external API needed).

Rules of the game:

- **Verified results go back into memory as verified** — a quest result only becomes a `:Rule`
  candidate after a validator/tool confirmed it (never raw LLM output as fact).
- **Local and replayable**: memory is a JSON/RDF/LPG artifact next to the project (`.wood/`),
  diffable with git like everything else; quests replay deterministically against it.
- The phase-2 merge agent queries it: given an OPEN conflict (member key, base/ours/theirs hashes),
  find `:Decision` nodes with high `SIMILAR_TO` and show them in the wjj diff view before writing.

## 3. What already exists / what is new

- Exists: quest model + `calls[]` trace (`harness.md`), tool interface, jc validation lanes, the
  phase-1 deterministic merge engine with conflict reports (`GenRunReport`, `gen.merge.conflict`
  markers), the harness's host-agnostic, jc-only, offline design.
- New: memory graph store + writer (quest → graph), similarity query (structural: member keys,
  content hashes; later: embeddings), the `:Rule` promotion pipeline (validator-gated), replay
  API (re-run a quest against recorded memory), optional MCP tool surface for memory access.

## 4. Interface to the wjj KG Projection (shared graph kernel)

The memory and the wjj tree projection (wjj `docs/concepts/kg-projection.md`) are two views over
**one graph kernel in jc** — never two separate graph implementations:

```
jc GraphKernel (in-memory LPG + query API)
 ├── ProjectionView — read-only, rebuilt from the JSON trees (wjj kg-projection)
 └── MemoryView     — persistent, quest-fed (this concept)
        ▲
        └── write path: validator-verified facts only (here)
```

Three contact points:

1. **Shared identity:** `woodId` + Merkle content hash are the node keys in both views. `:Artifact
   {path, woodId, contentHash}` references live projection nodes; query: "all past decisions for
   this woodId/contentHash". If wood ids change (rename/move), memory links resolve via content
   hash — the MOVE detection of the jc tree diff.
2. **Read-only both ways:** this memory reads the projection for context (which nodes a quest
   touched, their types/keys); the projection reads this memory ("which rules were already verified
   on nodes of this type?"). Neither writes into the other.
3. **Promotion path (the one write):** quest end → validator (Lane A/C or Lane D/SHACL) confirms
   the result → only then a `:Rule`/`:Decision` enters this memory. The projection supplies the
   context, the memory the experience; the next quest reads both.

Concrete first use: the phase-2 merge agent (wjj `generator-as-model.md` §6.4) queries this memory
for similar past `:Decision` nodes on an OPEN conflict (member key + base/ours/theirs hashes from
`GenRunReport`) and shows them in the wjj diff view before anything is written.

## 5. Identity drift & memory consistency

The hard part is not storage but **staleness**: every harness instance holds a possibly outdated copy
of the world ("commit sometimes, sometimes not" — an instruction that changed without an explicit
negation). 2026 research treats agent memory as a *cache-coherence problem*, not a storage problem —
our stack already sits on that target architecture (JSON + git + the undo command stack as the
append-only source of truth, Merkle hashes as per-node content versions, validator gates, sidecar /
BAK as versioned derived state). The rules this implies for the memory graph:

1. **Every memory entry is hash-anchored and bitemporal:** `validAtContentHash` (Merkle hash of the
   node/file it refers to), `sourceEventId` (quest/command id in the append-only log), `validTime`
   (when true in the world) and `decisionTime` (when recorded), plus provenance (who asserted it, on
   what evidence, validator rank, confidence). Queries filter stale entries automatically or
   lazy-revalidate — never "newer wins" (timestamps alone are an unexamined policy; provenance
   decides).
2. **On hash mismatch: re-derive, never patch.** The entry is recomputed from the JSON truth / event
   log, or retracted with history kept (AGM minimal change: only the contradicted edge is
   retracted/superseded, the rest of the memory stays).
3. **Conflict policy = provenance rank:** Lane A/C validator (hard) > Lane D/SHACL > heuristic LLM
   proposal. LLM output is a *proposal*, never a fact.
4. **Policy vs. fact separation:** user instructions/policies (commit yes/no, style) are *session
   policy*, not KG facts — otherwise every harness instance is forced to believe stale
   instructions. Fact memory is hash-anchored and verified; policy memory is ephemeral and re-asked.
5. **Multi-harness consistency:** append-only memory log + derived views (like git + working tree);
   merge across harness instances via event ids (MELD-style), idempotent/CRDT-style merges for shared
   mutable state.
6. **Reconciliation loop with visible markers:** after each command/quest, hash-check the referenced
   nodes; stale entries get a `memory.stale` marker surfaced in the wjj marker view (analog to
   `gen.merge.*`) — drift becomes visible, never hidden.

## 6. Risks / non-goals

- **Memory poisoning**: only validator-verified content becomes rules; LLM-suggested repairs are
  proposals, not facts (consistent with the generator DOC-guard: LLM output never enters code).
- **Privacy/whitebox**: memory stays local; "local open models for verification" is the stated
  2026 direction and our constraint anyway.
- Non-goal: replacing the quest log — the log stays, the graph is the *indexed, queryable* view.
- Non-goal: online learning during a quest in phase 1; memory updates happen between quests.

## 7. Cross-references

- `docs/concepts/harness.md` (quest model, tools, trace)
- wjj `docs/concepts/generator-as-model.md` §6.2–6.4 (phase-1 merge + phase-2 agent for OPEN conflicts)
- wjj `docs/concepts/kg-projection.md` — the projection view over the same graph kernel (§4 interface)
- jc `docs/concepts/shacl-validation-layer.md` (validator layer that gates rule promotion)
- jc `docs/concepts/quasi-kernel-stabilization.md` (deterministic anchors vs. learned similarity)

## 8. Open questions

- LPG in-memory + JSON persistence vs. RDF export for the memory graph?
- Similarity metric for conflicts: structural (signature keys) first, embeddings later?
- Retention/pruning policy for old quests (cf. BAK stands pruning, sidecar pruning)?

## 9. References (research, 2025–2026)

Agent memory as graph / harness engineering:
- "Graph-based Agent Memory: Taxonomy, Techniques, and Applications" — https://arxiv.org/abs/2602.05665
- "Externalization in LLM Agents: A Unified Review of Memory, Skills, Protocols and Harness Engineering" — https://arxiv.org/abs/2604.08224
- MRAgent, "Memory is Reconstructed, Not Retrieved" — https://arxiv.org/abs/2606.06036
- "From Experience to Strategy: Trainable Graph Memory" — https://arxiv.org/abs/2511.07800
- ICLR 2026 Workshop on Memory for LLM-Based Agentic Systems (MemAgents) — https://iclr.cc/virtual/2026/workshop/10000792
- AgentMemBench (long-term memory benchmark) — https://arxiv.org/abs/2608.00009
- "Governed Shared Memory for Multi-Agent LLM Systems" — https://arxiv.org/abs/2606.24535
- Two-layer pattern: persistent memory + derived context (Oracle dev blog) — https://blogs.oracle.com/developers/persistent-memory-and-derived-context-a-two-layer-pattern-for-agents
- Literature analysis of the whole harness design incl. the memory/projection split (§8 of the analysis: no contradiction, design lead) with full bibliography: `harness.md` §19 "Research anchors"

Identity drift, staleness, belief revision:
- STALE benchmark: "Can LLM Agents Know When Their Memories Are No Longer Valid?" — https://arxiv.org/abs/2605.06527
- CertMem: reliable long-term memory via certain answers — https://arxiv.org/abs/2612.24625
- Kumiho: "Graph-Native Cognitive Memory for AI Agents — Formal Belief Revision (AGM) Semantics for Versioned Memory Architectures" — https://arxiv.org/abs/2603.17244 (blog: https://ranjankumar.in/why-agent-memory-needs-a-graph-lessons-from-the-kumiho-architecture)
- "Newer Is Not Truer" (why timestamp-based conflict resolution fails) — https://lifeofresearch.com/articles/35/files/35/newer-is-not-truer.pdf
- "Agent Memory Is a Cache Coherence Problem" — https://dev.to/harrisonsec/agent-memory-is-a-cache-coherence-problem-4jmk
- "Agent Memory Drift: Why Reconciliation Is the Loop You're Missing" — https://tianpan.co/blog/2026/04/27/agent-memory-reconciliation-drift-loop
- MELD: protocol for merging knowledge across distributed agentic memories — https://arxiv.org/abs/2608.16357
