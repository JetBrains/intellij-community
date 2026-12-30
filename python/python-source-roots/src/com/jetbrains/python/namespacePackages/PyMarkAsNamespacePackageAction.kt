// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.namespacePackages

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.python.pyproject.model.api.PyProjectDataKeys
import com.intellij.util.PlatformUtils
import com.jetbrains.python.PyLanguageFacade
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sourceRoots.PySourceRootsBundle

class PyMarkAsNamespacePackageAction : AnAction() {
  override fun getActionUpdateThread(): ActionUpdateThread {
    return ActionUpdateThread.BGT
  }

  override fun update(e: AnActionEvent) {
    val presentation = e.presentation
    presentation.isEnabled = false
    presentation.isVisible = false

    if (!PyNamespacePackagesService.isEnabled()) return
    val virtualFiles = e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY) ?: return
    if (virtualFiles.isEmpty()) return
    val project = e.project ?: return
    val module = e.getData(PyProjectDataKeys.PY_PROJECT)?.platformModule ?: return
    if (virtualFiles.any { PyLanguageFacade.INSTANCE.getEffectiveLanguageLevel(project, it).isOlderThan(LanguageLevel.PYTHON34) }) {
      return
    }

    val service = PyNamespacePackagesService.getInstance(module)
    presentation.isVisible = true

    presentation.icon = AllIcons.Nodes.Package
    when {
      virtualFiles.all { service.canBeMarked(it) } -> {
        presentation.isEnabled = true
        presentation.text = if (PlatformUtils.isPyCharm()) {
          PySourceRootsBundle.message("python.namespace.package.folder")
        }
        else {
          PySourceRootsBundle.message("python.python.namespace.package.folder")
        }
      }
      virtualFiles.all { service.isMarked(it) } -> {
        presentation.isEnabled = true
        presentation.text = if (PlatformUtils.isPyCharm()) {
          PySourceRootsBundle.message("python.unmark.as.namespace.package")
        }
        else {
          PySourceRootsBundle.message("python.unmark.as.python.namespace.package")
        }
      }
      else -> {
        presentation.isEnabled = false
        presentation.text = if (PlatformUtils.isPyCharm()) {
          PySourceRootsBundle.message("python.namespace.package.folder")
        }
        else {
          PySourceRootsBundle.message("python.python.namespace.package.folder")
        }
      }
    }
  }

  override fun actionPerformed(e: AnActionEvent) {
    val module = e.getData(PyProjectDataKeys.PY_PROJECT)?.platformModule ?: return
    val virtualFiles = e.getData(CommonDataKeys.VIRTUAL_FILE_ARRAY) ?: return
    val service = PyNamespacePackagesService.getInstance(module)
    virtualFiles.forEach { service.toggleMarkingAsNamespacePackage(it) }
  }
}
