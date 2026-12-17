// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2.poetry

import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.observable.properties.ObservableMutableProperty
import com.intellij.openapi.observable.properties.PropertyGraph
import com.intellij.python.community.impl.poetry.backend.PoetryPyTool
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.jetbrains.python.newProjectWizard.projectPath.ProjectPathFlows
import com.jetbrains.python.orLogException
import com.jetbrains.python.poetry.POETRY_LOCK
import com.jetbrains.python.sdk.add.v2.FileSystem
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.add.v2.ProjectToolListing
import com.jetbrains.python.sdk.add.v2.PythonToolViewModel
import com.jetbrains.python.sdk.add.v2.ToolValidator
import com.jetbrains.python.sdk.add.v2.ValidatedPath
import com.jetbrains.python.sdk.add.v2.pathHolder
import com.jetbrains.python.sdk.add.v2.successOrNull
import com.jetbrains.python.sdk.poetry.detectPoetryEnvironments
import kotlin.io.path.exists
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class PoetryViewModel<P : PathHolder>(
  private val fileSystem: FileSystem<P>,
  propertyGraph: PropertyGraph,
  private val projectPathFlows: ProjectPathFlows<*>,
) : PythonToolViewModel {
  val poetryExecutable: ObservableMutableProperty<ValidatedPath.Executable<P>?> = propertyGraph.property(null)

  val toolValidator: ToolValidator<P> = ToolValidator(
    fileSystem = fileSystem,
    tool = PoetryPyTool.getInstance(),
    backProperty = poetryExecutable,
    propertyGraph = propertyGraph,
  )

  /**
   * The Python binaries of the environments that poetry lists for a project folder. A poetry that the dialog did not find
   * lists none, and a folder without a `pyproject.toml` and a `poetry.lock` runs no poetry. The page of poetry shows them,
   * and Select existing gives them to poetry.
   */
  val environments: ProjectToolListing<List<P>> = ProjectToolListing { projectPath ->
    val executable = poetryExecutable.get()
    if (executable != null && executable.successOrNull == null) return@ProjectToolListing emptyList()
    if (listOf(PY_PROJECT_TOML, POETRY_LOCK.value).none { projectPath.resolve(it).exists() }) return@ProjectToolListing emptyList()
    // A failure gives an empty list and goes to the log, as neither the page nor Select existing has a place for it.
    detectPoetryEnvironments(projectPath, fileSystem, executable?.pathHolder?.successOrNull).orLogException(LOG).orEmpty()
  }

  override fun initialize(scope: CoroutineScope) {
    environments.initialize(scope)
    toolValidator.initialize(scope)
    var detected = false
    poetryExecutable.afterChange { executable ->
      // The first detection keeps a listing that runs already. A later change, such as a poetry that the user picks, lists again.
      if (detected) environments.reset()
      detected = true
      if (executable?.successOrNull == null) return@afterChange
      scope.launch { environments.of(projectPathFlows.projectPathWithDefault.first()) }
    }
  }
}

private val LOG = fileLogger()
