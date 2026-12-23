// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.uv.backend

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelPlatform
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.ExecOptions
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.execGetStdout
import com.intellij.python.community.execService.execGetStdoutInShell
import com.intellij.python.pytools.backend.GenericPyToolManagerProvider
import com.intellij.python.pytools.backend.PyExecutableCache
import com.intellij.python.pytools.backend.PyToolManager
import com.intellij.python.pytools.backend.PyToolSupport
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.PyError
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.sdk.add.v2.toFileSystem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.Nls
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

/** How the user wants the IDE to install uv. */
internal enum class UvInstallMethod {
  /** The installer script of uv, which the target machine downloads from `astral.sh`. */
  INSTALLER,

  /** The pip backend, which installs uv as a Python package. */
  PIP,
}

/** The questions that [UvPyToolManager] asks the user before and after the installer script. */
internal interface UvInstallQuestions {
  /**
   * The method that the user chooses for an install on [machine], or `null` for a cancel. Without [pipAvailable],
   * only the installer script is an option.
   */
  suspend fun chooseMethod(machine: @Nls String, pipAvailable: Boolean): UvInstallMethod?

  /** Whether the user wants pip after the installer script failed on [machine] with [error]. */
  suspend fun pipAfterFailure(machine: @Nls String, error: PyError): Boolean
}

/**
 * Installs uv in the way that the user chooses: with the installer script of uv, or with pip. The script writes a
 * receipt, so `uv self update` works later, and [UvToolManagerProvider] owns uv and upgrades it. The script runs code
 * that the target machine downloads, so the IDE asks first. After a failure of the script, the IDE offers pip.
 *
 * [fallback] is the pip route. An upgrade and the support check also go to [fallback]: they do not depend on how uv
 * came to the machine.
 */
internal class UvPyToolManager(
  private val fallback: PyToolManager,
  private val questions: UvInstallQuestions = UvInstallDialogs,
  private val pipAvailable: suspend (EelApi) -> Boolean = { GenericPyToolManagerProvider.managersFor(it).isNotEmpty() },
  private val runInstaller: suspend (EelApi) -> PyResult<String> = ::runUvInstaller,
) : PyToolManager {
  override suspend fun install(eel: EelApi): PyResult<Path> {
    val machine = eel.toFileSystem().userReadableName
    val pip = pipAvailable(eel)
    when (questions.chooseMethod(machine, pip)) {
      null -> return PyResult.localizedError(PyUvBundle.message("uv.installer.canceled"))
      UvInstallMethod.PIP -> return fallback.install(eel)
      UvInstallMethod.INSTALLER -> Unit
    }
    val error = when (val installed = runInstaller(eel)) {
      is Result.Success -> return resolveInstalledUv(eel)
      is Result.Failure -> installed.error
    }
    LOG.warn("The installer script of uv failed on $machine: ${error.message}")
    if (pip && questions.pipAfterFailure(machine, error)) return fallback.install(eel)
    return Result.failure(error)
  }

  override suspend fun upgrade(eel: EelApi): PyResult<Path> = fallback.upgrade(eel)

  override suspend fun support(eelDescriptor: EelDescriptor): PyToolSupport = fallback.support(eelDescriptor)
}

/**
 * The questions as modal dialogs. The dialogs show only Swing components, so they use [ModalityState.any]. An install
 * can start under the modal Settings dialog or under a modal progress, and the question must show above them.
 */
private object UvInstallDialogs : UvInstallQuestions {
  override suspend fun chooseMethod(machine: @Nls String, pipAvailable: Boolean): UvInstallMethod? {
    val installer = PyUvBundle.message("uv.installer.choice.installer")
    val pip = PyUvBundle.message("uv.installer.choice.pip")
    val buttons = if (pipAvailable) arrayOf(installer, pip, Messages.getCancelButton()) else arrayOf(installer, Messages.getCancelButton())
    val message = if (pipAvailable) PyUvBundle.message("uv.installer.choice.message", machine)
    else PyUvBundle.message("uv.installer.choice.message.no.pip", machine)
    val chosen = withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      MessageDialogBuilder.Message(PyUvBundle.message("uv.installer.choice.title"), message)
        .buttons(*buttons)
        .defaultButton(installer)
        .focusedButton(installer)
        .icon(Messages.getQuestionIcon())
        .show()
    }
    return when (chosen) {
      installer -> UvInstallMethod.INSTALLER
      pip -> UvInstallMethod.PIP
      else -> null
    }
  }

  override suspend fun pipAfterFailure(machine: @Nls String, error: PyError): Boolean =
    withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
      MessageDialogBuilder.yesNo(PyUvBundle.message("uv.installer.failed.title"),
                                 PyUvBundle.message("uv.installer.failed.message", machine, error.message))
        .yesText(PyUvBundle.message("uv.installer.choice.pip"))
        .noText(Messages.getCancelButton())
        .asWarning()
        .guessWindowAndAsk()
    }
}

/**
 * Runs the installer script of uv on [eel]: `install.ps1` in PowerShell on Windows, else `install.sh` in the shell.
 * The script puts uv in a folder of the user, such as `~/.local/bin`, and adds that folder to the PATH of the user.
 */
private suspend fun runUvInstaller(eel: EelApi): PyResult<String> {
  val options = ExecOptions(processDescription = PyUvBundle.message("uv.installer.progress"), timeout = 10.minutes)
  return if (eel.platform is EelPlatform.Windows) {
    ExecService().execGetStdout(eel, "powershell", Args("-NoProfile", "-NonInteractive", "-ExecutionPolicy", "ByPass", "-Command", WINDOWS_COMMAND), options)
  }
  else {
    ExecService().execGetStdoutInShell(eel, POSIX_COMMAND, options = options)
  }
}

/** The uv that the installer script put on [eel], found in the folders that the detection of uv searches. */
private suspend fun resolveInstalledUv(eel: EelApi): PyResult<Path> {
  val cache = PyExecutableCache.getInstance()
  val uv = UvPyTool.getInstance()
  cache.invalidate(eel.descriptor, uv)
  return cache.get(eel.descriptor, uv)?.let { PyResult.success(it) }
         ?: PyResult.localizedError(PyUvBundle.message("uv.installer.not.detected"))
}

/**
 * Downloads `install.sh` with curl, else with wget, and runs it. The script goes to a variable first. A failed
 * download in a pipe gives `sh` an empty script, and `sh` then exits with 0.
 */
private const val POSIX_COMMAND: String =
  "script=\$(curl -fLsS https://astral.sh/uv/install.sh || wget -qO- https://astral.sh/uv/install.sh) && printf '%s\\n' \"\$script\" | sh"

/** Downloads `install.ps1` and runs it. An error stops the command, and PowerShell then exits with 1. */
private const val WINDOWS_COMMAND: String = "\$ErrorActionPreference = 'Stop'; irm https://astral.sh/uv/install.ps1 | iex"

private val LOG = fileLogger()
