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
import de.jare.jsoncasted.lang.JsonNode;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The named calculator {@code "merge.fallback"} (kind MERGE_FALLBACK, deterministic) - CATCH item
 * of both merge loops. Two contexts: inside the {@code "merge_card"} subloop it writes a default
 * KEEP_THEIRS decision for the current card (so merge.apply can proceed); in the {@code "merge"}
 * loop it sets {@code merge.result} to the deterministic {@code merge.mergedSoFar} (KEEP_USER on
 * all conflicts) and flags {@code merge.fallback=true} - exactly the phase-1 result, so a failed
 * agent never changes the file (wjj generator-as-model.md §6.3 abort policy).
 *
 * @author Janusch Rentenatus
 */
public class MergeFallbackCalculator implements HarnessCalculator {

    private static final Pattern MEMBER_LINE = Pattern.compile("(?m)^member: (.*)$");

    private final Kind kind;

    public MergeFallbackCalculator(Kind kind) {
        this.kind = kind;
    }

    @Override
    public Kind kind() {
        return kind;
    }

    @Override
    public CalcResult calculate(CalcContext ctx) {
        WorkCache cache = ctx.workCache();
        boolean inCardLoop = MergeSupport.LOOP_MERGE_CARD.equals(ctx.loopId());
        if (inCardLoop) {
            String prompt = ctx.task() == null || ctx.task().getPrompt() == null ? "" : ctx.task().getPrompt();
            Matcher m = MEMBER_LINE.matcher(prompt);
            String memberKey = m.find() ? m.group(1).trim() : "";
            if (cache != null && !memberKey.isBlank()) {
                JsonNode d = JsonNode.objectNode();
                d.put("memberKey", JsonNode.stringNode(memberKey));
                d.put("resolution", JsonNode.stringNode("KEEP_THEIRS"));
                d.put("reason", JsonNode.stringNode("fallback: decide failed, user version kept"));
                cache.put(MergeSupport.K_DECISION + memberKey, d.toString());
            }
            return CalcResult.of(kind, "card-default").status(Status.DONE).score(0)
                    .put("memberKey", memberKey).put("resolution", "KEEP_THEIRS");
        }
        if (cache != null) {
            String merged = cache.get(MergeSupport.K_MERGED);
            if (merged != null && !merged.isBlank()) {
                cache.put(MergeSupport.K_RESULT, merged);
            }
            cache.put(MergeSupport.K_FALLBACK, "true");
        }
        return CalcResult.of(kind, "fallback").status(Status.DONE).score(0)
                .put("fallback", "deterministic KEEP_USER result");
    }
}
