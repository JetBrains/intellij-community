// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeCompletion
@Layers.Functional
class PyClassFormCompletionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testDataclass() {
    val text = doComplete("data<caret>", "dataclass")
    assertTrue(text.contains("from dataclasses import dataclass"), text)
    assertTrue(text.contains("@dataclass"), text)
    assertTrue(text.contains("class"), text)
    // The import must precede the scaffold that uses it. Regression guard: when completing at the very start of a
    // file the scaffold used to be inserted above its own freshly added import.
    assertTrue(text.indexOf("from dataclasses import dataclass") < text.indexOf("@dataclass"), text)
  }

  @Test
  fun testEnum() {
    val text = doComplete("Enu<caret>", "Enum")
    assertTrue(text.contains("from enum import Enum"), text)
    assertTrue(text.contains("(Enum):"), text)
  }

  @Test
  fun testTypedDict() {
    val text = doComplete("TypedDi<caret>", "TypedDict")
    assertTrue(text.contains("from typing import TypedDict"), text)
    assertTrue(text.contains("(TypedDict):"), text)
  }

  @Test
  fun testNamedTuple() {
    val text = doComplete("NamedTup<caret>", "NamedTuple")
    assertTrue(text.contains("from typing import NamedTuple"), text)
    assertTrue(text.contains("(NamedTuple):"), text)
  }

  @Test
  fun testProtocol() {
    val text = doComplete("Proto<caret>", "Protocol")
    assertTrue(text.contains("from typing import Protocol"), text)
    assertTrue(text.contains("(Protocol):"), text)
  }

  @Test
  fun testCaseInsensitivePrefix() {
    val text = doComplete("typeddict<caret>", "TypedDict")
    assertTrue(text.contains("from typing import TypedDict"), text)
    assertTrue(text.contains("(TypedDict):"), text)
  }

  @Test
  fun testNotOfferedForQualifiedReference() {
    py.fixture.configureByText("a.py", "import foo\nfoo.dat<caret>")
    py.fixture.completeBasic()
    assertThat(py.fixture.lookupElementStrings ?: emptyList()).doesNotContain("dataclass")
  }

  private fun doComplete(source: String, variant: String): String {
    TemplateManagerImpl.setTemplateTesting(py.testRootDisposable)
    py.fixture.configureByText("a.py", source)
    val elements = py.fixture.completeBasic()
    val lookup = py.fixture.lookup
    if (lookup != null && elements != null && elements.size > 1) {
      // Pick our scaffolding element: its object is the lookup string itself, unlike symbol completions.
      lookup.currentItem = elements.first { it.lookupString == variant && it.`object` == variant }
      py.fixture.type('\n')
    }
    WriteCommandAction.runWriteCommandAction(py.fixture.project) {
      TemplateManagerImpl.getTemplateState(py.fixture.editor)?.gotoEnd(false)
    }
    return py.fixture.file.text
  }
}
