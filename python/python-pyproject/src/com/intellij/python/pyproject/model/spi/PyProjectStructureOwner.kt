package com.intellij.python.pyproject.model.spi

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project

/**
 * A build system that owns the structure of a project, such as Bazel. The `pyproject.toml` model then reads no
 * `pyproject.toml` in that project and changes no module. It only reports the build, as when the model is off.
 */
interface PyProjectStructureOwner {
  companion object {
    internal val EP = ExtensionPointName.create<PyProjectStructureOwner>("com.intellij.python.pyproject.model.structureOwner")

    /** `true` when a registered build system owns the structure of [project]. */
    internal suspend fun ownsProjectStructure(project: Project): Boolean = EP.extensionList.any { it.ownsProjectStructure(project) }
  }

  /** `true` when this build system owns the structure of [project]. */
  suspend fun ownsProjectStructure(project: Project): Boolean
}
