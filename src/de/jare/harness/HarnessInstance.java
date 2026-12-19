/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness;

import de.jare.harness.metrics.MetricsStore;
import de.jare.harness.rag.EmbeddingProvider;
import de.jare.harness.rag.RagStore;
import de.jare.tree.control.Orator;
import java.util.ArrayList;
import java.util.List;

/**
 * The running harness instance (harness.md §5): task tree + call log +
 * counters, referencing exactly one model version. Lives locally in the project at
 * {@code <projekt>/.wood/harness.json}; the trained master analogously under
 * {@code ~/.wood/harness/}. Persistence via write-temp-rename is added with the
 * JSON loader; this skeleton keeps the instance in memory.
 *
 * @author Janusch Rentenatus
 */
public class HarnessInstance {

    private final String modelName;
    private final String modelVersion;
    private java.io.File projectRoot;   // sandbox root for the fs.* tools (§13)
    private TaskData root;   // the task tree as plain data (§3, JSON is its persistence shape)
    // weak orator (jsonCasted Orator, §18.6); rootForwarder is a field so the root registration never GCs
    private final Orator<java.util.function.Consumer<TaskData>> changeListeners = new Orator<>();
    private final java.util.function.Consumer<TaskData> rootForwarder = this::notifyChange;
    private long nextTaskId = 1;
    private long nextAufrufId = 1;
    private final List<CallLogEntry> callLog = new ArrayList<>();
    private final MetricsStore metrics = new MetricsStore();
    private MetricsStore globalMetrics;   // ~/.wood/harness/metrics.json aggregate (§8) - optional, read priors + accumulate
    private final java.util.Map<String, RagStore> rags = new java.util.LinkedHashMap<>();   // per rag model name, §11

    public HarnessInstance(String modelName, String modelVersion) {
        this.modelName = modelName;
        this.modelVersion = modelVersion;
    }

    public String getModelName() {
        return modelName;
    }

    public String getModelVersion() {
        return modelVersion;
    }

    public java.io.File getProjectRoot() {
        return projectRoot;
    }

    public void setProjectRoot(java.io.File projectRoot) {
        this.projectRoot = projectRoot;
    }

    /** Change listener on the task tree - fires for the root and every descendant (bubble-up). Held weakly (§18.6). */
    public void addChangeListener(java.util.function.Consumer<TaskData> listener) {
        changeListeners.addListener(listener);
    }

    private void notifyChange(TaskData t) {
        changeListeners.say((level, l) -> l.accept(t));
    }

    /** Adopts a loaded root task (codec). */
    public void adoptRoot(TaskData root) {
        setRoot(root);
    }

    /** Creates the root task of this instance's task tree. */
    public TaskData newRootTask(long id, String taskType, String title) {
        return setRoot(TaskData.create(id, taskType, title));
    }

    public TaskData getRoot() {
        return root;
    }

    public TaskData setRoot(TaskData root) {
        this.root = root;
        if (root != null) {
            root.addChangeListener(rootForwarder);
        }
        return root;
    }

    /**
     * Persisted counter (§6): after a WJJ restart the persisted nextId is loaded,
     * never re-scanned; defensively we also honor the highest id seen in tree + log.
     */
    public long nextTaskId() {
        return nextTaskId++;
    }

    public long nextAufrufId() {
        return nextAufrufId++;
    }

    public long getNextTaskId() {
        return nextTaskId;
    }

    public long getNextAufrufId() {
        return nextAufrufId;
    }

    /** Defensive max(): nextId = max(persisted nextId, highest id in tree + log) + 1 basis. */
    public void reconcileIds(long maxTaskIdSeen, long maxAufrufIdSeen) {
        if (maxTaskIdSeen >= nextTaskId) {
            nextTaskId = maxTaskIdSeen + 1;
        }
        if (maxAufrufIdSeen >= nextAufrufId) {
            nextAufrufId = maxAufrufIdSeen + 1;
        }
    }

    public void logCall(CallLogEntry entry) {
        callLog.add(entry);
        metrics.recordCall(entry);
        if (globalMetrics != null) {
            globalMetrics.recordCall(entry); // global aggregate: accumulate only, never events (§8)
        }
    }

    /** The aggregated M x 3 metrics of this instance (§6, §8). */
    public MetricsStore getMetrics() {
        return metrics;
    }

    /** The global aggregate from {@code ~/.wood/harness/metrics.json} (§8); null when not wired. */
    public MetricsStore getGlobalMetrics() {
        return globalMetrics;
    }

    public void setGlobalMetrics(MetricsStore globalMetrics) {
        this.globalMetrics = globalMetrics;
    }

    /**
     * The project-local RAG stores (§11), keyed by {@link EmbeddingProvider#modelName()}:
     * two rag models get two separate stores (two "DBs"), each persisted under its own
     * file. Created on first use with the given embedder.
     */
    public RagStore getRag(EmbeddingProvider embedder) {
        return rags.computeIfAbsent(embedder.modelName(), k -> new RagStore(embedder));
    }

    /** The default store (hash embedding). */
    public RagStore getRag() {
        return rags.computeIfAbsent(EmbeddingProvider.hashEmbedding().modelName(),
                k -> new RagStore(EmbeddingProvider.hashEmbedding()));
    }

    /** All rag stores by model name. */
    public java.util.Map<String, RagStore> getRags() {
        return rags;
    }

    /** Registers a store under its own model name (persistence, §11). */
    public void setRag(RagStore rag) {
        if (rag != null) {
            rags.put(rag.getModelName(), rag);
        }
    }

    /** Registers a loaded store under its model name (persistence, §11). */
    public void setRag(String modelName, RagStore store) {
        rags.put(modelName, store);
    }

    public List<CallLogEntry> getCallLog() {
        return callLog;
    }
}
