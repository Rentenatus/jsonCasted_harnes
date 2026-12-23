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
import de.jare.javaparser.lite.JavaLiteParserService;
import de.jare.javaparser.lite.merge.LiteDiagnostics;

/**
 * The named calculator {@code "merge.verify"} (kind MERGE_VERIFY, deterministic) - EXECUTE item of the
 * loop {@code "merge"} after merge.apply. Re-parses {@code merge.result} with the jc lite parser;
 * on unit-level errors it throws (DOMAIN) so the loop's CATCH runs merge.fallback - the resolved
 * file is only handed back to jc when it parses. (The jc MergeEngine re-parses the agent result once
 * more before writing; this is the in-loop guard.)
 *
 * @author Janusch Rentenatus
 */
public class MergeVerifyCalculator implements HarnessCalculator {

    private final Kind kind;

    public MergeVerifyCalculator(Kind kind) {
        this.kind = kind;
    }

    @Override
    public Kind kind() {
        return kind;
    }

    @Override
    public CalcResult calculate(CalcContext ctx) {
        String result = ctx.workCache() == null ? null : ctx.workCache().get(MergeSupport.K_RESULT);
        if (result == null || result.isBlank()) {
            throw new HarnessException(HarnessException.Type.LIMIT,
                    "merge.verify: merge.result missing in work cache");
        }
        if (LiteDiagnostics.hasUnitErrors(JavaLiteParserService.parse(result))) {
            throw new HarnessException(HarnessException.Type.LIMIT,
                    "merge.verify: resolved merge result has unit-level parse errors - CATCH/fallback applies");
        }
        return CalcResult.of(kind, "verified").status(Status.DONE).score(100).put("verified", "true");
    }
}
