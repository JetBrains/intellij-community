// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.codeInsight.generation.actions;

import com.intellij.codeInsight.CodeInsightBundle;
import com.intellij.codeInsight.intention.impl.preview.PreviewHandler;
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.ui.popup.ListPopup;
import com.intellij.psi.PsiFile;
import com.intellij.ui.popup.PopupFactoryImpl;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

@ApiStatus.Internal
public final class GenerateAction extends DumbAwareAction {

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    DataContext dataContext = e.getDataContext();

    Project project = Objects.requireNonNull(getEventProject(e));
    ListPopup popup =
      JBPopupFactory.getInstance().createActionGroupPopup(
        CodeInsightBundle.message("generate.list.popup.title"),
        wrapGroup(getGroup(), project, e),
        dataContext,
        JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
        false);

    PreviewHandler<PopupFactoryImpl.ActionItem> previewHandler = installPreview(popup, project, e);
    popup.showInBestPositionFor(dataContext);
    if (previewHandler != null) {
      previewHandler.showInitially();
    }
  }

  /**
   * Installs the preview of {@link GenerateActionPopupTemplateInjector#getModCommandAction()} for the items that have it.
   *
   * @return the preview handler, or null when no item has a ModCommand action, so the popup stays as it is
   */
  private static @Nullable PreviewHandler<PopupFactoryImpl.ActionItem> installPreview(@NotNull ListPopup popup,
                                                                                    @NotNull Project project,
                                                                                    @NotNull AnActionEvent event) {
    Editor editor = event.getData(CommonDataKeys.EDITOR);
    PsiFile psiFile = event.getData(CommonDataKeys.PSI_FILE);
    if (editor == null || psiFile == null) return null;
    if (!ContainerUtil.exists(popup.getListStep().getValues(), value -> findModCommandAction(value) != null)) return null;
    ActionContext context = ActionContext.from(editor, psiFile);
    return new PreviewHandler<>(project, popup, PopupFactoryImpl.ActionItem.class, item -> {
      ModCommandAction action = findModCommandAction(item);
      if (action == null) return IntentionPreviewInfo.EMPTY;
      IntentionPreviewInfo info = action.generatePreview(context);
      if (info instanceof IntentionPreviewInfo.Html html && html.infoKind() == IntentionPreviewInfo.InfoKind.ERROR) {
        return IntentionPreviewInfo.EMPTY;
      }
      return info;
    });
  }

  private static @Nullable ModCommandAction findModCommandAction(Object value) {
    return value instanceof PopupFactoryImpl.ActionItem item && item.getAction() instanceof GenerateActionPopupTemplateInjector injector
           ? injector.getModCommandAction()
           : null;
  }

  @Override
  public void update(@NotNull AnActionEvent event){
    Project project = event.getProject();
    Editor editor = event.getData(CommonDataKeys.EDITOR);
    boolean enabled = project != null && editor != null &&
                      getGroup().getChildrenCount() > 0;
    if (event.isFromContextMenu()) {
      event.getPresentation().setEnabledAndVisible(enabled);
    }
    else {
      event.getPresentation().setEnabled(enabled);
    }
  }

  private static @NotNull DefaultActionGroup getGroup() {
    return (DefaultActionGroup)ActionManager.getInstance().getAction(IdeActions.GROUP_GENERATE);
  }

  private static DefaultActionGroup wrapGroup(@NotNull DefaultActionGroup actionGroup,
                                              @NotNull Project project,
                                              @NotNull AnActionEvent event) {
    final DefaultActionGroup copy = new DefaultActionGroup();
    for (final AnAction action : actionGroup.getChildren(event.getActionManager())) {
      if (DumbService.isDumb(project) && !action.isDumbAware()) {
        continue;
      }

      if (action instanceof GenerateActionPopupTemplateInjector o) {
        final AnAction editTemplateAction = o.createEditTemplateAction(event.getDataContext());
        if (editTemplateAction != null) {
          copy.add(new GenerateWrappingGroup(action, editTemplateAction));
          continue;
        }
      }
      if (action instanceof DefaultActionGroup o) {
        copy.add(wrapGroup(o, project, event));
      }
      else {
        copy.add(action);
      }
    }
    return copy;
  }

  private static final class GenerateWrappingGroup extends ActionGroup {

    private final AnAction myAction;
    private final AnAction myEditTemplateAction;

    GenerateWrappingGroup(AnAction action, AnAction editTemplateAction) {
      myAction = action;
      myEditTemplateAction = editTemplateAction;
      copyFrom(action);
      setPopup(true);
      getTemplatePresentation().setPerformGroup(true);
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
      return myAction.getActionUpdateThread();
    }

    @Override
    public AnAction @NotNull [] getChildren(@Nullable AnActionEvent e) {
      return new AnAction[] {myEditTemplateAction};
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
      DumbService.getInstance(Objects.requireNonNull(getEventProject(e)))
        .withAlternativeResolveEnabled(() -> myAction.actionPerformed(e));
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
      myAction.update(e);
    }
  }
}