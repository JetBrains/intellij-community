// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.project

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.toEelApi
import com.jetbrains.python.PyInternalExecApi
import com.jetbrains.python.project.PyProject.Companion.asPyProject
import com.jetbrains.python.project.PyProject.Companion.getPyProjects
import com.jetbrains.python.project.impl.PyProjectService
import com.jetbrains.python.venvReader.Directory
import kotlinx.coroutines.flow.Flow
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

/**
 * One Python project: a directory with Python code, its roots, its dependencies and its interpreter.
 * Get it from a module or a project with [Module.asPyProject] or [Project.getPyProjects].
 * `null` means a module is either non-python or already disposed.
 *
 * The recommended approach is to get [PyProject] as fast, as possible, and build the whole logic on top of it.
 *
 * Two [PyProject]s are equal when they have the same [baseDir].
 *
 * Do not call the constructor: only the Python project model creates a [PyProject].
 */
class PyProject @PyInternalExecApi constructor(
  val baseDir: Directory,

  /** The IDE project that holds this Python project. */
  val project: Project,

  /** The name of this project, unique in [project]. */
  val name: @NlsSafe String,

  /**
   * The module of the platform that this project resides on, for code that needs its root model, such as its module
   * dependencies and libraries. `null` when the project has no module of the platform, as with the Python light host.
   * Do not check `isDisposed`: use [isValid].
   */
  @get:ApiStatus.Internal
  val platformModule: Module?,
) {

  /**
   * Do not use this field unless absolutely necessary. Use [project], [name], [baseDir] or [isValid].
   * It throws for a project without a module of the platform, see [platformModule].
   */
  @Deprecated("Module is deprecated API, do not use it.")
  val residesOnModule: Module
    get() = platformModule ?: throw IllegalStateException("The Python project $name at $baseDir has no module of the platform")

  /**
   * Whether this project is still a project of the Python project model. A project that the model removed is not
   * valid. A module of the platform that is disposed makes its project not valid.
   */
  @get:ApiStatus.Internal
  val isValid: Boolean get() = service.isValid(this)

  companion object {
    /**
     * `null` means module is non-python or disposed and must be ignored
     *
     * Waits for the synchronization with the JPS model. Do not call it under a modal progress or from a modal dialog,
     * see [pyProjects].
     */
    suspend fun Module.asPyProject(): PyProject? = service.getPyProject(this)

    /**
     * Waits for the synchronization with the JPS model. Do not call it under a modal progress or from a modal dialog,
     * see [pyProjects].
     */
    suspend fun Project.getPyProjects(): List<PyProject> = service.getPyProjects(this)


    private val service get() = ApplicationManager.getApplication().service<PyProjectService>()
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (javaClass != other?.javaClass) return false

    other as PyProject

    if (baseDir != other.baseDir) return false

    return true
  }

  override fun hashCode(): Int = baseDir.hashCode()
}

/**
 * The identity of a [PyProject] between reads of the model. Two reads give equal [PyProject]s only at the same base dir,
 * and a module that gets one more content root can get another base dir. So a project on a module of the platform
 * keeps its identity while the module lives. A module removed and added again gives another identity. A project
 * without a module keeps its identity at the same base dir.
 *
 * A key for a cache or a set that must outlive one read of the model.
 */
@ApiStatus.Internal
class PyProjectIdentity internal constructor(private val pyProject: PyProject) {
  private val key: Any = pyProject.platformModule ?: pyProject.baseDir

  /** Whether the project of this identity is still a project of the model, see [PyProject.isValid]. */
  val isValid: Boolean get() = pyProject.isValid

  override fun equals(other: Any?): Boolean = other is PyProjectIdentity && key == other.key

  override fun hashCode(): Int = key.hashCode()

  override fun toString(): String = "PyProjectIdentity(${pyProject.name} at ${pyProject.baseDir})"
}

/** The identity of this project, see [PyProjectIdentity]. */
@get:ApiStatus.Internal
val PyProject.identity: PyProjectIdentity get() = PyProjectIdentity(this)

/**
 * The [PyProject]s of this project as they are now. [PyProject.getPyProjects] waits for the synchronization with the
 * JPS model, and this property does not wait. While the project opens, the answer can come from the cache of the last
 * session.
 *
 * For a reader that reads again on each module change, so the synchronization corrects it, and that a modal progress
 * or a modal dialog can hold up: they hold the synchronization back.
 */
@get:ApiStatus.Internal
val Project.pyProjects: List<PyProject>
  get() = ApplicationManager.getApplication().service<PyProjectService>().getPyProjectsWithoutJpsSync(this)

/**
 * A value for the current [PyProject]s of this project, and one more for each change of them or of their modules. The
 * removal of a module is such a change, also of a module that is no Python project. Its value comes after the removal,
 * so the module is disposed then. Read the [PyProject]s again on each value.
 */
@ApiStatus.Internal
fun Project.pyProjectChanges(): Flow<Unit> =
  ApplicationManager.getApplication().service<PyProjectService>().pyProjectChanges(this)

/**
 * A value for the current set of [PyProject]s of this project, and one more for each change of the set: a project added
 * or removed, or one with other roots, dependencies, tools or interpreter. Read the [PyProject]s again on each value.
 *
 * Unlike [pyProjectChanges], a value comes before the interpreters of the projects are resolved. So a reader that the
 * resolution of the interpreters depends on, such as the interpreter registry, follows this flow.
 */
@ApiStatus.Internal
fun Project.pyProjectGraphChanges(): Flow<Unit> =
  ApplicationManager.getApplication().service<PyProjectService>().pyProjectGraphChanges(this)

/**
 * Whether this project is at the base dir of its IDE project. The main Python project makes the IDE project a Python
 * project. A project has one main Python project at most.
 */
@get:ApiStatus.Internal
val PyProject.isMain: Boolean
  get() = project.isBaseDir(baseDir)

/** Whether [dir] is the base dir of this project. The main [PyProject] is at it, see [PyProject.isMain]. */
@ApiStatus.Internal
fun Project.isBaseDir(dir: Directory): Boolean = basePath?.let { Path.of(it) } == dir

/**
 * This module as a [PyProject] at its content root, also when it is no Python project yet: [PyProject.asPyProject] is
 * `null` then. For a UI that sets the first interpreter of the module, such as the root module of GoLand. It writes
 * nothing: the module becomes a Python project when it gets an interpreter. `null` for a module without a content root.
 * It reads the current workspace model and does not wait for the JPS model, so a modal dialog can call it.
 */
@ApiStatus.Internal
fun Module.asPyProjectCandidate(): PyProject? =
  ApplicationManager.getApplication().service<PyProjectService>().getPyProjectCandidate(this)

/**
 * The [PyProject] of this module for a caller that sets up its interpreter: [PyProject.asPyProject], else the module as
 * a candidate, see [asPyProjectCandidate]. The interpreter that the caller sets makes the module a Python project, as
 * the module then names it, so a module of GoLand needs no Python facet. `null` for a module without a content root.
 *
 * Other code, such as the status bar or an inspection, uses [PyProject.asPyProject]: a module without an interpreter
 * is no Python project there.
 */
@ApiStatus.Internal
suspend fun Module.asPyProjectOrCandidate(): PyProject? = asPyProject() ?: asPyProjectCandidate()

/**
 * The machine this project lives on.
 */
@get:ApiStatus.Internal
val PyProject.eelDescriptor: EelDescriptor get() = project.getEelDescriptor()

@ApiStatus.Internal
suspend fun PyProject.getEel(): EelApi = eelDescriptor.toEelApi()

