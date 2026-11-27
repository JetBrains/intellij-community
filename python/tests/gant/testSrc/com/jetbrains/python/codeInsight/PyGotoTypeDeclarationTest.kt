// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight

import com.intellij.codeInsight.navigation.actions.GotoTypeDeclarationAction
import com.intellij.idea.TestFor
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiElement
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PythonFileType
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.impl.PyBuiltinCache
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
class PyGotoTypeDeclarationTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  // PY-41452
  @Test
  fun testSimple() {
    val type = findSymbolType(
      "class Foo:\n" +
      "    pass\n" +
      "foo = Foo()\n" +
      "f<caret>oo"
    )

    timeoutRunBlocking {
      readAction {
        assertEquals((py.fixture.file as PyFile).findTopLevelClass("Foo"), type)
      }
    }
  }

  // PY-41452
  @Test
  fun testGeneric() {
    val type = findSymbolType(
      "from typing import List\n" +
      "foo: List[int] = undefined\n" +
      "f<caret>oo"
    )

    assertEquals(PyBuiltinCache.getInstance(py.fixture.file).listType?.pyClass, type)
  }

  // PY-41452
  @Test
  fun testUnion() {
    val types = findSymbolTypes(
      "from typing import Union\n" +
      "def foo() -> Union[str, int]\n" +
      "    pass\n" +
      "b<caret>ar = foo()"
    )

    val cache = PyBuiltinCache.getInstance(py.fixture.file)
    assertThat(types).contains(cache.intType?.pyClass, cache.strType?.pyClass)
  }

  // PY-41452
  @Test
  fun testUnionOfTypingLiterals() {
    val type = findSymbolType(
      "from typing import Literal\n" +
      "def foo() -> Literal[\"a\", \"b\"]\n" +
      "    pass\n" +
      "b<caret>ar = foo()"
    )

    assertEquals(PyBuiltinCache.getInstance(py.fixture.file).strType?.pyClass, type)
  }

  // PY-41452
  @Test
  fun testModule() {
    val type = findSymbolType("import typing\ntyp<caret>ing")
    timeoutRunBlocking {
      readAction {
        assertEquals("types.ModuleType", (type as PyClass).qualifiedName)
      }
    }
  }

  // PY-41452
  @Test
  fun testTypingNewType() {
    val type = findSymbolType(
      "from typing import NewType\n" +
      "NT = NewType(\"NT\", int)\n" +
      "def foo(b<caret>ar: NT) -> None:\n" +
      "  pass"
    )

    timeoutRunBlocking {
      readAction {
        assertEquals((py.fixture.file as PyFile).findTopLevelAttribute("NT"), type)
      }
    }
  }

  // PY-41452
  @Test
  fun testNamedTupleClass() {
    val type = findSymbolType(
      "from typing import NamedTuple\n" +
      "class MyNT(NamedTuple):\n" +
      "    field_1: int\n" +
      "    field_2: str\n" +
      "my_n<caret>t: MyNT = undefined"
    )

    timeoutRunBlocking {
      readAction {
        assertEquals((py.fixture.file as PyFile).findTopLevelClass("MyNT"), type)
      }
    }
  }

  // PY-41452
  @Test
  fun testNamedTupleTarget() {
    val type = findSymbolType(
      "from typing import NamedTuple\n" +
      "Employee = NamedTuple('Employee', [('name', str), ('id', int)])\n" +
      "my_n<caret>t: Employee = undefined"
    )

    timeoutRunBlocking {
      readAction {
        assertEquals((py.fixture.file as PyFile).findTopLevelAttribute("Employee"), type)
      }
    }
  }

  // PY-41452
  @Test
  fun testTypedDictClass() {
    val type = findSymbolType(
      "from typing import TypedDict\n" +
      "class MyDict(TypedDict):\n" +
      "    field_1: int\n" +
      "    field_2: str\n" +
      "my_d<caret>ict: MyDict = undefined"
    )

    timeoutRunBlocking {
      readAction {
        assertEquals((py.fixture.file as PyFile).findTopLevelClass("MyDict"), type)
      }
    }
  }

  // PY-41452
  @Test
  fun testTypedDictTarget() {
    val type = findSymbolType(
      "from typing import TypedDict\n" +
      "Movie = TypedDict('Movie', {'name': str, 'year': int})\n" +
      "my_d<caret>ict: Movie = undefined"
    )

    timeoutRunBlocking {
      readAction {
        assertEquals((py.fixture.file as PyFile).findTopLevelAttribute("Movie"), type)
      }
    }
  }

  @TestFor(issues = ["PY-84930"])
  @Test
  fun `test goto type declaration for callable`() {
    val type = findSymbolType(
      """
      from typing import Callable
      
      class A: ...
      a<caret>: Callable[[], A]
      """
    )

    timeoutRunBlocking {
      readAction {
        assertEquals((py.fixture.file as PyFile).findTopLevelClass("A"), type)
      }
    }
  }

  private fun findSymbolType(text: String): PsiElement = findSymbolTypes(text).single()!!

  private fun findSymbolTypes(text: String): List<PsiElement?> {
    py.fixture.configureByText(PythonFileType.INSTANCE, text)
    return timeoutRunBlocking { readAction { GotoTypeDeclarationAction.findSymbolTypes(py.fixture.editor, py.fixture.caretOffset)?.asList().orEmpty() } }
  }
}