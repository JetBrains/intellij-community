// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.runner

import com.intellij.idea.TestFor
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.EelType
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.PathUtil
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.runner.LocalShellIntegrationInjector
import org.jetbrains.plugins.terminal.runner.LocalShellIntegrationInjector.findAbsolutePath
import org.jetbrains.plugins.terminal.util.ShellIntegration
import org.jetbrains.plugins.terminal.util.ShellType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.absolute

@TestFor(classes = [LocalShellIntegrationInjector::class])
@TerminalTestApplicationWithEel
@ParameterizedClass
internal class LocalShellIntegrationInjectorTest(private val eelHolder: EelHolder) {
  private val tempDir: Path by tempPathFixture()

  @Test
  fun testZsh() {
    val eelDescriptor = eelHolder.eel.descriptor
    val actual = LocalShellIntegrationInjector.injectShellIntegration(
      ShellStartupOptions.Builder()
        .setFinalWorkingDirectoryEelPath(tempDir.asEelPath())
        .shellCommand(listOf("/bin/zsh"))
        .envVariables(buildMap {
          put(MY_CUSTOM_ENV_NAME, MY_CUSTOM_ENV_VALUE)
        })
        .build(),
      false,
      true,
    )

    val expectedCommandBlocks = expectedCommandBlocks(eelDescriptor)
    val zDotDir = checkNotNull(actual.envVariables[LocalShellIntegrationInjector.ZDOTDIR])
    val ijZshDir = checkNotNull(actual.envVariables[LocalShellIntegrationInjector.IJ_ZSH_DIR])
    when (eelHolder.type) {
      EelType.Local -> {
        val localZDotDir = findAbsolutePath("shell-integrations/zsh/zdotdir/.zshenv").parent
        assertEquals(localZDotDir.toString(), zDotDir)
        assertEquals(localZDotDir.parent.toString(), ijZshDir)
      }
      EelType.Docker, EelType.Wsl, EelType.Ssh -> {
        val remoteZshenv = EelPath.parse(zDotDir, eelDescriptor).resolve(".zshenv").asNioPath()
        assertThat(Files.isRegularFile(remoteZshenv)).isTrue()
        assertEquals(PathUtil.getParentPath(zDotDir), ijZshDir)
      }
    }

    val expected = ShellStartupOptions.Builder()
      .setFinalWorkingDirectoryEelPath(tempDir.asEelPath())
      .shellCommand(listOf("/bin/zsh"))
      .shellIntegration(ShellIntegration(ShellType.ZSH, expectedCommandBlocks))
      .envVariables(getExpectedCommonEnv(expectedCommandBlocks) + buildMap {
        put(LocalShellIntegrationInjector.ZDOTDIR, zDotDir)
        put(LocalShellIntegrationInjector.IJ_ZSH_DIR, ijZshDir)
        put(MY_CUSTOM_ENV_NAME, MY_CUSTOM_ENV_VALUE)
      })
      .build()
    assertEquals(expected, actual)
  }

  @Test
  fun testBash() {
    val eelDescriptor = eelHolder.eel.descriptor
    val actual = LocalShellIntegrationInjector.injectShellIntegration(
      ShellStartupOptions.Builder()
        .setFinalWorkingDirectoryEelPath(tempDir.asEelPath())
        .shellCommand(listOf("/bin/bash"))
        .envVariables(buildMap {
          put(MY_CUSTOM_ENV_NAME, MY_CUSTOM_ENV_VALUE)
        })
        .build(),
      false,
      true,
    )

    val expectedCommandBlocks = expectedCommandBlocks(eelDescriptor)
    val actualCommand = checkNotNull(actual.shellCommand)
    assertThat(actualCommand).hasSize(3)
    val rcFilePath = actualCommand[2]
    when (eelHolder.type) {
      EelType.Local -> {
        assertEquals(findAbsolutePath("shell-integrations/bash/bash-integration.bash").toString(), rcFilePath)
      }
      EelType.Docker, EelType.Wsl, EelType.Ssh -> {
        val remoteRcFile = EelPath.parse(rcFilePath, eelDescriptor).asNioPath()
        assertThat(Files.isRegularFile(remoteRcFile)).isTrue()
        assertThat(remoteRcFile.fileName.toString()).isEqualTo("bash-integration.bash")
      }
    }

    val expected = ShellStartupOptions.Builder()
      .setFinalWorkingDirectoryEelPath(tempDir.asEelPath())
      .shellCommand(listOf("/bin/bash", "--rcfile", rcFilePath))
      .shellIntegration(ShellIntegration(ShellType.BASH, expectedCommandBlocks))
      .envVariables(getExpectedCommonEnv(expectedCommandBlocks) + mapOf(MY_CUSTOM_ENV_NAME to MY_CUSTOM_ENV_VALUE))
      .build()

    assertEquals(expected, actual)
  }

  private fun assertEquals(expected: ShellStartupOptions, actual: ShellStartupOptions) {
    assertEquals(expected.shellCommand, actual.shellCommand)
    assertEquals(expected.shellIntegration, actual.shellIntegration)
    assertEquals(expected.envVariables, actual.envVariables)
    assertEquals(expected.workingDirectory, actual.workingDirectory)
    assertEquals(expected.initialTermSize, actual.initialTermSize)
  }

  companion object {
    private const val MY_CUSTOM_ENV_NAME: String = "MY_CUSTOM_ENV1"
    private const val MY_CUSTOM_ENV_VALUE: String = "MY_CUSTOM_ENV_VALUE1"

    private fun expectedCommandBlocks(eelDescriptor: EelDescriptor): Boolean {
      return when (eelDescriptor.osFamily) {
        EelOsFamily.Posix -> true
        EelOsFamily.Windows -> eelDescriptor == LocalEelDescriptor &&
                               System.getProperty("os.name") !in listOf("Windows Server 2016", "Windows Server 2019")
      }
    }

    private fun getExpectedCommonEnv(commandBlocks: Boolean): Map<String, String> {
      return listOf(
        "PROCESS_LAUNCHED_BY_CW",
        "FIG_TERM",
        "PROCESS_LAUNCHED_BY_Q",
        "INTELLIJ_TERMINAL_COMMAND_BLOCKS_REWORKED",
      ).takeIf { commandBlocks }.orEmpty().associateWith { "1" }
    }

    @JvmStatic
    fun ShellStartupOptions.Builder.useCurrentDirectoryAsWorkingDirectory(): ShellStartupOptions.Builder = also {
      it.setFinalWorkingDirectoryEelPath(Path.of(".").absolute().normalize().asEelPath())
    }
  }
}
