// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInsight.documentation;

import com.intellij.codeInsight.hint.HintManagerImpl.ActionToIgnore;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CustomShortcutSet;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.ui.EventListeners;
import org.jetbrains.annotations.ApiStatus.Internal;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import javax.swing.event.HyperlinkEvent;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

@Internal
public final class DocumentationLinkHandler {

  private final @NotNull DocumentationEditorPane myEditorPane;
  private final @NotNull Consumer<? super @NotNull String> myUrlConsumer;

  private int myHighlightedLink;

  private DocumentationLinkHandler(
    @NotNull DocumentationEditorPane pane,
    @NotNull Consumer<? super @NotNull String> urlConsumer
  ) {
    myEditorPane = pane;
    myUrlConsumer = urlConsumer;
    myHighlightedLink = -1;
  }

  @RequiresEdt
  public int getHighlightedLink() {
    return myHighlightedLink;
  }

  @RequiresEdt
  public void highlightLink(int n) {
    myHighlightedLink = n;
    myEditorPane.highlightLink(n);
  }

  private void highlightPreviousLink() {
    int linkCount = myEditorPane.getLinkCount();
    if (linkCount <= 0) return;
    highlightLink(myHighlightedLink < 0 ? (linkCount - 1) : (myHighlightedLink + linkCount - 1) % linkCount);
  }

  private void highlightNextLink() {
    int linkCount = myEditorPane.getLinkCount();
    if (linkCount <= 0) return;
    highlightLink((myHighlightedLink + 1) % linkCount);
  }

  private void activateHighlightedLink() {
    String href = myEditorPane.getLinkHref(myHighlightedLink);
    if (href != null) {
      myUrlConsumer.accept(href);
    }
  }

  private abstract static class LinkAction extends AnAction implements ActionToIgnore {

    private final @NotNull Function<? super @NotNull AnActionEvent, @Nullable DocumentationLinkHandler> myHandler;

    LinkAction(
      @NotNull String shortcut,
      @NotNull Function<? super @NotNull AnActionEvent, @Nullable DocumentationLinkHandler> handler
    ) {
      myHandler = handler;
      setShortcutSet(CustomShortcutSet.fromString(shortcut));
    }

    @Override
    public final void actionPerformed(@NotNull AnActionEvent e) {
      DocumentationLinkHandler handler = myHandler.apply(e);
      if (handler != null) {
        perform(handler);
      }
    }

    abstract void perform(@NotNull DocumentationLinkHandler handler);
  }

  private static final class PreviousLinkAction extends LinkAction {

    PreviousLinkAction(@NotNull Function<? super @NotNull AnActionEvent, @Nullable DocumentationLinkHandler> handler) {
      super("shift TAB", handler);
    }

    @Override
    void perform(@NotNull DocumentationLinkHandler handler) {
      handler.highlightPreviousLink();
    }
  }

  private static final class NextLinkAction extends LinkAction {

    NextLinkAction(@NotNull Function<? super @NotNull AnActionEvent, @Nullable DocumentationLinkHandler> handler) {
      super("TAB", handler);
    }

    @Override
    void perform(@NotNull DocumentationLinkHandler handler) {
      handler.highlightNextLink();
    }
  }

  private static final class ActivateLinkAction extends LinkAction {

    ActivateLinkAction(@NotNull Function<? super @NotNull AnActionEvent, @Nullable DocumentationLinkHandler> handler) {
      super("ENTER", handler);
    }

    @Override
    void perform(@NotNull DocumentationLinkHandler handler) {
      handler.activateHighlightedLink();
    }
  }

  public @Unmodifiable @NotNull List<? extends @NotNull AnAction> createLinkActions() {
    return createLinkActions(_ -> this);
  }

  public static @Unmodifiable @NotNull List<? extends @NotNull AnAction> createLinkActions(
    @NotNull Function<? super @NotNull AnActionEvent, @Nullable DocumentationLinkHandler> handler
  ) {
    return List.of(new PreviousLinkAction(handler), new NextLinkAction(handler), new ActivateLinkAction(handler));
  }

  public static @NotNull DocumentationLinkHandler create(@NotNull DocumentationEditorPane pane) {
    return new DocumentationLinkHandler(pane, href -> {
      pane.fireHyperlinkUpdate(new HyperlinkEvent(pane, HyperlinkEvent.EventType.ACTIVATED, null, href));
    });
  }

  public static @NotNull DocumentationLinkHandler createAndRegister(
    @NotNull DocumentationEditorPane pane,
    @NotNull Disposable parent,
    @NotNull Consumer<? super @NotNull String> urlConsumer
  ) {
    EventListeners.addHyperLinkListener(pane, parent, e -> {
      if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
        urlConsumer.accept(e.getDescription());
      }
    });
    return new DocumentationLinkHandler(pane, urlConsumer);
  }
}
