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
import de.jare.harness.HarnessException;
import de.jare.harness.Kind;
import de.jare.harness.Status;
import de.jare.harness.impl.AiAnswers;
import de.jare.harness.impl.ModelProvider;
import de.jare.harness.model.Modelclass;
import de.jare.harness.prompts.PromptFormatter;
import de.jare.jsoncasted.lang.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The named calculator {@code "merge.decide"} (kind MERGE_DECIDE, AI) - the EXECUTE item of the
 * subloop {@code "merge_card"}: one child task per conflict card (wjj generator-as-model.md §6.4 e).
 * The card is the task prompt (AUFTRAG segment); the system prompt is a config param
 * ({@code "systemPrompt"}, model via {@code "model"}, fallback purpose "investigation").
 *
 * Answer contract (strict JSON): {@code {"status":"DONE","decision":"decided","score":0-100,
 * "payload":{"memberKey":"...","resolution":"KEEP_THEIRS|KEEP_OURS|COMBINE",
 * "mergedText":"...only for COMBINE...","reason":"..."}}} - the decision lands in the WorkCache as
 * {@code merge.decision.<memberKey>} for the later merge.apply. COMBINE with a free mergedText is
 * allowed; the result is re-parsed by merge.verify AND by the jc MergeEngine before anything is
 * written. Crash cards (crash: true) must be answered KEEP_THEIRS.
 *
 * @author Janusch Rentenatus
 */
public class MergeDecideCalculator implements HarnessCalculator {

    private static final Pattern MEMBER_LINE = Pattern.compile("(?m)^member: (.*)$");

    private final Kind kind;
    private final Modelclass modelclass;
    private final ModelProvider provider;
    private final String systemPrompt;
    private final String emphasisPrompt;

    public MergeDecideCalculator(Kind kind, Modelclass modelclass, ModelProvider provider,
                               String systemPrompt, String emphasisPrompt) {
        this.kind = kind;
        this.modelclass = modelclass;
        this.provider = provider;
        if (systemPrompt == null || systemPrompt.isBlank()) {
            throw new HarnessException(HarnessException.Type.PARAMETER,
                    "merge.decide needs the config param \"systemPrompt\" (prompts live only in the config JSON)",
                    "systemPrompt");
        }
        this.systemPrompt = systemPrompt;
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

    public String getSystemPrompt() {
        return systemPrompt;
    }

    private static void addOutline(List<String> segments, String label, String outline) {
        if (outline != null && !outline.isBlank()) {
            segments.add(label + "\n" + outline);
        }
    }

    @Override
    public CalcResult calculate(CalcContext ctx) {
        String prompt = ctx.task() == null ? "" : ctx.task().getPrompt();
        Matcher mm = MEMBER_LINE.matcher(prompt == null ? "" : prompt);
        String memberKey = mm.find() ? mm.group(1).trim() : "";
        List<String> segments = new ArrayList<>();
        segments.add("SYSTEM:merge.decide\n" + PromptFormatter.format(systemPrompt, ctx.workCache()));
        // full-class context (signatures-only outlines) when the diagnose budget check allows it
        de.jare.harness.memory.WorkCache cache0 = ctx.workCache();
        if (cache0 != null && !"false".equals(cache0.get(MergeSupport.K_FULL_CONTEXT))) {
            addOutline(segments, "DATA:merge.outline.ours", cache0.get(MergeSupport.K_OUTLINE_OURS));
            addOutline(segments, "DATA:merge.outline.theirs", cache0.get(MergeSupport.K_OUTLINE_THEIRS));
            addOutline(segments, "DATA:merge.outline.base", cache0.get(MergeSupport.K_OUTLINE_BASE));
        }
        segments.addAll(PromptFormatter.userPromptOnly(ctx));   // the conflict card as AUFTRAG segment
        AiAnswers.Parsed parsed = callModel(ctx, segments, emphasisPrompt);
        JsonNode root = parsed.root();
        JsonNode payload = root.asObjectValues().get("payload");
        if (payload == null) {
            throw new HarnessException(HarnessException.Type.SCHEMA_VIOLATION,
                    "merge.decide answer carries no payload: " + AiAnswers.abbrev(parsed.rawAnswer()));
        }
        String resolution = AiAnswers.text(payload, "resolution", "").toUpperCase();
        String mergedText = AiAnswers.text(payload, "mergedText", "");
        String reason = AiAnswers.text(payload, "reason", "");
        String decidedKey = AiAnswers.text(payload, "memberKey", memberKey);
        if (!List.of("KEEP_THEIRS", "KEEP_OURS", "COMBINE").contains(resolution)) {
            throw new HarnessException(HarnessException.Type.SCHEMA_VIOLATION,
                    "merge.decide resolution must be KEEP_THEIRS|KEEP_OURS|COMBINE, got: " + resolution);
        }
        if ("COMBINE".equals(resolution) && mergedText.isBlank()) {
            throw new HarnessException(HarnessException.Type.SCHEMA_VIOLATION,
                    "COMBINE needs a non-empty mergedText");
        }
        if (decidedKey.isBlank()) {
            decidedKey = memberKey;
        }
        // write the decision into the shared cache for merge.apply
        if (ctx.workCache() != null) {
            JsonNode d = JsonNode.objectNode();
            d.put("memberKey", JsonNode.stringNode(decidedKey));
            d.put("resolution", JsonNode.stringNode(resolution));
            if (!mergedText.isBlank()) {
                d.put("mergedText", JsonNode.stringNode(mergedText));
            }
            d.put("reason", JsonNode.stringNode(reason));
            ctx.workCache().put(MergeSupport.K_DECISION + decidedKey, d.toString());
        }
        return CalcResult.of(kind, "decided").status(Status.DONE)
                .score(AiAnswers.score(root, "score") == null ? 100 : AiAnswers.score(root, "score"))
                .put("memberKey", decidedKey)
                .put("resolution", resolution)
                .put("reason", reason);
    }
}
