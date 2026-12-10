// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.actions;

import com.intellij.ide.actions.CopyElementAction;
import com.intellij.ide.actions.PopupInMainMenuActionGroup;
import com.intellij.ide.actions.QuickSwitchSchemeAction;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.actionSystem.OverridingAction;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.actionSystem.impl.ActionManagerImpl;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.ListPopup;
import com.intellij.openapi.util.Condition;
import com.intellij.refactoring.RefactoringBundle;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

@ApiStatus.Internal
public final class RefactoringQuickListPopupAction extends QuickSwitchSchemeAction {

  public RefactoringQuickListPopupAction() {
    setInjectedContext(true);
    myActionPlace = ActionPlaces.REFACTORING_QUICKLIST;
  }

  @Override
  public void fillActions(@Nullable Project project,
                          @NotNull DefaultActionGroup group,
                          @NotNull DataContext dataContext) {
    if (project == null) return;
    ActionManager actionManager = ActionManager.getInstance();
    ActionGroup refactoringGroup = (ActionGroup)actionManager.getAction(IdeActions.GROUP_REFACTOR);
    if (refactoringGroup == null) return;
    group.add(new MyGroup(refactoringGroup, actionManager));
  }

  private static boolean isRefactoringAction(@NotNull AnAction child, @NotNull ActionManagerImpl actionManager) {
    AnAction action = child instanceof OverridingAction overridingAction ? actionManager.getBaseAction(overridingAction) : child;
    return action instanceof BaseRefactoringAction ||
           action instanceof RenameElementAction ||
           action instanceof CopyElementAction;
  }


  @Override
  protected void showPopup(AnActionEvent e, ListPopup popup) {
    Editor editor = e.getData(CommonDataKeys.EDITOR);
    if (editor != null) {
      popup.showInBestPositionFor(editor);
    }
    else {
      super.showPopup(e, popup);
    }
  }

  @Override
  public void update(@NotNull AnActionEvent e) {
    super.update(e);
    String place = e.getPlace();
    e.getPresentation().setVisible(
      ActionPlaces.MAIN_MENU.equals(place) ||
      ActionPlaces.ACTION_SEARCH.equals(place) ||
      ActionPlaces.isShortcutPlace(place) ||
      ActionPlaces.ACTION_PLACE_QUICK_LIST_POPUP_ACTION.equals(place) ||
      ActionPlaces.TOUCHBAR_GENERAL.equals(place)
    );
  }

  @Override
  protected String getPopupTitle(@NotNull AnActionEvent e) {
    return RefactoringBundle.message("refactor.this.title");
  }

  /**
   * Wraps a group of the Refactor menu. It is dumb-aware when that group is, because a Light product hides each action that is not.
   */
  private static class MyGroup extends ActionGroup {
    final ActionGroup delegate;
    final ActionManager actionManager;

    private MyGroup(ActionGroup delegate, ActionManager actionManager) {
      this.delegate = delegate;
      this.actionManager = actionManager;
      getTemplatePresentation().copyFrom(delegate.getTemplatePresentation());
      setPopup(false);
    }

    @Override
    public boolean isDumbAware() {
      return delegate.isDumbAware();
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
      return delegate.getActionUpdateThread();
    }

    @Override
    public AnAction @NotNull [] getChildren(@Nullable AnActionEvent e) {
      AnAction[] children = delegate.getChildren(e);
      Condition<AnAction> popupCondition = o ->
        o instanceof PopupInMainMenuActionGroup ||
        o instanceof ActionGroup group && group.isPopup();
      if (ContainerUtil.find(children, popupCondition) == null) {
        return children;
      }
      ArrayList<AnAction> actions = new ArrayList<>(2 * children.length);
      for (AnAction child : children) {
        if (!popupCondition.value(child)) {
          actions.add(child);
          continue;
        }
        AtomicReference<String> separatorText = new AtomicReference<>(child.getTemplateText());
        actions.add(new Separator(separatorText::get));
        actions.add(new MyGroup((ActionGroup)child, actionManager) {
          @Override
          public void update(@NotNull AnActionEvent e) {
            delegate.update(e);
            separatorText.set(e.getPresentation().getText());
          }
        });
        actions.add(Separator.getInstance());
      }
      return actions.toArray(EMPTY_ARRAY);
    }

    @Override
    public @Unmodifiable @NotNull List<@NotNull AnAction> postProcessVisibleChildren(@NotNull AnActionEvent e,
                                                                                     @NotNull List<? extends @NotNull AnAction> visibleChildren) {
      boolean isRootGroup = getClass() == MyGroup.class;
      return ContainerUtil.filter(visibleChildren, o ->
        o instanceof Separator separator && (isRootGroup || separator.getText() != null) ||
        isRefactoringAction(o, (ActionManagerImpl)actionManager) &&
        e.getUpdateSession().presentation(o).isEnabledAndVisible());
    }
  }
}
