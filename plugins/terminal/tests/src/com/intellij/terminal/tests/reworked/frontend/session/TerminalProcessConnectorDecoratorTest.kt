// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.session

import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.frontend.session.TerminalProcessConnectorDecorator
import com.intellij.terminal.frontend.session.startStandardTerminalSession
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil.ENTER_BYTES
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.asDisposable
import com.jediterm.core.util.TermSize
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.jetbrains.plugins.terminal.TerminalEngine
import org.jetbrains.plugins.terminal.TerminalProcessConnector
import org.jetbrains.plugins.terminal.TerminalProcessOutput
import org.jetbrains.plugins.terminal.session.TerminalGridSize
import org.jetbrains.plugins.terminal.session.impl.TerminalResizeEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalWriteBytesEvent
import org.jetbrains.plugins.terminal.session.impl.dto.CellPixelSizeDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

/** A Ghostty session reads and resizes its process only through the connector of a [TerminalProcessConnectorDecorator]. */
@TestApplication
@ParameterizedClass(name = "{0}")
@MethodSource("shells")
internal class TerminalProcessConnectorDecoratorTest(private val shellPath: Path) {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    @JvmStatic
    fun shells(): List<Path> = TerminalSessionTestUtil.getShellPaths()
  }

  @Test
  fun `the session reads the output and resizes the PTY through the decorated connector`(): Unit = timeoutRunBlocking(30.seconds) {
    val scope = childScope("Decorated terminal session")
    TerminalTestUtil.setTerminalEngineForTest(TerminalEngine.REWORKED, scope.asDisposable())
    val output = StringBuffer()
    val resizes = CopyOnWriteArrayList<TerminalGridSize>()
    val decorator = TerminalProcessConnectorDecorator { connector, options ->
      assertThat(options.initialTermSize).isEqualTo(TermSize(80, 24))
      RecordingConnector(connector, output, resizes)
    }
    val options = ShellStartupOptions.Builder()
      .shellCommand(TerminalSessionTestUtil.createShellCommand(shellPath.toString()))
      .workingDirectory(System.getProperty("user.home"))
      .envVariables(mapOf("DISABLE_AUTO_UPDATE" to "true", "HISTFILE" to "/dev/null"))
      .initialTermSize(TermSize(80, 24))
      .emulatorType(TerminalEmulatorType.Ghostty)
      .build()

    val started = startStandardTerminalSession(projectFixture.get(), options, scope, connectorDecorator = decorator)
    try {
      assertThat(started.processConnector).isInstanceOf(RecordingConnector::class.java)
      val input = started.session.getInputChannel()
      input.send(TerminalWriteBytesEvent("echo decorated".toByteArray() + ENTER_BYTES))
      awaitCondition { output.contains("decorated") }
      input.send(TerminalResizeEvent(TerminalGridGeometryDto(TerminalGridSize(100, 30), CellPixelSizeDto(0, 0))))
      awaitCondition { TerminalGridSize(100, 30) in resizes }
    }
    finally {
      started.processConnector.close()
      scope.cancel()
    }
  }

  private suspend fun awaitCondition(condition: () -> Boolean) {
    while (!condition()) delay(10)
  }
}

private class RecordingConnector(
  private val delegate: TerminalProcessConnector,
  private val recorded: StringBuffer,
  private val resizes: MutableList<TerminalGridSize>,
) : TerminalProcessConnector by delegate {
  override val output: Flow<TerminalProcessOutput> =
    delegate.output.onEach { item -> if (item is TerminalProcessOutput.Text) recorded.append(item.text) }

  override fun resize(geometry: TerminalGridGeometryDto) {
    resizes.add(geometry.gridSize)
    delegate.resize(geometry)
  }
}
