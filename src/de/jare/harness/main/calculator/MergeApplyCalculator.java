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
import de.jare.harness.memory.WorkCache;
import de.jare.javaparser.lite.JavaLiteParserService;
import de.jare.javaparser.lite.JavaLitePrinter;
import de.jare.javaparser.lite.LiteCompilationUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The named calculator {@code "merge.apply"} (kind MERGE_APPLY, deterministic) - EXECUTE item of the
 * loop {@code "merge"} after the per-card subloops returned. Applies every
 * {@code merge.decision.<memberKey>} from the WorkCache onto the deterministic merged unit
 * ({@code merge.mergedSoFar}): KEEP_THEIRS = leave the user member (already in the deterministic
 * result), KEEP_OURS = graft the generated member from ours, COMBINE = graft the agent's free
 * mergedText (parsed as a wrapped member). The resolved full file text lands in
 * {@code merge.result} - merge.verify re-parses it, and the jc MergeEngine re-parses it once more
 * before writing (never uncompilable code).
 *
 * @author Janusch Rentenatus
 */
public class MergeApplyCalculator implements HarnessCalculator {

    private final Kind kind;

    public MergeApplyCalculator(Kind kind) {
        this.kind = kind;
    }

    @Override
    public Kind kind() {
        return kind;
    }

    @Override
    public CalcResult calculate(CalcContext ctx) {
        WorkCache cache = ctx.workCache();
        String mergedText = cache == null ? null : cache.get(MergeSupport.K_MERGED);
        if (mergedText == null || mergedText.isBlank()) {
            return CalcResult.of(kind, "apply-nopayload").status(Status.FAILED)
                    .message("merge.mergedSoFar missing in work cache");
        }
        LiteCompilationUnit merged = JavaLiteParserService.parse(mergedText);
        String oursText = cache.get(MergeSupport.K_OURS);
        LiteCompilationUnit ours = oursText == null || oursText.isBlank() ? null
                : JavaLiteParserService.parse(oursText);

        List<String> applied = new ArrayList<>();
        if (cache != null && cache.getEntries() != null) {
            for (Map.Entry<String, String> e : cache.getEntries().entrySet()) {
                if (!e.getKey().startsWith(MergeSupport.K_DECISION)) {
                    continue;
                }
                // decision json: memberKey/resolution/mergedText
                de.jare.jsoncasted.lang.JsonNode d = de.jare.harness.impl.AiAnswers.parseStrict(e.getValue());
                String memberKey = de.jare.harness.impl.AiAnswers.text(d, "memberKey", "");
                String resolution = de.jare.harness.impl.AiAnswers.text(d, "resolution", "").toUpperCase();
                String combineText = de.jare.harness.impl.AiAnswers.text(d, "mergedText", "");
                if (memberKey.isBlank()) {
                    continue;
                }
                boolean ok = false;
                if ("KEEP_OURS".equals(resolution) && ours != null) {
                    Object node = MergeSupport.findMember(ours, memberKey);
                    ok = node != null && MergeSupport.replaceMember(merged, memberKey, node);
                } else if ("COMBINE".equals(resolution) && !combineText.isBlank()) {
                    Object node = MergeSupport.parseMemberSnippet(combineText);
                    ok = node != null && MergeSupport.replaceMember(merged, memberKey, node);
                } else {
                    ok = true; // KEEP_THEIRS: deterministic result already carries the user member
                }
                if (ok) {
                    applied.add(memberKey + "=" + resolution);
                }
            }
        }
        String result = JavaLitePrinter.print(merged);
        if (cache != null) {
            cache.put(MergeSupport.K_RESULT, result);
            cache.put(MergeSupport.K_APPLIED, String.join(",", applied));
        }
        return CalcResult.of(kind, "applied").status(Status.DONE)
                .score(100)
                .put("applied", String.valueOf(applied.size()))
                .put("decisions", String.join(",", applied));
    }
}
