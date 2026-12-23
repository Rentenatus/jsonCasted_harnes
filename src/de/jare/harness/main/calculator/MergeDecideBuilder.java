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
 * The builder of {@link MergeDecideCalculator} - understands {@code "model"} (concrete model,
 * fallback purpose "investigation"), {@code "systemPrompt"} and {@code "emphasisPrompt"}.
 */
public class MergeDecideBuilder implements CalculatorBuilder {

    private String model;
    private String systemPrompt;
    private String emphasisPrompt;

    /** Typed setter: the concrete model, e.g. "nemotron3:33b". */
    public MergeDecideBuilder withModel(String model) {
        this.model = model;
        return this;
    }

    /** Typed setter: the decider system prompt. */
    public MergeDecideBuilder withSystemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt;
        return this;
    }

    /** Typed setter: appended for one retry on non-JSON answers. */
    public MergeDecideBuilder withEmphasisPrompt(String emphasisPrompt) {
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
            mc = ctx.modelclassByPurpose("investigation");
        }
        return new MergeDecideCalculator(ctx.kind(), mc, ctx.providerFor(mc), systemPrompt, emphasisPrompt);
    }
}
