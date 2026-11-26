// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xdebugger.impl.actions.handlers;

import com.intellij.lang.LanguageUtil;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.LogicalPosition;
import com.intellij.openapi.editor.ex.EditorGutterComponentEx;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.platform.debugger.impl.shared.SplitDebuggerAction;
import com.intellij.platform.debugger.impl.shared.proxy.XLineBreakpointProxy;
import com.intellij.ui.ExperimentalUI;
import com.intellij.util.ModalityUiUtil;
import com.intellij.xdebugger.XExpression;
import com.intellij.xdebugger.breakpoints.SuspendPolicy;
import com.intellij.xdebugger.breakpoints.XLineBreakpointVerticalPlacement;
import com.intellij.xdebugger.impl.XSourcePositionImpl;
import com.intellij.xdebugger.impl.breakpoints.XBreakpointUIUtil;
import com.intellij.xdebugger.impl.breakpoints.XExpressionImpl;
import com.intellij.xdebugger.impl.ui.DebuggerUIUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Point;

/**
 * @author Konstantin Bulenkov
 */
class AddLineBreakpointAction extends DumbAwareAction implements SplitDebuggerAction {
  private static final String ACTIVE_LINE_NUMBER_PROPERTY = "active.line.number";

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    Project project = e.getData(CommonDataKeys.PROJECT);
    if (project == null) return;
    Editor editor = e.getData(CommonDataKeys.EDITOR);
    if (editor == null) return;
    var file = e.getData(CommonDataKeys.VIRTUAL_FILE);
    if (file == null) return;
    var line = getActiveLineNumber(editor, e.getData(DebuggerUIUtil.ACTIVE_LINE_NUMBER));
    if (line == null) return;
    var position = XSourcePositionImpl.createByOffset(file, editor.logicalPositionToOffset(new LogicalPosition(line, 0)));
    assert position != null;
    String selection = editor.getSelectionModel().getSelectedText();
    XExpression selectedExpression = selection == null
                                     ? null
                                     : XExpressionImpl.fromTextAndLanguage(selection, LanguageUtil.getFileLanguage(position.getFile()));
    XBreakpointUIUtil.toggleLineBreakpointAsync(project, position, false, editor, false, false, false)
      .thenAccept(bp -> {
        if (bp != null && editBreakpointSettings(bp, selectedExpression)) {
          ModalityUiUtil.invokeLaterIfNeeded(ModalityState.defaultModalityState(), () -> {
            EditorGutterComponentEx gutter = (EditorGutterComponentEx)editor.getGutter();
            int x = -gutter.getWidth() + gutter.getLineNumberAreaOffset() + gutter.getLineNumberAreaWidth() / 2;
            int y = editor.offsetToXY(position.getOffset()).y + editor.getLineHeight() / 2;
            DebuggerUIUtil.showXBreakpointEditorBalloon(project, new Point(x, y), editor.getContentComponent(), false, bp);
          });
        }
      });
  }

  @Override
  public void update(@NotNull AnActionEvent e) {
    var project = e.getProject();
    var editor = e.getData(CommonDataKeys.EDITOR);
    boolean available = ExperimentalUI.isNewUI() && project != null && editor != null &&
                        e.getData(CommonDataKeys.VIRTUAL_FILE) != null && canAddBreakpoint(e, project, editor);
    e.getPresentation().setEnabledAndVisible(available);
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }

  private boolean canAddBreakpoint(@NotNull AnActionEvent e, @NotNull Project project, @NotNull Editor editor) {
    var contextLine = e.getData(DebuggerUIUtil.ACTIVE_LINE_NUMBER);
    var line = e.getUpdateSession().compute(this, "getActiveLineNumber", ActionUpdateThread.EDT,
                                           () -> getActiveLineNumber(editor, contextLine));
    return line != null && XBreakpointUIUtil.INSTANCE.findBreakpoint(project, editor.getDocument(), line,
                                                                     XLineBreakpointVerticalPlacement.ON_LINE) == null;
  }

  private static @Nullable Integer getActiveLineNumber(@NotNull Editor editor, @Nullable Integer contextLine) {
    if (editor.isDisposed() || !(editor.getGutter() instanceof EditorGutterComponentEx gutter)) return null;
    return gutter.getClientProperty(ACTIVE_LINE_NUMBER_PROPERTY) instanceof Integer activeLine ? activeLine : contextLine;
  }

  /**
   * Tweak breakpoint settings after its creation.
   * @return true, if a breakpoint editor UI should be shown
   */
  @ApiStatus.OverrideOnly
  protected boolean editBreakpointSettings(XLineBreakpointProxy bp, @Nullable XExpression editorSelectedExpression) {
    return false;
  }

  public static class WithCondition extends AddLineBreakpointAction implements SplitDebuggerAction {
    @Override
    protected boolean editBreakpointSettings(XLineBreakpointProxy bp, @Nullable XExpression editorSelectedExpression) {
      bp.setConditionEnabled(true);
      bp.setConditionExpression(editorSelectedExpression);
      return true;
    }
  }

  public static class WithLogging extends AddLineBreakpointAction implements SplitDebuggerAction {
    @Override
    protected boolean editBreakpointSettings(XLineBreakpointProxy bp, @Nullable XExpression editorSelectedExpression) {
      bp.setSuspendPolicy(SuspendPolicy.NONE);
      if (editorSelectedExpression != null) {
        bp.setLogExpressionEnabled(true);
        bp.setLogExpressionObject(editorSelectedExpression);
      }
      else {
        bp.setLogMessage(true);
      }
      return true;
    }
  }
}
