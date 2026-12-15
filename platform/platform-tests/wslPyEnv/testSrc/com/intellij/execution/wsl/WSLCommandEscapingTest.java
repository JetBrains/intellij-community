// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.wsl;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.PtyCommandLine;
import com.intellij.execution.process.CapturingProcessHandler;
import com.intellij.execution.process.ProcessOutput;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static com.intellij.execution.wsl.WslTestFixturesKt.wslFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
@ExtendWith(ProgressJobExtension.class)
public final class WSLCommandEscapingTest {
  private static final TestFixture<WslFixture> wslFixture = wslFixture();

  private final TestFixture<Path> myTempDirectory = tempPathFixture();

  @Test
  public void testEmptyParams() throws Exception {
    assertEchoOutput("");
    assertEchoOutput("", "a");
    assertEchoOutput("a", "", "b");
    assertEchoOutput("", "a", "", "", "b", "");
  }

  @Test
  public void testCommandLineEscaping() throws Exception {
    assertEchoOutput();
    assertEchoOutput("asd");
    assertEchoOutput("\"test\"");
    assertEchoOutput("'test'");
    assertEchoOutput("(asd)");
    assertEchoOutput("& &");
    assertEchoOutput("&& exit && exit");
    assertEchoOutput("a&b[");
    assertEchoOutput(".*");
    assertEchoOutput("*");
    assertEchoOutput("\\\\\\\"");
    assertEchoOutput("  ");
    assertEchoOutput("_ \"  ' ) \\");
    assertEchoOutput("' ''' '' '");
    assertEchoOutput("$ ]&<>:\"|'(*)[$PATH");
  }

  @Test
  public void testMiscParamEscaping() throws Exception {
    List<String> params = List.of(
      " &",
      " \\A&",
      " `",
      "##\\#",
      "#&\\",
      "#&\\&",
      "#&\\A",
      "#&\\A\\",
      "#&\\A\\\\",
      "#A&",
      "#A& \\A",
      "#A&A",
      "#A&~",
      "#A&~A",
      "#A&~\\A",
      "#AA",
      "#A\\",
      "#\\",
      "#\\ ",
      "#\\#",
      "#\\&",
      "#\\A",
      "#\\A#",
      "#\\\\",
      "#\\\\\\A",
      "&A\\",
      "&\\ ",
      "&\\A",
      "&\\\\",
      "A#\\A",
      "A\\$",
      "\\#",
      "\\#\\",
      "\\$",
      "\\$(",
      "\\$A",
      "\\$\\",
      "\\$\\$",
      "\\&",
      "\\&\\",
      "\\A",
      "\\A#",
      "\\A&",
      "\\A& ",
      "\\A\\",
      "\\\\",
      "\\\\&A\\",
      "\\\\&\\A",
      "\\\\&\\A~A",
      "\\\\A",
      "\\\\A\\",
      "\\`",
      "~\\#",
      "~\\`",
      "~\\`HELLO"
    );
    assertEchoOutput(params);
  }

  private static void assertEchoOutput(String... echoParams) throws ExecutionException {
    assertEchoOutput(Arrays.asList(echoParams));
  }

  private static void assertEchoOutput(List<String> echoParams) throws ExecutionException {
    assertEchoOutput("/bin/echo", echoParams);
  }

  private static void assertEchoOutput(String echoExecutableLinuxPath, List<String> echoParams) throws ExecutionException {
    String expectedOut = String.join(" ", echoParams) + "\n";
    List<String> command = new ArrayList<>(echoParams.size() + 1);
    command.add(echoExecutableLinuxPath);
    command.addAll(echoParams);
    assertWslCommandOutput(expectedOut, null, Collections.emptyMap(), command);

    List<String> execEchoParams = ContainerUtil.filter(echoParams, (param) -> {
      // wsl.exe --exec doesn't support empty parameters: https://github.com/microsoft/WSL/issues/6072
      return !param.isEmpty() && !param.contains("\\");
    });
    if (!execEchoParams.isEmpty()) {
      List<String> execCommand = new ArrayList<>(execEchoParams.size() + 1);
      execCommand.add(echoExecutableLinuxPath);
      execCommand.addAll(execEchoParams);
      String execExpectedOut = String.join(" ", execEchoParams) + "\n";
      assertWslCommandOutput(execExpectedOut, Collections.emptyMap(), execCommand, new WSLCommandLineOptions().setExecuteCommandInShell(false));
    }
  }

  @Test
  public void testSingleCharacters() throws Exception {
    List<Character> characters = getRepresentativeCharacters();
    List<String> params = new ArrayList<>(characters.size());
    for (Character c : characters) params.add(String.valueOf(c));
    assertEchoOutput(params);
  }

  @Test
  public void testTwoCharsCombinations() throws Exception {
    List<Character> characters = getRepresentativeCharacters();
    List<String> params = new ArrayList<>(characters.size() * characters.size());
    for (Character a : characters) {
      for (Character b : characters) {
        params.add(String.valueOf(a) + b);
      }
    }
    assertEchoOutput(params);
  }

  @Test
  public void testThreeCharsCombinations() throws Exception {
    List<Character> characters = getRepresentativeCharacters();
    int batch = 700;  // limiting the number of parameters to prevent "CreateProcess error=206, The filename or extension is too long"
    List<String> params = new ArrayList<>(batch);
    for (Character a : characters) {
      for (Character b : characters) {
        for (Character c : characters) {
          params.add(String.valueOf(a) + b + c);
          if (params.size() == batch) {
            assertEchoOutput(params);
            params.clear();
          }
        }
      }
    }
    if (!params.isEmpty()) {
      assertEchoOutput(params);
    }
  }

  private static List<Character> getRepresentativeCharacters() {
    List<Character> result = new ArrayList<>();
    Collections.addAll(result, 'A', 'z', '0');
    for (char ch = ' '; ch < 128; ch++) {
      if (!Character.isLetterOrDigit(ch)) {
        result.add(ch);
      }
    }
    return result;
  }

  @Test
  public void testPassingRemoteWorkingDir() throws ExecutionException, IOException {
    assertPwdOutputInDirectory("test");
    assertPwdOutputInDirectory("a b");
    assertPwdOutputInDirectory(" a");
    assertPwdOutputInDirectory("a'");
    assertPwdOutputInDirectory("a&b[");
    assertPwdOutputInDirectory("a&b");
    assertPwdOutputInDirectory("a$b");
  }

  private void assertPwdOutputInDirectory(String directoryName) throws ExecutionException, IOException {
    String path = wslFixture.get().getWsl().getWslPath(Files.createDirectory(myTempDirectory.get().resolve(directoryName)));
    assertWslCommandOutput(path + "\n", path, Collections.emptyMap(), List.of("pwd"));
  }

  @Test
  public void testPassingEnvironment() throws ExecutionException {
    assertEnvOutput(Map.of("A", "B"));
    assertEnvOutput(Map.of("Test", "with space",
                           "Empty", "",
                           "a", "_"));
    assertEnvOutput(Map.of("__aba", " with space",
                           "KEY1", "#\\A",
                           "KEY2", "!VALUE $(",
                           "KEY3", "VA=LUE `",
                           "_KEY_", " ]&<>:\"'|?(*)["));
  }

  private static void assertEnvOutput(Map<String, String> env) throws ExecutionException {
    List<String> command = ContainerUtil.concat(List.of("printenv"), List.copyOf(env.keySet()));
    String expectedOut = String.join("\n", env.values()) + "\n";
    assertWslCommandOutput(expectedOut, null, env, command);
    assertWslCommandOutput(expectedOut, env, command, new WSLCommandLineOptions().setLaunchWithWslExe(false).setPassEnvVarsUsingInterop(true));
    assertWslCommandOutput(expectedOut, env, command, new WSLCommandLineOptions().setLaunchWithWslExe(true).setPassEnvVarsUsingInterop(true));
  }

  @Test
  public void testExecutableEscaping() throws Exception {
    List<String> params = Arrays.asList("hello", "\\$(", "&", "`", "'test", "\"test\"");
    assertEchoOutput(createEchoScriptAndGetLinuxPath("my-echo"), params);
    assertEchoOutput(createEchoScriptAndGetLinuxPath("echo (1)"), params);
    assertEchoOutput(createEchoScriptAndGetLinuxPath("echo'`"), params);
  }

  @Test
  public void testReadShellPath() {
    assertNotEquals("/bin/sh", wslFixture.get().getWsl().getShellPath());
  }

  private String createEchoScriptAndGetLinuxPath(String executableName) throws IOException {
    File file = Files.write(myTempDirectory.get().resolve(executableName + ".sh"), "#!/bin/sh\necho \"$@\"".getBytes(StandardCharsets.UTF_8)).toFile();
    String wslPath = wslFixture.get().getWsl().getWslPath(file.toPath());
    assertNotNull(wslPath, "local path: " + file);
    return wslPath;
  }

  private static void assertWslCommandOutput(String expectedOut,
                                             String remoteWorkingDirectory,
                                             Map<String, String> env,
                                             List<String> command) throws ExecutionException {
    assertWslCommandOutput(expectedOut, env, command, new WSLCommandLineOptions().setLaunchWithWslExe(false)
      .setRemoteWorkingDirectory(remoteWorkingDirectory));
    assertWslCommandOutput(expectedOut, env, command, new WSLCommandLineOptions().setRemoteWorkingDirectory(remoteWorkingDirectory));

    assertWslCommandOutput(expectedOut, env, command, new WSLCommandLineOptions().setRemoteWorkingDirectory(remoteWorkingDirectory));

    assertWslCommandOutput(expectedOut, env, command, new WSLCommandLineOptions().setExecuteCommandInLoginShell(true)
      .setRemoteWorkingDirectory(remoteWorkingDirectory));

    assertWslCommandOutput(expectedOut, env, command, new WSLCommandLineOptions().setExecuteCommandInInteractiveShell(true)
      .setRemoteWorkingDirectory(remoteWorkingDirectory));

    if (remoteWorkingDirectory == null && ContainerUtil.all(command, (param) -> {
      // wsl.exe --exec doesn't support empty parameters: https://github.com/microsoft/WSL/issues/6072
      return !param.isEmpty() && !param.contains("\\");
    })) {
      assertWslCommandOutput(expectedOut, env, command, new WSLCommandLineOptions().setExecuteCommandInShell(false));
    }
  }

  private static void assertWslCommandOutput(String expectedOut,
                                             Map<String, String> env,
                                             List<String> command,
                                             WSLCommandLineOptions options) throws ExecutionException {
    var wsl = wslFixture.get().getWsl();
    GeneralCommandLine commandLine = (
      WSLDistribution.mustRunCommandLineWithIjent(options) ? new PtyCommandLine(command) : new GeneralCommandLine(command))
      .withEnvironment(env);
    ProcessOutput output;
    if (options.isExecuteCommandInShell()) {
      output = WslExecution.executeInShellAndGetCommandOnlyStdout(wsl, commandLine, options, 10_000);
    }
    else {
      wsl.patchCommandLine(commandLine, null, options);
      output = new CapturingProcessHandler(commandLine).runProcess(10_000);
    }
    String expected = stringify(false, "", 0, expectedOut);
    String actual = stringify(output.isTimeout(), output.getStderr(), output.getExitCode(), output.getStdout().replace("\r", ""));
    assertEquals(expected, actual);
  }

  private static String stringify(boolean timeout, String stderr, int exitCode, String stdout) {
    return "timeout: " + timeout + "\nstderr: " + stderr + "\nexitCode: " + exitCode + "\nstdout: " + stdout;
  }
}
