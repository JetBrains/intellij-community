// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl;

import com.intellij.ide.AppLifecycleListener;
import com.intellij.ide.IdeBundle;
import com.intellij.ide.plugins.IdeaPluginDescriptor;
import com.intellij.ide.plugins.newui.PluginUpdatesService;
import com.intellij.ide.plugins.newui.PluginModelAsyncOperationsExecutor;
import com.intellij.ide.plugins.newui.PluginUiModel;
import com.intellij.ide.plugins.newui.PluginUpdateSubscription;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.application.ApplicationInfo;
import com.intellij.openapi.application.ApplicationNamesInfo;
import com.intellij.openapi.application.productMigration.MigrationState;
import com.intellij.openapi.application.productMigration.MigrationStatus;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.updateSettings.impl.productMigration.MigrationLaunchKt;
import com.intellij.openapi.updateSettings.impl.productMigration.MigrationOfferKt;
import com.intellij.openapi.updateSettings.impl.productMigration.MigrationStateKt;
import com.intellij.openapi.updateSettings.impl.productMigration.PlatformUpdateDecision;
import com.intellij.openapi.util.BuildNumber;
import com.intellij.platform.ide.productMode.IdeProductMode;
import com.intellij.util.containers.ContainerUtil;
import kotlin.Unit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.intellij.ide.actions.SettingsEntryPointAction.ActionProvider;
import static com.intellij.ide.actions.SettingsEntryPointAction.UpdateAction;
import static com.intellij.ide.actions.SettingsEntryPointAction.updateState;

final class UpdateSettingsEntryPointActionProvider implements ActionProvider {
  private static final String NEXT_RUN_KEY_BUILD = "NextRunPlatformUpdateBuild";
  private static final String NEXT_RUN_KEY_VERSION = "NextRunPlatformUpdateVersion";
  private static final String NEXT_RUN_KEY_SELF_BUILD = "NextRunPlatformUpdateSelfBuild";
  private static final String NEXT_RUN_KEY_RELEASE_CHANNEL = "NextRunPlatformUpdateReleaseChannel";
  private static final String NEXT_RUN_KEY_MIGRATION = "NextRunPlatformUpdateMigration";

  private static boolean myNewPlatformUpdate;
  private static @Nullable String myNextRunPlatformUpdateVersion;
  private static @Nullable PlatformUpdates.Loaded myPlatformUpdateInfo;
  private static @Nullable List<String> myIncompatiblePluginNames;

  private static @Nullable Set<String> myAlreadyShownPluginUpdates;
  private static @Nullable Collection<PluginUiModel> myUpdatesForPlugins;
  private static @Nullable Collection<PluginUiModel> myCustomRepositoryPlugins;
  private static @Nullable Collection<PluginDownloader> myLocalUpdatesForPlugins;

  private static PluginUpdateSubscription myPluginUpdatesSubscription;

  private static boolean myEnableUpdateAction = true;

  static final class LifecycleListener implements AppLifecycleListener {
    @Override
    public void appStarted() {
      MigrationOfferKt.restoreMigrationRestartState();
      preparePrevPlatformUpdate();
      initPluginsListeners();
    }
  }

  private static void preparePrevPlatformUpdate() {
    // An external update manager owns the updates, so the IDE announces none, see UpdateChecker.getPlatformUpdates
    if (!UpdateSettings.getInstance().isCheckNeeded() || ExternalUpdateManager.ACTUAL != null) {
      return;
    }

    PropertiesComponent properties = PropertiesComponent.getInstance();
    BuildNumber newBuildForUpdate;
    BuildNumber newBuildForUpdateSelfBuild;
    try {
      newBuildForUpdate = BuildNumber.fromString(properties.getValue(NEXT_RUN_KEY_BUILD));
      newBuildForUpdateSelfBuild = BuildNumber.fromString(properties.getValue(NEXT_RUN_KEY_SELF_BUILD));
    }
    catch (Exception ignore) {
      return;
    }

    if (newBuildForUpdate != null &&
        newBuildForUpdateSelfBuild != null) {
      if (newBuildForUpdate.compareTo(ApplicationInfo.getInstance().getBuild()) > 0 &&
          newBuildForUpdateSelfBuild.compareTo(ApplicationInfo.getInstance().getBuild()) == 0) {
        myNextRunPlatformUpdateVersion = properties.getValue(NEXT_RUN_KEY_VERSION);

        if (myNextRunPlatformUpdateVersion != null) {
          myNewPlatformUpdate = true;
          IdeUpdateWidgetState.getInstance().onUpdateFound(properties.getBoolean(NEXT_RUN_KEY_RELEASE_CHANNEL, false));
          updateState();
        }
        else {
          clearNextRunProperties(properties);
        }
      }
      else {
        clearNextRunProperties(properties);
      }
    }
  }

  private static void clearNextRunProperties(@NotNull PropertiesComponent properties) {
    properties.unsetValue(NEXT_RUN_KEY_BUILD);
    properties.unsetValue(NEXT_RUN_KEY_VERSION);
    properties.unsetValue(NEXT_RUN_KEY_SELF_BUILD);
    properties.unsetValue(NEXT_RUN_KEY_RELEASE_CHANNEL);
    properties.unsetValue(NEXT_RUN_KEY_MIGRATION);
  }

  private static void initPluginsListeners() {
    if (myPluginUpdatesSubscription == null) {
      myPluginUpdatesSubscription = PluginUpdatesService.getInstance().subscribe(updateResult -> {
        if (updateResult.getEnabledUpdates().isEmpty()) {
          newUpdatesForPlugins(null);
          myCustomRepositoryPlugins = null;
          return;
        }
        if (!UpdateSettings.getInstance().isPluginsCheckNeeded()) {
          return;
        }
        newUpdatesForPlugins(new ArrayList<>(updateResult.getEnabledUpdates()));
        myCustomRepositoryPlugins = new ArrayList<>(updateResult.getPluginNods());
      });
    }
  }

  static void clearUpdatesInfo() {
    setPlatformUpdateInfo(null);
    IdeUpdateWidgetState.getInstance().onUpdateFound(false);
    newPlatformUpdate(null, null, (String)null, null);
    updateState();
  }

  /**
   * Forgets an announced platform update, because a completed check has not found it again.
   * The plugin updates stay: the same check reports them on its own.
   */
  static void clearPlatformUpdateInfo() {
    setPlatformUpdateInfo(null);
    IdeUpdateWidgetState.getInstance().onUpdateFound(false);
    myNextRunPlatformUpdateVersion = null;
    updateState();
  }

  /**
   * The user has declined the build: it is never announced again, and the toolbar button stops announcing it right away.
   */
  static void skipUpdate(@NotNull PlatformUpdates.Loaded platformUpdateInfo) {
    UpdateSettings.getInstance().getIgnoredBuildNumbers()
      .add(platformUpdateInfo.getNewBuild().getNumber().asStringWithoutProductCode());
    clearPlatformUpdateInfo();
  }

  public static void newPlatformUpdate(@NotNull PlatformUpdates.Loaded platformUpdateInfo,
                                       @NotNull List<PluginUiModel> updatesForPlugins,
                                       @NotNull List<String> incompatiblePluginNames,
                                       @NotNull List<PluginDownloader> localUpdatesForPlugins) {
    UpdateSettings settings = UpdateSettings.getInstance();
    if (settings.isCheckNeeded()) {
      setPlatformUpdateInfo(platformUpdateInfo);
      IdeUpdateWidgetState.getInstance().onUpdateFound(isReleaseChannel(platformUpdateInfo));
    }
    else {
      setPlatformUpdateInfo(null);
      IdeUpdateWidgetState.getInstance().onUpdateFound(false);
    }
    if (settings.isPluginsCheckNeeded()) {
      newPlatformUpdate(updatesForPlugins, incompatiblePluginNames, null, localUpdatesForPlugins);
    }
    else {
      newPlatformUpdate(null, null, (String)null, null);
    }
    updateState();
  }

  private static void setPlatformUpdateInfo(@Nullable PlatformUpdates.Loaded platformUpdateInfo) {
    myPlatformUpdateInfo = platformUpdateInfo;
    myNewPlatformUpdate = platformUpdateInfo != null;

    PropertiesComponent properties = PropertiesComponent.getInstance();
    if (platformUpdateInfo == null) {
      clearNextRunProperties(properties);
    }
    else {
      BuildInfo build = platformUpdateInfo.getNewBuild();
      properties.setValue(NEXT_RUN_KEY_BUILD, build.getNumber().toString());
      properties.setValue(NEXT_RUN_KEY_VERSION, build.getVersion());
      properties.setValue(NEXT_RUN_KEY_SELF_BUILD, ApplicationInfo.getInstance().getBuild().asString());
      properties.setValue(NEXT_RUN_KEY_RELEASE_CHANNEL, isReleaseChannel(platformUpdateInfo));
      properties.setValue(NEXT_RUN_KEY_MIGRATION, build.getDistribution() != null);
    }
  }

  /**
   * Only major and minor releases are announced by {@link IdeUpdateToolbarWidget}; EAP and nightly builds keep the update item
   * in the {@link com.intellij.ide.actions.SettingsEntryPointAction} menu.
   */
  private static boolean isReleaseChannel(@NotNull PlatformUpdates.Loaded platformUpdateInfo) {
    UpdateChannel channel = platformUpdateInfo.getUpdatedChannel();
    return channel.getLicensing() == UpdateChannel.Licensing.RELEASE && channel.getStatus() == ChannelStatus.RELEASE;
  }

  private static void newPlatformUpdate(@Nullable List<PluginUiModel> updatesForPlugins,
                                        @Nullable List<String> incompatiblePluginNames,
                                        @Nullable String nextRunPlatformUpdateVersion,
                                        @Nullable List<PluginDownloader> localUpdatesForPlugins) {
    myUpdatesForPlugins = updatesForPlugins;
    myIncompatiblePluginNames = incompatiblePluginNames;
    myNextRunPlatformUpdateVersion = nextRunPlatformUpdateVersion;
    myLocalUpdatesForPlugins = localUpdatesForPlugins;
  }

  public static void newPluginUpdates(@NotNull Collection<PluginUiModel> updatesForPlugins,
                                      @NotNull Collection<PluginUiModel> customRepositoryPlugins) {
    if (UpdateSettings.getInstance().isPluginsCheckNeeded()) {
      myUpdatesForPlugins = updatesForPlugins;
      myCustomRepositoryPlugins = customRepositoryPlugins;
    }
    else {
      myUpdatesForPlugins = null;
      myCustomRepositoryPlugins = null;
    }
    updateState();
  }

  public static @Nullable Collection<PluginUiModel> getPendingUpdates() {
    return myUpdatesForPlugins;
  }

  private static void newUpdatesForPlugins(@Nullable Collection<PluginUiModel> updatesForPlugins) {
    myUpdatesForPlugins = ContainerUtil.isEmpty(updatesForPlugins) ? null : updatesForPlugins;
    updateState();
  }

  static void removePluginsUpdate(@NotNull List<? extends IdeaPluginDescriptor> descriptors) {
    if (myAlreadyShownPluginUpdates != null) {
      myAlreadyShownPluginUpdates.removeIf(name -> ContainerUtil.exists(descriptors, descriptor -> name.equals(descriptor.getName())));
    }
    if (myUpdatesForPlugins != null) {
      Set<PluginId> pluginIds = ContainerUtil.map2Set(descriptors,
                                                      IdeaPluginDescriptor::getPluginId);
      List<PluginUiModel> updatesForPlugins = ContainerUtil.filter(myUpdatesForPlugins,
                                                                      downloader -> !pluginIds.contains(downloader.getPluginId()));
      if (myUpdatesForPlugins.size() != updatesForPlugins.size()) {
        newUpdatesForPlugins(updatesForPlugins);
      }
    }
  }

  private static boolean isAlreadyShownPluginUpdates() {
    return myUpdatesForPlugins == null || ContainerUtil.isEmpty(myAlreadyShownPluginUpdates) ||
           ContainerUtil.exists(myUpdatesForPlugins, plugin -> !myAlreadyShownPluginUpdates.contains(plugin.getName()));
  }

  private static void updateAlreadyShownPluginUpdates() {
    if (myUpdatesForPlugins != null) {
      if (myAlreadyShownPluginUpdates == null) {
        myAlreadyShownPluginUpdates = new HashSet<>();
      }
      myUpdatesForPlugins.forEach(plugin -> myAlreadyShownPluginUpdates.add(plugin.getName()));
    }
  }

  private static void setEnableUpdateAction(boolean value) {
    myEnableUpdateAction = value;
  }

  static @Nullable PlatformUpdates.Loaded getPlatformUpdateInfo() {
    return myPlatformUpdateInfo;
  }

  static boolean hasIncompatiblePlugins() {
    return !ContainerUtil.isEmpty(myIncompatiblePluginNames);
  }

  static void showPlatformUpdateDialog(@Nullable Project project, @NotNull PlatformUpdates.Loaded platformUpdateInfo) {
    if (platformUpdateInfo.getNewBuild().getDistribution() != null) {
      MigrationOfferKt.runMigrationCheck(project);
      return;
    }
    PlatformUpdateDialog dialog = new PlatformUpdateDialog(project, platformUpdateInfo, true,
                                                          myLocalUpdatesForPlugins, myIncompatiblePluginNames);
    // The toolbar button keeps announcing the update after it has been started, so the info has to be kept as well
    if (dialog.showAndGet() && !IdeUpdateWidgetState.isUpdateAvailable()) {
      clearUpdatesInfo();
    }
  }

  private record ReloadResult(@NotNull PlatformUpdates updates,
                              @NotNull PlatformUpdateDecision decision,
                              @Nullable PluginUpdatesModel pluginUpdates) { }

  static @Nullable PlatformUpdates.Loaded reloadPlatformUpdateInfo(@Nullable Project project) {
    ReloadResult result = ProgressManager.getInstance()
      .run(new Task.WithResult<>(project,
                                 IdeBundle.message("find.ide.update.title"),
                                 true) {

        @Override
        protected @NotNull ReloadResult compute(@NotNull ProgressIndicator indicator) {
          PlatformUpdates platformUpdates = UpdateChecker.getPlatformUpdates(UpdateSettings.getInstance(), indicator);
          PlatformUpdateDecision decision = MigrationOfferKt.decidePlatformUpdate(platformUpdates, true, false, getMigrationStatus(),
                                                                                    MigrationOfferKt.isMigrationInstallRunning(),
                                                                                    false, false);
          PlatformUpdates.Loaded announced = decision.getAnnounced();
          PluginUpdatesModel pluginResults = announced != null ? getInternalPluginUpdates(announced, indicator) : null;
          return new ReloadResult(platformUpdates, decision, pluginResults);
        }

        private static PluginUpdatesModel getInternalPluginUpdates(@NotNull PlatformUpdates.Loaded loadedResult,
                                                                               @NotNull ProgressIndicator indicator) {
          return PluginUpdateHandler.loadAndStorePluginUpdates(loadedResult.getNewBuild().getApiVersion().asString(),
                                                               indicator);
        }
      });

    PlatformUpdates platformUpdateInfo = result.updates();
    PluginUpdatesModel pluginUpdatesModel = result.pluginUpdates();
    PlatformUpdates.Loaded migration = result.decision().getMigrationAnnounced();
    if (migration != null) {
      setPlatformUpdateInfo(migration);
      IdeUpdateWidgetState.getInstance().onUpdateFound(isReleaseChannel(migration));
      return migration;
    }
    if (result.decision().getMigrationInstalling()) {
      // the update check shows nothing while the migration distribution installs
      clearUpdatesInfo();
      UpdateChecker.updateAndShowResult(project);
      return null;
    }
    if (platformUpdateInfo instanceof PlatformUpdates.Loaded loadedUpdate && pluginUpdatesModel != null) {
      setPlatformUpdateInfo(loadedUpdate);
      IdeUpdateWidgetState.getInstance().onUpdateFound(isReleaseChannel(loadedUpdate));
      newPlatformUpdate(new ArrayList<>(pluginUpdatesModel.getPluginUpdates()),
                        pluginUpdatesModel.getIncompatiblePluginNames(),
                        null,
                        pluginUpdatesModel.getDownloaders());
      return loadedUpdate;
    }

    if (platformUpdateInfo instanceof PlatformUpdates.ConnectionError) {
      String errorMessage = ((PlatformUpdates.ConnectionError)platformUpdateInfo).getError().getMessage();
      Messages.showErrorDialog(project,
                               IdeBundle.message("updates.error.connection.failed", errorMessage),
                               IdeBundle.message("find.ide.update.title"));
    }
    else {
      Messages.showInfoMessage(project,
                               IdeBundle.message("updates.no.updates.notification"),
                               IdeBundle.message("find.ide.update.title"));
      clearUpdatesInfo();
    }
    return null;
  }

  @Override
  public @NotNull Collection<UpdateAction> getUpdateActions(@NotNull DataContext context) {
    Collection<UpdateAction> actions = new ArrayList<>();

    if (MigrationOfferKt.isMigrationRestartInMenu()) {
      actions.add(new MigrationRestartAction());
    }

    // when the update is announced by IdeUpdateToolbarWidget, only plugin updates are left for the Settings menu
    boolean ideUpdateInToolbar = IdeUpdateWidgetState.isUpdateAvailable();

    if (!ideUpdateInToolbar && myNextRunPlatformUpdateVersion != null) {
      boolean isMigration = PropertiesComponent.getInstance().getBoolean(NEXT_RUN_KEY_MIGRATION);
      actions.add(new IdeUpdateAction(myNextRunPlatformUpdateVersion, isMigration) {
        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
          if (reloadPlatformUpdateInfo(e.getProject()) != null) {
            super.actionPerformed(e);
          }
        }
      });
    }
    else if (!ideUpdateInToolbar && myPlatformUpdateInfo != null) {
      BuildInfo build = myPlatformUpdateInfo.getNewBuild();
      actions.add(new IdeUpdateAction(build.getVersion(), build.getDistribution() != null));
    }
    // todo[AL/RS] separate action for plugins compatible with both old and new builds
    else if (myUpdatesForPlugins != null && !myUpdatesForPlugins.isEmpty() && !IdeProductMode.isBackend()) {
      int size = myUpdatesForPlugins.size();

      actions.add(new UpdateAction(size == 1
                                   ? IdeBundle.message("settings.entry.point.update.plugin.action",
                                                       myUpdatesForPlugins.iterator().next().getName())
                                   : IdeBundle.message("settings.entry.point.update.plugins.action", size)) {
        @Override
        public boolean isPluginUpdate() {
          return true;
        }

        @Override
        public boolean isNewAction() {
          return isAlreadyShownPluginUpdates();
        }

        @Override
        public void markAsRead() {
          updateAlreadyShownPluginUpdates();
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
          e.getPresentation().setEnabled(myEnableUpdateAction);
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
          return ActionUpdateThread.BGT;
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
          PluginModelAsyncOperationsExecutor.INSTANCE.findPlugins(ContainerUtil.map(myUpdatesForPlugins, PluginUiModel::getPluginId), installedPlugins -> {
            var dialog = new PluginUpdateDialog(e.getProject(), myUpdatesForPlugins, myCustomRepositoryPlugins, installedPlugins);
            dialog.setFinishCallback(() -> setEnableUpdateAction(true));
            setEnableUpdateAction(false);
            if (!PluginUpdateDialog.showDialogAndUpdate(dialog)) {
              setEnableUpdateAction(true);
            }
            return Unit.INSTANCE;
          });
        }
      });
    }

    return actions;
  }

  private static @Nullable MigrationStatus getMigrationStatus() {
    MigrationState state = MigrationStateKt.migrationStateStore().get();
    return state != null ? state.getStatus() : null;
  }

  /** "Restart to Update" for the installed migration distribution, while the widget is not shown. */
  private static final class MigrationRestartAction extends UpdateAction {
    private MigrationRestartAction() {
      super(IdeBundle.message("update.toolbar.widget.restart.text"));
    }

    @Override
    public boolean isIdeUpdate() {
      return true;
    }

    @Override
    public boolean isRestartRequired() {
      return true;
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
      MigrationLaunchKt.restartToMigration();
    }
  }

  private static class IdeUpdateAction extends UpdateAction {
    /** A migration build is not a version of this product, so its item does not name the product and the version. */
    protected IdeUpdateAction(@NotNull String version, boolean isMigration) {
      super(isMigration
            ? IdeBundle.message("settings.entry.point.update.migration.action")
            : IdeBundle.message("settings.entry.point.update.ide.action", ApplicationNamesInfo.getInstance().getFullProductName(),
                                version));
    }

    @Override
    public boolean isIdeUpdate() {
      return true;
    }

    @Override
    public boolean isNewAction() {
      return myNewPlatformUpdate;
    }

    @Override
    public void markAsRead() {
      //noinspection AssignmentToStaticFieldFromInstanceMethod
      myNewPlatformUpdate = false;
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
      showPlatformUpdateDialog(e.getProject(), Objects.requireNonNull(myPlatformUpdateInfo));
    }
  }
}
