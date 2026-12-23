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
import de.jare.harness.main.actions.LoopSplit;
import de.jare.harness.main.actions.None;
import de.jare.harness.memory.WorkCache;
import de.jare.javaparser.lite.JavaLiteParserService;
import de.jare.javaparser.lite.LiteCompilationUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The named calculator {@code "merge.diagnose"} (kind MERGE_DIAGNOSE, deterministic) - first EXECUTE
 * item of the harness loop {@code "merge"} (wjj generator-as-model.md §6.4 e). Reads the jc
 * {@code MergeAgentRequest} transport from the WorkCache ({@code merge.*} keys, see
 * {@link MergeSupport}), parses base/ours/theirs with the jc lite parser and builds ONE conflict
 * card per OPEN conflict (member-level snippets of all three sides + crash flag) into the cache as
 * {@code merge.card.<i>}. With {@code cardCount > 0} it steers a {@link LoopSplit} with subloop
 * {@code "merge_card"} - one child task per conflict card (pro-conflict subloop, like
 * askai.decompose).
 *
 * @author Janusch Rentenatus
 */
public class MergeDiagnoseCalculator implements HarnessCalculator {

    private final Kind kind;

    public MergeDiagnoseCalculator(Kind kind) {
        this.kind = kind;
    }

    @Override
    public Kind kind() {
        return kind;
    }

    @Override
    public CalcResult calculate(CalcContext ctx) {
        WorkCache cache = ctx.workCache();
        String rel = cache == null ? null : cache.get(MergeSupport.K_REL);
        String oursText = cache == null ? null : cache.get(MergeSupport.K_OURS);
        String theirsText = cache == null ? null : cache.get(MergeSupport.K_THEIRS);
        String baseText = cache == null ? null : cache.get(MergeSupport.K_BASE);
        String conflictsJson = cache == null ? null : cache.get(MergeSupport.K_CONFLICTS);
        String crashJson = cache == null ? null : cache.get(MergeSupport.K_CRASH);
        if (rel == null || oursText == null || theirsText == null || conflictsJson == null) {
            return CalcResult.of(kind, "diagnose-nopayload").status(Status.FAILED)
                    .message("merge.* payload missing in work cache");
        }
        LiteCompilationUnit ours = JavaLiteParserService.parse(oursText);
        LiteCompilationUnit theirs = JavaLiteParserService.parse(theirsText);
        LiteCompilationUnit base = baseText == null || baseText.isBlank() ? null
                : JavaLiteParserService.parse(baseText);
        List<MergeSupport.Conflict> conflicts = MergeSupport.parseConflicts(conflictsJson);
        Set<String> crash = MergeSupport.parseStringArray(crashJson);

        List<String> cards = new ArrayList<>();
        for (int i = 0; i < conflicts.size(); i++) {
            MergeSupport.Conflict c = conflicts.get(i);
            boolean isCrash = crash.contains(c.memberKey());
            StringBuilder card = new StringBuilder();
            card.append("CARD ").append(i + 1).append('/').append(conflicts.size()).append('\n');
            card.append("file: ").append(rel).append('\n');
            card.append("member: ").append(c.memberKey()).append('\n');
            card.append("rule: ").append(c.rule()).append('\n');
            if (!c.detail().isBlank()) {
                card.append("detail: ").append(c.detail()).append('\n');
            }
            card.append("crash: ").append(isCrash).append('\n');
            card.append("--- BASE member ---\n").append(MergeSupport.memberSnippet(base, baseText, c.memberKey())).append('\n');
            card.append("--- OURS member (generated) ---\n").append(MergeSupport.memberSnippet(ours, oursText, c.memberKey())).append('\n');
            card.append("--- THEIRS member (user) ---\n").append(MergeSupport.memberSnippet(theirs, theirsText, c.memberKey())).append('\n');
            cards.add(card.toString());
        }
        if (cache != null) {
            // full-class context as compact outlines (signatures only, no bodies) + signature changes
            String outlineBase = base == null ? "" : MergeSupport.outlineOf(base);
            String outlineOurs = MergeSupport.outlineOf(ours);
            String outlineTheirs = MergeSupport.outlineOf(theirs);
            cache.put(MergeSupport.K_OUTLINE_BASE, outlineBase);
            cache.put(MergeSupport.K_OUTLINE_OURS, outlineOurs);
            cache.put(MergeSupport.K_OUTLINE_THEIRS, outlineTheirs);
            List<String> sigChanges = base == null ? List.of() : MergeSupport.signatureChanges(base, ours);
            cache.put(MergeSupport.K_SIG_CHANGES, MergeSupport.stringArrayToJson(sigChanges));
            cache.put(MergeSupport.K_NEEDS_REPAIR, sigChanges.isEmpty() ? "false" : "true");
            long total = outlineBase.length() + outlineOurs.length() + outlineTheirs.length();
            for (String c : cards) {
                total += c.length();
            }
            cache.put(MergeSupport.K_FULL_CONTEXT,
                    total <= MergeSupport.MAX_FULL_CONTEXT_CHARS ? "true" : "false");
            cache.put(MergeSupport.K_CARD_COUNT, String.valueOf(cards.size()));
            for (int i = 0; i < cards.size(); i++) {
                cache.put(MergeSupport.K_CARD + i, cards.get(i));
            }
            cache.put(MergeSupport.K_DIAG, "file=" + rel + " conflicts=" + cards.size()
                    + " crashRegions=" + crash.size());
        }
        CalcResult result = CalcResult.of(kind, cards.isEmpty() ? "no-conflicts" : "diagnosed")
                .status(Status.DONE)
                .score(100)
                .put("count", String.valueOf(cards.size()))
                .put("rel", rel)
                .action(new None());
        if (!cards.isEmpty()) {
            // pro-conflict subloop: one child task per card, subloop "merge_card" (decide per card)
            result.loopAction(new LoopSplit(cards, MergeSupport.LOOP_MERGE_CARD));
        }
        return result;
    }
}
