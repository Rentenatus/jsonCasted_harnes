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
import de.jare.harness.impl.AiAnswers;
import de.jare.harness.impl.ModelProvider;
import de.jare.harness.model.Modelclass;
import de.jare.harness.prompts.PromptFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * The named calculator {@code "evaluate.progress"}: one child of the EVALUATE slot's puzzle
 * sequence (runs AFTER the dimension scorers, BEFORE evaluate.aggregate). It measures the
 * PROGRESS between loop iterations on the same 0..100 scale as the quality scores: it compares
 * the answer of the PREVIOUS iteration (workCache {@code "answerAtIterationStart"}, snapshotted
 * by the engine at iteration start) with the CURRENT answer ({@code Answers.answerOf(task)},
 * or workCache {@code "summary"}) against the user prompt.
 *
 * <p>Short-circuits without a model call: no previous answer (first iteration) -> progress 100
 * (full progress from nothing); identical answers -> 0. Only a real difference costs an AI call
 * (small scoring model, param {@code "model"}, fallback purpose {@code "scoring"}).
 *
 * <p>The progress is a DELTA metric, not a quality score: it lands in workCache
 * {@code "progress"} and in the CalcResult payload, and evaluate.aggregate deliberately
 * EXCLUDES it from the quality minimum. CHECK (check.verify) reads it to decide between
 * retry (progress &gt;= minProgress) and CATCH with the partial answer (below).
 *
 * Prompt data (config {@code "systemPrompt"}, placeholders via WorkCache):
 * {@code {data.userPrompt}}, {@code {data.previousAnswer}}, {@code {data.answer}}.
 *
 * Answer contract (strict JSON): {@code {"status":"DONE","decision":"progress","score":0-100,
 * "payload":{"progress":0-100,"reason":"..."}}}.
 *
 * Fallback: on MODEL_UNAVAILABLE / SCHEMA_VIOLATION the neutral {@link #FALLBACK_PROGRESS}
 * is returned, so a down progress model never fails the run.
 *
 * @author Janusch Rentenatus
 */
public class EvaluateProgressCalculator implements HarnessCalculator {

    /** Neutral fallback when the progress model is unavailable (allows a retry). */
    public static final int FALLBACK_PROGRESS = 50;

    private final Kind kind;
    private final Modelclass modelclass;
    private final ModelProvider provider;
    private final String systemPrompt;

    public EvaluateProgressCalculator(Kind kind, Modelclass modelclass, ModelProvider provider,
                                      String systemPrompt) {
        this.kind = kind;
        this.modelclass = modelclass;
        this.provider = provider;
        if (systemPrompt == null || systemPrompt.isBlank()) {
            throw new HarnessException(HarnessException.Type.PARAMETER,
                    "evaluate.progress needs the config param \"systemPrompt\" (prompts live only in the config JSON)",
                    "systemPrompt");
        }
        this.systemPrompt = systemPrompt;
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
        String oldAnswer = ctx.workCache() != null ? ctx.workCache().get("answerAtIterationStart") : null;
        String newAnswer = ctx.workCache() != null ? ctx.workCache().get("summary") : null;
        if (newAnswer == null || newAnswer.isBlank()) {
            newAnswer = Answers.answerOf(ctx.task());
        }
        // first iteration: nothing to compare against - full progress, no model call
        if (oldAnswer == null || oldAnswer.isBlank()) {
            return progressResult(ctx, 100, "progress-first",
                    "no previous answer - the first round counts as full progress", false);
        }
        // unchanged answer: zero progress, no model call
        if (oldAnswer.strip().equals(newAnswer.strip())) {
            return progressResult(ctx, 0, "progress-none", "answer unchanged", false);
        }
        String userPrompt = String.join("\n", PromptFormatter.userPromptOnly(ctx)).strip();
        if (ctx.workCache() != null) {
            ctx.workCache().put("userPrompt", userPrompt);
            ctx.workCache().put("previousAnswer", oldAnswer);
            ctx.workCache().put("answer", newAnswer);
        }
        try {
            List<String> segments = new ArrayList<>();
            segments.add("SYSTEM:evaluate.progress\n"
                    + PromptFormatter.format(systemPrompt, ctx.workCache()));
            segments.addAll(ctx.conversation());   // AUFTRAG/ANTWORT/BEWERTUNG/ZUSATZ
            AiAnswers.Parsed parsed = callModel(ctx, segments, null);
            var root = parsed.root();
            Integer progress = AiAnswers.score(root, "score");
            if (progress == null) {
                var payload = root.asObjectValues().get("payload");
                String s = payload == null ? null : AiAnswers.text(payload, "progress", null);
                if (s != null) {
                    try {
                        progress = Integer.valueOf(s.trim());
                    } catch (NumberFormatException ignored) {
                        progress = null;
                    }
                }
            }
            if (progress == null) {
                throw new HarnessException(HarnessException.Type.SCHEMA_VIOLATION,
                        "evaluate.progress answer carries no progress: " + AiAnswers.abbrev(parsed.rawAnswer()));
            }
            progress = Math.max(0, Math.min(100, progress));
            var payload = root.asObjectValues().get("payload");
            String reason = payload == null ? "" : AiAnswers.text(payload, "reason", "");
            // only a real AI estimate is marked ai=true - the deterministic short-circuits
            // (first round / unchanged / fallback) are not
            return progressResult(ctx, progress,
                    AiAnswers.text(root, "decision", "progress"), reason == null ? "" : reason, true);
        } catch (HarnessException e) {
            if (e.getType() != HarnessException.Type.MODEL_UNAVAILABLE
                    && e.getType() != HarnessException.Type.SCHEMA_VIOLATION) {
                throw e;
            }
            return progressResult(ctx, FALLBACK_PROGRESS, "progress-fallback",
                    "fallback progress " + FALLBACK_PROGRESS + " after " + e.getType(), false);
        }
    }

    private CalcResult progressResult(CalcContext ctx, int progress, String decision, String reason,
                                      boolean aiEstimated) {
        if (ctx.workCache() != null) {
            ctx.workCache().put("progress", String.valueOf(progress));
        }
        CalcResult r = CalcResult.of(kind, decision)
                .status(Status.DONE)
                .score(progress)
                .put("progress", String.valueOf(progress))
                .put("reason", reason);
        if (aiEstimated) {
            r.put("ai", "true");
        }
        return r;
    }
}
