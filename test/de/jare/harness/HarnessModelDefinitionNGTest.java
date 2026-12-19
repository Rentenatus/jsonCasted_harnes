/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness;

import de.jare.harness.io.HarnessModelCodec;
import de.jare.harness.io.def.HarnessModelBeanConverter;
import de.jare.harness.io.def.HarnessModelBeans.HarnessModelBean;
import de.jare.harness.io.def.JsonHarnessModelDefinition;
import de.jare.harness.model.HarnessModel;
import de.jare.jsoncasted.io.JsonParser;
import de.jare.jsoncasted.io.convertservice.WoodResolution;
import de.jare.jsoncasted.item.builder.JsonBuilder;
import java.io.File;
import org.testng.Assert;
import org.testng.annotations.Test;

/**
 * Test for the JsonItemDefinition binding of harness-model.json (harness.md §5):
 * the bundled asset parses through the model definition (WJJ-tree-editable), builds into
 * beans, and converts to the same runtime model as the plain codec.
 *
 * @author Janusch Rentenatus
 */
public class HarnessModelDefinitionNGTest {

    @Test
    public void testBundledAssetParsesThroughDefinitionAndConverts() throws Exception {
        File asset = new File("assets/harness/harness-model.json");
        JsonHarnessModelDefinition def = JsonHarnessModelDefinition.INSTANCE;

        // the definition itself must be valid
        Assert.assertFalse(def.validateDefinition().hasErrors(), "definition must validate");

        WoodResolution reso = JsonParser.parse(asset, def, def.getRootClass());
        Assert.assertFalse(reso.hasExceptions(), "asset must parse without exceptions: "
                + reso.getUnmodifiableExceptions());
        HarnessModelBean bean = (HarnessModelBean) JsonBuilder.buildInstance(
                def.getModel(), true, reso.getAnswer());

        HarnessModel viaDefinition = HarnessModelBeanConverter.toModel(bean);
        HarnessModel viaCodec = HarnessModelCodec.load(asset);

        Assert.assertEquals(viaDefinition.getName(), viaCodec.getName());
        Assert.assertEquals(viaDefinition.getVersion(), viaCodec.getVersion());
        Assert.assertEquals(viaDefinition.getModelclasses().size(), viaCodec.getModelclasses().size());
        // 4 resolve slots + the "work.supplement" noop placeholder slot
        Assert.assertEquals(viaDefinition.questFor(Kind.WORK).getSlots().size(), 5);
        Assert.assertEquals(viaDefinition.questFor(Kind.WORK).getSlots().get(4).getId(), "work.supplement");
        Assert.assertEquals(viaDefinition.questFor(Kind.WORK).getSlots().get(4).getCalculator().getCalculator(), "noop");
        Assert.assertEquals(viaDefinition.questFor(Kind.WORK).getSlots().get(1).getMutation(), "Mutation-Resolve-01");
        Assert.assertTrue(viaDefinition.questFor(Kind.WORK).getSlots().get(1).getCalculator().isPuzzle());
        Assert.assertEquals(viaDefinition.questFor(Kind.WORK).getSlots().get(1).getCalculator()
                .getChildren().size(), 2);
        Assert.assertEquals(viaDefinition.getMaxIterations(), viaCodec.getMaxIterations());
        Assert.assertEquals(viaDefinition.getPromptBudgets(), viaCodec.getPromptBudgets());
        // SUMMARIZE: only the deterministic qualify slot remains (compose moved to SPLIT's split.gather)
        Assert.assertEquals(viaDefinition.questFor(Kind.SUMMARIZE).getSlots().size(), 1);
        Assert.assertEquals(viaDefinition.questFor(Kind.SUMMARIZE).getSlots().get(0).getId(), "summarize.summarize");
        Assert.assertEquals(viaDefinition.questFor(Kind.SUMMARIZE).getSlots().get(0).getCalculator().getCalculator(), "summarize.qualify");
        // SPLIT quest: ONE base slot (puzzle); gather.together is the LAST puzzle child
        java.util.List<de.jare.harness.model.Slot> splitSlots = viaDefinition.questFor(Kind.SPLIT).getSlots();
        Assert.assertEquals(splitSlots.size(), 1);
        de.jare.harness.model.CalculatorNode splitBase = splitSlots.get(0).getCalculator();
        Assert.assertTrue(splitBase.isPuzzle(), "SPLIT base slot is a puzzle");
        java.util.List<String> splitChildren = new java.util.ArrayList<>();
        for (de.jare.harness.model.CalculatorNode c : splitBase.getChildren()) {
            splitChildren.add(c.getCalculator());
        }
        Assert.assertEquals(splitChildren.get(splitChildren.size() - 1), "gather.together",
                "gather.together is the LAST child of the SPLIT puzzle: " + splitChildren);
        // main loop: NO gather item - SPLIT is self-contained; summarize without skipAfter (qualifies after split)
        java.util.List<String> mainIds = new java.util.ArrayList<>();
        for (de.jare.harness.model.LoopItem it : viaDefinition.getLoop("main").getItems()) {
            mainIds.add(it.getId());
        }
        Assert.assertFalse(mainIds.contains("gather"), "no gather loop item - it lives in the SPLIT quest");
        Assert.assertEquals(mainIds.get(2), "split");
        Assert.assertEquals(mainIds.get(3), "complete");
        de.jare.harness.model.LoopItem mainSummarize = viaDefinition.getLoop("main").getItems().stream()
                .filter(i -> i.getId().equals("summarize")).findFirst().orElseThrow();
        Assert.assertTrue(mainSummarize.getSkipAfter() == null || mainSummarize.getSkipAfter().isEmpty(),
                "main summarize must not be skipped after split anymore");
    }
}
