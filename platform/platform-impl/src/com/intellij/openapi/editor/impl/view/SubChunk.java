// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

/**
 * The part of a {@link LineChunk} in a {@link SubRun}: the whole chunk, or a slice with fixed fragments.
 * The whole chunk gets its fragments from the text layout cache, see {@link TextLayoutCache#ensureLayout}.
 * Not thread-safe.
 */
sealed interface SubChunk permits LineChunk, ChunkSlice {
}
