// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json

import com.intellij.json.syntax.JsonLazyParsing
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Document
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiFile
import com.intellij.testFramework.ChildrenReparseTestSupport
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.assertEqualsToFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * The tree change events and the PSI events of an incremental reparse of a JSON file, against the gold files in `testData/reparseEvents`.
 * Each case changes the text one step at a time, with a commit after each step, and writes the events of each commit.
 * A change of the reparse logic that changes the events shows up as a difference to a gold file.
 * The reparse kind `N` marks a node reparse, `L` a leaf reparse, and `.` the full reparse.
 */
@TestApplication
class JsonReparseEventsTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private val support: ChildrenReparseTestSupport by lazy {
    ChildrenReparseTestSupport(
      project = myFixture.project,
      open = { text, fileName -> myFixture.configureByText(fileName, text); myFixture.file },
      editor = { myFixture.editor },
      defaultFileName = "a.json",
    )
  }

  /** The node reparse of these cases replaces a lazy object or array. */
  @BeforeEach
  fun assumeLazyParsing() {
    assumeTrue(JsonLazyParsing, "lazy parsing is off")
  }

  @Test
  fun testNewPropertyBeforeTheClosingBrace() = checkEvents("NewPropertyBeforeTheClosingBrace", """{"a": 1, "b": 2, "c": 3}""") {
    insertAfter("3", """, "x": 0""")
  }

  @Test
  fun testDeletedCommaBetweenTwoProperties() = checkEvents("DeletedCommaBetweenTwoProperties", """{"a": 1, "b": 2, "c": 3}""") {
    delete(", \"b\"", ",")
  }

  @Test
  fun testNewElementTypedInAFlatArray() = checkEvents("NewElementTypedInAFlatArray", "[\n  1,\n  2\n]") {
    typeAfter("1,", " 3,")
  }

  @Test
  fun testNewPropertyTypedAtALineEndOfAFlatObject() =
    checkEvents("NewPropertyTypedAtALineEndOfAFlatObject", "{\n  \"a\": 1,\n  \"b\": 2,\n  \"c\": 3\n}") {
      typeAfter("1,", "\"k\": 1,")
    }

  @Test
  fun testNewPropertyBeforeTheFirstProperty() = checkEvents("NewPropertyBeforeTheFirstProperty", "{\n  a: 1,\n  b: 2\n}", "a.json5") {
    insertAfter("{\n  ", "x: 0,\n  ")
  }

  @Test
  fun testRemovedElementOfAnArray() = checkEvents("RemovedElementOfAnArray", "[1, 2, 3, 4]") {
    delete(", 3", ", 3")
  }

  @Test
  fun testValueReplacedWithAnArray() = checkEvents("ValueReplacedWithAnArray", """{"a": 1, "b": 2, "c": 3}""") {
    replace("2", "[1, {\"d\": 2}]")
  }

  @Test
  fun testChangeInANestedObject() = checkEvents("ChangeInANestedObject", """[{"a": 1}, {"b": {"c": 2, "d": 3}}, {"e": 4}]""") {
    insertAfter("2", """, "x": true""")
  }

  @Test
  fun testDigitTypedInANumber() = checkEvents("DigitTypedInANumber", "[1, 2, 3]") {
    typeAfter("2", "5")
  }

  @Test
  fun testDeletedOpeningBrace() = checkEvents("DeletedOpeningBrace", """{"a": 1, "b": 2}""") {
    delete("{", "{")
  }

  /** The steps of a case. Each step finds its place by a text that occurs once in the file. */
  private inner class Steps(private val file: PsiFile, private val result: StringBuilder) {
    private fun offsetOf(anchor: String): Int {
      val text = file.text
      val offset = text.indexOf(anchor)
      check(offset >= 0 && text.indexOf(anchor, offset + 1) < 0) { "`$anchor` must occur once in `$text`" }
      return offset
    }

    private fun step(name: String, change: (Document) -> Unit) {
      result.append(support.dumpStep(file, name, change))
    }

    fun insertAfter(anchor: String, text: String) {
      val offset = offsetOf(anchor) + anchor.length
      step("insert `$text` after `$anchor`") { it.insertString(offset, text) }
    }

    /** Inserts [text] after [anchor] one char at a time, with a commit after each char. */
    fun typeAfter(anchor: String, text: String) {
      val start = offsetOf(anchor) + anchor.length
      for ((index, char) in text.withIndex()) {
        step("type `$char` at ${start + index}") { it.insertString(start + index, char.toString()) }
      }
    }

    /** Deletes [deleted], which starts at the start of [anchor]. */
    fun delete(anchor: String, deleted: String) {
      check(anchor.startsWith(deleted))
      val offset = offsetOf(anchor)
      step("delete `$deleted` at $offset") { it.deleteString(offset, offset + deleted.length) }
    }

    fun replace(old: String, new: String) {
      val offset = offsetOf(old)
      step("replace `$old` with `$new`") { it.replaceString(offset, offset + old.length, new) }
    }
  }

  private fun checkEvents(name: String, text: String, fileName: String = "a.json", steps: Steps.() -> Unit) {
    timeoutRunBlocking(1.minutes) {
      withContext(Dispatchers.EDT) {
        val file = support.configure(text, fileName)
        val result = StringBuilder("--- the text\n${file.text}\n")
        Steps(file, result).steps()
        assertEqualsToFile("the events of $name", File("$TEST_DATA/$name.txt"), result.toString())
      }
    }
  }

  private companion object {
    val TEST_DATA: String = PlatformTestUtil.getCommunityPath() + "/json/backend/tests/testData/reparseEvents"
  }
}
