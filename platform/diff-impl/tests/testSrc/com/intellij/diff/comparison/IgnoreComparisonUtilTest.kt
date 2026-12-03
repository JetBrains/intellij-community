// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.diff.comparison

import com.intellij.diff.DiffTestUtil.INDICATOR
import com.intellij.diff.DiffTestUtil.MANAGER
import com.intellij.diff.DiffTestUtil.assertEquals
import com.intellij.diff.DiffTestUtil.assertOrderedEquals
import com.intellij.diff.DiffTestUtil.assertTrue
import com.intellij.diff.comparison.ComparisonTestUtil.convertLineFragments
import com.intellij.diff.comparison.ComparisonTestUtil.del
import com.intellij.diff.comparison.ComparisonTestUtil.ins
import com.intellij.diff.comparison.ComparisonTestUtil.mod
import com.intellij.diff.diffTestFixture
import com.intellij.diff.fragments.LineFragment
import com.intellij.diff.tools.util.text.LineOffsetsUtil
import com.intellij.diff.util.Range
import com.intellij.openapi.util.Couple
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.junit5.fixture.TestFixtures
import com.intellij.util.IntPair
import org.junit.jupiter.api.Test as JupiterTest
import java.util.BitSet

@TestFixtures
class IgnoreComparisonUtilTest {
  private val diff by diffTestFixture()

  @JupiterTest
  fun testSimple() {
    Test("", "",
         "", "",
         "", "")
      .run()

    Test("X", "Y",
         " ", " ",
         "-", "-")
      .run()

    Test("X", "Y",
         "+", " ",
         " ", "-")
      .run()

    Test("X", "Y",
         " ", "+",
         "-", " ")
      .run()

    Test("X", "Y",
         "+", "+",
         " ", " ")
      .run()

    Test("X", "",
         " ", "",
         "-", "")
      .run()

    Test("X", "",
         "+", "",
         " ", "")
      .run()

    Test("", "Y",
         "", "+",
         "", " ")
      .run()
  }

  @JupiterTest
  fun testSpaces() {
    Test("X Y Z", "A B Z",
         "++   ", "++   ",
         "  -  ", "  -  ")
      .run()

    Test("X Y Z", "A B Z",
         "   ++", "   ++",
         "---  ", "---  ")
      .run()

    Test("X Y Z", "A Y C",
         "++   ", "++   ",
         "    -", "    -")
      .run()

    Test("X Y Z", "A Y C",
         "+++++", "+++++",
         "     ", "     ")
      .run()

    Test("X Y Z", "A B C",
         "+   +", "+   +",
         "-----", "-----")
      .run()

    Test("A Y C", "A B C",
         "+   +", "+   +",
         "  -  ", "  -  ")
      .run()

    Test("A  B", "A B",
         " ++ ", " + ",
         "    ", "   ")
      .run()

    Test("A  B", "A X",
         " ++ ", " + ",
         "   -", "  -")
      .run()

    Test(" A  B", "X B ",
         "+ ++ ", " + +",
         " -   ", "-   ")
      .run()

    Test("A   B", "A B",
         "  +  ", "   ",
         " -   ", "   ")
      .run()

    Test("A   B", "A B",
         "   + ", "   ",
         " --  ", "   ")
      .run()
  }

  @JupiterTest
  fun testTrim() {
    Test("A B_", "",
         "    ", "",
         "----", "")
      .run()

    Test("A B_", "",
         "++++", "",
         "    ", "")
      .run()

    Test("A B_", "",
         "   +", "",
         "----", "")
      .run()

    Test("A B_", "",
         "+++ ", "",
         "----", "")
      .run()

    Test("A B_", "",
         "+  +", "",
         "----", "")
      .run()

    Test("A B_", "",
         "+ ++", "",
         "----", "")
      .run()

    Test("A B_", "",
         " +++", "",
         "----", "")
      .run()

    Test("A_B_C_", "",
         " +++++", "",
         "--    ", "")
      .run()

    Test("A_B_C_", "",
         "++++ +", "",
         "    --", "")
      .run()
  }

  @JupiterTest
  fun testLines() {
    Test("X_", "X_Y_",
         "  ", "    ",
         "  ", "  --")
      .changedLinesNumber(0, 1)
      .run()

    Test("X_", "X_Y_",
         "  ", "  ++",
         "  ", "    ")
      .run()

    Test("X_", "X_Y_",
         "  ", "++  ",
         "- ", "  - ")
      .changedLines(mod(0, 1, 1, 1))
      .run()

    Test("X_Y_", "X_",
         "    ", "  ",
         "  --", "  ")
      .run()

    Test("X_Y_", "X_",
         "  ++", "  ",
         "    ", "  ")
      .run()

    Test("X_Y_Z", "X_B_Z",
         "     ", "     ",
         "  -  ", "  -  ")
      .changedLinesNumber(1, 1)
      .run()

    Test("X_Y_Z", "X_Y_Z",
         "     ", "     ",
         "     ", "     ")
      .run()

    Test("X_Y_Z", "X_Y_Z",
         " + + ", " + + ",
         "     ", "     ")
      .run()

    Test("X_Y_Z", "A_Y_Z",
         "     ", "     ",
         "-    ", "-    ")
      .run()

    Test("X_Y_Z", "A_Y_Z",
         "++   ", "     ",
         "     ", "--   ")
      .changedLines(ins(1, 0, 1))
      .run()

    Test("X_Y_Z", "A_Y_Z",
         "++   ", "++   ",
         "     ", "     ")
      .run()

    Test("X_Y_Z", "A_Y_Z",
         "     ", " ++  ",
         "-    ", "-    ")
      .run()

    Test("X_Y_Z", "X_Y_C",
         "     ", "     ",
         "    -", "    -")
      .run()

    Test("X_Y_Z", "X_Y_C",
         "     ", "    +",
         "    -", "     ")
      .run()

    Test("X_Y_Z", "X_Y_C",
         "    +", "     ",
         "     ", "    -")
      .run()

    Test("X_Y_Z", "X_B_Z",
         "     ", "     ",
         "  -  ", "  -  ")
      .run()

    Test("X_Y_Z", "X_B_Z",
         "  +  ", "  +  ",
         "     ", "     ")
      .run()

    Test("X_Y_Z", "X_B_Z",
         "  +  ", "     ",
         "     ", "  -  ")
      .run()

    Test("X_Y_Z", "X_B_Z",
         "  +  ", "     ",
         "     ", "  -  ")
      .run()
  }

  @JupiterTest
  fun testTrimLines() {
    Test("X_W_Y_W_Z", "X_B_Z",
         " +++ +++ ", " + + ",
         "    -    ", "  -  ")
      .changedLinesNumber(1, 1)
      .run()

    Test("X_W_W_Z", "X_Z",
         " +++++ ", " + ",
         "       ", "   ")
      .changedLinesNumber(0, 0)
      .run()

    Test("X_W 1 W_Y_W 2 W_Z", "X_W 3 W_B_W 4 W_Z",
         "    +       +    ", "    +       +    ",
         "        -        ", "        -        ")
      .changedLinesNumber(1, 1)
      .run()

    Test("X_W W W_Z", "X_W W_ W_Z",
         " + + + + ", " + + ++ + ",
         "         ", "          ")
      .changedLinesNumber(0, 0)
      .run()

    Test("X_W M W_Z", "X_W W_ W_Z",
         " + + + + ", " + + ++ + ",
         "    -    ", "    -     ")
      .changedLinesNumber(1, 2)
      .run()
  }

  @JupiterTest
  fun testNoInnerChanges() {
    Test("X_W_Y_W_Z", "X_B_Z",
         " +++ +++ ", " + + ",
         "    --   ", "  -- ")
      .changedLinesNumber(1, 1)
      .noInnerChanges()
      .run()

    Test("X_W_W_Z", "X_Z",
         " +++++ ", " + ",
         "       ", "   ")
      .changedLinesNumber(0, 0)
      .noInnerChanges()
      .run()

    Test("X_W 1 W_Y_W 2 W_Z", "X_W 3 W_B_W 4 W_Z",
         "    +       +    ", "    +       +    ",
         "        --       ", "        --       ")
      .changedLinesNumber(1, 1)
      .noInnerChanges()
      .run()

    Test("X_W W W_Z", "X_W W_ W_Z",
         " + + + + ", " + + ++ + ",
         "  ------ ", "  ------- ")
      .changedLinesNumber(1, 2)
      .noInnerChanges()
      .run()

    Test("X_W M W_Z", "X_W W_ W_Z",
         " + + + + ", " + + ++ + ",
         "  ------ ", "  ------- ")
      .changedLinesNumber(1, 2)
      .noInnerChanges()
      .run()
  }


  @JupiterTest
  fun `test trim vs trimExpand for inner ranges`() {
    Test("X M Y Z", "A B Y C",
         "+     +", "+     +",
         " --    ", " --    ")
      .run()

    Test("X M Y Z", "A B Y C",
         "  +    ", "  +    ",
         "--    -", "--    -")
      .run()

    Test("X MZ Y Z", "A BZ Y C",
         "  +     ", "  +     ",
         "----   -", "----   -")
      .run()

    Test("ZX M Y Z", "A B Y C",
         " +     +", "+     +",
         "----    ", " --    ")
      .run()

    Test("X Y", "XY",
         " + ", "  ",
         "---", "--")
      .changedLinesNumber(1, 1)
      .run()
  }

  @JupiterTest
  fun `test Java samples`() {
    Test("System . out.println(\"Hello world\");", "System.out.println(\"Hello world\");",
         "      + +            .            .   ", "                   .            .   ",
         "                     .            .   ", "                   .            .   ")
      .changedLinesNumber(0, 0)
      .run()

    Test(" System . out . println(\"Hello  world\") ; ", "System.out.println(\"Hello world\");",
         "+      + +   + +   .                  .  + +", "                   .            .   ",
         "                        .      -      .     ", "                   .            .   ")
      .run()

    Test("import java.util.Random;_import java.util.List;__class Test {_}", "import java.util.List;_import java.util.Timer;__class Foo {_}",
         "+++++++++++++++++++++++++++++++++++++++++++++++++              ", "++++++++++++++++++++++++++++++++++++++++++++++++             ",
         "                                                       ----    ", "                                                      ---    ")
      .changedLinesNumber(1, 1)
      .run()

    Test("final_int x = 0;", "final int Y = 0;",
         "     +   + + +  ", "     +   + + +  ",
         "          -     ", "          -     ")
      .changedLinesNumber(2, 1)
      .changedLines(mod(0, 0, 2, 1))
      .run()

    Test("int X = 0;", "intX = 0;",
         "   + + +  ", "    + +  ",
         "-----     ", "----     ")
      .changedLinesNumber(1, 1)
      .run()

    Test("import xx.x;_import xx.y;_import xx.z;", "import xx.x;_// import xx.y;_import xx.z;",
         "++++++++++++++++++++++++++++++++++++++", "+++++++++++++               +++++++++++++",
         "                                      ", "             ----------------            ")
      .changedLinesNumber(0, 1)
      .run()

    Test("import xx.x;_import xx.y;_import xx.z;_import xx.a;", "//import xx.x;_import xx.y;_import xx.z;_//import xx.a;",
         "+++++++++++++++++++++++++++++++++++++++++++++++++++", "              +++++++++++++++++++++++++++              ",
         "                                                   ", "---------------                          --------------")
      .changedLinesNumber(0, 2)
      .run()

    Test("foo();_bar 'text';", "foo();_// TODO: bar 'text'",
         "          +       ", "      ++++++++++++++++++++",
         "       -----------", "                          ")
      .changedLines(del(1, 2, 1))
      .changedLinesNumber(1, 0)
      .run()

    Test("import x.A;_import x.B;_import x.C;__@C_class Test { }_", "import x.B;__@x.C_class Test {}_",
         "+++++++++++++++++++++++++++++++++++++  +     +    + + +", "+++++++++++++    +     +    +  +",
         "                                                       ", "              --                ")
      .changedLinesNumber(1, 1)
      .changedLines(mod(4, 2, 1, 1))
      .run()
  }

  @JupiterTest
  fun `test Java bad samples`() {
    //TODO

    Test("System.out.println (\"Hello  world\");", "System.out.println(\"Hello world\");",
         "              .   +               .   ", "                   .            .   ",
         "                  - .      -      .   ", "                   .            .   ")
      .run()

    Test("private static final Cleaner NOP = () -> { };_", "private static final Cleaner NOP = () -> { _ };_",
         "       +      +     +       +   + +  +  + +  +", "       +      +     +       +   + +  +  + +++  +",
         "                                           -- ", "                                             -- ")
      .run()

    Test("private static final Cleaner NOP = () -> { };", "private static final Cleaner NOP = () -> { _ };",
         "       +      +     +       +   + +  +  + +  ", "       +      +     +       +   + +  +  + +++  ",
         "                                             ", "                                               ")
      .run()
  }

  @JupiterTest
  fun `test explicit blocks`() {
    Test("X_a_Y_b_Z", "X_a 1 c_Y_b 1 c_Z",
         "         ", "   +++     +++   ",
         "         ", "      -          ")
      .ranged(Range(1, 2, 1, 2))
      .changedLinesNumber(1, 1)
      .run()

    Test("X_a_Y_b_Z", "X_a 1 c_Y_b 1 c_Z",
         "         ", "   ++++    +++   ",
         "         ", "                 ")
      .ranged(Range(1, 2, 1, 2))
      .changedLinesNumber(0, 0)
      .run()

    Test("X_a_Y_b_Z", "X_a 1 c_Y_b 1 c_Z",
         "         ", "              +  ",
         "         ", "           ---   ")
      .ranged(Range(3, 4, 3, 4))
      .changedLinesNumber(1, 1)
      .run()

    Test("X_a_Y_b_Z", "X_a 1 c_Y_b 1 c_Z",
         "         ", "              +  ",
         "  -      ", "          ----   ")
      .ranged(Range(1, 2, 3, 4))
      .changedLinesNumber(1, 1)
      .run()

    Test("X_a_Y_b_Z", "Y_b 1 c_Z",
         "         ", "      +  ",
         "         ", "   ---   ")
      .ranged(Range(3, 4, 1, 2))
      .changedLinesNumber(1, 1)
      .run()

    Test("X_a_Y_b_Z", "Y_c_d_b_Z",
         "         ", "  ++++   ",
         "         ", "         ")
      .ranged(Range(3, 4, 1, 4))
      .changedLinesNumber(0, 0)
      .run()

    Test("X_a_Y_Z", "Y_c_d_Z",
         "       ", "  ++++ ",
         "       ", "       ")
      .ranged(Range(3, 3, 1, 3))
      .changedLinesNumber(0, 0)
      .run()


    Test("X_a_Y_Z", "Y_c_d_Z",
         "       ", "       ",
         "       ", "  ---- ")
      .ranged(Range(3, 3, 1, 3))
      .changedLinesNumber(0, 2)
      .run()

    Test("X_W 1 W_Y_W 2 W_Z", "X_W 3 W_B_W 4 W_Z",
         "    +       +    ", "    +       +    ",
         "        --       ", "        --       ")
      .ranged(Range(2, 4, 2, 4))
      .changedLinesNumber(1, 1)
      .noInnerChanges()
      .run()

    Test("X_W 1 W_Y_W 2 W_Z", "X_W 3 W_B_W 4 W_Z",
         "    +       +    ", "    +       +    ",
         "        --       ", "        --       ")
      .ranged(Range(1, 5, 1, 5))
      .changedLinesNumber(1, 1)
      .noInnerChanges()
      .run()

    Test("X_W 1 W_Y_W 2 W_Z", "X_W 3 W_B_W 4 W_Z",
         "    +       +    ", "    +       +    ",
         "                 ", "                 ")
      .ranged(Range(1, 2, 3, 4))
      .changedLinesNumber(0, 0)
      .noInnerChanges()
      .run()

    Test("X_a Y_Z", "Y_aY_Z",
         "   + + ", "    + ",
         "  ---  ", "  --  ")
      .ranged(Range(1, 2, 1, 2))
      .changedLinesNumber(1, 1)
      .run()

    Test("X_a Y_Z", "X_aY_Z",
         "   + + ", "    + ",
         "  ---  ", "  --  ")
      .ranged(Range(1, 2, 1, 2))
      .changedLinesNumber(1, 1)
      .run()
  }

  private inner class Test(val input1: String, val input2: String,
                           ignored1: String, ignored2: String,
                           result1: String, result2: String) {
    val ignored1: String = ignored1.filterNot { it == '.' }
    val ignored2: String = ignored2.filterNot { it == '.' }
    val result1: String = result1.filterNot { it == '.' }
    val result2: String = result2.filterNot { it == '.' }

    private var innerPolicy = InnerFragmentsPolicy.WORDS
    private var changedLinesNumber: IntPair? = null
    private var range: Range? = null
    private var changedLines: List<Couple<IntPair>>? = null

    fun noInnerChanges(): Test {
      innerPolicy = InnerFragmentsPolicy.NONE
      return this
    }

    fun changedLinesNumber(lines1: Int, lines2: Int): Test {
      changedLinesNumber = IntPair(lines1, lines2)
      return this
    }

    fun ranged(range: Range): Test {
      this.range = range
      return this
    }

    fun changedLines(vararg expected: Couple<IntPair>): Test {
      changedLines = listOf(*expected)
      return this
    }

    fun run() {
      assertEquals(input1.length, ignored1.length)
      assertEquals(input1.length, result1.length)
      assertEquals(input2.length, ignored2.length)
      assertEquals(input2.length, result2.length)

      val text1 = parseText(input1)
      val text2 = parseText(input2)

      val ignoredRanges1 = parseIgnored(ignored1)
      val ignoredRanges2 = parseIgnored(ignored2)

      val ignored1 = ComparisonManagerImpl.collectIgnoredRanges(ignoredRanges1)
      val ignored2 = ComparisonManagerImpl.collectIgnoredRanges(ignoredRanges2)

      val lineOffsets1 = LineOffsetsUtil.create(text1)
      val lineOffsets2 = LineOffsetsUtil.create(text2)

      val result = if (range != null) {
        MANAGER.compareLinesWithIgnoredRanges(range!!, text1, text2, lineOffsets1, lineOffsets2, ignored1, ignored2, innerPolicy, INDICATOR)
      }
      else {
        MANAGER.compareLinesWithIgnoredRanges(text1, text2, lineOffsets1, lineOffsets2, ignored1, ignored2, innerPolicy, INDICATOR)
      }

      val expected = Couple(parseExpected(result1), parseExpected(result2))
      val actual = parseActual(result)
      assertEquals(expected, actual)

      if (changedLinesNumber != null) {
        val actualLines = countChangedLines(result)
        assertEquals(changedLinesNumber, actualLines)
      }

      if (changedLines != null) {
        val actualChangedLines = convertLineFragments(result)
        assertOrderedEquals(changedLines!!, actualChangedLines)
      }
    }
  }

  private fun parseText(input: String): String {
    return input.replace('_', '\n')
  }

  private fun parseIgnored(ignored: String): List<TextRange> {
    assertTrue(ignored.find { it != ' ' && it != '+' } == null)

    val result = ArrayList<TextRange>()
    ignored.forEachIndexed { index, c ->
      if (c == '+') result += TextRange(index, index + 1)
    }
    return result
  }

  private fun parseExpected(result: String): BitSet {
    assertTrue(result.find { it != ' ' && it != '-' } == null)

    val set = BitSet()
    result.forEachIndexed { index, c ->
      if (c == '-') set.set(index)
    }
    return set
  }

  private fun parseActual(result: List<LineFragment>): Couple<BitSet> {
    val set1 = BitSet()
    val set2 = BitSet()
    result.forEach { fragment ->
      val inner = fragment.innerFragments
      if (inner == null) {
        set1.set(fragment.startOffset1, fragment.endOffset1)
        set2.set(fragment.startOffset2, fragment.endOffset2)
      }
      else {
        inner.forEach { inner ->
          set1.set(fragment.startOffset1 + inner.startOffset1, fragment.startOffset1 + inner.endOffset1)
          set2.set(fragment.startOffset2 + inner.startOffset2, fragment.startOffset2 + inner.endOffset2)
        }
      }
    }
    return Couple(set1, set2)
  }

  private fun countChangedLines(result: List<LineFragment>): IntPair {
    var count1 = 0
    var count2 = 0
    result.forEach {
      count1 += it.endLine1 - it.startLine1
      count2 += it.endLine2 - it.startLine2
    }
    return IntPair(count1, count2)
  }
}