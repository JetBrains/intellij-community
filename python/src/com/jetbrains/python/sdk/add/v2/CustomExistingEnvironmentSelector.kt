// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2

import com.intellij.openapi.application.EDT
import com.intellij.openapi.module.Module
import com.intellij.openapi.observable.properties.ObservableMutableProperty
import com.intellij.openapi.ui.validation.DialogValidationRequestor
import com.intellij.openapi.ui.validation.WHEN_PROPERTY_CHANGED
import com.intellij.openapi.ui.validation.and
import com.intellij.python.pytools.backend.Version
import com.intellij.ui.dsl.builder.Panel
import com.jetbrains.python.PyBundle.message
import com.jetbrains.python.newProject.collector.InterpreterStatisticsInfo
import com.jetbrains.python.statistics.InterpreterCreationMode
import com.jetbrains.python.statistics.InterpreterType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path

internal abstract class CustomExistingEnvironmentSelector<P : PathHolder>(
  private val name: String,
  model: PythonMutableTargetAddInterpreterModel<P>,
  private val module: Module?,
) : PythonExistingEnvironmentConfigurator<P>(model) {

  private lateinit var comboBox: PythonInterpreterComboBox<P>
  private lateinit var executablePath: ValidatedPathField<Version, P, ValidatedPath.Executable<P>>

  // Persist the tool path only when the user explicitly browsed/typed it, never an autodetected fill.
  override val persistToolExecutableOnSetup: Boolean
    get() = this::executablePath.isInitialized && executablePath.isUserEdited

  private val existingEnvironments: MutableStateFlow<List<PythonSelectableInterpreter<P>>?> = MutableStateFlow(null)
  protected val selectedEnv: ObservableMutableProperty<PythonSelectableInterpreter<P>?> = propertyGraph.property(null)

  override fun setupUI(panel: Panel, validationRequestor: DialogValidationRequestor) {
    with(panel) {
      val missingExecutableText = if (model.fileSystem.toolPathCanBePersisted) {
        message("sdk.create.custom.venv.missing.text", name)
      }
      else {
        message("sdk.create.custom.tool.not.detected", name)
      }
      executablePath = validatablePathField(
        fileSystem = model.fileSystem,
        pathValidator = toolState,
        validationRequestor = validationRequestor,
        labelText = message("sdk.create.custom.venv.executable.path", name),
        missingExecutableText = missingExecutableText,
        canBeEdited = model.fileSystem.toolPathCanBePersisted,
      )

      comboBox = pythonInterpreterComboBox(
        model.fileSystem,
        title = message("sdk.create.custom.existing.env.title"),
        selectedSdkProperty = selectedEnv,
        validationRequestor = validationRequestor and WHEN_PROPERTY_CHANGED(toolState.isValidationSuccessful),
        onPathSelected = model::addManuallyAddedPythonNotNecessarilySystem,
      ) {
        visibleIf(toolState.isValidationSuccessful)
      }
    }
  }

  override fun onShown(scope: CoroutineScope) {
    scope.launch(Dispatchers.IO) {
      try {
        val basePath = model.getBasePath(module)
        comboBox.browseStartDir = basePath
        val environments = detectEnvironments(basePath)

        withContext(Dispatchers.EDT) {
          existingEnvironments.value = environments
        }
      }
      finally {
        // A failed detection must not leave the list in the loading state: the user then cannot browse for an environment.
        existingEnvironments.compareAndSet(null, emptyList())
      }
    }

    executablePath.initialize(scope)
    comboBox.initialize(scope = scope, flow = combine(existingEnvironments, model.manuallyAddedInterpreters) { detected, manual ->
      detected ?: return@combine null
      detected + manual
    }.mapDistinctSortedForExistingEnvironment(module))
  }

  override fun createStatisticsInfo(target: PythonInterpreterCreationTargets): InterpreterStatisticsInfo {
    return InterpreterStatisticsInfo(type = interpreterType,
                                     target = target.toStatisticsField(),
                                     globalSitePackage = false,
                                     makeAvailableToAllProjects = false,
                                     previouslyConfigured = true,
                                     isWSLContext = false,
                                     creationMode = InterpreterCreationMode.CUSTOM)
  }

  internal abstract val toolState: PathValidator<Version, P, ValidatedPath.Executable<P>>
  internal abstract val interpreterType: InterpreterType
  internal abstract suspend fun detectEnvironments(modulePath: Path): List<DetectedSelectableInterpreter<P>>
}