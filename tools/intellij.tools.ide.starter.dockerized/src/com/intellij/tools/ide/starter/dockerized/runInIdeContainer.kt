package com.intellij.tools.ide.starter.dockerized

import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy
import org.testcontainers.containers.wait.strategy.Wait
import java.nio.file.Path
import kotlin.io.path.pathString
import kotlin.time.Duration
import kotlin.time.toJavaDuration

/**
 * Runs [command] in [workDir], in a one-shot container of the image of the dockerized IDE, and waits for its end.
 *
 * The container binds [workDir] at the same path and runs as the same user as the IDE container.
 * So a file that the command writes there, such as a Python virtual environment, works in the IDE container too.
 * Fails when the command exits with a code other than 0, or does not end within [timeout].
 */
fun runInIdeContainer(workDir: Path, command: List<String>, timeout: Duration) {
  val config = ContainerConfig(
    portsToPopulate = emptyList(),
    workingDir = workDir.pathString,
    arguments = command,
    commonNetwork = false,
    isHeadless = true,
  )
  IdeContainer(config).container.apply {
    withWorkingDirectory(workDir.pathString)
    withStartupCheckStrategy(OneShotStartupCheckStrategy().withTimeout(timeout.toJavaDuration()))
    waitingFor(Wait.defaultWaitStrategy())
  }.use { it.start() }
}
