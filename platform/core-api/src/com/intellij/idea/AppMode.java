// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.idea;

import com.intellij.openapi.project.Project;
import com.intellij.util.PlatformUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

@ApiStatus.Internal
public final class AppMode {
  public static final String FORCE_PLUGIN_UPDATES = "idea.force.plugin.updates";

  private static final String AWT_HEADLESS = "java.awt.headless";

  private static boolean isHeadless;
  private static boolean isCommandLine;
  private static boolean isLightEdit;
  private static boolean disableNonBundledPlugins;
  private static boolean dontReopenProjects;
  private static boolean isRemoteDevHost;
  private static boolean statisticsAllowedByStarter;
  private static boolean isConfigImportPending;

  public static boolean isDisableNonBundledPlugins() {
    return disableNonBundledPlugins;
  }

  public static boolean isDontReopenProjects() {
    return dontReopenProjects;
  }

  /// Disable some speculative service initializations to speed up Light Edit startup
  ///
  /// This DOES NOT guarantee that the IDE will be run in Light Edit mode.
  ///
  /// @see com.intellij.ide.lightEdit.LightEditService#isLightEditProject(Project)
  @ApiStatus.Obsolete
  public static boolean isLightEdit() {
    return isLightEdit;
  }

  public static boolean isCommandLine() {
    return isCommandLine;
  }

  public static boolean isHeadless() {
    return isHeadless;
  }

  /// Returns `true` if the running [com.intellij.openapi.application.ApplicationStarter] opted in to reporting
  /// feature usage statistics, see `ApplicationStarter#getShouldReportStatistics`.
  ///
  /// Statistics are suppressed in a headless mode unless a starter opts in. This flag does not grant
  /// permission to collect anything on its own – the user consent is checked separately,
  /// see `StatisticsUploadAssistant#isCollectAllowed`.
  public static boolean isStatisticsAllowedByStarter() {
    return statisticsAllowedByStarter;
  }

  /// Must be called during startup, before the application container is created.
  @ApiStatus.Internal
  public static void setStatisticsAllowedByStarter(boolean value) {
    statisticsAllowedByStarter = value;
  }

  /// Tells whether the config import is pending: the process is headless, it skipped the config import of its own
  /// config directory, and at its start the marker file `migrate.config` asks to merge the config of the previous
  /// version.
  ///
  /// The next start with a UI then imports the config into the same directory.
  /// So such a process must not write the settings that the config import brings.
  /// The flag does not change while the process runs.
  /// A remote development host never has this flag, because no start with a UI follows it.
  @ApiStatus.Internal
  public static boolean isConfigImportPending() {
    return isConfigImportPending;
  }

  /// Sets the flag of [#isConfigImportPending()].
  ///
  /// `importConfigIfNeeded` in `com/intellij/platform/ide/bootstrap/config.kt` calls it once at startup.
  /// The readers are `SettingsMigrationRunner` and `AppLayerService` of settings v2.
  @ApiStatus.Internal
  public static void setConfigImportPending(boolean value) {
    isConfigImportPending = value;
  }

  /// Returns `true` if the IDE is running as a remote development host.
  /// This is an internal method supposed to be used only from code running during early startup phases.
  /// If the instance container is initialized (in particular, in any plugin code), its equivalent
  /// [com.intellij.platform.ide.productMode.IdeProductMode#isBackend()] should be used instead.
  ///
  /// @see PlatformUtils#isJetBrainsClient
  public static boolean isRemoteDevHost() {
    return isRemoteDevHost;
  }

  public static boolean isMonolith() {
    return !PlatformUtils.isJetBrainsClient() && !isRemoteDevHost();
  }

  /// Returns `true` if the IDE is running from a development build, not a regular installation.
  /// The IDE can be started with the development build by running '\* (dev build)' configuration from source code,
  /// also some tests use this mode.
  ///
  /// In this mode, modules and plugins are loaded by different classloaders – the same way as in production mode.
  /// However, the layout of class-files and resources may differ from the real production layout.
  ///
  /// @see com.intellij.ide.plugins.PluginManagerCore#isRunningFromSources
  public static boolean isRunningFromDevBuild() {
    return Boolean.getBoolean("idea.use.dev.build.server");
  }

  public static void setFlags(@NotNull List<String> args) {
    WellKnownCommand knownCommand = WellKnownCommand.getCommandFor(args);

    isHeadless = Boolean.getBoolean(AWT_HEADLESS) || knownCommand != null && knownCommand.isHeadless;
    isCommandLine = isHeadless || knownCommand != null && knownCommand.isCommandLine;

    if (isHeadless) {
      System.setProperty(AWT_HEADLESS, Boolean.TRUE.toString());
    }

    isRemoteDevHost = knownCommand != null && knownCommand.isRemoteDevHost;

    isLightEdit = (
      Boolean.parseBoolean(System.getProperty("idea.force.light.edit.mode")) ||
      (knownCommand == null && !isHeadless && mayHappenToBeAFile(args))
    );

    if (ApplicationStartArguments.DISABLE_NON_BUNDLED_PLUGINS.isSet(args) || knownCommand != null && knownCommand.disablesNonBundledPlugins) {
      disableNonBundledPlugins = true;
    }
    if (ApplicationStartArguments.DONT_REOPEN_PROJECTS.isSet(args)) {
      dontReopenProjects = true;
    }
  }

  private static boolean mayHappenToBeAFile(@NotNull List<String> args) {
    for (String arg : args) {
      // If not an option
      if (!arg.startsWith("-")) {
        try {
          Path path = Paths.get(arg);
          return Files.isRegularFile(path) || !Files.exists(path);
        }
        catch (Throwable t) {
          return false;
        }
      }
      else if (arg.equals("-l") || arg.equals("--line") || arg.equals("-c") || arg.equals("--column")) {
        return true;
      }
    }
    return false;
  }

  @TestOnly
  public static void setHeadlessInTestMode(boolean headless) {
    isHeadless = headless;
    isCommandLine = true;
    isLightEdit = false;
  }

  public static @Nullable String getDevIdeaProjectDir() {
    return System.getProperty("idea.dev.project.root");
  }
}
