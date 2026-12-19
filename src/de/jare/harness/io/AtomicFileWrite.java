/* <copyright>
 * Copyright (c) 2026, Janusch Rentenatus. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 * </copyright>
 */
package de.jare.harness.io;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Atomic persistence for all harness files (harness.md §5): write-temp-rename -
 * the content lands in a temp file next to the target which is then atomically moved
 * over the target, so a crash never leaves a half-written harness.json / lineage.json /
 * metrics.json / RAG file behind.
 *
 * <p>The implementation lives in jsonCasted ({@link de.jare.jsoncasted.io.AtomicFileWrite})
 * since the streaming + MAX_OUTPUT_BYTES guard + temp-rename fix (model-editor.md §1.2);
 * this class only keeps the harness API and delegates.
 *
 * @author Janusch Rentenatus
 */
public final class AtomicFileWrite {

    private AtomicFileWrite() {
    }

    public static void writeString(Path target, String content) throws IOException {
        de.jare.jsoncasted.io.AtomicFileWrite.writeString(target, content);
    }

    /**
     * Streaming variant: the JsonNode is written directly to the temp file (never as one
     * big string in the heap - the size guard of JsonNodeWriter still applies), then
     * atomically moved over the target.
     */
    public static void writeNode(Path target, de.jare.jsoncasted.lang.JsonNode node) throws IOException {
        de.jare.jsoncasted.io.AtomicFileWrite.writeNode(target, node);
    }
}
