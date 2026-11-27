// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.openapi.application.readAction
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.stubs.StubElementTypeHolderEP
import com.intellij.psi.tree.IElementType
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyElement
import com.jetbrains.python.psi.PyStubElementType
import com.jetbrains.python.psi.impl.PyBaseElementImpl
import com.jetbrains.python.psi.impl.stubs.PyLegacyStubElementType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.lang.reflect.Modifier

/**
 * The deprecated constants of [PyStubElementTypes] stay a [PyStubElementType] for an external plugin.
 * Each one must delegate to the plain element type of [PyElementTypes] with the same name, and the deprecated accessors of
 * a PSI element and of a stub must return it.
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Components.Parsing
@Layers.Functional
@Suppress("DEPRECATION")
class PyStubElementTypesLegacyTest {
  private val py by pyTestFixture(moduleFixture)

  private val legacyTypes: Map<String, PyStubElementType<*, *>>
    get() = PyStubElementTypes::class.java.declaredFields
      .filter { Modifier.isStatic(it.modifiers) && !it.isSynthetic }
      .associate { it.name to (it.get(null) as PyStubElementType<*, *>) }

  private val plainTypes: Map<String, IElementType>
    get() = PyElementTypes::class.java.declaredFields
      .filter { Modifier.isStatic(it.modifiers) && IElementType::class.java.isAssignableFrom(it.type) }
      .associate { it.name to (it.get(null) as IElementType) }

  @Test
  fun testExternalIdsMatchTheHolderPrefix() {
    val holder = StubElementTypeHolderEP.EP_NAME.extensionList.single { it.holderClass == PyStubElementTypes::class.java.name }
    assertEquals(PyLegacyStubElementType.EXTERNAL_ID_PREFIX, holder.externalIdPrefix)
    for ((name, type) in legacyTypes) {
      assertEquals(PyLegacyStubElementType.EXTERNAL_ID_PREFIX + name, type.externalId)
      assertEquals(name, type.debugName)
    }
  }

  @Test
  fun testEveryLegacyTypeHasAPlainCounterpart() {
    val plain = plainTypes
    for ((name, type) in legacyTypes) {
      val counterpart = plain[name] ?: fail("No PyElementTypes.$name for PyStubElementTypes.$name")
      assertNotSame(counterpart, type, "PyStubElementTypes.$name must be a separate object")
    }
  }

  @Test
  fun testEveryPlainTypeWithAStubMapsToItsLegacyType() {
    val plain = plainTypes
    for ((name, legacyType) in legacyTypes) {
      assertSame(legacyType, PyLegacyStubElementType.forElementType(plain.getValue(name)),
                 "PyLegacyStubElementType.forElementType must give PyStubElementTypes.$name")
    }
    assertNull(PyLegacyStubElementType.forElementType(PyElementTypes.ARGUMENT_LIST))
  }

  @Test
  fun testDeprecatedAccessorsReturnTheLegacyType() {
    val plain = plainTypes
    val legacy = legacyTypes
    py.runWithLanguageLevel(LanguageLevel.PYTHON312) {
      py.fixture.configureByText(PythonFileType.INSTANCE, STUB_ELEMENTS_TEXT)
      timeoutRunBlocking {
        readAction {
          val coveredElements = HashSet<String>()
          for (element in PsiTreeUtil.findChildrenOfType(py.fixture.file, PyBaseElementImpl::class.java)) {
            val name = plain.entries.firstOrNull { it.value === element.node.elementType }?.key ?: continue
            val legacyType = legacy[name] ?: continue
            coveredElements.add(name)
            assertSame(legacyType, element.elementType, "getElementType() of a $name element")
            assertSame(plain.getValue(name), element.iElementType, "getIElementType() of a $name element")
          }
          assertEquals(legacy.keys - "TUPLE_PARAMETER", coveredElements)

          val coveredStubs = HashSet<String>()
          for (stub in (py.fixture.file as PsiFileImpl).calcStubTree().plainList) {
            val name = plain.entries.firstOrNull { it.value === stub.elementType }?.key ?: continue
            coveredStubs.add(name)
            assertSame(legacy.getValue(name), stub.stubType, "getStubType() of a $name stub")
          }
          assertEquals(legacy.keys - "TUPLE_PARAMETER", coveredStubs)
        }
      }
    }
  }

  @Test
  fun testLegacyTypeCreatesTheSamePsiAsThePlainType() {
    val plain = plainTypes
    val legacy = legacyTypes
    py.runWithLanguageLevel(LanguageLevel.PYTHON312) {
      py.fixture.configureByText(PythonFileType.INSTANCE, STUB_ELEMENTS_TEXT)
      val covered = HashSet<String>()
      for (element in PsiTreeUtil.findChildrenOfType(py.fixture.file, PyElement::class.java)) {
        val node = element.node
        val name = plain.entries.firstOrNull { it.value === node.elementType }?.key ?: continue
        val legacyType = legacy[name] ?: continue
        covered.add(name)
        assertSame(element.javaClass, legacyType.createElement(node).javaClass, "PyStubElementTypes.$name creates another PSI class")
      }
      assertEquals(legacy.keys - "TUPLE_PARAMETER", covered)
    }
  }

  private companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
    /** One element of each stub kind, apart from the Python 2 tuple parameter. */
    const val STUB_ELEMENTS_TEXT = """
      from os import path as p
      from sys import *
      import os

      @dec
      class C[T]:
          x: int = 1

          def f(self, a, /, *, b: int = 2, **kw) -> None:
              try:
                  pass
              except E:
                  pass

      type Alias = int
    """.trimIndent()
  }
}
