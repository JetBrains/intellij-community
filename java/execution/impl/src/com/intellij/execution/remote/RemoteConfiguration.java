// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

/*
 * @author Jeka
 */
package com.intellij.execution.remote;

import com.intellij.debugger.engine.RemoteStateState;
import com.intellij.debugger.impl.GenericDebuggerRunnerSettings;
import com.intellij.debugger.settings.DebuggerSettings;
import com.intellij.diagnostic.logging.LogConfigurationPanel;
import com.intellij.execution.ExecutionBundle;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.Executor;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.JavaRunConfigurationModule;
import com.intellij.execution.configurations.ModuleBasedConfiguration;
import com.intellij.execution.configurations.RemoteConnection;
import com.intellij.execution.configurations.RemoteRunProfile;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.RunConfigurationWithSuppressedDefaultRunAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.options.SettingsEditorGroup;
import com.intellij.openapi.project.Project;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.Collection;

public class RemoteConfiguration extends ModuleBasedConfiguration<JavaRunConfigurationModule, Element>
  implements RunConfigurationWithSuppressedDefaultRunAction, RemoteRunProfile {
  public RemoteConfiguration(final Project project, ConfigurationFactory configurationFactory) {
    super(new JavaRunConfigurationModule(project, true), configurationFactory);
  }

  @Override
  protected @NotNull RemoteConfigurationOptions getOptions() {
    return (RemoteConfigurationOptions)super.getOptions();
  }

  public boolean isUseSocketTransport() {
    return getOptions().getUseSocketTransport();
  }

  public void setUseSocketTransport(boolean useSocketTransport) {
    getOptions().setUseSocketTransport(useSocketTransport);
  }

  public boolean isServerMode() {
    return getOptions().getServerMode();
  }

  public void setServerMode(boolean serverMode) {
    getOptions().setServerMode(serverMode);
  }

  public @Nullable String getShmemAddress() {
    return getOptions().getShmemAddress();
  }

  public void setShmemAddress(@Nullable String shmemAddress) {
    getOptions().setShmemAddress(shmemAddress);
  }

  public @Nullable String getHost() {
    return getOptions().getHost();
  }

  public void setHost(@Nullable String host) {
    getOptions().setHost(host);
  }

  public @Nullable String getPort() {
    return getOptions().getPort();
  }

  public void setPort(@Nullable String port) {
    getOptions().setPort(port);
  }

  public boolean isAutoRestart() {
    return getOptions().getAutoRestart();
  }

  public void setAutoRestart(boolean autoRestart) {
    getOptions().setAutoRestart(autoRestart);
  }

  public RemoteConnection createRemoteConnection() {
    boolean useSocketTransport = isUseSocketTransport();
    return new RemoteConnection(useSocketTransport, getHost(), useSocketTransport ? getPort() : getShmemAddress(), isServerMode());
  }

  @Override
  public RunProfileState getState(final @NotNull Executor executor, final @NotNull ExecutionEnvironment env) throws ExecutionException {
    final GenericDebuggerRunnerSettings debuggerSettings = (GenericDebuggerRunnerSettings)env.getRunnerSettings();
    if (debuggerSettings != null) {
      // sync self state with execution environment's state if available
      debuggerSettings.LOCAL = false;
      debuggerSettings.setDebugPort(isUseSocketTransport() ? getPort() : getShmemAddress());
      debuggerSettings.setTransport(isUseSocketTransport() ? DebuggerSettings.SOCKET_TRANSPORT : DebuggerSettings.SHMEM_TRANSPORT);
    }
    return new RemoteStateState(getProject(), createRemoteConnection(), this, isAutoRestart());
  }

  @Override
  public @NotNull SettingsEditor<? extends RunConfiguration> getConfigurationEditor() {
    SettingsEditorGroup<RemoteConfiguration> group = new SettingsEditorGroup<>();
    group.addEditor(ExecutionBundle.message("run.configuration.configuration.tab.title"), new RemoteConfigurable(getProject()));
    group.addEditor(ExecutionBundle.message("logs.tab.title"), new LogConfigurationPanel<>());
    RemoteConfigurationExtensionManager.Companion.getInstance().appendEditors(this, group);
    return group;
  }

  @Override
  public @Unmodifiable Collection<Module> getValidModules() {
    return getAllModules();
  }
}
