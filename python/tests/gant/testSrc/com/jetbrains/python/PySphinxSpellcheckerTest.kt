// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.grazie.spellcheck.GrazieSpellCheckingInspection
import com.intellij.idea.TestFor
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private const val TQ = "\"\"\""

/**
 * Tests the Sphinx markup exclusion of the tokenizer-based spellchecker.
 *
 * [com.jetbrains.python.spellchecker.PythonSpellcheckerStrategy] uses a tokenizer only when text-level
 * spellchecking is off. The registry key defaults to on, so every test here turns it off. [PySpellCheckerTest]
 * covers the text-level path, which goes through [com.intellij.python.grazie.PythonTextExtractor] instead.
 */
@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.IDE
@Layers.Functional
@TestFor(issues = ["PY-27635"])
class PySphinxSpellcheckerTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @BeforeEach
  fun setUp() {
    Registry.get("spellchecker.grazie.enabled").setValue(false, py.testRootDisposable)
    py.fixture.enableInspections(GrazieSpellCheckingInspection::class.java)
  }

  @Test
  fun testRoleInDocstringIsNotATypo() {
    doTest(
      """
      def f():
          $TQ:py:func:`socket.exeption` is markup, but bare <TYPO descr="Typo: In word 'exeption'">exeption</TYPO> is not.$TQ
          pass
      """
    )
  }

  @Test
  fun testRoleInCommentIsNotATypo() {
    doTest(
      """
      # :py:func:`socket.exeption` is markup, but bare <TYPO descr="Typo: In word 'exeption'">exeption</TYPO> is not.
      x = 1
      """
    )
  }

  @Test
  fun testNonPythonDomainRoleIsNotATypo() {
    doTest(
      """
      def f():
          $TQ:ref:`instalation-guide` is markup.$TQ
          pass
      """
    )
  }

  /** A markup range of the first part must not shift into the second part, which would give a negative offset. */
  @Test
  fun testConcatenatedDocstringWithRole() {
    doTest(
      """
      def f():
          $TQ:py:class:`Foo` $TQ ${TQ}and a bare <TYPO descr="Typo: In word 'exeption'">exeption</TYPO>$TQ
          pass
      """
    )
  }

  /** Only the marker of a prose-carrying directive is markup: the argument after it stays a part of the prose. */
  @Test
  fun testProseDirectiveMarkerIsNotATypo() {
    doTest(
      """
      def f():
          $TQ
          .. versionadded:: 3.4
          .. note:: A bare <TYPO descr="Typo: In word 'exeption'">exeption</TYPO> is still a typo.
          $TQ
          pass
      """
    )
  }

  /** Every other directive carries code, a path or an option as its argument, so the whole line is markup. */
  @Test
  fun testOtherDirectiveLineIsNotATypo() {
    doTest(
      """
      def f():
          $TQ
          .. image:: exeption.png
          A bare <TYPO descr="Typo: In word 'exeption'">exeption</TYPO> is still a typo.
          $TQ
          pass
      """
    )
  }

  private fun doTest(@org.intellij.lang.annotations.Language("Python") text: String) {
    py.fixture.configureByText("a.py", text.trimIndent())
    py.fixture.checkHighlighting(true, false, true)
  }
}
