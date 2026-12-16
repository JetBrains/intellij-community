// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import org.jetbrains.annotations.NotNull;

/**
 * A part of a {@link LineChunk} with fixed fragments, see {@link LineChunk#subChunk}.
 * The text layout cache does not keep it. Thread-safe.
 *
 * @param fragments the fragments of the part in logical order. The array never changes.
 */
record ChunkSlice(LineFragment @NotNull [] fragments) implements SubChunk {
}
