// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor;

import com.intellij.codeInsight.daemon.impl.DaemonTooltipRendererProvider;
import com.intellij.codeInsight.hint.LineTooltipRenderer;
import com.intellij.codeInsight.hint.TooltipRenderer;
import com.intellij.lang.documentation.ide.impl.DocumentationBrowser;
import com.intellij.lang.documentation.ide.impl.DocumentationToolWindowManager;
import com.intellij.lang.documentation.ide.impl.PopupKt;
import com.intellij.lang.documentation.ide.impl.PopupNavigation;
import com.intellij.lang.documentation.ide.ui.PopupContent;
import com.intellij.openapi.application.WriteIntentReadAction;
import com.intellij.openapi.editor.ex.EditorMarkupModel;
import com.intellij.openapi.editor.ex.ErrorStripTooltipRendererProvider;
import com.intellij.openapi.editor.ex.util.EditorUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.popup.AbstractPopup;
import org.jetbrains.annotations.ApiStatus.Internal;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Internal
public final class EditorHoverInfo {
  private final @NotNull List<HighlightHoverInfo> highlightHoverInfos;
  private final @Nullable DocumentationHoverInfo documentationHoverInfo;

  EditorHoverInfo(@NotNull List<HighlightHoverInfo> highlightHoverInfos, @Nullable DocumentationHoverInfo documentationHoverInfo) {
    assert !highlightHoverInfos.isEmpty() || documentationHoverInfo != null;
    this.highlightHoverInfos = List.copyOf(highlightHoverInfos);
    this.documentationHoverInfo = documentationHoverInfo;
  }

  public @Nullable JComponent createComponent(@NotNull Editor editor, @NotNull PopupBridge popupBridge, boolean requestFocus) {
    List<LineTooltipRenderer> renderers = createRenderers(editor);
    Project project = Objects.requireNonNull(editor.getProject());
    boolean jointPopup = !renderers.isEmpty();

    var lifetime = Disposer.newDisposable("editor hover popup");
    EditorUtil.disposeWithEditor(editor, lifetime);
    popupBridge.setContentDisposable(lifetime);
    DocumentationBrowser browser = documentationHoverInfo == null ? null : documentationHoverInfo.getBrowser();
    if (browser != null) {
      Disposer.register(lifetime, browser);
    }

    var popupLifetime = new PopupLifetime(popupBridge, new PopupNavigation(browser));
    PopupContent content = HoverPopupComponentFactory.getInstance().createComponent(
      lifetime, editor, renderers, browser, jointPopup, requestFocus,
      popupLifetime::dismissPopup,
      () -> popupLifetime.openInToolWindow(project, browser)
    );
    if (content == null) {
      Disposer.dispose(lifetime);
      return null;
    }
    popupBridge.performWhenAvailable(popup -> {
      content.attach(popup);
      popup.setContentFitter(() -> popupLifetime.followContent(popup));
      if (documentationHoverInfo != null) {
        documentationHoverInfo.popupShown(editor, popup, jointPopup);
      }
    });
    return content.getComponent();
  }

  private @NotNull List<LineTooltipRenderer> createRenderers(@NotNull Editor editor) {
    if (highlightHoverInfos.isEmpty()) return List.of();
    // the markup model of a projection is empty, so the renderer comes from the host editor
    Editor markupEditor = editor instanceof EditorProjection projection ? projection.getHostEditor() : editor;
    ErrorStripTooltipRendererProvider provider = ((EditorMarkupModel)markupEditor.getMarkupModel()).getErrorStripTooltipRendererProvider();
    List<LineTooltipRenderer> renderers = new ArrayList<>(highlightHoverInfos.size());
    for (HighlightHoverInfo info : highlightHoverInfos) {
      TooltipRenderer renderer = provider instanceof DaemonTooltipRendererProvider daemonProvider
                                 ? daemonProvider.calcTooltipRenderer(info.tooltip(), info.tooltipAction(), -1, info.severity())
                                 : provider.calcTooltipRenderer(info.tooltip(), info.tooltipAction(), -1);
      if (renderer instanceof LineTooltipRenderer lineRenderer) {
        renderers.add(lineRenderer);
      }
    }
    return renderers;
  }

  record PopupLifetime(PopupBridge popupBridge, PopupNavigation navigation) {
    void dismissPopup() {
      switch (popupBridge.getPopup()) {
        case AbstractPopup popup -> popup.cancel();
        case null -> {}
      }
    }

    void followContent(@NotNull AbstractPopup popup) {
      var size = PopupKt.popupSize(popup, navigation.navigated());
      if (size == null) return;

      var minimum = PopupKt.popupMinimumSize(popup);
      var current = popup.getSize();
      var interimMinimum = new Dimension(Math.min(minimum.width, current.width), Math.min(minimum.height, current.height));

      popup.setMinimumSize(interimMinimum);
      WriteIntentReadAction.run(() -> popupBridge.updateBounds(size));
      if (!interimMinimum.equals(minimum)) {
        popup.setMinimumSize(minimum);
      }
    }

    void openInToolWindow(@NotNull Project project, @Nullable DocumentationBrowser browser) {
      if (browser != null) {
        DocumentationToolWindowManager.getInstance(project).showFromPopup(browser, popupBridge.getPopup());
      }
    }
  }
}
