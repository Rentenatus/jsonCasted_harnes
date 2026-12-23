/* <copyright>
 * Copyright (C) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.merge;

import de.jare.harness.HarnessInstance;
import de.jare.harness.HarnessService;
import de.jare.harness.main.calculator.MergeSupport;
import de.jare.jsoncasted.gen.engine.MergeAgent;
import de.jare.jsoncasted.gen.engine.MergeAgentRequest;
import de.jare.jsoncasted.gen.engine.MergeEngine;
import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The harnes implementation of the jc {@link MergeAgent} SPI (wjj generator-as-model.md §6.4 f):
 * harness depends on jc, never the reverse. {@link #resolveOpenConflicts} transports the jc
 * {@link MergeAgentRequest} into a harness run of the loop {@code "merge"}
 * ({@code assets/harness/harness-model.json}): the payload goes into the WorkCache
 * ({@code merge.*} keys, {@link MergeSupport}), the loop diagnoses (cards) → splits one subloop
 * {@code "merge_card"} per conflict → decides (LLM) → applies → verifies. The resolved full file
 * text is read back from {@code merge.result}; when the run produced nothing (abort), null is
 * returned and the jc MergeEngine keeps its deterministic KEEP_USER result.
 *
 * <p>Register once on the jc side: {@code MergeEngine.setMergeAgent(HarnessMergeAgent.install(projectDir))}.
 *
 * @author Janusch Rentenatus
 */
public class HarnessMergeAgent implements MergeAgent {

    public static final String TASK_TYPE = "MERGE_FILE";

    private final File projectDir;

    public HarnessMergeAgent(File projectDir) {
        this.projectDir = projectDir;
    }

    /** Registers this agent as the jc default (whitebox) and returns it. */
    public static HarnessMergeAgent install(File projectDir) {
        HarnessMergeAgent agent = new HarnessMergeAgent(projectDir);
        MergeEngine.setMergeAgent(agent);
        return agent;
    }

    @Override
    public String resolveOpenConflicts(MergeAgentRequest request) {
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put(MergeSupport.K_REL, request.relativePath());
        payload.put(MergeSupport.K_BASE, request.baseText() == null ? "" : request.baseText());
        payload.put(MergeSupport.K_OURS, request.oursText());
        payload.put(MergeSupport.K_THEIRS, request.theirsText());
        payload.put(MergeSupport.K_MERGED, request.mergedSoFar());
        payload.put(MergeSupport.K_CONFLICTS, MergeSupport.conflictsToJson(request.openConflicts()));
        payload.put(MergeSupport.K_CRASH, MergeSupport.stringArrayToJson(request.crashPaths()));
        payload.put(MergeSupport.K_NOTE, request.note() == null ? "" : request.note());
        try {
            HarnessService service = new HarnessService(projectDir);
            HarnessInstance instance = service.runTask(TASK_TYPE, "merge " + request.relativePath(),
                    MergeSupport.LOOP_MERGE, payload);
            if (instance == null || service.getLastMemoryQuest() == null) {
                return null;
            }
            String result = service.getLastMemoryQuest().getWorkCache().get(MergeSupport.K_RESULT);
            return result == null || result.isBlank() ? null : result;
        } catch (Exception e) {
            // agent-internal failure -> decline, jc keeps the deterministic result
            return null;
        }
    }
}
