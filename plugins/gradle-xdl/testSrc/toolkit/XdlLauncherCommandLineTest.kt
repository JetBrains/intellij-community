// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.toolkit

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile

/**
 * Verifies the command line that [XdlToolkit.createLauncherCommandLine] builds for a toolkit launcher.
 */
class XdlLauncherCommandLineTest {

  @Test
  fun `test the launcher gets JAVA_HOME from the IDE runtime`(@TempDir tmp: Path) {
    val commandLine = XdlToolkit.createLauncherCommandLine(launcher(tmp), tmp)

    assertThat(commandLine.environment)
      .describedAs("A launcher script needs JAVA_HOME to find a JVM. The IDE runtime always runs the toolkit.")
      .containsEntry("JAVA_HOME", System.getProperty("java.home"))
  }

  @Test
  fun `test the launcher keeps the arguments and the working directory`(@TempDir tmp: Path) {
    val buildRoot = tmp.resolve("my-app").createDirectories()

    val commandLine = XdlToolkit.createLauncherCommandLine(launcher(tmp), buildRoot, "sync", buildRoot.toString())

    assertThat(commandLine.parametersList.parameters).containsExactly("sync", buildRoot.toString())
    assertThat(commandLine.workDirectory.toPath()).isEqualTo(buildRoot)
  }

  private fun launcher(tmp: Path): Path =
    tmp.resolve("bin").createDirectories().resolve("xdl-gradle-sync").createFile()
}
