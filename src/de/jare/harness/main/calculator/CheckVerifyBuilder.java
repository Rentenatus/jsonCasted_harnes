/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.main.calculator;

import de.jare.harness.CalculatorBuilder;
import de.jare.harness.CalculatorCreationContext;
import de.jare.harness.HarnessCalculator;
import de.jare.harness.HarnessException;
import de.jare.harness.model.Modelclass;

/**
 * The builder of {@link CheckVerifyCalculator} - understands exactly its params:
 * {@code "model"} (fallback purpose "evaluation"), {@code "systemPrompt"} (the
 * close-verification prompt with {data.userPrompt}/{data.answer}/{data.evaluation}/
 * {data.supplement} placeholders; config level only) and {@code "minProgress"} (int 0..100,
 * default {@link CheckVerifyCalculator#DEFAULT_MIN_PROGRESS}; below it an unsolved iteration
 * throws to CATCH instead of retrying - a config param so evolution can mutate it).
 *
 * @author Janusch Rentenatus
 */
public class CheckVerifyBuilder implements CalculatorBuilder {

    private String model;
    private String systemPrompt;
    private Integer minProgress;

    /** Typed setter: the concrete model, e.g. "glm-4.7-flash:latest". */
    public CheckVerifyBuilder withModel(String model) {
        this.model = model;
        return this;
    }

    /** Typed setter: the system prompt of the close verification. */
    public CheckVerifyBuilder withSystemPrompt(String systemPrompt) {
        this.systemPrompt = systemPrompt;
        return this;
    }

    /** Typed setter: minimum progress (0..100) per iteration before CHECK throws to CATCH. */
    public CheckVerifyBuilder withMinProgress(Integer minProgress) {
        this.minProgress = minProgress;
        return this;
    }

    @Override
    public CalculatorBuilder withParam(String key, String value) {
        if ("model".equals(key)) {
            withModel(value);
        } else if ("systemPrompt".equals(key)) {
            withSystemPrompt(value);
        } else if ("minProgress".equals(key)) {
            try {
                withMinProgress(Integer.valueOf(value.trim()));
            } catch (NumberFormatException e) {
                throw new HarnessException(HarnessException.Type.PARAMETER,
                        "minProgress is not an int: \"" + value + "\"", "minProgress", e);
            }
        } else {
            rejectUnknown(key);
        }
        return this;
    }

    @Override
    public HarnessCalculator build(CalculatorCreationContext ctx) {
        Modelclass mc = ctx.modelclassByName(model);
        if (mc == null) {
            mc = ctx.modelclassByPurpose("evaluation");
        }
        int mp = minProgress == null ? CheckVerifyCalculator.DEFAULT_MIN_PROGRESS
                : Math.max(0, Math.min(100, minProgress));
        return new CheckVerifyCalculator(ctx.kind(), mc, ctx.providerFor(mc), systemPrompt, mp);
    }
}
