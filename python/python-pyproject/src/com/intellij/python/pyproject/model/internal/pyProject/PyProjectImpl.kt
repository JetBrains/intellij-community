package com.intellij.python.pyproject.model.internal.pyProject

import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.ide.plugins.cl.PluginAwareClassLoader
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.storage.ImmutableEntityStorage
import com.intellij.python.pyproject.model.evolution.namesInterpreter
import com.intellij.python.pyproject.model.internal.workspaceBridge.pyProjectTomlEntity
import com.intellij.util.PlatformUtils
import com.intellij.workspaceModel.ide.legacyBridge.findModuleEntity
import com.intellij.workspaceModel.ide.toPath
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.isBaseDir
import com.jetbrains.python.sdk.internal.PYTHON_MODULE_ID
import java.nio.file.InvalidPathException
import java.nio.file.Path

private val log = fileLogger()

internal fun create(module: Module, snapshot: ImmutableEntityStorage): PyProject? {
  val moduleEntity = module.findModuleEntity(snapshot) ?: return null
  return baseDirOf(moduleEntity, module.project)?.let { PyProject(it, residesOnModule = module) }
}

/**
 * Whether [moduleEntity] is the main module of [project], at its base path, in a project where the Python technology is on.
 * Only a product with technologies, such as JetBrains Light, has such a project. There a folder with Python code needs no
 * `pyproject.toml` and no interpreter to be a Python project, so the automatic setup can give it the virtual environment of
 * the folder. The main module is the module of [PyProject.isMain].
 */
private fun isMainModuleWithPythonTechnology(moduleEntity: ModuleEntity, project: Project): Boolean =
  baseDirOfRoots(moduleEntity)?.let(project::isBaseDir) == true && isPythonTechnologyOn(project)

/** Whether the Python technology is on in [project]. A product without technologies, such as PyCharm, has no such project. */
private fun isPythonTechnologyOn(project: Project): Boolean {
  val filter = TechnologyFilter.getInstance()
  if (!filter.hasTechnologies()) return false
  val pythonModule = pythonModuleDescriptor ?: return false
  return filter.isApplicable(pythonModule, project)
}

/**
 * The descriptor of this content module. The Python technology gates it through its plugin, as every module of PythonCore.
 * `null` in a run from sources, where one class loader loads all plugins.
 */
private val pythonModuleDescriptor: PluginDescriptor? by lazy {
  (PyProjectServiceImpl::class.java.classLoader as? PluginAwareClassLoader)?.pluginDescriptor
}

/** [module] as a PyProject at its content root, also when it is no Python project yet, see [baseDirOfRoots]. */
internal fun createCandidate(module: Module, snapshot: ImmutableEntityStorage): PyProject? {
  val moduleEntity = module.findModuleEntity(snapshot) ?: return null
  return baseDirOfRoots(moduleEntity)?.let { PyProject(it, residesOnModule = module) }
}

/**
 * The base dir of the PyProject on [moduleEntity], or `null` when the module is not a Python project. A module with a
 * content root is a Python project when one of these is true:
 * * the IDE is PyCharm, where every module is a Python project;
 * * the `pyproject.toml` model made the module from a `pyproject.toml`, see [pyProjectTomlEntity];
 * * it has the Python module type, which an importer such as Bazel and an older build write, so an importer can give
 *   it an interpreter;
 * * it names an interpreter, see [namesInterpreter]. A module of another IDE, such as a Java module, then is one;
 * * it is the main module of [project], and the Python technology is on, see [isMainModuleWithPythonTechnology].
 *
 * The Python facet does not count.
 */
internal fun baseDirOf(moduleEntity: ModuleEntity, project: Project): Path? {
  if (!isPythonProject(moduleEntity, project)) return null
  return baseDirOfRoots(moduleEntity)
}

/** Whether [moduleEntity] is a Python project, see [baseDirOf]. It does not check that the module has a content root. */
internal fun isPythonProject(moduleEntity: ModuleEntity, project: Project): Boolean =
  PlatformUtils.isPyCharm() || moduleEntity.pyProjectTomlEntity != null || moduleEntity.type?.name == PYTHON_MODULE_ID ||
  namesInterpreter(moduleEntity) || isMainModuleWithPythonTechnology(moduleEntity, project)

/**
 * The base dir of [moduleEntity]: its content root, or the first of several. `null` for a module without one. It does
 * not check that the module is a Python project, see [baseDirOf].
 */
internal fun baseDirOfRoots(moduleEntity: ModuleEntity): Path? {
  val roots = moduleEntity.contentRoots
  val root = when (roots.size) {
    0 -> return null
    1 -> roots.first()
    else -> {
      // Several content roots are legitimate: a build system may root a module per source file rather than per
      // directory, which is what Bazel does for a target declaring no `imports` (see BazelPythonWorkspaceImporter).
      // Every root belongs to the same module, so the deterministic first one is a safe base dir.
      // By the whole URL and not by the file name: two roots can share a name (`/a/src` and `/b/src`), and the
      // whole URL is unique, so the pick stays the same between runs.
      roots.minBy { it.url.url }
    }
  }
  // A URL that is no valid local path, such as one with a character that Windows rejects, gives no Python project.
  return try {
    root.url.toPath()
  }
  catch (e: InvalidPathException) {
    log.warn("Python module has a content root that is not a valid path: module=${moduleEntity.name}, root=${root.url.url}", e)
    null
  }
}