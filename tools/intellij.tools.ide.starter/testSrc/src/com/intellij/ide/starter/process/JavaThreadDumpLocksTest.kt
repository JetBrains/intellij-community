package com.intellij.ide.starter.process

import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.monitoringDumpsIntervalSeconds
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Starts a real child JVM and runs the real `jstack`. `jstack -l` adds a "Locked ownable synchronizers" section to each thread, and
 * finding the locks stops the dumped process for a walk over its whole heap.
 */
class JavaThreadDumpLocksTest {
  @Test
  fun `a periodic thread dump leaves out the owned locks`(@TempDir tempDir: Path) {
    withSleeperProcess(tempDir) { javaHome, pid ->
      val dumpsDir = tempDir.resolve("dumps")
      val interval = ConfigurationStorage.monitoringDumpsIntervalSeconds()
      ConfigurationStorage.monitoringDumpsIntervalSeconds(1)
      try {
        var dumps = 0
        runBlocking {
          collectJavaThreadDumpsWhileAlive(
            isAlive = { dumps == 0 },
            javaHome = javaHome,
            javaProcessId = pid,
            threadDumpsDir = { dumpsDir },
            onDumpCollected = { dumps++ },
          )
        }
      }
      finally {
        ConfigurationStorage.monitoringDumpsIntervalSeconds(interval)
      }

      val dump = dumpsDir.listDirectoryEntries().single().readText()
      dump shouldContain "Sleeper.main"
      dump shouldNotContain LOCKS_SECTION
    }
  }

  @Test
  fun `a thread dump at a kill lists the owned locks`(@TempDir tempDir: Path) {
    withSleeperProcess(tempDir) { javaHome, pid ->
      val dumpFile = tempDir.resolve("kill-dump.txt")
      runBlocking { collectJavaThreadDumpSuspendable(javaHome, null, pid, dumpFile) }

      val dump = dumpFile.readText()
      dump shouldContain "Sleeper.main"
      dump shouldContain LOCKS_SECTION
    }
  }

  private fun withSleeperProcess(tempDir: Path, test: (javaHome: Path, pid: Long) -> Unit) {
    tempDir.resolve("Sleeper.java").writeText("""
      public class Sleeper {
        public static void main(String[] args) throws Exception {
          System.out.println("ready");
          System.out.flush();
          Thread.sleep(60_000);
        }
      }
    """.trimIndent())
    val javaHome = Path.of(System.getProperty("java.home"))
    val child = ProcessBuilder(javaHome.resolve("bin/java").toString(), tempDir.resolve("Sleeper.java").toString()).start()
    try {
      child.inputReader().readLine() shouldBe "ready"
      test(javaHome, child.pid())
    }
    finally {
      child.destroyForcibly().waitFor(10, TimeUnit.SECONDS)
    }
  }

  private companion object {
    const val LOCKS_SECTION = "Locked ownable synchronizers"
  }
}
