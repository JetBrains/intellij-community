// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.idea.TestFor
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import com.jetbrains.python.psi.PyExpressionStatement
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

@TestFor(issues = ["PY-95357"], classes = [PySuppressionUtil::class])
@Subsystems.Inspections
@Layers.Functional
class PyNoinspectionCommentTest : PyCodeInsightTestCase() {
  override val defaultInspections: Set<Class<out LocalInspectionTool>> = setOf(PyUnresolvedReferencesInspection::class.java)

  @Test
  fun `comment above a decorated function covers the decorator and the body`() = test("""
    # noinspection PyUnresolvedReferences
    @missing1
    def f():
        print(missing2)


    print(missing3)
    #     ^^^^^^^^ ERROR Unresolved reference 'missing3'
    """)

  @Test
  fun `comment above a decorated class covers the decorator and the body`() = test("""
    # noinspection PyUnresolvedReferences
    @missing1
    class C:
        attr = missing2


    print(missing3)
    #     ^^^^^^^^ ERROR Unresolved reference 'missing3'
    """)

  @Test
  fun `comment after the colon of a function covers the first statement`() = test("""
    def f():  # noinspection PyUnresolvedReferences
        print(missing1)
        print(missing2)
        #     ^^^^^^^^ ERROR Unresolved reference 'missing2'
    """)

  @Test
  fun `comment after the colon of a class covers the first method`() = test("""
    class C:  # noinspection PyUnresolvedReferences
        def m1(self):
            print(missing1)

        def m2(self):
            print(missing2)
            #     ^^^^^^^^ ERROR Unresolved reference 'missing2'
    """)

  @Test
  fun `comment above a statement in an invalid match body covers this statement`() = runInEdtAndWait {
    val file = myFixture.configureByText(
      "a.py",
      """
      match x:
          # noinspection PyUnresolvedReferences
          print(missing1)
      """.trimIndent(),
    )
    val statement = PsiTreeUtil.findChildOfType(file, PyExpressionStatement::class.java)!!
    assertInstanceOf<PsiErrorElement>(statement.parent)
    assertTrue(PySuppressionUtil.isSuppressed(statement, "PyUnresolvedReferences"))
  }
}
