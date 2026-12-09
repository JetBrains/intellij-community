// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.impl;

import com.intellij.execution.ExecutionBundle;
import com.intellij.execution.Executor;
import com.intellij.execution.ExecutorRegistry;
import com.intellij.execution.ExecutorRegistryImpl;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.actions.ExecutorAction;
import com.intellij.execution.actions.RunConfigurationsComboBoxAction;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.ui.FrameRunConfigurations;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.keymap.KeymapUtil;
import com.intellij.openapi.options.ex.SingleConfigurableEditor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.wm.ToolWindowId;
import com.intellij.ui.components.JBOptionButton;
import com.intellij.util.ArrayUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JRootPane;
import javax.swing.KeyStroke;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static com.intellij.ui.components.JBOptionButton.getDefaultTooltip;

public class EditConfigurationsDialog extends SingleConfigurableEditor {
  protected Executor myExecutor;
  private final @NotNull Project myProject;
  private @Nullable Action myRunAction;
  private final List<AnAction> myExecutorActions = new ArrayList<>();
  private final @Nullable DataContext myDataContext;
  /** Tells if the dialog opens with a new configuration. */
  private final boolean myForNewConfiguration;

  public EditConfigurationsDialog(@NotNull Project project) {
    this(project, (DataContext)null);
  }

  public EditConfigurationsDialog(@NotNull Project project, @Nullable DataContext dataContext) {
    this(project, RunConfigurableKt.createRunConfigurationConfigurable(project), null, dataContext);
  }

  public EditConfigurationsDialog(@NotNull Project project, @NotNull RunConfigurable configurable, @Nullable DataContext dataContext) {
    this(project, configurable, null, dataContext);
  }

  public EditConfigurationsDialog(@NotNull Project project, @Nullable ConfigurationFactory factory) {
    this(project, RunConfigurableKt.createRunConfigurationConfigurable(project), factory, null);
  }

  /**
   * Opens the dialog with a new configuration of {@code factory}.
   * The Run button applies the changes and starts the new configuration, see {@link EditConfigurationsDialogCustomizer}.
   */
  @ApiStatus.Internal
  public EditConfigurationsDialog(@NotNull Project project, @NotNull ConfigurationFactory factory, @NotNull DataContext dataContext) {
    this(project, RunConfigurableKt.createRunConfigurationConfigurable(project), factory, dataContext);
  }

  private EditConfigurationsDialog(@NotNull Project project, @NotNull RunConfigurable runConfigurable, @Nullable ConfigurationFactory factory, @Nullable DataContext dataContext) {
    // the super constructor calls createActions(), and the buttons depend on the data context and the new configuration
    myDataContext = dataContext;
    myForNewConfiguration = factory != null;
    super(project, runConfigurable, "#com.intellij.execution.impl.EditConfigurationsDialog", IdeModalityType.IDE);

    myProject = project;

    getConfigurable().getTree().registerKeyboardAction((_) -> {
      clickDefaultButton();
    }, KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), JComponent.WHEN_FOCUSED);
    getConfigurable().setDialogUpdateCallback(() -> updateDialog());

    getConfigurable().initTreeSelectionListener(getDisposable());
    setTitle(getDialogTitle());
    setHorizontalStretch(1.3F);
    RunnerAndConfigurationSettings initial;
    if (factory != null) {
      // the tree selects the new configuration
      initial = addRunConfiguration(factory).getSettings();
    } else {
      getConfigurable().selectConfigurableOnShow();
      initial = getConfigurable().getInitialSelectedConfiguration();
    }
    updateSelectedExecutor(initial);
  }

  @Override
  public RunConfigurable getConfigurable() {
    return (RunConfigurable)super.getConfigurable();
  }

  private @NotNull SingleConfigurationConfigurable<RunConfiguration> addRunConfiguration(final @NotNull ConfigurationFactory factory) {
    final RunConfigurable configurable = getConfigurable();
    final SingleConfigurationConfigurable<RunConfiguration> configuration = configurable.createNewConfiguration(factory);

    if (!isVisible()) {
       getContentPanel().addComponentListener(new ComponentAdapter() {
         @Override
         public void componentShown(ComponentEvent e) {
           configurable.updateRightPanel(configuration);
           getContentPanel().removeComponentListener(this);
         }
       });
    }
    return configuration;
  }

  @Override
  protected void doOKAction() {
    RunConfigurable configurable = getConfigurable();
    if (isForOneExecutor()) {
      // OK starts the selected configuration, and the right panel follows the selection of the tree with a delay
      configurable.showSelectedNode();
      if (configurable.getSelectedConfiguration() == null) {
        return;
      }
    }
    super.doOKAction();
    if (isOK()) {
      // if configurable was not modified, apply was not called and Run Configurable has not called 'updateActiveConfigurationFromSelected'
      configurable.updateActiveConfigurationFromSelected();
    }
  }

  @Override
  protected @NotNull DialogStyle getStyle() {
    return DialogStyle.COMPACT;
  }

  @Override
  protected Action @NotNull [] createActions() {
    Action[] actions = super.createActions();
    if (myExecutor != null) {
      return actions;
    }
    myRunAction = new AbstractAction() {
      @Override
      public void actionPerformed(ActionEvent e) {
        SingleConfigurationConfigurable<RunConfiguration> selected = getConfigurable().getSelectedConfiguration();
        // the button follows the selection of the tree with a delay, so a click can come for a node that is not a configuration
        if (selected == null || myExecutor == null) {
          return;
        }
        applyAndRun(selected.getSettings(), myExecutor);
      }
    };

    EditConfigurationsDialogCustomizer customizer = EditConfigurationsDialogCustomizer.getInstance();
    if (customizer != null && myDataContext != null && myForNewConfiguration) {
      return customizer.createNewConfigurationActions(actions, getOKAction(), myRunAction);
    }
    myRunAction.putValue(MAC_ACTION_ORDER, -100);
    return ArrayUtil.prepend(myRunAction, actions);
  }

  /**
   * Tells if the Run button starts the selected configuration only with the Run executor.
   */
  private static boolean isRunOnly() {
    EditConfigurationsDialogCustomizer customizer = EditConfigurationsDialogCustomizer.getInstance();
    return customizer != null && customizer.isRunOnly();
  }

  private static @NotNull @NlsContexts.DialogTitle String getDialogTitle() {
    EditConfigurationsDialogCustomizer customizer = EditConfigurationsDialogCustomizer.getInstance();
    return customizer != null ? customizer.getTitle() : ExecutionBundle.message("run.debug.dialog.title");
  }

  @Override
  protected JButton createJButtonForAction(Action action) {
    if (action == myRunAction) {
      JBOptionButton button = new JBOptionButton(action, null);
      button.setHideDisabledOptions(true);
      button.setAddSeparator(false);
      button.setOptionTooltipText(getDefaultTooltip());
      button.setIconTextGap(JBUI.CurrentTheme.ActionsList.elementIconGap());
      JRootPane rootPane = getRootPane();
      // a headless dialog has no root pane
      if (action.getValue(DEFAULT_ACTION) != null && rootPane != null) {
        rootPane.setDefaultButton(button);
      }
      return button;
    }
    return super.createJButtonForAction(action);
  }

  private void updateSelectedExecutor(@Nullable RunnerAndConfigurationSettings selected) {
    if (myRunAction == null) return;
    boolean runOnly = isRunOnly();
    Executor executor = null;
    if (selected != null && !runOnly) {
      executor = ExecutionManagerImpl.getInstance(projectOf(selected)).getRecentExecutor(selected);
    }
    if (executor == null) {
      executor = ExecutorRegistry.getInstance().getExecutorById(DefaultRunExecutor.EXECUTOR_ID);
      if (executor != null && selected != null && !canRun(selected, executor)) {
        executor = runOnly ? null : ExecutorRegistry.getInstance().getExecutorById(ToolWindowId.DEBUG);
        if (executor != null && !canRun(selected, executor)) {
          executor = null;
        }
      }
    }
    updateRunButton(executor, selected);
  }

  private boolean canRun(@Nullable RunnerAndConfigurationSettings settings, Executor executor) {
    return settings != null && ExecutorRegistryImpl.RunnerHelper.canRun(projectOf(settings), executor, settings.getConfiguration());
  }

  /** The project of {@code settings}. The dialog of a frame with several run projects shows the configurations of all of them. */
  private @NotNull Project projectOf(@NotNull RunnerAndConfigurationSettings settings) {
    return FrameRunConfigurations.projectOf(settings, myProject);
  }

  private void updateRunButton(@Nullable Executor executor, @Nullable RunnerAndConfigurationSettings selected) {
    myExecutor = executor;
    JBOptionButton button = (JBOptionButton)Objects.requireNonNull(getButton(Objects.requireNonNull(myRunAction)));
    button.setVisible(executor != null && myDataContext != null);
    // a directory, a folder or a type has no configuration to start
    button.setEnabled(executor != null && myDataContext != null && selected != null);
    if (executor != null) {
      boolean runOnly = isRunOnly();
      myRunAction.putValue(Action.NAME, executor.getActionName());
      button.setText(executor.getActionName());
      // a default Run button has no icon, as OK has none
      button.setIcon(myRunAction.getValue(DEFAULT_ACTION) != null ? null : executor.getIcon());
      myExecutorActions.forEach(action -> action.unregisterCustomShortcutSet(getContentPanel()));
      myExecutorActions.clear();
      if (selected == null) {
        button.setOptions((Action[])null);
        button.setToolTipText(null);
        return;
      }
      List<AnAction> actions = new ArrayList<>();
      if (!runOnly) {
        RunConfigurationsComboBoxAction.forAllExecutors(o -> {
          if (o != executor) {
            actions.add(createAction(selected, o));
          }
        });
      }
      button.setOptions(actions);
      ExecutorAction action = createAction(selected, executor);
      String tooltip = UIUtil.removeMnemonic(executor.getStartActionText(selected.getName()));
      String actionShortcut = KeymapUtil.getFirstKeyboardShortcutText(action);
      if(!actionShortcut.isEmpty()) {
        tooltip += " (" + actionShortcut + ")";
      }

      button.setToolTipText(tooltip);
    }
  }

  private @NotNull ExecutorAction createAction(@NotNull RunnerAndConfigurationSettings selected, @NotNull Executor executor) {
    return new ExecutorAction(executor) {
      {
        AnAction action = ActionManager.getInstance().getAction(executor.getId());
        if (action != null) {
          setShortcutSet(action.getShortcutSet());
          registerCustomShortcutSet(getContentPanel(), null);
        }
        myExecutorActions.add(this);
      }

      @Override
      public void actionPerformed(@NotNull AnActionEvent e) {
        applyAndRun(selected, executor);
      }

      @Override
      protected RunnerAndConfigurationSettings getSelectedConfiguration(@NotNull AnActionEvent e) {
        return selected;
      }
    };
  }

  /**
   * Applies the changes and closes the dialog as OK does, and then starts {@code settings} with {@code executor}.
   * When the apply fails, the dialog stays open and starts nothing.
   */
  private void applyAndRun(@NotNull RunnerAndConfigurationSettings settings, @NotNull Executor executor) {
    DataContext dataContext = Objects.requireNonNull(myDataContext);
    doOKAction();
    if (isOK()) {
      ExecutorRegistryImpl.RunnerHelper.run(projectOf(settings), settings.getConfiguration(), settings, dataContext, executor);
    }
  }

  /** Tells if the dialog has no Run button, and OK starts the selected configuration with {@link #myExecutor}. */
  private boolean isForOneExecutor() {
    return myExecutor != null && myRunAction == null;
  }

  private void updateDialog() {
    if (isForOneExecutor()) {
      updateDialogForSingleExecutor();
    }
    else {
      SingleConfigurationConfigurable<RunConfiguration> configurable = getConfigurable().getSelectedConfiguration();
      updateSelectedExecutor(configurable == null ? null : configurable.getSettings());
    }
  }

  private void updateDialogForSingleExecutor() {
    @Nls StringBuilder buffer = new StringBuilder();
    buffer.append(myExecutor.getId());
    SingleConfigurationConfigurable<RunConfiguration> configuration = getConfigurable().getSelectedConfiguration();
    if (configuration == null) {
      // a directory, a folder or a type has no configuration to start
      setOKActionEnabled(false);
    }
    else {
      buffer.append(" - ");
      buffer.append(configuration.getNameText());

      ReadAction.nonBlocking(() -> canRun(configuration.getSettings(), myExecutor))
        .finishOnUiThread(ModalityState.current(), canRun -> {
          // the selection can change before the answer comes
          if (getConfigurable().getSelectedConfiguration() == configuration) {
            setOKActionEnabled(canRun);
          }
        })
        .expireWith(getDisposable())
        .submit(AppExecutorUtil.getAppExecutorService());
    }
    setTitle(buffer.toString());
  }
}