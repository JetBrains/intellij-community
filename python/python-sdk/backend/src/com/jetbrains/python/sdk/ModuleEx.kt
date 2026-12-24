package com.jetbrains.python.sdk

import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.module.Module
import com.jetbrains.python.module.PyModuleService
import org.jetbrains.annotations.ApiStatus

/**
 * Writes the SDK of [interpreter] to this module as an older build reads it. This build never reads the value back: it reads the
 * interpreter library entry. The write only keeps the project usable in an older build. It tells
 * [PythonInterpreterListener] nothing: the model of the Python projects does that.
 *
 * `PyProject.setPythonInterpreter` calls it in the legacy flow.
 *
 * Must be called under [withSdkConfigurationLock] to prevent concurrent Module/SDK changes.
 */
@ApiStatus.Internal
fun Module.writePythonInterpreter(interpreter: PythonInterpreter?) {
  val newSdk = interpreter?.sdk
  thisLogger.info("Setting PythonSDK $newSdk to module $this")
  // The daemon restarts when the snapshot holds the new interpreter. See EvoPyProjectModel.
  ApplicationManager.getApplication().invokeAndWait {
    WriteAction.runAndWait<Throwable> {
      PyModuleService.getInstance(project).setPythonSdk(this, newSdk)
    }
  }
}

private val thisLogger = fileLogger()
