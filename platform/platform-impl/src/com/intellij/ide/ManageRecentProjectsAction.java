// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComponentContainer;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.ui.popup.util.PopupUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeScreenUIManager;
import com.intellij.openapi.wm.impl.welcomeScreen.recentProjects.ProjectCollectors;
import com.intellij.openapi.wm.impl.welcomeScreen.recentProjects.RecentProjectFilteringTree;
import com.intellij.openapi.wm.impl.welcomeScreen.recentProjects.RecentProjectPanelComponentFactory;
import com.intellij.ui.IdeUICustomization;
import com.intellij.ui.ListFocusTraversalPolicy;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.tree.TreeUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ScrollPaneConstants;
import java.util.Arrays;
import java.util.List;

/**
 * Shows the popup with the recent projects. A product that has another name for a project gives the popup its texts,
 * see {@link #getPopupTitle} and {@link #getSearchPlaceholder}.
 */
@ApiStatus.Internal
public class ManageRecentProjectsAction extends DumbAwareAction {
  private static final int DEFAULT_POPUP_HEIGHT = 485;
  private static final int DEFAULT_POPUP_WIDTH = 300;

  /** Returns the title of the popup. */
  protected @NotNull @NlsContexts.PopupTitle String getPopupTitle(@NotNull AnActionEvent e) {
    return IdeUICustomization.getInstance().projectMessage("popup.title.recent.projects");
  }

  /** Returns the text that the empty search field of the popup shows. The text is also the accessible name of the field. */
  protected @NotNull @NlsContexts.StatusText String getSearchPlaceholder(@NotNull AnActionEvent e) {
    return IdeBundle.message("welcome.screen.search.projects.empty.text");
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    Project project = e.getData(CommonDataKeys.PROJECT);
    if (project == null) return;
    Disposable disposable = Disposer.newDisposable();

    RecentProjectFilteringTree recentProjectFilteringTree = RecentProjectPanelComponentFactory.createComponent(
      disposable, List.of(ProjectCollectors.INSTANCE.createRecentProjectsWithoutCurrentCollector(project)),
      WelcomeScreenUIManager.getProjectsBackground(), true
    );
    Tree recentProjectTree = recentProjectFilteringTree.getTree();
    TreeUtil.selectFirstNode(recentProjectTree);
    SearchTextField searchTextField = recentProjectFilteringTree.installSearchField();
    String searchPlaceholder = getSearchPlaceholder(e);
    searchTextField.getTextEditor().getEmptyText().setText(searchPlaceholder);
    searchTextField.getTextEditor().getAccessibleContext().setAccessibleName(searchPlaceholder);
    searchTextField.setBorder(JBUI.Borders.customLineBottom(WelcomeScreenUIManager.getSeparatorColor()));
    JScrollPane scrollPane = ScrollPaneFactory.createScrollPane(recentProjectTree, true);
    scrollPane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);

    ComponentContainer componentContainer = new ComponentContainer() {
      private final JBTextField textField = searchTextField.getTextEditor();

      @Override
      public @NotNull JComponent getComponent() {
        JPanel panel = new JPanel(null);
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBackground(WelcomeScreenUIManager.getProjectsBackground());
        panel.setFocusTraversalPolicy(new ListFocusTraversalPolicy(
          Arrays.asList(textField, recentProjectTree)
        ));
        panel.setFocusTraversalPolicyProvider(true);
        panel.setFocusCycleRoot(true);

        panel.add(searchTextField);
        panel.add(scrollPane);

        panel.setPreferredSize(JBUI.size(DEFAULT_POPUP_WIDTH, DEFAULT_POPUP_HEIGHT));

        return panel;
      }

      @Override
      public JComponent getPreferredFocusableComponent() {
        return textField;
      }

      @Override
      public void dispose() { }
    };

    PopupUtil.applyNewUIBackground(componentContainer.getComponent());
    JBPopup popup = JBPopupFactory.getInstance()
      .createComponentPopupBuilder(componentContainer.getComponent(), componentContainer.getPreferredFocusableComponent())
      .setTitle(getPopupTitle(e))
      .setFocusable(true)
      .setRequestFocus(true)
      .setDimensionServiceKey(null, "manage.recent.projects.popup", false)
      .setMovable(true)
      .setResizable(true)
      .setNormalWindowLevel(true)
      .createPopup();
    Disposer.register(popup, disposable);

    popup.showCenteredInCurrentWindow(project);
  }

  @Override
  public void update(@NotNull AnActionEvent e) {
    Project project = e.getProject();
    boolean enable = project != null && !RecentProjectListActionProvider.getInstance().getActionsWithoutGroups(false).isEmpty();
    e.getPresentation().setEnabledAndVisible(enable);
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }
}
