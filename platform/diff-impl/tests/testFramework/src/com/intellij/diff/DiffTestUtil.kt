// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.diff

import com.intellij.diff.comparison.CancellationChecker
import com.intellij.diff.comparison.ComparisonManagerImpl
import com.intellij.diff.fragments.LineFragment
import com.intellij.diff.tools.util.base.HighlightPolicy
import com.intellij.diff.tools.util.base.IgnorePolicy
import com.intellij.diff.tools.util.base.TextDiffSettingsHolder
import com.intellij.diff.tools.util.text.SimpleTextDiffProvider
import com.intellij.diff.util.DiffUtil
import com.intellij.diff.util.Range
import com.intellij.diff.util.ThreeSide
import com.intellij.openapi.editor.Document
import com.intellij.openapi.progress.DumbProgressIndicator
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.LocalFilePath
import com.intellij.util.text.CharSequenceSubSequence
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions
import org.opentest4j.AssertionFailedError
import java.util.BitSet

/**
 * The static helpers of the diff tests: the assertions, the parsers of the test text, and the shared comparison objects.
 *
 * The assertions take the message as the last parameter, as the companion of [DiffTestCase] did.
 * A test imports each helper by name, for example `import com.intellij.diff.DiffTestUtil.assertEquals`.
 * [diffTestFixture] holds the random generator of the auto tests.
 */
@TestOnly
object DiffTestUtil {
  @JvmField
  val CANCELLATION: CancellationChecker = CancellationChecker.EMPTY

  @JvmField
  val INDICATOR: ProgressIndicator = DumbProgressIndicator.INSTANCE

  @JvmField
  val MANAGER: ComparisonManagerImpl = ComparisonManagerImpl()

  const val chSmile: String = "😂"
  const val chGun: String = "🔫"
  const val chMan: String = "🧒"
  const val chFace: String = "🤫"

  //
  // Misc
  //

  @JvmStatic
  fun getLineCount(document: Document): Int {
    return DiffUtil.getLineCount(document)
  }

  @JvmStatic
  fun createFilePath(path: String): LocalFilePath = LocalFilePath(path, path.endsWith('/') || path.endsWith('\\'))

  @JvmStatic
  fun compareExplicitBlocks(
    text1: CharSequence, text2: CharSequence, ranges: List<Range>,
    highlightPolicy: HighlightPolicy, ignorePolicy: IgnorePolicy,
  ): List<LineFragment> {
    val settings = TextDiffSettingsHolder.TextDiffSettings()
    settings.highlightPolicy = highlightPolicy
    settings.ignorePolicy = ignorePolicy

    val disposable = Disposer.newDisposable()
    try {
      val diffProvider = SimpleTextDiffProvider(settings, Runnable {}, disposable)
      return diffProvider.compare(text1, text2, ranges, INDICATOR)!!.flatten()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  //
  // Assertions
  //

  @JvmStatic
  @JvmOverloads
  fun assertTrue(actual: Boolean, message: String = "") {
    Assertions.assertTrue(actual, message)
  }

  @JvmStatic
  @JvmOverloads
  fun assertFalse(actual: Boolean, message: String = "") {
    Assertions.assertFalse(actual, message)
  }

  @JvmStatic
  @JvmOverloads
  fun assertEquals(expected: Any?, actual: Any?, message: String = "") {
    Assertions.assertEquals(expected, actual, message)
  }

  @JvmStatic
  @JvmOverloads
  fun assertEquals(expected: CharSequence?, actual: CharSequence?, message: String = "") {
    if (!StringUtil.equals(expected, actual)) throw AssertionFailedError(message, expected?.toString(), actual?.toString())
  }

  @JvmStatic
  fun assertEqualsCharSequences(chunk1: CharSequence, chunk2: CharSequence, ignoreSpaces: Boolean, skipLastNewline: Boolean) {
    if (skipLastNewline && !ignoreSpaces) {
      assertTrue(StringUtil.equals(chunk1, chunk2) ||
                 StringUtil.equals(stripNewline(chunk1), chunk2) ||
                 StringUtil.equals(chunk1, stripNewline(chunk2)),
                 "Text1: '$chunk1', Text2: '$chunk2'")
    }
    else {
      assertTrue(isEqualsCharSequences(chunk1, chunk2, ignoreSpaces), "Text1: '$chunk1', Text2: '$chunk2'")
    }
  }

  @JvmStatic
  fun assertNotEqualsCharSequences(chunk1: CharSequence, chunk2: CharSequence, ignoreSpaces: Boolean, skipLastNewline: Boolean) {
    if (skipLastNewline && !ignoreSpaces) {
      assertTrue(!StringUtil.equals(chunk1, chunk2) ||
                 !StringUtil.equals(stripNewline(chunk1), chunk2) ||
                 !StringUtil.equals(chunk1, stripNewline(chunk2)))
    }
    else {
      assertFalse(isEqualsCharSequences(chunk1, chunk2, ignoreSpaces))
    }
  }

  @JvmStatic
  fun isEqualsCharSequences(chunk1: CharSequence, chunk2: CharSequence, ignoreSpaces: Boolean): Boolean {
    if (ignoreSpaces) {
      return StringUtil.equalsIgnoreWhitespaces(chunk1, chunk2)
    }
    else {
      return StringUtil.equals(chunk1, chunk2)
    }
  }

  /**
   * Compares the elements in the order of iteration, with their `equals`.
   */
  @JvmStatic
  @JvmOverloads
  fun assertOrderedEquals(expected: Collection<*>, actual: Collection<*>, message: String = "") {
    Assertions.assertEquals(expected.toList(), actual.toList(), message)
  }

  @JvmStatic
  @JvmOverloads
  fun assertSetsEquals(expected: BitSet, actual: BitSet, message: String = "") {
    val sb = StringBuilder(message)
    sb.append(": \"")
    for (i in 0..actual.length()) {
      sb.append(if (actual[i]) '-' else ' ')
    }
    sb.append('"')
    val fullMessage = sb.toString()

    Assertions.assertEquals(expected, actual, fullMessage)
  }

  //
  // Parsing
  //

  @JvmStatic
  fun textToReadableFormat(text: CharSequence?): String {
    if (text == null) return "null"
    return "\"" + text.toString().replace('\n', '*').replace('\t', '+') + "\""
  }

  @JvmStatic
  fun parseSource(string: CharSequence): String = string.toString().replace('_', '\n')

  @JvmStatic
  fun parseMatching(matching: String, text: Document): BitSet {
    val pattern = matching.filterNot { it == '.' }
    assertEquals(pattern.length, text.charsSequence.length)

    val set = BitSet()
    pattern.forEachIndexed { i, c -> if (c != ' ') set.set(i) }
    return set
  }

  @JvmStatic
  fun parseLineMatching(matching: String, document: Document): BitSet {
    return parseLineMatching(matching, document.charsSequence)
  }

  @JvmStatic
  fun parseLineMatching(matching: String, text: CharSequence): BitSet {
    assertEquals(matching.length, text.length)

    val lines1 = matching.split('_', '*')
    val lines2 = text.split('\n')
    assertEquals(lines1.size, lines2.size)
    for (i in lines1.indices) {
      assertEquals(lines1[i].length, lines2[i].length, "line $i")
    }


    val set = BitSet()

    var index = 0
    var lineNumber = 0
    while (index < matching.length) {
      var end = matching.indexOfAny(listOf("_", "*"), index) + 1
      if (end == 0) end = matching.length

      val line = matching.subSequence(index, end)
      if (line.find { it != ' ' && it != '_' } != null) {
        assert(!line.contains(' '))
        set.set(lineNumber)
      }
      lineNumber++
      index = end
    }

    return set
  }

  private fun stripNewline(text: CharSequence): CharSequence? {
    return when (StringUtil.endsWithChar(text, '\n')) {
      true -> CharSequenceSubSequence(text, 0, text.length - 1)
      false -> null
    }
  }

  //
  // Helpers
  //

  open class Trio<out T>(val data1: T, val data2: T, val data3: T) {
    companion object {
      fun <V> from(f: (ThreeSide) -> V): Trio<V> = Trio(f(ThreeSide.LEFT), f(ThreeSide.BASE), f(ThreeSide.RIGHT))
    }

    fun <V> map(f: (T) -> V): Trio<V> = Trio(f(data1), f(data2), f(data3))

    fun <V> map(f: (T, ThreeSide) -> V): Trio<V> = Trio(f(data1, ThreeSide.LEFT), f(data2, ThreeSide.BASE), f(data3, ThreeSide.RIGHT))

    fun forEach(f: (T, ThreeSide) -> Unit) {
      f(data1, ThreeSide.LEFT)
      f(data2, ThreeSide.BASE)
      f(data3, ThreeSide.RIGHT)
    }

    @Suppress("UNCHECKED_CAST")
    operator fun invoke(side: ThreeSide): T = side.select(data1, data2, data3) as T

    override fun toString(): String {
      return "($data1, $data2, $data3)"
    }

    override fun equals(other: Any?): Boolean {
      return other is Trio<*> && other.data1 == data1 && other.data2 == data2 && other.data3 == data3
    }

    override fun hashCode(): Int {
      var h = 0
      if (data1 != null) h = h * 31 + data1.hashCode()
      if (data2 != null) h = h * 31 + data2.hashCode()
      if (data3 != null) h = h * 31 + data3.hashCode()
      return h
    }
  }
}
