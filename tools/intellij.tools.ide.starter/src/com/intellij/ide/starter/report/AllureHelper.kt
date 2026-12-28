package com.intellij.ide.starter.report

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.driverTraceEnabled
import com.intellij.ide.starter.telemetry.computeWithSpan
import com.intellij.openapi.diagnostic.logger
import com.intellij.tools.ide.util.common.logError
import io.qameta.allure.Allure
import io.qameta.allure.model.Status
import org.jetbrains.annotations.ApiStatus
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.Objects
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.inputStream
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readBytes
import kotlin.io.path.walk

object AllureHelper {
  enum class MimeType(val value: String, val ext: String) {
    TEXT("text/plain", ".txt"),
    JSON("text/json", ".json"),
    HTML("text/html", ".html"),
    JAVA("text/x-java-source", ".java"),
    PNG("image/png", ".png"),
    JPEG("image/jpeg", ".jpeg"),
    SVG("image/svg+xml", ".svg"),
    XML("application/xml", ".xml"),
    PDF("application/pdf", ".pdf"),
    SQL("text/x-sql", ".sql"),
    CSV("text/csv", ".csv"),
    MP4("video/mp4", ".mp4"),
    WEBM("video/webm", ".webm");

    companion object {
      fun getMimeTypeByExtension(file: Path): MimeType {
        return entries.firstOrNull { it.ext == ".${file.extension}" } ?: TEXT
      }
    }
  }

  private val LOG get() = logger<AllureHelper>()
  private val traceFolder = Regex("""\p{Nd}+_${PlaywrightTrace.SCREENSHOT_FOLDER}""")

  @Deprecated("Use the step function of the Driver SDK. It also writes the step to the test output and to idea.log. " +
              "In a test without the Driver SDK, call Allure.step directly.",
              ReplaceWith("step(name, action)", "com.intellij.driver.sdk.step"))
  fun <T> step(name: String, action: () -> T): T {
    LOG.info("Step: $name")
    return Allure.step(name, Allure.ThrowableContextRunnable { action.invoke() })
  }

  @Deprecated("Use the step function of the Driver SDK. It also writes the step to the test output and to idea.log. " +
              "In a test without the Driver SDK, call Allure.step directly.",
              ReplaceWith("step(name)", "com.intellij.driver.sdk.step"))
  fun step(name: String) {
    Allure.step(name)
  }

  @Deprecated("The step function of the Driver SDK is the official step, and it has no skipped status. Call Allure directly.",
              ReplaceWith("Allure.step(name, Status.SKIPPED)", "io.qameta.allure.Allure", "io.qameta.allure.model.Status"))
  fun skippedStep(name: String) {
    Allure.step(name, Status.SKIPPED)
  }

  fun attachFile(name: String, file: Path) {
    val mimeType = MimeType.getMimeTypeByExtension(file)
    Allure.getLifecycle().addAttachment(name, mimeType.value, mimeType.ext, file.readBytes())
  }

  @ApiStatus.Internal
  fun attachDriverTrace(archive: Path) {
    inAttachmentStep("Playwright trace") {
      archive.inputStream().use {
        Allure.getLifecycle().addAttachment(archive.nameWithoutExtension, "application/vnd.allure.playwright-trace", ".zip", it)
      }
    }
  }

  @ApiStatus.Internal
  fun attachIdeDiagnostics(logDir: Path, added: MutableSet<Path>? = null) {
    val tracing = ConfigurationStorage.driverTraceEnabled()
    fun attach() {
      addAttachmentsFromDir(logDir.resolve("screenshots")) { file ->
        val inTrace = tracing && file.name == "full_screen.png" && traceFolder.matches(file.parent.name)
        file.extension.endsWith("png") &&
          !inTrace && (added == null || added.add(file))
      }
      val ideaLog = logDir.resolve("idea.log")
      if (ideaLog.exists()) attachFileOrLogError("idea.log", ideaLog)
    }

    if (tracing) inAttachmentStep("IDE diagnostics", ::attach)
    else attach()
  }

  private fun inAttachmentStep(name: String, action: () -> Unit) {
    val lifecycle = Allure.getLifecycle()
    val current = lifecycle.currentTestCaseOrStep
    if (current.isEmpty) return
    if (current == lifecycle.currentTestCase) {
      Allure.step(name, Allure.ThrowableContextRunnable { action() })
    }
    else action()
  }

  fun attachText(name: String, value: String) {
    attach(name, value, MimeType.TEXT)
  }

  fun attach(name: String, value: Any, type: MimeType) {
    val bytes = if (value is ByteArray) value
    else Objects.toString(value)
      .toByteArray(StandardCharsets.UTF_8)
    Allure.getLifecycle().addAttachment(name, type.value, type.ext, bytes)
  }

  /**
   * Iterates over the files in the given directory and attaches them to the Allure report.
   *
   * @param dir The directory containing the files to be attached.
   */
  @OptIn(ExperimentalPathApi::class)
  fun addAttachmentsFromDir(dir: Path, filter: (Path) -> Boolean = { true }) {
    computeWithSpan("Attach files to Allure report"){ span ->
      span.setAttribute("dir", dir.toString())
      dir.walk()
        .filter(filter)
        .forEach { file -> attachFileOrLogError(file.parent.name + "/" + file.name, file) }
    }
  }

  private fun attachFileOrLogError(name: String, file: Path) {
    try {
      attachFile(name, file)
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      logError("Fail to attach file: ${file}", e)
    }
  }
}
