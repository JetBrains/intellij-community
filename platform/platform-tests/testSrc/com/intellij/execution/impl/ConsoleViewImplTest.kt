// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.impl

import com.intellij.concurrency.JobScheduler
import com.intellij.execution.ConsoleFolding
import com.intellij.execution.filters.ConsoleDependentInputFilterProvider
import com.intellij.execution.filters.ConsoleFilterProvider
import com.intellij.execution.filters.ConsoleInputFilterProvider
import com.intellij.execution.filters.Filter
import com.intellij.execution.filters.HyperlinkInfo
import com.intellij.execution.filters.InputFilter
import com.intellij.execution.process.AnsiEscapeDecoderTest
import com.intellij.execution.process.NopProcessHandler
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessOutputType
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.execution.ui.ObservableConsoleView
import com.intellij.ide.DataManager
import com.intellij.ide.ui.UISettings
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CaretState
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.editor.actionSystem.EditorActionManager
import com.intellij.openapi.editor.actionSystem.TypedAction
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.impl.InputMethodInlayRenderer
import com.intellij.openapi.editor.impl.RangeMarkersImpl
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.serviceContainer.AlreadyDisposedException
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.ExtensionTestUtil.maskExtensions
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.awaitPendingNavigationAndEditorOpenIfEnabled
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.EditorTestFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.registerExtension
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import com.intellij.util.Alarm
import com.intellij.util.LineSeparator
import com.intellij.util.TimeoutUtil
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.ui.EDT
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.event.InputMethodEvent
import java.awt.font.TextHitInfo
import java.io.ByteArrayOutputStream
import java.lang.management.ManagementFactory
import java.text.AttributedString
import java.util.Arrays
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Duration.Companion.minutes
import com.intellij.openapi.util.Pair as OpenApiPair

@Suppress("SuspiciousPackagePrivateAccess")
@TestApplication
class ConsoleViewImplTest {
  @TestDisposable
  lateinit var testRootDisposable: Disposable

  private val project: Project
    get() = projectFixture.get()

  private lateinit var console: ConsoleViewImpl

  private val consoleEditor: EditorEx
    get() = console.editor!! as EditorEx

  @BeforeEach
  fun setUp() {
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    timeoutRunBlocking(context = Dispatchers.EDT) {
      console = createConsole()
    }
  }

  @AfterEach
  fun tearDown(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    if (::console.isInitialized) {
      Disposer.dispose(console)
    }
  }

  @Test
  fun testClearBeforeEditorCreation(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val view = ConsoleViewImpl(project, true)
    Disposer.register(console, view)
    view.print("old", ConsoleViewContentType.NORMAL_OUTPUT)
    view.clear()
    view.print("new", ConsoleViewContentType.NORMAL_OUTPUT)
    assertNull(view.editor)

    view.component
    view.flushDeferredText()
    assertEquals("new", view.text)
  }

  @Test
  fun testTypeText(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.print("Initial", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()
    console.clear()
    console.print("Hi", ConsoleViewContentType.NORMAL_OUTPUT)
    console.waitAllRequests()
    UIUtil.dispatchAllInvocationEvents()
    assertEquals(2, console.contentSize)
  }

  @Test
  fun testTypeBeforeSelectionMustNotLeadToInvalidOffset(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.print("Initial", ConsoleViewContentType.USER_INPUT)
    console.flushDeferredText()
    console.clear()
    console.print("Hi", ConsoleViewContentType.USER_INPUT)
    console.waitAllRequests()
    UIUtil.dispatchAllInvocationEvents()
    assertEquals(2, console.contentSize)
    assertEquals(2, consoleEditor.caretModel.offset)
    consoleEditor.caretModel.setCaretsAndSelections(mutableListOf(CaretState(LogicalPosition(0, 0),
                                                                             LogicalPosition(0, 0),
                                                                             LogicalPosition(0, 2))))
    assertEquals(0, consoleEditor.caretModel.offset)
    typeIn(consoleEditor, 'x')
    console.waitAllRequests()
    UIUtil.dispatchAllInvocationEvents()
    assertEquals(1, console.contentSize)
  }

  @Test
  fun testConsolePrintsSomethingAfterDoubleClear(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val alarm = Alarm(Alarm.ThreadToUse.POOLED_THREAD, testRootDisposable)
    val latch = CountDownLatch(1)
    alarm.addRequest({
      console.clear()
      console.clear()
      console.print("Test", ConsoleViewContentType.NORMAL_OUTPUT)
      latch.countDown()
    }, 0)
    latch.await()
    while (console.hasDeferredOutput()) {
      UIUtil.dispatchAllInvocationEvents()
      TimeoutUtil.sleep(5)
    }
    assertEquals("Test", console.text)
  }

  @Test
  fun testConsolePrintsSomethingAfterClearPrintScroll(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val alarm = Alarm(testRootDisposable)
    repeat(1000/*000*/) {
      val latch = CountDownLatch(1)
      alarm.addRequest({
        console.clear()
        console.print("Test", ConsoleViewContentType.NORMAL_OUTPUT)
        console.scrollTo(0)
        latch.countDown()
      }, 0)
      while (latch.count != 0L) {
        UIUtil.dispatchAllInvocationEvents()
      }
      while (console.hasDeferredOutput()) {
        UIUtil.dispatchAllInvocationEvents()
      }
      assertEquals("Test", console.text)
    }
  }

  @Test
  fun testClearAndPrintWhileAnotherClearExecution(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    ThreadingAssertions.assertEventDispatchThread()
    repeat(100) { i ->
      // To speed up test execution, set -Dconsole.flush.delay.ms=5 to reduce ConsoleViewImpl.DEFAULT_FLUSH_DELAY
      //System.out.println("Attempt #" + i);
      console.clear() // 1-st clear
      val latch = CountDownLatch(1)
      val future = ApplicationManager.getApplication().executeOnPooledThread {
        console.clear() // 2-nd clear
        console.print("Test", ConsoleViewContentType.NORMAL_OUTPUT)
        latch.countDown()
      }
      UIUtil.dispatchAllInvocationEvents() // flush 1-st clear request
      assertTrue(latch.await(30, TimeUnit.SECONDS))
      UIUtil.dispatchAllInvocationEvents() // flush 2-nd clear request
      while (console.hasDeferredOutput()) {
        UIUtil.dispatchAllInvocationEvents()
        TimeoutUtil.sleep(1)
      }
      assertEquals("Test", console.text, "iteration $i")
      future.get()
    }
  }

  @Test
  fun testTypeInEmptyConsole(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.clear()
    console.waitAllRequests()
    EditorActionManager.getInstance()
    val dataContext = DataManager.getInstance().getDataContext(console.component)
    val action = TypedAction.getInstance()
    EditorTestFixture.runLetterTyping('h', consoleEditor, consoleEditor.project) { action.actionPerformed(consoleEditor, 'h', dataContext) }
    assertEquals(1, console.contentSize)
  }

  @Test
  fun testTypingAfterMultipleCR(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val typedAction = TypedAction.getInstance()

    val dataContext = consoleEditor.dataContext
    console.print("System output\n", ConsoleViewContentType.SYSTEM_OUTPUT)
    console.print("\r\r\r\r\r\r\r", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    typedAction.actionPerformed(consoleEditor, '1', dataContext)
    typedAction.actionPerformed(consoleEditor, '2', dataContext)

    assertEquals("System output\n12", consoleEditor.document.text)
  }

  @Test
  fun testCRLF(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.clear()
    console.print("Hello\r", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("\nWorld", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()
    assertEquals("Hello\nWorld", console.text)
  }

  @Test
  fun testCRTypeCR(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.print("\rHi\rMr\rSmith", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()
    assertEquals("Smith", console.text)
  }

  @Test
  fun testCRTypeTearCR(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.print("Hi", ConsoleViewContentType.NORMAL_OUTPUT)

    console.print("\rMr\rSmith", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()
    assertEquals("Smith", console.text)
  }

  @Test
  fun testCRTypeFlushCR(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.print("Hi", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()
    assertEquals("Hi", console.text)
    console.print("\rMr\rSmith", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()
    assertEquals("Smith", console.text)
  }

  @Test
  fun testContentSizeWhenCRReplacesDeferredLine(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.print("Hello\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()
    console.print("Progress 1", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("\rProgress 2", ConsoleViewContentType.NORMAL_OUTPUT)
    val contentSize = console.contentSize
    console.flushDeferredText()
    assertEquals("Hello\nProgress 2", console.text)
    assertEquals(console.text.length, contentSize)
    assertEquals(console.text.length, console.contentSize)
  }

  private class RecordingRangeListener : ObservableConsoleView.ChangeListener {

    val ranges: MutableList<Pair<Any, TextRange>> = mutableListOf()

    override fun textRangeAdded(textId: Any, range: TextRange) {
      ranges.add(textId to range)
    }
  }

  @Test
  fun testLineRangeOnCallbackEmit(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val listener = RecordingRangeListener()
    console.addChangeListener(listener, testRootDisposable)

    val printId1 = Any()
    console.printWithReference("123", ConsoleViewContentType.NORMAL_OUTPUT, printId1)
    console.flushDeferredText()

    assertEquals(listener.ranges, listOf(
      printId1 to TextRange(0, 3)
    ))

    val printId2 = Any()
    console.printWithReference("456\r12", ConsoleViewContentType.NORMAL_OUTPUT, printId2)
    console.flushDeferredText()

    assertEquals(listener.ranges, listOf(
      printId1 to TextRange(0, 3),
      printId2 to TextRange(0, 2)
    ))
  }

  @Test
  fun testCaretAfterMultilineOutput(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    assertCaretAt(0, 0)
    console.print("Hi", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()
    assertCaretAt(0, 2)
    console.print("\nprompt:", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()
    assertCaretAt(1, 7)
  }

  private fun assertCaretAt(line: Int, column: Int) {
    val position = consoleEditor.caretModel.logicalPosition
    assertEquals(line, position.line)
    assertEquals(column, position.column)
  }

  private fun createConsole(): ConsoleViewImpl {
    return createConsole(false, project)
  }

  @Test
  fun testDoNotRemoveEverythingWhenOneCharIsPrintedAfterLargeText(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    withCycleConsoleNoFolding(1) { console: ConsoleViewImpl ->
      console.print(StringUtil.repeat("a", 5000), ConsoleViewContentType.NORMAL_OUTPUT)
      console.print("\n", ConsoleViewContentType.NORMAL_OUTPUT)
      console.waitAllRequests()
      assertEquals(StringUtil.repeat("a", 1023) + "\n", console.text)
    }
  }

  @PerformanceUnitTest
  @Test
  fun testPerformance(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    withCycleConsoleNoFolding(100) { console: ConsoleViewImpl ->
      Benchmark.newBenchmark("console print") {
        console.clear()
        repeat(10_000_000) {
          console.print("xxx\n", ConsoleViewContentType.NORMAL_OUTPUT)
          console.print("yyy\n", ConsoleViewContentType.SYSTEM_OUTPUT)
          UIUtil.dispatchAllInvocationEvents()
        }
        CommandProcessor.getInstance().executeCommand(project, { EditorTestUtil.executeAction(consoleEditor, IdeActions.ACTION_EDITOR_ENTER, true) },
                                                      "", null, consoleEditor.document)
        awaitPendingNavigationAndEditorOpenIfEnabled(project)
        console.waitAllRequests()
      }.runAsStressTest()
        .start("${ConsoleViewImplTest::class.java.name}.testPerformance - console print")
    }
  }

  @PerformanceUnitTest
  @Test
  fun testLargeConsolePerformance(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    withCycleConsoleNoFolding(UISettings.getInstance().consoleCycleBufferSizeKb) { console: ConsoleViewImpl ->
      Benchmark.newBenchmark("console print") {
        console.clear()
        repeat(20_000_000) {
          console.print("hello\n", ConsoleViewContentType.NORMAL_OUTPUT)
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        console.waitAllRequests()
      }.runAsStressTest()
        .start("${ConsoleViewImplTest::class.java.name}.testLargeConsolePerformance - console print")
    }
  }

  @PerformanceUnitTest
  @Test
  fun testPerformanceOfMergeableTokens(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    withCycleConsoleNoFolding(1000) { console: ConsoleViewImpl ->
      Benchmark.newBenchmark("console print with mergeable tokens") {
        console.clear()
        repeat(10_000_000) {
          console.print("xxx\n", ConsoleViewContentType.NORMAL_OUTPUT)
        }
        UIUtil.dispatchAllInvocationEvents()
        console.waitAllRequests()
        val model = DocumentMarkupModel.forDocument(console.editor!!.document, project, true)
        val highlighter = assertThat(model.allHighlighters.filter{it.isValid}).singleElement().actual()
        assertEquals(TextRange(0, console.editor!!.document.textLength), highlighter.textRange)
      }.runAsStressTest()
        .start("${ConsoleViewImplTest::class.java.name}.testPerformanceOfMergeableTokens - console print with mergeable tokens")
    }
  }

  private fun <T> withCycleConsoleNoFolding(capacityKB: Int, runnable: (ConsoleViewImpl) -> T): T {
    val uiSettings = UISettings.getInstance()
    val oldUse = uiSettings.overrideConsoleCycleBufferSize
    val oldSize = uiSettings.consoleCycleBufferSizeKb

    uiSettings.overrideConsoleCycleBufferSize = true
    uiSettings.consoleCycleBufferSizeKb = capacityKB
    // create new to reflect changed buffer size
    val console = createConsole(true, project)

    val point = ConsoleFolding.EP_NAME.point
    (point as ExtensionPointImpl<ConsoleFolding>).maskAll(mutableListOf(), console, false)
    assertThat(point.extensions).isEmpty()

    try {
      return runnable(console)
    }
    finally {
      Disposer.dispose(console)
      uiSettings.overrideConsoleCycleBufferSize = oldUse
      uiSettings.consoleCycleBufferSizeKb = oldSize
    }
  }

  @Test
  fun testBigOutputDoesntMemoryOverflow(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    withCycleConsoleNoFolding(100) { console: ConsoleViewImpl ->
      repeat(10000000) { i ->
        console.print("---- $i----", ConsoleViewContentType.NORMAL_OUTPUT)
      }
    }
  }

  @Test
  fun testCanPrintUserInputFromBackground(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val future = JobScheduler.getScheduler().submit { console.print("input", ConsoleViewContentType.USER_INPUT) }

    while (!future.isDone) {
      UIUtil.dispatchAllInvocationEvents()
    }
    future.get()
  }

  @Test
  fun testUserInputIsSentToProcessAfterNewLinePressed(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val testProcess = AnsiEscapeDecoderTest.createTestProcess()
    val outputStream = testProcess.outputStream as ByteArrayOutputStream

    AnsiEscapeDecoderTest.withProcessHandlerFrom(testProcess) { handler: ProcessHandler ->
      withCycleConsoleNoFolding(100) { console: ConsoleViewImpl ->
        console.attachToProcess(handler)
        outputStream.reset()
        console.print("I", ConsoleViewContentType.USER_INPUT)
        console.waitAllRequests()
        assertEquals(0, outputStream.size())
        console.print("K", ConsoleViewContentType.USER_INPUT)
        console.waitAllRequests()
        assertEquals(0, outputStream.size())
        console.print("\n", ConsoleViewContentType.USER_INPUT)
        console.waitAllRequests()
        assertEquals("IK\n", outputStream.toString())
      }
    }
  }

  @Test
  fun testUserTypingIsSentToProcessAfterNewLinePressed(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val testProcess = AnsiEscapeDecoderTest.createTestProcess()
    val outputStream = testProcess.outputStream as ByteArrayOutputStream

    AnsiEscapeDecoderTest.withProcessHandlerFrom(testProcess) { handler: ProcessHandler ->
      withCycleConsoleNoFolding(100) { console: ConsoleViewImpl ->
        console.attachToProcess(handler)
        outputStream.reset()
        val editor = console.editor!!

        typeIn(editor, 'X')
        console.waitAllRequests()
        assertEquals(0, outputStream.size())

        typeIn(editor, 'Y')
        console.waitAllRequests()
        assertEquals(0, outputStream.size())

        typeIn(editor, '\n')
        console.waitAllRequests()
        assertEquals(3, outputStream.size())
        assertEquals("XY\n", outputStream.toString())
      }
    }
  }


  @Test
  fun testCompleteLinesWhenMessagesArePrintedConcurrently(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    assertCompleteLines("stdout ", 20000, 2, "stderr ", 20000, 3, 10)
    assertCompleteLines("stdout ", 20000, 5, "stderr ", 20000, 7, 10)
    assertCompleteLines("info: ", 20000, 11, "error: ", 20000, 13, 10)
    assertCompleteLines("Hello", 40000, 199, "Bye", 40000, 101, 5)
  }

  private fun assertCompleteLines(
    stdoutLinePrefix: String, stdoutLines: Int, stdoutBufferSize: Int,
    stderrLinePrefix: String, stderrLines: Int, stderrBufferSize: Int,
    rerunCount: Int
  ) {
    val processHandler: ProcessHandler = NopProcessHandler()
    console.attachToProcess(processHandler)
    repeat(rerunCount) {
      console.clear()
      console.waitAllRequests()
      val estimatedPrintedChars = stdoutLines * (stdoutLinePrefix.length + stdoutLines.toString().length + 1) +
                                  stderrLines * (stderrLinePrefix.length + stderrLines.toString().length + 1)
      assertTrue(ConsoleBuffer.getCycleBufferSize() > estimatedPrintedChars)
      val stdout = sendMessagesInBackground(processHandler, stdoutLinePrefix, stdoutLines, ProcessOutputType.STDOUT,
                                                       stdoutBufferSize)
      val stderr = sendMessagesInBackground(processHandler, stderrLinePrefix, stderrLines, ProcessOutputType.STDERR,
                                                       stderrBufferSize)
      stdout.get()
      stderr.get()
      (console.state as ConsoleViewRunningState).streamsSynchronizer!!.waitForAllFlushed()
      console.flushDeferredText()
      val text = consoleEditor.document.text
      val lines = StringUtil.splitByLinesKeepSeparators(text)
      var readStdoutLines = 0
      var readStderrLines = 0
      for (line in lines) {
        if (line.startsWith(stdoutLinePrefix)) {
          assertEquals(stdoutLinePrefix + (readStdoutLines + 1) + LineSeparator.LF.separatorString, line)
          readStdoutLines++
        }
        else {
          assertEquals(stderrLinePrefix + (readStderrLines + 1) + LineSeparator.LF.separatorString, line)
          readStderrLines++
        }
      }
      assertEquals(stdoutLines, readStdoutLines)
      assertEquals(stderrLines, readStderrLines)
    }
  }

  private fun sendMessagesInBackground(
    processHandler: ProcessHandler,
    linePrefix: String,
    lineCount: Int,
    outputType: ProcessOutputType,
    bufferSize: Int
  ): Future<*> {
    return ApplicationManager.getApplication().executeOnPooledThread {
      var bufferRestSize = bufferSize
      for (i in 1..lineCount) {
        val text = linePrefix + i + LineSeparator.LF.separatorString
        var printedTextSize = 0
        while (printedTextSize < text.length) {
          if (bufferRestSize == 0) {
            bufferRestSize = bufferSize
          }
          val endInd = min(printedTextSize + bufferRestSize, text.length)
          val textToPrint = text.substring(printedTextSize, endInd)
          processHandler.notifyTextAvailable(textToPrint, outputType)
          bufferRestSize -= textToPrint.length
          printedTextSize += textToPrint.length
        }
      }
    }
  }

  @Test
  fun testBackspaceDoesDeleteTheLastTypedChar(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.print("xxxx", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("a", ConsoleViewContentType.USER_INPUT)
    console.print("b", ConsoleViewContentType.USER_INPUT)
    console.print("c", ConsoleViewContentType.USER_INPUT)
    console.print("d", ConsoleViewContentType.USER_INPUT)
    console.flushDeferredText()
    assertEquals("xxxxabcd", consoleEditor.document.text)

    backspace()
    assertEquals("xxxxabc", consoleEditor.document.text)
    backspace()
    assertEquals("xxxxab", consoleEditor.document.text)
    backspace()
    assertEquals("xxxxa", consoleEditor.document.text)
    backspace()
    assertEquals("xxxx", consoleEditor.document.text)
  }

  private fun backspace() {
    val handler = ActionManager.getInstance().getAction(IdeActions.ACTION_EDITOR_BACKSPACE)
    CommandProcessor.getInstance().executeCommand(project,
                                                  { EditorTestUtil.executeAction(consoleEditor, true, handler) },
                                                  "", null, consoleEditor.document)
  }

  @Test
  fun testCRPrintCR(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    repeat(25) { i ->
      console.print("\r" + i, ConsoleViewContentType.NORMAL_OUTPUT)
      Thread.sleep(100)
    }
    console.flushDeferredText()
    console.waitAllRequests()
    assertEquals("24", console.text)
  }

  @Test
  fun testInputFilter(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    Disposer.dispose(console) // have to re-init extensions
    val registered = mutableListOf<Pair<String?, ConsoleViewContentType?>?>()
    val crazyProvider = ConsoleInputFilterProvider { _: Project? ->
      arrayOf(InputFilter { text: String?, contentType: ConsoleViewContentType? ->
        registered.add(Pair(text, contentType))
        listOf(OpenApiPair("+!$text-!", contentType))
      })
    }
    ConsoleInputFilterProvider.INPUT_FILTER_PROVIDERS.point.registerExtension(crazyProvider, testRootDisposable)
    console = createConsole()
    val expectedText = StringBuilder()
    val expectedRegisteredTokens = mutableListOf<Pair<String?, ConsoleViewContentType?>?>()
    repeat(25) { i ->
      val chunk = i.toString()

      console.print(chunk, ConsoleViewContentType.USER_INPUT)
      expectedText.append("+!$i-!")
      expectedRegisteredTokens.add(Pair(chunk, ConsoleViewContentType.USER_INPUT))

      chunk.forEach { c ->
        typeIn(consoleEditor, c)
        expectedText.append("+!$c-!")
        expectedRegisteredTokens.add(
          Pair(c.toString(), ConsoleViewContentType.USER_INPUT))
      }
    }
    console.flushDeferredText()
    console.waitAllRequests()
    assertEquals(expectedText.toString(), console.text)
    assertEquals(expectedRegisteredTokens, registered)
  }

  @Test
  fun testAddedAndRemovedInputFilter(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    var passThroughFilterCalls = 0
    val registered = mutableListOf<Pair<String, ConsoleViewContentType>>()
    val passThroughFilter = InputFilter { _, _ ->
      passThroughFilterCalls++
      null
    }
    val wrappingFilter = InputFilter { text, contentType ->
      registered.add(Pair(text, contentType))
      listOf(OpenApiPair("[$text]", contentType))
    }
    console.addInputFilter(passThroughFilter)
    console.addInputFilter(wrappingFilter)

    console.print("chunk", ConsoleViewContentType.USER_INPUT)
    console.flushDeferredText()
    console.waitAllRequests()

    assertEquals("[chunk]", console.text)
    assertEquals(1, passThroughFilterCalls)
    assertEquals(listOf(Pair("chunk", ConsoleViewContentType.USER_INPUT)), registered)

    console.removeInputFilter(wrappingFilter)
    console.print("next", ConsoleViewContentType.USER_INPUT)
    console.flushDeferredText()
    console.waitAllRequests()

    assertEquals("[chunk]next", console.text)
    assertEquals(2, passThroughFilterCalls)
    assertEquals(listOf(Pair("chunk", ConsoleViewContentType.USER_INPUT)), registered)
  }

  @Test
  fun testConsoleDependentInputFilter(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    Disposer.dispose(console) // have to re-init extensions
    val filterProvider: ConsoleDependentInputFilterProvider = object : ConsoleDependentInputFilterProvider() {
      override fun getDefaultFilters(
        consoleView: ConsoleView,
        project: Project,
        scope: GlobalSearchScope
      ): MutableList<InputFilter?> {
        return mutableListOf(InputFilter { text: String?, contentType: ConsoleViewContentType? ->
          mutableListOf(OpenApiPair("!$text!", contentType))
        })
      }
    }
    maskExtensions(
      ConsoleInputFilterProvider.INPUT_FILTER_PROVIDERS,
      listOf(filterProvider),
      testRootDisposable)

    console = createConsole(true, project)
    console.print("Foo", ConsoleViewContentType.USER_INPUT)
    console.print("Bar", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("Baz", ConsoleViewContentType.ERROR_OUTPUT)
    console.flushDeferredText()
    console.waitAllRequests()
    assertEquals("!Foo!!Bar!!Baz!", console.text)
  }

  @Test
  fun testFailedConsoleInitializationDoesNotLeak(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    var failedConsole: ConsoleView? = null
    val filterProvider = object : ConsoleDependentInputFilterProvider() {
      override fun getDefaultFilters(consoleView: ConsoleView, project: Project, scope: GlobalSearchScope): List<InputFilter> {
        failedConsole = consoleView
        throw AlreadyDisposedException("The project closed during console initialization")
      }
    }
    maskExtensions(ConsoleInputFilterProvider.INPUT_FILTER_PROVIDERS, listOf(filterProvider), testRootDisposable)

    try {
      assertThrows(AlreadyDisposedException::class.java) { ConsoleViewImpl(project, true) }
      Disposer.getTree().assertNoReferenceKeptInTree(checkNotNull(failedConsole))
    }
    finally {
      failedConsole?.let { Disposer.dispose(it) }
    }
  }

  @Test
  fun testCustomFiltersPrecedence(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val predefinedHyperlink = HyperlinkInfo { _: Project? -> }
    val predefinedFilter = Filter { _: String?, _: Int -> Filter.Result(0, 1, predefinedHyperlink) }
    val customHyperlink = HyperlinkInfo { _: Project? -> }
    val customFilter = Filter { _: String?, _: Int -> Filter.Result(0, 10, customHyperlink) }

    Disposer.dispose(console) // have to re-init extensions

    val predefinedProvider = ConsoleFilterProvider { _: Project? -> arrayOf(predefinedFilter) }
    maskExtensions(
      ConsoleFilterProvider.FILTER_PROVIDERS,
      listOf(predefinedProvider),
      testRootDisposable)

    console = createConsole(true, project)
    console.addMessageFilter(customFilter)
    console.print("foo bar buz test", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()
    console.waitAllRequests()

    val hyperlinks = console.getHyperlinks()!!
    assertNotNull(hyperlinks.getHyperlinkAt(0))
    assertEquals(customHyperlink, hyperlinks.getHyperlinkAt(0))
    assertNotNull(hyperlinks.getHyperlinkAt(10))
    assertEquals(customHyperlink, hyperlinks.getHyperlinkAt(10))
  }

  @Test
  fun testSeveralUpdatesDoNotProduceDuplicateHyperlinks(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val customHyperlink = HyperlinkInfo { _: Project? -> }
    val customFilter = Filter { _: String?, _: Int ->
      TimeUnit.MILLISECONDS.sleep(100)
      Filter.Result(0, 10, customHyperlink)
    }
    console.addMessageFilter(customFilter)
    console.print("the only line", ConsoleViewContentType.NORMAL_OUTPUT)
    console.waitAllRequests()
    repeat(10) {
      console.rehighlightHyperlinksAndFoldings()
    }
    console.waitAllRequests()
    val hyperlinks = console.getHyperlinks()!!
    hyperlinks.waitForPendingFilters(2000)
    assertEquals(1, hyperlinks.findAllHyperlinksOnLine(0).size)
  }


  @Test
  fun testExpirableTokenProvider() {
    val tokenProvider = ExpirableTokenProvider()
    val token1 = tokenProvider.createExpirable()

    assertFalse(token1.isExpired())

    tokenProvider.invalidateAll()
    assertTrue(token1.isExpired())

    val token2 = tokenProvider.createExpirable()
    assertFalse(token2.isExpired())
  }

  @Test
  fun testNotHighlightedWhenExpired(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val customHyperlink = HyperlinkInfo { _: Project? -> }
    val customFilter = Filter { _: String?, _: Int ->
      TimeUnit.MILLISECONDS.sleep(500)
      Filter.Result(0, 10, customHyperlink)
    }
    console.addMessageFilter(customFilter)
    console.print("the only line", ConsoleViewContentType.NORMAL_OUTPUT)
    console.waitAllRequests()
    console.getHyperlinks()!!.waitForPendingFilters(2000)
    assertEquals(1, console.getHyperlinks()!!.findAllHyperlinksOnLine(0).size)

    // ^-- not highlighted when expired
    console.rehighlightHyperlinksAndFoldings()
    console.invalidateFiltersExpirableTokens()
    console.getHyperlinks()!!.waitForPendingFilters(2000)
    assertEquals(0, console.getHyperlinks()!!.findAllHyperlinksOnLine(0).size)
    // ^-- highlighted when no expiration
  }

  @Test
  fun testBackspaceDeletesPreviousOutput(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    assertPrintedText(arrayOf("Test", "\b"), "Tes")
    assertPrintedText(arrayOf("Test", "\b", "\b"), "Te")
    assertPrintedText(arrayOf("Hello", "\b\b\b\b", "allo"), "Hallo")
    assertPrintedText(arrayOf("A\b\b\bha\bop", "\bul\bpp", "\b\bsl\be"), "house")
    assertPrintedText(arrayOf("\b\bTest\b\b\b\b\b", "Done", "\b\b\b"), "D")
    assertPrintedText(arrayOf("\b\b\b\b\b\b\b"), "")
    assertPrintedText(arrayOf("The\b\b\b\b", "first lint", "\be\n",
                                      "\b\b\bsecond lone", "\b\b\bine\n",
                                      "\bthird\b\b\b\b\b\b\b\bthe third line"), "first line\nsecond line\nthe third line")
    assertPrintedText(arrayOf("\n\n\b\bStart\nEnq\bd"), "\n\nStart\nEnd")
    assertPrintedText(arrayOf("\nEnter your pass:", "\rsecreq\bt"), "\nsecret")
    assertPrintedText(arrayOf("test\b\b\b\b\b\bline1\n\blinee\b2\r\n\blin\b\b\b\bline?", "\b3\n", "Done\n"),
                      "line1\nline2\nline3\nDone\n")
  }

  private fun assertPrintedText(textToPrint: Array<String>, expectedText: String) {
    console.clear()
    console.waitAllRequests()
    assertEquals("", console.text)
    for (text in textToPrint) {
      console.print(text, ConsoleViewContentType.NORMAL_OUTPUT)
    }
    console.flushDeferredText()
    assertEquals(expectedText, console.text)

    console.clear()
    console.waitAllRequests()
    assertEquals("", console.text)
    for (text in textToPrint) {
      console.print(text, ConsoleViewContentType.NORMAL_OUTPUT)
      console.flushDeferredText()
    }
    assertEquals(expectedText, console.text)
  }

  @PerformanceUnitTest
  @Test
  fun testBackspacePerformance(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val nCopies = 10000
    val `in` = StringUtil.repeat("\na\nb\bc", nCopies)
    Benchmark.newBenchmark("print newlines with backspace") {
      repeat(2) {
        console.clear()
        val printCount = ConsoleBuffer.getCycleBufferSize() / `in`.length
        repeat(printCount) {
          console.print(`in`, ConsoleViewContentType.NORMAL_OUTPUT)
        }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        console.waitAllRequests()
        assertEquals(printCount.toLong() * nCopies * "\na\nc".length, console.contentSize.toLong())
      }
    }.runAsStressTest()
      .start("${ConsoleViewImplTest::class.java.name}.testBackspacePerformance - print newlines with backspace")
  }

  @Test
  fun testBackspaceChangesHighlightingRanges1(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.print("Starting\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("Hello", ConsoleViewContentType.ERROR_OUTPUT)
    console.print("\b\b\b\bDone", ConsoleViewContentType.SYSTEM_OUTPUT)
    console.flushDeferredText()
    assertEquals("Starting\nHDone", console.text)

    val actualHighlighters = allRangeHighlighters
    assertMarkersEqual(actualHighlighters,
                       ExpectedHighlighter(0, 9, ConsoleViewContentType.NORMAL_OUTPUT),
                       ExpectedHighlighter(9, 10, ConsoleViewContentType.ERROR_OUTPUT),
                       ExpectedHighlighter(10, 14, ConsoleViewContentType.SYSTEM_OUTPUT)
    )
  }

  @Test
  fun testBackspaceChangesHighlightingRanges2(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.print("Ready\n\bSet\b\b\b\b\bSteady\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("\b\b\bGo", ConsoleViewContentType.ERROR_OUTPUT)
    console.print("token1", ConsoleViewContentType.SYSTEM_OUTPUT)
    console.print("\b\b\b\btoken2\bX\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("temp", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("\b\b\b\b\b\b\b\b\b", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("_", ConsoleViewContentType.SYSTEM_OUTPUT)
    console.print("Done", ConsoleViewContentType.SYSTEM_OUTPUT)
    console.flushDeferredText()

    assertEquals("Ready\nSteady\nGototokenX\n_Done", console.text)
    assertMarkersEqual(allRangeHighlighters,
                       ExpectedHighlighter(0, 13, ConsoleViewContentType.NORMAL_OUTPUT),  // Ready\nSteady\n
                       ExpectedHighlighter(13, 15, ConsoleViewContentType.ERROR_OUTPUT),  // Go
                       ExpectedHighlighter(15, 17, ConsoleViewContentType.SYSTEM_OUTPUT),  // to
                       ExpectedHighlighter(17, 24, ConsoleViewContentType.NORMAL_OUTPUT),  // tokenX\n
                       ExpectedHighlighter(24, 29, ConsoleViewContentType.SYSTEM_OUTPUT) // Done
    )
  }

  @Test
  fun testBackspaceChangesHighlightingRanges3(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.print("Test1\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("Test2", ConsoleViewContentType.SYSTEM_OUTPUT)
    console.print("\b\b\b\b\b\b", ConsoleViewContentType.ERROR_OUTPUT)
    console.flushDeferredText()

    assertEquals("Test1\n", console.text)
    assertMarkersEqual(allRangeHighlighters,
                       ExpectedHighlighter(0, 6, ConsoleViewContentType.NORMAL_OUTPUT) // Test1\n
    )
  }

  @Test
  fun testSimpleFoldGrows(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("FOO", false) {})

    console.print("0 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("2 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("3 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("4 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()
    console.flushDeferredText()

    val region = assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual()
    assertEquals("folded (FOO)", region.placeholderText)
    assertEquals(1 to 3, region.lines)
  }

  @Test
  fun testTwoRegions(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("FOO", false) {})

    console.print("0 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("2 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("3 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("4 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    val regions = consoleEditor.foldingModel.allFoldRegions
    assertThat(regions).hasSize(2)
  }

  @Test
  fun testEndedFoldKeptAsIs(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("FOO", false) {})

    console.print("0 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    assertThat(consoleEditor.foldingModel.allFoldRegions).hasSize(1)

    console.print("2 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    val region = assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual()
    assertEquals("folded (FOO)", region.placeholderText)
    assertEquals(1 to 1, region.lines)
  }

  @Test
  fun testFoldsAttachingAtTheBeginning(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("FOO", true) {})

    console.print("0 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    val region = assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual()
    assertEquals("folded (FOO)", region.placeholderText)
    assertEquals(0 to 1, region.lines)
  }

  @Test
  fun testSubsequentFoldsAreCombined(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("FOO", true) {})

    console.print("0 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    assertThat(consoleEditor.foldingModel.allFoldRegions).hasSize(1)

    console.print("2 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("3 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    val region = assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual()
    assertEquals("folded (FOO)", region.placeholderText)
    assertEquals(0 to 2, region.lines)

    console.print("4 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("5 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    assertThat(consoleEditor.foldingModel.allFoldRegions).hasSize(2)
  }

  @Test
  fun testSubsequentNonAttachedFoldsAreCombined(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("FOO", false) {})

    console.print("0 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    assertThat(consoleEditor.foldingModel.allFoldRegions).hasSize(1)

    console.print("2 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("3 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    val region = assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual()
    assertEquals("folded (FOO)", region.placeholderText)
    assertEquals(1 to 2, region.lines)

    console.print("4 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("5 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    assertThat(consoleEditor.foldingModel.allFoldRegions).hasSize(2)
  }

  @Test
  fun testSubsequentExpandedFoldsAreCombined(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("FOO", true) {})

    console.print("0 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    assertThat(consoleEditor.foldingModel.allFoldRegions).hasSize(1)

    consoleEditor.foldingModel.runBatchFoldingOperation {
      val firstRegion = assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual()
      firstRegion.setExpanded(true)
    }

    console.print("2 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("3 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    val region = assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual()
    assertEquals("folded (FOO)", region.placeholderText)
    assertEquals(0 to 2, region.lines)

    console.print("4 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("5 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    val regions = consoleEditor.foldingModel.allFoldRegions
    assertThat(regions).hasSize(2)
    assertTrue(regions[0].isExpanded())
    assertFalse(regions[1].isExpanded())
  }

  @Test
  fun testClearPrintConsoleSizeConsistency(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    withCycleConsoleNoFolding(1000) { consoleView: ConsoleViewImpl ->
      val text = "long text"
      consoleView.print(text, ConsoleViewContentType.SYSTEM_OUTPUT)
      consoleView.waitAllRequests()
      //editor contains `text`
      assertEquals(text.length, consoleView.editor!!.document.textLength)
      consoleView.clear()
      consoleView.print(text, ConsoleViewContentType.SYSTEM_OUTPUT)
      //assert console's editor text which is about to be cleared is not added
      assertEquals(text.length, consoleView.contentSize)
    }
  }

  @Test
  fun testSubsequentExpandedNonAttachedFoldsAreCombined(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("FOO", false) {})

    console.print("0 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    assertThat(consoleEditor.foldingModel.allFoldRegions).hasSize(1)

    consoleEditor.foldingModel.runBatchFoldingOperation {
      val firstRegion = assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual()
      firstRegion.setExpanded(true)
    }

    console.print("2 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("3 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    val region = assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual()
    assertEquals("folded (FOO)", region.placeholderText)
    assertEquals(1 to 2, region.lines)

    console.print("4 FOO a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("5 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    val regions = consoleEditor.foldingModel.allFoldRegions
    assertThat(regions).hasSize(2)
    assertTrue(regions[0].isExpanded())
    assertFalse(regions[1].isExpanded())
  }

  @Test
  fun testSimpleNestedFolds(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("OUTER", false, nestingPriority = 20) {})
    registerFoldingExtension(object : FakeConsoleFolding("INNER", false, nestingPriority = 10) {})

    console.print("0 a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 OUTER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("2 OUTER INNER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    assertThat(consoleEditor.foldingModel.allFoldRegions).hasSize(2)

    console.print("3 OUTER INNER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("4 OUTER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("5 a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    assertEquals(
      setOf(
        (1 to 4) to "folded (OUTER)",
        (2 to 3) to "folded (INNER)",
      ),
      consoleEditor.foldingModel.allFoldRegions
        .map { it.linesAndPlaceholder }
        .toSet())
  }

  @Test
  fun testBreakingNestedFolds(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("OUTER", false, nestingPriority = 20) {})
    registerFoldingExtension(object : FakeConsoleFolding("INNER", false, nestingPriority = 10) {})

    console.print("0 a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 INNER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("2 OUTER INNER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("3 OUTER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("4 OUTER INNER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("5 INNER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("6 a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    assertEquals(
      setOf(
        (1 to 1) to "folded (INNER)",
        (2 to 4) to "folded (OUTER)",
        (2 to 2) to "folded (INNER)",
        (4 to 4) to "folded (INNER)",
        (5 to 5) to "folded (INNER)",
      ),
      consoleEditor.foldingModel.allFoldRegions
        .map { it.linesAndPlaceholder }
        .toSet())
  }

  @Test
  fun testConflictingSingleLineIdenticalFolds(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("OUTER", false, nestingPriority = 20) {})
    registerFoldingExtension(object : FakeConsoleFolding("INNER", false, nestingPriority = 10) {})

    console.print("0 a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 OUTER INNER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("2 a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    val region = assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual()
    assertEquals("folded (OUTER)", region.placeholderText)
    assertEquals(1 to 1, region.lines)
  }

  @Test
  fun testConflictingSingleLineFoldsReversedExtensionsOrder(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("INNER", false, nestingPriority = 10) {})
    registerFoldingExtension(object : FakeConsoleFolding("OUTER", false, nestingPriority = 20) {})

    console.print("0 a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 OUTER INNER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("2 a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    val region = assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual()
    assertEquals("folded (OUTER)", region.placeholderText)
    assertEquals(1 to 1, region.lines)
  }

  @Test
  fun testConflictingStartOfNestingFolds1(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("OUTER", attachedToThePreviousLine = false, nestingPriority = 20) {})
    registerFoldingExtension(object : FakeConsoleFolding("INNER", attachedToThePreviousLine = true, nestingPriority = 10) {})

    console.print("0 a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 OUTER INNER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("2 OUTER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("3 OUTER INNER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("4 a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    assertEquals(
      setOf(
        (1 to 1) to "folded (INNER)",
        (1 to 3) to "folded (OUTER)",
        (2 to 3) to "folded (INNER)",
      ),
      consoleEditor.foldingModel.allFoldRegions
        .map { it.linesAndPlaceholder }
        .toSet())
  }

  @Test
  fun testConflictingStartOfNestingFolds2(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    registerFoldingExtension(object : FakeConsoleFolding("OUTER", attachedToThePreviousLine = true, nestingPriority = 20) {})
    registerFoldingExtension(object : FakeConsoleFolding("INNER", attachedToThePreviousLine = false, nestingPriority = 10) {})

    console.print("0 a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("1 OUTER INNER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("2 OUTER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("3 OUTER INNER a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.print("4 a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.flushDeferredText()

    assertEquals(
      setOf(
        (1 to 1) to "folded (INNER)",
        (0 to 3) to "folded (OUTER)",
        (3 to 3) to "folded (INNER)",
      ),
      consoleEditor.foldingModel.allFoldRegions
        .map { it.linesAndPlaceholder }
        .toSet())
  }

  @Test
  fun testFoldingIsPreparedOffEdtBeforeScheduledFlush(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val folding = PreparingConsoleFolding(CountDownLatch(0))
    recreateConsoleWithFolding(folding)

    console.print("0 BAR a\n1 FOO a\n2 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
    console.waitAllRequests()

    assertEquals(listOf(false), folding.preparationsOnEdt)
    assertFalse(folding.isAskedBeforePreparation)
    assertEquals(1 to 1, assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual().lines)
  }

  @Test
  fun testTextPrintedDuringFoldingPreparationIsFlushedAfterIt(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val preparationGate = CountDownLatch(1)
    val folding = PreparingConsoleFolding(preparationGate)
    try {
      recreateConsoleWithFolding(folding)

      console.print("old\n", ConsoleViewContentType.NORMAL_OUTPUT)
      console.clear()
      console.print("0 BAR a\n1 FOO a\n2 BAR a\n", ConsoleViewContentType.NORMAL_OUTPUT)
      TimeoutUtil.sleep(LONGER_THAN_FLUSH_DELAY_MS)
      UIUtil.dispatchAllInvocationEvents()

      assertText("")
    }
    finally {
      preparationGate.countDown()
    }
    console.waitAllRequests()

    assertFalse(folding.isAskedBeforePreparation)
    assertText("0 BAR a\n1 FOO a\n2 BAR a\n")
    assertEquals(1 to 1, assertThat(consoleEditor.foldingModel.allFoldRegions).singleElement().actual().lines)
  }

  /**
   * Replaces [console] with a new console that sees [folding] from its creation on.
   * It waits for the folding preparation of the old console first, so that only the new console prepares [folding].
   */
  private fun recreateConsoleWithFolding(folding: ConsoleFolding) {
    console.waitAllRequests()
    ApplicationManager.getApplication().registerExtension(ConsoleFolding.EP_NAME, folding, testRootDisposable)
    Disposer.dispose(console)
    console = createConsole()
  }

  private fun registerFoldingExtension(consoleFolding: FakeConsoleFolding) {
    ApplicationManager.getApplication().registerExtension(ConsoleFolding.EP_NAME, consoleFolding, console)
  }

  /** Folds the lines with `FOO`, and blocks each call of [prepareInBackground] until [preparationGate] opens. */
  private class PreparingConsoleFolding(private val preparationGate: CountDownLatch) : FakeConsoleFolding("FOO", false) {
    /** Holds one element for each call of [prepareInBackground]: `true` when the call ran on the EDT. */
    val preparationsOnEdt: MutableList<Boolean> = CopyOnWriteArrayList()

    @Volatile
    private var isPrepared = false

    @Volatile
    var isAskedBeforePreparation: Boolean = false
      private set

    override fun prepareInBackground() {
      preparationsOnEdt.add(EDT.isCurrentThreadEdt())
      preparationGate.await(30, TimeUnit.SECONDS)
      isPrepared = true
    }

    override fun isEnabledForConsole(consoleView: ConsoleView): Boolean {
      checkPrepared()
      return super.isEnabledForConsole(consoleView)
    }

    override fun shouldFoldLine(project: Project, line: String): Boolean {
      checkPrepared()
      return super.shouldFoldLine(project, line)
    }

    private fun checkPrepared() {
      if (!isPrepared) isAskedBeforePreparation = true
    }
  }

  private abstract class FakeConsoleFolding(private val marker: String, private val attachedToThePreviousLine: Boolean, private val nestingPriority: Int = 0) : ConsoleFolding() {
    override fun shouldFoldLine(project: Project, line: String) =
      line.contains(marker)
    override fun getPlaceholderText(project: Project, lines: MutableList<String>) =
      "folded ($marker)"
    override fun shouldBeAttachedToThePreviousLine() =
      attachedToThePreviousLine
    override fun getNestingPriority() =
      nestingPriority
  }

  private val FoldRegion.lines: Pair<Int, Int>
    get() =
      document.getLineNumber(startOffset) to document.getLineNumber(endOffset)

  private val FoldRegion.linesAndPlaceholder: Pair<Pair<Int, Int>, String>
    get() =
      lines to placeholderText

  private val allRangeHighlighters: List<RangeHighlighter>
    get() {
      val model = DocumentMarkupModel.forDocument(consoleEditor.document, project, true)
      val highlighters = model.allHighlighters
      Arrays.sort(highlighters, Comparator.comparingInt { obj: RangeMarker -> obj.startOffset }.thenComparingInt { obj: RangeMarker -> obj.endOffset })
      return highlighters.filter{it.isValid}
    }

  private fun assertMarkersEqual(actual: List<RangeHighlighter>, vararg expected: ExpectedHighlighter) {
    assertEquals(expected.size, actual.size)
    for (i in expected.indices) {
      assertMarkerEquals(expected[i], actual[i])
    }
  }

  private fun assertMarkerEquals(expected: ExpectedHighlighter, actual: RangeHighlighter) {
    assertEquals(expected.myStartOffset, actual.startOffset)
    assertEquals(expected.myEndOffset, actual.endOffset)
    assertEquals(expected.myContentType.attributes, actual.getTextAttributes(null))
    assertEquals(expected.myContentType.attributesKey, actual.textAttributesKey)
  }

  private class ExpectedHighlighter(
    val myStartOffset: Int,
    val myEndOffset: Int,
    val myContentType: ConsoleViewContentType
  )

  @Test
  fun testTypingMustLeadToMergedUserInputTokensAtTheDocumentEnd(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.type(consoleEditor, "/")
    console.flushDeferredText()
    assertEquals("/", console.text)
    assertMarkersEqual(allRangeHighlighters,
                       ExpectedHighlighter(0, 1, ConsoleViewContentType.USER_INPUT)
    )

    console.type(consoleEditor, "/")
    console.flushDeferredText()
    assertEquals("//", console.text)
    assertMarkersEqual(allRangeHighlighters,
                       ExpectedHighlighter(0, 2, ConsoleViewContentType.USER_INPUT)
    )
  }

  @Test
  fun testComputeTextToSendWithSnapshotHighlighters(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    Disposer.dispose(console)
    RangeMarkersImpl.usePMarkerImplementationIn<RuntimeException> {
      console = createConsole() // otherwise the console might be created with old tree RangeMarkers and now will try to create more snapshot-based RangeMarkers and fail
      console.print("first", ConsoleViewContentType.USER_INPUT)
      console.print("output", ConsoleViewContentType.NORMAL_OUTPUT)
      console.print("second", ConsoleViewContentType.USER_INPUT)
      console.flushDeferredText()
      console.waitAllRequests()
      consoleEditor.caretModel.moveToOffset(consoleEditor.document.textLength)

      assertEquals("firstsecond", ConsoleTokenUtil.computeTextToSend(consoleEditor, project).toString())
      assertEquals("", ConsoleTokenUtil.computeTextToSend(consoleEditor, project).toString())
    }
  }

  @Test
  fun testEnterDuringTypingMustSeparateUserInputTokens(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    console.type(consoleEditor, "2")
    console.flushDeferredText()
    assertEquals("2", console.text)
    assertMarkersEqual(allRangeHighlighters,
                       ExpectedHighlighter(0, 1, ConsoleViewContentType.USER_INPUT)
    )
    console.type(consoleEditor, "\n")
    console.flushDeferredText()
    console.type(consoleEditor, "3")
    console.flushDeferredText()
    console.type(consoleEditor, "\n")
    console.flushDeferredText()
    assertEquals("2\n3\n", console.text)
    assertMarkersEqual(allRangeHighlighters,
                       ExpectedHighlighter(0, 1, ConsoleViewContentType.USER_INPUT),
                       ExpectedHighlighter(1, 2, ConsoleViewContentType.USER_INPUT),
                       ExpectedHighlighter(2, 3, ConsoleViewContentType.USER_INPUT),
                       ExpectedHighlighter(3, 4, ConsoleViewContentType.USER_INPUT)
    )
  }

  @Test
  fun testInputMethodComposedTextIsShownAsInlayUntilCommit(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val initialText = "foo"
    console.type(consoleEditor, initialText)
    console.flushDeferredText()

    // Typing 쇼 on a 2-Set Korean layout using QWERTY keyboard:
    // `t` composes ㅅ, `y` turns it into 쇼, and any other key commits it.
    dispatchInputMethodEvent("", "ㅅ")
    assertText(initialText)
    assertComposedText("ㅅ")

    dispatchInputMethodEvent("", "쇼")
    assertText(initialText)
    assertComposedText("쇼")

    dispatchInputMethodEvent("쇼", "")
    assertText("${initialText}쇼")
    assertNoComposedText()
  }

  @Test
  fun testInputMethodComposingKeepsSelectionUntilCommit(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val initialText = "foo"
    console.type(consoleEditor, initialText)
    console.flushDeferredText()
    consoleEditor.selectionModel.setSelection(1, 3)

    dispatchInputMethodEvent("", "ㅅ")
    assertText(initialText)
    assertSelectedText("oo")
    assertComposedText("ㅅ")

    dispatchInputMethodEvent("", "쇼")
    assertText(initialText)
    assertSelectedText("oo")
    assertComposedText("쇼")

    dispatchInputMethodEvent("쇼", "")
    assertText("${initialText.take(1)}쇼")
    assertSelectedText(null)
    assertNoComposedText()
  }

  /**
   * Sends an IME event to the console editor, like the one AWT delivers while the user is
   * composing text, and waits until the console has processed it.
   */
  private fun dispatchInputMethodEvent(committedText: String, composedText: String) {
    val component = consoleEditor.contentComponent
    component.dispatchEvent(InputMethodEvent(
      component,
      InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
      AttributedString(committedText + composedText).iterator,
      committedText.length,
      if (composedText.isEmpty()) null else TextHitInfo.leading(composedText.length),
      null,
    ))
    console.waitAllRequests()
  }

  private fun inputMethodInlays() = consoleEditor.inlayModel.getInlineElementsInRange(0, consoleEditor.document.textLength)

  /** Checks that [expected] is the only composed text on screen and that it is shown at the caret. */
  private fun assertComposedText(expected: String) {
    val inlay = assertThat(inputMethodInlays()).singleElement().actual()
    assertEquals(consoleEditor.caretModel.offset, inlay.offset)
    assertEquals(expected, assertInstanceOf(InputMethodInlayRenderer::class.java, inlay.renderer).text)
  }

  private fun assertNoComposedText() {
    assertThat(inputMethodInlays()).isEmpty()
  }

  private fun assertText(expected: String) {
    assertEquals(expected, consoleEditor.document.text)
  }

  private fun assertSelectedText(expected: String?) {
    assertEquals(expected, consoleEditor.selectionModel.selectedText)
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    private val TEST_TIMEOUT = 2.minutes
    /** The default cycle buffer, 1 MiB, as `idea.cycle.buffer.size` gives it. */
    private const val CYCLE_BUFFER_KB = 1024
    /** 25,000 lines of 37 characters fill about 900 KiB, so two such prints cross the 1 MiB limit. */
    private const val TRIM_TEST_LINES = 25_000
    private const val RUNS_PER_LINE = 18

    /** Exceeds the default of `ConsoleViewImpl.DEFAULT_FLUSH_DELAY`, which the `console.flush.delay.ms` property sets. */
    private const val LONGER_THAN_FLUSH_DELAY_MS = 500L

    @JvmStatic
    fun createConsole(usePredefinedMessageFilter: Boolean, project: Project): ConsoleViewImpl {
      val console = ConsoleViewImpl(project,
                                    GlobalSearchScope.allScope(project),
                                    false,
                                    usePredefinedMessageFilter)
      console.component // initConsoleEditor()
      val processHandler: ProcessHandler = NopProcessHandler()
      processHandler.startNotify()
      console.attachToProcess(processHandler)
      return console
    }

    private fun typeIn(editor: Editor, c: Char) {
      EditorActionManager.getInstance()
      val action = TypedAction.getInstance()
      val dataContext = (editor as EditorEx).dataContext

      EditorTestFixture.runLetterTyping(c, editor, editor.project) { action.actionPerformed(editor, c, dataContext) }
    }
  }

  /**
   * IJPL-264911. A console that keeps many highlighters (one per content-type run) trims its cycle buffer.
   * The test measures the work on the EDT when the flush crosses the limit and removes most of the highlighters.
   * The control is the same text with one content type: the console merges it into one highlighter.
   */
  @Test
  fun testCycleBufferTrimWithManyHighlightersIsNotMuchSlowerThanWithOne(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    val oneTypeMs = withCycleConsoleNoFolding(CYCLE_BUFFER_KB) { console -> fillAndMeasureTrimMs(console, alternateTypes = false) }
    val manyTypesMs = withCycleConsoleNoFolding(CYCLE_BUFFER_KB) { console -> fillAndMeasureTrimMs(console, alternateTypes = true) }
    assertThat(manyTypesMs)
      .describedAs("cycle-buffer trim flush: $manyTypesMs ms with alternating content types, $oneTypeMs ms with one content type")
      .isLessThan(maxOf(10 * oneTypeMs, 500L))
  }
  @PerformanceUnitTest
  @Test
  fun testCycleBufferTrimWithManyHighlightersPerformance(): Unit = timeoutRunBlocking(TEST_TIMEOUT, context = Dispatchers.EDT) {
    withCycleConsoleNoFolding(CYCLE_BUFFER_KB) { console ->
      Benchmark.newBenchmark("console cycle-buffer trim with many highlighters") {
        printPlainOverflow(console)
        console.flushDeferredText()
      }.setup {
        console.clear()
        console.flushDeferredText()
        printAlternatingRuns(console, alternateTypes = true)
        console.flushDeferredText()
      }.runAsStressTest()
        .start("${ConsoleViewImplTest::class.java.name}.testCycleBufferTrimWithManyHighlightersPerformance - cycle-buffer trim")
    }
  }

  /** Fills about 900 KiB with short runs, flushes, then prints about 900 KiB more and returns the time of the flush that trims. */
  private fun fillAndMeasureTrimMs(console: ConsoleViewImpl, alternateTypes: Boolean): Long {
    printAlternatingRuns(console, alternateTypes)
    console.flushDeferredText()
    val highlighters = DocumentMarkupModel.forDocument(console.editor!!.document, project, true).allHighlighters.size
    if (alternateTypes) {
      assertThat(highlighters).isGreaterThan(TRIM_TEST_LINES * RUNS_PER_LINE)
    }
    else {
      assertThat(highlighters).isLessThan(10)
    }

    printPlainOverflow(console)
    val threadBean = ManagementFactory.getThreadMXBean()
    val nanoTime: () -> Long = if (threadBean.isCurrentThreadCpuTimeSupported && threadBean.isThreadCpuTimeEnabled) {
      threadBean::getCurrentThreadCpuTime
    }
    else {
      System::nanoTime
    }
    val start = nanoTime()
    console.flushDeferredText()
    val trimMs = (nanoTime() - start) / 1_000_000
    assertEquals(CYCLE_BUFFER_KB * 1024, console.editor!!.document.textLength)
    return trimMs
  }

  private fun printAlternatingRuns(console: ConsoleViewImpl, alternateTypes: Boolean) {
    val second = if (alternateTypes) ConsoleViewContentType.LOG_WARNING_OUTPUT else ConsoleViewContentType.LOG_INFO_OUTPUT
    repeat(TRIM_TEST_LINES) {
      repeat(RUNS_PER_LINE) {
        console.print("a", ConsoleViewContentType.LOG_INFO_OUTPUT)
        console.print("b", second)
      }
      console.print("\n", second)
    }
  }

  private fun printPlainOverflow(console: ConsoleViewImpl) {
    val line = "x".repeat(2 * RUNS_PER_LINE) + "\n"
    repeat(TRIM_TEST_LINES) {
      console.print(line, ConsoleViewContentType.NORMAL_OUTPUT)
    }
  }

  /**
   * IJPL-264911, IJPL-26824. A document with a cyclic buffer trims its prefix on an insert that crosses the limit.
   * The trim removes the highlighters of the prefix. With four times the highlighters it must take
   * about four times longer, not sixteen: a removal that rescans the interval tree makes the trim quadratic.
   */
  @Test
  fun testCyclicBufferTrimOfManyHighlightersIsNotQuadratic() {
    measureCyclicBufferTrimMs(6250) // warm-up
    val small = measureCyclicBufferTrimMs(6250)
    val large = measureCyclicBufferTrimMs(25000)
    val ratio = large.toDouble() / max(small, 1)
    assertTrue(ratio < 8, "trim time must grow linearly with the number of highlighters: " +
                          small + " ms for 6,250 lines, " + large + " ms for 25,000 lines (ratio " + ratio + ")")
  }

  /** A document of `lines` lines of 37 characters, one highlighter per character, then an insert of 90% more text,
   * which trims the prefix and removes about 90% of the highlighters. Returns the time of that insert. */
  private fun measureCyclicBufferTrimMs(lines: Int): Long {
    val line = StringUtil.repeat("a", 36) + "\n"
    val doc = DocumentImpl("")
    doc.setCyclicBufferSize(line.length * lines)
    val model = DocumentMarkupModel.forDocument(doc, project, true)
    WriteCommandAction.runWriteCommandAction(project, { doc.insertString(0, StringUtil.repeat(line, lines)) })
    for (i in 0..<doc.textLength) {
      model.addRangeHighlighter(null, i, i + 1, HighlighterLayer.SYNTAX, HighlighterTargetArea.EXACT_RANGE)
    }
    val tail = StringUtil.repeat(line, lines * 9 / 10)
    val start = System.nanoTime()
    WriteCommandAction.runWriteCommandAction(project, { doc.insertString(doc.textLength, tail) })
    val ms = (System.nanoTime() - start) / 1000000
    Assertions.assertEquals(line.length * lines, doc.textLength)
    Assertions.assertEquals(doc.textLength / 10, model.getAllHighlighters().size)
    model.removeAllHighlighters()
    return ms
  }
}
