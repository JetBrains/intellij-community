package com.intellij.ide.starter.report

import com.intellij.ide.starter.telemetry.computeWithSpan
import com.intellij.openapi.diagnostic.logger
import com.intellij.tools.ide.util.common.logError
import io.qameta.allure.Allure
import io.qameta.allure.model.Status
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.Objects
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.extension
import kotlin.io.path.name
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
        .forEach { file ->
          kotlin.runCatching {
            val name = file.parent.name + "/" + file.name
            attachFile(name, file)
          }.onFailure {
            logError("Fail to attach file: ${file}", it)
          }
        }
    }
  }
}