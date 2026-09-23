// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xdebugger.impl.evaluate.quick.common;

import com.intellij.codeInsight.hint.HintUtil;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.UiDataProvider;
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl;
import com.intellij.openapi.actionSystem.impl.MoreActionGroup;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorMouseHoverPopupManager;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.ui.awt.RelativePoint;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.components.BorderLayoutPanel;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.awt.Color;
import java.awt.Point;

@ApiStatus.Internal
public final class XDebuggerTooltipPopup {
  private static final Key<XDebuggerTooltipPopup> CURRENT_POPUP = Key.create("debugger.value.tooltip");
  private static final String DOCUMENTATION_ACTION = "XDebugger.ShowDocumentationAndProblems";
  private static final int NARROW_VALUE_WIDTH = 200;
  private final @NotNull Editor myEditor;
  private final @NotNull Point myPoint;
  private final int myOffset;
  private JBPopup myPopup;

  XDebuggerTooltipPopup(@NotNull Editor editor, @NotNull Point point, int offset) {
    myEditor = editor;
    myPoint = point;
    myOffset = offset;
  }

  @Nullable
  JBPopup show(JComponent component) {
    BorderLayoutPanel content = JBUI.Panels.simplePanel();
    Color bgColor = HintUtil.getInformationColor();
    content.setBackground(bgColor);

    content.setBorder(JBUI.Borders.empty(8, 12, 8, 4));
    int gap = component.getPreferredSize().width <= JBUI.scale(NARROW_VALUE_WIDTH) ? 16 : 8;
    component.setBorder(JBUI.Borders.emptyRight(gap));

    AnAction action = ActionManager.getInstance().getAction(DOCUMENTATION_ACTION);
    MoreActionGroup more = new MoreActionGroup();
    more.add(action);
    var toolbar = new ActionToolbarImpl("XDebuggerTooltip", new DefaultActionGroup(more), true);
    toolbar.setBorder(JBUI.Borders.empty());
    toolbar.setBackground(bgColor);
    toolbar.setReservePlaceAutoPopupIcon(false);
    content.addToRight(toolbar);

    content.addToCenter(component);

    JComponent wrapper = UiDataProvider.wrapComponent(content, sink -> sink.set(CommonDataKeys.EDITOR, myEditor));
    toolbar.setTargetComponent(wrapper);
    myPopup = JBPopupFactory.getInstance().createComponentPopupBuilder(wrapper, component)
      .setRequestFocus(false)
      .setFocusable(false)
      .setModalContext(false)
      .setCancelOnOtherWindowOpen(true)
      .createPopup();

    // Editor may be disposed before later invokator process this action
    if (myEditor.isDisposed()) {
      myPopup.cancel();
      return null;
    }
    myEditor.putUserData(CURRENT_POPUP, this);
    Disposer.register(myPopup, () -> {
      if (myEditor.getUserData(CURRENT_POPUP) == this) {
        myEditor.putUserData(CURRENT_POPUP, null);
      }
    });
    action.registerCustomShortcutSet(action.getShortcutSet(), myEditor.getContentComponent(), myPopup);
    myPopup.show(new RelativePoint(myEditor.getContentComponent(), myPoint));
    return myPopup;
  }

  private void showDocumentationAndProblems() {
    myPopup.cancel();
    EditorMouseHoverPopupManager.getInstance().showDocumentationAndProblems(myEditor, myOffset);
  }

  public static final class ShowDocumentationAndProblemsAction extends DumbAwareAction {
    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
      return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
      Editor editor = e.getData(CommonDataKeys.EDITOR);
      e.getPresentation().setEnabledAndVisible(editor != null && editor.getUserData(CURRENT_POPUP) != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
      Editor editor = e.getData(CommonDataKeys.EDITOR);
      XDebuggerTooltipPopup tooltip = editor == null ? null : editor.getUserData(CURRENT_POPUP);
      if (tooltip != null) {
        tooltip.showDocumentationAndProblems();
      }
    }
  }
}
