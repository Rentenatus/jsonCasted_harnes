/* <copyright>
 * Copyright (C) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness;

import de.jare.harness.impl.DefaultCalculatorFactory;
import de.jare.harness.impl.ModelProvider;
import de.jare.harness.main.actions.LoopSplit;
import de.jare.harness.main.calculator.MergeApplyCalculator;
import de.jare.harness.main.calculator.MergeDecideCalculator;
import de.jare.harness.main.calculator.MergeDiagnoseCalculator;
import de.jare.harness.main.calculator.MergeFallbackCalculator;
import de.jare.harness.main.calculator.MergeSupport;
import de.jare.harness.main.calculator.MergeVerifyCalculator;
import de.jare.harness.memory.WorkCache;
import de.jare.harness.merge.HarnessMergeAgent;
import de.jare.harness.model.HarnessModel;
import de.jare.harness.model.Modelclass;
import de.jare.javaparser.lite.JavaLiteParserService;
import de.jare.javaparser.lite.merge.LiteDiagnostics;
import de.jare.jsoncasted.gen.engine.MergeAgentRequest;
import de.jare.jsoncasted.gen.engine.GenException;
import de.jare.javaparser.lite.merge.MergeConflict;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.testng.Assert.*;
import org.testng.annotations.Test;

/**
 * Tests of the merge loop (wjj generator-as-model.md §6.4 e/f): the harness-model.json carries the
 * loops {@code merge}/{@code merge_card} with the MERGE_* kinds, the calculators diagnose/decide/
 * apply/verify/fallback work on the {@code merge.*} WorkCache payload, and the
 * {@link HarnessMergeAgent} transports a jc {@link MergeAgentRequest} into a loop run and reads back
 * {@code merge.result}. No live Ollama - canned providers only.
 *
 * @author Janusch Rentenatus
 */
public class MergeLoopNGTest {

    private static final String BASE = """
            package de.jare.demo;
            public class Calc {
                public int basis() {
                    return 1;
                }
            }
            """;

    private static final String OURS = """
            package de.jare.demo;
            public class Calc {
                public int basis() {
                    return 99;
                }
            }
            """;

    private static final String THEIRS = """
            package de.jare.demo;
            public class Calc {
                public int basis() {
                    return 7; // user edit
                }
            }
            """;

    private static HarnessModel modelWithMergeQuests() {
        HarnessModel model = new HarnessModel().name("merge-test").abortLimits(50, 5, 3, 10);
        for (String k : new String[]{"MERGE_DIAGNOSE", "MERGE_DECIDE", "MERGE_APPLY", "MERGE_VERIFY",
                "MERGE_FALLBACK", "MERGE_TRIAGE", "MERGE_REPAIR", "ABORT", "CLOSE", "SPLIT", "WORK", "SUMMARIZE"}) {
            model.addKinddef(k);
            model.addQuest(new de.jare.harness.model.Quest(Kind.valueOf(k))
                    .addSlot(new de.jare.harness.model.Slot(k.toLowerCase() + ".base")
                            .calculator(de.jare.harness.model.CalculatorNode.atomic(
                                    de.jare.harness.model.CalculatorNode.IMPL_DETERMINISTIC))));
        }
        model.addModelclass(new Modelclass("ollama", "llama2:13b", "scoring", 13, 0.6, false));
        model.addModelclass(new Modelclass("ollama", "nemotron3:33b", "investigation", 33, 1.5, true));
        return model;
    }

    private static CalcContext ctxFor(HarnessModel model, DefaultCalculatorFactory factory, WorkCache cache,
                                     Kind kind, String prompt) {
        HarnessInstance instance = new HarnessInstance(model.getName(), model.getVersion());
        TaskData root = instance.newRootTask(instance.nextTaskId(), "MERGE_FILE", prompt);
        instance.setRoot(root);
        HarnessEngine engine = new HarnessEngine(model, instance, factory);
        engine.setWorkCache(cache);
        de.jare.harness.model.CalculatorNode node = de.jare.harness.model.CalculatorNode.atomic(
                de.jare.harness.model.CalculatorNode.IMPL_DETERMINISTIC);
        CalcContext ctx = new CalcContext(engine, instance, model, root, kind, kind.name().toLowerCase() + ".base",
                node, engine.getLimits(), List.of("AUFTRAG:inline:task\n" + prompt));
        ctx.setWorkCache(cache);
        return ctx;
    }

    private static WorkCache payloadCache() {
        WorkCache cache = new WorkCache();
        cache.put(MergeSupport.K_REL, "de/jare/demo/Calc.java");
        cache.put(MergeSupport.K_BASE, BASE);
        cache.put(MergeSupport.K_OURS, OURS);
        cache.put(MergeSupport.K_THEIRS, THEIRS);
        cache.put(MergeSupport.K_MERGED, THEIRS); // deterministic phase-1 result (KEEP_USER)
        cache.put(MergeSupport.K_CONFLICTS, MergeSupport.conflictsToJson(List.of(
                new MergeConflict("Calc.M:basis()", MergeConflict.Rule.BOTH_CHANGED,
                        MergeConflict.Resolution.OPEN, "gen and user changed the body"))));
        cache.put(MergeSupport.K_CRASH, "[]");
        cache.put(MergeSupport.K_NOTE, "");
        return cache;
    }

    @Test
    public void defaultModelCarriesMergeLoopAndKinds() {
        HarnessModel model = HarnessService.defaultModel();
        assertNotNull(model.getLoop("merge"), "loop merge must exist in the default asset");
        assertNotNull(model.getLoop("merge_card"), "loop merge_card must exist in the default asset");
        for (String k : new String[]{"MERGE_DIAGNOSE", "MERGE_DECIDE", "MERGE_APPLY", "MERGE_VERIFY",
                "MERGE_FALLBACK"}) {
            assertTrue(model.isKnownKind(k), "kinddef missing: " + k);
            assertNotNull(model.questFor(Kind.valueOf(k)), "quest missing for kind " + k);
        }
        List<String> ids = new java.util.ArrayList<>();
        for (var item : model.getLoop("merge").getItems()) {
            ids.add(item.getId() + ":" + item.getKind().name() + ":" + item.getTrigger());
        }
        assertTrue(ids.contains("diagnose:MERGE_DIAGNOSE:EXECUTE"), ids.toString());
        assertTrue(ids.contains("apply:MERGE_APPLY:EXECUTE"), ids.toString());
        assertTrue(ids.contains("verify:MERGE_VERIFY:EXECUTE"), ids.toString());
        assertTrue(ids.contains("err:MERGE_FALLBACK:CATCH"), ids.toString());
        assertTrue(model.getLoop("merge_card").getItems().stream()
                .anyMatch(i -> "decide".equals(i.getId()) && "MERGE_DECIDE".equals(i.getKind().name())));
    }

    @Test
    public void supportRoundtripAndMemberSnippet() {
        var conflicts = MergeSupport.parseConflicts(MergeSupport.conflictsToJson(List.of(
                new MergeConflict("Calc.M:basis()", MergeConflict.Rule.BOTH_CHANGED,
                        MergeConflict.Resolution.OPEN, "d"))));
        assertEquals(conflicts.size(), 1);
        assertEquals(conflicts.get(0).memberKey(), "Calc.M:basis()");
        assertEquals(conflicts.get(0).rule(), "BOTH_CHANGED");
        var unit = JavaLiteParserService.parse(THEIRS);
        String snippet = MergeSupport.memberSnippet(unit, THEIRS, "Calc.M:basis()");
        assertTrue(snippet.contains("return 7"), snippet);
        // KEEP_OURS replacement grafts the generated member
        var ours = JavaLiteParserService.parse(OURS);
        var merged = JavaLiteParserService.parse(THEIRS);
        Object node = MergeSupport.findMember(ours, "Calc.M:basis()");
        assertNotNull(node);
        assertTrue(MergeSupport.replaceMember(merged, "Calc.M:basis()", node));
        String printed = de.jare.javaparser.lite.JavaLitePrinter.print(merged);
        assertTrue(printed.contains("return 99"), printed);
        // COMBINE snippet parses as a wrapped member
        Object combined = MergeSupport.parseMemberSnippet("public int basis() {\n    return 42;\n}");
        assertNotNull(combined);
        assertTrue(MergeSupport.replaceMember(merged, "Calc.M:basis()", combined));
        assertTrue(de.jare.javaparser.lite.JavaLitePrinter.print(merged).contains("return 42"));
    }

    @Test
    public void diagnoseBuildsCardsAndSteersPerCardSubloop() {
        HarnessModel model = modelWithMergeQuests();
        WorkCache cache = payloadCache();
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DIAGNOSE"), "merge de/jare/demo/Calc.java");
        CalcResult r = new MergeDiagnoseCalculator(ctx.kind()).calculate(ctx);
        assertEquals(r.getDecision(), "diagnosed");
        assertEquals(cache.get(MergeSupport.K_CARD_COUNT), "1");
        String card = cache.get(MergeSupport.K_CARD + "0");
        assertTrue(card.contains("member: Calc.M:basis()"), card);
        assertTrue(card.contains("return 7"), "card carries the theirs snippet: " + card);
        assertTrue(card.contains("return 99"), "card carries the ours snippet: " + card);
        assertTrue(card.contains("return 1"), "card carries the base snippet: " + card);
        // the sig-only variant carries no bodies
        String hdr = cache.get(MergeSupport.K_CARDHDR + "0");
        assertTrue(hdr.contains("member: Calc.M:basis()"), hdr);
        assertFalse(hdr.contains("return 7"), "sig variant omits bodies: " + hdr);
        assertFalse(r.getLoopAction() instanceof LoopSplit, "diagnose no longer splits - triage does");
        // triage (canned: full context) steers the split
        Modelclass mc = model.modelclass("scoring");
        ModelProvider canned = new ModelProvider() {
            @Override public Modelclass modelclass() { return mc; }
            @Override public boolean isAvailable() { return true; }
            @Override public String complete(List<String> segments) {
                assertTrue(String.join("\n", segments).contains("DATA:merge.outline.ours"), "triage sees outlines");
                return "{\"status\":\"DONE\",\"payload\":{\"cards\":[{\"index\":0,\"context\":\"full\"}]}}";
            }
        };
        CalcResult t = new de.jare.harness.main.calculator.MergeTriageCalculator(ctx.kind(), mc, canned,
                "triage-prompt", null).calculate(ctx);
        assertTrue(t.getLoopAction() instanceof LoopSplit, "triage steers the split");
        LoopSplit split = (LoopSplit) t.getLoopAction();
        assertEquals(split.loopId(), MergeSupport.LOOP_MERGE_CARD, "pro-conflict subloop per card");
        assertEquals(split.prompts().size(), 1);
        assertTrue(split.prompts().get(0).contains("return 7"), "full context chosen -> full card: " + split.prompts().get(0));
    }

    @Test
    public void decideParsesStrictJsonDecisionIntoCache() {
        HarnessModel model = modelWithMergeQuests();
        WorkCache cache = payloadCache();
        String card = "CARD 1/1\nfile: de/jare/demo/Calc.java\nmember: Calc.M:basis()\nrule: BOTH_CHANGED\ncrash: false\n";
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DECIDE"), card);
        Modelclass mc = model.modelclass("investigation");
        AtomicInteger calls = new AtomicInteger();
        ModelProvider canned = new ModelProvider() {
            @Override public Modelclass modelclass() { return mc; }
            @Override public boolean isAvailable() { return true; }
            @Override public String complete(List<String> segments) {
                calls.incrementAndGet();
                return "{\"status\":\"DONE\",\"decision\":\"decided\",\"score\":90,\"payload\":{\"memberKey\":\"Calc.M:basis()\","
                        + "\"resolution\":\"KEEP_OURS\",\"reason\":\"gen is newer\"}}";
            }
        };
        MergeDecideCalculator calc = new MergeDecideCalculator(ctx.kind(), mc, canned,
                "decide", null);
        CalcResult r = calc.calculate(ctx);
        assertEquals(r.getDecision(), "decided");
        assertEquals(calls.get(), 1);
        String d = cache.get(MergeSupport.K_DECISION + "Calc.M:basis()");
        assertNotNull(d);
        assertTrue(d.contains("KEEP_OURS"), d);

        // invalid resolution -> SCHEMA_VIOLATION (CATCH/fallback path)
        ModelProvider bad = new ModelProvider() {
            @Override public Modelclass modelclass() { return mc; }
            @Override public boolean isAvailable() { return true; }
            @Override public String complete(List<String> segments) {
                return "{\"status\":\"DONE\",\"payload\":{\"memberKey\":\"Calc.M:basis()\",\"resolution\":\"MAYBE\"}}";
            }
        };
        MergeDecideCalculator badCalc = new MergeDecideCalculator(ctx.kind(), mc, bad, "decide", null);
        assertThrows(HarnessException.class, () -> badCalc.calculate(ctx));
    }

    @Test
    public void applyGraftsDecisionsAndVerifyChecksResult() {
        HarnessModel model = modelWithMergeQuests();
        WorkCache cache = payloadCache();
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_APPLY"), "merge");
        // decision: KEEP_OURS for the conflicted member
        cache.put(MergeSupport.K_DECISION + "Calc.M:basis()",
                "{\"memberKey\":\"Calc.M:basis()\",\"resolution\":\"KEEP_OURS\"}");
        CalcResult applied = new MergeApplyCalculator(ctx.kind()).calculate(ctx);
        assertEquals(applied.getDecision(), "applied");
        String result = cache.get(MergeSupport.K_RESULT);
        assertNotNull(result);
        assertTrue(result.contains("return 99"), "KEEP_OURS grafted the generated body: " + result);
        assertFalse(LiteDiagnostics.hasUnitErrors(JavaLiteParserService.parse(result)));
        CalcResult verified = new MergeVerifyCalculator(ctx.kind()).calculate(ctx);
        assertEquals(verified.getDecision(), "verified");

        // verify rejects an unparseable result (DOMAIN -> CATCH/fallback)
        cache.put(MergeSupport.K_RESULT, "class {");
        assertThrows(HarnessException.class, () -> new MergeVerifyCalculator(ctx.kind()).calculate(ctx));
    }

    @Test
    public void fallbackWritesCardDefaultInCardLoopAndDeterministicResultInMergeLoop() {
        HarnessModel model = modelWithMergeQuests();
        WorkCache cache = payloadCache();
        CalcContext cardCtx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_FALLBACK"), "CARD 1/1\nmember: Calc.M:basis()\nrule: BOTH_CHANGED\n");
        cardCtx.setLoopContext(MergeSupport.LOOP_MERGE_CARD, "err", "CATCH");
        CalcResult r = new MergeFallbackCalculator(cardCtx.kind()).calculate(cardCtx);
        assertEquals(r.getDecision(), "card-default");
        assertTrue(cache.get(MergeSupport.K_DECISION + "Calc.M:basis()").contains("KEEP_THEIRS"));

        CalcContext fileCtx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_FALLBACK"), "merge");
        fileCtx.setLoopContext(MergeSupport.LOOP_MERGE, "err", "CATCH");
        new MergeFallbackCalculator(fileCtx.kind()).calculate(fileCtx);
        assertEquals(cache.get(MergeSupport.K_RESULT), THEIRS, "fallback = deterministic KEEP_USER result");
        assertEquals(cache.get(MergeSupport.K_FALLBACK), "true");
    }

    // ---- signature change of calculate(int) -> calculate(int, boolean) by the generator ----

    private static final String M_BASE = """
            package demo;
            public class M {
                public int calculate(int x) { return basisCalc(x, true); }
                public int basisCalc(int x, boolean neg) { return neg ? -x : x; }
            }
            """;

    /** gen changes the signature of calculate. */
    private static final String M_OURS = """
            package demo;
            public class M {
                public int calculate(int x, boolean neg) { return basisCalc(x, neg); }
                public int basisCalc(int x, boolean neg) { return neg ? -x : x; }
            }
            """;

    /** user did NOT touch calculate, only added a caller of the old signature. */
    private static final String M_THEIRS_UNTOUCHED = """
            package demo;
            public class M {
                public int calculate(int x) { return basisCalc(x, true); }
                public int basisCalc(int x, boolean neg) { return neg ? -x : x; }
                public int twice(int x) { return calculate(x) * 2; }
            }
            """;

    /** user edited the body of calculate(int) - the signature change becomes a real conflict. */
    private static final String M_THEIRS_EDITED = """
            package demo;
            public class M {
                public int calculate(int x) { return basisCalc(x, true) + 1; } // user tweak
                public int basisCalc(int x, boolean neg) { return neg ? -x : x; }
            }
            """;

    /** Runs the phase-1 merge like the jc MergeEngine does and builds the merge.* payload. */
    private static WorkCache payloadFor(String base, String ours, String theirs) {
        var b = de.jare.javaparser.lite.JavaLiteParserService.parse(base);
        var o = de.jare.javaparser.lite.JavaLiteParserService.parse(ours);
        var t = de.jare.javaparser.lite.JavaLiteParserService.parse(theirs);
        var r = de.jare.javaparser.lite.merge.LiteThreeWayMerger.merge(b, o, t);
        java.util.List<MergeConflict> open = new java.util.ArrayList<>();
        for (MergeConflict c : r.getConflicts()) {
            if (c.getRule() != MergeConflict.Rule.CRASH_REGION) {
                open.add(c.asOpen());   // what MergeEngine does with agentMerge=true
            }
        }
        String merged = de.jare.javaparser.lite.JavaLitePrinter.print(r.getMerged());
        WorkCache cache = new WorkCache();
        cache.put(MergeSupport.K_REL, "demo/M.java");
        cache.put(MergeSupport.K_BASE, base);
        cache.put(MergeSupport.K_OURS, ours);
        cache.put(MergeSupport.K_THEIRS, theirs);
        cache.put(MergeSupport.K_MERGED, merged);
        cache.put(MergeSupport.K_CONFLICTS, MergeSupport.conflictsToJson(open));
        cache.put(MergeSupport.K_CRASH, "[]");
        cache.put(MergeSupport.K_NOTE, "");
        return cache;
    }

    @Test
    public void signatureChangeUserUntouched_noConflictAgentNotCalled() {
        HarnessModel model = modelWithMergeQuests();
        WorkCache cache = payloadFor(M_BASE, M_OURS, M_THEIRS_UNTOUCHED);
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DIAGNOSE"), "merge demo/M.java");
        CalcResult r = new MergeDiagnoseCalculator(ctx.kind()).calculate(ctx);
        assertEquals(cache.get(MergeSupport.K_CARD_COUNT), "0", "no OPEN conflicts -> no cards");
        assertFalse(r.getLoopAction() instanceof LoopSplit, "diagnose never splits");
        Modelclass mc0 = model.modelclass("scoring");
        AtomicInteger triageCalls = new AtomicInteger();
        ModelProvider never = new ModelProvider() {
            @Override public Modelclass modelclass() { return mc0; }
            @Override public boolean isAvailable() { return true; }
            @Override public String complete(List<String> segments) { triageCalls.incrementAndGet(); return "{}"; }
        };
        CalcResult t0 = new de.jare.harness.main.calculator.MergeTriageCalculator(ctx.kind(), mc0, never,
                "triage", null).calculate(ctx);
        assertFalse(t0.getLoopAction() instanceof LoopSplit, "no conflicts -> no split -> merge_card (and its AI) never runs");
        assertEquals(triageCalls.get(), 0, "triage makes no model call without conflicts");
        // deterministic result: old calculate removed, new signature inserted, twice() kept
        String merged = cache.get(MergeSupport.K_MERGED);
        assertTrue(merged.contains("calculate(int x, boolean neg)"), merged);
        assertTrue(merged.contains("twice(int x)"), merged);
        assertFalse(merged.contains("calculate(int x) {"), merged);
    }

    @Test
    public void signatureChangeUserEdited_conflictCardThenAiKeepTheirs() {
        HarnessModel model = modelWithMergeQuests();
        WorkCache cache = payloadFor(M_BASE, M_OURS, M_THEIRS_EDITED);
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DIAGNOSE"), "merge demo/M.java");
        CalcResult r = new MergeDiagnoseCalculator(ctx.kind()).calculate(ctx);
        assertEquals(cache.get(MergeSupport.K_CARD_COUNT), "1");
        assertFalse(r.getLoopAction() instanceof LoopSplit, "diagnose does not split - triage does");
        String card = cache.get(MergeSupport.K_CARD + "0");
        assertTrue(card.contains("rule: REMOVED_BY_GEN_USER_CHANGED"), card);
        assertTrue(card.contains("member: ") && card.contains("calculate(int,)"), card);
        assertTrue(card.contains("basisCalc(x, true) + 1"), "theirs snippet carries the user edit: " + card);
        // the card shows that ours no longer has this member (empty OURS section)
        int oursIdx = card.indexOf("--- OURS member");
        int theirsIdx = card.indexOf("--- THEIRS member");
        assertTrue(oursIdx >= 0 && theirsIdx > oursIdx);
        assertEquals(card.substring(oursIdx + "--- OURS member (generated) ---".length(), theirsIdx).trim(), "",
                "OURS has no such member (signature changed): " + card);

        // the AI decision (canned) - KEEP_THEIRS keeps the user's old-signature method
        String aiAnswer = "{\"status\":\"DONE\",\"decision\":\"decided\",\"score\":95,"
                + "\"payload\":{\"memberKey\":\"T:class:M.M:calculate(int,)\",\"resolution\":\"KEEP_THEIRS\","
                + "\"reason\":\"user tweak must survive alongside the new signature\"}}";
        Modelclass mc = model.modelclass("investigation");
        ModelProvider canned = new ModelProvider() {
            @Override public Modelclass modelclass() { return mc; }
            @Override public boolean isAvailable() { return true; }
            @Override public String complete(List<String> segments) {
                // prove what the model actually saw: system prompt + the card as user message
                assertTrue(segments.get(0).startsWith("SYSTEM:merge.decide"), segments.get(0));
                assertTrue(segments.get(0).contains("COMBINE"), "decider prompt explains COMBINE");
                assertTrue(String.join("\n", segments).contains("basisCalc(x, true) + 1"), "card reached the model");
                return aiAnswer;
            }
        };
        CalcContext cardCtx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DECIDE"), card);
        CalcResult dec = new MergeDecideCalculator(cardCtx.kind(), mc, canned, "decide-prompt: resolutions KEEP_THEIRS KEEP_OURS COMBINE", null)
                .calculate(cardCtx);
        assertEquals(dec.getDecision(), "decided");
        // check the AI output that landed in the cache
        String decision = cache.get(MergeSupport.K_DECISION + "T:class:M.M:calculate(int,)");
        assertNotNull(decision);
        assertTrue(decision.contains("KEEP_THEIRS"), decision);
        assertTrue(decision.contains("user tweak must survive"), decision);

        // apply: KEEP_THEIRS leaves the user member; the new signature was inserted by phase 1
        new MergeApplyCalculator(ctx.kind()).calculate(ctx);
        String result = cache.get(MergeSupport.K_RESULT);
        assertTrue(result.contains("basisCalc(x, true) + 1"), result);
        assertTrue(result.contains("calculate(int x, boolean neg)"), result);
        assertFalse(LiteDiagnostics.hasUnitErrors(
                JavaLiteParserService.parse(result)));
        assertEquals(new MergeVerifyCalculator(ctx.kind()).calculate(ctx).getDecision(), "verified");
    }

    @Test
    public void bothChangedCombineGraftsExactlyTheAiMergedText() {
        HarnessModel model = modelWithMergeQuests();
        // same signature, both sides changed the body -> BOTH_CHANGED
        WorkCache cache = payloadFor(BASE, OURS, THEIRS);
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DIAGNOSE"), "merge de/jare/demo/Calc.java");
        new MergeDiagnoseCalculator(ctx.kind()).calculate(ctx);
        String card = cache.get(MergeSupport.K_CARD + "0");
        assertTrue(card.contains("rule: BOTH_CHANGED"), card);

        String aiMergedText = "public int basis() {\n    return 42; // combined\n}";
        String aiAnswer = "{\"status\":\"DONE\",\"decision\":\"decided\",\"score\":88,"
                + "\"payload\":{\"memberKey\":\"Calc.M:basis()\",\"resolution\":\"COMBINE\","
                + "\"mergedText\":\"" + aiMergedText.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")
                + "\",\"reason\":\"combined\"}}";
        Modelclass mc = model.modelclass("investigation");
        ModelProvider canned = new ModelProvider() {
            @Override public Modelclass modelclass() { return mc; }
            @Override public boolean isAvailable() { return true; }
            @Override public String complete(List<String> segments) { return aiAnswer; }
        };
        CalcContext cardCtx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DECIDE"), card);
        new MergeDecideCalculator(cardCtx.kind(), mc, canned, "decide-prompt: resolutions KEEP_THEIRS KEEP_OURS COMBINE", null).calculate(cardCtx);

        // the AI output in the cache carries exactly the COMBINE resolution + mergedText
        String decision = cache.get(MergeSupport.K_DECISION + "Calc.M:basis()");
        assertTrue(decision.contains("COMBINE"), decision);
        assertTrue(decision.contains("return 42"), decision);

        // apply grafts the AI's mergedText as the member body
        new MergeApplyCalculator(ctx.kind()).calculate(ctx);
        String result = cache.get(MergeSupport.K_RESULT);
        assertTrue(result.contains("return 42"), "COMBINE text grafted: " + result);
        assertTrue(result.contains("combined"), result);
        assertFalse(result.contains("return 99"), result);
        assertFalse(result.contains("return 7"), result);
        assertEquals(new MergeVerifyCalculator(ctx.kind()).calculate(ctx).getDecision(), "verified");
    }

    // ---- full-class context (outlines) + repair pass for signature changes ----

    @Test
    public void diagnoseAddsOutlinesSignatureChangesAndRepairFlag() {
        HarnessModel model = modelWithMergeQuests();
        // signature change calculate(int) -> calculate(int, boolean): needsRepair=true
        WorkCache cache = payloadFor(M_BASE, M_OURS, M_THEIRS_UNTOUCHED);
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DIAGNOSE"), "merge demo/M.java");
        new MergeDiagnoseCalculator(ctx.kind()).calculate(ctx);
        String outlineOurs = cache.get(MergeSupport.K_OUTLINE_OURS);
        assertNotNull(outlineOurs);
        assertTrue(outlineOurs.contains("M:calculate(int,boolean,)"), outlineOurs);
        assertTrue(outlineOurs.contains("basisCalc"), outlineOurs);
        assertFalse(outlineOurs.contains("return neg"), "outline is signatures-only, no bodies: " + outlineOurs);
        assertTrue(outlineOurs.contains("int,boolean"), outlineOurs);
        String sigChanges = cache.get(MergeSupport.K_SIG_CHANGES);
        assertTrue(sigChanges.contains("T:class:M.calculate"), sigChanges);
        assertTrue(sigChanges.contains("base=") && sigChanges.contains("ours="), sigChanges);
        assertEquals(cache.get(MergeSupport.K_NEEDS_REPAIR), "true");

        // no signature change (Calc example): needsRepair=false
        WorkCache cache2 = payloadFor(BASE, OURS, THEIRS);
        CalcContext ctx2 = ctxFor(model, new DefaultCalculatorFactory(model), cache2,
                Kind.valueOf("MERGE_DIAGNOSE"), "merge Calc.java");
        new MergeDiagnoseCalculator(ctx2.kind()).calculate(ctx2);
        assertEquals(cache2.get(MergeSupport.K_NEEDS_REPAIR), "false");
        assertEquals(cache2.get(MergeSupport.K_SIG_CHANGES), "[]");
    }

    @Test
    public void decideSeesOutlineDataSegmentsAndCard() {
        HarnessModel model = modelWithMergeQuests();
        WorkCache cache = payloadFor(M_BASE, M_OURS, M_THEIRS_EDITED);
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DIAGNOSE"), "merge demo/M.java");
        new MergeDiagnoseCalculator(ctx.kind()).calculate(ctx);
        String card = cache.get(MergeSupport.K_CARD + "0");

        Modelclass mc = model.modelclass("investigation");
        List<String> seenSegments = new ArrayList<>();
        ModelProvider canned = new ModelProvider() {
            @Override public Modelclass modelclass() { return mc; }
            @Override public boolean isAvailable() { return true; }
            @Override public String complete(List<String> segments) {
                seenSegments.addAll(segments);
                return "{\"status\":\"DONE\",\"payload\":{\"memberKey\":\"T:class:M.M:calculate(int,)\",\"resolution\":\"KEEP_THEIRS\",\"reason\":\"r\"}}";
            }
        };
        CalcContext cardCtx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DECIDE"), card);
        new MergeDecideCalculator(cardCtx.kind(), mc, canned,
                "decide: KEEP_THEIRS KEEP_OURS COMBINE", null).calculate(cardCtx);
        String all = String.join("\n", seenSegments);
        assertTrue(seenSegments.get(0).startsWith("SYSTEM:merge.decide"));
        assertTrue(all.contains("DATA:merge.outline.ours"), "ours outline sent as DATA segment");
        assertTrue(all.contains("DATA:merge.outline.theirs"), "theirs outline sent as DATA segment");
        assertTrue(all.contains("M:calculate(int,boolean,)"), "full Soll class visible to the AI");
        assertTrue(all.contains("basisCalc(x, true) + 1"), "the conflict card body is in the prompt");
    }

    @Test
    public void repairRewritesCallSiteOfChangedSignature() {
        HarnessModel model = modelWithMergeQuests();
        WorkCache cache = payloadFor(M_BASE, M_OURS, M_THEIRS_UNTOUCHED); // needsRepair=true, no conflicts
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DIAGNOSE"), "merge demo/M.java");
        new MergeDiagnoseCalculator(ctx.kind()).calculate(ctx);
        assertEquals(cache.get(MergeSupport.K_CARD_COUNT), "0");
        new MergeApplyCalculator(ctx.kind()).calculate(ctx);   // no decisions -> result = mergedSoFar
        String before = cache.get(MergeSupport.K_RESULT);
        assertTrue(before.contains("return calculate(x) * 2"), before);   // dangling old-signature call

        Modelclass mc = model.modelclass("investigation");
        AtomicInteger repairCalls = new AtomicInteger();
        ModelProvider canned = new ModelProvider() {
            @Override public Modelclass modelclass() { return mc; }
            @Override public boolean isAvailable() { return true; }
            @Override public String complete(List<String> segments) {
                repairCalls.incrementAndGet();
                String all = String.join("\n", segments);
                assertTrue(all.contains("DATA:merge.signatureChanges"), "repair sees the changed signatures");
                assertTrue(all.contains("AUFTRAG:merge.result"), "repair sees the merged file");
                return "{\"status\":\"DONE\",\"decision\":\"repaired\",\"score\":92,"
                        + "\"payload\":{\"memberEdits\":[{\"memberKey\":\"T:class:M.M:twice(int,)\","
                        + "\"text\":\"public int twice(int x) { return calculate(x, true) * 2; }\"}],"
                        + "\"fullFile\":\"\",\"reason\":\"twice uses the new signature\"}}";
            }
        };
        CalcResult rep = new de.jare.harness.main.calculator.MergeRepairCalculator(
                ctx.kind(), mc, canned, "repair-prompt", null).calculate(ctx);
        assertEquals(rep.getDecision(), "repaired");
        assertEquals(repairCalls.get(), 1);
        String after = cache.get(MergeSupport.K_RESULT);
        assertTrue(after.contains("return calculate(x, true) * 2"), after);
        assertFalse(after.contains("return calculate(x) * 2"), after);
        assertEquals(cache.get(MergeSupport.K_REPAIRED), "1");
        assertEquals(new MergeVerifyCalculator(ctx.kind()).calculate(ctx).getDecision(), "verified");
    }

    @Test
    public void repairSkippedWithoutSignatureChanges() {
        HarnessModel model = modelWithMergeQuests();
        WorkCache cache = payloadFor(BASE, OURS, THEIRS);   // needsRepair=false
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DIAGNOSE"), "merge Calc.java");
        new MergeDiagnoseCalculator(ctx.kind()).calculate(ctx);
        new MergeApplyCalculator(ctx.kind()).calculate(ctx);
        Modelclass mc = model.modelclass("investigation");
        AtomicInteger repairCalls = new AtomicInteger();
        ModelProvider canned = new ModelProvider() {
            @Override public Modelclass modelclass() { return mc; }
            @Override public boolean isAvailable() { return true; }
            @Override public String complete(List<String> segments) {
                repairCalls.incrementAndGet();
                return "{}";
            }
        };
        CalcResult rep = new de.jare.harness.main.calculator.MergeRepairCalculator(
                ctx.kind(), mc, canned, "repair-prompt", null).calculate(ctx);
        assertEquals(rep.getDecision(), "skipped");
        assertEquals(repairCalls.get(), 0, "no signature changes -> no AI repair call");
    }

    // ---- triage: the LLM decides per card whether bodies are needed ----

    private static final String TWO_BASE = """
            package demo;
            public class Calc {
                public int basis() { return 1; }
                public int premium() { return 10; }
            }
            """;
    private static final String TWO_OURS = """
            package demo;
            public class Calc {
                public int basis() { return 99; }
                public int premium() { return 20; }
            }
            """;
    private static final String TWO_THEIRS = """
            package demo;
            public class Calc {
                public int basis() { return 7; }
                public int premium() { return 11; }
            }
            """;

    @Test
    public void triageLlmChoosesSigVariantPerCard() {
        HarnessModel model = modelWithMergeQuests();
        WorkCache cache = payloadFor(TWO_BASE, TWO_OURS, TWO_THEIRS);   // two BOTH_CHANGED cards
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DIAGNOSE"), "merge demo/Calc.java");
        new MergeDiagnoseCalculator(ctx.kind()).calculate(ctx);
        assertEquals(cache.get(MergeSupport.K_CARD_COUNT), "2");

        Modelclass mc = model.modelclass("scoring");
        ModelProvider canned = new ModelProvider() {
            @Override public Modelclass modelclass() { return mc; }
            @Override public boolean isAvailable() { return true; }
            @Override public String complete(List<String> segments) {
                String all = String.join("\n", segments);
                assertTrue(all.contains("DATA:merge.outline.ours"), "triage prompt has the full-class outline");
                assertFalse(all.contains("return 99"), "triage sees headers only, no bodies: " + all);
                return "{\"status\":\"DONE\",\"payload\":{\"cards\":["
                        + "{\"index\":0,\"context\":\"sig\"},{\"index\":1,\"context\":\"full\"}]}}";
            }
        };
        CalcResult t = new de.jare.harness.main.calculator.MergeTriageCalculator(ctx.kind(), mc, canned,
                "triage-prompt", null).calculate(ctx);
        assertEquals(t.getDecision(), "triaged");
        assertEquals(t.getPayload().get("sigOnly"), "1");
        LoopSplit split = (LoopSplit) t.getLoopAction();
        assertEquals(split.prompts().size(), 2);
        assertTrue(split.prompts().get(0).contains("bodies omitted"), "card 0 = sig variant: " + split.prompts().get(0));
        assertTrue(split.prompts().get(1).contains("return 20"), "card 1 = full variant with bodies");
    }

    @Test
    public void triageModelFailureFallsBackToAllFullCards() {
        HarnessModel model = modelWithMergeQuests();
        WorkCache cache = payloadFor(TWO_BASE, TWO_OURS, TWO_THEIRS);
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache,
                Kind.valueOf("MERGE_DIAGNOSE"), "merge demo/Calc.java");
        new MergeDiagnoseCalculator(ctx.kind()).calculate(ctx);
        Modelclass mc = model.modelclass("scoring");
        ModelProvider broken = new ModelProvider() {
            @Override public Modelclass modelclass() { return mc; }
            @Override public boolean isAvailable() { return false; }
            @Override public String complete(List<String> segments) {
                throw new de.jare.harness.HarnessException(
                        de.jare.harness.HarnessException.Type.MODEL_UNAVAILABLE, "no ollama");
            }
        };
        CalcResult t = new de.jare.harness.main.calculator.MergeTriageCalculator(ctx.kind(), mc, broken,
                "triage-prompt", null).calculate(ctx);
        assertEquals(t.getDecision(), "triaged");
        assertEquals(t.getPayload().get("sigOnly"), "0", "failure -> safe default: all full");
        LoopSplit split = (LoopSplit) t.getLoopAction();
        assertTrue(split.prompts().get(0).contains("return 7"), "full card kept: " + split.prompts().get(0));
    }

    @Test
    public void mergeAgentTransportsRequestIntoLoopRunAndReadsResult() throws Exception {
        // project dir with a model whose merge.decide is deterministic (fallback) - no live Ollama
        Path tmp = Files.createTempDirectory("mergeagent");
        File projectDir = tmp.toFile();
        File woodDir = new File(projectDir, ".wood");
        assertTrue(woodDir.mkdirs());
        String asset;
        try (var in = HarnessService.class.getResourceAsStream("/harness/harness-model.json")) {
            assertNotNull(in, "bundled harness-model.json on the classpath");
            asset = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        asset = asset.replace("\"calculator\": \"merge.decide\"", "\"calculator\": \"merge.fallback\"");
        assertTrue(asset.contains("\"calculator\": \"merge.fallback\""), "decide slot switched to fallback");
        Files.writeString(new File(woodDir, "harness-model.json").toPath(), asset);

        HarnessMergeAgent agent = new HarnessMergeAgent(projectDir);
        MergeAgentRequest request = new MergeAgentRequest("de/jare/demo/Calc.java", BASE, OURS, THEIRS,
                THEIRS, List.of(new MergeConflict("Calc.M:basis()", MergeConflict.Rule.BOTH_CHANGED,
                        MergeConflict.Resolution.OPEN, "both changed")), java.util.Set.of(), "");
        String result = agent.resolveOpenConflicts(request);
        assertNotNull(result, "the merge loop must produce merge.result");
        // all cards fell back to KEEP_THEIRS -> result equals the deterministic merged text
        assertTrue(result.contains("return 7"), "fallback keeps the user version: " + result);
        assertFalse(LiteDiagnostics.hasUnitErrors(JavaLiteParserService.parse(result)));

        // empty request (no conflicts) -> agent not needed, but must not blow up
        MergeAgentRequest empty = new MergeAgentRequest("x/Y.java", null, OURS, THEIRS, THEIRS,
                List.of(), java.util.Set.of(), "");
        String r2 = agent.resolveOpenConflicts(empty);
        assertNotNull(r2);
    }
}
