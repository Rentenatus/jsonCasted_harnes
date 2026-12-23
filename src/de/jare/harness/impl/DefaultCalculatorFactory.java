/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.impl;

import de.jare.harness.CalculatorFactory;
import de.jare.harness.HarnessCalculator;
import de.jare.harness.Kind;
import de.jare.harness.impl.deterministic.DeterministicCalculators;
import de.jare.harness.impl.deterministic.NoopBuilder;
import de.jare.harness.impl.deterministic.PrintQuestsBuilder;
import de.jare.harness.impl.deterministic.SummarizeQualifyBuilder;
import de.jare.harness.model.CalculatorNode;
import de.jare.harness.model.HarnessModel;
import de.jare.harness.model.Modelclass;
import java.util.HashMap;
import java.util.Map;

/**
 * Default factory (harness.md §2, §5): {@code impl: "deterministic"} maps to
 * the deterministic calculators, {@code impl: "ai"} resolves the {@code modelclass}
 * through the model's modelclasses map and binds the registered provider.
 *
 * @author Janusch Rentenatus
 */
public class DefaultCalculatorFactory implements CalculatorFactory {

    private final HarnessModel model;
    private final Map<String, ModelProvider> providers = new HashMap<>();
    private final Map<String, de.jare.harness.rag.EmbeddingProvider> embeddingProviders = new HashMap<>();
    private final de.jare.harness.CalculatorRegistry registry = new de.jare.harness.CalculatorRegistry();

    public DefaultCalculatorFactory(HarnessModel model) {
        this.model = model;
        registerNamedDefaults();
    }

    public de.jare.harness.CalculatorRegistry getRegistry() {
        return registry;
    }

    public DefaultCalculatorFactory registerNamed(String name, java.util.function.Supplier<de.jare.harness.CalculatorBuilder> builderSupplier) {
        registry.register(name, builderSupplier);
        return this;
    }

    /**
     * Built-in named calculators - registered as builder suppliers only. The factory fills each
     * builder with the config params via the CalculatorBuilder interface and builds; it never
     * knows a calculator's internals.
     */
    private void registerNamedDefaults() {
        registerNamed("scoring.countQuests", de.jare.harness.main.calculator.ScoringCountQuestsBuilder::new);
        registerNamed("askai.decompose", de.jare.harness.main.calculator.AskAiDecomposeBuilder::new);
        registerNamed("work.answer", de.jare.harness.main.calculator.WorkAnswerBuilder::new);
        registerNamed("summarize.compose", de.jare.harness.main.calculator.SummarizeComposeBuilder::new);
        registerNamed("gather.together", de.jare.harness.main.calculator.GatherTogetherBuilder::new);
        registerNamed("summarize.qualify", SummarizeQualifyBuilder::new);
        registerNamed("complete.check", de.jare.harness.main.calculator.CompleteCheckBuilder::new);
        registerNamed("evaluate.score", de.jare.harness.main.calculator.EvaluateScoreBuilder::new);
        registerNamed("evaluate.progress", de.jare.harness.main.calculator.EvaluateProgressBuilder::new);
        registerNamed("evaluate.aggregate", de.jare.harness.main.calculator.EvaluateAggregateBuilder::new);
        registerNamed("check.verify", de.jare.harness.main.calculator.CheckVerifyBuilder::new);
        registerNamed("printig", PrintQuestsBuilder::new);
        registerNamed("noop", NoopBuilder::new);
        registerNamed("skill.collect", de.jare.harness.main.calculator.SkillCollectBuilder::new);
        registerNamed("skill.match", de.jare.harness.main.calculator.SkillMatchBuilder::new);
        registerNamed("guard.check", de.jare.harness.main.calculator.GuardCheckBuilder::new);
        registerNamed("merge.diagnose", de.jare.harness.main.calculator.MergeDiagnoseBuilder::new);
        registerNamed("merge.decide", de.jare.harness.main.calculator.MergeDecideBuilder::new);
        registerNamed("merge.apply", de.jare.harness.main.calculator.MergeApplyBuilder::new);
        registerNamed("merge.verify", de.jare.harness.main.calculator.MergeVerifyBuilder::new);
        registerNamed("merge.fallback", de.jare.harness.main.calculator.MergeFallbackBuilder::new);
        registerNamed("merge.repair", de.jare.harness.main.calculator.MergeRepairBuilder::new);
        registerNamed("merge.triage", de.jare.harness.main.calculator.MergeTriageBuilder::new);
        registerNamed("guard.escalate", de.jare.harness.main.calculator.GuardEscalateBuilder::new);
    }

    /** Register a provider, keyed by provider name (e.g. "ollama"). */
    public DefaultCalculatorFactory registerProvider(String key, ModelProvider provider) {
        providers.put(key, provider);
        return this;
    }

    public ModelProvider provider(String key) {
        return providers.get(key);
    }

    /** Registers a custom embedding provider for a rag model name (tests, host wiring). */
    public DefaultCalculatorFactory registerEmbeddingProvider(String modelName,
            de.jare.harness.rag.EmbeddingProvider ep) {
        embeddingProviders.put(modelName, ep);
        return this;
    }

    /**
     * The embedding provider for a {@code purpose: "rag"} modelclass: a custom registered
     * provider wins, then an ollama-backed {@link de.jare.harness.impl.ollama.OllamaEmbeddingProvider}
     * when the registered provider is an {@link de.jare.harness.impl.ollama.OllamaProvider},
     * else the deterministic hash embedding. The RAG store is keyed by {@code modelName()},
     * so two rag models get two separate stores (§11).
     */
    public de.jare.harness.rag.EmbeddingProvider embeddingProviderFor(Modelclass mc) {
        if (mc != null) {
            de.jare.harness.rag.EmbeddingProvider custom = embeddingProviders.get(mc.getModel());
            if (custom != null) {
                return custom;
            }
            if (mc.isSystem()) {
                // declared deterministic rag fallback (provider "system"): the hash embedding,
                // keyed by the declared model name so its store is persisted under it
                return de.jare.harness.rag.EmbeddingProvider.hashEmbedding(mc.getModel());
            }
            if ("ollama".equals(mc.getProvider())) {
                ModelProvider p = providers.get("ollama");
                if (p instanceof de.jare.harness.impl.ollama.OllamaProvider op) {
                    return new de.jare.harness.impl.ollama.OllamaEmbeddingProvider(op.getBaseUrl(), mc.getModel());
                }
            }
        }
        return de.jare.harness.rag.EmbeddingProvider.hashEmbedding();
    }

    @Override
    public HarnessCalculator createAtomic(CalculatorNode node, Kind kind) {
        // a named calculator wins over impl: "calculator": "scoring.countQuests"
        if (node.getCalculator() != null) {
            HarnessCalculator named = registry.create(node.getCalculator(),
                    new de.jare.harness.CalculatorCreationContext(kind, model, this), node.getParams());
            if (named != null) {
                return named;
            }
        }
        String impl = node.getImpl() == null ? CalculatorNode.IMPL_DETERMINISTIC : node.getImpl();
        if (CalculatorNode.IMPL_AI.equals(impl)) {
            Modelclass mc = node.getModelclass() == null ? null : model.modelclass(node.getModelclass());
            if (mc != null && mc.isSystem()) {
                // provider "system" = built-in deterministic fallback as a declared model:
                // no LLM call, the deterministic calculator of the kind answers
                return DeterministicCalculators.forKind(kind);
            }
            ModelProvider provider = mc == null ? null
                    : providers.get(mc.getProvider() == null ? "ollama" : mc.getProvider());
            return new AiCalculator(kind, mc, provider);
        }
        return DeterministicCalculators.forKind(kind);
    }
}
