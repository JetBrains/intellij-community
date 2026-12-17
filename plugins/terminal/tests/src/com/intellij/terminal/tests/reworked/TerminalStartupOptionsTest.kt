package com.intellij.terminal.tests.reworked

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelPathBoundDescriptor
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.terminal.frontend.session.toTerminalStartupOptions
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.session.impl.dto.toDto
import org.jetbrains.plugins.terminal.session.impl.dto.toOptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

internal class TerminalStartupOptionsTest {
  @Test
  fun `the startup event preserves the start directory of the process`(@TempDir clientRoot: Path) {
    val descriptor = object : EelPathBoundDescriptor, EelDescriptor by LocalEelDescriptor {
      override val rootPath: Path = clientRoot
      override val osFamily: EelOsFamily = EelOsFamily.Posix
    }
    val options = ShellStartupOptions.Builder()
      .shellCommand(listOf("bash"))
      .setFinalWorkingDirectoryEelPath(EelPath.parse("/home/user/project", descriptor))
      .build()

    val reportedOptions = options.toTerminalStartupOptions(pid = null).toDto().toOptions()

    assertThat(reportedOptions.workingDirectory).isEqualTo(clientRoot.resolve("home").resolve("user").resolve("project").toString())
    assertThat(reportedOptions.processWorkingDirectory).isEqualTo("/home/user/project")
  }
}
