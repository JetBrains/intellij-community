// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.editorconfig.language.headers

import com.intellij.editorconfig.common.syntax.psi.impl.EditorConfigElementFactory
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.editorconfig.language.util.isSubcaseOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class EditorConfigGlobUtilTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    myFixture.testDataPath = "${PathManagerEx.getCommunityHomePath()}/plugins/editorconfig/testSrc/org/editorconfig/language/globs/"
  }

  // ---- ---- complex tests ---- ----

  @Test
  fun `test work on examples with poor codestyle`(): Unit =
    testHeaders("[*.kt]", "[*{.kt, .kts}]")

  // ---- ---- inter-type comparison ---- ----

  @Test
  fun `test that pattern can be subcase of itself`(): Unit =
    testHeaders("[hello]", "[hello]")

  @Test
  fun `test that pattern enumeration can be subcase of itself`(): Unit =
    testHeaders("[{one, two}]", "[{one, three, two}]")

  @Test
  fun `test that charclass can be subcase of itself`(): Unit =
    testHeaders("[[abc]]", "[[abcd]]")

  // ---- ---- cross-type comparison---- ----

  @Test
  fun `test that pattern can be subcase of charclass`(): Unit =
    testHeaders("[x]", "[[xyz]]")

  @Test
  fun `test that pattern can be subcase of pattern enumeration`(): Unit =
    testHeaders("[hello]", "[{hello, world}]")

  @Test
  fun `test that charclass can be subcase of pattern`(): Unit =
    testHeaders("[[a]]", "[a]")

  @Test
  fun `test that charclass can be subcase of pattern enumeration`(): Unit =
    testHeaders("[[abc]]", "[{a,b,c,d}]")

  @Test
  fun `test that pattern enumeration can be subcase of charclass`(): Unit =
    testHeaders("[{a,b}]", "[[abc]]")

  // ---- ---- asterisk tests ---- ----

  @Test
  fun `test that pattern can be subcase of asterisk`(): Unit =
    testHeaders("[hello]", "[*]")

  @Test
  fun `test that charclass can be subcase of asterisk`(): Unit =
    testHeaders("[[abc]]", "[*]")

  @Test
  fun `test that pattern enumeration can be subcase of asterisk`(): Unit =
    testHeaders("[{hello, world}]", "[*]")

  private fun testHeaders(subcase: String, general: String, expected: Boolean = true) {
    val factory = EditorConfigElementFactory.getInstance(myFixture.project)
    val actual = ReadAction.computeBlocking<Boolean, Throwable> {
      val subcaseSection = factory.createSection(subcase)
      val generalSection = factory.createSection(general)
      subcaseSection.header.isSubcaseOf(generalSection.header)
    }
    assertEquals(expected, actual)
  }
}
