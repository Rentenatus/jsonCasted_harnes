/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.impl.deterministic;

import de.jare.harness.CalcContext;
import de.jare.harness.CalcResult;
import de.jare.harness.HarnessCalculator;
import de.jare.harness.Kind;
import de.jare.harness.Status;

/**
 * The named calculator {@code "noop"}: a placeholder that does NOTHING - DONE "noop", no model
 * call, no side effects. Used for loop items that are already in the config but whose slot is
 * only a placeholder (e.g. the {@code "supplement"} item selecting slot {@code "work.supplement"}).
 *
 * @author Janusch Rentenatus
 */
public class NoopCalculator implements HarnessCalculator {

    private final Kind kind;

    public NoopCalculator(Kind kind) {
        this.kind = kind;
    }

    @Override
    public Kind kind() {
        return kind;
    }

    @Override
    public CalcResult calculate(CalcContext ctx) {
        return CalcResult.of(kind, "noop").status(Status.DONE);
    }
}
