// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor;

import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.daemon.impl.tooltips.TooltipActionProvider;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.ex.TooltipAction;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts.Tooltip;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.List;

import static com.intellij.openapi.editor.EditorMouseHoverPopupManager.LOG;

record HighlightHoverInfo(@Tooltip @NotNull String tooltip,
                          @Nullable TooltipAction tooltipAction,
                          @NotNull HighlightSeverity severity) {
  static @Unmodifiable @NotNull List<HighlightHoverInfo> highlightHoverInfos(@NotNull Editor editor,
                                                                            @NotNull List<? extends HighlightInfo> infos) {
    List<HighlightHoverInfo> result = new ArrayList<>(infos.size());
    for (HighlightInfo info : infos) {
      HighlightHoverInfo hoverInfo = highlightHoverInfo(editor, info);
      if (hoverInfo != null) {
        result.add(hoverInfo);
      }
    }
    return List.copyOf(result);
  }

  static @Nullable HighlightHoverInfo highlightHoverInfo(@NotNull Editor editor, @Nullable HighlightInfo info) {
    if (info == null) {
      return null;
    }
    String tooltip = info.getToolTip();
    if (tooltip == null) {
      return null;
    }
    try {
      Project project = editor.getProject();
      TooltipAction tooltipAction = project == null ? null : ReadAction
        .nonBlocking(() -> TooltipActionProvider.calcTooltipAction(info, project, editor))
        .executeSynchronously();
      return new HighlightHoverInfo(tooltip, tooltipAction, info.getSeverity());
    }
    catch (IndexNotReadyException ignored) {
    }
    catch (ProcessCanceledException e) {
      throw e;
    }
    catch (Exception e) {
      LOG.warn(e);
    }
    return new HighlightHoverInfo(tooltip, null, info.getSeverity());
  }
}
