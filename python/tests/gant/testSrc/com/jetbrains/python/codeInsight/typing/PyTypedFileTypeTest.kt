// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight.typing

import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Components

import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
@TestApplication
class PyTypedFileTypeTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun testPyTypedUsesDedicatedFileType(): Unit = timeoutRunBlocking {
    val pyTypedFileType = FileTypeManager.getInstance().findFileTypeByName("PyTyped")
    assertNotNull(pyTypedFileType)
    assertInstanceOf(LanguageFileType::class.java, pyTypedFileType)
    assertEquals(pyTypedFileType, FileTypeManager.getInstance().getFileTypeByFileName("py.typed"))

    val psiFile = myFixture.addFileToProject("py.typed", "partial")
    myFixture.configureFromExistingVirtualFile(psiFile.virtualFile)
    assertEquals(pyTypedFileType, psiFile.fileType)
    assertEquals(PlainTextLanguage.INSTANCE, (pyTypedFileType as LanguageFileType).language)
    assertEquals(PlainTextLanguage.INSTANCE, psiFile.language)
  }
}
