// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.debugger.impl.frontend

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.findDocument
import com.intellij.platform.debugger.impl.shared.proxy.XDebugManagerProxy
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.xdebugger.XDebuggerManager
import com.intellij.xdebugger.breakpoints.XBreakpoint
import com.intellij.xdebugger.breakpoints.XBreakpointListener
import com.intellij.xdebugger.breakpoints.XBreakpointProperties
import com.intellij.xdebugger.breakpoints.XBreakpointType
import com.intellij.xdebugger.breakpoints.XLineBreakpoint
import com.intellij.xdebugger.breakpoints.XLineBreakpointAdditionalInfo
import com.intellij.xdebugger.breakpoints.XLineBreakpointType
import com.intellij.xdebugger.breakpoints.XLineBreakpointVerticalPlacement
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

private const val PRINTLN_LINE = "        System.out.println(\"Hello!\");"
private const val BREAKPOINT_LINE = 1

/**
 * Checks the range that [FrontendXLineBreakpointProxy] sends to the backend after a document edit.
 */
@TestApplication
internal class FrontendXLineBreakpointTrackedRangeTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  @TempDir
  private lateinit var tempDir: Path

  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `an edit of the preceding line reports no range for an inter-line breakpoint`(): Unit = timeoutRunBlocking {
    val reportedRanges = editPrecedingLine(XLineBreakpointVerticalPlacement.INTER_LINE) { document ->
      // The range of an inter-line highlighter: the line separator before the line and the first character of the line.
      TextRange(document.getLineEndOffset(BREAKPOINT_LINE - 1), document.getLineStartOffset(BREAKPOINT_LINE) + 1)
    }
    assertEquals(emptyList<TextRange>(), reportedRanges)
  }

  @Test
  fun `an edit of the preceding line reports the moved range for an inline breakpoint`(): Unit = timeoutRunBlocking {
    val initialRange = TextRange.from(PRINTLN_LINE.length + 1 + PRINTLN_LINE.indexOf("println"), "println".length)
    val reportedRanges = editPrecedingLine(XLineBreakpointVerticalPlacement.ON_LINE) { initialRange }
    assertEquals(listOf(initialRange.shiftRight(1), initialRange), reportedRanges)
  }

  /**
   * Adds a space at the end of the line before a breakpoint, then deletes it.
   * Returns the ranges that the breakpoint type receives in [XLineBreakpointType.highlightRangeMoved].
   */
  private suspend fun editPrecedingLine(
    placement: XLineBreakpointVerticalPlacement,
    highlighterRange: (Document) -> TextRange,
  ): List<TextRange> {
    val project = projectFixture.get()
    val type = RangeRecordingBreakpointType()
    XBreakpointType.EXTENSION_POINT_NAME.point.registerExtension(type, disposable)
    val tempRoot = StandardFileSystems.local().refreshAndFindFileByPath(tempDir.toString())!!
    val file = VfsTestUtil.createFile(tempRoot, "file.txt", "$PRINTLN_LINE\n$PRINTLN_LINE\n")
    val document = readAction { file.findDocument()!! }

    val backendManager = XDebuggerManager.getInstance(project).breakpointManager
    val placementInfo = XLineBreakpointAdditionalInfo.Builder().setVerticalPlacement(placement).build()
    val backendBreakpoint = backendManager.addLineBreakpoint(type, file.url, BREAKPOINT_LINE, TestBreakpointProperties(), placementInfo)
    val editor = withContext(Dispatchers.EDT) { EditorFactory.getInstance().createEditor(document, project) }
    try {
      val breakpoint = awaitFrontendBreakpoint(document)
      assertEquals(placement, breakpoint.getPlacement())

      // The frontend creates no highlighter in unit test mode.
      withContext(Dispatchers.EDT) {
        val range = highlighterRange(document)
        breakpoint.installRangeMarkerForTest(
          editor.markupModel.addRangeHighlighter(null, range.startOffset, range.endOffset, 0, HighlighterTargetArea.EXACT_RANGE))
      }

      // The backend fires the change event after it passes the range to the type.
      val positionUpdates = Channel<Unit>(Channel.UNLIMITED)
      project.messageBus.connect(disposable).subscribe(XBreakpointListener.TOPIC, object : XBreakpointListener<XBreakpoint<*>> {
        override fun breakpointChanged(changedBreakpoint: XBreakpoint<*>) {
          if (changedBreakpoint == backendBreakpoint) positionUpdates.trySend(Unit)
        }
      })

      val precedingLineEnd = PRINTLN_LINE.length
      edit { document.insertString(precedingLineEnd, " ") }
      positionUpdates.receive()
      edit { document.deleteString(precedingLineEnd, precedingLineEnd + 1) }
      positionUpdates.receive()
      assertEquals(BREAKPOINT_LINE, backendBreakpoint.line)
      return type.ranges
    }
    finally {
      withContext(Dispatchers.EDT) { EditorFactory.getInstance().releaseEditor(editor) }
      backendManager.removeBreakpoint(backendBreakpoint)
    }
  }

  private suspend fun awaitFrontendBreakpoint(document: Document): FrontendXLineBreakpointProxy {
    val lineBreakpointManager = XDebugManagerProxy.getInstance().getBreakpointManagerProxy(projectFixture.get()).getLineBreakpointManager()
    waitUntil("The frontend must create the breakpoint") {
      readAction { lineBreakpointManager.getDocumentBreakpointProxies(document).isNotEmpty() }
    }
    return readAction { lineBreakpointManager.getDocumentBreakpointProxies(document).single() as FrontendXLineBreakpointProxy }
  }

  private suspend fun edit(action: () -> Unit) {
    edtWriteAction {
      CommandProcessor.getInstance().executeCommand(projectFixture.get(), action, null, null)
    }
  }
}

private class RangeRecordingBreakpointType :
  XLineBreakpointType<TestBreakpointProperties>("test-range-recording-line", "Range recording breakpoint") {
  val ranges = CopyOnWriteArrayList<TextRange>()

  override fun createProperties(): TestBreakpointProperties = TestBreakpointProperties()

  override fun createBreakpointProperties(file: VirtualFile, line: Int): TestBreakpointProperties = createProperties()

  override fun supportsInterLinePlacement(): Boolean = true

  override fun highlightRangeMoved(breakpoint: XLineBreakpoint<TestBreakpointProperties>, range: TextRange) {
    ranges.add(range)
  }
}

private class TestBreakpointProperties : XBreakpointProperties<TestBreakpointProperties>() {
  override fun getState(): TestBreakpointProperties = this

  override fun loadState(state: TestBreakpointProperties) = Unit
}
