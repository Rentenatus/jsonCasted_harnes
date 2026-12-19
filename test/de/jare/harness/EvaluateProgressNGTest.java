/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness;

import de.jare.harness.impl.DefaultCalculatorFactory;
import de.jare.harness.impl.ModelProvider;
import de.jare.harness.main.actions.LoopRestart;
import de.jare.harness.main.actions.LoopThrowError;
import de.jare.harness.main.calculator.CheckVerifyBuilder;
import de.jare.harness.main.calculator.EvaluateAggregateCalculator;
import de.jare.harness.memory.WorkCache;
import de.jare.harness.model.CalculatorNode;
import de.jare.harness.model.HarnessModel;
import de.jare.harness.model.Modelclass;
import de.jare.harness.model.Quest;
import de.jare.harness.model.Slot;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * Tests of the progress metric ({@code evaluate.progress}) and the three-way CHECK logic of
 * {@code check.verify}: progress 0..100 compares the previous iteration's answer (workCache
 * {@code answerAtIterationStart}, snapshotted by the engine) with the current one; first round
 * and unchanged answers short-circuit WITHOUT a model call; evaluate.aggregate excludes the
 * progress call from the quality min; check.verify retries on progress &gt;= minProgress and
 * throws DOMAIN (CATCH with the partial answer) below it. No live Ollama - canned providers only.
 *
 * @author Janusch Rentenatus
 */
public class EvaluateProgressNGTest {

    private static HarnessModel modelWithAllQuests() {
        HarnessModel model = new HarnessModel().name("progress-test").abortLimits(50, 5, 3, 10);
        for (Kind kind : Kind.values()) {
            model.addQuest(new Quest(kind).addSlot(new Slot(kind.name().toLowerCase() + ".base")
                    .calculator(CalculatorNode.atomic(CalculatorNode.IMPL_DETERMINISTIC))));
        }
        model.addModelclass(new Modelclass("ollama", "phi4-mini:latest", "scoring", 4, 0.3, false));
        model.addModelclass(new Modelclass("ollama", "glm-4.7-flash:latest", "evaluation", 30, 1.0, true));
        return model;
    }

    private static CalcContext ctxFor(HarnessModel model, DefaultCalculatorFactory factory, WorkCache cache,
                                      String calcName, java.util.Map<String, String> params, Kind kind) {
        HarnessInstance instance = new HarnessInstance(model.getName(), model.getVersion());
        TaskData root = instance.newRootTask(instance.nextTaskId(), "AskAi", "7.4+8.4 unf 5.02*4.001 mit zwei Kommastellen?");
        instance.setRoot(root);
        HarnessEngine engine = new HarnessEngine(model, instance, factory);
        engine.setWorkCache(cache);
        CalculatorNode node = CalculatorNode.atomic(CalculatorNode.IMPL_AI).calculator(calcName).params(params);
        CalcContext ctx = new CalcContext(engine, instance, model, root, kind, kind.name().toLowerCase() + ".base",
                node, engine.getLimits(), List.of("AUFTRAG:inline:task\n7.4+8.4 unf 5.02*4.001 mit zwei Kommastellen?"));
        ctx.setWorkCache(cache);
        return ctx;
    }

    private static DefaultCalculatorFactory factoryWithAnswer(HarnessModel model, String answer, AtomicInteger calls) {
        DefaultCalculatorFactory factory = new DefaultCalculatorFactory(model);
        Modelclass mc = model.modelclass("evaluation") != null ? model.modelclass("evaluation") : model.modelclass("scoring");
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

    private static java.util.Map<String, String> progressParams() {
        return java.util.Map.of("model", "phi4-mini:latest",
                "systemPrompt", "PROGRESS evaluator. prev={data.previousAnswer} curr={data.answer}");
    }

    @Test
    public void testFirstRoundIsFullProgressWithoutModelCall() {
        HarnessModel model = modelWithAllQuests();
        AtomicInteger calls = new AtomicInteger();
        DefaultCalculatorFactory factory = factoryWithAnswer(model, "{}", calls);
        WorkCache cache = new WorkCache();
        CalcContext ctx = ctxFor(model, factory, cache, "evaluate.progress", progressParams(), Kind.EVALUATE);
        CalcResult r = factory.createAtomic(ctx.calculatorNode(), Kind.EVALUATE).calculate(ctx);
        Assert.assertEquals(r.getDecision(), "progress-first");
        Assert.assertEquals(r.getScore(), Integer.valueOf(100));
        Assert.assertEquals(cache.get("progress"), "100");
        Assert.assertEquals(calls.get(), 0, "first round must not call the model");
        Assert.assertNull(r.getPayload().get("ai"), "deterministic short-circuit is NOT marked as AI-estimated");
    }

    @Test
    public void testUnchangedAnswerIsZeroWithoutModelCall() {
        HarnessModel model = modelWithAllQuests();
        AtomicInteger calls = new AtomicInteger();
        DefaultCalculatorFactory factory = factoryWithAnswer(model, "{}", calls);
        WorkCache cache = new WorkCache();
        cache.put("answerAtIterationStart", "15.8");
        cache.put("summary", "15.8");
        CalcContext ctx = ctxFor(model, factory, cache, "evaluate.progress", progressParams(), Kind.EVALUATE);
        CalcResult r = factory.createAtomic(ctx.calculatorNode(), Kind.EVALUATE).calculate(ctx);
        Assert.assertEquals(r.getDecision(), "progress-none");
        Assert.assertEquals(r.getScore(), Integer.valueOf(0));
        Assert.assertEquals(calls.get(), 0, "unchanged answer must not call the model");
        Assert.assertNull(r.getPayload().get("ai"), "deterministic short-circuit is NOT marked as AI-estimated");
    }

    @Test
    public void testProgressComesFromModelOnRealDifference() {
        HarnessModel model = modelWithAllQuests();
        AtomicInteger calls = new AtomicInteger();
        DefaultCalculatorFactory factory = factoryWithAnswer(model,
                "{\"status\":\"DONE\",\"decision\":\"progress\",\"score\":40,"
                        + "\"payload\":{\"progress\":40,\"reason\":\"more precise\"}}", calls);
        WorkCache cache = new WorkCache();
        cache.put("answerAtIterationStart", "15.8");
        cache.put("summary", "15.80 (exactly, two decimals)");
        CalcContext ctx = ctxFor(model, factory, cache, "evaluate.progress", progressParams(), Kind.EVALUATE);
        CalcResult r = factory.createAtomic(ctx.calculatorNode(), Kind.EVALUATE).calculate(ctx);
        Assert.assertEquals(r.getScore(), Integer.valueOf(40));
        Assert.assertEquals(r.getPayload().get("progress"), "40");
        Assert.assertEquals(r.getPayload().get("ai"), "true", "real AI estimate is marked ai=true (pane shows it gray)");
        Assert.assertEquals(cache.get("progress"), "40");
        Assert.assertEquals(calls.get(), 1);
        Assert.assertEquals(cache.get("previousAnswer"), "15.8", "old answer is exposed for the prompt");
    }

    @Test
    public void testAggregateExcludesProgressFromQualityMin() {
        HarnessModel model = modelWithAllQuests();
        DefaultCalculatorFactory factory = factoryWithAnswer(model, "{}", null);
        WorkCache cache = new WorkCache();
        HarnessInstance instance = new HarnessInstance(model.getName(), model.getVersion());
        TaskData root = instance.newRootTask(instance.nextTaskId(), "AskAi", "7.4+8.4 unf 5.02*4.001 mit zwei Kommastellen?");
        instance.setRoot(root);
        HarnessEngine engine = new HarnessEngine(model, instance, factory);
        engine.setWorkCache(cache);
        CalculatorNode node = CalculatorNode.atomic(CalculatorNode.IMPL_DETERMINISTIC).calculator("evaluate.aggregate");
        CalcContext ctx = new CalcContext(engine, instance, model, root, Kind.EVALUATE, "evaluate.base",
                node, engine.getLimits(), List.of("AUFTRAG:inline:task\n7.4+8.4"));
        ctx.setWorkCache(cache);
        ctx.setIterationCallBase(0);
        // one quality dimension scored 90, one bad progress of 30 - the min must stay 90
        root.appendCalcCall("evaluate.score", Kind.EVALUATE, "evaluate.base",
                CalcResult.of(Kind.EVALUATE, "scored").score(90).put("dimension", "correctness"), List.of());
        root.appendCalcCall("evaluate.progress", Kind.EVALUATE, "evaluate.base",
                CalcResult.of(Kind.EVALUATE, "progress").score(30).put("progress", "30"), List.of());
        CalcResult agg = new EvaluateAggregateCalculator(Kind.EVALUATE).calculate(ctx);
        Assert.assertEquals(agg.getScore(), Integer.valueOf(90),
                "progress is a delta metric and must not drag the quality min down");
        Assert.assertEquals(agg.getPayload().get("evaluators"), "1");
    }

    private static java.util.Map<String, String> checkParams(String minProgress) {
        java.util.Map<String, String> p = new java.util.HashMap<>();
        p.put("model", "glm-4.7-flash:latest");
        p.put("systemPrompt", "run closer: close?");
        if (minProgress != null) {
            p.put("minProgress", minProgress);
        }
        return p;
    }

    @Test
    public void testCheckRetriesWhenProgressAboveMinProgress() {
        HarnessModel model = modelWithAllQuests();
        DefaultCalculatorFactory factory = factoryWithAnswer(model,
                "{\"status\":\"DONE\",\"decision\":\"retry\",\"score\":40,"
                        + "\"payload\":{\"close\":\"false\",\"reason\":\"rounding missing\"}}", null);
        WorkCache cache = new WorkCache();
        cache.put("progress", "80");
        CalcContext ctx = ctxFor(model, factory, cache, "check.verify", checkParams("10"), Kind.CHECK);
        CalcResult r = factory.createAtomic(ctx.calculatorNode(), Kind.CHECK).calculate(ctx);
        Assert.assertEquals(r.getDecision(), "retry");
        Assert.assertTrue(r.getLoopAction() instanceof LoopRestart, "good progress -> RESTART");
        Assert.assertTrue(ctx.task().getPromptSupplement().contains("Previous answer was rejected: rounding missing"),
                "the rejection reason goes into the ZUSATZ feedback for the next round: "
                        + ctx.task().getPromptSupplement());
    }

    @Test
    public void testCheckThrowsToCatchWhenProgressBelowMinProgress() {
        HarnessModel model = modelWithAllQuests();
        DefaultCalculatorFactory factory = factoryWithAnswer(model,
                "{\"status\":\"DONE\",\"decision\":\"retry\",\"score\":40,"
                        + "\"payload\":{\"close\":\"false\",\"reason\":\"still wrong\"}}", null);
        WorkCache cache = new WorkCache();
        cache.put("progress", "5");
        CalcContext ctx = ctxFor(model, factory, cache, "check.verify", checkParams("10"), Kind.CHECK);
        CalcResult r = factory.createAtomic(ctx.calculatorNode(), Kind.CHECK).calculate(ctx);
        Assert.assertEquals(r.getStatus(), Status.FAILED);
        Assert.assertTrue(r.getLoopAction() instanceof LoopThrowError, "no progress -> THROW to CATCH");
        LoopThrowError t = (LoopThrowError) r.getLoopAction();
        Assert.assertTrue(t.signal().isDomain());
        Assert.assertTrue(t.signal().reason().contains("progress 5 < minProgress 10"),
                "signal carries the stagnation reason: " + t.signal().reason());
    }

    @Test
    public void testCheckClosesWhenModelSaysClose() {
        HarnessModel model = modelWithAllQuests();
        DefaultCalculatorFactory factory = factoryWithAnswer(model,
                "{\"status\":\"DONE\",\"decision\":\"close\",\"score\":95,"
                        + "\"payload\":{\"close\":\"true\",\"reason\":\"ok\"}}", null);
        WorkCache cache = new WorkCache();
        cache.put("progress", "5");
        CalcContext ctx = ctxFor(model, factory, cache, "check.verify", checkParams("10"), Kind.CHECK);
        CalcResult r = factory.createAtomic(ctx.calculatorNode(), Kind.CHECK).calculate(ctx);
        Assert.assertEquals(r.getDecision(), "close");
        Assert.assertNotNull(r.getLoopAction());
        Assert.assertFalse(r.getLoopAction() instanceof LoopRestart);
        Assert.assertFalse(r.getLoopAction() instanceof LoopThrowError);
        Assert.assertTrue(ctx.task().getPromptSupplement() == null
                || ctx.task().getPromptSupplement().isBlank(), "no supplement on close");
    }

    @Test
    public void testMinProgressParamMustBeANumber() {
        CheckVerifyBuilder b = new CheckVerifyBuilder();
        try {
            b.withParam("minProgress", "abc");
            Assert.fail("expected PARAMETER error");
        } catch (HarnessException e) {
            Assert.assertEquals(e.getType(), HarnessException.Type.PARAMETER);
            Assert.assertEquals(e.getParamKey(), "minProgress");
        }
    }
}
