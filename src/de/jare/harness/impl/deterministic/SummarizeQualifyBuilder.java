/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.impl.deterministic;

import de.jare.harness.CalculatorBuilder;
import de.jare.harness.CalculatorCreationContext;
import de.jare.harness.HarnessCalculator;

/**
 * The builder of {@link SummarizeQualifyCalculator} ({@code "summarize.qualify"}) -
 * deterministic, params: {@code "caveatBelow"} (score threshold, default 100) and
 * {@code "caveatText"} (the constant caveat annotation, from the config JSON).
 *
 * @author Janusch Rentenatus
 */
public class SummarizeQualifyBuilder implements CalculatorBuilder {

    private int caveatBelow = Integer.parseInt(SummarizeQualifyCalculator.DEFAULT_CAVEAT_BELOW);
    private String caveatText = SummarizeQualifyCalculator.DEFAULT_CAVEAT_TEXT;

    @Override
    public CalculatorBuilder withParam(String key, String value) {
        if ("caveatBelow".equals(key)) {
            caveatBelow = Integer.parseInt(value.trim());
        } else if ("caveatText".equals(key)) {
            caveatText = value;
        } else {
            return rejectUnknown(key);
        }
        return this;
    }

    @Override
    public HarnessCalculator build(CalculatorCreationContext ctx) {
        return new SummarizeQualifyCalculator(ctx.kind(), caveatBelow, caveatText);
    }
}
