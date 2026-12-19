# jsonCasted_harnes (WoodHarness)

WoodHarness is the host-agnostic agent/quest engine of the jsonCasted ecosystem: it runs
LLM-driven quest loops (kinds → quests → slots → calculators, loop actions, RAG, metrics)
against local models (Ollama) and persists the full trace as JSON.

Package root: `de.jare.harness` (sources in `src/`, tests in `test/`).

## Ecosystem layering

`jsonCasted` (base library) → `jsonCasted_edit` (editor framework) → **WoodHarness** (this project) → **WoodJsonJack** (Swing editor, consumes the harness via the `jsoncasted-harnes` artifact).

WoodHarness depends **only** on jsonCasted (incl. `de.jare.jsonpost`) — no Swing/AWT, no
`jsoncasted-edit` imports — and talks to its host exclusively through the SPI
`de.jare.harness.spi.HarnessHost` / `de.jare.harness.spi.HarnessView`.
Verify with: `grep -rln "javax.swing\|java.awt\|de.jare.jsoncasted.editor" src --include=*.java` → must be empty.

## Layout

- `src/de/jare/harness/` — engine core: `model/` (recipe blueprint: HarnessModel, Quest, Slot,
  CalculatorNode, Loop, ...), `memory/` (runtime truth), `main/` (engine loop, loop actions,
  named calculators + builders), `io/` (codecs), `prompts/`, `rag/`, `tools/`, `spi/` (host SPI)
- `assets/harness/harness-model.json` — the harness model/config (classpath resource
  `/harness/harness-model.json`; prompts live ONLY in this JSON)
- `test/` + `test_assets/harnes_testng.xml` — TestNG suite (`mvn test`)
- `docs/concepts/harness.md` — the concept (18 sections), `docs/working/` — design + progress docs

**Note:** WoodHarness is still **experimental and under active development** — expect breaking
changes in `assets/harness/harness-model.json` and the `de.jare.harness` API.

## Build

```
mvn install          # compiles src/, runs the TestNG suite, installs into ~/.m2
```

WoodJsonJack then picks it up via `de.jare.jsoncasted:jsoncasted-harnes:${jsoncasted.version}`.

---

## Support 🐾
If you like my projects, consider [supporting my work](https://github.com/sponsors/Rentenatus) (and feeding Mistral 🐱)!
