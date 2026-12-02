// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.options.newEditor;

import com.intellij.ide.HelpTooltip;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.ide.actions.BackAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.ide.actions.ForwardAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.ide.plugins.PluginManagerConfigurable;
import com.intellij.ide.ui.UISettings;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.idea.ActionsBundle;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.DataSink;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.UiDataProvider;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteIntentReadAction;
import com.intellij.openapi.options.BackedByPersistentState;
import com.intellij.openapi.options.NoAutomaticReset;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ConfigurableGroup;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.options.ex.ConfigurableVisitor;
import com.intellij.openapi.options.ex.ConfigurableWrapper;
import com.intellij.openapi.options.ex.FrameProjectConfigurable;
import com.intellij.openapi.options.ex.FrameProjectsConfigurableGroup;
import com.intellij.openapi.options.ex.MutableConfigurableGroup;
import com.intellij.openapi.options.ex.Settings;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectCloseListener;
import com.intellij.openapi.ui.LoadingDecorator;
import com.intellij.openapi.ui.Splitter;
import com.intellij.openapi.util.ActionCallback;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.wm.IdeFocusManager;
import com.intellij.openapi.wm.ex.ProjectFrameProjectOrderListener;
import com.intellij.ui.IdeUICustomization;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.SearchTextField;
import com.intellij.ui.UIBundle;
import com.intellij.ui.components.breadcrumbs.Breadcrumbs;
import com.intellij.ui.components.breadcrumbs.Crumb;
import com.intellij.ui.components.panels.VerticalLayout;
import com.intellij.ui.navigation.History;
import com.intellij.ui.navigation.Place;
import com.intellij.ui.treeStructure.SimpleNode;
import com.intellij.internal.statistic.collectors.fus.ui.SettingsCounterUsagesCollector;
import com.intellij.internal.statistic.collectors.fus.ui.SettingsOpeningTracker;
import com.intellij.util.concurrency.EdtScheduler;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.xmlb.XmlSerializer;
import kotlin.Unit;
import org.jdom.Element;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.Promise;
import org.jetbrains.concurrency.Promises;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.LayoutFocusTraversalPolicy;
import javax.swing.SwingUtilities;
import java.awt.AWTEvent;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;


@ApiStatus.Internal
public final class SettingsEditor extends AbstractEditor implements UiDataProvider, Place.Navigator {
  private static final Logger LOG = Logger.getInstance(SettingsEditor.class);
  static final String SELECTED_CONFIGURABLE = "settings.editor.selected.configurable";
  /** The page that the tree selects when it has no better page to select. */
  private static final String DEFAULT_CONFIGURABLE_ID = "preferences.lookFeel";
  private static final String SPLITTER_PROPORTION = "settings.editor.splitter.proportion";
  private static final float SPLITTER_PROPORTION_DEFAULT_VALUE = .2f;

  private final PropertiesComponent properties;
  private final Settings settings;
  private final SettingsSearch search;
  private final SettingsFilter filter;
  private final SettingsTreeView treeView;
  public final ConfigurableEditor editor;
  private final @Nullable OnePixelSplitter mySplitter;
  private final @NotNull JComponent mySidebar;
  private final @NotNull JComponent myContent;
  private final SpotlightPainter spotlightPainter;
  private final LoadingDecorator loadingDecorator;
  private final @NotNull ConfigurableEditorBanner myBanner;
  private final @NotNull Project myProject;
  private final History myHistory = new History(this);
  /** Whether to auto-reset unmodified configurables when navigating back to them (non-modal windows). */
  private final boolean myUseLeaveState;
  private final Map<Configurable, Boolean> myLeaveState = new ConcurrentHashMap<>();
  private final @Nullable AnAction myExtraHeaderAction;
  private final Map<Configurable, ConfigurableController> controllers = new HashMap<>();
  private ConfigurableController lastController;
  /** The tree of a window that configures several projects, or {@code null} for the tree of one project. */
  private final @Nullable FrameProjectsConfigurableGroup myFrameProjectsGroup;
  /** The project selector above the header of a project-level page, or {@code null} for the tree of one project. */
  private final @Nullable SettingsProjectTabs myProjectTabs;

  /**
   * Snapshots of backing {@link PersistentStateComponent} states, captured when the window loses focus
   * for configurables that were modified at that time. Used to detect external changes on focus regain.
   * Key: configurable, Value: map from PersistentStateComponent to its serialized XML state.
   */
  private final Map<Configurable, Map<PersistentStateComponent<?>, Element>> myStateSnapshots = new HashMap<>();

  private final Breadcrumbs myBreadcrumbs = new Breadcrumbs() {
    @Override
    protected int getFontStyle(Crumb crumb) {
      return Font.BOLD;
    }
  };


  /**
   * The opening that created this editor, for the FUS event of the first page, or null when it is logged or not tracked.
   */
  private @Nullable SettingsOpeningTracker.Opening myOpening;
  private boolean myFirstSelectionDone;
  private @Nullable Runnable myNavigationToRepeat;

  private final AbstractAction myResetAllAction = new AbstractAction(UIBundle.message("settings.reset.all.action.name")) {
    @Override
    public void actionPerformed(ActionEvent event) {
      reset();
    }
  };


  SettingsEditor(@NotNull Disposable parent,
                 @NotNull Project project,
                 @NotNull List<? extends ConfigurableGroup> groups,
                 @Nullable Configurable configurable,
                 @Nullable String filter,
                 boolean useLeaveState,
                 @NotNull ISettingsTreeViewFactory factory,
                 @NotNull SpotlightPainterFactory spotlightPainterFactory,
                 @Nullable AnAction extraHeaderAction) {
    this(parent, project, groups, configurable, filter, useLeaveState, factory, spotlightPainterFactory, extraHeaderAction, false);
  }

  /**
   * @param detached {@code true} for the Settings tool window. Then the editor shows nothing itself:
   *                 the tool window shows {@link #getSidebar()}, and the Settings editor tab shows {@link #getContent()}.
   */
  SettingsEditor(@NotNull Disposable parent,
                 @NotNull Project project,
                 @NotNull List<? extends ConfigurableGroup> groups,
                 @Nullable Configurable configurable,
                 @Nullable String filter,
                 boolean useLeaveState,
                 @NotNull ISettingsTreeViewFactory factory,
                 @NotNull SpotlightPainterFactory spotlightPainterFactory,
                 @Nullable AnAction extraHeaderAction,
                 boolean detached) {
    super(parent);
    myProject = project;
    myOpening = SettingsOpeningTracker.takeOpening(project);
    myUseLeaveState = useLeaveState;
    myExtraHeaderAction = extraHeaderAction;
    myFrameProjectsGroup = (FrameProjectsConfigurableGroup)ContainerUtil.find(groups, group -> group instanceof FrameProjectsConfigurableGroup);
    myProjectTabs = myFrameProjectsGroup == null ? null : new SettingsProjectTabs(myFrameProjectsGroup.getProjects(), this);
    properties = PropertiesComponent.getInstance(project);
    settings = new Settings(groups) {
      @Override
      protected @NotNull Promise<? super Object> selectImpl(Configurable configurable) {
        SettingsEditor.this.filter.update(null);
        treeView.refilterAndSelect(configurable);
        return Promises.resolvedPromise();
      }

      @Override
      protected @Nullable Configurable getConfigurableWithInitializedUiComponentImpl(@Nullable Configurable configurable,
                                                                                     boolean initializeUiComponentIfNotYet) {
        JComponent content = editor.getContent(configurable);
        if (!initializeUiComponentIfNotYet || content != null) {
          return content == null ? null : configurable;
        }

        // calls Configurable.createComponent() and Configurable.reset()
        editor.readContent(configurable);
        return configurable;
      }

      @Override
      protected void checkModifiedImpl(@NotNull Configurable configurable) {
        SettingsEditor.this.checkModified(configurable);
      }

      @Override
      protected void setSearchText(String search) {
        SettingsEditor.this.filter.update(search);
      }

      @Override
      public void revalidate() {
        editor.requestUpdate();
      }
    };
    search = new SettingsSearch() {
      @Override
      void onTextKeyEvent(KeyEvent event) {
        treeView.getTree().processKeyEvent(event);
      }
    };

    JPanel searchPanel = new JPanel(new VerticalLayout(0));
    searchPanel.add(VerticalLayout.CENTER, search);
    this.filter = new SettingsFilter(project, groups, search, coroutineScope) {
      @Override
      protected Configurable getConfigurable(SimpleNode node) {
        return SettingsTreeView.getConfigurable(node);
      }

      @Override
      protected SimpleNode findNode(Configurable configurable) {
        return treeView.findNode(configurable);
      }

      @Override
      protected void updateSpotlight(boolean now) {
        if (!isDisposed && spotlightPainter != null) {
          if (!now) {
            spotlightPainter.updateLater();
          }
          else {
            spotlightPainter.updateNow();
          }
        }
      }
    };
    this.filter.context.addColleague(new OptionsEditorColleague() {
      @Override
      public @NotNull Promise<? super Object> onSelected(@Nullable Configurable configurable, Configurable oldConfigurable) {
        if (configurable != null) {
          properties.setValue(SELECTED_CONFIGURABLE, ConfigurableVisitor.getId(configurable));
          myHistory.pushQueryPlace();
          loadingDecorator.startLoading(false);
        }
        if (oldConfigurable != null) {
          checkModified(oldConfigurable);
          if (myUseLeaveState) {
            Boolean modified = isModifiedSafely(oldConfigurable);
            if (modified != null) myLeaveState.put(oldConfigurable, modified);
          }
        }
        SettingsDialogPerformanceTracker.startPageLoading();
        // only the first selection ends the opening, a later one is a user navigation
        SettingsOpeningTracker.Opening opening = myOpening;
        myOpening = null;
        Promise<? super Object> result = editor.select(configurable);
        result.onSuccess(it -> {
          updateController(configurable);
          //requestFocusToEditor(); // TODO
          loadingDecorator.stopLoading();
          SettingsDialogPerformanceTracker.finishPageReady();
          if (opening != null) {
            SettingsOpeningTracker.logOpened(myProject, opening, configurable);
          }
        });
        return result;
      }

      @Override
      public @NotNull Promise<? super Object> onModifiedAdded(Configurable configurable) {
        return updateIfCurrent(configurable);
      }

      @Override
      public @NotNull Promise<? super Object> onModifiedRemoved(Configurable configurable) {
        return updateIfCurrent(configurable);
      }

      @Override
      public @NotNull Promise<? super Object> onErrorsChanged() {
        return updateIfCurrent(SettingsEditor.this.filter.context.getCurrentConfigurable());
      }

      private @NotNull Promise<? super Object> updateIfCurrent(@Nullable Configurable configurable) {
        if (configurable != null && configurable == SettingsEditor.this.filter.context.getCurrentConfigurable()) {
          updateStatus(configurable);
          return Promises.resolvedPromise();
        }
        else {
          return Promises.cancelledPromise();
        }
      }
    });
    treeView = factory.createTreeView(this.filter, groups);
    treeView.getTree().addKeyListener(search);
    editor = new ConfigurableEditor(this, null) {
      @Override
      protected boolean apply() {
        checkModified(SettingsEditor.this.filter.context.getCurrentConfigurable());
        if (SettingsEditor.this.filter.context.getModified().isEmpty()) {
          return true;
        }
        Set<String> modifiedIds = new HashSet<>() ;
        Map<Configurable, ConfigurationException> map = new LinkedHashMap<>();
        for (Configurable configurable : SettingsEditor.this.filter.context.getModified()) {
          if (myLeaveState.get(configurable) == Boolean.FALSE) {
            // User did not explicitly modify this configurable; skip applying its stale component
            // values to avoid overwriting external or background changes.
            // Cascade: the user-modified configurable (e.g., Color Scheme Font) handles shared
            // state through its own apply(); its sibling (Console Font) must not clobber it.
            LOG.warn("apply: skipping '" + configurable.getDisplayName() + "' (leave-state=false)");
            continue;
          }
          ConfigurationException exception = ConfigurableEditor.apply(configurable);
          if (exception != null) {
            map.put(configurable, exception);
          }
          else if (!configurable.isModified()) {
            SettingsEditor.this.filter.context.fireModifiedRemoved(configurable, null);
            modifiedIds.add(ConfigurableVisitor.getId(configurable));
          }
        }
        search.updateToolTipText();
        SettingsEditor.this.filter.context.fireErrorsChanged(map, null);
        if (!map.isEmpty()) {
          Configurable targetConfigurable = map.keySet().iterator().next();
          ConfigurationException exception = map.get(targetConfigurable);
          Configurable originator = exception.getOriginator();
          if (originator != null) {
            targetConfigurable = originator;
          }
          treeView.select(targetConfigurable);
          return false;
        }
        updateStatus(SettingsEditor.this.filter.context.getCurrentConfigurable());
        ApplicationManager.getApplication().getMessageBus()
          .syncPublisher(SettingsDialogListener.TOPIC)
          .afterApply(SettingsEditor.this, modifiedIds);
        return true;
      }

      @Override
      void updateCurrent(Configurable configurable, boolean reset) {
        if (reset && configurable != null) {
          SettingsEditor.this.filter.context.fireReset(configurable);
        }
        checkModified(configurable);
      }

      @Override
      void postUpdateCurrent(Configurable configurable) {
        if (myUseLeaveState && configurable != null) {
          Boolean leaveState = myLeaveState.remove(configurable);
          LOG.debug("postUpdateCurrent: configurable=" + configurable.getDisplayName() + ", leaveState=" + leaveState);
          if (leaveState == Boolean.FALSE && Boolean.TRUE.equals(isModifiedSafely(configurable))) {
            LOG.warn("postUpdateCurrent: resetting " + configurable.getDisplayName());
            configurable.reset();
            SettingsEditor.this.filter.context.fireReset(configurable);
          }
        }
      }

      @Override
      void openLink(Configurable configurable) {
        settings.select(configurable);
      }
    };

    ApplicationManager.getApplication().getMessageBus().connect(this)
      .subscribe(SettingsDialogListener.TOPIC, new SettingsDialogListener() {
        @Override
        public void afterApply(@NotNull SettingsEditor settingsEditor, @NotNull Set<@NotNull String> modifiedConfigurableIds) {
          if (settingsEditor == SettingsEditor.this)
            return;
          for (String id : modifiedConfigurableIds) {
            Configurable conf = ConfigurableVisitor.findById(id, groups);
            if (conf != null)
              checkModified(conf);
          }
          for (Configurable modifiedConfigurable : SettingsEditor.this.filter.context.getModified()) {
            String confId = ConfigurableVisitor.getId(modifiedConfigurable);
            if (!confId.equals(getSelectedConfigurableId()) && modifiedConfigurableIds.contains(confId)) {
              modifiedConfigurable.reset();
              SettingsEditor.this.filter.context.fireModifiedRemoved(modifiedConfigurable, null);
            }
          }
        }
      });


    loadingDecorator = new LoadingDecorator(editor, this, 10, true);
    loadingDecorator.setOverlayBackground(LoadingDecorator.OVERLAY_BACKGROUND);
    myBanner = new ConfigurableEditorBanner(editor.getResetAction(), myBreadcrumbs);
    Color sidebarBackground = detached ? JBUI.CurrentTheme.ToolWindow.background() : UIUtil.SIDE_PANEL_BACKGROUND;
    searchPanel.setBorder(detached ? JBUI.Borders.empty(4, 8, 6, 8) : JBUI.Borders.empty(7, 5, 6, 5));
    search.setBackground(sidebarBackground);
    searchPanel.setBackground(sidebarBackground);
    JComponent left = detached ? new DetachedPanel() : new JPanel(new BorderLayout());
    left.add(BorderLayout.CENTER, treeView);
    JPanel right = detached ? new DetachedPanel() : new JPanel(new BorderLayout());
    right.add(BorderLayout.CENTER, loadingDecorator.getComponent());
    right.add(BorderLayout.NORTH, withProjectTabs(withHistoryToolbar(myBanner, detached ? right : this)));
    left.add(BorderLayout.NORTH, searchPanel);
    mySidebar = left;
    myContent = right;
    if (detached) {
      mySplitter = null;
      // the editor tab answers a focus search with the focus of this editor, so the search in a page must stop here
      right.setFocusTraversalPolicyProvider(true);
      right.setFocusTraversalPolicy(new LayoutFocusTraversalPolicy());
      search.getTextEditor().getEmptyText().setText(UIBundle.message("settings.tool.window.search.empty.text"));
    }
    else {
      mySplitter = new OnePixelSplitter(false, properties.getFloat(SPLITTER_PROPORTION, SPLITTER_PROPORTION_DEFAULT_VALUE));
      mySplitter.setHonorComponentsMinimumSize(true);
      mySplitter.setLackOfSpaceStrategy(Splitter.LackOfSpaceStrategy.HONOR_THE_FIRST_MIN_SIZE);
      mySplitter.setFirstComponent(left);
      mySplitter.setSecondComponent(right);
      editor.setPreferredSize(JBUI.size(800, 600));
      add(BorderLayout.CENTER, mySplitter);
    }

    spotlightPainter = spotlightPainterFactory.createSpotlightPainter(project, editor, this, (painter) -> {
      Configurable currentConfigurable = this.filter.context.getCurrentConfigurable();
      if (treeView.getTree().hasFocus() || search.getTextEditor().hasFocus()) {
        painter.update(this.filter, currentConfigurable, editor.getContent(currentConfigurable));
      }
      return Unit.INSTANCE;
    });

    if (configurable == null) {
      String id = properties.getValue(SELECTED_CONFIGURABLE);
      configurable = findConfigurableOrFirst(id != null ? id : DEFAULT_CONFIGURABLE_ID, groups);
    }

    treeView.select(configurable).onProcessed(it -> {
      this.filter.update(filter);
      myFirstSelectionDone = true;
      Runnable navigationToRepeat = myNavigationToRepeat;
      myNavigationToRepeat = null;
      if (navigationToRepeat != null && !isDisposed) {
        navigationToRepeat.run();
      }
    });

    Disposer.register(this, treeView);
    installSpotlightRemover();
    search.getTextEditor().addActionListener(event -> {
      var selected = treeView.getSelectedConfigurable();
      treeView.select(selected != null ? selected : this.filter.context.getCurrentConfigurable()).onProcessed(o -> requestFocusToEditor());
    });

    for (ConfigurableGroup group : groups) {
      if (group instanceof MutableConfigurableGroup mutable) {
        Disposer.register(this, mutable);
        mutable.addListener(createReloadListener(groups));
      }
    }
    if (myFrameProjectsGroup != null) {
      listenToFrameProjects(myFrameProjectsGroup);
    }
  }

  /**
   * Puts the project selector below {@code header}, outside the scrolled page. The selector is hidden until a project-level
   * page is selected.
   */
  private @NotNull JComponent withProjectTabs(@NotNull JComponent header) {
    if (myProjectTabs == null) {
      return header;
    }
    myProjectTabs.getComponent().setVisible(false);
    JPanel panel = new JPanel(new BorderLayout());
    panel.setOpaque(false);
    panel.add(BorderLayout.NORTH, header);
    panel.add(BorderLayout.CENTER, myProjectTabs.getComponent());
    return panel;
  }

  private void listenToFrameProjects(@NotNull FrameProjectsConfigurableGroup group) {
    SettingsFrameProjects projects = group.getProjects();
    projects.addListener(() -> updateController(filter.context.getCurrentConfigurable()), this);
    ApplicationManager.getApplication().getMessageBus().connect(this).subscribe(ProjectCloseListener.TOPIC, new ProjectCloseListener() {
      @Override
      public void projectClosing(@NotNull Project project) {
        // the window closes with the frame owner, so its tree needs no change for that close
        if (project != projects.getFrameOwner()) {
          forgetFrameProject(project);
        }
      }
    });
    // the selector lists the projects in the order of the frame, and that order can change with the same projects
    projects.getFrameOwner().getMessageBus().connect(this).subscribe(ProjectFrameProjectOrderListener.TOPIC, projects::reorder);
    // a project that left the frame while the tree was built sent its close event before this subscription
    List<Project> frameProjects = SettingsFrameProjects.listProjects(projects.getFrameOwner());
    for (Project project : projects.getProjects()) {
      if (!frameProjects.contains(project)) {
        forgetFrameProject(project);
      }
    }
    SettingsFrameGuestJoins.follow(group, coroutineScope, this, hasNewNodes -> {
      if (hasNewNodes) {
        // the tree shows the new nodes. The filter keeps its context, so the modified marks stay
        treeView.reloadWithSelection(filter.context.getCurrentConfigurable());
        settings.reload();
      }
    });
  }

  /**
   * Drops the pages of {@code project} from the tree and {@code project} from the project selector, because {@code project}
   * closes. A page that no project has then leaves the tree, see {@link FrameProjectsConfigurableGroup#forget}.
   */
  void forgetFrameProject(@NotNull Project project) {
    FrameProjectsConfigurableGroup group = myFrameProjectsGroup;
    if (group == null || !group.getProjects().getProjects().contains(project)) {
      return;
    }
    // the pages of the project go first, while the project is alive, and then the selection moves to another project
    Set<Configurable> removed = group.forget(project);
    group.getProjects().remove(project);
    if (!removed.isEmpty()) {
      showTreeWithout(group, removed);
    }
    checkFrameProjectPages();
  }

  /**
   * Shows the tree again after {@code removed} left it. When the current page left, the tree selects its nearest parent
   * that is in the tree, or else the default page.
   */
  private void showTreeWithout(@NotNull FrameProjectsConfigurableGroup group, @NotNull Set<Configurable> removed) {
    List<ConfigurableGroup> groups = List.of(group);
    Configurable current = filter.context.getCurrentConfigurable();
    Configurable toSelect = current;
    // the group compaction can replace a parent with its last child, so only the new tree tells which page is left
    while (toSelect != null && !isInTree(toSelect, groups)) {
      toSelect = filter.context.getParentConfigurable(toSelect);
    }
    if (toSelect == null && current != null) {
      toSelect = findConfigurableOrFirst(DEFAULT_CONFIGURABLE_ID, groups);
    }
    for (Configurable node : removed) {
      filter.context.fireReset(node);
      controllers.remove(node);
      myLeaveState.remove(node);
      myStateSnapshots.remove(node);
    }
    treeView.reloadWithSelection(toSelect);
    settings.reload();
  }

  private static boolean isInTree(@NotNull Configurable configurable, @NotNull List<? extends ConfigurableGroup> groups) {
    return ConfigurableVisitor.find(candidate -> candidate == configurable, groups) != null;
  }

  /** The page with {@code id}, or the first page of the tree when the tree has no such page. */
  private static @Nullable Configurable findConfigurableOrFirst(@NotNull String id, @NotNull List<? extends ConfigurableGroup> groups) {
    Configurable configurable = ConfigurableVisitor.findById(id, groups);
    return configurable != null ? configurable : ConfigurableVisitor.find(ConfigurableVisitor.ALL, groups);
  }

  /** The tree of a window that configures several projects, or {@code null} for the tree of one project. */
  @Nullable FrameProjectsConfigurableGroup getFrameProjectsGroup() {
    return myFrameProjectsGroup;
  }

  /**
   * Applies the changes of the pages of {@code project}, for example before {@code project} closes.
   * Returns {@code false} when a page rejects its values. Then the tree selects that page, and the page shows the error.
   */
  boolean applyFrameProject(@NotNull Project project) {
    if (myFrameProjectsGroup == null) {
      return true;
    }
    Set<String> modifiedIds = new HashSet<>();
    for (FrameProjectConfigurable page : myFrameProjectsGroup.modifiedPagesOf(project)) {
      try {
        // a click on a Swing button holds no write-intent lock, and some pages apply in a write action
        WriteIntentReadAction.runThrowable(() -> page.apply(project));
        modifiedIds.add(page.getId());
      }
      catch (ConfigurationException e) {
        checkFrameProjectPages();
        Map<Configurable, ConfigurationException> errors = new HashMap<>(filter.context.getErrors());
        errors.put(page, e);
        filter.context.fireErrorsChanged(errors, null);
        treeView.select(page);
        return false;
      }
    }
    checkFrameProjectPages();
    if (!modifiedIds.isEmpty()) {
      ApplicationManager.getApplication().getMessageBus().syncPublisher(SettingsDialogListener.TOPIC).afterApply(this, modifiedIds);
    }
    return true;
  }

  /** Drops the changes of the pages of {@code project}, for example before {@code project} closes. */
  void cancelFrameProject(@NotNull Project project) {
    if (myFrameProjectsGroup == null) {
      return;
    }
    for (FrameProjectConfigurable page : myFrameProjectsGroup.modifiedPagesOf(project)) {
      page.cancel(project);
      // the reset drops the mark and the error of the page, and the check marks a page with a change of another project again
      filter.context.fireReset(page);
      checkModifiedInternal(page);
    }
    updateStatus(filter.context.getCurrentConfigurable());
  }

  /** Checks each page of several projects for changes again, because the pages of one project changed or left. */
  private void checkFrameProjectPages() {
    for (Configurable configurable : new ArrayList<>(filter.context.getModified())) {
      if (configurable instanceof FrameProjectConfigurable) {
        checkModifiedInternal(configurable);
      }
    }
    updateStatus(filter.context.getCurrentConfigurable());
  }

  /**
   * Shows the project selector for a page of several projects, and the page of the shown project in that page.
   * The selector lists only the projects that have the page, and it hides when no project has the page.
   */
  private void updateFrameProject(@Nullable Configurable configurable) {
    if (myProjectTabs == null) {
      return;
    }
    boolean visible = false;
    if (configurable instanceof FrameProjectConfigurable frameProject) {
      frameProject.showSelectedProject();
      myProjectTabs.show(frameProject);
      visible = !frameProject.getProjectsWithPage().isEmpty();
    }
    JComponent tabs = myProjectTabs.getComponent();
    if (tabs.isVisible() != visible) {
      tabs.setVisible(visible);
      myContent.revalidate();
      myContent.repaint();
    }
  }

  @ApiStatus.Internal
  public void select(Configurable configurable) {
    treeView.select(configurable);
    editor.select(configurable);
  }

  boolean isSidebarVisible() {
    return mySidebar.isVisible();
  }

  void setSidebarVisible(boolean visible) {
    mySidebar.setVisible(visible);
  }

  /** The search field and the tree. A detached editor gives them to the Settings tool window. */
  @NotNull JComponent getSidebar() {
    return mySidebar;
  }

  /** The banner and the page. A detached editor gives them to the Settings editor tab. */
  @NotNull JComponent getContent() {
    return myContent;
  }

  @ApiStatus.Internal
  public @NotNull SettingsTreeView getTreeView() {
    return treeView;
  }

  SettingsSearch getSearch() {
    return search;
  }

  void setFilter(@Nullable String text) {
    filter.update(text);
  }

  void selectWithFilter(@NotNull Configurable configurable, @Nullable String filterText) {
    if (!myFirstSelectionDone) {
      myNavigationToRepeat = () -> selectWithFilter(configurable, filterText);
    }
    filter.update(filterText);
    treeView.refilterAndSelect(configurable);
  }

  private @NotNull MutableConfigurableGroup.Listener createReloadListener(List<? extends ConfigurableGroup> groups) {
    return new MutableConfigurableGroup.Listener() {
      @Override
      public void handleUpdate() {
        Configurable selected = editor.getConfigurable();
        String id = selected instanceof SearchableConfigurable ? ((SearchableConfigurable)selected).getId() : null;
        editor.reload();
        filter.reload();
        controllers.clear();
        lastController = null;

        Configurable candidate = id == null ? null :ConfigurableVisitor.findById(id, groups);
        if (candidate == null) {
          candidate = ConfigurableVisitor.findById(PluginManagerConfigurable.ID, groups);
        }
        editor.init(candidate, false);
        treeView.reloadWithSelection(candidate);
        settings.reload();
        invalidate();
        repaint();
      }
    };
  }

  private void requestFocusToEditor() {
    JComponent component = editor.getPreferredFocusedComponent();
    if (component != null) {
      IdeFocusManager.findInstanceByComponent(component).requestFocus(component, true);
    }
  }

  private void installSpotlightRemover() {
    final FocusAdapter spotlightRemover = new FocusAdapter() {
      @Override
      public void focusLost(FocusEvent e) {
        final Component comp = e.getOppositeComponent();
        if (comp == search.getTextEditor() || comp == treeView.getTree()) {
          return;
        }
        spotlightPainter.update(null, null, null);
      }

      @Override
      public void focusGained(FocusEvent e) {
        if (!StringUtil.isEmpty(search.getText())) {
          spotlightPainter.updateNow();
        }
      }
    };
    treeView.getTree().addFocusListener(spotlightRemover);
    search.getTextEditor().addFocusListener(spotlightRemover);
  }

  private JComponent withHistoryToolbar(SimpleBanner component, JComponent targetComponent) {
    DefaultActionGroup group = new DefaultActionGroup();
    group.add(ActionUtil.copyFrom(new BackAction(), "Back"));
    group.add(ActionUtil.copyFrom(new ForwardAction(), "Forward"));
    if (myExtraHeaderAction != null) {
      group.add(myExtraHeaderAction);
    }
    JComponent toolbar = ActionUtil.createToolbarComponent(targetComponent, ActionPlaces.SETTINGS_HISTORY, group, true);
    toolbar.setOpaque(false);
    return createHeaderPanel(component, toolbar);
  }

  static @NotNull JComponent createHeaderPanel(@NotNull SimpleBanner banner, @NotNull JComponent toolbar) {
    boolean useCenteredLayout = banner.usesCenteredLayout();
    banner.setBorder(useCenteredLayout ? JBUI.Borders.empty(5, 6, 6, 10) : JBUI.Borders.empty(11, 6, 0, 10));
    JPanel panel = new JPanel(new GridBagLayout());
    panel.setOpaque(false);
    GridBagConstraints gbc = new GridBagConstraints();
    gbc.fill = GridBagConstraints.HORIZONTAL;
    gbc.anchor = useCenteredLayout ? GridBagConstraints.CENTER : GridBagConstraints.NORTH;
    gbc.gridx = 1;
    gbc.weightx = 1;
    panel.add(banner, gbc);
    gbc.gridx = 2;
    gbc.weightx = 0;
    gbc.insets = useCenteredLayout ? JBUI.insetsLeft(2) : JBUI.insets(8, 2, 0, 0);
    panel.add(toolbar, gbc);
    return panel;
  }

  @Override
  public void queryPlace(@NotNull Place place) {
    place.putPath(SELECTED_CONFIGURABLE, properties.getValue(SELECTED_CONFIGURABLE));
  }

  @Override
  public @NotNull ActionCallback navigateTo(@Nullable Place place, boolean requestFocus) {
    Object path = place == null ? null : place.getPath(SELECTED_CONFIGURABLE);
    String id = path instanceof String ? (String)path : null;
    return settings.select(id == null ? null : settings.find(id));
  }

  @Override
  public void uiDataSnapshot(@NotNull DataSink sink) {
    sink.set(History.KEY, myHistory);
    sink.set(Settings.KEY, settings);
    sink.set(SearchTextField.KEY, search);
    Project shownProject = getShownProject();
    if (shownProject != null) {
      sink.set(CommonDataKeys.PROJECT, shownProject);
    }
  }

  /**
   * The project whose settings the editor shows, or {@code null} for the tree of one project.
   * A page of several projects shows {@link FrameProjectConfigurable#getShownProject}. Every other page shows the selected project.
   * The window still belongs to its own project. Only the actions over the editor get this project.
   */
  @Nullable Project getShownProject() {
    FrameProjectsConfigurableGroup group = myFrameProjectsGroup;
    if (group == null) {
      return null;
    }
    Project project = filter.context.getCurrentConfigurable() instanceof FrameProjectConfigurable page
                      ? page.getShownProject()
                      : group.getProjects().getSelected();
    return project.isDisposed() ? null : project;
  }

  @Override
  protected void disposeOnce() {
    if (properties == null || mySplitter == null) return; // if constructor failed, or the editor is detached
    properties.setValue(SPLITTER_PROPORTION, mySplitter.getProportion(), SPLITTER_PROPORTION_DEFAULT_VALUE);
  }

  @Override
  protected Action getApplyAction() {
    return editor.getApplyAction();
  }

  @Override
  protected Action getResetAction() {
    return myResetAllAction;
  }

  /**
   * Gives the value of a table cell that the user still edits to its page. A check for changes that comes before a
   * question about them needs this call first, or it does not see that value.
   */
  void stopFocusedEditing() {
    Window window = SwingUtilities.getWindowAncestor(myContent);
    if (window != null) {
      UIUtil.stopFocusedEditing(window);
    }
  }

  /** Checks the current page for changes at once. Without this call, the editor checks a page only after a delay. */
  public void checkCurrentModified() {
    checkModified(filter.context.getCurrentConfigurable());
  }

  /** Drops every change that waits for Apply, and shows the saved values again. */
  void reset() {
    checkModified(filter.context.getCurrentConfigurable());
    for (Configurable configurable : filter.context.getModified()) {
      filter.context.fireReset(configurable);
      configurable.reset();
    }
  }

  @Override
  protected String getHelpTopic() {
    Configurable configurable = filter.context.getCurrentConfigurable();
    while (configurable != null) {
      String topic = configurable.getHelpTopic();
      if (topic != null) {
        return topic;
      }
      configurable = filter.context.getParentConfigurable(configurable);
    }
    return "preferences";
  }

  @Override
  protected boolean apply() {
    return editor.apply();
  }

  @Override
  protected boolean cancel(AWTEvent source) {
    if (source instanceof KeyEvent && filter.context.isHoldingFilter) {
      search.setText("");
      return false;
    }
    for (Configurable configurable : filter.context.getModified()) {
      configurable.cancel();
      filter.context.fireReset(configurable);
    }
    return super.cancel(source);
  }

  @Override
  protected JComponent getPreferredFocusedComponent() {
    return treeView != null ? treeView.getTree() : editor;
  }

  void setHelpTooltip(@NotNull JButton helpButton) {
    if (UISettings.isIdeHelpTooltipEnabled()) {
      new HelpTooltip().setDescription(HtmlChunk.text(ActionsBundle.actionDescription("HelpTopics"))).installOn(helpButton);
    }
  }

  @Nullable
  Collection<@NlsContexts.ConfigurableName String> getPathNames() {
    return treeView == null ? null : treeView.getPathNames(filter.context.getCurrentConfigurable());
  }

  public void addOptionsListener(OptionsEditorColleague colleague) {
    filter.context.addColleague(colleague);
  }

  void updateStatus(Configurable configurable) {
    filter.updateSpotlight(configurable == null);
    if (editor != null) {
      ConfigurationException exception = filter.context.getErrors().get(configurable);
      boolean isModified = isModified();
      editor.getApplyAction().setEnabled(isModified);
      myResetAllAction.setEnabled(isModified);
      editor.getResetAction().setEnabled(
        isResetActionEnabled(lastController, filter.context.isModified(configurable), exception != null)
      );
      editor.setError(exception);
      editor.revalidate();
    }
    if (configurable != null) {
      EdtScheduler.getInstance().schedule(300, () -> {
        if (!isDisposed && spotlightPainter != null) {
          spotlightPainter.updateNow();
        }
      });
    }
  }

  public boolean isModified() {
    return !filter.context.getModified().isEmpty();
  }

  public @NotNull Set<Configurable> getModifiedConfigurables() {
    return filter.context.getModified();
  }

  static boolean isResetActionEnabled(@Nullable ConfigurableController controller, boolean modified, boolean hasError) {
    return (controller == null || controller.isResetActionVisible()) && (modified || hasError);
  }

  /**
   * Calls {@link Configurable#isModified()} on {@code configurable} and returns the result,
   * or {@code null} if {@link Configurable#createComponent()} has not been called yet
   * (i.e. the configurable was never displayed) or if the call throws (with a warning logged).
   */
  private @Nullable Boolean isModifiedSafely(@NotNull Configurable configurable) {
    if (editor.getContent(configurable) == null) {
      LOG.debug("Configurable " + configurable.getDisplayName() + " was never displayed");
      return null;
    }
    try {
      return configurable.isModified();
    }
    catch (Throwable e) {
      LOG.warn("isModified() failed for " + configurable.getDisplayName(), e);
      return null;
    }
  }

  /**
   * Records the current configurable's modified state at window deactivation time.
   * Call this when the settings window loses focus so the result can be used on reactivation.
   * Also, snapshots the backing {@link PersistentStateComponent} states for all modified
   * configurables that implement {@link BackedByPersistentState}, so that external changes
   * can be detected on focus regain
   */
  public void recordWindowLeaveState() {
    Configurable current = filter.context.getCurrentConfigurable();
    if (current != null) {
      Boolean modified = isModifiedSafely(current);
      if (modified != null) myLeaveState.put(current, modified);
    }
    snapshotModifiedConfigurablesState();
  }

  /**
   * Resets the current configurable if it had no user edits when the window lost focus
   * (myLeaveState=false) but is now isModified=true (external/background change).
   * Call this when the settings window regains focus so external changes become visible.
   * The leave-state entry is consumed (removed) regardless, so any subsequent user edits
   * are not blocked by a stale entry in the apply loop.
   * Non-current configurables are handled lazily: reset on navigation via postUpdateCurrent,
   * and protected at apply time by the myLeaveState skip in the apply loop.
   * Also detects external changes to backing state for modified configurables.
   */
  public void resetUnmodifiedOnWindowFocus() {
    Configurable current = filter.context.getCurrentConfigurable();
    if (current == null) return;
    Boolean leaveState = myLeaveState.remove(current);
    Boolean isModified = isModifiedSafely(current);
    if (isModified == null) return;
    LOG.debug("resetUnmodifiedOnWindowFocus: current=" + current.getDisplayName() + ", leaveState=" + leaveState + ", isModified=" + isModified);
    if (leaveState == Boolean.FALSE && isModified) {
      if (ConfigurableWrapper.cast(NoAutomaticReset.class, current) != null) {
        LOG.debug("resetUnmodifiedOnWindowFocus: skipping reset for " + current.getDisplayName() + " (NoAutomaticReset)");
      }
      else {
        LOG.warn("resetUnmodifiedOnWindowFocus: resetting " + current.getDisplayName());
        current.reset();
        filter.context.fireReset(current);
      }
    }
    detectExternalChangesOnFocusGain();
  }

  private void snapshotModifiedConfigurablesState() {
    myStateSnapshots.clear();
    for (Configurable c : filter.context.getModified()) {
      BackedByPersistentState backed = ConfigurableWrapper.cast(BackedByPersistentState.class, c);
      if (backed == null) continue;
      Map<PersistentStateComponent<?>, Element> snapshots = new LinkedHashMap<>();
      for (PersistentStateComponent<?> psc : backed.getBackingComponents()) {
        Element snapshot = snapshotOf(psc);
        if (snapshot != null) {
          snapshots.put(psc, snapshot);
        }
      }
      if (!snapshots.isEmpty()) {
        myStateSnapshots.put(c, snapshots);
      }
    }
  }

  private void detectExternalChangesOnFocusGain() {
    for (Map.Entry<Configurable, Map<PersistentStateComponent<?>, Element>> entry : myStateSnapshots.entrySet()) {
      Configurable c = entry.getKey();
      for (Map.Entry<PersistentStateComponent<?>, Element> pscEntry : entry.getValue().entrySet()) {
        PersistentStateComponent<?> psc = pscEntry.getKey();
        Element oldSnapshot = pscEntry.getValue();
        Element currentSnapshot = snapshotOf(psc);
        if (currentSnapshot != null && !JDOMUtil.areElementsEqual(oldSnapshot, currentSnapshot)) {
          String message = UIBundle.message("settings.external.change.conflict.notification",
                                             c.getDisplayName(), psc.getClass().getName());
          LOG.warn(message);
          if (Registry.is("ide.settings.external.change.conflict.show.notification")) {
            NotificationGroupManager.getInstance()
              .getNotificationGroup("Settings External Change Conflict")
              .createNotification(message, NotificationType.WARNING)
              .notify(myProject);
          }
          SettingsCounterUsagesCollector.EXTERNAL_CHANGE_WHILE_MODIFIED.log(
            (c instanceof ConfigurableWrapper w ? w.getConfigurable() : c).getClass());
        }
      }
    }
    myStateSnapshots.clear();
  }

  private static @Nullable Element snapshotOf(@NotNull PersistentStateComponent<?> psc) {
    try {
      Object state = psc.getState();
      if (state == null) return null;
      return XmlSerializer.serialize(state);
    }
    catch (Exception e) {
      LOG.debug("Failed to snapshot state of " + psc.getClass().getName(), e);
      return null;
    }
  }

  public String getSelectedConfigurableId() {
    Configurable configurable = editor.getConfigurable();
    if (configurable == null) {
      return null;
    }
    return ConfigurableVisitor.getId(configurable);
  }

  /**
   * The currently selected {@link Configurable}, if any. {@link OptionsEditorColleague}s are
   * only notified of selection <i>changes</i> (see {@link OptionsEditorContext#fireSelected}), so
   * a colleague registered after the initial page was already selected — e.g. a button built
   * while constructing the button panel, after the tree already made its first selection — needs
   * this to synchronize with that initial state instead of waiting for the next navigation.
   */
  @ApiStatus.Internal
  public @Nullable Configurable getSelectedConfigurable() {
    return editor.getConfigurable();
  }

  private void updateController(@Nullable Configurable configurable) {
    Project project = treeView.findConfigurableProject(configurable);
    myBanner.setProjectText(project != null ? getProjectText(project) : null);
    Collection<@NlsContexts.ConfigurableName String> pathNames = treeView.getPathNames(configurable);
    List<Crumb> crumbs = new ArrayList<>();
    if (!pathNames.isEmpty()) {
      List<Action> actions = CopySettingsPathAction.createSwingActions(() -> pathNames);
      for (@NlsContexts.ConfigurableName String name : pathNames) {
        crumbs.add(new Crumb.Impl(null, name, null, actions));
      }
    }
    myBreadcrumbs.setCrumbs(crumbs);

    if (lastController != null) {
      lastController.setBanner(null);
      lastController = null;
    }

    ConfigurableController controller = ConfigurableController.getOrCreate(configurable, controllers);
    if (controller != null) {
      lastController = controller;
      controller.setBanner(myBanner);
    }
    updateFrameProject(configurable);
    updateStatus(configurable);
  }

  void checkModified(Configurable configurable) {
    Configurable parent = filter.context.getParentConfigurable(configurable);
    if (parent != null && ConfigurableWrapper.hasOwnContent(parent)) {
      checkModifiedForItem(parent);
      for (Configurable child : filter.context.getChildren(parent)) {
        checkModifiedForItem(child);
      }
    }
    else if (configurable != null) {
      checkModifiedForItem(configurable);
    }
    updateStatus(configurable);
  }

  private void checkModifiedForItem(@NotNull Configurable configurable) {
    JComponent component = editor.getContent(configurable);
    if (component == null && ConfigurableWrapper.hasOwnContent(configurable)) {
      component = editor.readContent(configurable);
    }
    if (component != null) {
      checkModifiedInternal(configurable);
    }
  }

  private void checkModifiedInternal(Configurable configurable) {
    if (configurable.isModified()) {
      filter.context.fireModifiedAdded(configurable, null);
    }
    else if (!filter.context.getErrors().containsKey(configurable)) {
      filter.context.fireModifiedRemoved(configurable, null);
    }
  }

  private static @NotNull @Nls String getProjectText(@NotNull Project project) {
    IdeUICustomization customization = IdeUICustomization.getInstance();
    return project.isDefault() ?
           customization.projectMessage("configurable.default.project.tooltip") :
           customization.projectMessage("configurable.current.project.tooltip");
  }

  /** A part of a detached editor. It gives the data of the editor to its children, because the editor itself is not shown. */
  private final class DetachedPanel extends JPanel implements UiDataProvider {
    private DetachedPanel() {
      super(new BorderLayout());
    }

    @Override
    public void uiDataSnapshot(@NotNull DataSink sink) {
      SettingsEditor.this.uiDataSnapshot(sink);
    }
  }
}
