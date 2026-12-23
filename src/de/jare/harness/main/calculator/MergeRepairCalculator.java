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
import de.jare.harness.memory.WorkCache;
import de.jare.harness.model.Modelclass;
import de.jare.harness.prompts.PromptFormatter;
import de.jare.javaparser.lite.JavaLiteParserService;
import de.jare.javaparser.lite.JavaLitePrinter;
import de.jare.javaparser.lite.LiteCompilationUnit;
import de.jare.jsoncasted.lang.JsonNode;
import java.util.ArrayList;
import java.util.List;

/**
 * The named calculator {@code "merge.repair"} (kind MERGE_REPAIR, AI) - optional EXECUTE item of the
 * loop {@code "merge"} between merge.apply and merge.verify. Runs ONLY when merge.diagnose flagged
 * signature changes between base and ours ({@code merge.needsRepair = "true"}): the generator may
 * have changed a method signature while user code still calls the old one (the lite merge works on
 * signature level and cannot see call sites). The prompt carries the merged result
 * ({@code merge.result}), the signature-change list and the signatures-only outlines of ours and
 * theirs. Answer contract (strict JSON): {@code {"status":"DONE","decision":"repaired","score":..,
 * "payload":{"memberEdits":[{"memberKey":"...","text":"..."}],"fullFile":"","reason":"..."}}} -
 * memberEdits are grafted member-wise onto the merged result (preferred); fullFile is accepted only
 * when memberEdits is empty. merge.verify re-parses the repaired result, the jc MergeEngine re-parses
 * once more before writing. Schema violation -> CATCH (merge.fallback keeps the deterministic result).
 *
 * @author Janusch Rentenatus
 */
public class MergeRepairCalculator implements HarnessCalculator {

    private final Kind kind;
    private final Modelclass modelclass;
    private final ModelProvider provider;
    private final String systemPrompt;
    private final String emphasisPrompt;

    public MergeRepairCalculator(Kind kind, Modelclass modelclass, ModelProvider provider,
                                 String systemPrompt, String emphasisPrompt) {
        this.kind = kind;
        this.modelclass = modelclass;
        this.provider = provider;
        if (systemPrompt == null || systemPrompt.isBlank()) {
            throw new HarnessException(HarnessException.Type.PARAMETER,
                    "merge.repair needs the config param \"systemPrompt\"", "systemPrompt");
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

    @Override
    public CalcResult calculate(CalcContext ctx) {
        WorkCache cache = ctx.workCache();
        if (cache == null || !"true".equals(cache.get(MergeSupport.K_NEEDS_REPAIR))) {
            // deterministic gate: no signature changes -> no AI call at all
            return CalcResult.of(kind, "skipped").status(Status.DONE).score(100)
                    .put("reason", "no signature changes between base and ours");
        }
        String result = cache.get(MergeSupport.K_RESULT);
        if (result == null || result.isBlank()) {
            throw new HarnessException(HarnessException.Type.LIMIT, "merge.repair: merge.result missing");
        }
        String sigChanges = cache.get(MergeSupport.K_SIG_CHANGES);
        List<String> segments = new ArrayList<>();
        segments.add("SYSTEM:merge.repair\n" + PromptFormatter.format(systemPrompt, cache));
        addData(segments, "DATA:merge.signatureChanges", sigChanges);
        addData(segments, "DATA:merge.outline.ours", cache.get(MergeSupport.K_OUTLINE_OURS));
        addData(segments, "DATA:merge.outline.theirs", cache.get(MergeSupport.K_OUTLINE_THEIRS));
        segments.add("AUFTRAG:merge.result\n" + result);   // the merged file as the user content
        AiAnswers.Parsed parsed = callModel(ctx, segments, emphasisPrompt);
        JsonNode root = parsed.root();
        JsonNode payload = root.asObjectValues().get("payload");
        if (payload == null) {
            throw new HarnessException(HarnessException.Type.SCHEMA_VIOLATION,
                    "merge.repair answer carries no payload: " + AiAnswers.abbrev(parsed.rawAnswer()));
        }
        LiteCompilationUnit unit = JavaLiteParserService.parse(result);
        int repaired = 0;
        JsonNode edits = payload.asObjectValues().get("memberEdits");
        if (edits != null && edits.isArray()) {
            for (JsonNode e : edits.asArray()) {
                String memberKey = AiAnswers.text(e, "memberKey", "");
                String text = AiAnswers.text(e, "text", "");
                if (memberKey.isBlank() || text.isBlank()) {
                    continue;
                }
                Object node = MergeSupport.parseMemberSnippet(text);
                if (node != null && MergeSupport.replaceMember(unit, memberKey, node)) {
                    repaired++;
                }
            }
        }
        String newResult = JavaLitePrinter.print(unit);
        if (repaired == 0) {
            String fullFile = AiAnswers.text(payload, "fullFile", "");
            if (!fullFile.isBlank()) {
                // whole-file answer accepted only without memberEdits (least reliable form, still verified)
                newResult = fullFile;
                repaired = -1;
            }
        }
        cache.put(MergeSupport.K_RESULT, newResult);
        cache.put(MergeSupport.K_REPAIRED, repaired < 0 ? "fullFile" : String.valueOf(repaired));
        return CalcResult.of(kind, repaired == 0 ? "no-repair" : "repaired").status(Status.DONE)
                .score(AiAnswers.score(root, "score") == null ? 100 : AiAnswers.score(root, "score"))
                .put("repaired", String.valueOf(repaired))
                .put("reason", AiAnswers.text(payload, "reason", ""));
    }

    private static void addData(List<String> segments, String label, String content) {
        if (content != null && !content.isBlank()) {
            segments.add(label + "\n" + content);
        }
    }
}
