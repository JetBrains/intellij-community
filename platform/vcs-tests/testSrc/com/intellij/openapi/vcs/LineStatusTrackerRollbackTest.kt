// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs

import com.intellij.openapi.vcs.ex.Range
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Test

@TestApplication
class LineStatusTrackerRollbackTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by lineStatusTrackerFixture(projectFixture)

  @Test
  fun testUpToDateContent1(): Unit = fixture.runTest {
    test("_1_2_3_4_5_6_7") {
      "_1_2".delete()

      range().assertVcsContent("1_2")
    }
  }

  @Test
  fun testUpToDateContent2(): Unit = fixture.runTest {
    test("_1_2_3_4_5_6_7") {
      "2_".delete()

      range().assertVcsContent("2")
    }
  }

  @Test
  fun testRollbackInserted1(): Unit = fixture.runTest {
    test("1_2_3_4") {
      "4".insertAfter("_5_6")
      compareRanges()

      range().assertType(Range.INSERTED)
      range().rollback()
      assertTextContentIs("1_2_3_4")
      compareRanges()

      "4".insertAfter("\u0005_6_7_")
      compareRanges()

      range().assertType(Range.MODIFIED)
      range().rollback()
      compareRanges()
    }
  }

  @Test
  fun testRollbackInserted2(): Unit = fixture.runTest {
    doTestRollback("1_2_3_4", { insertAtStart("_0_") }, Range.INSERTED)
  }

  @Test
  fun testRollbackInserted3(): Unit = fixture.runTest {
    doTestRollback("1_2_3_4_5_6", { "3".insertAfter("_0_") }, Range.INSERTED)
  }

  @Test
  fun testRollbackInserted4(): Unit = fixture.runTest {
    doTestRollback("1_2_3_4_5", { "5".insertAfter("_") }, Range.INSERTED)
  }

  @Test
  fun testRollbackModified4(): Unit = fixture.runTest {
    doTestRollback("1_2_3_4", { insertAtStart("_0_0") }, Range.MODIFIED)
  }

  @Test
  fun testRollbackModified1(): Unit = fixture.runTest {
    doTestRollback("1_2_3_4_5_6_7", { "1_2".delete() }, Range.MODIFIED)
  }

  @Test
  fun testRollbackDeleted2(): Unit = fixture.runTest {
    doTestRollback("1_2_3_4_5_6_7", { "1_2_".delete() }, Range.DELETED)
  }

  @Test
  fun testRollbackDeleted3(): Unit = fixture.runTest {
    doTestRollback("_1_2_3_4_5_6_7", { "_1_".delete() }, Range.DELETED)
  }

  @Test
  fun testRollbackDeleted4(): Unit = fixture.runTest {
    doTestRollback("_1_2_3_4_5_6_7", { "_1_2".delete() }, Range.DELETED)
  }

  @Test
  fun testRollbackModified5(): Unit = fixture.runTest {
    doTestRollback("_1_2_3_4_5_6_7", { "_2_".delete() }, Range.MODIFIED)
  }

  @Test
  fun testRollbackDeleted6(): Unit = fixture.runTest {
    doTestRollback("_1_2_3_4_5_6_7", { "2_".delete() }, Range.DELETED)
  }

  @Test
  fun testRollbackModified7(): Unit = fixture.runTest {
    doTestRollback("_1_2_3_4_5_6_7", { "2_3".delete() }, Range.MODIFIED)
  }

  @Test
  fun testRollbackDeleted8(): Unit = fixture.runTest {
    doTestRollback("_1_2_3_4_5_6_7", { "2_3_".delete() }, Range.DELETED)
  }

  @Test
  fun testRollbackDeleted9(): Unit = fixture.runTest {
    doTestRollback("_1_2_3_4_5_6_7", { "3_4_5_6_".delete() }, Range.DELETED)
  }

  @Test
  fun testRollbackEmptyLastLineDeletion(): Unit = fixture.runTest {
    val text1 = "1_2_3__"
    val text2 = "1_2_3_"
    test(text2, text1) {
      range(0).rollback()

      assertTextContentIs(text1)
      assertRangesEmpty()
    }
  }

  @Test
  fun testSRC27943(): Unit = fixture.runTest {
    val initialContent = "<%@ taglib uri=\"/WEB-INF/sigpath.tld\" prefix=\"sigpath\" %>_" +
                         "<%@ taglib uri=\"/WEB-INF/struts-html.tld\" prefix=\"html\" %>_" +
                         "<%@ taglib uri=\"/WEB-INF/struts-bean.tld\" prefix=\"bean\" %>_" +
                         "<%@ taglib uri=\"/WEB-INF/string.tld\" prefix=\"str\" %>_" +
                         "<%@ taglib uri=\"/WEB-INF/regexp.tld\" prefix=\"rx\" %>"

    val newContent = "<%@ taglib uri=\"/tag_lib/sigpath.tld\" prefix=\"sigpath\" %>_" +
                     "<%@ taglib uri=\"/tag_lib/struts-html.tld\" prefix=\"html\" %>_" +
                     "<%@ taglib uri=\"/tag_lib/struts-bean.tld\" prefix=\"bean\" %>_" +
                     "<%@ taglib uri=\"/tag_lib/string.tld\" prefix=\"str\" %>_" +
                     "<%@ taglib uri=\"/tag_lib/regexp.tld\" prefix=\"rx\" %>"

    test(initialContent) {
      replaceWholeText(newContent)
      compareRanges()

      range().assertType(Range.MODIFIED)
      range().rollback()
      assertTextContentIs(initialContent)
      compareRanges()
    }
  }

  @Test
  fun testRollbackModified10(): Unit = fixture.runTest {
    doTestRollback("_1_2_3_4_5_6_7", { "_4_5_6_".delete() }, Range.MODIFIED)
  }

  @Test
  fun testEmptyDocumentBug(): Unit = fixture.runTest {
    test("") {
      insertAtStart("adsf")
      range().assertType(Range.MODIFIED)
      range().rollback()
      compareRanges()
    }
  }

  private fun LineStatusTrackerTestFixture.doTestRollback(initialContent: String, modifyAction: TrackerModificationsTest.() -> Unit, expectedRangeType: Byte) {
    test(initialContent) {
      modifyAction()
      compareRanges()

      range().assertType(expectedRangeType)
      range().rollback()

      assertTextContentIs(initialContent)
      compareRanges()
    }
  }
}
