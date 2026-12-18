// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run;

import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.SimpleConfigurationType;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.components.BaseState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NotNullLazyValue;
import com.intellij.platform.eel.provider.EelNioBridgeServiceKt;
import com.intellij.sh.ShBundle;
import com.intellij.sh.ShLanguage;
import org.jetbrains.annotations.NotNull;

public final class ShConfigurationType extends SimpleConfigurationType {
  ShConfigurationType() {
    super("ShConfigurationType", ShLanguage.INSTANCE.getID(),
          ShBundle.message("sh.run.configuration.description.0.configuration", ShLanguage.INSTANCE.getID()),
          NotNullLazyValue.lazy(() -> AllIcons.Nodes.Console));
  }

  /**
   * Creates the template with the default values. When {@link ShRunConfigurationNewEditor#isEnabled()},
   * the template has the Command run kind. A new configuration gets the run kind of the template.
   * The template has no interpreter, because the platform also calls this method to read each stored configuration.
   * {@link ShRunConfiguration#onNewConfigurationCreated()} gives a new configuration the default shell.
   */
  @Override
  public @NotNull RunConfiguration createTemplateConfiguration(@NotNull Project project) {
    ShRunConfiguration configuration = new ShRunConfiguration(project, this, ShLanguage.INSTANCE.getID());
    if (ShRunConfigurationNewEditor.isEnabled()) {
      configuration.setExecuteScriptFile(false);
    }
    String projectPath = project.getBasePath();
    if (projectPath != null) {
      configuration.setScriptWorkingDirectory(projectPath);
    }
    return configuration;
  }

  public static ShConfigurationType getInstance() {
    return ConfigurationTypeUtil.findConfigurationType(ShConfigurationType.class);
  }

  @Override
  public @NotNull Class<? extends BaseState> getOptionsClass() {
    return ShRunConfigurationOptions.class;
  }

  @Override
  public boolean isDumbAware() {
    return true;
  }

  @Override
  public boolean isEditableInDumbMode() {
    return true;
  }

  /**
   * @deprecated use {@link ShShellDetection#getDefaultShellPathBlocking} instead
   */
  @Deprecated
  public static @NotNull String getDefaultShell(@NotNull Project project) {
    return EelNioBridgeServiceKt.asNioPath(ShShellDetection.getDefaultShellPathBlocking(project)).toString();
  }
}