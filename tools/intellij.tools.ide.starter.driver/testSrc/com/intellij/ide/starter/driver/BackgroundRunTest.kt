package com.intellij.ide.starter.driver

import com.intellij.driver.client.Driver
import com.intellij.ide.starter.driver.engine.BackgroundRun
import com.intellij.ide.starter.driver.engine.throwIdeStartFailure
import com.intellij.ide.starter.models.IDEStartResult
import com.intellij.ide.starter.runner.IDEHandle
import com.intellij.ide.starter.runner.IDERunContext
import com.intellij.ide.starter.testContextCache.createDummyTestContext
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds

class BackgroundRunTest {
  @Test
  fun `shutdown requests exit while the screenshot is still blocked`(@TempDir dir: Path) {
    val context = IDERunContext(createDummyTestContext("shutdown", dir))
    val process = object : IDEHandle {
      override val id: String = "42"
      override var isAlive: Boolean = true
      override fun kill() = error("Unexpected force kill")
    }
    val exit = CountDownLatch(1)
    val screenshot = CompletableFuture<Boolean>()
    val fakeDriver = object : Driver by FakeDriver().proxy {
      override val isConnected: Boolean get() = process.isAlive

      override fun takeScreenshot(outFolder: String?): String? {
        screenshot.complete(exit.await(5, TimeUnit.SECONDS))
        return null
      }

      override fun exitApplication() {
        process.isAlive = false
        exit.countDown()
      }
    }
    val run = object : BackgroundRun(CompletableDeferred(IDEStartResult(context)), fakeDriver, process, context) {
      fun shutdown() = fakeDriver.closeIdeAndWait(500.milliseconds)
    }

    run.shutdown()
    screenshot.get(5, TimeUnit.SECONDS) shouldBe true
  }

  @Test
  fun `startup failure is propagated when IDE exits before driver connects`() {
    val startupFailure = IllegalStateException("Invalid -Xlog option")
    val startResult = CompletableDeferred<IDEStartResult>().apply {
      completeExceptionally(startupFailure)
    }

    val propagatedFailure = shouldThrow<IllegalStateException> {
      throwIdeStartFailure(startResult, "42")
    }

    propagatedFailure.message shouldBe startupFailure.message
  }
}
