// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl;

import com.intellij.ide.IdeBundle;
import com.intellij.ide.plugins.IdeaPluginDescriptor;
import com.intellij.ide.plugins.ListPluginModel;
import com.intellij.ide.plugins.PluginDependencyImpl;
import com.intellij.ide.plugins.PluginManagementPolicy;
import com.intellij.ide.plugins.PluginManagerConfigurable;
import com.intellij.ide.plugins.PluginManagerConfigurablePanel;
import com.intellij.ide.plugins.PluginManagerMain;
import com.intellij.ide.plugins.PluginNode;
import com.intellij.ide.plugins.PluginsGroupType;
import com.intellij.ide.plugins.newui.ListPluginComponent;
import com.intellij.ide.plugins.newui.MultiSelectionEventHandler;
import com.intellij.ide.plugins.newui.MyPluginModel;
import com.intellij.ide.plugins.newui.PluginDetailsPageComponent;
import com.intellij.ide.plugins.newui.PluginModelFacade;
import com.intellij.ide.plugins.newui.PluginUiModel;
import com.intellij.ide.plugins.newui.PluginUiModelAdapter;
import com.intellij.ide.plugins.newui.PluginsGroup;
import com.intellij.ide.plugins.newui.PluginsGroupComponent;
import com.intellij.ide.plugins.newui.UiPluginManager;
import com.intellij.ide.plugins.newui.UpdateDialogPluginDetailsPageCustomizationStrategy;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ApplicationNamesInfo;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.progress.PerformInBackgroundOption;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Divider;
import com.intellij.openapi.util.text.StringUtilRt;
import com.intellij.openapi.wm.impl.welcomeScreen.WelcomeFrame;
import com.intellij.platform.ide.CoreUiCoroutineScopeHolder;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.labels.LinkListener;
import com.intellij.ui.components.panels.NonOpaquePanel;
import com.intellij.ui.components.panels.OpaquePanel;
import com.intellij.ui.components.panels.Wrapper;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.JBDimension;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@ApiStatus.Internal
public class PluginUpdateDialog extends DialogWrapper {
  private final @NotNull MyPluginModel myPluginModel;
  protected final PluginsGroupComponent myPluginsPanel;
  private final PluginsGroup myGroup = new PluginsGroup("", PluginsGroupType.UPDATE);
  private final PluginDetailsPageComponent myDetailsPage;
  private final JLabel myTotalLabel = new JLabel();
  private final ActionLink myIgnoreAction;
  private final JBCheckBox myAutoUpdateOption;

  private @Nullable Runnable myFinishCallback;

  @RequiresEdt
  public PluginUpdateDialog(@Nullable Project project,
                            @NotNull Collection<PluginUiModel> updates,
                            @Nullable Collection<PluginUiModel> customRepositoryPlugins,
                            Map<PluginId, PluginUiModel> installedPlugins) {
    super(project, true);

    myIgnoreAction = new ActionLink(IdeBundle.message("updates.ignore.updates.button", updates.size()), e -> {
      doIgnoreUpdateAction(e);
    });

    myAutoUpdateOption =
      new JBCheckBox(IdeBundle.message("updates.auto.update.title"), UpdateSettings.getInstance().getState().isPluginsAutoUpdateEnabled());

    myPluginModel = new MyPluginModel(project) {
      @Override
      public void runRestartButton(@NotNull Component component) {
        doOKAction();
      }

      @Override
      protected @Nullable Collection<PluginUiModel> getCustomRepoPlugins() {
        return customRepositoryPlugins;
      }
    };

    myPluginModel.setTopController(Configurable.TopComponentController.EMPTY);

    //noinspection unchecked
    myDetailsPage = new PluginDetailsPageComponent(new PluginModelFacade(myPluginModel),
                                                   LinkListener.NULL,
                                                   true,
                                                   UpdateDialogPluginDetailsPageCustomizationStrategy.INSTANCE);
    myDetailsPage.setOnlyUpdateMode();

    MultiSelectionEventHandler eventHandler = new MultiSelectionEventHandler();

    myPluginsPanel = new PluginsGroupComponent(eventHandler) {
      @Override
      protected @NotNull ListPluginComponent createListComponent(@NotNull PluginUiModel model,
                                                                 @NotNull PluginsGroup group,
                                                                 @NotNull ListPluginModel listPluginModel) {
        if (!(model.isFromMarketplace())) {
          PluginNode node = new PluginNode(model.getPluginId(), model.getName(), "0");
          node.setDescription(model.getDescription());
          node.setChangeNotes(model.getChangeNotes());
          node.setVersion(model.getVersion());
          node.setVendor(model.getVendor());
          node.setVendorDetails(model.getOrganization());
          List<PluginDependencyImpl> dependencies =
            ContainerUtil.map(model.getDependencies(), it -> new PluginDependencyImpl(it.getPluginId(), null, it.isOptional()));
          node.setDependencies(dependencies);
          model = new PluginUiModelAdapter(node);
        }
        return createListPluginComponent(model, group, listPluginModel, installedPlugins.get(model.getPluginId()));
      }
    };
    PluginManagerConfigurablePanel.registerCopyProvider(myPluginsPanel);
    myPluginsPanel.setSelectionListener(_ -> myDetailsPage.showPlugins(myPluginsPanel.getSelection()));

    for (PluginUiModel descriptor : updates) {
      myGroup.addModel(descriptor);
    }
    myGroup.sortByName();
    myPluginsPanel.addGroup(myGroup);

    setOKButtonText(IdeBundle.message("plugins.configurable.update.button"));
    updateButtons();
    init();

    JRootPane rootPane = getPeer().getRootPane();
    if (rootPane != null) {
      rootPane.setPreferredSize(new JBDimension(800, 600));
    }
    setTitle(IdeBundle.message("dialog.title.plugin.updates"));
  }

  protected @NotNull ListPluginComponent createListPluginComponent(
    @NotNull PluginUiModel model, @NotNull PluginsGroup group,
    @NotNull ListPluginModel listPluginModel, @Nullable PluginUiModel installedPlugin) {
    var scope = ApplicationManager.getApplication().getService(CoreUiCoroutineScopeHolder.class).coroutineScope;
    @SuppressWarnings("unchecked")
    ListPluginComponent component =
      new ListPluginComponent(new PluginModelFacade(myPluginModel), model, group, listPluginModel, LinkListener.NULL, scope, true);
    component.setOnlyUpdateMode(installedPlugin);
    component.getChooseUpdateButton().addActionListener(e -> updateButtons());
    return component;
  }

  public static boolean showDialogAndUpdateDownloaders(@NotNull Collection<PluginDownloader> downloaders, @NotNull PluginUpdateDialog dialog) {
    if (dialog.showAndGet()) {
      Set<PluginId> selectedPlugins = ContainerUtil.map2Set(dialog.getSelectedPluginModels(), PluginUiModel::getPluginId);
      List<PluginDownloader> selectedDownloaders = ContainerUtil.filter(downloaders, downloader -> selectedPlugins.contains(downloader.getId()));
      runUpdateAll(selectedDownloaders, dialog.getContentPanel(), dialog.myFinishCallback, null);
      return true;
    }
    return false;
  }

  public static boolean showDialogAndUpdate(@NotNull PluginUpdateDialog dialog) {
    if (dialog.showAndGet()) {
      PluginUpdateHandler.installUpdatesInBackground(dialog.getSelectedPluginModels(), dialog.getContentPanel(), dialog.myFinishCallback, null);
      return true;
    }
    return false;
  }

  protected void doIgnoreUpdateAction(ActionEvent e) {
    close(CANCEL_EXIT_CODE);
    UpdateCheckerFacade.getInstance()
      .ignorePlugins(ContainerUtil.map(myGroup.ui.plugins, ListPluginComponent::getPluginDescriptor));
  }

  private void updateButtons() {
    long total = 0;
    int count = 0;

    for (ListPluginComponent plugin : myGroup.ui.plugins) {
      if (plugin.getChooseUpdateButton().isSelected()) {
        count++;

        IdeaPluginDescriptor descriptor = plugin.getPluginDescriptor();
        if (descriptor instanceof PluginNode) {
          total += ((PluginNode)descriptor).getIntegerSize();
        }
      }
    }

    myTotalLabel.setText(IdeBundle.message("plugin.update.dialog.total.label",
                                           StringUtilRt.formatFileSize(total).toUpperCase(Locale.ENGLISH)));
    myTotalLabel.setVisible(total > 0);
    getOKAction().setEnabled(count > 0);
  }

  public void setFinishCallback(@NotNull Runnable finishCallback) {
    myFinishCallback = finishCallback;
  }

  public @Nullable Runnable getFinishCallback() {
    return myFinishCallback;
  }

  public @NotNull List<PluginUiModel> getSelectedPluginModels() {
    List<PluginUiModel> selectedPlugins = new ArrayList<>();
    for (ListPluginComponent plugin : myGroup.ui.plugins) {
      if (plugin.getChooseUpdateButton().isSelected()) {
        selectedPlugins.add(plugin.getPluginModel());
      }
    }
    return selectedPlugins;
  }

  @Override
  protected void doOKAction() {
    super.doOKAction();

    if (PluginManagementPolicy.getInstance().isPluginAutoUpdateAllowed()) {
      UpdateOptions state = UpdateSettings.getInstance().getState();
      boolean selected = myAutoUpdateOption.isSelected();
      if (state.isPluginsAutoUpdateEnabled() != selected) {
        UiPluginManager.getInstance().setPluginsAutoUpdateEnabled(selected);
      }
    }
  }

  public static void runUpdateAll(@NotNull Collection<PluginDownloader> toDownload,
                                  @Nullable JComponent ownerComponent,
                                  @Nullable Runnable finishCallback,
                                  @Nullable Consumer<Boolean> customRestarter) {
    runUpdateAll(toDownload, ownerComponent, finishCallback, customRestarter, PluginUpdateProgressSink.NONE);
  }

  public static void runUpdateAll(@NotNull Collection<PluginDownloader> toDownload,
                                  @Nullable JComponent ownerComponent,
                                  @Nullable Runnable finishCallback,
                                  @Nullable Consumer<Boolean> customRestarter,
                                  @NotNull PluginUpdateProgressSink progressSink) {
    String message = IdeBundle.message("updates.notification.title", ApplicationNamesInfo.getInstance().getFullProductName());
    new Task.Backgroundable(null, message, true, PerformInBackgroundOption.DEAF) {
      @Override
      public void run(@NotNull ProgressIndicator indicator) {
        List<PluginDownloader> downloaders = downloadPluginUpdates(toDownload, indicator, progressSink);
        if (downloaders.isEmpty()) {
          return;
        }

        ApplicationManager.getApplication().invokeLater(() -> {
          List<IdeaPluginDescriptor> installedDescriptors = installPluginUpdates(downloaders);

          boolean restartRequired = downloaders.size() != installedDescriptors.size();
          if (customRestarter != null) {
            customRestarter.accept(restartRequired);
            return;
          }
          if (PluginManagementPolicy.getInstance().isPluginAutoUpdateAllowed() &&
              !UpdateSettings.getInstance().getState().isPluginsAutoUpdateEnabled()) {
            notifyAboutAutoUpdatePossibility(myProject);
          }
          PluginAutoUpdateMonolithEnabler.INSTANCE.notifyAboutEnabledAutoUpdateIfNeeded(myProject);
          if (!restartRequired) {
            UpdateCheckerFacade.getInstance().getNotificationGroupForPluginUpdateResults()
              .createNotification(getUpdateNotificationMessage(installedDescriptors),
                                  NotificationType.INFORMATION)
              .setDisplayId("plugins.updated.without.restart")
              .notify(myProject);
          }
          else if (WelcomeFrame.getInstance() == null) {
            PluginManagerMain.notifyPluginsUpdated(null);
          }
          else {
            PluginManagerConfigurable.shutdownOrRestartApp();
          }
        }, ownerComponent != null ? ModalityState.stateForComponent(ownerComponent) : ModalityState.defaultModalityState());
      }

      @Override
      public void onFinished() {
        if (finishCallback != null) {
          finishCallback.run();
        }
      }

      private @NotNull List<IdeaPluginDescriptor> installPluginUpdates(@NotNull List<PluginDownloader> downloaders) {
        List<IdeaPluginDescriptor> installedDescriptors = new ArrayList<>();
        for (PluginDownloader downloader : downloaders) {
          try {
            if (downloader.installDynamically(ownerComponent)) {
              installedDescriptors.add(downloader.getDescriptor());
            }
          }
          catch (Exception e) {
            Logger.getInstance(PluginUpdateDialog.class).info(e);
          }
        }
        return installedDescriptors;
      }

      private static @NotNull @Nls String getUpdateNotificationMessage(@NotNull List<? extends IdeaPluginDescriptor> descriptors) {
        if (descriptors.size() == 1) {
          IdeaPluginDescriptor descriptor = descriptors.get(0);
          return IdeBundle.message("notification.content.updated.plugin.to.version", descriptor.getName(), descriptor.getVersion());
        }
        else {
          String names = descriptors.stream()
            .map(IdeaPluginDescriptor::getName)
            .collect(Collectors.joining(", "));
          return IdeBundle.message("notification.content.updated.plugins", names);
        }
      }
    }.queue();
  }

  private static @NotNull List<PluginDownloader> downloadPluginUpdates(@NotNull Collection<PluginDownloader> toDownload,
                                                                       @NotNull ProgressIndicator indicator,
                                                                       @NotNull PluginUpdateProgressSink progressSink) {
    LinkedHashSet<@Nls String> errors = new LinkedHashSet<>();
    try {
      List<PluginDownloader> downloaders = ContainerUtil.map(toDownload,
                                                             downloader -> downloader.withErrorsConsumer(errors::add));
      return UpdateInstaller.downloadPluginUpdates(downloaders, indicator, progressSink);
    }
    finally {
      if (!errors.isEmpty()) {
        String text = String.join("\n\n", errors); //NON-NLS
        PluginDownloader.showErrorDialog(text);
      }
    }
  }

  private static void notifyAboutAutoUpdatePossibility(Project project) {
    Notification notification =
      UpdateCheckerFacade.getInstance().getNotificationGroupForPluginUpdateResults()
        .createNotification(IdeBundle.message("updates.plugins.notification.title"),
                            IdeBundle.message("updates.plugins.autoupdate.notification.message"), NotificationType.INFORMATION)
        .addAction(new NotificationAction(IdeBundle.message("updates.auto.update.title")) {
          @Override
          public void actionPerformed(@NotNull AnActionEvent e, @NotNull Notification notification) {
            UiPluginManager.getInstance().setPluginsAutoUpdateEnabled(true);
            notification.expire();
          }
        })
        .addAction(new NotificationAction(IdeBundle.message("label.dont.show")) {
          @Override
          public void actionPerformed(@NotNull AnActionEvent e, @NotNull Notification notification) {
            notification.setDoNotAskFor(null);
            notification.expire();
          }
        });
    notification.configureDoNotAskOption("updates.plugins.autoupdate.notification",
                                         IdeBundle.message("updates.plugins.autoupdate.notification.do.not.ask.display"));
    notification.notify(project);
  }

  @Override
  public void doCancelAction() {
    close(CANCEL_EXIT_CODE);
  }

  @Override
  protected JPanel createSouthAdditionalPanel() {
    JPanel panel = new Wrapper(myIgnoreAction);
    panel.setBorder(JBUI.Borders.emptyLeft(10));
    return panel;
  }

  @Override
  protected @NotNull JPanel createButtonsPanel(@NotNull List<? extends JButton> buttons) {
    JPanel panel = super.createButtonsPanel(buttons);
    if (PluginManagementPolicy.getInstance().isPluginAutoUpdateAllowed()) {
      JPanel buttonsPanel = new NonOpaquePanel(new BorderLayout(JBUI.scale(10), 0));
      buttonsPanel.add(myAutoUpdateOption, BorderLayout.WEST);
      buttonsPanel.add(panel);
      return buttonsPanel;
    }
    return panel;
  }

  @Override
  protected String getHelpId() {
    return "plugin.update.dialog";
  }

  @Override
  protected @NotNull DialogStyle getStyle() {
    return DialogStyle.COMPACT;
  }

  @Override
  protected String getDimensionServiceKey() {
    return "#com.intellij.openapi.updateSettings.impl.PluginUpdateInfoDialog";
  }

  @Override
  protected JComponent createCenterPanel() {
    OnePixelSplitter splitter = new OnePixelSplitter(false, 0.45f) {
      @Override
      protected Divider createDivider() {
        Divider divider = super.createDivider();
        divider.setBackground(PluginManagerConfigurable.SEARCH_FIELD_BORDER_COLOR);
        return divider;
      }
    };

    myGroup.ui.panel.getParent().remove(myGroup.ui.panel);
    myGroup.ui.panel.setPreferredSize(new Dimension());

    splitter.setFirstComponent(createLeftPanel());
    splitter.setSecondComponent(myDetailsPage);

    return splitter;
  }

  protected @NotNull JComponent createLeftPanel() {
    JPanel leftPanel = new JPanel(new BorderLayout());
    leftPanel.add(PluginManagerConfigurablePanel.createScrollPane(myPluginsPanel, true));

    var banner = PluginAutoUpdateMonolithEnabler.INSTANCE.createBannerIfNeeded();
    if (banner != null) {
      leftPanel.add(banner, BorderLayout.NORTH);
    }

    OpaquePanel titlePanel = new OpaquePanel(new BorderLayout(), PluginManagerConfigurable.MAIN_BG_COLOR);
    titlePanel.setBorder(JBUI.Borders.empty(13, 12));
    leftPanel.add(titlePanel, BorderLayout.SOUTH);

    myTotalLabel.setForeground(PluginsGroupComponent.SECTION_HEADER_FOREGROUND);
    titlePanel.add(myTotalLabel);

    return leftPanel;
  }
}
