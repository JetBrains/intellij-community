// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ClassName")

package com.intellij.execution.wsl

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.ProcessNotCreatedException
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.use
import com.intellij.platform.eel.EelArchiveApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelExecApi
import com.intellij.platform.eel.EelExecApi.ExternalCliEntrypoint
import com.intellij.platform.eel.EelHttpApi
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelPlatform
import com.intellij.platform.eel.EelPosixProcess
import com.intellij.platform.eel.EelProcessManagementPosixApi
import com.intellij.platform.eel.EelUserPosixInfo
import com.intellij.platform.eel.ExecuteProcessException
import com.intellij.platform.eel.LoginShellSpawner
import com.intellij.platform.eel.SafeDeferred
import com.intellij.platform.eel.channels.EelReceiveChannel
import com.intellij.platform.eel.channels.EelSendChannel
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.ijent.IjentPosixApi
import com.intellij.platform.ijent.IjentProcessInfo
import com.intellij.platform.ijent.IjentSession
import com.intellij.platform.ijent.IjentSessionState
import com.intellij.platform.ijent.IjentTunnelsPosixApi
import com.intellij.platform.ijent.ParentOfIjentScopes
import com.intellij.platform.ijent.fs.IjentExecPosixApi
import com.intellij.platform.ijent.fs.IjentFileSystemPosixApi
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.registerOrReplaceServiceInstance
import com.intellij.testFramework.replaceService
import com.intellij.util.containers.orNull
import com.intellij.util.io.Ksuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.SoftAssertions.assertSoftly
import org.jetbrains.annotations.NonNls
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestTemplate
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extension
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.ParameterContext
import org.junit.jupiter.api.extension.ParameterResolver
import org.junit.jupiter.api.extension.TestTemplateInvocationContext
import org.junit.jupiter.api.extension.TestTemplateInvocationContextProvider
import java.io.File
import java.nio.file.FileSystems
import java.util.UUID
import java.util.stream.Stream
import kotlin.reflect.full.memberProperties
import kotlin.reflect.jvm.isAccessible

/**
 * This unit test is supposed to ensure that there are no sudden changes in the behaviour of [WSLDistribution.patchCommandLine],
 * and that the adapter [WslIjentManager] behaves the same way as the original [WSLDistribution].
 */
@TestApplication
@ExtendWith(WslTestStrategyExtension::class)
class WSLDistributionTest {
  @BeforeEach
  fun patchWslExePath(
    @TestDisposable disposable: Disposable,
  ) {
    WSLDistribution.testOverriddenWslExe(FileSystems.getDefault().getPath(wslExe), disposable)
    testOverrideWslToolRoot(toolsRoot, disposable)

    val oldWslPathIsSystemCompatible = WSLUtil.isSystemCompatible()
    Disposer.register(disposable) {
      WSLUtil.setSystemCompatible(oldWslPathIsSystemCompatible)
    }
    WSLUtil.setSystemCompatible(true)
  }

  @TestTemplate
  fun `no sudden changes in WSLCommandLineOptions`(strategy: WslTestStrategy) {
    val options = WSLCommandLineOptions()
    val defaultValues = WSLCommandLineOptions::class.memberProperties
      .map { property ->
        property.isAccessible = true
        "${property.name} = ${property.get(options)}"
      }
      .sorted()
      .joinToString("\n")

    val launchWithWslExe = when (strategy) {
      WslTestStrategy.Legacy -> true
      WslTestStrategy.Ijent -> false
    }

    assertThat(defaultValues)
      .withFailMessage("""
        Changes in WSLCommandLineOptions should be performed cautiously. 
        There is WslIjentManager that tries to behave the same way as WSLDistribution.patchCommandLine.
        If any new logic is added to WSLDistribution, the corresponding logic should be implemented in WslIjentManager.
        Please, update this test after doing all the necessary changes to fix the current state of WSLCommandLineOptions.
      """.trimIndent())
      .isEqualTo("""
        myExecuteCommandInDefaultShell = false
        myExecuteCommandInInteractiveShell = false
        myExecuteCommandInLoginShell = true
        myExecuteCommandInShell = true
        myInitShellCommands = []
        myLaunchWithWslExe = $launchWithWslExe
        myPassEnvVarsUsingInterop = false
        myRemoteWorkingDirectory = null
        mySleepTimeoutSec = 0.0
        mySudo = false
      """.trimIndent())
  }

  @Nested
  inner class patchCommandLine {
    @TestTemplate
    fun `simple case`(strategy: WslTestStrategy) {
      val cmd = strategy.patch(GeneralCommandLine("true"), WSLCommandLineOptions())
      assertSoftly { softly ->
        softly.assertThat(cmd.argv).isEqualTo(strategy.argv(
          wslExeParams = listOf(wslExe, "--distribution", WSL_ID, "--exec", "$toolsRoot/ttyfix"),
          cmd = listOf(TEST_SHELL, "-l", "-c", "true"),
        ))
        softly.assertThat(cmd.environment.entries).isEmpty()
      }
    }

    @TestTemplate
    fun `arguments and environment`(strategy: WslTestStrategy) {
      val options = WSLCommandLineOptions()
      assertThat(options.isPassEnvVarsUsingInterop)
        .withFailMessage("Checking the default value for an option. If it fails, the test should be revised")
        .isEqualTo(false)
      val cmd = strategy.patch(
        GeneralCommandLine("printf", "foo", "bar", "'o\"ops 1'")
          .withEnvironment("FOOBAR", "'o\"ops 2'")
          .withEnvironment("HURR", "DURR"),
        options,
      )
      assertSoftly { softly ->
        softly.assertThat(cmd.argv).isEqualTo(strategy.argv(
          wslExeParams = listOf(wslExe, "--distribution", WSL_ID, "--exec", "$toolsRoot/ttyfix"),
          cmd = listOf(
            TEST_SHELL, "-l", "-c",
            """export FOOBAR=''"'"'o"ops 2'"'"'' && export HURR=DURR && printf foo bar ''"'"'o"ops 1'"'"''""",
          ),
        ))
        softly.assertThat(cmd.environment.entries).isEmpty()
      }
    }

    /** IDEA-351354 */
    @TestTemplate
    fun `environment variables with brackets`(strategy: WslTestStrategy) {
      val options = WSLCommandLineOptions()
      assertThat(options.isPassEnvVarsUsingInterop)
        .withFailMessage("Checking the default value for an option. If it fails, the test should be revised")
        .isEqualTo(false)
      val cmd = strategy.patch(
        GeneralCommandLine("true")
          .withEnvironment("CommonProgramFiles", "/mnt/c/Program Files/Common Files")
          .withEnvironment("CommonProgramFiles(x86)", "/mnt/c/Program Files (x86)/Common Files")
          .withEnvironment("ProgramFiles", "/mnt/c/Program Files")
          .withEnvironment("Path", "/mnt/c/ProgramData/chocolatey/bin;C:/WINDOWS/system32;C:/WINDOWS;C:/Program Files (x86)/Gpg4win/../GnuPG/bin")
          .withEnvironment("ProgramFiles(x86)", "/mnt/c/Program Files (x86)"),
        options,
      )
      assertSoftly { softly ->
        softly.assertThat(cmd.argv).isEqualTo(strategy.argv(
          wslExeParams = listOf(wslExe, "--distribution", WSL_ID, "--exec", "$toolsRoot/ttyfix"),
          cmd = listOf(
            TEST_SHELL, "-l", "-c",
            // It doesn't matter if Windows paths should be passed into environment variables for running something on Linux.
            // The goal of this test is to ensure that both filters return the same output.
            "export CommonProgramFiles='/mnt/c/Program Files/Common Files'" +
            " && export Path='/mnt/c/ProgramData/chocolatey/bin;C:/WINDOWS/system32;C:/WINDOWS;C:/Program Files (x86)/Gpg4win/../GnuPG/bin'" +
            " && export ProgramFiles='/mnt/c/Program Files'" +
            " && true",
          ),
        ))
        softly.assertThat(cmd.environment.entries).isEmpty()
      }
    }

    @Nested
    inner class `different WSLCommandLineOptions` {
      @TestTemplate
      fun `setExecuteCommandInShell false`(strategy: WslTestStrategy) {
        val options = WSLCommandLineOptions()
          .apply {
            assertThat(isExecuteCommandInShell)
              .withFailMessage("Checking the default value")
              .isEqualTo(true)
          }
          .setExecuteCommandInShell(false)

        val cmd = strategy.patch(GeneralCommandLine("date"), options)
        assertSoftly { softly ->
          softly.assertThat(cmd.argv).isEqualTo(strategy.argv(
            wslExeParams = listOf(wslExe, "--distribution", WSL_ID, "--exec"),
            cmd = listOf("date")
          ))
          softly.assertThat(cmd.environment.entries).isEmpty()
        }
      }

      @TestTemplate
      fun `setExecuteCommandInShell false and environment variables`(strategy: WslTestStrategy) {
        val commandLine = GeneralCommandLine("printenv")
          .withEnvironment("FOO", "BAR")
          .withEnvironment("HURR", "DURR")

        val options = WSLCommandLineOptions()
          .setExecuteCommandInShell(false)

        val cmd = strategy.patch(commandLine, options)
        assertSoftly { softly ->
          softly.assertThat(cmd.argv).isEqualTo(strategy.argv(
            wslExeParams = listOf(wslExe, "--distribution", WSL_ID, "--exec"),
            cmd = listOf("printenv")
          ))
          softly.assertThat(cmd.environment).isEqualTo(strategy.environment(
            "FOO" to "BAR",
            "HURR" to "DURR",
          ))
        }
      }

      @TestTemplate
      fun `setExecuteCommandInInteractiveShell true`(strategy: WslTestStrategy) {
        val options = WSLCommandLineOptions()
          .apply {
            assertThat(isExecuteCommandInInteractiveShell)
              .withFailMessage("Checking the default value")
              .isEqualTo(false)
          }
          .setExecuteCommandInInteractiveShell(true)

        val cmd = strategy.patch(GeneralCommandLine("date"), options)
        assertSoftly { softly ->
          softly.assertThat(cmd.argv).isEqualTo(strategy.argv(
            wslExeParams = listOf(wslExe, "--distribution", WSL_ID, "--exec", "$toolsRoot/ttyfix"),
            cmd = listOf(TEST_SHELL, "-i", "-l", "-c", "date"),
          ))
          softly.assertThat(cmd.environment.entries).isEmpty()
        }
      }

      @TestTemplate
      fun `setExecuteCommandInLoginShell false`(strategy: WslTestStrategy) {
        val options = WSLCommandLineOptions()
          .apply {
            assertThat(isExecuteCommandInLoginShell)
              .withFailMessage("Checking the default value")
              .isEqualTo(true)
          }
          .setExecuteCommandInLoginShell(false)

        val cmd = strategy.patch(GeneralCommandLine("date"), options)
        assertSoftly { softly ->
          softly.assertThat(cmd.argv).isEqualTo(strategy.argv(
            wslExeParams = listOf(wslExe, "--distribution", WSL_ID, "--exec", "$toolsRoot/ttyfix"),
            cmd = listOf(TEST_SHELL, "-c", "date"),
          ))
          softly.assertThat(cmd.environment.entries).isEmpty()
        }
      }

      /** This test makes sense only for the legacy strategy. */
      @Test
      fun `setExecuteCommandInDefaultShell true`() {
        val options = WSLCommandLineOptions()
          .apply {
            assertThat(isExecuteCommandInDefaultShell)
              .withFailMessage("Checking the default value")
              .isEqualTo(false)
          }
          .setExecuteCommandInDefaultShell(true)

        val cmd = WslTestStrategy.Legacy.patch(GeneralCommandLine("date"), options)
        assertSoftly { softly ->
          softly.assertThat(cmd.argv).isEqualTo(listOf(
            wslExe, "--distribution", WSL_ID, "$toolsRoot/ttyfix", "\$SHELL", "-c", "date",
          ))
          softly.assertThat(cmd.environment.entries).isEmpty()
        }
      }

      @TestTemplate
      fun `setSudo true`(strategy: WslTestStrategy) {
        val options = WSLCommandLineOptions()
          .apply {
            assertThat(isSudo)
              .withFailMessage("Checking the default value")
              .isEqualTo(false)
          }
          .setSudo(true)

        val cmd = strategy.patch(GeneralCommandLine("date"), options)
        assertSoftly { softly ->
          softly.assertThat(cmd.argv).isEqualTo(strategy.argv(
            wslExeParams = listOf(wslExe, "--distribution", WSL_ID, "-u", "root", "--exec", "$toolsRoot/ttyfix"),
            cmd = listOf(TEST_SHELL, "-l", "-c", "date"),
          ))

          when (strategy) {
            WslTestStrategy.Legacy -> Unit
            WslTestStrategy.Ijent -> {
              softly.assertThat(cmd.getUserData(TEST_ROOT_USER_SET)).isEqualTo(true)
            }
          }

          softly.assertThat(cmd.environment.entries).isEmpty()
        }
      }

      @TestTemplate
      fun setRemoteWorkingDirectory(strategy: WslTestStrategy) {
        val options = WSLCommandLineOptions()
          .apply {
            assertThat(remoteWorkingDirectory)
              .withFailMessage("Checking the default value")
              .isNull()
          }
          .setRemoteWorkingDirectory("/foo/bar/baz")

        val cmd = strategy.patch(GeneralCommandLine("date"), options)
        assertSoftly { softly ->
          softly.assertThat(cmd.argv).isEqualTo(strategy.argv(
            wslExeParams = listOf(wslExe, "--distribution", WSL_ID, "--exec", "$toolsRoot/ttyfix"),
            cmd = listOf(TEST_SHELL, "-l", "-c", "cd /foo/bar/baz && date"),
          ))
          softly.assertThat(cmd.environment.entries).isEmpty()
        }
      }

      @TestTemplate
      fun `setPassEnvVarsUsingInterop true`(strategy: WslTestStrategy) {
        val commandLine = GeneralCommandLine("date")
          .withEnvironment("FOO", "BAR")
          .withEnvironment("HURR", "DURR")

        val options = WSLCommandLineOptions()
          .apply {
            assertThat(isPassEnvVarsUsingInterop)
              .withFailMessage("Checking the default value")
              .isEqualTo(false)
          }
          .setPassEnvVarsUsingInterop(true)

        val cmd = strategy.patch(commandLine, options)
        assertSoftly { softly ->
          softly.assertThat(cmd.argv).isEqualTo(strategy.argv(
            wslExeParams = listOf(wslExe, "--distribution", WSL_ID, "--exec", "$toolsRoot/ttyfix"),
            cmd = listOf(TEST_SHELL, "-l", "-c", "date"),
          ))
          softly.assertThat(cmd.environment).isEqualTo(strategy.environment(
            "FOO" to "BAR",
            "HURR" to "DURR",
          ))
        }
      }

      @TestTemplate
      fun addInitCommand(strategy: WslTestStrategy) {
        val options = WSLCommandLineOptions()
          .apply {
            assertThat(initShellCommands)
              .withFailMessage("Checking the default value")
              .hasSize(0)
          }
          .addInitCommand("whoami")
          .addInitCommand("printf 'foo bar' && echo 'hurr durr'")  // Allows various shell injections.

        val cmd = strategy.patch(GeneralCommandLine("date"), options)
        assertSoftly { softly ->
          softly.assertThat(cmd.argv).isEqualTo(strategy.argv(
            wslExeParams = listOf(wslExe, "--distribution", WSL_ID, "--exec", "$toolsRoot/ttyfix"),
            cmd = listOf(TEST_SHELL, "-l", "-c", "printf 'foo bar' && echo 'hurr durr' && whoami && date"),
          ))
          softly.assertThat(cmd.environment.entries).isEmpty()
        }
      }

      @TestTemplate
      fun `addInitCommand and cwd and env`(strategy: WslTestStrategy) {
        val options = WSLCommandLineOptions()
          .apply {
            assertThat(initShellCommands)
              .withFailMessage("Checking the default value")
              .hasSize(0)
          }
          .addInitCommand("whoami")
          .addInitCommand("pwd")
          .setRemoteWorkingDirectory("/foo/bar")
          .setPassEnvVarsUsingInterop(false)

        val sourceCmd = GeneralCommandLine("date")
          .withEnvironment("HURR", "DURR")
          .withEnvironment("HERP", "DERP")

        val cmd = strategy.patch(sourceCmd, options)
        assertSoftly { softly ->
          softly.assertThat(cmd.argv).isEqualTo(strategy.argv(
            wslExeParams = listOf(wslExe, "--distribution", WSL_ID, "--exec", "$toolsRoot/ttyfix"),
            cmd = listOf(
              TEST_SHELL, "-l", "-c",
              // The test stuck to the already existed implementation of WSLDistribution, however it worked.
              "pwd && whoami && export HERP=DERP && export HURR=DURR && cd /foo/bar && date",
            ),
          ))
          softly.assertThat(cmd.environment.entries).isEmpty()
        }
      }
    }
  }

  @Nested
  inner class `GeneralCommandLine and IJent` {
    @Test
    fun `workingDirectory is preserved`() {
      val options = WSLCommandLineOptions()

      val uncPrefix = WSLUtil.getUncPrefix()

      val workDir = """${uncPrefix}$WSL_ID\foo\bar"""

      val sourceCmd = GeneralCommandLine("true")
        .withWorkDirectory(workDir)

      val cmd = WslTestStrategy.Ijent.patch(sourceCmd, options)

      assertThat(cmd.workDirectory).isEqualTo(File("/foo/bar"))
    }
  }

  private val GeneralCommandLine.argv: List<String>
    get() = listOf(exePath) + parametersList.list

  private fun WslTestStrategy.argv(wslExeParams: List<String>, cmd: List<String>): List<String> = when (this) {
    WslTestStrategy.Legacy -> wslExeParams + cmd
    WslTestStrategy.Ijent -> cmd
  }

  private fun WslTestStrategy.environment(vararg entries: Pair<String, String>) = when (this) {
    WslTestStrategy.Legacy ->
      mapOf(
        *entries,
        "WSLENV" to entries.sortedBy { (name, _) -> name }.joinToString(":") { (name, _) -> "$name/u" },
      )

    WslTestStrategy.Ijent -> mapOf(*entries)
  }

  private fun WslTestStrategy.patch(cmd: GeneralCommandLine, options: WSLCommandLineOptions): GeneralCommandLine {
    val mockWslDistribution = object : WSLDistribution(WSL_ID) {
      init {
        testOverriddenShellPath = TEST_SHELL
      }
    }

    return ProgressManager.getInstance().runProcess(
      Computable {
        when (this) {
          WslTestStrategy.Legacy -> mockWslDistribution.patchCommandLine(cmd, null, options)
          WslTestStrategy.Ijent -> passGeneralCommandLineThroughWslIjentManager(mockWslDistribution, cmd, options)
        }
      },
      EmptyProgressIndicator()  // These particular tests don't require any really cancellable progress indicator.
    )
  }

  private fun passGeneralCommandLineThroughWslIjentManager(
    mockWslDistribution: WSLDistribution,
    sourceCommandLine: GeneralCommandLine,
    options: WSLCommandLineOptions,
  ): GeneralCommandLine =
    Disposer.newDisposable().use { disposable ->
      @Suppress("SSBasedInspection") val scope = CoroutineScope(CoroutineName("A mock scope that should not be actually used"))
      Disposer.register(disposable) { scope.cancel() }

      val adapter = GeneralCommandLine()

      ApplicationManager.getApplication().replaceService(
        WslIjentManager::class.java,
        object : WslIjentManager {
          private val ijentSessionState = MutableStateFlow<IjentSessionState>(IjentSessionState.NotDeployed)

          @DelicateCoroutinesApi
          override val processAdapterScope: CoroutineScope = scope

          override suspend fun getIjentApi(descriptor: EelDescriptor?, wslDistribution: WSLDistribution, project: Project?, rootUser: Boolean): IjentPosixApi {
            require(wslDistribution == mockWslDistribution) { "$wslDistribution != $mockWslDistribution" }
            return MockIjentApi(adapter, rootUser)
          }

          override fun getIjentSessionState(wslDistribution: WSLDistribution, rootUser: Boolean): StateFlow<IjentSessionState> {
            return ijentSessionState
          }

          override suspend fun getIjentSession(
            wslDistribution: WSLDistribution,
            project: Project?,
            rootUser: Boolean,
            sessionScope: ParentOfIjentScopes,
          ): IjentSession.Posix {
            error("The mock does not expose its IJent session")
          }

          override val isIjentAvailable: Boolean = true

          override fun isIjentInitialized(wslDistribution: WSLDistribution): Boolean = true
        },
        disposable,
      )

      val oldAvailabilityService = WslIjentAvailabilityService.getInstance()
      ApplicationManager.getApplication().registerOrReplaceServiceInstance(
        WslIjentAvailabilityService::class.java,
        object : WslIjentAvailabilityService by oldAvailabilityService {
          override fun runWslCommandsViaIjent(): Boolean = true
        },
        disposable,
      )

      options.isLaunchWithWslExe = false  // Exploiting the knowledge about internals of WSLDistribution.mustRunCommandLineWithIjent
      mockWslDistribution.patchCommandLine(sourceCommandLine, null, options)
      assertThat(sourceCommandLine.isProcessCreatorSet)
        .withFailMessage("WslIjentManager substitutes setProcessCreator")
        .isEqualTo(true)

      assertThat(sourceCommandLine.getNonLocalEelDescriptor())
        .withFailMessage("Eel should not be set for a patched command line")
        .isNull()

      assertThatThrownBy { sourceCommandLine.createProcess() }
        .withFailMessage("Checking that the mock works")
        .isInstanceOf(ProcessNotCreatedException::class.java)
        .hasMessage(executeResultMock.message)
      adapter
    }
}

enum class WslTestStrategy { Legacy, Ijent }

private class MockIjentApi(private val adapter: GeneralCommandLine, val rootUser: Boolean) : IjentPosixApi {
  override val platform: EelPlatform.Posix = EelPlatform.Linux(EelPlatform.Arch.Unknown)

  override val descriptor: EelDescriptor
    get() = object : EelDescriptor {
      override val name: @NonNls String = "mock"
      override val osFamily: EelOsFamily = this@MockIjentApi.platform.osFamily
    }

  override val archive: EelArchiveApi get() = throw UnsupportedOperationException()

  override val http: EelHttpApi get() = throw UnsupportedOperationException()

  override val isRunning: Boolean get() = true

  override val ijentProcessInfo: IjentProcessInfo get() = throw UnsupportedOperationException()

  override val userInfo: EelUserPosixInfo get() = throw UnsupportedOperationException()

  override fun close(): Unit = Unit

  override suspend fun waitUntilExit(): Unit = Unit

  override suspend fun testRequest(data: String): String = data

  override fun testStream(requests: Flow<String>): Flow<String> = requests

  override val exec: IjentExecPosixApi get() = MockIjentExecApi(adapter, rootUser)

  override val fs: IjentFileSystemPosixApi get() = throw UnsupportedOperationException()

  override val tunnels: IjentTunnelsPosixApi get() = throw UnsupportedOperationException()

  override suspend fun requestHyperVTransports(vmId: UUID): Boolean = false

  override suspend fun requestUnixSockets(): IjentPosixApi.IjentTransportUnixSockets? = null

  override suspend fun requestTcpSockets(): List<com.intellij.platform.ijent.IjentTransportTcpSocket>? = null

  override suspend fun requestTcpSockets(host: String, vararg moreHosts: String): List<com.intellij.platform.ijent.IjentTransportTcpSocket>? = null

  override fun addGrpcChannel(input: EelReceiveChannel, output: EelSendChannel): Unit = Unit

  override fun addSpecialChannel(input: EelReceiveChannel, output: EelSendChannel): Unit = Unit
}

private class MockIjentExecApi(private val adapter: GeneralCommandLine, private val rootUser: Boolean) : IjentExecPosixApi {

  override val descriptor: EelDescriptor get() = throw UnsupportedOperationException()

  override suspend fun spawnProcess(builder: EelExecApi.ExecuteProcessOptions): EelPosixProcess {
    adapter.exePath = builder.exe
    if (rootUser) {
      adapter.putUserData(TEST_ROOT_USER_SET, true)
    }
    adapter.addParameters(builder.args)
    adapter.setWorkDirectory(builder.workingDirectory?.toString())
    adapter.environment.putAll(builder.env)
    throw executeResultMock
  }

  override suspend fun fetchLoginShellEnvVariables(): Map<String, String> = mapOf("SHELL" to TEST_SHELL)
  override fun environmentVariables(opts: EelExecApi.EnvironmentVariablesOptions): EelExecApi.EnvironmentVariablesDeferred =
    EelExecApi.EnvironmentVariablesDeferred(SafeDeferred(CompletableDeferred(mapOf("SHELL" to TEST_SHELL))))
  override suspend fun getUserLoginShell(): EelPath = EelPath.parse("/bin/sh", descriptor)
  override suspend fun spawnLoginShell(opts: LoginShellSpawner.LoginShellOptions): LoginShellSpawner.LoginShellHandle = throw UnsupportedOperationException()
  override suspend fun findExeFilesInPath(binaryName: String): List<EelPath> = listOf(EelPath.parse("/bin/$binaryName", descriptor))
  override suspend fun createExternalCli(options: EelExecApi.ExternalCliOptions): ExternalCliEntrypoint {
    throw UnsupportedOperationException()
  }
  override val processManagement: EelProcessManagementPosixApi get() = throw UnsupportedOperationException()
}

private val TEST_ROOT_USER_SET by lazy { Key.create<Boolean>("TEST_ROOT_USER_SET") }


private val executeResultMock by lazy {
  ExecuteProcessException(errno = 12345, message = "mock result ${Ksuid.generate()}")
}

private class WslTestStrategyExtension
  : TestTemplateInvocationContextProvider,
    AfterEachCallback,
    BeforeEachCallback {

  override fun supportsTestTemplate(extension: ExtensionContext): Boolean =
    extension.testMethod.orNull()
      ?.parameters
      ?.map { it.type }
      ?.any(WslTestStrategy::class.java::isAssignableFrom)
    ?: false

  @Suppress("USELESS_CAST", "SSBasedInspection")
  override fun provideTestTemplateInvocationContexts(extension: ExtensionContext): Stream<TestTemplateInvocationContext> =
    WslTestStrategy.entries.map { MyTestTemplateInvocationContext(it) as TestTemplateInvocationContext }.stream()

  override fun beforeEach(context: ExtensionContext) {
    val disposable = Disposer.newDisposable()
    context.getStore(ExtensionContext.Namespace.GLOBAL).put(this to Disposable::class.java, disposable)

    val oldService = WslIjentAvailabilityService.getInstance()
    ApplicationManager.getApplication().registerOrReplaceServiceInstance(
      WslIjentAvailabilityService::class.java,
      object : WslIjentAvailabilityService by oldService {
        override fun runWslCommandsViaIjent(): Boolean =
          when (context.getStore(ExtensionContext.Namespace.GLOBAL).get(WslTestStrategy::class.java) as WslTestStrategy?) {
            null -> false
            WslTestStrategy.Legacy -> false
            WslTestStrategy.Ijent -> true
          }
      },
      disposable,
    )
  }

  override fun afterEach(context: ExtensionContext) {
    Disposer.dispose(context.getStore(ExtensionContext.Namespace.GLOBAL).get(this to Disposable::class.java) as Disposable)
  }

  private class MyTestTemplateInvocationContext(
    private val strategy: WslTestStrategy,
  ) : TestTemplateInvocationContext {
    override fun getDisplayName(invocationIndex: Int): String = strategy.name

    override fun getAdditionalExtensions(): List<Extension> =
      listOf(object : ParameterResolver {
        override fun supportsParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Boolean =
          WslTestStrategy::class.java.isAssignableFrom(parameterContext.parameter.type)

        override fun resolveParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Any {
          extensionContext.getStore(ExtensionContext.Namespace.GLOBAL).put(WslTestStrategy::class.java, strategy)
          return strategy
        }
      })
  }
}

private val wslExe: String by lazy {
  FileSystems.getDefault().rootDirectories.first().resolve("mock-path").resolve("wsl.exe").toString()
}

private const val toolsRoot = "/mnt/c/mock-path"
private const val TEST_SHELL = "/bin/bash"
private const val WSL_ID = "mock-wsl-id"
