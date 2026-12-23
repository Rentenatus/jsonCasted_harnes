/* <copyright>
 * Copyright (C) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.main.calculator;

import de.jare.harness.CalcContext;
import de.jare.harness.CalcResult;
import de.jare.harness.HarnessCalculator;
import de.jare.harness.Kind;
import de.jare.harness.Status;
import de.jare.harness.impl.AiAnswers;
import de.jare.harness.impl.ModelProvider;
import de.jare.harness.main.actions.LoopSplit;
import de.jare.harness.main.actions.None;
import de.jare.harness.memory.WorkCache;
import de.jare.harness.model.Modelclass;
import de.jare.harness.prompts.PromptFormatter;
import de.jare.jsoncasted.lang.JsonNode;
import java.util.ArrayList;
import java.util.List;

/**
 * The named calculator {@code "merge.triage"} (kind MERGE_TRIAGE, AI, scoring model - the 12B floor
 * applies) - EXECUTE item of the loop {@code "merge"} between diagnose and the split. The LLM
 * decides PER CONFLICT CARD whether the member bodies are needed in the decide prompt
 * ({@code "full"}) or whether the signatures-only class outlines suffice ({@code "sig"}) - so big
 * files still get their full-class context (outlines always travel), and tokens are saved exactly
 * where the model says they are safe to save. It then steers the {@link LoopSplit} into the
 * {@code "merge_card"} subloop with the chosen card variants (full card vs sig-only header).
 *
 * Answer contract (strict JSON): {@code {"status":"DONE","decision":"triaged","score":..,
 * "payload":{"cards":[{"index":0,"context":"full|sig"}, ...]}}} - missing/invalid entries default
 * to {@code "full"} (safe); a model failure also falls back to all-full (caught here, no CATCH
 * needed - the run continues deterministically).
 *
 * @author Janusch Rentenatus
 */
public class MergeTriageCalculator implements HarnessCalculator {

    private final Kind kind;
    private final Modelclass modelclass;
    private final ModelProvider provider;
    private final String systemPrompt;
    private final String emphasisPrompt;

    public MergeTriageCalculator(Kind kind, Modelclass modelclass, ModelProvider provider,
                                 String systemPrompt, String emphasisPrompt) {
        this.kind = kind;
        this.modelclass = modelclass;
        this.provider = provider;
        this.systemPrompt = systemPrompt == null ? "" : systemPrompt;
        this.emphasisPrompt = emphasisPrompt == null || emphasisPrompt.isBlank() ? null : emphasisPrompt;
    }

    @Override
    public Kind kind() {
        return kind;
    }

    /** The model call - overridable seam for tests (canned answers, no live Ollama). */
    protected AiAnswers.Parsed callModel(CalcContext ctx, List<String> segments, String emphasisPrompt) {
        return AiAnswers.callAndParse(ctx, provider, modelclass, segments, emphasisPrompt);
    }

    public Modelclass getModelclass() {
        return modelclass;
    }

    @Override
    public CalcResult calculate(CalcContext ctx) {
        WorkCache cache = ctx.workCache();
        int count = 0;
        if (cache != null) {
            String c = cache.get(MergeSupport.K_CARD_COUNT);
            if (c != null && !c.isBlank()) {
                try {
                    count = Integer.parseInt(c.trim());
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (count == 0 || cache == null) {
            return CalcResult.of(kind, "no-conflicts").status(Status.DONE).score(100)
                    .put("count", "0").action(new None());
        }
        // per-card context decision by the LLM; default "full" everywhere (safe)
        boolean[] full = new boolean[count];
        java.util.Arrays.fill(full, true);
        List<String> segments = new ArrayList<>();
        segments.add("SYSTEM:merge.triage\n" + PromptFormatter.format(systemPrompt, cache));
        addData(segments, "DATA:merge.outline.ours", cache.get(MergeSupport.K_OUTLINE_OURS));
        addData(segments, "DATA:merge.outline.theirs", cache.get(MergeSupport.K_OUTLINE_THEIRS));
        addData(segments, "DATA:merge.outline.base", cache.get(MergeSupport.K_OUTLINE_BASE));
        StringBuilder conflictList = new StringBuilder();
        for (int i = 0; i < count; i++) {
            conflictList.append(cache.get(MergeSupport.K_CARDHDR + i)).append('\n');
        }
        segments.add("AUFTRAG:merge.conflicts\n" + conflictList);
        try {
            AiAnswers.Parsed parsed = callModel(ctx, segments, emphasisPrompt);
            JsonNode payload = parsed.root().asObjectValues().get("payload");
            JsonNode cards = payload == null ? null : payload.asObjectValues().get("cards");
            if (cards != null && cards.isArray()) {
                for (JsonNode e : cards.asArray()) {
                    int idx = AiAnswers.score(e, "index") == null ? -1 : AiAnswers.score(e, "index");
                    String context = AiAnswers.text(e, "context", "full").toLowerCase();
                    if (idx >= 0 && idx < count) {
                        full[idx] = !"sig".equals(context);   // only "sig" saves the body tokens
                    }
                }
            }
        } catch (Exception e) {
            // model unavailable / schema violation -> all cards keep their full bodies (safe default)
        }
        List<String> prompts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            prompts.add(full[i] ? cache.get(MergeSupport.K_CARD + i) : cache.get(MergeSupport.K_CARDHDR + i));
        }
        int sigCount = 0;
        for (boolean f : full) {
            if (!f) {
                sigCount++;
            }
        }
        return CalcResult.of(kind, "triaged").status(Status.DONE).score(100)
                .put("count", String.valueOf(count))
                .put("sigOnly", String.valueOf(sigCount))
                .action(new None())
                .loopAction(new LoopSplit(prompts, MergeSupport.LOOP_MERGE_CARD));
    }

    private static void addData(List<String> segments, String label, String content) {
        if (content != null && !content.isBlank()) {
            segments.add(label + "\n" + content);
        }
    }
}
