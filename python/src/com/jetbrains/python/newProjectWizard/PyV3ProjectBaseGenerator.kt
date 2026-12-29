// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.newProjectWizard

import com.intellij.facet.ui.FacetConfigurationQuickFix
import com.intellij.facet.ui.ValidationResult
import com.intellij.ide.welcomeScreen.WelcomeUtils
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.DirectoryProjectGenerator
import com.intellij.platform.ProjectGeneratorPeer
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.ide.progress.ModalTaskOwner
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.python.pyproject.model.internal.startPyProjectModelSyncIfNeeded
import com.intellij.python.sdk.backend.getPythonInfo
import com.intellij.python.sdk.backend.getSdkAPI
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.jetbrains.python.DEFAULT_EEL_FOR_NEW_PROJECTS
import com.jetbrains.python.PyBundle
import com.jetbrains.python.Result
import com.jetbrains.python.TraceContext
import com.jetbrains.python.errorProcessing.emit
import com.jetbrains.python.newProjectWizard.collector.PyProjectTypeGenerator
import com.jetbrains.python.newProjectWizard.collector.PythonNewProjectWizardCollector.logPythonNewProjectGenerated
import com.jetbrains.python.newProjectWizard.impl.PyV3GeneratorPeer
import com.jetbrains.python.newProjectWizard.impl.PyV3UIServicesProd
import com.jetbrains.python.newProjectWizard.projectPath.ProjectPathFlows.Companion.validatePath
import com.jetbrains.python.onFailure
import com.jetbrains.python.sdk.refreshPaths
import com.jetbrains.python.statistics.version
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import javax.swing.JComponent
import kotlin.reflect.jvm.jvmName

/**
 * Extend this class to register a new project generator.
 * To test this class, see [setUiServices]
 *
 * @property [typeSpecificSettings] are settings defaults.
 * @property [typeSpecificUI] is a UI to display these settings and bind then using Kotlin DSL UI
 * @property [allowedInterpreterTypes] limits a list of allowed interpreters (all interpreters are allowed by default)
 * @property [newProjectName] is a default name of the new project ([getName]Project is default)
 * @property [supportsNotEmptyModuleStructure] is supports Python module structure creation (/src, /test, pyproject.toml, etc.)
 * during SDK creation using project management tools (uv, hatch, poetry).
 * Some generators might not support the existing structure and can only work with empty directories.
 */
abstract class PyV3ProjectBaseGenerator<TYPE_SPECIFIC_SETTINGS : PyV3ProjectTypeSpecificSettings>(
  private val typeSpecificSettings: TYPE_SPECIFIC_SETTINGS,
  private val typeSpecificUI: PyV3ProjectTypeSpecificUI<TYPE_SPECIFIC_SETTINGS>?,
  private val _newProjectName: @NlsSafe String? = null,
  private val supportsNotEmptyModuleStructure: Boolean = false,
) : DirectoryProjectGenerator<PyV3BaseProjectSettings>, PyProjectTypeGenerator {
  private companion object {
    val log = fileLogger()
  }

  /**
   * The peer of the last [createPeer] call. This generator is a singleton, but each dialog gets its own peer.
   */
  private var generatorPeer: PyV3GeneratorPeer<TYPE_SPECIFIC_SETTINGS>? = null

  private val baseSettings = PyV3BaseProjectSettings()
  private var uiServices: PyV3UIServices = PyV3UIServicesProd
  val newProjectName: @NlsSafe String get() = _newProjectName ?: "${name.replace(" ", "")}Project"

  override val projectTypeForStatistics: @NlsSafe String = this::class.jvmName

  /**
   * Run this method as before any other to substitute services with mock for tests
   */
  @TestOnly
  fun setUiServices(uiServices: PyV3UIServices) {
    this.uiServices = uiServices
  }


  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  override fun generateProject(project: Project, baseDir: VirtualFile, settings: PyV3BaseProjectSettings, module: Module) {
    val coroutineScope = project.service<MyService>().coroutineScope
    coroutineScope.launch(TraceContext(PyBundle.message("trace.context.new.project.wizard"), coroutineScope)) {
      generateProjectAndStartAutoImport(settings, module, baseDir)
    }
  }

  @VisibleForTesting
  internal suspend fun generateProjectAndStartAutoImport(
    settings: PyV3BaseProjectSettings,
    module: Module,
    baseDir: VirtualFile,
  ) {
    generateProjectImpl(settings, module, baseDir)
    log.info("Import started by project generator")
    startPyProjectModelSyncIfNeeded(module.project, "PyV3 generation")
  }

  private suspend fun generateProjectImpl(
    settings: PyV3BaseProjectSettings,
    module: Module,
    baseDir: VirtualFile,
  ) {
    val project = module.project
    val (interpreter, interpreterStatistics) = settings.generateAndGetSdk(module, baseDir, supportsNotEmptyModuleStructure).getOr {
      withContext(Dispatchers.EDT) {
        uiServices.errorSink.emit(it.error, project)
      }
      return // Since we failed to generate a project, we do not need to go any further
    }

    edtWriteAction {
      baseDir.refresh(false, true)
    }

    val pythonInfo = interpreter.getPythonInfo().getOr {
      withContext(Dispatchers.EDT) {
        uiServices.errorSink.emit(it.error, project)
      }
      return // Since we failed to generate a project, we do not need to go any further
    }

    logPythonNewProjectGenerated(interpreterStatistics,
                                 pythonInfo.languageLevel,
                                 this@PyV3ProjectBaseGenerator,
                                 emptyList())

    // The project view must be expanded (PY-75909), but it can't be unless it contains some files.
    // Either base settings (which create venv) might generate some or type-specific settings (like Django) may.
    // So we expand it right after SDK generation, but if there are no files yet, we do it again after project generation
    uiServices.expandProjectTreeView(project)
    withBackgroundProgress(project, PyBundle.message("python.project.model.progress.title.generating"), cancellable = true) {
      typeSpecificSettings.generateProject(module, baseDir, interpreter.getSdkAPI()).onFailure {
        uiServices.errorSink.emit(it, project)
      }
      refreshPaths(project, interpreter.getSdkAPI())
    }
    uiServices.expandProjectTreeView(project)
  }


  override fun createPeer(): ProjectGeneratorPeer<PyV3BaseProjectSettings> =
    PyV3GeneratorPeer(baseSettings,
                      typeSpecificUI?.let { Pair(it, typeSpecificSettings) },
                      uiServices,
                      DEFAULT_EEL_FOR_NEW_PROJECTS).also { generatorPeer = it }

  override fun validate(baseDirPath: String): ValidationResult {
    val peer = generatorPeer
    return when (val pathOrError = validatePath(baseDirPath, (peer?.eel ?: DEFAULT_EEL_FOR_NEW_PROJECTS).descriptor)) {
      is Result.Success -> {
        // The platform creates no module in the Home project, and a new project there replaces its settings.
        if (WelcomeUtils.isWelcomeProjectHome(pathOrError.result)) ValidationResult(PyBundle.message("new.project.location.is.home"))
        else ValidationResult.OK
      }
      is Result.Failure -> {
        val quickFix = if (peer != null) {
          pathOrError.error.wrongEelDescriptor?.let {
            ChangeEelFix(it) { newEelApi ->
              withContext(Dispatchers.UI) {
                peer.showUIForEel(newEelApi)
              }
            }
          }
        }
        else null
        ValidationResult(pathOrError.error.message, quickFix)
      }
    }
  }


  @Service(Service.Level.PROJECT)
  private class MyService(val coroutineScope: CoroutineScope)
}

/**
 * "Click here to switch from Local to WSL" button for example.
 */
private class ChangeEelFix(private val newEel: EelDescriptor, private val onEelChaned: suspend (EelApi) -> Unit) :
  FacetConfigurationQuickFix(PyBundle.message("new.project.switch.eel", newEel.name)) {
  @RequiresEdt
  override fun run(place: JComponent?) {
    runWithModalProgressBlocking(ModalTaskOwner.guess(), PyBundle.message("new.project.switch.eel", newEel.name)) {
      onEelChaned(newEel.toEelApi())
    }
  }
}
