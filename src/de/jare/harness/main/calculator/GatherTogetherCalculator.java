/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.main.calculator;

import de.jare.harness.impl.ModelProvider;
import de.jare.harness.model.Modelclass;

/**
 * The named calculator {@code "gather.together"}: the GATHER step at the end of a SPLIT.
 * It composes the sub-answers of the newest split generation into ONE readable final answer
 * with a genAI model - this is the complete content of the old {@code summarize.compose}
 * (which it extends), so the composed sentence lands in workCache {@code "summary"} right
 * after the split, and EVALUATE/CHECK of the SAME iteration already score/verify it
 * (they read the answer from workCache {@code "summary"} first).
 *
 * Wiring: the LAST child of the SPLIT quest's base slot puzzle (kind SPLIT) - the engine runs
 * it via {@code runSplitGather} right after the N subloops returned, so EVALUATE/CHECK of the
 * SAME loop iteration already see the composed answer. No loop item needed. When nothing
 * split, the calculator is a no-op ("skipped", no children).
 *
 * SUMMARIZE itself became the deterministic qualifier {@code "summarize.qualify"}.
 *
 * @author Janusch Rentenatus
 */
public class GatherTogetherCalculator extends SummarizeComposeCalculator {

    public GatherTogetherCalculator(de.jare.harness.Kind kind, Modelclass modelclass,
                                    ModelProvider provider, String systemPrompt) {
        super(kind, modelclass, provider, systemPrompt);
    }
}
