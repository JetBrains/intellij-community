// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.coverage.analysis

import com.intellij.rt.coverage.data.ClassData
import com.intellij.rt.coverage.data.LineData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PackageAnnotatorTest {
  @Test
  fun `test class with lines counts each method`() {
    val classData = classData("first()V", "second()V")
    classData.getLineData(1).hits = 1

    val info = requireNotNull(PackageAnnotator.getSummaryInfo(classData))
    assertEquals(listOf(1, 1), listOf(info.totalClassCount, info.coveredClassCount))
    assertEquals(listOf(2, 1), listOf(info.totalMethodCount, info.coveredMethodCount))
    assertEquals(listOf(2, 1), listOf(info.totalLineCount, info.coveredLineCount))
  }

  @Test
  fun `test method without lines is not counted`() {
    val classData = classData("first()V", "second()V")
    dropLine(classData, 2)

    val info = requireNotNull(PackageAnnotator.getSummaryInfo(classData))
    assertEquals(1, info.totalClassCount)
    assertEquals(1, info.totalMethodCount)
    assertEquals(1, info.totalLineCount)
  }

  @Test
  fun `test class without lines is not counted`() {
    val classData = classData("invoke()V")
    dropLine(classData, 1)

    val info = requireNotNull(PackageAnnotator.getSummaryInfo(classData))
    assertEquals(0, info.totalClassCount)
    assertEquals(0, info.totalMethodCount)
  }

  /**
   * Creates a class that has one line for each method. The first method has line 1.
   */
  private fun classData(vararg methods: String): ClassData {
    val lines = arrayOfNulls<LineData>(methods.size + 1)
    methods.forEachIndexed { index, method -> lines[index + 1] = LineData(index + 1, method) }
    val classData = ClassData("foo.Foo")
    classData.setLines(lines)
    lines.filterNotNull().forEach(classData::registerMethodSignature)
    return classData
  }

  /**
   * Removes a line as the coverage agent does when the SMAP of the class maps the line to another class.
   * The agent keeps the signature of the method of the line.
   */
  private fun dropLine(classData: ClassData, line: Int) {
    val lines = classData.lines.map { it as LineData? }.toTypedArray()
    lines[line] = null
    classData.resetLines(lines)
  }
}
