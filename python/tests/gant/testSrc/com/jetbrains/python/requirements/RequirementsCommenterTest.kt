// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.requirements

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyDependencyFixture
import org.junit.jupiter.api.Test

@TestApplication
@Subsystems.PackagingRequirements
@Layers.Functional
class RequirementsCommenterTest {
  private val py by pyDependencyFixture()

  @Test
  fun testComment(): Unit = doTest(
    before = """
      |mypy<caret>
    """.trimMargin(),
    after = """
      |#mypy
    """.trimMargin()
  )

  @Test
  fun testUncomment(): Unit = doTest(
    before = """
      |# mypy<caret>
    """.trimMargin(),
    after = """
      | mypy
    """.trimMargin()
  )

  @Test
  fun testCommentMultiline(): Unit = doTest(
    before = """
      |mypy
      |<selection>mypy-extensions
      |tomli</selection>
    """.trimMargin(),
    after = """
      |mypy
      |#mypy-extensions
      |#tomli
    """.trimMargin()
  )

  @Test
  fun testUncommentMultiline(): Unit = doTest(
    before = """
      |<selection># mypy
      |#tomli</selection>
    """.trimMargin(),
    after = """
      | mypy
      |tomli
    """.trimMargin()
  )

  @Test
  fun testMixedSelectionCommentsAll(): Unit = doTest(
    before = """
      |<selection>#mypy
      |tomli</selection>
    """.trimMargin(),
    after = """
      |##mypy
      |#tomli
    """.trimMargin()
  )

  @Test
  fun testSelectionWithBlankLines(): Unit = doTest(
    before = """
      |<selection>mypy
      |
      |tomli</selection>
    """.trimMargin(),
    after = """
      |#mypy
      |#
      |#tomli
    """.trimMargin()
  )

  private fun doTest(before: String, after: String) {
    py.fixture.configureByText("requirements.txt", before)
    py.fixture.performEditorAction(IdeActions.ACTION_COMMENT_LINE)
    py.fixture.checkResult(after, true)
  }
}
