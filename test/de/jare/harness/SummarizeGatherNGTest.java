/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness;

import de.jare.harness.impl.DefaultCalculatorFactory;
import de.jare.harness.impl.ModelProvider;
import de.jare.harness.impl.deterministic.SummarizeQualifyCalculator;
import de.jare.harness.memory.WorkCache;
import de.jare.harness.model.CalculatorNode;
import de.jare.harness.model.HarnessModel;
import de.jare.harness.model.Modelclass;
import de.jare.harness.model.Quest;
import de.jare.harness.model.Slot;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * Tests of the split-off SUMMARIZE pair: {@code "gather.together"} (AI compose of the sub-answers
 * right after SPLIT, lands in workCache "summary") and {@code "summarize.qualify"} (deterministic
 * qualifier: caveat text from config only when the aggregate score is below {@code caveatBelow}).
 * No live Ollama - canned providers only.
 *
 * @author Janusch Rentenatus
 */
public class SummarizeGatherNGTest {

    private static HarnessModel modelWithAllQuests() {
        HarnessModel model = new HarnessModel().name("gather-test").abortLimits(50, 5, 3, 10);
        for (Kind kind : Kind.values()) {
            model.addQuest(new Quest(kind).addSlot(new Slot(kind.name().toLowerCase() + ".base")
                    .calculator(CalculatorNode.atomic(CalculatorNode.IMPL_DETERMINISTIC))));
        }
        model.addModelclass(new Modelclass("ollama", "glm-4.7-flash:latest", "plan", 30, 1.0, true));
        return model;
    }

    private static CalcContext ctxFor(HarnessModel model, DefaultCalculatorFactory factory, WorkCache cache,
                                      String calcName, Map<String, String> params, Kind kind, TaskData task) {
        HarnessInstance instance = new HarnessInstance(model.getName(), model.getVersion());
        instance.setRoot(task);
        HarnessEngine engine = new HarnessEngine(model, instance, factory);
        engine.setWorkCache(cache);
        CalculatorNode node = CalculatorNode.atomic(CalculatorNode.IMPL_AI).calculator(calcName).params(params);
        CalcContext ctx = new CalcContext(engine, instance, model, task, kind, kind.name().toLowerCase() + ".base",
                node, engine.getLimits(), List.of("AUFTRAG:inline:task\n" + task.getPrompt()));
        ctx.setWorkCache(cache);
        return ctx;
    }

    private static TaskData taskWithChildren(HarnessInstance instance, String... childAnswers) {
        TaskData root = instance.newRootTask(instance.nextTaskId(), "AskAi", "7.4+8.4 unf 5.02*4.001?");
        for (String a : childAnswers) {
            TaskData c = root.addSubtask(instance.nextTaskId(), "AskAi", "sub " + a);
            c.close(a);
        }
        return root;
    }

    private static DefaultCalculatorFactory fakeFactory(HarnessModel model, String answer, AtomicInteger calls) {
        DefaultCalculatorFactory factory = new DefaultCalculatorFactory(model);
        Modelclass mc = model.modelclass("plan");
        factory.registerProvider("ollama", new ModelProvider() {
            @Override public Modelclass modelclass() { return mc; }
            @Override public boolean isAvailable() { return true; }
            @Override public String complete(List<String> segments) {
                if (calls != null) {
                    calls.incrementAndGet();
                }
                return answer;
            }
        });
        return factory;
    }

    private static Map<String, String> qualifyParams() {
        return Map.of("caveatBelow", "100", "caveatText", "Nicht perfekt, aber das aktuelle Ergebnis ist: ");
    }

    @Test
    public void testQualifyPassthroughAtPerfectScore() {
        HarnessModel model = modelWithAllQuests();
        WorkCache cache = new WorkCache();
        cache.put("summary", "Die Summe ist 15.8 und das Produkt 20.08502.");
        HarnessInstance instance = new HarnessInstance(model.getName(), model.getVersion());
        TaskData root = taskWithChildren(instance, "15.8", "20.08502");
        root.close("");
        // aggregate score 100 -> no caveat
        root.appendCalcCall("evaluate.aggregate", Kind.EVALUATE, "evaluate.base",
                CalcResult.of(Kind.EVALUATE, "aggregated").score(100), List.of());
        root.setScore(100);
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache, "summarize.qualify",
                qualifyParams(), Kind.SUMMARIZE, root);
        CalcResult r = new SummarizeQualifyCalculator(Kind.SUMMARIZE, 100,
                "Nicht perfekt, aber das aktuelle Ergebnis ist: ").calculate(ctx);
        Assert.assertEquals(r.getDecision(), "passthrough");
        Assert.assertEquals(r.getPayload().get("summary"), "Die Summe ist 15.8 und das Produkt 20.08502.");
        Assert.assertEquals(cache.get("summary"), "Die Summe ist 15.8 und das Produkt 20.08502.");
    }

    @Test
    public void testQualifyAddsCaveatBelowThreshold() {
        HarnessModel model = modelWithAllQuests();
        WorkCache cache = new WorkCache();
        cache.put("summary", "15.8 | 20.02002");
        HarnessInstance instance = new HarnessInstance(model.getName(), model.getVersion());
        TaskData root = taskWithChildren(instance, "15.8", "20.02002");
        root.close("");
        root.appendCalcCall("evaluate.aggregate", Kind.EVALUATE, "evaluate.base",
                CalcResult.of(Kind.EVALUATE, "aggregated").score(40), List.of());
        root.setScore(40);
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache, "summarize.qualify",
                qualifyParams(), Kind.SUMMARIZE, root);
        CalcResult r = new SummarizeQualifyCalculator(Kind.SUMMARIZE, 100,
                "Nicht perfekt, aber das aktuelle Ergebnis ist: ").calculate(ctx);
        Assert.assertEquals(r.getDecision(), "qualified");
        Assert.assertEquals(r.getPayload().get("summary"),
                "Nicht perfekt, aber das aktuelle Ergebnis ist: 15.8 | 20.02002");
        Assert.assertEquals(cache.get("summary"), "Nicht perfekt, aber das aktuelle Ergebnis ist: 15.8 | 20.02002");
    }

    @Test
    public void testQualifyUsesWorkAnswerOnLeaf() {
        HarnessModel model = modelWithAllQuests();
        WorkCache cache = new WorkCache();
        HarnessInstance instance = new HarnessInstance(model.getName(), model.getVersion());
        TaskData leaf = instance.newRootTask(instance.nextTaskId(), "AskAi", "Was ist 7+8?");
        // leaf: WORK call carries the answer, no summary in workCache, no score yet -> passthrough
        leaf.appendCalcCall("work.answer", Kind.WORK, "work.base",
                CalcResult.of(Kind.WORK, "answered").status(Status.DONE).put("answer", "15"), List.of());
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache, "summarize.qualify",
                qualifyParams(), Kind.SUMMARIZE, leaf);
        CalcResult r = new SummarizeQualifyCalculator(Kind.SUMMARIZE, 100, "caveat: ").calculate(ctx);
        Assert.assertEquals(r.getDecision(), "passthrough");
        Assert.assertEquals(r.getPayload().get("summary"), "15");
    }

    @Test
    public void testGatherSkippedWithoutChildrenAndNoModelCall() {
        HarnessModel model = modelWithAllQuests();
        AtomicInteger calls = new AtomicInteger();
        DefaultCalculatorFactory factory = fakeFactory(model, "{}", calls);
        WorkCache cache = new WorkCache();
        HarnessInstance instance = new HarnessInstance(model.getName(), model.getVersion());
        TaskData leaf = instance.newRootTask(instance.nextTaskId(), "AskAi", "Was ist 7+8?");
        CalcContext ctx = ctxFor(model, factory, cache, "gather.together",
                Map.of("model", "glm-4.7-flash:latest", "systemPrompt", "compose the final answer"),
                Kind.SUMMARIZE, leaf);
        CalcResult r = factory.createAtomic(ctx.calculatorNode(), Kind.SUMMARIZE).calculate(ctx);
        Assert.assertEquals(r.getDecision(), "skipped");
        Assert.assertEquals(calls.get(), 0, "no model call when nothing split");
    }

    @Test
    public void testGatherComposesLeafAnswersViaModel() {
        HarnessModel model = modelWithAllQuests();
        AtomicInteger calls = new AtomicInteger();
        DefaultCalculatorFactory factory = fakeFactory(model,
                "{\"status\":\"DONE\",\"decision\":\"gathered\",\"score\":100,"
                        + "\"payload\":{\"summary\":\"Die Ergebnisse sind 15.8 und 20.08502.\"}}", calls);
        WorkCache cache = new WorkCache();
        HarnessInstance instance = new HarnessInstance(model.getName(), model.getVersion());
        TaskData root = taskWithChildren(instance, "15.8", "20.08502");
        CalcContext ctx = ctxFor(model, factory, cache, "gather.together",
                Map.of("model", "glm-4.7-flash:latest", "systemPrompt", "compose the final answer"),
                Kind.SUMMARIZE, root);
        CalcResult r = factory.createAtomic(ctx.calculatorNode(), Kind.SUMMARIZE).calculate(ctx);
        Assert.assertEquals(calls.get(), 1);
        Assert.assertEquals(r.getPayload().get("summary"), "Die Ergebnisse sind 15.8 und 20.08502.");
        Assert.assertEquals(cache.get("summary"), "Die Ergebnisse sind 15.8 und 20.08502.",
                "composed answer lands in workCache summary - EVALUATE/CHECK of the same iteration read it");
    }

    @Test
    public void testConversationAntwortPrefersWorkCacheSummary() {
        HarnessModel model = modelWithAllQuests();
        WorkCache cache = new WorkCache();
        cache.put("summary", "zusammengesetzte Antwort");
        HarnessInstance instance = new HarnessInstance(model.getName(), model.getVersion());
        TaskData root = taskWithChildren(instance, "15.8", "20.08502");
        root.rewriteAsSummary();   // a split parent is always a summary task
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache, "summarize.qualify",
                qualifyParams(), Kind.SUMMARIZE, root);
        String conv = String.join("\n", ctx.conversation());
        Assert.assertTrue(conv.contains("zusammengesetzte Antwort"),
                "ANTWORT line carries the workCache summary, not the raw leaf join: " + conv);
        Assert.assertFalse(conv.contains("15.8 | 20.08502"),
                "raw leaf join must not appear as ANTWORT when a summary exists: " + conv);
    }

    @Test
    public void testSubTaskIgnoresRunGlobalSummaryInAntwort() {
        // the workCache "summary" is shared across the whole run - a sub task (NOT a summary
        // task) must never see a sibling's/parent's summary as its own ANTWORT
        HarnessModel model = modelWithAllQuests();
        WorkCache cache = new WorkCache();
        cache.put("summary", "Nicht perfekt, aber das aktuelle Ergebnis ist: 15.8");
        HarnessInstance instance = new HarnessInstance(model.getName(), model.getVersion());
        TaskData leaf = instance.newRootTask(instance.nextTaskId(), "AskAi", "Was ist 5.02*4.001?");
        CalcContext ctx = ctxFor(model, new DefaultCalculatorFactory(model), cache, "summarize.qualify",
                qualifyParams(), Kind.SUMMARIZE, leaf);
        String conv = String.join("\n", ctx.conversation());
        Assert.assertFalse(conv.contains("Nicht perfekt"), "sub task ANTWORT must not carry the run-global summary: " + conv);
        Assert.assertFalse(conv.contains("15.8"), "no sibling answer leak into a leaf's ANTWORT: " + conv);
    }
}
