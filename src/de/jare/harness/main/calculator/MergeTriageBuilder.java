/* <copyright>
 * Copyright (C) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.main.calculator;

import de.jare.harness.CalculatorBuilder;
import de.jare.harness.CalculatorCreationContext;
import de.jare.harness.HarnessCalculator;
import de.jare.harness.model.Modelclass;

/**
 * The builder of {@link MergeTriageCalculator} - understands {@code "model"} (concrete model,
 * fallback purpose "scoring" - the 12B floor applies), {@code "systemPrompt"} and
 * {@code "emphasisPrompt"}.
 */
public class MergeTriageBuilder implements CalculatorBuilder {

    private String model;
    private String systemPrompt;
    private String emphasisPrompt;

    public MergeTriageBuilder withModel(String model) {
        this.model = model;
        return this;
    }

    public MergeTriageBuilder withSystemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt;
        return this;
    }

    public MergeTriageBuilder withEmphasisPrompt(String emphasisPrompt) {
        this.emphasisPrompt = emphasisPrompt;
        return this;
    }

    @Override
    public CalculatorBuilder withParam(String key, String value) {
        if ("model".equals(key)) {
            withModel(value);
        } else if ("systemPrompt".equals(key)) {
            withSystemPrompt(value);
        } else if ("emphasisPrompt".equals(key)) {
            withEmphasisPrompt(value);
        } else {
            rejectUnknown(key);
        }
        return this;
    }

    @Override
    public HarnessCalculator build(CalculatorCreationContext ctx) {
        Modelclass mc = ctx.modelclassByName(model);
        if (mc == null) {
            mc = ctx.modelclassByPurpose("scoring");
        }
        return new MergeTriageCalculator(ctx.kind(), mc, ctx.providerFor(mc), systemPrompt, emphasisPrompt);
    }
}
