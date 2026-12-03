// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.navigation.impl

import com.intellij.model.psi.PsiSymbolService
import com.intellij.navigation.SymbolNavigationService
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class SymbolNavigationServiceImplTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun `test invalid psi symbol does not produce navigation target`(): Unit = timeoutRunBlocking {
    val project = myFixture.project
    val file = myFixture.configureByText(PlainTextFileType.INSTANCE, "before")
    val (element, symbol) = readAction {
      val element = file.findElementAt(0)!!
      element to PsiSymbolService.getInstance().asSymbol(element)
    }

    withContext(Dispatchers.EDT) {
      WriteCommandAction.runWriteCommandAction(project) {
        myFixture.editor.document.setText("after")
        PsiDocumentManager.getInstance(project).commitAllDocuments()
      }
    }

    readAction {
      assertThat(element.isValid).isFalse()
      assertThat(SymbolNavigationService.getInstance().getNavigationTargets(project, symbol)).isEmpty()
    }
  }
}
