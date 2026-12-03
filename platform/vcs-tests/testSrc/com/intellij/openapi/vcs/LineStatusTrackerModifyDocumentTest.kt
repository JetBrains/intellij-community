// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs

import com.intellij.openapi.vcs.LineStatusTrackerTestUtil.parseInput
import com.intellij.openapi.vcs.ex.Range
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class LineStatusTrackerModifyDocumentTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by lineStatusTrackerFixture(projectFixture)

  @Test
  fun testInitialEmpty(): Unit = fixture.runTest {
    test("", "") {
      assertRanges()
      compareRanges()
    }
  }

  @Test
  fun testInitialEquals(): Unit = fixture.runTest {
    test("1234_2345_3456",
         "1234_2345_3456") {
      assertRanges()
      compareRanges()
    }
  }

  @Test
  fun testInitialInsertion(): Unit = fixture.runTest {
    test("1234_2345_3456",
         "1234_3456") {
      assertRanges(Range(1, 2, 1, 1))
      compareRanges()
    }
  }

  @Test
  fun testInitialDeletion(): Unit = fixture.runTest {
    test("1234_3456", "1234_2345_3456") {
      assertRanges(Range(1, 1, 1, 2))
      compareRanges()
    }
  }

  @Test
  fun testInitialModification1(): Unit = fixture.runTest {
    test("1234_x_3456", "1234_2345_3456") {
      assertRanges(Range(1, 2, 1, 2))
      compareRanges()
    }
  }

  @Test
  fun testInitialModification2(): Unit = fixture.runTest {
    test("1_3_4_5_6_7", "1_2_3_5_6_12") {
      assertRanges(Range(1, 1, 1, 2),
                   Range(2, 3, 3, 3),
                   Range(5, 6, 5, 6))
      compareRanges()
    }
  }

  @Test
  fun testInitialHeuristic(): Unit = fixture.runTest {
    test("1234567__1234567__1234567__1234567",
         "1234567__XXXXXX__1234567__XXXXXX__1234567__XXXXXX__1234567") {
      assertRanges(Range(2, 2, 2, 4),
                   Range(4, 4, 6, 8),
                   Range(6, 6, 10, 12))
      compareRanges()
    }
  }

  @Test
  fun testSimpleInsert(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      "12".insertAfter("a")
      assertRanges(Range(0, 1, 0, 1))
      compareRanges()
    }
  }

  @Test
  fun testUndo(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      "1234_23".insertAfter("a")
      assertRanges(Range(1, 2, 1, 2))
      compareRanges()

      "a".delete()
      compareRanges()
    }
  }

  @Test
  fun testLineEndBeforeModification(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      "1234_2".insertAfter("a")
      assertRanges(Range(1, 2, 1, 2))
      compareRanges()

      "1234_".insertAfter("_")
      assertRanges(Range(1, 3, 1, 2))
      compareRanges()
    }
  }

  @Test
  fun testLineEndBeforeModification2(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      "1234_2".insertAfter("a")
      compareRanges()

      "1234".insertAfter("_")
      compareRanges()
    }
  }

  @Test
  fun testInsertDoubleEnterAtEnd(): Unit = fixture.runTest {
    test("1") {
      "1".insertAfter("_")
      compareRanges()

      "1_".insertAfter("_")
      compareRanges()
    }
  }

  @Test
  fun testSimpleInsertAndWholeReplace(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      "12".insertAfter("a")
      compareRanges()

      replaceWholeText(" ")
      compareRanges()
    }
  }

  @Test
  fun testSimpleInsert2(): Unit = fixture.runTest {
    test("1_2_3_4_5") {
      "2_".insertAfter("a")
      compareRanges()
    }
  }

  @Test
  fun testSimpleInsertToEmpty(): Unit = fixture.runTest {
    test("") {
      insertAtStart("a")
      compareRanges()
    }
  }

  @Test
  fun testDoubleSimpleInsert(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      "12".insertAfter("a")
      compareRanges()

      "12".insertAfter("a")
      compareRanges()
    }
  }

  @Test
  fun testInsertEnter(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      "12".insertAfter("_")
      compareRanges()
    }
  }

  @Test
  fun testSimpleInsertAndEnterToEmpty(): Unit = fixture.runTest {
    test("") {
      insertAtStart("a")
      compareRanges()

      "a".insertAfter("_")
      compareRanges()
    }
  }

  @Test
  fun testInsertEnterAtEnter(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      "1234".insertAfter("_")
      compareRanges()
    }
  }


  @Test
  fun testInsertEnterAtEnterAndSimpleInsert(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      "1234".insertAfter("_")
      compareRanges()

      "1234_".insertAfter("a")
      compareRanges()
    }
  }

  @Test
  fun testInsertDoubleEnterAtEnters(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      "1234".insertAfter("_")
      compareRanges()

      "2345".insertAfter("_")
      compareRanges()
    }
  }

  @Test
  fun testInsertEnterAndSpaceAfterEnter(): Unit = fixture.runTest {
    test("12345_12345_12345") {
      (1 th "12345").insertAfter("_ ")
      compareRanges()
    }
  }

  @Test
  fun testInsertEnterAndDeleteEnter1(): Unit = fixture.runTest {
    test("12345_12345_12345") {
      (1 th "12345").insertAfter("_")
      compareRanges()

      (1 th "_").delete()
      compareRanges()
    }
  }

  @Test
  fun testInsertEnterAndDeleteEnter2(): Unit = fixture.runTest {
    test("12345_12345_12345") {
      (1 th "12345").insertAfter("_")
      compareRanges()

      (2 th "_").delete()
      compareRanges()
    }
  }

  @Test
  fun testSimpleDelete(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      (1 th "3").delete()
      compareRanges()
    }
  }

  @Test
  fun testDeleteLine(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      "1234_".delete()
      compareRanges()
    }
  }

  @Test
  fun testDoubleDelete(): Unit = fixture.runTest {
    test("1234_2345_3456") {
      (1 th "3").delete()
      compareRanges()

      (1 th "4").delete()
      compareRanges()
    }
  }

  @Test
  fun testDeleteEnter(): Unit = fixture.runTest {
    test("12345_23456_34567") {
      (1 th "_").delete()
      compareRanges()
    }
  }

  @Test
  fun testDeleteDoubleEnter(): Unit = fixture.runTest {
    test("12345__23456_34567") {
      (1 th "_").delete()
      compareRanges()
    }
  }

  @Test
  fun testDoubleInsertToClass(): Unit = fixture.runTest {
    test("class A{__}") {
      "class A{_".insertAfter("a")
      compareRanges()

      "class A{_a".insertAfter("a")
      compareRanges()
    }
  }

  @Test
  fun testInsertSymbolAndEnterToClass(): Unit = fixture.runTest {
    test("class A{__}") {
      "class A{_".insertAfter("a")
      compareRanges()

      "class A{_a".insertAfter("_")
      compareRanges()
    }
  }

  @Test
  fun testMultiLineReplace2(): Unit = fixture.runTest {
    test("012a_012b_012c") {
      "_012b".replace("_x_y_z")
      compareRanges()
    }
  }

  @Test
  fun testChangedLines1(): Unit = fixture.runTest {
    test("class A{_x_a_b_c_}",
         "class A{_1_x_2_}") {
      compareRanges()
    }
  }

  @Test
  fun testMultiLineReplace1(): Unit = fixture.runTest {
    test("012a_012b_012c_012d_012e") {
      ("0" `in` "012b").replace("a")
      compareRanges()

      "_a12b_012c".replace("_x")
      compareRanges()
    }
  }

  @Test
  fun testInsertAndModify(): Unit = fixture.runTest {
    test("a_b_c_d") {
      "a_b".insertAfter("_")
      compareRanges()

      "a_b_".insertAfter("_")
      compareRanges()

      "a_b___".insertAfter(" ")
      compareRanges()
    }
  }

  @Test
  fun testRangesShouldMerge(): Unit = fixture.runTest {
    test("1_2_3_4") {
      "1".insertAfter("1")
      compareRanges()

      "3".insertAfter("3")
      compareRanges()

      "11_".insertAfter("2")
      compareRanges()
    }
  }

  @Test
  fun testShiftRangesAfterChange(): Unit = fixture.runTest {
    test("1_2_3_4") {
      "4".insertAfter("4")
      compareRanges()

      insertAtStart("_")
      compareRanges()

      insertAtStart("_")
      compareRanges()

      insertAtStart("_")
      compareRanges()
    }
  }

  @Test
  fun testInsertBeforeChange(): Unit = fixture.runTest {
    test("   11_   3 _   44_   55_   6_   7_   88_   ",
         "   1_   2_   3 _   4_   5_   6_   7_   8_   ") {
      "11_   ".insertAfter("3")
      assertTextContentIs("   11_   33 _   44_   55_   6_   7_   88_   ")
      compareRanges()

      "11_   ".insertAfter("aaa_bbbbbbbb_cccc_dddd")
      compareRanges()
    }
  }

  @Test
  fun testUndoDeletion(): Unit = fixture.runTest {
    test("1_2_3_4_5_6_7_") {
      "3_".delete()
      assertTextContentIs("1_2_4_5_6_7_")
      compareRanges()

      "2_".insertAfter("3_")
      compareRanges()
    }
  }

  @Test
  fun testUndoDeletion2(): Unit = fixture.runTest {
    test("1_2_3_4_5_6_7_") {
      "_3".delete()
      assertTextContentIs("1_2_4_5_6_7_")
      compareRanges()

      "2_".insertAfter("_3")
      compareRanges()
    }
  }

  @Test
  fun testSRC17123(): Unit = fixture.runTest {
    test(
      "package package;_" +
      "_" +
      "public class Class3 {_" +
      "    public int i1;_" +
      "    public int i2;_" +
      "    public int i3;_" +
      "    public int i4;_" +
      "_" +
      "    public static void main(String[] args) {_" +
      "_" +
      "    }_" +
      "}"
    ) {
      "_    public int i1;".delete()
      compareRanges()

      assertTextContentIs(
        "package package;_" +
        "_" +
        "public class Class3 {_" +
        "    public int i2;_" +
        "    public int i3;_" +
        "    public int i4;_" +
        "_" +
        "    public static void main(String[] args) {_" +
        "_" +
        "    }_" +
        "}")

      ("_" +
       "    public int i2;_" +
       "    public int i3;_" +
       "    public int i4;_" +
       "_" +
       "    public static void main(String[] args) {_" +
       "_" +
       "    }_" +
       "}").delete()
      compareRanges()

      "{".delete()
      compareRanges()
    }
  }

  @Test
  fun testUnexpetedDeletedRange(): Unit = fixture.runTest {
    test("    public class_    bbb_") {
      "    public class_".insertAfter("    _")
      assertTextContentIs("    public class_    _    bbb_")
      compareRanges()

      ("    " after "public class_").delete()
      assertTextContentIs("    public class__    bbb_")
      compareRanges()

      "    public class__".insertAfter("    _")
      assertTextContentIs("    public class__    _    bbb_")
      compareRanges()

      ("    " after "public class__").delete()
      assertTextContentIs("    public class___    bbb_")
      compareRanges()

      "public".delete()
      assertTextContentIs("     class___    bbb_")
      compareRanges()

      " class___".insertBefore("p")
      assertTextContentIs("    p class___    bbb_")
      compareRanges()

      "    p".insertAfter("r")
      assertTextContentIs("    pr class___    bbb_")
      compareRanges()

      "    pr".insertAfter("i")
      assertTextContentIs("    pri class___    bbb_")
      compareRanges()
    }
  }

  @Test
  fun testSrc29814(): Unit = fixture.runTest {
    test("111_222_333_") {
      "111_222_333_".delete()
      assertTextContentIs("")
      compareRanges()

      insertAtStart("222_")
      compareRanges()

      "222_".delete()
      compareRanges()

      insertAtStart("111_222_333_")
      compareRanges()
    }
  }

  @Test
  fun testDeletingTwoMethods(): Unit = fixture.runTest {
    val part1 = "class Foo {_  public void method1() {_    // something_  }__"
    val part2 = "  public void method2() {_    // something_  }__  public void method3() {_    // something_  }_"
    val part3 = "_  public void method4() {_    // something_  }_}"

    test(part1 + part2 + part3) {
      (part2).delete()
      assertTextContentIs(part1 + part3)
      assertRanges(Range(5, 5, 5, 12))

      ("_" at !part1.length - (part1.length + 1)).delete()
      compareRanges()
    }
  }

  @Test
  fun testBug1(): Unit = fixture.runTest {
    test("1_2_3_4_") {
      "3_".delete()
      compareRanges()

      "1_2".insertAfter("X")
      compareRanges()
    }
  }

  @Test
  fun testBug2(): Unit = fixture.runTest {
    test("1_2_3_4_5_6_") {
      "3_".delete()
      compareRanges()

      "6_".delete()
      compareRanges()

      "1_2_".insertAfter("3_8_")
      compareRanges()
    }
  }

  @Test
  fun testBug3(): Unit = fixture.runTest {
    test("__00_556_") {
      "0_5".delete()
      "_05".delete()
      "_6".delete()
      insertAtStart("__32_")
      "_32".delete()
    }
  }

  @Test
  fun testBug4(): Unit = fixture.runTest {
    test("_5_30_5240_32_46____51530__") {
      "_5_".insertAfter("40_1_2")
      "0_5240_32_46___".delete()
      "5_40".delete()
      "__1_23_51".insertAfter("30__23")
      "1_23_5130".delete()
    }
  }

  @Test
  fun testBug5(): Unit = fixture.runTest {
    test("_") {
      insertAtStart("__6406")
      ("_" at !1 - 2).delete()
      ("_" at !0 - 1).insertAfter("_11_5")
      "__1".insertAfter("130")
      "__11301_".insertAfter("3")
      "56406".replace("4__56_21_")
      "1301_34__56_21".replace(" 60246")
      "__1 602".insertAfter("01511")
      "__1 60201".insertAfter("2633_33")
      "5".delete()
      "3114".delete()
      "602012633_3".delete()
      ("1" at !2 - 3).replace("_34__310_")
      ("_" at !2 - 3).delete()
      "0_".delete()
      ("_" at !0 - 1).insertAfter("051")

      assertTextContentIs("_051_34__31 6__")
    }
  }

  @Test
  fun testTrimSpaces1(): Unit = fixture.runTest {
    test("a _b _c ") {
      insertAtStart("x")
      stripTrailingSpaces()

      rollbackLine(0)

      stripTrailingSpaces()
      assertTextContentIs("a _b _c ")
    }
  }

  @Test
  fun testTrimSpaces2(): Unit = fixture.runTest {
    test("a _b _c ") {
      insertAtStart("x")
      stripTrailingSpaces()
      assertTextContentIs("xa_b _c ")
    }
  }

  @Test
  fun testTrimSpaces3(): Unit = fixture.runTest {
    test("a _b _c ") {
      "a _b _".insertAfter("x")
      insertAtStart("x")
      stripTrailingSpaces()

      rollbackLine(2)

      stripTrailingSpaces()
      assertTextContentIs("xa_b _c ")
    }
  }

  @Test
  fun testInsertion1(): Unit = fixture.runTest {
    test("X_X_X_") {
      insertAtStart("X_")
      assertRanges(Range(0, 1, 0, 0))
    }
  }

  @Test
  fun testInsertion2(): Unit = fixture.runTest {
    test("X_X_X_") {
      (1 th "X_").insertAfter("X_")
      assertRanges(Range(1, 2, 1, 1))
    }
  }

  @Test
  fun testInsertion3(): Unit = fixture.runTest {
    test("X_X_X_") {
      (2 th "X_").insertAfter("X_")
      assertRanges(Range(2, 3, 2, 2))
    }
  }

  @Test
  fun testInsertion4(): Unit = fixture.runTest {
    test("X_X_X_") {
      (3 th "X_").insertAfter("X_")
      assertRanges(Range(3, 4, 3, 3))
    }
  }

  @Test
  fun testInsertion5(): Unit = fixture.runTest {
    test("Z_X_X_") {
      "Z".replace("Y")
      "Y_".insertAfter("X_")
      assertRanges(Range(0, 2, 0, 1))
    }
  }

  @Test
  fun testInsertion6(): Unit = fixture.runTest {
    test("X_X_X_") {
      (1 th "X").replace("Y")
      "Y_X_".insertAfter("X_")
      assertRanges(Range(0, 1, 0, 1), Range(2, 3, 2, 2))
    }
  }

  @Test
  fun testInsertion7(): Unit = fixture.runTest {
    test("X_X_X_") {
      (1 th "X").replace("Y")
      "Y_X_X_".insertAfter("X_")
      assertRanges(Range(0, 1, 0, 1), Range(3, 4, 3, 3))
    }
  }

  @Test
  fun testInsertion8(): Unit = fixture.runTest {
    test("X_X_X_") {
      (3 th "X").replace("Y")
      assertRanges(Range(2, 3, 2, 3))
    }
  }

  @Test
  fun testInsertion9(): Unit = fixture.runTest {
    test("X_X_X") {
      (3 th "X").replace("Y")
      assertRanges(Range(2, 3, 2, 3))
    }
  }

  @Test
  fun testWhitespaceChanges(): Unit = fixture.runTest {
    test("AAAAA_ _BBBBB_CCCCC_DDDDD_EEEEE_") {
      " _BBBBB_CCCCC_DDDDD_EEEEE".replace("  BBBBB_  CCCCC_  DDDDD_  EEEEE_ ")

      assertRanges(Range(1, 6, 1, 6))
    }
  }

  @Test
  fun testWhitespaceBlockMerging1(): Unit = fixture.runTest {
    test("A_B_C_D_E_") {
      "A".replace("C_D_E")
      (2 th "C_D_E_").delete()
      assertTextContentIs("C_D_E_B_")
      assertRanges(Range(0, 3, 0, 1), Range(4, 4, 2, 5))
    }
  }

  @Test
  fun testWhitespaceBlockMerging2(): Unit = fixture.runTest {
    test("A_ _C_D_E_") {
      "A".replace("C_D_E")
      (2 th "C_D_E_").delete()
      assertTextContentIs("C_D_E_ _")
      assertRanges(Range(0, 0, 0, 2), Range(3, 4, 5, 5))
    }
  }

  @Test
  fun testWhitespaceBlockMerging3(): Unit = fixture.runTest {
    test("A_ _ _ _ _ _CCCCC_DDDDD_EEEEE_") {
      "A".replace("CCCCC_DDDDD_EEEEE")
      (2 th "CCCCC_DDDDD_EEEEE_").delete()
      assertTextContentIs("CCCCC_DDDDD_EEEEE_ _ _ _ _ _")
      assertRanges(Range(0, 0, 0, 6), Range(3, 8, 9, 9))
    }
  }

  @Test
  fun testWhitespaceBlockMerging4(): Unit = fixture.runTest {
    test("A_ _ _ _ _ _C_D_E_") {
      "A".replace("C_D_E")
      (2 th "C_D_E_").delete()
      assertTextContentIs("C_D_E_ _ _ _ _ _")
      assertRanges(Range(0, 3, 0, 1), Range(8, 8, 6, 9))
    }
  }

  @Test
  fun testNonEmptyLinesPriority1(): Unit = fixture.runTest {
    test("A_B__C_D") {
      "C_".delete()
      "B_".insertAfter("C_")

      assertRanges(Range(2, 2, 2, 3),
                   Range(3, 4, 4, 4))
    }
  }

  @Test
  fun testNonEmptyLinesPriority2(): Unit = fixture.runTest {
    test("A_B____C_D") {
      "C_".delete()
      "B_".insertAfter("C_")

      assertRanges(Range(2, 3, 2, 2),
                   Range(6, 6, 5, 6))
    }
  }

  @Test
  fun testFreezeNonEmptyLinesPriority(): Unit = fixture.runTest {
    test("A_B_C__C_D") {
      (2 th "C_").delete()

      tracker.doFrozen {
        simpleTracker.setBaseRevision(parseInput("A_B__C_D"))
      }

      assertRanges(Range(2, 2, 2, 3),
                   Range(3, 4, 4, 4))
    }
  }

  @Test
  fun testFreeze1(): Unit = fixture.runTest {
    test("X_X_X") {
      (2 th "X_").insertAfter("X_")

      tracker.doFrozen(Runnable {
        assertNull(tracker.getRanges())

        runCommandVerify {
          document.setText("")
          document.setText("Y")
        }

        runCommandVerify {
          document.setText("X\nX\nX\nX")
        }

        assertNull(tracker.getRanges())
      })

      assertRanges(Range(2, 3, 2, 2))
    }
  }

  @Test
  fun testFreeze2(): Unit = fixture.runTest {
    test("X_X_X") {
      (2 th "X_").insertAfter("X_")

      tracker.doFrozen(Runnable {
        assertNull(tracker.getRanges())

        runCommandVerify {
          document.setText("")
          document.setText("Y")
        }

        runCommandVerify {
          document.setText(parseInput("Y_X_X_X_X"))
        }

        assertNull(tracker.getRanges())
      })

      assertRanges(Range(0, 1, 0, 0), Range(3, 4, 2, 2))
    }
  }

  @Test
  fun testFreeze3(): Unit = fixture.runTest {
    test("X_X_X") {
      (2 th "X_").insertAfter("X_")

      tracker.doFrozen(Runnable {
        assertNull(tracker.getRanges())

        tracker.doFrozen(Runnable {
          runCommandVerify {
            document.setText("")
            document.setText("Y")
          }

          assertNull(tracker.getRanges())
        })
        assertNull(tracker.getRanges())

        runCommandVerify {
          document.setText("X\nX\nX\nX")
        }

        assertNull(tracker.getRanges())
      })

      assertRanges(Range(2, 3, 2, 2))
    }
  }

  @Test
  fun testFreeze4(): Unit = fixture.runTest {
    test("X_X_X") {
      (2 th "X_").insertAfter("X_")

      tracker.doFrozen(Runnable {
        assertNull(tracker.getRanges())

        simpleTracker.setBaseRevision(parseInput("X_X_X_Z_Z"))

        runCommandVerify {
          document.setText(parseInput("Y_X_X_X_X_Z_Z"))
        }

        assertNull(tracker.getRanges())
      })

      assertRanges(Range(0, 1, 0, 0), Range(3, 4, 2, 2))
    }
  }

  @Test
  fun testFreeze5(): Unit = fixture.runTest {
    test("__", "") {
      tracker.doFrozen(Runnable {
        simpleTracker.setBaseRevision(parseInput(" 23"))
      })

      assertRanges(Range(0, 3, 0, 1))
    }
  }

  @Test
  fun testCompensatedModifications(): Unit = fixture.runTest {
    test("X_X_X_X_X_X_X_X") {
      (1 th "X_").insertBefore("X_")
      (7 th "X_").delete()
      assertTextContentIs("X_X_X_X_X_X_X_X")
      assertRangesEmpty()
    }
  }

  @Test
  fun testSuboptimalBaseRevisionUpdate(): Unit = fixture.runTest {
    val javadoc = """
      /**
       * Javadoc
       */_
    """.trimIndent()

    val methodBody = """
      public static void main(String[] args) {
          System.out.println("Hello");
          System.out.println("World");
      }_
    """.trimIndent()

    val suffix = """
      tracker.doFrozen(Runnable {
        simpleTracker.setBaseRevision(parseInput(" 23"))
      })_
    """.trimIndent()

    test(javadoc + methodBody + "_" + suffix) {
      (1 th "}_").insertAfter("_$methodBody")
      ("Javadoc").insertAfter(" with modification")

      tracker.doFrozen(Runnable {
        simpleTracker.setBaseRevision(parseInput(javadoc + methodBody + "_" + methodBody + "_" + suffix))
      })

      assertRanges(Range(1, 2, 1, 2))
    }

    testPartial(javadoc + methodBody + "_" + suffix) {
      (1 th "}_").insertAfter("_$methodBody")
      ("Javadoc").insertAfter(" with modification")

      createChangelist("Test")
      range(1).moveTo("Test")

      tracker.doFrozen(Runnable {
        partialTracker.setBaseRevision(parseInput(javadoc + methodBody + "_" + methodBody + "_" + suffix))
      })

      // we could not merge misaligned compensating addition and deletion because they belong to different changelists
      assertRanges(Range(1, 2, 1, 2),
                   Range(3, 3, 3, 8),
                   Range(7, 12, 12, 12))
    }
  }

  @Test
  fun testSuboptimalBaseRevisionUpdateWithEmptyLines(): Unit = fixture.runTest {
    val prefix = """
      /**
       * Javadoc
       */_
      public static void main(String[] args) {
          System.out.println("Hello");
          System.out.println("World");
      }_
    """.trimIndent()

    val suffix = """
      tracker.doFrozen(Runnable {
        simpleTracker.setBaseRevision(parseInput(" 23"))
      })_
    """.trimIndent()

    test(prefix + "_" + suffix) {
      (1 th "}_").insertAfter("__")
      ("Javadoc").insertAfter(" with modification")

      tracker.doFrozen(Runnable {
        simpleTracker.setBaseRevision(parseInput(prefix + "___" + suffix))
      })

      assertRanges(Range(1, 2, 1, 2))
    }
  }
}
