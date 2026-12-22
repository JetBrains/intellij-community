// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.configuration.interpreter

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.jetbrains.python.configuration.interpreter.PyModuleDependenciesPresenter.DependencyId
import com.jetbrains.python.configuration.interpreter.PyModuleDependenciesPresenter.OrderEntrySlot
import com.intellij.python.pyproject.model.usePyprojectToml
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.dependencies

/**
 * Workspace-model port for [PyModuleDependenciesPane]. Encapsulates every `ModifiableRootModel` /
 * `ModuleOrderEntry` access so the pane stays Module-free and the port is swappable in tests.
 */
internal interface PyModuleDependenciesModel {
  /** Dependency ids currently stored on the subject module. Read from live workspace model. */
  fun liveDependencies(): Set<DependencyId>

  /** Rendered candidate ids in display order (alphabetical, case-insensitive). */
  val candidates: List<DependencyId>

  /** Baseline against which [isModified] decides whether the user changed anything. */
  val initialDependencies: Set<DependencyId>

  /** `true` while the user may change the checked set. */
  val isEditable: Boolean

  fun isModified(uiChecked: Set<DependencyId>): Boolean

  /** Apply [uiChecked] to the live workspace model, then update the baseline. Returns true on mutation. */
  fun apply(uiChecked: Set<DependencyId>): Boolean

  /** Re-read live deps into the baseline (for a UI reset). */
  fun syncBaselineFromWorkspace()
}

/**
 * Production port backed by `ModuleRootModificationUtil` on the subject [PyProject]'s module. A project without a module
 * shows the dependencies of the Python project model, and the user cannot change them.
 */
internal class PyModuleDependenciesModelImpl(
  private val subject: PyProject,
  candidatePyProjects: List<PyProject>,
) : PyModuleDependenciesModel {

  private val module: Module? = subject.platformModule
  private val project = subject.project
  private val candidatesById: Map<DependencyId, PyProject> = candidatePyProjects.associateBy { DependencyId(it.name) }

  private val presenter: PyModuleDependenciesPresenter<PyProject> = PyModuleDependenciesPresenter(
    candidates = candidatesById,
    initialDependencies = liveDependencies(),
    isEditableProvider = { module != null && !project.usePyprojectToml },
  )

  override val candidates: List<DependencyId> get() = presenter.candidates
  override val initialDependencies: Set<DependencyId> get() = presenter.initialDependencies
  override val isEditable: Boolean get() = presenter.isEditable

  /**
   * The candidates that the module of the subject depends on. A module dependency that is no candidate, such as a
   * module of another language, is no project link: the pane does not show it, so an apply must not remove it.
   */
  override fun liveDependencies(): Set<DependencyId> {
    val names = module?.let { ModuleRootManager.getInstance(it).dependencies.map { dependency -> dependency.name } }
                ?: subject.dependencies.map { it.name }
    return names.mapTo(HashSet(), ::DependencyId).apply { retainAll(candidatesById.keys) }
  }

  override fun isModified(uiChecked: Set<DependencyId>): Boolean = presenter.isModified(uiChecked)

  override fun apply(uiChecked: Set<DependencyId>): Boolean {
    val module = module ?: return false
    if (!presenter.isEditable) return false
    var mutated = false
    ModuleRootModificationUtil.updateModel(module) { model ->
      mutated = presenter.apply(
        uiChecked = uiChecked,
        entries = model.orderEntries.toList(),
        classify = { entry ->
          if (entry is ModuleOrderEntry) OrderEntrySlot.ModuleDependency(entry.moduleName)
          else OrderEntrySlot.NonModule
        },
        removeEntry = model::removeOrderEntry,
        addModule = { pyProject -> pyProject.platformModule?.let(model::addModuleOrderEntry) },
      )
    }
    presenter.markApplied(uiChecked)
    return mutated
  }

  override fun syncBaselineFromWorkspace() {
    presenter.markApplied(liveDependencies())
  }
}
