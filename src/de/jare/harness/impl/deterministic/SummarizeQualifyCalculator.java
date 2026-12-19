/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.impl.deterministic;

import de.jare.harness.Answers;
import de.jare.harness.CalcContext;
import de.jare.harness.CalcResult;
import de.jare.harness.HarnessCalculator;
import de.jare.harness.Kind;
import de.jare.harness.Status;
import de.jare.harness.TaskData;

/**
 * The named calculator {@code "summarize.qualify"}: the deterministic SUMMARIZE qualifier.
 * The composing of split sub-answers moved to {@code "gather.together"} (runs right after
 * SPLIT); this calculator only qualifies the current answer: when the iteration's aggregate
 * score (task score, set by EVALUATE) is below the param {@code "caveatBelow"} (default 100),
 * the constant {@code "caveatText"} (from the config) is prepended - e.g. "Not perfect, but
 * the current result is: &lt;answer&gt;". At or above the threshold the answer passes through
 * unchanged (quasi no-op). No model call.
 *
 * The (possibly qualified) answer lands in workCache {@code "summary"} and in the payload, so
 * CLOSE/the pane show the qualified text.
 *
 * @author Janusch Rentenatus
 */
public class SummarizeQualifyCalculator implements HarnessCalculator {

    public static final String DEFAULT_CAVEAT_BELOW = "100";
    public static final String DEFAULT_CAVEAT_TEXT = "Not perfect, but the current result is: ";

    private final Kind kind;
    private final int caveatBelow;
    private final String caveatText;

    public SummarizeQualifyCalculator(Kind kind, int caveatBelow, String caveatText) {
        this.kind = kind;
        this.caveatBelow = caveatBelow;
        this.caveatText = caveatText == null || caveatText.isBlank() ? DEFAULT_CAVEAT_TEXT : caveatText;
    }

    @Override
    public Kind kind() {
        return kind;
    }

    @Override
    public CalcResult calculate(CalcContext ctx) {
        String answer = ctx.workCache() == null ? null : ctx.workCache().get("summary");
        if (answer == null || answer.isBlank()) {
            // leaf task: the WORK calculator's real answer (payload "answer"), like CLOSE does
            for (int i = ctx.task().getCalls().size() - 1; i >= 0; i--) {
                TaskData.CalcCall c = ctx.task().getCalls().get(i);
                if ("WORK".equalsIgnoreCase(c.getKind())) {
                    String a = c.getPayload().get("answer");
                    if (a != null && !a.isBlank()) {
                        answer = a;
                        break;
                    }
                }
            }
        }
        if (answer == null || answer.isBlank()) {
            answer = Answers.answerOf(ctx.task());
        }
        Integer score = ctx.task().getScore();
        boolean caveat = score != null && score < caveatBelow
                && answer != null && !answer.isBlank();
        String out = answer == null ? "" : (caveat ? caveatText + answer : answer);
        if (ctx.workCache() != null && !out.isBlank()) {
            ctx.workCache().put("summary", out);
        }
        return CalcResult.of(kind, caveat ? "qualified" : "passthrough")
                .status(Status.DONE)
                .put("summary", out)
                .put("artifact", out)
                .put("caveat", String.valueOf(caveat));
    }
}
