// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.search

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.psi.PsiElement
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The definitions search of Go to Implementation returns the inheritors of a class and the overriding methods of a
 * method. It returns only the definitions in the search scope.
 */
@TestFor(classes = [PyDefinitionsSearch::class], issues = ["PY-92745"])
@Subsystems.CodeInsight
@Components.Navigation
@Layers.Functional
class PyDefinitionsSearchTest : PyCodeInsightTestCase() {
  @TestDisposable
  lateinit var testDisposable: Disposable

  @Test
  fun `a scoped search returns only the inheritors in the scope`() = runInEdtAndWait {
    myFixture.addFileToProject("b.py", """
      from a import Base

      class Remote(Base):
          pass
    """.trimIndent())
    val file = myFixture.configureByText("a.py", """
      class Base:
          pass

      class Local(Base):
          pass
    """.trimIndent()) as PyFile

    assertEquals(listOf("a.py:Local"), definitions(file.findTopLevelClass("Base")!!, LocalSearchScope(file)))
  }

  @Test
  fun `a scoped search returns only the overriding methods in the scope`() = runInEdtAndWait {
    myFixture.addFileToProject("b.py", """
      from a import Base

      class Remote(Base):
          def run(self):
              pass
    """.trimIndent())
    val file = myFixture.configureByText("a.py", """
      class Base:
          def run(self):
              pass

      class Local(Base):
          def run(self):
              pass
    """.trimIndent()) as PyFile
    val method = file.findTopLevelClass("Base")!!.findMethodByName("run", false, null)!!

    assertEquals(listOf("a.py:Local.run"), definitions(method, LocalSearchScope(file)))
  }

  @Test
  fun `a search in the use scope returns the inheritors in other files`() = runInEdtAndWait {
    myFixture.addFileToProject("b.py", """
      from a import Base

      class Child(Base):
          pass

      class GrandChild(Child):
          pass
    """.trimIndent())
    val file = myFixture.configureByText("a.py", """
      class Base:
          pass
    """.trimIndent()) as PyFile

    assertEquals(listOf("b.py:Child", "b.py:GrandChild"), definitions(file.findTopLevelClass("Base")!!))
  }

  @Test
  fun `a search for a stub class in the project returns the original class in the interpreter paths`() {
    val original = createFileInSkeletonsDir("lib.py", """
      class Session:
          pass
    """.trimIndent(), testDisposable)
    runInEdtAndWait {
      val stub = myFixture.configureByText("lib.pyi", """
        class Session:
            pass
      """.trimIndent()) as PyFile

      val found = DefinitionsScopedSearch.search(stub.findTopLevelClass("Session")!!).findAll()

      assertEquals(listOf(original), found.map { it.containingFile.virtualFile })
    }
  }

  private fun definitions(element: PsiElement, scope: SearchScope? = null): List<String> =
    (if (scope == null) DefinitionsScopedSearch.search(element) else DefinitionsScopedSearch.search(element, scope)).findAll().map { definition ->
      val name = when (definition) {
        is PyClass -> definition.name
        is PyFunction -> "${definition.containingClass?.name}.${definition.name}"
        else -> definition.toString()
      }
      "${definition.containingFile.name}:$name"
    }.sorted()
}
