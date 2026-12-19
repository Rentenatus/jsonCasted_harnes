/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness;

import de.jare.harness.metrics.MetricBucket;
import de.jare.harness.metrics.MetricsStore;
import de.jare.harness.model.CalculatorNode;
import de.jare.harness.model.HarnessModel;
import de.jare.harness.model.Loop;
import de.jare.harness.model.LoopItem;
import de.jare.harness.model.Quest;
import de.jare.harness.model.Slot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * One evolution step (harness.md §7.2): at an evolvable quest, N alternative
 * slot implementations run in parallel over a measuring window (N sample tasks). After
 * the window, two are discarded as soon as one alternative beats the reliability
 * threshold significantly (avg score +15 AND fail rate halved vs. the base). The winner
 * becomes the new base slot in a child version of the lineage; the losers land in the
 * archive (their stats stay in the metrics). Candidates come from the fixed candidate
 * list (main source), rarely two random mutations, optionally ollama-proposed.
 *
 * @author Janusch Rentenatus
 */
public class EvolutionRunner {

    /** Reliability threshold (§7.2): winner must beat base by this score delta … */
    public static final double SCORE_DELTA = 15.0;
    /** … and at most half the base's fail rate. */
    public static final double FAIL_RATE_FACTOR = 0.5;
    /** structureScore weights: fail rate and param errors both weigh 1.0 (§7.2). */
    public static final double STRUCTURE_W_FAIL = 1.0;
    public static final double STRUCTURE_W_PARAM = 1.0;
    /**
     * Thin-data fallback (§7.2): below this sample count the structureScore is noise (a fresh
     * node starts at 0), so candidates are ranked by raw avgScore instead.
     */
    public static final int MIN_SAMPLES = 3;

    public record CandidateResult(Slot slot, double avgScore, double failRate, long samples,
                                  double structureScore) {
    }

    public record Selection(CandidateResult winner, List<CandidateResult> losers, boolean swapped) {
    }

    private final HarnessModel model;
    private final CalculatorFactory factory;

    public EvolutionRunner(HarnessModel model, CalculatorFactory factory) {
        this.model = model;
        this.factory = factory;
    }

    /**
     * Runs the N candidates of an evolvable quest over the sample tasks and selects
     * the winner. Returns null when the quest is not evolvable or has fewer than 2 candidates
     * (base + at least one alternative).
     */
    public Selection run(Kind kind, List<String[]> sampleTasks) {
        Quest quest = model.questFor(kind);
        if (quest == null || !quest.isEvolvable()) {
            return null;
        }
        // N alternatives (generalized §7.2): base slot + all mutation candidates; slots dedicated
        // to a loop item ("<kind>.<itemId>", e.g. "work.supplement") are placeholders, not candidates
        List<Slot> candidates = evolutionCandidates(quest);
        if (candidates.size() < 2) {
            return null;
        }
        List<EvolutionRunner.CandidateResult> results = new ArrayList<>();
        for (Slot slot : candidates) {
            results.add(measure(kind, slot, sampleTasks));
        }
        EvolutionRunner.CandidateResult baseResult = results.stream()
                .filter(r -> r.slot().isBase()).findFirst().orElse(results.get(0));
        EvolutionRunner.CandidateResult winner = baseResult;
        for (EvolutionRunner.CandidateResult r : results) {
            if (r.slot().isBase()) {
                continue;
            }
            // hard reliability gates vs. base (§7.2): score delta AND halved fail rate
            boolean scoreOk = r.avgScore() >= baseResult.avgScore() + SCORE_DELTA;
            boolean failOk = r.failRate() <= baseResult.failRate() * FAIL_RATE_FACTOR + 1e-9;
            // ranking among gate-passers: structureScore when the window is big enough, raw avgScore on thin data
            if (scoreOk && failOk && rankKey(r, sampleTasks.size()) > rankKey(winner, sampleTasks.size())) {
                winner = r;
            }
        }
        List<EvolutionRunner.CandidateResult> losers = new ArrayList<>(results);
        losers.remove(winner);
        return new EvolutionRunner.Selection(winner, losers, !winner.slot().isBase());
    }

    /** Measures one candidate over the sample window, each sample as a fresh run. */
    private CandidateResult measure(Kind kind, Slot slot, List<String[]> sampleTasks) {
        HarnessModel measurementModel = model.copy();
        Quest mq = measurementModel.questFor(kind);
        mq.getSlots().clear();
        mq.addSlot(slot);

        MetricsStore aggregate = new MetricsStore();
        for (String[] spec : sampleTasks) {
            HarnessInstance single = new HarnessInstance(model.getName(), model.getVersion());
            single.newRootTask(single.nextTaskId(), spec[0], spec[1]);
            new HarnessEngine(measurementModel, single, factory).run();
            for (CallLogEntry entry : single.getCallLog()) {
                aggregate.recordCall(entry);
            }
        }
        Map<MetricsStore.Category, MetricBucket> stats = aggregate.stats(slot.getId(), 1);
        MetricBucket score = stats.get(MetricsStore.Category.SCORE);
        MetricBucket fail = stats.get(MetricsStore.Category.FAIL_RATE);
        double avg = score == null ? 0 : score.getAvg();
        double failRate = fail == null || fail.getCount() == 0 ? 0 : fail.getAvg();
        double structure = aggregate.structureScore(slot.getId(), 1, STRUCTURE_W_FAIL, STRUCTURE_W_PARAM);
        return new CandidateResult(slot, avg, failRate, sampleTasks.size(), structure);
    }

    /**
     * Ranking key (§7.2): with enough samples the structureScore decides (it also punishes
     * parameter errors that the raw average ignores); on a thin window (< {@link #MIN_SAMPLES})
     * the structureScore of a fresh node would be 0-noise, so the raw avgScore ranks.
     */
    private static double rankKey(CandidateResult r, int sampleCount) {
        return sampleCount >= MIN_SAMPLES ? r.structureScore() : r.avgScore();
    }

    /**
     * Commits the selection into the lineage: the winner becomes the base slot of a child
     * version; the losers stay archived (their stats remain in the metrics).
     */
    public HarnessLineage.Version commit(HarnessLineage lineage, Kind kind, Selection selection) {
        Slot winnerSlot = selection.winner().slot();
        Slot winnerBase = new Slot(winnerSlot.isBase() ? winnerSlot.getId()
                : winnerSlot.getId().replaceAll("\\.m\\d+$", ".base"))
                .calculator(winnerSlot.getCalculator());
        // N alternatives: the winner becomes the new base, ALL losers are archived (loser.1..loser.N)
        List<Slot> candidates = new ArrayList<>();
        candidates.add(winnerBase);
        int n = 1;
        for (EvolutionRunner.CandidateResult loser : selection.losers()) {
            candidates.add(new Slot("loser." + (n++)).mutation("archived")
                    .calculator(CalculatorNode.atomic(CalculatorNode.IMPL_DETERMINISTIC)));
        }
        return lineage.requestEvolution(kind, candidates,
                "evolution winner " + winnerSlot.getId() + " avg=" + selection.winner().avgScore());
    }

    private List<Slot> evolutionCandidates(Quest quest) {
        // N alternatives: base slot + mutation slots; a slot dedicated to a loop item
        // ("<kind>.<itemId>", e.g. "work.supplement") is a placeholder, not an evolution candidate
        String kindPrefix = quest.getKind().name().toLowerCase() + ".";
        java.util.Set<String> loopItemIds = new java.util.HashSet<>();
        for (Loop loop : model.getLoops().values()) {
            for (LoopItem item : loop.getItems()) {
                loopItemIds.add(item.getId());
            }
        }
        List<Slot> out = new ArrayList<>();
        for (Slot s : quest.getSlots()) {
            if (s.getId().startsWith(kindPrefix) && loopItemIds.contains(s.getId().substring(kindPrefix.length()))) {
                continue;
            }
            out.add(s);
        }
        return out;
    }
}
