package com.intellij.python.pyproject.model.api

import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.python.pyproject.model.internal.getPyProjectTomlFileImpl
import com.intellij.python.pyproject.model.internal.isPyProjectTomlBasedImpl
import com.intellij.python.pyproject.model.internal.workspaceBridge.PyProjectTomlDependencyTracker
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.writeAndNotifyModelRebuilt
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.pyProject
import org.jetbrains.annotations.ApiStatus


/** Whether this project comes from a `pyproject.toml`. */
val PyProject.isPyProjectTomlBased: Boolean get() = isPyProjectTomlBasedImpl

/**
 * Returns the `pyproject.toml` [VirtualFile] of this project, or `null` if the project is not pyproject-based or the
 * file is not in the VFS.
 *
 * Acquires a read action internally to guarantee the returned [VirtualFile] is valid
 * (see [VirtualFile.findChild]). Callers do not need to wrap the call in a read action.
 */
suspend fun PyProject.getPyProjectTomlFile(): VirtualFile? = getPyProjectTomlFileImpl()

/** [PyProject.isPyProjectTomlBased] of the project of this module. `false` for a module that is no Python project. */
@Deprecated("Module is deprecated API, use PyProject.isPyProjectTomlBased")
val Module.isPyProjectTomlBased: Boolean get() = pyProject?.isPyProjectTomlBased == true

/** [PyProject.getPyProjectTomlFile] of the project of this module. `null` for a module that is no Python project. */
@Deprecated("Module is deprecated API, use PyProject.getPyProjectTomlFile")
suspend fun Module.getPyProjectTomlFile(): VirtualFile? = pyProject?.getPyProjectTomlFile()

/**
 * Removes every `pyproject.toml`-generated Python module from the workspace. Source roots and
 * excluded folders of each removed module are relocated to the deepest containing non-pyproject
 * module, so folder marks (Sources, Resources, Excluded, …) survive under the filesystem parent.
 *
 * Call when the user turns off auto-configuration from `pyproject.toml` so the workspace reverts
 * to the user's manual module structure without losing per-folder settings.
 *
 * Then it tells the listeners that the model is rebuilt, so the SDK configurator configures the remaining modules.
 */
suspend fun cleanupPyProjectBasedModules(project: Project) {
  writeAndNotifyModelRebuilt(project) { PyProjectGraphService.getInstance(project).host.cleanup() }
}

/**
 * Changes when a `pyproject.toml` of [project] declares other dependencies. The model records them and writes no module
 * dependency by default, so no root changes. A cache that reads the dependencies, such as a resolve cache, depends on
 * this tracker.
 */
@ApiStatus.Internal
fun pyProjectTomlDependencyTracker(project: Project): ModificationTracker = PyProjectTomlDependencyTracker.getInstance(project)
