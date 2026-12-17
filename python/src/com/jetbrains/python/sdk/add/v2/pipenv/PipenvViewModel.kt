// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2.pipenv

import com.intellij.openapi.observable.properties.ObservableMutableProperty
import com.intellij.openapi.observable.properties.PropertyGraph
import com.intellij.python.community.impl.pipenv.PipEnvPyTool
import com.jetbrains.python.newProjectWizard.projectPath.ProjectPathFlows
import com.jetbrains.python.sdk.add.v2.FileSystem
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.add.v2.ProjectToolListing
import com.jetbrains.python.sdk.add.v2.PythonToolViewModel
import com.jetbrains.python.sdk.add.v2.ToolValidator
import com.jetbrains.python.sdk.add.v2.ValidatedPath
import com.jetbrains.python.sdk.add.v2.successOrNull
import com.jetbrains.python.sdk.pipenv.pipenvEnvRootOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal class PipenvViewModel<P : PathHolder>(
  private val fileSystem: FileSystem<P>,
  propertyGraph: PropertyGraph,
  private val projectPathFlows: ProjectPathFlows<*>,
) : PythonToolViewModel {
  val pipenvExecutable: ObservableMutableProperty<ValidatedPath.Executable<P>?> = propertyGraph.property(null)

  val toolValidator: ToolValidator<P> = ToolValidator(
    fileSystem = fileSystem,
    tool = PipEnvPyTool.getInstance(),
    backProperty = pipenvExecutable,
    propertyGraph = propertyGraph,
  )

  /**
   * The root of the one environment that `pipenv --venv` names for a project folder, or `null`. A project without a
   * `Pipfile` runs no pipenv, and a pipenv that the dialog did not find names none. Select existing gives it to pipenv.
   */
  val environmentRoot: ProjectToolListing<P?> = ProjectToolListing { projectPath ->
    val executable = pipenvExecutable.get()
    if (executable != null && executable.successOrNull == null) null else pipenvEnvRootOf(fileSystem, projectPath)
  }

  override fun initialize(scope: CoroutineScope) {
    environmentRoot.initialize(scope)
    toolValidator.initialize(scope)
    var detected = false
    pipenvExecutable.afterChange { executable ->
      // The first detection keeps a listing that runs already. A later change, such as a pipenv that the user picks, lists again.
      if (detected) environmentRoot.reset()
      detected = true
      if (executable?.successOrNull == null) return@afterChange
      scope.launch { environmentRoot.of(projectPathFlows.projectPathWithDefault.first()) }
    }
  }
}
