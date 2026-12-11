// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2.venv

import com.intellij.openapi.application.EDT
import com.intellij.openapi.observable.properties.ObservableMutableProperty
import com.intellij.openapi.observable.properties.ObservableProperty
import com.intellij.openapi.observable.util.isNotNull
import com.intellij.openapi.ui.validation.DialogValidationRequestor
import com.intellij.platform.util.progress.withProgressText
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.ui.components.ActionLink
import com.intellij.ui.dsl.builder.Align
import com.intellij.ui.dsl.builder.Panel
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.components.validationTooltip
import com.jetbrains.python.PyBundle.message
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.newProject.collector.InterpreterStatisticsInfo
import com.jetbrains.python.newProjectWizard.collector.PythonNewProjectWizardCollector
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.add.v2.PythonInterpreterComboBox
import com.jetbrains.python.sdk.add.v2.PythonInterpreterCreationTargets
import com.jetbrains.python.sdk.add.v2.PythonInterpreterSelectionMethod
import com.jetbrains.python.sdk.add.v2.PythonMutableTargetAddInterpreterModel
import com.jetbrains.python.sdk.add.v2.PythonNewEnvironmentCreator
import com.jetbrains.python.sdk.add.v2.PythonSupportedEnvironmentManagers
import com.jetbrains.python.sdk.add.v2.ValidatedPath
import com.jetbrains.python.sdk.add.v2.ValidatedPathField
import com.jetbrains.python.sdk.add.v2.VenvAlreadyExistsError
import com.jetbrains.python.sdk.add.v2.advancedSettings
import com.jetbrains.python.sdk.add.v2.errorOrNull
import com.jetbrains.python.sdk.add.v2.pathHolder
import com.jetbrains.python.sdk.add.v2.pythonInterpreterComboBox
import com.jetbrains.python.sdk.add.v2.toStatisticsField
import com.jetbrains.python.sdk.add.v2.validatablePathField
import com.jetbrains.python.statistics.InterpreterCreationMode
import com.jetbrains.python.statistics.InterpreterType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.plus

class EnvironmentCreatorVenv<P : PathHolder>(model: PythonMutableTargetAddInterpreterModel<P>) : PythonNewEnvironmentCreator<P>(model) {
  private lateinit var versionComboBox: PythonInterpreterComboBox<P>
  private lateinit var venvPathField: ValidatedPathField<Unit, P, ValidatedPath.Folder<P>>
  override val toolExecutable: ObservableProperty<ValidatedPath.Executable<P>?>? = null
  override val toolExecutablePersister: suspend (P) -> Unit = { }

  private val venvAlreadyExistsError = propertyGraph.property<VenvAlreadyExistsError<P>?>(null)
  private val venvAlreadyExistsErrorMessage: ObservableMutableProperty<String> = propertyGraph.property("")

  private var locationModified = false

  init {
    propertyGraph.dependsOn(venvAlreadyExistsError, model.venvViewModel.backProperty, deleteWhenChildModified = false) {
      @Suppress("UNCHECKED_CAST") // TODO: Express it in the type-safe manner
      model.venvViewModel.backProperty.get()?.errorOrNull as? VenvAlreadyExistsError<P>
    }
    propertyGraph.dependsOn(venvAlreadyExistsErrorMessage, venvAlreadyExistsError, deleteWhenChildModified = false) {
      venvAlreadyExistsError.get()?.message ?: ""
    }
  }


  override fun setupUI(panel: Panel, validationRequestor: DialogValidationRequestor) {
    val secondFixLink = ActionLink(message("sdk.create.custom.venv.select.existing.link")) {
      PythonNewProjectWizardCollector.logExistingVenvFixUsed()
      val venvAlreadyExistsError = venvAlreadyExistsError.get()

      venvAlreadyExistsError?.let { error ->
        val interpreter = error.detectedSelectableInterpreter
        model.state.selectedInterpreter.set(interpreter)
        model.navigator.navigateTo(
          newMethod = PythonInterpreterSelectionMethod.SELECT_EXISTING,
          newManager = PythonSupportedEnvironmentManagers.PYTHON
        )
      }
    }

    with(panel) {
      versionComboBox = pythonInterpreterComboBox(
        model.fileSystem,
        title = message("sdk.create.custom.base.python"),
        selectedSdkProperty = model.state.baseInterpreter,
        validationRequestor = validationRequestor,
        onPathSelected = model::addManuallyAddedSystemPython,
        // venv creation requires Python 3.8+; older bases stay selectable but are flagged invalid.
        additionalValidation = { venvBaseVersionError(it) },
      )


      venvPathField = validatablePathField(
        fileSystem = model.fileSystem,
        pathValidator = model.venvViewModel.venvValidator,
        validationRequestor = validationRequestor,
        labelText = message("sdk.create.custom.location"),
        missingExecutableText = null,
        isFileSelectionMode = false,
      )


      row("") {
        validationTooltip(venvAlreadyExistsErrorMessage, secondFixLink)
          .align(Align.FILL)
      }.visibleIf(venvAlreadyExistsError.isNotNull())

      // The options that most users never change stay collapsed, so the page shows only the base Python and the location.
      advancedSettings {
        row(message("sdk.create.custom.venv.prompt")) {
          textField()
            .bindText(model.venvViewModel.prompt)
            .comment(message("sdk.create.custom.venv.prompt.comment"))
            .align(Align.FILL)
        }

        row("") {
          checkBox(message("sdk.create.custom.inherit.packages"))
            .bindSelected(model.venvViewModel.inheritSitePackages)
        }
      }
    }
  }

  override fun onShown(scope: CoroutineScope) {
    versionComboBox.initialize(scope, model.baseInterpreters)
    venvPathField.initialize(scope)


    model.projectPathFlows.projectPathWithDefault.onEach {
      if (locationModified) return@onEach

      model.venvViewModel.venvValidator.autodetectFolder()
    }.launchIn(scope + Dispatchers.EDT)
  }

  override suspend fun getOrCreateSdk(moduleOrProject: ModuleOrProject): PyResult<PythonInterpreter> {
    val venv = model.venvViewModel.backProperty.get()?.pathHolder?.getOr { return it }
               ?: return PyResult.localizedError(message("no.venv.path.specified"))
    return withProgressText(message("python.sdk.progress.virtualenv.creating")) {
      model.setupVirtualenv(venv, moduleOrProject)
    }
  }

  override fun createStatisticsInfo(target: PythonInterpreterCreationTargets): InterpreterStatisticsInfo {
    return InterpreterStatisticsInfo(
      type = InterpreterType.VIRTUALENV,
      target = target.toStatisticsField(),
      globalSitePackage = model.venvViewModel.inheritSitePackages.get(),
      makeAvailableToAllProjects = false,
      previouslyConfigured = false,
      isWSLContext = false, // todo fix for wsl
      creationMode = InterpreterCreationMode.CUSTOM
    )
  }
}
