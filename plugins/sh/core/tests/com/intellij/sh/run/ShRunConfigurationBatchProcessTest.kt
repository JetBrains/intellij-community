// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

// @spec plugins/sh/spec/windows-batch-file-run-configuration.spec.md

import com.intellij.execution.configuration.EnvironmentVariablesData
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.channels.EelDelicateApi
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.setEelDescriptor
import com.intellij.sh.ShBundle
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.registerOrReplaceServiceInstance
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentLinkedQueue

@TestApplication
internal class ShRunConfigurationBatchProcessTest {
  companion object {
    private val projectFixture = projectFixture()
    private val directoryFixture = tempPathFixture()
  }

  @TestDisposable
  private lateinit var disposable: Disposable

  private val comSpec = "C:\\WINDOWS\\system32\\cmd.exe"

  @Test
  fun `a batch file configuration on Windows gives the process of its interpreter, options, and script options`() {
    val configuration = scriptConfiguration("C:/work/run.bat", interpreterOptions = "/c", scriptOptions = "--fast x&y")
      .apply { interpreterPath = comSpec }
    val command = ShRunConfigurationProfileState.batchProcessCommand(configuration, EelOsFamily.Windows, comSpec, "C:/work/run.bat")
    assertThat(command).containsExactlyElementsOf(batchProcessCommand(comSpec, "/c", "C:/work/run.bat", "--fast x&y"))
  }

  @Test
  fun `a batch file configuration on Windows with an empty interpreter, cmd, or cmd exe gives a process`() {
    for (interpreter in listOf("", "cmd", "CMD.EXE", comSpec)) {
      val configuration = scriptConfiguration("C:/work/run.bat", interpreterOptions = "/c", scriptOptions = "")
        .apply { interpreterPath = interpreter }
      assertThat(ShRunConfigurationProfileState.batchProcessCommand(configuration, EelOsFamily.Windows, interpreter, "C:/work/run.bat"))
        .describedAs("interpreter [$interpreter]").isNotNull()
    }
  }

  @Test
  fun `a batch file configuration on Windows with another interpreter gives no process`() {
    for (interpreter in listOf("/bin/bash", "C:\\Tools\\runner.exe", "custom-cmd.exe")) {
      val configuration = scriptConfiguration("C:/work/run.bat", interpreterOptions = "", scriptOptions = "\"a\\\"b\"")
        .apply { interpreterPath = interpreter }
      assertThat(ShRunConfigurationProfileState.batchProcessCommand(configuration, EelOsFamily.Windows, interpreter, "C:/work/run.bat"))
        .describedAs("interpreter [$interpreter]").isNull()
    }
  }

  /**
   * A shared configuration can run a `.cmd` file with `/bin/bash`, for example a polyglot script.
   * The terminal shell, such as Git Bash, finds `/bin/bash`, so the configuration sends a command line and starts no process.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a batch file configuration with another interpreter sends a command to the terminal shell`() {
    val directory = directoryFixture.get().resolve("bash interpreter")
    Files.createDirectories(directory)
    val script = Files.writeString(directory.resolve("kotlin.cmd"), "@echo off\r\n")
    val configuration = scriptConfiguration(script.toString(), interpreterOptions = "", scriptOptions = "a\\\"b").apply {
      interpreterPath = "/bin/bash"
      scriptWorkingDirectory = directory.toString()
      envData = EnvironmentVariablesData.create(emptyMap(), false)
    }
    val runner = installRunner(startsProcess = true)

    val result = ShRunConfigurationProfileState(projectFixture.get(), configuration)
      .execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())

    assertThat(result).isNull()
    assertThat(runner.processes).isEmpty()
    assertThat(runner.commands.single()).contains("/bin/bash").contains("kotlin.cmd")
  }

  @Test
  fun `a batch file configuration on a POSIX machine gives no process`() {
    val configuration = scriptConfiguration("/work/run.bat", interpreterOptions = "/c", scriptOptions = "")
    assertThat(ShRunConfigurationProfileState.batchProcessCommand(configuration, EelOsFamily.Posix, comSpec, "/work/run.bat")).isNull()
  }

  @Test
  fun `a shell script configuration on Windows gives no process`() {
    val configuration = scriptConfiguration("C:/work/run.sh", interpreterOptions = "", scriptOptions = "")
    assertThat(ShRunConfigurationProfileState.batchProcessCommand(configuration, EelOsFamily.Windows, "bash", "C:/work/run.sh")).isNull()
  }

  @Test
  fun `a command configuration on Windows gives no process`() {
    val configuration = scriptConfiguration("C:/work/run.bat", interpreterOptions = "/c", scriptOptions = "").apply {
      isExecuteScriptFile = false
      scriptText = "run.bat"
    }
    assertThat(ShRunConfigurationProfileState.batchProcessCommand(configuration, EelOsFamily.Windows, comSpec, "C:/work/run.bat")).isNull()
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a batch file configuration starts a terminal process with its environment and working directory`() {
    val directory = directoryFixture.get()
    val script = Files.writeString(directory.resolve("run.bat"), "@echo off\r\n")
    val configuration = scriptConfiguration(script.toString(), interpreterOptions = CMD_OPTIONS, scriptOptions = "first $MACRO").apply {
      interpreterPath = cmdInterpreter()
      scriptWorkingDirectory = directory.toString()
      envData = EnvironmentVariablesData.create(mapOf("A" to "1"), true)
      name = "run.bat"
    }
    val runner = installRunner(startsProcess = true)

    val result = ShRunConfigurationProfileState(projectFixture.get(), configuration)
      .execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())

    assertThat(result).isNull()
    assertThat(runner.commands).isEmpty()
    val process = runner.processes.single()
    assertThat(process.executable).isEqualTo(cmdInterpreter())
    // The terminal request has the text of the macro, not its value.
    assertThat(process.arguments).containsExactly(CMD_OPTIONS, "call", script.toString(), "first", MACRO)
    assertThat(process.environment).containsExactly(java.util.Map.entry("A", "1"))
    assertThat(process.workingDirectory).isEqualTo(directory.toString())
    assertThat(process.title).isEqualTo("run.bat")
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a batch file configuration without the parent environment does not run`() {
    val directory = directoryFixture.get()
    val script = Files.writeString(directory.resolve("run.bat"), "@echo off\r\n")
    val configuration = scriptConfiguration(script.toString(), interpreterOptions = CMD_OPTIONS, scriptOptions = "").apply {
      interpreterPath = cmdInterpreter()
      scriptWorkingDirectory = directory.toString()
      envData = EnvironmentVariablesData.create(mapOf("A" to "1"), false)
    }
    val runner = installRunner(startsProcess = true)

    assertThatThrownBy {
      ShRunConfigurationProfileState(projectFixture.get(), configuration)
        .execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())
    }.hasMessage(ShBundle.message("sh.run.batch.terminal.parent.environment"))
    assertThat(runner.processes).isEmpty()
    assertThat(runner.commands).isEmpty()
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a batch file configuration does not run when the terminal cannot start a process`() {
    val directory = directoryFixture.get()
    val script = Files.writeString(directory.resolve("run.bat"), "@echo off\r\n")
    val configuration = scriptConfiguration(script.toString(), interpreterOptions = CMD_OPTIONS, scriptOptions = "").apply {
      interpreterPath = cmdInterpreter()
      scriptWorkingDirectory = directory.toString()
    }
    val runner = installRunner(startsProcess = false)

    assertThatThrownBy {
      ShRunConfigurationProfileState(projectFixture.get(), configuration)
        .execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())
    }.hasMessage(ShBundle.message("sh.run.batch.terminal.unsupported"))
    assertThat(runner.commands).isEmpty()
  }

  /**
   * cmd runs a batch file from a UNC working directory in the Windows directory and keeps the exit code of the batch file.
   * So the check and each run path stop such a configuration before cmd starts.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a UNC working directory fails the check and stops the run in the terminal, without the terminal, and as a before-run task`() {
    val runner = installRunner(startsProcess = true)
    val script = Files.writeString(Files.createDirectories(directoryFixture.get().resolve("unc")).resolve("run.bat"), "@echo off\r\n")
    for (interpreter in listOf(comSpec, "cmd.exe", "")) {
      for (path in listOf("terminal", "run", "before-run")) {
        val case = "interpreter [$interpreter], $path"
        val configuration = scriptConfiguration(script.toString(), interpreterOptions = CMD_OPTIONS, scriptOptions = "").apply {
          interpreterPath = interpreter
          scriptWorkingDirectory = UNC_DIRECTORY
          isExecuteInTerminal = path != "run"
        }
        if (path == "before-run") {
          projectFixture.get().putUserData(ShBeforeRunProviderDelegate.getRunBeforeUserDataKey(configuration), true)
        }

        assertThatThrownBy { configuration.checkConfiguration() }.describedAs(case)
          .isInstanceOf(RuntimeConfigurationError::class.java)
          .hasMessage(ShBundle.message("sh.run.batch.unc.working.directory"))
        assertThatThrownBy {
          ShRunConfigurationProfileState(projectFixture.get(), configuration)
            .execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())
        }.describedAs(case).hasMessage(ShBundle.message("sh.run.batch.unc.working.directory"))
      }
    }
    assertThat(runner.processes).isEmpty()
    assertThat(runner.commands).isEmpty()
  }

  /** The environment error comes first, so a configuration in WSL gets the message about the environment. */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  @OptIn(EelDelicateApi::class)
  @Suppress("VisibleToClassesUsage")
  fun `in a Linux environment, a batch file configuration with cmd and a UNC working directory gets the environment error`() {
    val project = projectFixture.get()
    val script = Files.writeString(Files.createDirectories(directoryFixture.get().resolve("linux unc")).resolve("run.bat"), "@echo off\r\n")
    val configuration = scriptConfiguration(script.toString(), interpreterOptions = CMD_OPTIONS, scriptOptions = "").apply {
      interpreterPath = comSpec
      scriptWorkingDirectory = UNC_DIRECTORY
    }
    val runner = installRunner(startsProcess = true)

    project.setEelDescriptor(LINUX)
    try {
      assertThatThrownBy { configuration.checkConfiguration() }.hasMessage(ShBundle.message("sh.run.batch.environment"))
      assertThatThrownBy {
        ShRunConfigurationProfileState(project, configuration).execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())
      }.hasMessage(ShBundle.message("sh.run.batch.environment"))
      assertThat(runner.processes).isEmpty()
    }
    finally {
      project.setEelDescriptor(LocalEelDescriptor)
    }
  }

  /** The restriction is about cmd. Another interpreter, a shell script, and a command keep a UNC working directory. */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a UNC working directory still runs a custom interpreter, a shell script, and a command`() {
    val directory = Files.createDirectories(directoryFixture.get().resolve("unc others"))
    val batch = Files.writeString(directory.resolve("run.bat"), "@echo off\r\n")
    val shell = Files.writeString(directory.resolve("run.sh"), "echo hi\n")
    val custom = scriptConfiguration(batch.toString(), interpreterOptions = "", scriptOptions = "").apply { interpreterPath = "/bin/bash" }
    val shellScript = scriptConfiguration(shell.toString(), interpreterOptions = "", scriptOptions = "").apply { interpreterPath = "bash" }
    val command = scriptConfiguration(batch.toString(), interpreterOptions = CMD_OPTIONS, scriptOptions = "").apply {
      interpreterPath = comSpec
      isExecuteScriptFile = false
      scriptText = "echo run.bat"
    }
    val runner = installRunner(startsProcess = true)

    for (configuration in listOf(custom, shellScript, command)) {
      configuration.scriptWorkingDirectory = UNC_DIRECTORY
      assertThat(ShRunConfigurationProfileState.batchProcessCommand(configuration, EelOsFamily.Windows, configuration.interpreterPath,
                                                                    configuration.scriptPath)).isNull()
      ShRunConfigurationProfileState(projectFixture.get(), configuration)
        .execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())
    }

    assertThat(runner.processes).isEmpty()
    assertThat(runner.commands).hasSize(3)
  }

  /** A batch file on a network share runs when the working directory is on a drive. */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a UNC script path runs with a working directory on a drive in the terminal, without the terminal, and as a before-run task`() {
    val runner = installRunner(startsProcess = true)
    for (path in listOf("terminal", "run", "before-run")) {
      val directory = directoryFixture.get().resolve("unc script $path")
      val configuration = probeConfiguration(directory, "first")
      val uncScript = localhostUncPath(Path.of(configuration.scriptPath)).toString()
      configuration.scriptPath = uncScript
      configuration.isExecuteInTerminal = path != "run"
      if (path == "before-run") {
        projectFixture.get().putUserData(ShBeforeRunProviderDelegate.getRunBeforeUserDataKey(configuration), true)
      }
      configuration.checkConfiguration()

      if (path == "terminal") {
        val result = ShRunConfigurationProfileState(projectFixture.get(), configuration)
          .execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())
        assertThat(result).isNull()
        val process = runner.processes.single()
        assertThat(process.arguments).containsExactly(CMD_OPTIONS, "call", uncScript, "first")
        assertThat(process.workingDirectory).isEqualTo(directory.toString())
        continue
      }
      val probe = runProbe(configuration, directory)

      assertThat(probe.exitCode).describedAs(path).isEqualTo(7)
      assertThat(probe.variables).describedAs(path).containsEntry("PROBE_CD", directory.toString()).containsEntry("PROBE_A1", "first")
    }
  }

  /**
   * The Run tool window and a before-run task expand `${NAME}` for cmd as for another interpreter.
   * cmd reads its command line by its own rules, so it also expands `%NAME%` in a script option.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `without the terminal, cmd gets the value of a macro and expands a variable in a script option`() {
    installRunner(startsProcess = true)
    for (beforeRun in listOf(false, true)) {
      val directory = directoryFixture.get().resolve("macro cmd $beforeRun")
      val configuration = probeConfiguration(directory, "$MACRO %PROBE_WORD% 50%").apply { isExecuteInTerminal = beforeRun }
      if (beforeRun) projectFixture.get().putUserData(ShBeforeRunProviderDelegate.getRunBeforeUserDataKey(configuration), true)

      val probe = runProbe(configuration, directory)

      assertThat(probe.exitCode).describedAs("before-run: $beforeRun").isEqualTo(7)
      assertThat(probe.variables).describedAs("before-run: $beforeRun").containsEntry("PROBE_N", "3")
        .containsEntry("PROBE_A1", System.getenv("SystemRoot"))
        .containsEntry("PROBE_A2", "word")
        .containsEntry("PROBE_A3", "50%")
    }
  }

  /** The Run tool window expands `${NAME}` for another interpreter too. */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `without the terminal, another interpreter still gets the value of a macro and two percent signs`() {
    installRunner(startsProcess = true)
    val directory = directoryFixture.get().resolve("macro-other")
    val interpreter = Files.copy(Path.of(absoluteCmd()), Files.createDirectories(directory.resolve("tools")).resolve("custom-cmd.exe"))
    val configuration = probeConfiguration(directory, "$MACRO 50% 20%").apply {
      interpreterPath = interpreter.toString()
      isExecuteInTerminal = false
    }

    val probe = runProbe(configuration, directory)

    assertThat(probe.exitCode).isEqualTo(7)
    assertThat(probe.variables).containsEntry("PROBE_N", "3")
      .containsEntry("PROBE_A1", System.getenv("SystemRoot"))
      .containsEntry("PROBE_A2", "50%")
      .containsEntry("PROBE_A3", "20%")
  }

  /**
   * A project in WSL has a Linux environment. The test gives the project a fake Linux environment, so the paths stay on the host.
   * The working directory is local, so the run takes the environment of the project.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  @OptIn(EelDelicateApi::class)
  @Suppress("VisibleToClassesUsage")
  fun `in a Linux environment, a batch file configuration with cmd fails the check and starts nothing`() {
    val project = projectFixture.get()
    val directory = directoryFixture.get().resolve("linux cmd")
    Files.createDirectories(directory)
    val script = Files.writeString(directory.resolve("run.bat"), "@echo off\r\n")
    val runner = installRunner(startsProcess = true)
    // The template detects the default shell, so the configurations come before the change of the environment.
    val configurations = listOf(comSpec, "cmd.exe", "CMD").flatMap { interpreter ->
      listOf(true, false).map { inTerminal ->
        scriptConfiguration(script.toString(), interpreterOptions = CMD_OPTIONS, scriptOptions = "").apply {
          interpreterPath = interpreter
          scriptWorkingDirectory = directory.toString()
          isExecuteInTerminal = inTerminal
        }
      }
    }

    project.setEelDescriptor(LINUX)
    try {
      for (configuration in configurations) {
        val case = "interpreter [${configuration.interpreterPath}], terminal ${configuration.isExecuteInTerminal}"

        assertThatThrownBy { configuration.checkConfiguration() }.describedAs(case)
          .isInstanceOf(RuntimeConfigurationError::class.java)
          .hasMessage(ShBundle.message("sh.run.batch.environment"))
        assertThatThrownBy {
          ShRunConfigurationProfileState(project, configuration).execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())
        }.describedAs(case).hasMessage(ShBundle.message("sh.run.batch.environment"))
      }
      assertThat(runner.processes).isEmpty()
      assertThat(runner.commands).isEmpty()
    }
    finally {
      project.setEelDescriptor(LocalEelDescriptor)
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  @OptIn(EelDelicateApi::class)
  @Suppress("VisibleToClassesUsage")
  fun `in a Linux environment, a batch file configuration with another interpreter, an empty interpreter, or in command mode still runs`() {
    val project = projectFixture.get()
    val directory = directoryFixture.get().resolve("linux other")
    Files.createDirectories(directory)
    val script = Files.writeString(directory.resolve("run.bat"), "@echo off\r\n")
    val custom = scriptConfiguration(script.toString(), interpreterOptions = "", scriptOptions = "").apply {
      interpreterPath = "wine"
      scriptWorkingDirectory = directory.toString()
    }
    // In a POSIX environment, a script with an empty interpreter runs by itself, such as a polyglot bazel.cmd.
    val empty = scriptConfiguration(script.toString(), interpreterOptions = "", scriptOptions = "").apply {
      interpreterPath = ""
      scriptWorkingDirectory = directory.toString()
    }
    val command = scriptConfiguration(script.toString(), interpreterOptions = CMD_OPTIONS, scriptOptions = "").apply {
      interpreterPath = "cmd.exe"
      scriptWorkingDirectory = directory.toString()
      isExecuteScriptFile = false
      scriptText = "echo run.bat"
    }
    val runner = installRunner(startsProcess = true)

    project.setEelDescriptor(LINUX)
    try {
      assertThat(isBatchRunOutsideWindows("", script.toString(), LINUX)).isFalse()
      for (configuration in listOf(custom, empty, command)) {
        ShRunConfigurationProfileState(project, configuration).execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())
      }
      assertThat(runner.processes).isEmpty()
      assertThat(runner.commands).hasSize(3)
      val commands = runner.commands.toList()
      assertThat(commands[0]).contains("wine").contains("run.bat")
      assertThat(commands[1]).contains("run.bat")
      assertThat(commands[2]).contains("echo run.bat")
    }
    finally {
      project.setEelDescriptor(LocalEelDescriptor)
    }
  }

  @Test
  fun `a shell script configuration still sends a command to the terminal`() {
    val directory = directoryFixture.get()
    val script = Files.writeString(directory.resolve("run.sh"), "echo hi\n")
    val configuration = scriptConfiguration(script.toString(), interpreterOptions = "", scriptOptions = "x&y").apply {
      interpreterPath = "bash"
      scriptWorkingDirectory = directory.toString()
    }
    val runner = installRunner(startsProcess = true)

    val result = ShRunConfigurationProfileState(projectFixture.get(), configuration)
      .execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())

    assertThat(result).isNull()
    assertThat(runner.processes).isEmpty()
    assertThat(runner.commands.single()).contains("bash").contains("run.sh")
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `without the terminal, cmd runs the batch file with its arguments, environment, and working directory`() {
    val directory = directoryFixture.get().resolve("run dir (x)")
    val configuration = probeConfiguration(directory, "first \"a b\" last").apply { isExecuteInTerminal = false }
    val runner = installRunner(startsProcess = true)

    val probe = runProbe(configuration, directory)

    assertThat(runner.processes).isEmpty()
    assertThat(runner.commands).isEmpty()
    assertThat(probe.exitCode).isEqualTo(7)
    assertThat(probe.variables).containsEntry("PROBE_N", "3")
      .containsEntry("PROBE_A1", "first")
      .containsEntry("PROBE_A2", "a b")
      .containsEntry("PROBE_A3", "last")
      .containsEntry("PROBE_CD", directory.toString())
      .containsEntry("PROBE_ENV", "1&2")
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `a before-run task runs the batch file without the terminal`() {
    val directory = directoryFixture.get().resolve("before run")
    val configuration = probeConfiguration(directory, "first")
    val runner = installRunner(startsProcess = true)
    projectFixture.get().putUserData(ShBeforeRunProviderDelegate.getRunBeforeUserDataKey(configuration), true)

    val probe = runProbe(configuration, directory)

    assertThat(runner.processes).isEmpty()
    assertThat(probe.exitCode).isEqualTo(7)
    assertThat(probe.variables).containsEntry("PROBE_N", "1").containsEntry("PROBE_A1", "first")
  }

  /**
   * A known issue, not a requirement: the IDE adds no quotes for cmd, so cmd reads `&` in a script option without a space
   * as a command separator and runs the rest as another command. The exit code is then the exit code of that command.
   * The test makes a change of this behavior visible.
   */
  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `known issue - without the terminal, cmd runs the text after an ampersand in a script option as another command`() {
    installRunner(startsProcess = true)
    val directory = directoryFixture.get().resolve("ampersand")
    val configuration = probeConfiguration(directory, "x&cd.>injected.txt").apply { isExecuteInTerminal = false }

    val probe = runProbe(configuration, directory)

    assertThat(probe.variables).containsEntry("PROBE_N", "1").containsEntry("PROBE_A1", "x")
    assertThat(directory.resolve("injected.txt")).exists()
  }

  /** A configuration that runs [PROBE_SCRIPT] in [directory] with the absolute path of cmd and `/c`. */
  private fun probeConfiguration(directory: Path, scriptOptions: String): ShRunConfiguration {
    Files.createDirectories(directory)
    val script = Files.writeString(directory.resolve("probe.bat"), PROBE_SCRIPT)
    return scriptConfiguration(script.toString(), interpreterOptions = CMD_OPTIONS, scriptOptions = scriptOptions).apply {
      interpreterPath = absoluteCmd()
      scriptWorkingDirectory = directory.toString()
      envData = EnvironmentVariablesData.create(mapOf("PROBE_OUT" to directory.resolve("probe.out").toString(), "PROBE_ENV" to "1&2",
                                                      "PROBE_WORD" to "word"), true)
      name = "probe.bat"
    }
  }

  /** Runs [configuration] without the terminal, waits for the end of its process, at most 30 seconds, and reads the probe file. */
  private fun runProbe(configuration: ShRunConfiguration, directory: Path): Probe {
    val result = ShRunConfigurationProfileState(projectFixture.get(), configuration)
      .execute(DefaultRunExecutor.getRunExecutorInstance(), ShRunProgramRunner())
    val handler = result!!.processHandler!!
    try {
      handler.startNotify()
      assertThat(handler.waitFor(30_000)).describedAs("The process of the batch file ends").isTrue()
      val output = directory.resolve("probe.out")
      val variables = if (Files.exists(output)) {
        Files.readAllLines(output).filter { it.contains('=') && !it.startsWith("=") }
          .associate { it.substringBefore('=').uppercase() to it.substringAfter('=') }
      }
      else emptyMap()
      return Probe(handler.exitCode, variables)
    }
    finally {
      handler.destroyProcess()
      Disposer.dispose(result.executionConsole)
    }
  }

  private class Probe(val exitCode: Int?, val variables: Map<String, String>)

  /** The path of cmd. The Bazel test environment has no `ComSpec`. */
  private fun absoluteCmd(): String = Path.of(System.getenv("SystemRoot") ?: "C:\\Windows", "System32", "cmd.exe").toString()

  private fun scriptConfiguration(scriptPath: String, interpreterOptions: String, scriptOptions: String): ShRunConfiguration {
    val factory = ShConfigurationType.getInstance().configurationFactories.single()
    return (factory.createTemplateConfiguration(projectFixture.get()) as ShRunConfiguration).apply {
      isExecuteScriptFile = true
      isExecuteInTerminal = true
      this.scriptPath = scriptPath
      this.interpreterOptions = interpreterOptions
      this.scriptOptions = scriptOptions
    }
  }

  private fun installRunner(startsProcess: Boolean): RecordingRunner {
    val runner = RecordingRunner(startsProcess)
    ApplicationManager.getApplication().registerOrReplaceServiceInstance(ShRunner::class.java, runner, disposable)
    return runner
  }

  private class StartedProcess(
    val executable: String,
    val arguments: List<String>,
    val environment: Map<String, String>,
    val workingDirectory: String,
    val title: String,
  )

  private class RecordingRunner(private val startsProcess: Boolean) : ShRunner {
    val commands = ConcurrentLinkedQueue<String>()
    val processes = ConcurrentLinkedQueue<StartedProcess>()

    override fun run(project: Project, command: String, workingDirectory: String, title: String, activateToolWindow: Boolean) {
      commands.add(command)
    }

    override fun runProcess(
      project: Project,
      executable: String,
      arguments: List<String>,
      environment: Map<String, String>,
      workingDirectory: String,
      title: String,
      activateToolWindow: Boolean,
    ): Boolean {
      if (startsProcess) processes.add(StartedProcess(executable, arguments, environment, workingDirectory, title))
      return startsProcess
    }

    override fun isAvailable(project: Project): Boolean = true
  }
}


/** A macro of the Run tool window. Its value is the `SystemRoot` environment variable of the IDE. */
private const val MACRO = "\${SystemRoot}"

/** A UNC working directory. The tests that use it start no process in it. */
private const val UNC_DIRECTORY = "\\\\server\\share\\dir"

/** A fake Linux environment, such as the environment of a WSL project. */
private val LINUX = object : EelDescriptor {
  override val name: String = "linux"
  override val osFamily: EelOsFamily = EelOsFamily.Posix
}

/**
 * A batch file that writes what it receives into the file of its `PROBE_OUT` variable, and exits with the code 7.
 * The file holds the output of `set`, so no value goes through `echo`. `chcp 65001` makes the file UTF-8.
 * `PROBE_A1` to `PROBE_A3` hold `%~1` to `%~3`, `PROBE_N` holds the count of the arguments, and `PROBE_CD` holds the working directory.
 */
private const val PROBE_SCRIPT: String =
  "@echo off\r\n" +
  "chcp 65001 >nul\r\n" +
  "set \"PROBE_CD=%CD%\"\r\n" +
  "set \"PROBE_A1=%~1\"\r\n" +
  "set \"PROBE_A2=%~2\"\r\n" +
  "set \"PROBE_A3=%~3\"\r\n" +
  "set PROBE_N=0\r\n" +
  ":count\r\n" +
  "if [%1]==[] goto counted\r\n" +
  "set /a PROBE_N+=1\r\n" +
  "shift\r\n" +
  "goto count\r\n" +
  ":counted\r\n" +
  "set > \"%PROBE_OUT%\"\r\n" +
  "exit /b 7\r\n"
