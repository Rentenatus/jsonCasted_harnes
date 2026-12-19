/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.main.calculator;

import de.jare.harness.CalculatorBuilder;
import de.jare.harness.CalculatorCreationContext;
import de.jare.harness.HarnessCalculator;
import de.jare.harness.model.Modelclass;

/**
 * The builder of {@link GatherTogetherCalculator} ({@code "gather.together"}) - same params as
 * {@link SummarizeComposeBuilder}: {@code "model"} and {@code "systemPrompt"}.
 *
 * @author Janusch Rentenatus
 */
public class GatherTogetherBuilder extends SummarizeComposeBuilder {

    @Override
    public HarnessCalculator build(CalculatorCreationContext ctx) {
        Modelclass mc = ctx.modelclassByName(model);
        if (mc == null) {
            mc = ctx.modelclassByPurpose("plan");
        }
        return new GatherTogetherCalculator(ctx.kind(), mc, ctx.providerFor(mc), systemPrompt);
    }
}
