/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.main.calculator;

import de.jare.harness.Answers;
import de.jare.harness.CalcContext;
import de.jare.harness.CalcResult;
import de.jare.harness.HarnessCalculator;
import de.jare.harness.HarnessException;
import de.jare.harness.Kind;
import de.jare.harness.Status;
import de.jare.harness.TaskCommands;
import de.jare.harness.TaskData;
import de.jare.harness.ErrorSignal;
import de.jare.harness.impl.AiAnswers;
import de.jare.harness.impl.ModelProvider;
import de.jare.harness.main.actions.LoopRestart;
import de.jare.harness.main.actions.LoopThrowError;
import de.jare.harness.model.Modelclass;
import de.jare.harness.prompts.PromptFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * The named calculator {@code "check.verify"}: the AI verifier of CHECK. It runs on the
 * WHOLE answer (also after a split - check/evaluate are NOT skipped after "split") and
 * decides {@code close:true|false}: is the answer correct and complete enough to close
 * the run against the user's original request?
 *
 * Prompt data (config {@code "systemPrompt"}, placeholders via WorkCache):
 * {@code {data.userPrompt}}, {@code {data.answer}}, {@code {data.evaluation}} (the
 * chained EVALUATE results dimension=score/verdict) and {@code {data.supplement}} (the
 * improvement note of a previous failed round, if any).
 *
 * Answer contract (strict JSON): {@code {"status":"DONE","decision":"close|retry",
 * "score":0-100,"payload":{"close":"true|false","reason":"..."}}}.
 *
 * close=false -> three-way decision driven by the progress of this iteration (workCache
 * {@code "progress"}, produced by {@code evaluate.progress} on the 0..100 scale; missing
 * counts as 100, i.e. retry): progress &gt;= {@code minProgress} -> an
 * {@link TaskCommands.AppendPromptSupplement} command carries the improvement instruction
 * into the next loop iteration and the result steers {@link LoopRestart}; progress below
 * {@code minProgress} -> the run is stagnating, so the result steers
 * {@link LoopThrowError} (DOMAIN) with the partial answer in the signal - CATCH fires and
 * CLOSE still delivers the leaf answers as the visible partial solution. close=true ->
 * plain DONE, the loop may finish and CLOSE fires.
 *
 * Fallback: on MODEL_UNAVAILABLE / SCHEMA_VIOLATION the old deterministic gate is used
 * (task score >= 50 -> close, else retry).
 *
 * @author Janusch Rentenatus
 */
public class CheckVerifyCalculator implements HarnessCalculator {

    /** Deterministic fallback threshold (old CHECK behavior). */
    public static final int MIN_SCORE = 50;

    /** Default minimum progress (0..100) per iteration below which CHECK throws to CATCH. */
    public static final int DEFAULT_MIN_PROGRESS = 10;

    private final Kind kind;
    private final Modelclass modelclass;
    private final ModelProvider provider;
    private final String systemPrompt;
    private final int minProgress;

    public CheckVerifyCalculator(Kind kind, Modelclass modelclass, ModelProvider provider,
                                 String systemPrompt, int minProgress) {
        this.kind = kind;
        this.modelclass = modelclass;
        this.provider = provider;
        if (systemPrompt == null || systemPrompt.isBlank()) {
            throw new HarnessException(HarnessException.Type.PARAMETER,
                    "check.verify needs the config param \"systemPrompt\" (prompts live only in the config JSON)",
                    "systemPrompt");
        }
        this.systemPrompt = systemPrompt;
        this.minProgress = minProgress;
    }

    @Override
    public Kind kind() {
        return kind;
    }

    /**
     * The model call - extracted as an overridable seam: tests subclass and return a canned
     * answer, so no live Ollama is needed.
     */
    protected AiAnswers.Parsed callModel(CalcContext ctx, List<String> segments, String emphasisPrompt) {
        return AiAnswers.callAndParse(ctx, provider, modelclass, segments, emphasisPrompt);
    }

    @Override
    public CalcResult calculate(CalcContext ctx) {
        String userPrompt = String.join("\n", PromptFormatter.userPromptOnly(ctx)).strip();
        // workCache "summary" is run-global - only a summary task (split parent) reads it;
        // sub tasks must verify their own answer, not a sibling's summary
        String answer = ctx.workCache() != null && ctx.task().isSummaryTask()
                ? ctx.workCache().get("summary") : null;
        if (answer == null || answer.isBlank()) {
            answer = Answers.answerOf(ctx.task());
        }
        StringBuilder eval = new StringBuilder();
        for (TaskData.CalcCall c : ctx.task().getCalls()) {
            if ("EVALUATE".equalsIgnoreCase(c.getKind())) {
                eval.append(c.getPayload().getOrDefault("dimension", c.getDecision()))
                        .append("=score ").append(c.getScore())
                        .append(" ").append(c.getPayload().getOrDefault("verdict", ""))
                        .append('\n');
            }
        }
        String supplement = ctx.task().getPromptSupplement() == null ? "" : ctx.task().getPromptSupplement();
        if (ctx.workCache() != null) {
            ctx.workCache().put("userPrompt", userPrompt);
            ctx.workCache().put("answer", answer);
            ctx.workCache().put("evaluation", eval.toString().strip());
            ctx.workCache().put("supplement", supplement.strip());
        }
        try {
            List<String> segments = new ArrayList<>();
            segments.add("SYSTEM:check.verify\n" + PromptFormatter.format(systemPrompt, ctx.workCache()));
            segments.addAll(ctx.conversation());   // AUFTRAG/ANTWORT/BEWERTUNG/ZUSATZ
            AiAnswers.Parsed parsed = callModel(ctx, segments, null);
            var root = parsed.root();
            var payload = root.asObjectValues().get("payload");
            String closeText = payload == null ? null : AiAnswers.text(payload, "close", "true");
            // NB: AiAnswers.text returns null for non-text (boolean) JSON nodes - null-safe
            boolean close = closeText == null || closeText.equalsIgnoreCase("true");
            String reason = payload == null ? "" : AiAnswers.text(payload, "reason", "");
            if (reason == null) {
                reason = "";
            }
            CalcResult r = CalcResult.of(kind, close ? "close" : "retry")
                    .status(Status.DONE)
                    .put("close", String.valueOf(close))
                    .put("reason", reason);
            Integer score = AiAnswers.score(root, "score");
            if (score != null) {
                r.score(score);
            }
            if (!close) {
                // three-way: solved is handled above (close=true); here the answer is NOT good
                // enough - the iteration's progress decides between retry and CATCH-with-partial
                int progress = readProgress(ctx);
                r.put("progress", String.valueOf(progress));
                r.put("minProgress", String.valueOf(minProgress));
                if (progress >= minProgress) {
                    // still improving -> feedback for the next iteration and restart
                    ctx.commands().apply(new TaskCommands.AppendPromptSupplement(
                            "Previous answer was rejected: " + reason));
                    r.loopAction(new LoopRestart());
                } else {
                    // stagnating -> DOMAIN throw, CATCH fires, CLOSE delivers the partial answer
                    String partial = Answers.answerOf(ctx.task());
                    r.status(Status.FAILED);
                    r.loopAction(new LoopThrowError(ErrorSignal.domain(
                            "check.verify: answer insufficient and no progress (progress " + progress
                                    + " < minProgress " + minProgress + ") - Ich habe diese Antwort ausgearbeitet, "
                                    + "ich finde sie nicht ausreichend: " + partial,
                            "check.verify")));
                }
            }
            return r;
        } catch (HarnessException e) {
            if (e.getType() != HarnessException.Type.MODEL_UNAVAILABLE
                    && e.getType() != HarnessException.Type.SCHEMA_VIOLATION) {
                throw e;
            }
            // fallback: old deterministic gate on the task score
            Integer score = ctx.task().getScore();
            boolean close = score != null && score >= MIN_SCORE;
            CalcResult r = CalcResult.of(kind, close ? "close" : "retry-fallback")
                    .status(Status.DONE)
                    .put("close", String.valueOf(close))
                    .message("fallback after " + e.getType());
            if (!close) {
                ctx.commands().apply(new TaskCommands.AppendPromptSupplement(
                        "fallback: score " + score + " < " + MIN_SCORE));
                r.loopAction(new LoopRestart());
            }
            return r;
        }
    }

    /** The iteration's progress from workCache "progress" (0..100); missing/unparsable counts as 100 (retry). */
    private static int readProgress(CalcContext ctx) {
        String p = ctx.workCache() == null ? null : ctx.workCache().get("progress");
        if (p == null || p.isBlank()) {
            return 100;
        }
        try {
            return Math.max(0, Math.min(100, Integer.parseInt(p.trim())));
        } catch (NumberFormatException e) {
            return 100;
        }
    }
}
