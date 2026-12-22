package com.intellij.python.pyrefly.lsp

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.customization.LspFoldingRangeCustomizer
import com.intellij.platform.lsp.api.customization.LspFoldingRangeDisabled
import com.intellij.python.lsp.core.PyLspTool
import com.intellij.python.lsp.core.PyLspToolCustomization
import com.intellij.python.lsp.core.PyLspToolDescriptor
import com.intellij.python.lsp.core.PyLspToolIntegrationProvider
import com.intellij.python.lsp.core.PyLspToolSettings
import com.intellij.python.lsp.core.pyLspProjectsToServeWith
import com.intellij.python.pyrefly.PyreflyConfiguration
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

class PyreflyLspClientDescriptor(
  pyProject: PyProject,
  servedProjects: List<PyProject> = listOf(pyProject),
) : AbstractPyreflyLspClientDescriptor(pyProject, PyreflyPyTool.getInstance(), servedProjects) {
  override val toolConfig: PyLspToolSettings
    get() = project.service<PyreflyConfiguration>()

  override val lspCustomization: PyLspToolCustomization = object : PyLspToolCustomization(toolConfig, pyTool, project) {
    override val completionCustomizer = super.completionCustomizer.withPyreflyPresentation()
    override val foldingRangeCustomizer: LspFoldingRangeCustomizer = LspFoldingRangeDisabled
  }

  override fun lspArguments(): List<String> = listOf("lsp")

  override val typeCheckingMode: String
    get() = "default"
}
