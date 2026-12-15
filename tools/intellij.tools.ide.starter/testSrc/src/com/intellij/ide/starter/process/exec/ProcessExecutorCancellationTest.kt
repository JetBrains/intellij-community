package com.intellij.ide.starter.process.exec

import com.intellij.openapi.util.SystemInfoRt
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

class ProcessExecutorCancellationTest {
  @Test
  fun `a cancelled run starts no process`() {
    val javaExecutable = Path.of(System.getProperty("java.home"), "bin", if (SystemInfoRt.isWindows) "java.exe" else "java")
    val killed = AtomicBoolean()

    runBlocking {
      launch {
        cancel()
        ProcessExecutor(
          presentableName = "cancelled-java",
          workDir = null,
          timeout = 10.seconds,
          args = listOf(javaExecutable.toString(), "-version"),
          onBeforeKilled = { _, _ -> killed.set(true) },
          silent = true,
        ).startCancellable()
      }.join()
    }

    assertFalse(killed.get(), "A cancelled run must not start a process that it must kill")
  }
}
