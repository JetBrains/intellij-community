package com.intellij.ide.starter.process.exec

import com.intellij.ide.starter.helpers.GrandchildPipeHolderApp
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.jvm.optionals.getOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

class ProcessExecutorPipeHandlingTest {
  private fun javaBin(): String {
    val javaHome = System.getProperty("java.home")
    val javaExe = if (System.getProperty("os.name").lowercase().contains("win")) "java.exe" else "java"
    val candidate = Paths.get(javaHome, "bin", javaExe).toFile()
    return if (candidate.isFile) candidate.absolutePath else "java"
  }

  private fun createClasspathArgFile(tempDir: Path): Path {
    val classPath = System.getProperty("java.class.path")
      .split(File.pathSeparator)
      .filter { it.isNotEmpty() }
      .joinToString(File.pathSeparator) { Path.of(it).toAbsolutePath().toString() }
    val classpathFile = tempDir.resolve("classpath.txt")
    val escaped = classPath.replace("\\", "\\\\").replace("\"", "\\\"")
    Files.writeString(classpathFile, "\"$escaped\"")
    return classpathFile
  }

  private fun spawnPipeHolderArgs(javaBin: String, classpathFile: Path, pidFile: Path): List<String> = listOf(
    javaBin,
    "-cp", "@${classpathFile.toAbsolutePath()}",
    GrandchildPipeHolderApp::class.java.name,
    "spawn-pipe-holder",
    javaBin,
    classpathFile.toAbsolutePath().toString(),
    pidFile.toAbsolutePath().toString(),
  )

  private fun readPidOrNull(pidFile: Path): Long? =
    if (pidFile.exists()) pidFile.readText().trim().toLongOrNull() else null

  private fun destroyGrandchildIfPresent(pidFile: Path) {
    val grandchildPid = readPidOrNull(pidFile) ?: return
    ProcessHandle.of(grandchildPid).getOrNull()?.destroyForcibly()
  }

  @Test
  fun `startCancellable returns in bounded time when a grandchild keeps stdout and stderr pipes open`(@TempDir tempDir: Path): Unit =
    timeoutRunBlocking(timeout = 30.seconds) {
      val javaBin = javaBin()
      val classpathFile = createClasspathArgFile(tempDir)
      val pidFile = tempDir.resolve("grandchild.pid")
      val stdout = ExecOutputRedirect.ToString()
      val stderr = ExecOutputRedirect.ToString()

      try {
        val (exitCode, elapsed) = measureTimedValue {
          ProcessExecutor(
            presentableName = "pipe-holder-parent",
            workDir = tempDir,
            timeout = 30.seconds,
            args = spawnPipeHolderArgs(javaBin, classpathFile, pidFile),
            stdoutRedirect = stdout,
            stderrRedirect = stderr,
            silent = true,
            cleanUpDescendantsOnExit = false,
          ).startCancellable()
        }

        assertEquals(0, exitCode)
        assertTrue(elapsed < 20.seconds, "ProcessExecutor waited too long ($elapsed) when a grandchild kept the pipes open")
        assertTrue(stdout.read().contains("parent-stdout-ready"), "Parent stdout line was lost: ${stdout.read()}")
        assertTrue(stderr.read().contains("parent-stderr-ready"), "Parent stderr line was lost: ${stderr.read()}")

        val grandchildPid = readPidOrNull(pidFile)
        assertNotNull(grandchildPid, "Grandchild PID file was not written")
        assertTrue(
          ProcessHandle.of(grandchildPid!!).getOrNull()?.isAlive == true,
          "Grandchild should stay alive when cleanUpDescendantsOnExit is false",
        )
      }
      finally {
        destroyGrandchildIfPresent(pidFile)
      }
    }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `startCancellable terminates orphaned grandchild holding pipes when cleanUpDescendantsOnExit is true`(@TempDir tempDir: Path): Unit =
    timeoutRunBlocking(timeout = 30.seconds) {
      val javaBin = javaBin()
      val classpathFile = createClasspathArgFile(tempDir)
      val pidFile = tempDir.resolve("grandchild.pid")
      val stdout = ExecOutputRedirect.ToString()
      val stderr = ExecOutputRedirect.ToString()

      try {
        val (exitCode, elapsed) = measureTimedValue {
          ProcessExecutor(
            presentableName = "pipe-holder-parent-cleanup",
            workDir = tempDir,
            timeout = 30.seconds,
            args = spawnPipeHolderArgs(javaBin, classpathFile, pidFile),
            stdoutRedirect = stdout,
            stderrRedirect = stderr,
            silent = true,
            cleanUpDescendantsOnExit = true,
          ).apply {
            descendantGraceTimeout = 1.seconds
          }.startCancellable()
        }

        assertEquals(0, exitCode)
        assertTrue(elapsed < 15.seconds, "ProcessExecutor waited too long ($elapsed) with cleanUpDescendantsOnExit=true")
        assertTrue(stdout.read().contains("parent-stdout-ready"), "Parent stdout line was lost: ${stdout.read()}")
        assertTrue(stderr.read().contains("parent-stderr-ready"), "Parent stderr line was lost: ${stderr.read()}")

        val grandchildPid = readPidOrNull(pidFile)
        assertNotNull(grandchildPid, "Grandchild PID file was not written")
        val waitDeadline = TimeSource.Monotonic.markNow() + 3.seconds
        while (ProcessHandle.of(grandchildPid!!).getOrNull()?.isAlive == true && waitDeadline.hasNotPassedNow()) {
          delay(50.milliseconds)
        }
        assertFalse(
          ProcessHandle.of(grandchildPid).getOrNull()?.isAlive == true,
          "Orphaned grandchild (pid=$grandchildPid) should be terminated when cleanUpDescendantsOnExit is true",
        )
      }
      finally {
        destroyGrandchildIfPresent(pidFile)
      }
    }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  fun `startCancellable preserves grandchild and still returns when shouldPreserveDescendantsOnExit is true`(
    @TempDir tempDir: Path,
  ): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val javaBin = javaBin()
    val classpathFile = createClasspathArgFile(tempDir)
    val pidFile = tempDir.resolve("grandchild.pid")
    val stdout = ExecOutputRedirect.ToString()
    val stderr = ExecOutputRedirect.ToString()

    try {
      val (exitCode, elapsed) = measureTimedValue {
        ProcessExecutor(
          presentableName = "pipe-holder-parent-preserved",
          workDir = tempDir,
          timeout = 30.seconds,
          args = spawnPipeHolderArgs(javaBin, classpathFile, pidFile),
          stdoutRedirect = stdout,
          stderrRedirect = stderr,
          silent = true,
          cleanUpDescendantsOnExit = true,
          shouldPreserveDescendantsOnExit = { true },
        ).apply {
          descendantGraceTimeout = 1.seconds
          ioDrainTimeout = 2.seconds
        }.startCancellable()
      }

      assertEquals(0, exitCode)
      assertTrue(elapsed < 15.seconds, "ProcessExecutor waited too long ($elapsed) when descendants were preserved")
      val grandchildPid = readPidOrNull(pidFile)
      assertNotNull(grandchildPid, "Grandchild PID file was not written")
      assertTrue(
        ProcessHandle.of(grandchildPid!!).getOrNull()?.isAlive == true,
        "Preserved grandchild (pid=$grandchildPid) should stay alive",
      )
    }
    finally {
      destroyGrandchildIfPresent(pidFile)
    }
  }

  @Test
  fun `fast process does not lose stdout or stderr lines before streams close`(@TempDir tempDir: Path): Unit =
    timeoutRunBlocking(timeout = 30.seconds) {
      val lineCount = 2000
      val javaBin = javaBin()
      val classpathFile = createClasspathArgFile(tempDir)

      for (cleanUpDescendants in listOf(false, true)) {
        val stdout = ExecOutputRedirect.ToString()
        val stderr = ExecOutputRedirect.ToString()

        val exitCode = ProcessExecutor(
          presentableName = "fast-output-$cleanUpDescendants",
          workDir = tempDir,
          timeout = 30.seconds,
          args = listOf(
            javaBin,
            "-cp", "@${classpathFile.toAbsolutePath()}",
            GrandchildPipeHolderApp::class.java.name,
            "fast-output",
            lineCount.toString(),
          ),
          stdoutRedirect = stdout,
          stderrRedirect = stderr,
          silent = true,
          cleanUpDescendantsOnExit = cleanUpDescendants,
        ).startCancellable()

        assertEquals(0, exitCode)
        val stdoutLines = stdout.read().lines().filter { it.isNotEmpty() }
        val stderrLines = stderr.read().lines().filter { it.isNotEmpty() }
        assertEquals((1..lineCount).map { "stdout-line-$it" }, stdoutLines)
        assertEquals((1..lineCount).map { "stderr-line-$it" }, stderrLines)
      }
    }

  @Test
  fun `cancellation during pipe drain stops waiting promptly`(@TempDir tempDir: Path): Unit =
    timeoutRunBlocking(timeout = 30.seconds) {
      val javaBin = javaBin()
      val classpathFile = createClasspathArgFile(tempDir)
      val pidFile = tempDir.resolve("grandchild.pid")

      try {
        val job = launch(Dispatchers.IO) {
          ProcessExecutor(
            presentableName = "pipe-holder-cancel-during-drain",
            workDir = tempDir,
            timeout = 30.seconds,
            args = spawnPipeHolderArgs(javaBin, classpathFile, pidFile),
            stdoutRedirect = ExecOutputRedirect.ToString(),
            stderrRedirect = ExecOutputRedirect.ToString(),
            silent = true,
            cleanUpDescendantsOnExit = false,
          ).apply {
            ioDrainTimeout = 30.seconds
          }.startCancellable()
        }

        val waitDeadline = TimeSource.Monotonic.markNow() + 10.seconds
        while (readPidOrNull(pidFile) == null && waitDeadline.hasNotPassedNow()) {
          delay(50.milliseconds)
        }
        assertNotNull(readPidOrNull(pidFile), "Grandchild PID file was not written before cancellation")
        // Allow the parent to exit so startCancellable enters the pipe-drain wait.
        delay(500.milliseconds)

        val cancelDuration = measureTime {
          job.cancel()
          job.join()
        }
        assertTrue(cancelDuration < 10.seconds, "Cancelled pipe drain took too long: $cancelDuration")
      }
      finally {
        destroyGrandchildIfPresent(pidFile)
      }
    }
}
