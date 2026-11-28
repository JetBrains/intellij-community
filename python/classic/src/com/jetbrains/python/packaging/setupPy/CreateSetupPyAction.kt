// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging.setupPy

import com.intellij.ide.IdeView
import com.intellij.ide.fileTemplates.FileTemplateManager
import com.intellij.ide.fileTemplates.actions.AttributesDefaults
import com.intellij.ide.fileTemplates.actions.CreateFromTemplateAction
import com.intellij.ide.fileTemplates.ui.CreateFromTemplateDialog
import com.intellij.python.pyproject.model.api.PyProjectDataKeys
import com.intellij.python.pyproject.model.evolution.getInterpreterIfReady
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.Comparing
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.util.SystemProperties
import com.jetbrains.python.PyBundle
import com.jetbrains.python.PythonFileType
import com.jetbrains.python.packaging.PyPackageUtil
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.project
import com.jetbrains.python.project.sourceAndContentRoots
import com.jetbrains.python.project.sourceRoots
import com.jetbrains.python.psi.resolve.PackageAvailabilitySpec
import com.jetbrains.python.psi.resolve.isPackageAvailable
import java.util.function.Supplier

class CreateSetupPyAction : CreateFromTemplateAction(
  SETUP_SCRIPT_TEMPLATE_NAME,
  PythonFileType.INSTANCE.icon,
  Supplier { FileTemplateManager.getDefaultInstance().getInternalTemplate(SETUP_SCRIPT_TEMPLATE_NAME) }
) {
  init {
    getTemplatePresentation().setText(PyBundle.message("python.packaging.create.setup.py"))
  }

  override fun update(e: AnActionEvent) {
    val pyProject = e.getData(PyProjectDataKeys.PY_PROJECT)
    e.presentation.setEnabled(pyProject != null && !PyPackageUtil.hasSetupPy(pyProject))
  }

  public override fun getAttributesDefaults(dataContext: DataContext): AttributesDefaults {
    val project = CommonDataKeys.PROJECT.getData(dataContext)
    val defaults = AttributesDefaults("setup.py").withFixedName(true)
    if (project != null) {
      defaults.addPredefined("Import", getSetupImport(dataContext))
      defaults.add("Package_name", project.getName())
      val properties = PropertiesComponent.getInstance()
      defaults.add("Author", properties.getValue(AUTHOR_PROPERTY, SystemProperties.getUserName()))
      defaults.add("Author_email", properties.getValue(EMAIL_PROPERTY, ""))
      defaults.addPredefined("PackageList", getPackageList(dataContext))
      defaults.addPredefined("PackageDirs", getPackageDirs(dataContext))
    }
    defaults.attributeVisibleNames = visibleNames
    return defaults
  }

  override fun getTargetDirectory(dataContext: DataContext, view: IdeView?): PsiDirectory? {
    val pyProject = dataContext.pyProject()
    val sourceRoot = pyProject?.sourceAndContentRoots?.firstOrNull()
    if (sourceRoot != null) {
      return PsiManager.getInstance(pyProject.project).findDirectory(sourceRoot)
    }
    return super.getTargetDirectory(dataContext, view)
  }

  override fun elementCreated(dialog: CreateFromTemplateDialog, createdElement: PsiElement?) {
    val propertiesComponent = PropertiesComponent.getInstance()
    val properties = dialog.enteredProperties
    val author = properties.getProperty("Author")
    if (author != null) {
      propertiesComponent.setValue(AUTHOR_PROPERTY, author)
    }
    val authorEmail = properties.getProperty("Author_email")
    if (authorEmail != null) {
      propertiesComponent.setValue(EMAIL_PROPERTY, authorEmail)
    }
  }


  companion object {
    private const val AUTHOR_PROPERTY = "python.packaging.author"
    private const val EMAIL_PROPERTY = "python.packaging.author.email"
    const val SETUP_SCRIPT_TEMPLATE_NAME: String = "Setup Script"
  }
}

private val visibleNames: MutableMap<String?, String?>
  get() {
    val attributeToName = HashMap<String?, String?>()
    attributeToName.put("Package_name", PyBundle.message("python.packaging.create.setup.package.name"))
    attributeToName.put("Version", PyBundle.message("python.packaging.create.setup.version"))
    attributeToName.put("URL", PyBundle.message("python.packaging.create.setup.url"))
    attributeToName.put("License", PyBundle.message("python.packaging.create.setup.license"))
    attributeToName.put("Author", PyBundle.message("python.packaging.create.setup.author"))
    attributeToName.put("Author_Email", PyBundle.message("python.packaging.create.setup.author.email"))
    attributeToName.put("Description", PyBundle.message("python.packaging.create.setup.description"))
    return attributeToName
  }

/** The [PyProject] that the `update` read in the background. */
private fun DataContext.pyProject(): PyProject? = PyProjectDataKeys.PY_PROJECT.getData(this)

private fun getSetupImport(dataContext: DataContext): String {
  val pyProject = dataContext.pyProject()
  return if (pyProject != null && hasSetuptoolsPackage(pyProject)) "from setuptools import setup" else "from distutils.core import setup"
}

private val SETUPTOOLS_MARKER = PackageAvailabilitySpec("setuptools", "setuptools.setup")

private fun hasSetuptoolsPackage(pyProject: PyProject): Boolean {
  val interpreter = pyProject.getInterpreterIfReady() ?: return false
  return isPackageAvailable(pyProject.project, interpreter, SETUPTOOLS_MARKER)
}

private fun getPackageList(dataContext: DataContext): String {
  val pyProject = dataContext.pyProject() ?: return "[]"
  return "['" + StringUtil.join(PyPackageUtil.getPackageNames(pyProject), "', '") + "']"
}

private fun getPackageDirs(dataContext: DataContext): String {
  val pyProject = dataContext.pyProject() ?: return ""
  for (sourceRoot in pyProject.sourceRoots()) {
    // TODO notify if we have multiple source roots and can't build mapping automatically
    val contentRoot = ProjectFileIndex.getInstance(pyProject.project).getContentRootForFile(sourceRoot)
    if (contentRoot != null && !Comparing.equal<VirtualFile?>(contentRoot, sourceRoot)) {
      val relativePath: String = VfsUtilCore.getRelativePath(sourceRoot, contentRoot, '/')!!
      return "\n    package_dir={'': '" + relativePath + "'},"
    }
  }
  return ""
}