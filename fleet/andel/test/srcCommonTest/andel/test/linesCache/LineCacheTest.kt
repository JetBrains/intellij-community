package andel.test.linesCache

import andel.intervals.Interval
import andel.intervals.Intervals
import andel.intervals.IntervalsQuery
import andel.lines.FixedWidthSoftWrapBuilder
import andel.lines.Fold
import andel.lines.Inlay
import andel.lines.Interline
import andel.lines.Line
import andel.lines.LineBasedHeight
import andel.lines.LineScale
import andel.lines.edit
import andel.lines.inlayOffset
import andel.lines.layoutLines
import andel.lines.updateHeights
import andel.lines.updateInlayHints
import andel.operation.Op
import andel.operation.Operation
import andel.test.generative.OtTestHelper
import andel.text.Text
import andel.text.line
import andel.text.lineEndOffset
import kotlin.math.max
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

fun simpleLines(text: Text): Sequence<Line> {
  return sequence {
    val textView = text.view()
    for (lineIndex in 0 until text.lineCount.line.toLong()) {
      val lineStart = textView.lineStartOffset(lineIndex.line)
      val lineEnd = textView.lineEndOffset(lineIndex.line, true)
      val width = max(if (lineIndex == text.lineCount.line.toLong() - 1) {
        lineEnd - lineStart
      }
                                  else {
        lineEnd - lineStart - 1
      } * 6F, 0F)
      yield(Line(from = lineStart.toLong(),
                 to = lineEnd.toLong(),
                 lineTop = LineBasedHeight(lineIndex * 100),
                 totalHeight = LineBasedHeight.ONE_LINE,
                 interlineHeightAbove = LineBasedHeight.ZERO,
                 interlineHeightBelow = LineBasedHeight.ZERO,
                 lineIdx = lineIndex,
                 width = width))
    }
  }
}

class LineCacheTest {
  @Test
  fun noLineAtTop0() {
    val text = Text.fromString("""
      package org.springframework.samples.petclinic.model;

      import javax.persistence.Column;
      import javax.persistence.MappedSuperclass;
      import javax.validation.constraints.NotEmpty;

      @MappedSuperclass
      public class Person extends BaseEntity {

      	@Column(name = "first_name")
      	@NotEmpty
      	private String firstName;

      	@Column(name = "last_name")
      	@NotEmpty
      	private String lastName;

      	public String getFirstName() {
      		return this.firstName;
      	}

      	public void setFirstName(String firstName) {
      		this.firstName = firstName;
      	}

      	public String getLastName() {
      		return this.lastName;
      	}

      	public void setLastName(String lastName) {
      		if (false) {

      		}
      		this.lastName = lastName;
      	}

      }
    """.trimIndent())

    val intervals = listOf(
      Interval(0L, 208L, 208L, false, false, TestInterline(Interline.Binding.BelowLine, height = LineBasedHeight.fromRatio(10.318182f))),
      Interval(1L, 208L, 214L, false, false, TestInterline(Interline.Binding.AboveLine, height = LineBasedHeight.ONE_LINE)),
      Interval(2L, 294L, 303L, false, false, TestInterline(Interline.Binding.AboveLine, height = LineBasedHeight.ONE_LINE)),
      Interval(3L, 362L, 370L, false, false, TestInterline(Interline.Binding.AboveLine, height = LineBasedHeight.ONE_LINE)),
      Interval(4L, 388L, 400L, false, false, TestInterline(Interline.Binding.AboveLine, height = LineBasedHeight.ONE_LINE)),
      Interval(5L, 447L, 459L, false, false, TestInterline(Interline.Binding.AboveLine, height = LineBasedHeight.ONE_LINE)),
      Interval(6L, 529L, 540L, false, false, TestInterline(Interline.Binding.AboveLine, height = LineBasedHeight.ONE_LINE)),
      Interval(7L, 586L, 597L, false, false, TestInterline(Interline.Binding.AboveLine, height = LineBasedHeight.ONE_LINE)),
    )
    val interlines = Intervals.fromIntervals(intervals)
    val linesCache = layoutLines(text,
                                            interlines = interlines as IntervalsQuery<*, Interline>,
                                            softWrapBuilder = FixedWidthSoftWrapBuilder(width = Float.POSITIVE_INFINITY, charWidth = 7.8f))
    assertNotNull(linesCache.linesLayout().line(LineBasedHeight.ZERO))
  }


  @Test
  fun matchesSimple() {
    val t = Text.fromString("""!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!

""")
    val cache = layoutLines(t, softWrapBuilder = FixedWidthSoftWrapBuilder())
    val cacheLines = cache.linesLayout().lines(0L).toList()
    val simpleLines = simpleLines(t).toList()

    assertEquals(simpleLines, cacheLines)
  }



  @Test
  fun newLineEndOfFile() {
    testOperation("c", Operation(Op.Retain(1), Op.Replace("", "\n")))
  }

  @Test
  fun newLineMiddle() {
    testOperation("c\na", Operation(Op.Retain(1), Op.Replace("", "\n"), Op.Retain(2)))
  }

  @Test
  fun newDeleteLineStart() {
    testOperation("""object Aurelia {

    fun present(project: Project) = CachedValuesManager.getManager(project).getCachedValue(project) {
    }
}
""", Operation(Op.Retain(18), Op.Replace("    ", ""), Op.Retain(106)), 683.5F, 7.0F)
  }

  @Test
  fun endOfLineFolding() {
    val text = """
      <!DOCTYPE HTML PUBLIC "-//W3C//DTD HTML 3.2//EN">
      <!--
      *        Sample comment
      -->
      <HTML lang="en">
      <head>
      <title>IntelliJ IDEA</title>
      </head>
      <body>
      <h1>IntelliJ IDEA</h1>
      <p class="mixin-class"><br><b><IMG border=0 height=12 src="images/hg.gif" width=18 >
      What is IntelliJ&nbsp;IDEA? &#x00B7; &Alpha; </b><br><br>
      <custom-tag>hello</custom-tag>
        <script type=""></script>
        <div>
      <hr/>
      </body>
      </html>
    """.trimIndent()
    val folds = Intervals.fromSingle(100, 143, 1, TestFold(), false, false)
    val linesCache = layoutLines(Text.fromString(text), folds = folds as IntervalsQuery<*, Fold>,
                                            softWrapBuilder = FixedWidthSoftWrapBuilder())
    linesCache.linesLayout().lines(0).forEach {
      assertTrue(it.from != it.to, it.toString())
    }
  }

  @Test
  fun editFoldings() {
    testOperation("""
      foldings
      edit
      test

    """.trimIndent(),
      Operation(Op.Retain(10), Op.Replace("", "cr"), Op.Retain(9)),
      folds = Intervals.fromSingle(10, 12, 1L, TestFold(), false, false))
  }

  @Test
  fun editFoldingsNewline() {
    testOperation("""
      foldings
      edit
      test

    """.trimIndent(),
      Operation(Op.Retain(10), Op.Replace("", "cr"), Op.Retain(9)),
      folds = Intervals.fromSingle(10, 17, 1L, TestFold(), false, false))
  }

  @Test
  fun editFoldingsSameLine() {
    testOperation("""
      {
        "configurations": [
         {
           "type": "maven",
           "name": "Maven configuration",
           "tasks": [],
           "workingDir": "~/",
           "environment": {
             
           },
         },      
         {
           "type": "maven",
           "name": "Maven configuration (1)",
           "tasks": [],
         },
      {
        "type": "gradle",
        "name": "Gradle configuration",
        "tasks": [],
      },

        ]
      }
    """.trimIndent(),
      Operation(
        Op.Retain(152),
        Op.Replace(delete = "       ", insert = ""),
        Op.Retain(14),
        Op.Replace(delete = "      ", insert = ""),
        Op.Retain(172)),
      folds = Intervals.droppingCollapsed().fromIntervals(listOf(
        Interval(0L, 28L, 171L, false, false, TestFold()),
        Interval(1L, 184L, 268L, false, false, TestFold()),
        Interval(2L, 272L, 342L, false, false, TestFold()),
      )))
  }

  @Test
  fun testEditFoldingsAndSoftWraps() {
    testOperation("""
      line1
      line2
      line3
    """.trimIndent(),
      Operation(Op.Retain(4), Op.Replace("", "aaaa"), Op.Retain(2), Op.Replace("", "aaa"), Op.Retain(11)),
      folds = Intervals.fromSingle(3, 8, 0, TestFold()),
      width = 40f, charWidth = 10f)
  }

  @Test
  fun testEditFoldingsAndSoftWraps2() {
    testOperation("""
      line1
      line2
      line3
    """.trimIndent(),
      Operation(Op.Retain(4), Op.Replace("", "aaaa"), Op.Retain(6), Op.Replace("", "aaa"), Op.Retain(7)),
      folds = Intervals.fromSingle(3, 8, 0, TestFold()),
      width = 40f, charWidth = 10f)
  }

  @Test
  fun testSkippingFoldedInterlines() {
    val text = Text.fromString("""
      line1
      line2
      line3
    """.trimIndent())
    val cache = layoutLines(
      text = text,
      softWrapBuilder = FixedWidthSoftWrapBuilder(),
      inlays = IntervalsQuery.empty<Any, Inlay>(),
      interlines = Intervals.fromIntervals(listOf(
        Interval(0L, 2L, 3L, false, false, TestInterline()),
        Interval(1L, 3L, 5L, false, false, TestInterline()),
        Interval(2L, 5L, 8L, false, false, TestInterline()),
        Interval(3L, 6L, 8L, false, false, TestInterline()),
        Interval(4L, 6L, 8L, false, false, TestInterline(Interline.Binding.BelowLine)),
      )),
      folds = Intervals.fromSingle(3, 8, 0, TestFold())
    )
    assertEquals(LineBasedHeight(400), cache.linesLayout().line(0).totalHeight)
  }

  @Test
  fun insertMultilineWithInterlines() {
    testOperation("""package gradle.simple

import hello.mate.Foo

class App {
    val greeting: String
        get() {
            return "Hello World! $\{Foo()}"
        }
}

fun main() {
    println(App().greeting)
}
""", Operation(Op.Retain(46), Op.Replace("", "/*\n" +
                                        " * This Kotlin source file was generated by the Gradle 'init' task.\n" +
                                        " */\n"), Op.Retain(153)), Float.POSITIVE_INFINITY, 7.0F,
                  interlines = Intervals.fromSingle(52, 55, identity = 13L, greedyLeft = false, greedyRight = false, value = TestInterline()))
  }

  @Test
  fun rewrapOnDelete() {
    testOperation("123 456 789", Operation(Op.Retain(10), Op.Replace("9", "")), width = 10f, charWidth = 0.99f)
  }

  @Test
  fun deleteMultiLines() {
    testOperation("""object Aurelia {
    private val AURELIA_DETECTOR_FILES = listOf(
    )
















































    fun present(project: Project) = CachedValuesManager.getManager(project).getCachedValue(project) {
    }!!
}
""", Operation(listOf(Op.Retain(72), Op.Replace("\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n\n", ""), Op.Retain(112))))
  }

  @Test
  fun deleteMultiLinesSoftWrap() {
    testOperation("""package com.github.denofevil.aurelia

import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.util.IconLoader
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager

/**
 * @author Dennis.Ushakov
 */
object Aurelia {
    val ICON = IconLoader.getIcon("/icons/aurelia-icon.svg", Aurelia::class.java)

    val INJECTABLE = arrayOf("bind", "one-way", "two-way", "one-time", "delegate", "trigger", "call")
    const val REPEAT_FOR = "repeat.for"
    const val VIRTUAL_REPEAT_FOR = "virtual-repeat.for"
    const val AURELIA_APP = "aurelia-app"

    private val AURELIA_DETECTOR_FILES = listOf(
            // Aurelia is included with with module loader (from jspm_packages when using JSPM) or module bundler (from node_modules when using Webpack)
            "aurelia-framework.js",
            // project generated by aurelia-cli
            "aurelia-bootstrapper.js",
            "aurelia-bootstrapper.d.ts",
            // project bootstrapped with script tag (contains aurelia-framework and other essential Aurelia modules)
            "aurelia-core.js"
    )

    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    fun present(project: Project) = CachedValuesManager.getManager(project).getCachedValue(project) {
        CachedValueProvider.Result.create(
                AURELIA_DETECTOR_FILES.any {
                    FilenameIndex.getFilesByName(project, it, GlobalSearchScope.allScope(project)).isNotEmpty()
                }, VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS, ProjectRootModificationTracker.getInstance(project))
    }!!
}
""", Operation(listOf(Op.Retain(1329),
                      Op.Replace("\n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n    \n", ""),
                      Op.Retain(432))), 635F, 7F)
  }

  @Test
  fun updateInlays() {
    val text = Text.fromString("""
      import Bar

      class App {
        fun foo() {
          val i = 1
        }
      }
    """.trimIndent())
    val folds = Intervals.fromIntervals(listOf(Interval(0, 23, 56, false, false, TestFold() as Fold)))
    val interlines = Intervals.fromIntervals(listOf(Interval(0, 12, 57, false, false, TestInterline() as Interline)))
    val beforeCache = layoutLines(
      text = text,
      softWrapBuilder = FixedWidthSoftWrapBuilder(),
      folds = folds,
      interlines = interlines,
    )
    val inlays = Intervals.fromIntervals(listOf(Interval(0, 47, 47, false, false, TestInlay() as Inlay)))
    val editedLines = updateInlayHints(beforeCache, text, inlays.asIterable().map { it.inlayOffset }, inlays, interlines, folds)
    val afterCache = layoutLines(
      text = text,
      softWrapBuilder = FixedWidthSoftWrapBuilder(),
      folds = folds,
      interlines = interlines,
      inlays = inlays,
      )
    assertLines(afterCache.linesLayout().lines(0).toList(), editedLines.linesLayout().lines(0).toList())
  }

  @Test
  fun backspaceLastLine() {
    val text = """
      fun foo() {
        val i = 1
      }

      """.trimIndent()
    val folds = Intervals.fromIntervals(listOf(Interval(0, 11, 24, false, false, TestFold() as Fold)))
    testOperation(
      text = text,
      operation = Operation(Op.Retain((text.length - 1).toLong()), Op.Replace("\n", "")),
      folds = folds
    )
  }

  @Test
  fun scaledLineHeightsAndLookups() {
    val text = Text.fromString("line1\nline2\nline3")
    val lineScales = Intervals.fromSingle(6, 11, 1L, TestLineScale(1.6f) as LineScale, false, false)
    val cache = layoutLines(
      text = text,
      softWrapBuilder = FixedWidthSoftWrapBuilder(),
      lineScales = lineScales,
    )
    val layout = cache.linesLayout()
    // the lines around the scaled one are not affected, even though their ranges touch the scale interval
    assertEquals(LineBasedHeight.ONE_LINE, layout.line(0L).ownHeight)
    val scaledLine = layout.line(7L)
    assertEquals(LineBasedHeight.fromRatio(1.6f), scaledLine.ownHeight)
    assertEquals(LineBasedHeight.fromRatio(1.6f), scaledLine.totalHeight)
    assertEquals(LineBasedHeight.ONE_LINE, scaledLine.lineTop)
    val thirdLine = layout.line(13L)
    assertEquals(LineBasedHeight.ONE_LINE, thirdLine.ownHeight)
    assertEquals(LineBasedHeight(100L + 160L), thirdLine.lineTop)
    assertEquals(LineBasedHeight(100L + 160L + 100L), layout.linesHeight())
    // lookup by height lands in the right lines
    assertEquals(scaledLine.lineIdx, layout.line(LineBasedHeight(150L)).lineIdx)
    assertEquals(thirdLine.lineIdx, layout.line(LineBasedHeight(270L)).lineIdx)
  }

  @Test
  fun editScaledLines() {
    testOperation(
      text = "line1\nline2\nline3",
      operation = Operation(Op.Retain(8), Op.Replace("", "xx"), Op.Retain(9)),
      lineScales = Intervals.droppingCollapsed().fromIntervals(listOf(
        Interval(1L, 6L, 11L, false, false, TestLineScale(1.5f) as LineScale),
      )),
    )
  }

  @Test
  fun editLineAboveScaledLine() {
    testOperation(
      text = "line1\nline2\nline3",
      operation = Operation(Op.Retain(2), Op.Replace("", "\n"), Op.Retain(15)),
      lineScales = Intervals.droppingCollapsed().fromIntervals(listOf(
        Interval(1L, 12L, 17L, false, false, TestLineScale(1.6f) as LineScale),
      )),
    )
  }

  @Test
  fun updateHeightsPreservesOwnHeight() {
    val text = Text.fromString("line1\nline2\nline3")
    val lineScales = Intervals.fromSingle(6, 11, 1L, TestLineScale(1.6f) as LineScale, false, false)
    val cache = layoutLines(
      text = text,
      softWrapBuilder = FixedWidthSoftWrapBuilder(),
      lineScales = lineScales,
    )
    val interlines = Intervals.fromSingle(6, 11, 2L, TestInterline() as Interline, false, false)
    val updated = updateHeights(cache, interlines, emptySequence(), listOf(7L))
    val scaledLine = updated.linesLayout().line(7L)
    assertEquals(LineBasedHeight.fromRatio(1.6f), scaledLine.ownHeight)
    assertEquals(LineBasedHeight.ONE_LINE, scaledLine.interlineHeightAbove)
    assertEquals(LineBasedHeight.fromRatio(1.6f) + LineBasedHeight.ONE_LINE, scaledLine.totalHeight)
  }

  companion object {
    fun prepareLines(
      text: String,
      operation: Operation,
      width: Float = Float.POSITIVE_INFINITY,
      charWidth: Float = 6F,
      inlays: Intervals<Long, Inlay>,
      interlines: Intervals<Long, Interline>,
      folds: Intervals<Long, Fold>,
      lineScales: Intervals<Long, LineScale> = Intervals.droppingCollapsed().empty(),
    ): Pair<List<Line>, List<Line>> {
      OtTestHelper.assertMatches(text, operation)
      val before = Text.fromString(text)
      val beforeCache = layoutLines(
        text = before,
        softWrapBuilder = FixedWidthSoftWrapBuilder(width, charWidth),
        inlays = inlays,
        interlines = interlines,
        folds = folds,
        foldsMeasurer = { 20F },
        lineScales = lineScales
      )
      val after = before.mutableView()
        .apply { edit(operation) }
        .text()
      val afterInlays = inlays.edit(operation)
      val afterInterlines = interlines.edit(operation)
      val afterFolds = folds.edit(operation)
      val afterLineScales = lineScales.edit(operation)
      val afterCache = layoutLines(
        text = after,
        softWrapBuilder = FixedWidthSoftWrapBuilder(width, charWidth),
        inlays = afterInlays,
        interlines = afterInterlines,
        folds = afterFolds,
        foldsMeasurer = { 20F },
        lineScales = afterLineScales
      )
      val afterLines = afterCache.linesLayout().lines(0L).toList()
      val editedLines = beforeCache.edit(before, after, operation, afterInlays, afterInterlines, afterFolds, afterLineScales).linesLayout().lines(0L).toList()
      return Pair(afterLines, editedLines)
    }
  }

  private fun testOperation(text: String,
                            operation: Operation,
                            width: Float = Float.POSITIVE_INFINITY,
                            charWidth: Float = 6F,
                            inlays: Intervals<Long, Inlay> = Intervals.droppingCollapsed().empty(),
                            interlines: Intervals<Long, Interline> = Intervals.droppingCollapsed().empty(),
                            folds: Intervals<Long, Fold> = Intervals.droppingCollapsed().empty(),
                            lineScales: Intervals<Long, LineScale> = Intervals.droppingCollapsed().empty(),
  ) {
    val (afterLines, editedLines) = prepareLines(text, operation, width, charWidth, inlays, interlines, folds, lineScales)
    assertLines(afterLines, editedLines)
  }

  private fun assertLines(afterLines: List<Line>, editedLines: List<Line>) {
    for (i in 0 until max(afterLines.size, editedLines.size)) {
      assertEquals(afterLines.getOrNull(i), editedLines.getOrNull(i))
    }
    assertEquals(afterLines.size, editedLines.size)
  }

  class TestInterline(override val binding: Interline.Binding = Interline.Binding.AboveLine,
                      override val height: LineBasedHeight = LineBasedHeight.ONE_LINE,
                      override val focusable: Boolean = false,
                      override val propagateEvents: Boolean = true) : Interline

  class TestFold: Fold {
    override val hasWidget: Boolean = true
    override val defaultFolded: Boolean = false
    override val focusable: Boolean = false
  }

  class TestInlay : Inlay {
    override val binding: Inlay.Binding = Inlay.Binding.AfterRange
  }

  class TestLineScale(override val scale: Float) : LineScale
}