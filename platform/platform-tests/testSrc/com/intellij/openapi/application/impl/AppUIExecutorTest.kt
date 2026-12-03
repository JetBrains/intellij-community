// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.application.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.AppUIExecutor
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.TransactionGuard
import com.intellij.openapi.application.TransactionGuardImpl
import com.intellij.openapi.application.constraints.ConstrainedExecution
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFileFactory
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.concurrency.asDeferred
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.util.concurrent.LinkedBlockingQueue
import java.util.function.Consumer
import javax.swing.SwingUtilities
import kotlin.coroutines.CoroutineContext

/**
 * @author eldar
 */
@TestApplication
class AppUIExecutorTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project: Project
    get() = projectFixture.get()

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  private fun runTest(test: () -> Unit): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    SwingUtilities.invokeLater {
      test()
    }
    UIUtil.dispatchAllInvocationEvents()
  }

  private object SwingDispatcher : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = SwingUtilities.invokeLater(block)
  }

  private fun Deferred<Any>.joinNonBlocking(onceJoined: () -> Unit = { }) {
    var countDown = 5
    object : Runnable {
      override fun run() {
        if (isCompleted) {
          try {
            @Suppress("EXPERIMENTAL_API_USAGE")
            getCompleted()
          }
          catch (ignored: CancellationException) {
          }
          onceJoined()
        }
        else {
          if (countDown-- <= 0) fail("Too many EDT reschedules")
          SwingUtilities.invokeLater(this)
        }
      }
    }.run()
  }

  @Test
  fun `test submitted task is not executed once expired`(): Unit = runTest {
    val queue = LinkedBlockingQueue<String>()
    val disposable = object : Disposable.Parent {
      override fun beforeTreeDispose() {
        queue.add("disposable.beforeTreeDispose()")
      }

      override fun dispose() {
        queue.add("disposable.dispose()")
      }
    }.also { Disposer.register(testRootDisposable, it) }
    val executor = AppUIExecutor.onUiThread(ModalityState.any()).later().expireWith(disposable)

    queue.add("before submit")
    val promise = executor.submit {
      queue.add("run")
    }.onProcessed(Consumer {
      queue.add("promise processed")
    })
    queue.add("after submit")

    Disposer.dispose(disposable)

    promise.asDeferred().joinNonBlocking {
      assertThat(queue).containsExactly(
                          "before submit",
                          "after submit",
                          "disposable.beforeTreeDispose()",
                          "promise processed",
                          "disposable.dispose()")
    }
  }

  @Test
  fun `test coroutine onUiThread`(): Unit = runTest {
    val executor = AppUIExecutor.onUiThread(ModalityState.any())
    GlobalScope.async(executor.coroutineDispatchingContext()) {
      ThreadingAssertions.assertEventDispatchThread()
    }.joinNonBlocking()
  }

  @Test
  fun `test coroutine withExpirable`(): Unit = runTest {
    val queue = LinkedBlockingQueue<String>()
    val disposable = Disposable {
      queue.add("disposed")
    }.also { Disposer.register(testRootDisposable, it) }

    val executor = AppUIExecutor.onUiThread(ModalityState.any())
      .expireWith(disposable)

    GlobalScope.async(SwingDispatcher) {
      queue.add("start")

      launch(executor.coroutineDispatchingContext()) {
        ThreadingAssertions.assertEventDispatchThread()

        queue.add("coroutine start")
        Disposer.dispose(disposable)
        try {
          queue.add("coroutine before yield")
          yield()
          queue.add("coroutine after yield")
        }
        catch (e: Exception) {
          ThreadingAssertions.assertEventDispatchThread()
          queue.add("coroutine yield caught ${e.javaClass.simpleName}")
          throw e
        }
        queue.add("coroutine end")
      }.join()

      queue.add("end")

      assertThat(queue).containsExactly(
                          "start",
                          "coroutine start",
                          "disposed",
                          "coroutine before yield",
                          "coroutine yield caught JobCancellationException",
                          "end")
    }.joinNonBlocking()
  }

  private fun createDocument(): Document {
    val file = PsiFileFactory.getInstance(project).createFileFromText("a.txt", PlainTextFileType.INSTANCE, "")
    return file.viewProvider.document!!
  }

  @Test
  @ExperimentalCoroutinesApi
  fun `test withDocumentsCommitted`(): Unit = runTest {
    val executor = AppUIExecutor.onUiThread(ModalityState.nonModal())
      .withDocumentsCommitted(project)

    GlobalScope.async(SwingDispatcher) {
      val pdm = PsiDocumentManager.getInstance(project)
      val commitChannel = Channel<Unit>()
      val job = launch(executor.coroutineDispatchingContext()) {
        commitChannel.receive()
        assertFalse(pdm.hasUncommitedDocuments())

        val document = runWriteAction {
          createDocument().apply {
            insertString(0, "a")
            assertTrue(pdm.hasUncommitedDocuments())
          }
        }

        commitChannel.receive()
        assertFalse(pdm.hasUncommitedDocuments())
        assertEquals("a", document.text)

        runWriteAction {
          document.insertString(1, "b")
          assertTrue(pdm.hasUncommitedDocuments())
        }

        commitChannel.receive()
        assertFalse(pdm.hasUncommitedDocuments())
        assertEquals("ab", document.text)

        commitChannel.close()
      }
      coroutineContext.cancelChildren()

    }.joinNonBlocking()
  }

  @Test
  fun `test custom simple constraints`(): Unit = runTest {
    var scheduled = false

    val executor = AppUIExecutor.onUiThread()
      .withConstraint(object : ConstrainedExecution.ContextConstraint {

        override fun isCorrectContext(): Boolean = scheduled

        override fun schedule(runnable: Runnable) {
          scheduled = true
          runnable.run()
          scheduled = false
        }

        override fun toString() = "test"
      })

    GlobalScope.async(executor.coroutineDispatchingContext()) {
      assertTrue(scheduled)
      yield()
      assertTrue(scheduled)
    }.joinNonBlocking()
  }

  @Test
  fun `test custom expirable constraints disposed before suspending`(): Unit = runTest {
    val queue = LinkedBlockingQueue<String>()

    var scheduled = false

    val disposable = Disposable {
      queue.add("disposable.dispose()")
    }.also { Disposer.register(testRootDisposable, it) }

    val executor = AppUIExecutor.onUiThread()
      .withConstraint(object : ConstrainedExecution.ContextConstraint {
        override fun isCorrectContext(): Boolean = scheduled

        override fun schedule(runnable: Runnable) {
          if (Disposer.isDisposed(disposable)) {
            queue.add("refuse to run already disposed")
            return
          }
          scheduled = true
          runnable.run()
          scheduled = false
        }

        override fun toString() = "test"
      }, disposable)

    queue.add("start")

    GlobalScope.async(SwingDispatcher) {
      launch(executor.coroutineDispatchingContext()) {
        queue.add("coroutine start")
        assertTrue(scheduled)
        yield()
        assertTrue(scheduled)
        queue.add("disposing")
        Disposer.dispose(disposable)
        try {
          queue.add("before yield disposed")
          yield()
          queue.add("after yield disposed")
        }
        catch (e: Throwable) {
          queue.add("coroutine yield caught ${e.javaClass.simpleName}")
          throw e
        }
        queue.add("coroutine end")
      }.join()
      queue.add("end")

      assertThat(queue).containsExactly(
                          "start",
                          "coroutine start",
                          "disposing",
                          "disposable.dispose()",
                          "before yield disposed",
                          "coroutine yield caught JobCancellationException",
                          "end")
    }.joinNonBlocking()
  }

  @Test
  fun `test custom expirable constraints disposed before resuming`(): Unit = runTest {
    val queue = LinkedBlockingQueue<String>()

    var scheduled = false
    var shouldDisposeBeforeSend = false

    val disposable = object : Disposable.Parent {
      override fun beforeTreeDispose() {
        queue.add("disposable.beforeTreeDispose()")
      }

      override fun dispose() {
        queue.add("disposable.dispose()")
      }
    }.also { Disposer.register(testRootDisposable, it) }

    val uiExecutor = AppUIExecutor.onUiThread()
    val executor = uiExecutor
      .withConstraint(object : ConstrainedExecution.ContextConstraint {
        override fun isCorrectContext(): Boolean = scheduled

        override fun schedule(runnable: Runnable) {
          if (Disposer.isDisposed(disposable)) {
            queue.add("refuse to run already disposed")
            return
          }
          scheduled = true
          runnable.run()
          scheduled = false
        }

        override fun toString() = "test"
      }, disposable)

    GlobalScope.async(SwingDispatcher) {
      queue.add("start")

      val channel = Channel<Unit>()
      val job = launch(executor.coroutineDispatchingContext()) {
        queue.add("coroutine start")
        assertTrue(scheduled)
        channel.receive()
        assertTrue(scheduled)
        try {
          shouldDisposeBeforeSend = true
          queue.add("before yield")
          channel.receive()
          queue.add("after yield disposed")
        }
        catch (e: Throwable) {
          queue.add("coroutine yield caught ${e.javaClass.simpleName}")
          throw e
        }
        queue.add("coroutine end")

        channel.close()
      }
      launch(uiExecutor.coroutineDispatchingContext() + job) {
        try {
          while (true) {
            if (shouldDisposeBeforeSend) {
              queue.add("disposing")
              Disposer.dispose(disposable)
            }
            channel.send(Unit)
          }
        }
        catch (e: Throwable) {
          throw e
        }
      }
      job.join()
      queue.add("end")

      assertThat(queue).containsExactlyElementsOf((
                          "start\n" +
                          "coroutine start\n" +
                          "before yield\n" +
                          "disposing\n" +
                          "disposable.beforeTreeDispose()\n" +
                          "refuse to run already disposed\n" +
                          "disposable.dispose()\n" +
                          "coroutine yield caught JobCancellationException\n" +
                          "end").split("\n"))
    }.joinNonBlocking()
  }

  @Test
  fun `test custom expirable constraints disposed during dispatching`(): Unit = runTest {
    doTestCustomExpirableConstraintsDisposedDuringDispatching(expectedLog = arrayOf(
      "[context: !outer + !inner] start",
      "[context: outer + inner] coroutine start",
      "[context: outer + inner] before receive",
      "disposing constraint",
      "constraintDisposable.beforeTreeDispose()",
      "constraintDisposable.dispose()",
      "refuse to run already disposed",
      "[context: !outer + inner] coroutine yield caught JobCancellationException",
      "[context: !outer + !inner] end")
    ) { queue, constraintDisposable, _ ->
      queue.add("disposing constraint")
      Disposer.dispose(constraintDisposable)
    }
  }


  @Test
  fun `test custom expirable constraints disposed during dispatching through both disposables`(): Unit = runTest {
    doTestCustomExpirableConstraintsDisposedDuringDispatching(expectedLog = arrayOf(
      "[context: !outer + !inner] start",
      "[context: outer + inner] coroutine start",
      "[context: outer + inner] before receive",
      "disposing anotherDisposable",
      "anotherDisposable.beforeTreeDispose()",
      "anotherDisposable.dispose()",
      "disposing constraint",
      "constraintDisposable.beforeTreeDispose()",
      "constraintDisposable.dispose()",
      "refuse to run already disposed",
      "[context: !outer + inner] coroutine yield caught JobCancellationException",
      "[context: !outer + !inner] end")
    ) { queue, constraintDisposable, anotherDisposable ->
      queue.add("disposing anotherDisposable")
      Disposer.dispose(anotherDisposable)
      queue.add("disposing constraint")
      Disposer.dispose(constraintDisposable)
    }
  }

  @Test
  fun `test custom expirable constraints disposed another disposable`(): Unit = runTest {
    doTestCustomExpirableConstraintsDisposedDuringDispatching(expectedLog = arrayOf(
      "[context: !outer + !inner] start",
      "[context: outer + inner] coroutine start",
      "[context: outer + inner] before receive",
      "disposing anotherDisposable",
      "anotherDisposable.beforeTreeDispose()",
      "anotherDisposable.dispose()",
      "[context: outer + inner] coroutine yield caught JobCancellationException",
      "[context: !outer + !inner] end")
    ) { queue, _, anotherDisposable ->
      queue.add("disposing anotherDisposable")
      Disposer.dispose(anotherDisposable)
    }
  }

  private fun doTestCustomExpirableConstraintsDisposedDuringDispatching(expectedLog: Array<String>,
                                                                        doDispose: (queue: LinkedBlockingQueue<String>,
                                                                                    constraintDisposable: Disposable.Parent,
                                                                                    anotherDisposable: Disposable.Parent) -> Unit) {
    val queue = LinkedBlockingQueue<String>()

    var outerScheduled = false
    var innerScheduled = false
    var shouldDisposeOnDispatch = false

    fun emit(s: String) {
      fun Boolean.toFlagString(name: String) = if (this) name else "!$name"
      val contextState = "context: ${outerScheduled.toFlagString("outer")} + ${innerScheduled.toFlagString("inner")}"
      queue += "[$contextState] $s"
    }

    val constraintDisposable = object : Disposable.Parent {
      override fun beforeTreeDispose() {
        queue.add("constraintDisposable.beforeTreeDispose()")
      }

      override fun dispose() {
        queue.add("constraintDisposable.dispose()")
      }
    }.also { Disposer.register(testRootDisposable, it) }

    val anotherDisposable = object : Disposable.Parent {
      override fun beforeTreeDispose() {
        queue.add("anotherDisposable.beforeTreeDispose()")
      }

      override fun dispose() {
        queue.add("anotherDisposable.dispose()")
      }
    }.also { Disposer.register(testRootDisposable, it) }

    val uiExecutor = AppUIExecutor.onUiThread()
    val executor = uiExecutor
      .withConstraint(object : ConstrainedExecution.ContextConstraint {
        override fun isCorrectContext(): Boolean = outerScheduled

        override fun schedule(runnable: Runnable) {
          if (shouldDisposeOnDispatch) {
            doDispose(queue, constraintDisposable, anotherDisposable)
          }
          if (Disposer.isDisposed(constraintDisposable)) {
            queue.add("refuse to run already disposed")
            return
          }
          outerScheduled = true
          runnable.run()
          outerScheduled = false
        }

        override fun toString() = "test outer"
      }, constraintDisposable)
      .withConstraint(object : ConstrainedExecution.ContextConstraint {
        override fun isCorrectContext(): Boolean = innerScheduled

        override fun schedule(runnable: Runnable) {
          innerScheduled = true
          runnable.run()
          innerScheduled = false
        }

        override fun toString() = "test inner"
      })
      .expireWith(anotherDisposable)

    GlobalScope.async(SwingDispatcher) {
      emit("start")

      val channel = Channel<Unit>()
      val job = launch(executor.coroutineDispatchingContext()) {
        emit("coroutine start")
        assertTrue(outerScheduled)
        channel.receive()
        assertTrue(outerScheduled)
        try {
          shouldDisposeOnDispatch = true
          emit("before receive")
          channel.receive()
          emit("after receive disposed")
          yield()
          emit("after yield disposed")
        }
        catch (e: Throwable) {
          emit("coroutine yield caught ${e.javaClass.simpleName}")
          throw e
        }
        emit("coroutine end")

        channel.close()
      }
      launch(uiExecutor.coroutineDispatchingContext() + job) {
        try {
          while (true) {
            channel.send(Unit)
          }
        }
        catch (e: Throwable) {
          throw e
        }
      }
      job.join()
      emit("end")
      assertThat(queue).containsExactly(*expectedLog)

    }.joinNonBlocking()
  }

  @Test
  fun `test use write-safe context if called from write-unsafe context`(): Unit = runTest {
    GlobalScope.async(SwingDispatcher) {
      launch(AppUIExecutor.onWriteThread().coroutineDispatchingContext()) {
        (TransactionGuard.getInstance() as TransactionGuardImpl).assertWriteSafeEnvironment()
      }
      launch(AppUIExecutor.onUiThread().coroutineDispatchingContext()) {
        (TransactionGuard.getInstance() as TransactionGuardImpl).assertWriteSafeEnvironment()
      }
      launch(AppUIExecutor.onUiThread(ModalityState.any()).coroutineDispatchingContext()) {
        assertFalse(TransactionGuard.getInstance().isWritingAllowed,
                    "Passing write-unsafe modality should not lead to write-safety checks")
      }
    }.joinNonBlocking()
  }
}