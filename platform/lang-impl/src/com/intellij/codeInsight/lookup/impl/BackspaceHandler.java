// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.codeInsight.lookup.impl;

import com.intellij.codeInsight.completion.CompletionProgressIndicator;
import com.intellij.codeInsight.completion.impl.CompletionServiceImpl;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.editor.Caret;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.actionSystem.EditorActionHandler;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.util.SystemInfoRt;
import com.intellij.util.ui.accessibility.AccessibleAnnouncerUtil;
import com.intellij.util.ui.accessibility.ScreenReader;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

@ApiStatus.Internal
public final class BackspaceHandler extends EditorActionHandler {
  @Nullable
  private final EditorActionHandler myOriginalHandler;

  public BackspaceHandler(@Nullable EditorActionHandler originalHandler) {
    myOriginalHandler = originalHandler;
  }

  @Override
  public void doExecute(final @NotNull Editor editor, Caret caret, final DataContext dataContext){
    LookupImpl lookup = (LookupImpl)LookupManager.getActiveLookup(editor);
    if (lookup == null) {
      if (myOriginalHandler != null) {
        myOriginalHandler.execute(editor, caret, dataContext);
      }
      return;
    }

    int hideOffset = lookup.getLookupStart();
    int originalStart = lookup.getLookupOriginalStart();
    if (originalStart >= 0 && originalStart <= hideOffset) {
      hideOffset = originalStart - 1;
    }

    truncatePrefix(dataContext, lookup, myOriginalHandler, hideOffset, caret);
  }

  static void truncatePrefix(final DataContext dataContext,
                             LookupImpl lookup,
                             final @Nullable EditorActionHandler handler,
                             final int hideOffset,
                             final Caret caret) {
    final Editor editor = lookup.getEditor();
    if (handler != null && !performChange(lookup, () -> handler.execute(editor, caret, dataContext))) {
      return;
    }

    final CompletionProgressIndicator process = CompletionServiceImpl.getCurrentCompletionProgressIndicator();
    lookup.truncatePrefix(process == null || !process.isAutopopupCompletion(), hideOffset);
  }

  /**
   * Does {@link LookupImpl#performGuardedChange}, and then announces the text that {@code change} removed from the editor.
   * The announcement is necessary when the lookup holds the focus, because Orca reads a text change only in the focused object.
   * The caller updates the lookup list after this method, so that Orca reads the removed text before the new list item.
   */
  private static boolean performChange(@NotNull LookupImpl lookup, @NotNull Runnable change) {
    var list = lookup.getList();
    if (!SystemInfoRt.isLinux || !ScreenReader.isActive() || !list.isFocusOwner()) {
      return lookup.performGuardedChange(change);
    }

    var removedText = new StringBuilder();
    DocumentListener listener = new DocumentListener() {
      @Override
      public void documentChanged(@NotNull DocumentEvent event) {
        removedText.append(event.getOldFragment());
      }
    };
    var document = lookup.getEditor().getDocument();
    document.addDocumentListener(listener);
    boolean isDone;
    try {
      isDone = lookup.performGuardedChange(change);
    }
    finally {
      document.removeDocumentListener(listener);
    }
    if (isDone && !removedText.isEmpty()) {
      AccessibleAnnouncerUtil.announce(list, removedText.toString(), false);
    }
    return isDone;
  }
}
