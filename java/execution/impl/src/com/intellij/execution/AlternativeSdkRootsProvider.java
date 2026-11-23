// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution;

import com.intellij.execution.configurations.ConfigurationWithAlternativeJre;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.util.registry.Registry;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * The SDKs that the run configurations of a project use as an alternative JRE.
 * <p>
 * With the registry key {@code index.run.configuration.jre}, the project indexes these SDKs also when no module uses them.
 * {@link AlternativeJreSdksSynchronizer} holds them in the workspace model.
 */
public final class AlternativeSdkRootsProvider {
  public static boolean shouldIndexAlternativeJre() {
    return Registry.is("index.run.configuration.jre");
  }

  public static boolean hasEnabledAlternativeJre(@NotNull RunnerAndConfigurationSettings settings) {
    return settings.getConfiguration() instanceof ConfigurationWithAlternativeJre jreConf &&
           jreConf.isAlternativeJrePathEnabled();
  }

  public static @NotNull List<Sdk> getAdditionalProjectJdksToIndex(@NotNull Project project) {
    if (shouldIndexAlternativeJre()) {
      return getAdditionalProjectJdks(project);
    }
    return Collections.emptyList();
  }

  public static @NotNull List<Sdk> getAdditionalProjectJdks(@NotNull Project project) {
    return RunManager.getInstance(project).getAllConfigurationsList().stream()
      .map(conf -> conf instanceof ConfigurationWithAlternativeJre jreConf && jreConf.isAlternativeJrePathEnabled() ?
        jreConf.getAlternativeJrePath() : null)
      .filter(Objects::nonNull)
      .map(ProjectJdkTable.getInstance(project)::findJdk)
      .filter(Objects::nonNull)
      .distinct()
      .toList();
  }

  /**
   * Updates the indexed alternative JRE SDKs after a change of a run configuration.
   */
  public static void reindexIfNeeded(@NotNull Project project) {
    if (!shouldIndexAlternativeJre() || project.isDefault() || project.isDisposed()) return;
    project.getService(AlternativeJreSdksSynchronizer.class).scheduleSync();
  }
}
