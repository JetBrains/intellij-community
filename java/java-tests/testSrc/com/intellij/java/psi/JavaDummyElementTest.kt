// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi

import com.intellij.java.syntax.element.lazyParser.IncompleteFragmentParsingException
import com.intellij.openapi.application.readAction
import com.intellij.pom.java.LanguageLevel
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.source.DummyHolder
import com.intellij.psi.impl.source.JavaDummyElement
import com.intellij.psi.impl.source.tree.SharedImplUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
internal class JavaDummyElementTest {
  private val projectFixture = projectFixture()

  @Test
  fun `child accessors mask an incomplete fragment error`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    readAction {
      val element = JavaDummyElement("a b", { _, _ -> throw IncompleteFragmentParsingException("incomplete") }, LanguageLevel.HIGHEST)
      DummyHolder(PsiManager.getInstance(project), element, null)

      assertNull(SharedImplUtil.getFirstChild(element))
      assertNull(SharedImplUtil.getLastChild(element))
      assertInstanceOf(IncompleteFragmentParsingException::class.java, element.parserError)
    }
  }
}
