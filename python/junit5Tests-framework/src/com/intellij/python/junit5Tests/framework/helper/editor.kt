// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.framework.helper

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.util.ArrayUtilRt
import org.jetbrains.annotations.TestOnly

/**
 * @see CodeInsightTestFixtureImpl.doHighlighting
 * @see CodeInsightTestFixtureImpl.instantiateAndRun
 */
@TestOnly
fun Editor.doHighlighting(
  minimalSeverity: HighlightSeverity? = null,
  canChangeDocument: Boolean = false,
  readEditorMarkupModel: Boolean = false,
): List<HighlightInfo> {
  val editorProject = requireNotNull(project) { "PsiDocumentManager requires project to be not null" }
  val psiFile = runReadActionBlocking {
    requireNotNull(PsiDocumentManager.getInstance(editorProject).getPsiFile(document))
  }
  val highlightInfos = CodeInsightTestFixtureImpl.instantiateAndRun(
    psiFile, this, ArrayUtilRt.EMPTY_INT_ARRAY, canChangeDocument, readEditorMarkupModel
  )

  return if (minimalSeverity == null) highlightInfos
  else {
    highlightInfos.filter { it.severity >= minimalSeverity }
  }
}
