package com.intellij.python.pyrefly.lsp

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspClient
import com.intellij.platform.lsp.api.lsWidget.LspClientWidgetItem
import com.intellij.python.lsp.core.PyLspTool
import com.intellij.python.lsp.core.PyLspToolDescriptor
import com.intellij.python.lsp.core.PyLspToolIntegrationProvider
import com.intellij.python.lsp.core.pyLspProjectsToServeWith
import com.intellij.python.pyrefly.PyreflyPyTool
import com.jetbrains.python.project.PyProject

/** Runs the External Tools Pyrefly, the `pyrefly` of the environment. */
class PyreflyLspIntegrationProvider : PyLspToolIntegrationProvider() {
  override fun getDescriptor(pyProject: PyProject): PyLspToolDescriptor {
    val servedProjects = pyLspProjectsToServeWith(pyProject, PyreflyPyTool.getInstance(), followsToolPackage = followsToolPackage)
    val descriptor = PyreflyLspClientDescriptor(servedProjects.first(), servedProjects)
    attach(descriptor)
    return descriptor
  }

  override fun pyTool(project: Project): PyLspTool<*> = PyreflyPyTool.getInstance()

  override val servesEveryModule: Boolean get() = true
}

/**
 * Runs the bundled Pyrefly, the binary of the plugin.
 *
 * The `pyrefly` package of an environment does not change its binary, so a change of that package does not restart it.
 */
class BundledPyreflyLspIntegrationProvider : PyLspToolIntegrationProvider() {
  private val isLspMode: Boolean = PluginManagerCore.isLoaded(PluginId.getId("com.intellij.python.lspMode"))

  override fun getDescriptor(pyProject: PyProject): PyLspToolDescriptor {
    val servedProjects = pyLspProjectsToServeWith(pyProject, PyreflyPyTool.getInstance(), followsToolPackage = followsToolPackage)
    val descriptor = PyreflyLspClientDescriptor(servedProjects.first(), servedProjects, runsBundledPyrefly = true)
    attach(descriptor)
    return descriptor
  }

  override fun pyTool(project: Project): PyLspTool<*> = PyreflyPyTool.getInstance()

  override fun isActiveOn(project: Project): Boolean = isLspMode

  override val followsToolPackage: Boolean get() = false

  override val servesEveryModule: Boolean get() = true

  override fun createWidgetItem(lspClient: LspClient, currentFile: VirtualFile?): LspClientWidgetItem? = null
}
