package com.intellij.ide.starter.process

import com.intellij.ide.starter.failuresReportedWhile
import com.intellij.testFramework.common.timeoutRunBlocking
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.coroutines.delay
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

/**
 * The leftover check run after a test class: a process that is still shutting down when the IDE has stopped is not a leftover.
 * Each test runs its process under a path segment of its own, so the check never sees another process of this machine.
 */
@EnabledOnOs(OS.LINUX, OS.MAC)
class LeftoverProcessesTest {
  @TempDir
  lateinit var tempDir: Path

  @Test
  fun `a leftover process that exits by itself shortly after the IDE is not reported`() {
    val segment = "leftover-test-${UUID.randomUUID()}"
    val process = startScript(segment, "sleep 3\nexit 0\n")
    try {
      val reported = failuresReportedWhile {
        timeoutRunBlocking(60.seconds) {
          awaitListed(segment, process.pid())
          findAndKillLeftoverProcessesBySubPath(segment, reportErrors = true, testClassWithLeftoverProcesses = "Fake")
        }
      }

      reported.shouldBeEmpty()
      process.waitFor(30, TimeUnit.SECONDS) shouldBe true
      process.exitValue() shouldBe 0
    }
    finally {
      process.destroyForcibly()
    }
  }

  @Test
  fun `a leftover process that keeps running is reported and killed`() {
    val segment = "leftover-test-${UUID.randomUUID()}"
    val process = startScript(segment, "while :; do sleep 0.2; done\n")
    try {
      val reported = failuresReportedWhile {
        timeoutRunBlocking(60.seconds) {
          awaitListed(segment, process.pid())
          findAndKillLeftoverProcessesBySubPath(segment, reportErrors = true, testClassWithLeftoverProcesses = "Fake")
        }
      }

      reported shouldHaveSize 1
      reported.single().testName shouldStartWith "Unexpected running 'sh' process"
      process.waitFor(30, TimeUnit.SECONDS) shouldBe true
    }
    finally {
      process.destroyForcibly()
    }
  }

  private fun startScript(segment: String, body: String): Process {
    val script = tempDir.resolve(segment).createDirectories().resolve("script.sh")
    script.writeText(body)
    return ProcessBuilder("sh", script.toString()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
  }

  private suspend fun awaitListed(segment: String, pid: Long) {
    while (getProcessList { p -> p.pid == pid && p.arguments.any { it.contains("/$segment/") } }.isEmpty()) {
      delay(50)
    }
  }
}
