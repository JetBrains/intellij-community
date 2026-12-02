// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests;

import com.google.common.collect.Maps;
import com.intellij.idea.TestFor;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.junit5.TestApplication;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.terminal.LocalTerminalDirectRunner;
import org.jetbrains.plugins.terminal.ShellStartupOptions;
import org.jetbrains.plugins.terminal.runner.LocalShellIntegrationInjector;
import org.jetbrains.plugins.terminal.runner.LocalTerminalStartCommandBuilder;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.intellij.terminal.tests.runner.LocalShellIntegrationInjectorTest.useCurrentDirectoryAsWorkingDirectory;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestFor(classes = {LocalTerminalDirectRunner.class, LocalTerminalStartCommandBuilder.class})
@TestApplication
public class TerminalShellCommandTest {
  @Test
  public void testDontAddAnything() {
    Assumptions.assumeTrue(SystemInfo.isUnix);
    doTest(new String[]{"myshell", "someargs", "-i"}, "myshell someargs -i", Maps.newHashMap());
    doTest(new String[]{"myshell", "someargs", "--login"}, "myshell someargs --login", Maps.newHashMap());
  }

  @Test
  public void testAddInteractiveOrLogin() {
    Assumptions.assumeTrue(SystemInfo.isLinux || SystemInfo.isMac);
    if (SystemInfo.isLinux) {
      contains("bash someargs", true, Maps.newHashMap(), "-i", "someargs", "bash");
      contains("bash someargs", false, Maps.newHashMap(), "-i", "someargs", "bash");
    }
    else {
      contains("bash someargs", true, Maps.newHashMap(), "someargs", "bash");
      contains("bash someargs", false, Maps.newHashMap(), "--login", "someargs", "bash");
    }
  }

  @Test
  public void testAddRcConfig() {
    Assumptions.assumeTrue(SystemInfo.isUnix);
    hasRcConfig("bash -i", "bash/bash-integration.bash", Maps.newHashMap());
    hasRcConfig("bash --login", "bash/bash-integration.bash", Maps.newHashMap());
    Map<String, String> envs = Maps.newHashMap();
    hasRcConfig("bash --rcfile ~/.bashrc", "bash/bash-integration.bash", envs);
    assertTrue(envs.get("JEDITERM_USER_RCFILE").contains(".bashrc"));
  }

  private List<String> getCommand(@NotNull String shellPath, @NotNull Map<String, String> envs, boolean shellIntegration) {
    List<String> shellCommand = LocalTerminalStartCommandBuilder.convertShellPathToCommand(shellPath);
    if (shellIntegration) {
      ShellStartupOptions options = injectShellIntegration(shellCommand, envs);
      envs.clear();
      envs.putAll(options.getEnvVariables());
      return Objects.requireNonNull(options.getShellCommand());
    }
    return shellCommand;
  }

  private void hasRcConfig(String path, String configName, Map<String, String> envs) {
    List<String> res = getCommand(path, envs, true);
    assertEquals("--rcfile", res.get(1));
    assertTrue(res.get(2).contains(configName));
  }

  private void doTest(String[] expected, String path, Map<String, String> envs) {
    assertEquals(Arrays.asList(expected), getCommand(path, envs, true));
  }

  private void contains(@NotNull String shellPath, boolean shellIntegration, Map<String, String> envs, String... item) {
    List<String> result = getCommand(shellPath, envs, shellIntegration);
    for (String i : item) {
      assertTrue(result.contains(i), i + " isn't in " + StringUtil.join(result, " "));
    }
  }

  private static @NotNull ShellStartupOptions injectShellIntegration(
    @NotNull List<String> shellCommand,
    @NotNull Map<String, String> envs
  ) {
    ShellStartupOptions options = useCurrentDirectoryAsWorkingDirectory(new ShellStartupOptions.Builder())
      .shellCommand(shellCommand).envVariables(envs).build();
    return LocalShellIntegrationInjector.injectShellIntegration(options, false, true);
  }

}
