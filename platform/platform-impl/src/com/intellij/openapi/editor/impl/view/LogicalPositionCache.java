// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.diagnostic.Dumpable;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.ex.DocumentEx;
import com.intellij.openapi.editor.ex.PrioritizedDocumentListener;
import com.intellij.openapi.editor.impl.EditorDocumentPriorities;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.VisibleForTesting;

import static com.intellij.diagnostic.ControlFlowExceptionsKt.rethrowControlFlowException;

/**
 * Caches information allowing faster offset<->logicalPosition conversions even for long lines.
 * Requests for conversion can be made without read action, document changes and cache invalidation should be done in EDT.
 */
@ApiStatus.Internal
public final class LogicalPositionCache implements PrioritizedDocumentListener, Disposable, Dumpable {
  private static final Logger LOG = Logger.getInstance(LogicalPositionCache.class);

  private volatile LogicalPositionCacheNew cache;
  private final DocumentEx document;
  private final Runnable throwEditorDisposed;

  LogicalPositionCache(@NotNull DocumentEx document, @NotNull Runnable throwEditorDisposed) {
    this.cache = new LogicalPositionCacheNew(document.getDocumentText(), -1);
    this.document = document;
    this.throwEditorDisposed = throwEditorDisposed;
    document.addDocumentListener(this, this);
  }

  @NotNull LogicalPosition offsetToLogicalPosition(int offset) {
    return getCache().offsetToLogicalPosition(offset);
  }

  int offsetToLogicalColumn(int line, int intraLineOffset) {
    return getCache().offsetToLogicalColumn(line, intraLineOffset);
  }

  int logicalPositionToOffset(@NotNull LogicalPosition pos) {
    return getCache().logicalPositionToOffset(pos);
  }

  /**
   * Reads the document text again and sets {@code newTabSize}.
   * {@link com.intellij.openapi.editor.impl.EditorTextFieldRendererDocument} changes its text without events.
   */
  void reset(int newTabSize) {
    cache = getCache().reset(document.getDocumentText(), newTabSize);
  }

  @Override
  public int getPriority() {
    return EditorDocumentPriorities.LOGICAL_POSITION_CACHE;
  }

  @Override
  public void documentChanged(@NotNull DocumentEvent event) {
    var before = getCache();
    var newDocument = ((DocumentEx)event.getDocument()).getDocumentText();
    try {
      cache = before.applyDocumentChange(newDocument, event);
    } catch (RuntimeException e) {
      rethrowControlFlowException(e);
      cache = new LogicalPositionCacheNew(newDocument, before.tabSize());
      LOG.error("The logical position cache does not match the document change", e);
    }
  }

  @Override
  public void dispose() {
    cache = null;
  }

  @Override
  public @NotNull String dumpState() {
    var current = cache;
    if (current == null) {
      return "disposed";
    }
    return current.dumpState();
  }

  @VisibleForTesting
  public void validateState() {
    getCache().validateState();
  }

  private LogicalPositionCacheNew getCache() {
    var current = cache;
    if (current == null) {
      // implicit contract: if the cache is null, editor is already disposed
      throwEditorDisposed.run();
    }
    return current;
  }
}
