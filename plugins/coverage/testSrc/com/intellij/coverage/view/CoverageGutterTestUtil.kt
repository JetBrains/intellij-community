// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage.view

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.search.GlobalSearchScope

suspend fun findEditor(project: Project, className: String): EditorImpl {
  val psiClass = getPsiClass(project, className)
  return readAction { findEditor(psiClass) }
}

private fun findEditor(psiClass: PsiClass): EditorImpl {
  val virtualFile = psiClass.containingFile.virtualFile
  return FileEditorManager.getInstance(psiClass.project).allEditors.asSequence()
    .filterIsInstance<TextEditor>()
    .map { it.editor }.filterIsInstance<EditorImpl>()
    .filter { it.virtualFile == virtualFile }.first()
}

suspend fun openClass(project: Project, className: String) {
  val psiClass = getPsiClass(project, className)
  edtWriteAction { psiClass.navigate(true) }
}

suspend fun getPsiClass(project: Project, className: String) = readAction {
  JavaPsiFacade.getInstance(project).findClass(className, GlobalSearchScope.projectScope(project))!!
}
