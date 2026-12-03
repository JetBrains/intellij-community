// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.application

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.Application
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.TransactionGuard
import com.intellij.openapi.application.TransactionGuardImpl
import com.intellij.openapi.application.TransactionId
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.impl.LaterInvocator
import com.intellij.openapi.diagnostic.DefaultLogger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.util.ProgressIndicatorBase
import com.intellij.openapi.progress.util.ProgressWindow
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.RootsChangeRescanningInfo
import com.intellij.openapi.roots.ex.ProjectRootManagerEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.EmptyRunnable
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.rethrowLoggedErrorsIn
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.Dialog
import java.awt.GraphicsEnvironment
import javax.swing.SwingUtilities

private val guard: TransactionGuardImpl
  get() = TransactionGuard.getInstance() as TransactionGuardImpl

private val app: Application?
  get() = ApplicationManager.getApplication()

@TestApplication
class TransactionTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project: Project
    get() = projectFixture.get()

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  private val log = mutableListOf<String>()

  /**
   * Runs [test] in a plain `invokeLater` on the EDT. A test can leave a modal entity until [tearDown], so the EDT block resumes in any modality.
   */
  private fun runTest(test: () -> Unit) {
    timeoutRunBlocking(context = Dispatchers.EDT) {
      if (app != null) {
        guard.assertWriteSafeEnvironment()
      }
    }

    timeoutRunBlocking(context = Dispatchers.EDT + ModalityState.any().asContextElement()) {
      SwingUtilities.invokeLater(test)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
  }

  @BeforeEach
  fun setUp(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    assert(LaterInvocator.getCurrentModalityState() == ModalityState.nonModal())
  }

  @AfterEach
  fun tearDown(): Unit = timeoutRunBlocking(context = Dispatchers.EDT + ModalityState.any().asContextElement()) {
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    log.clear()
    LaterInvocator.leaveAllModals()
  }

  @Test
  fun `test write action without transaction prohibited`(): Unit = runTest {
    rethrowLoggedErrorsIn {
      val app = app!!
      assertThat(app.isDispatchThread).isTrue()
      assertThat(app.isWriteAccessAllowed).isFalse()

      assertWritingProhibited()
      SwingUtilities.invokeLater(::assertWritingProhibited)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
  }

  @Test
  fun `test write action allowed inside user activity but not in modal dialog shown from non-modal invokeLater`(): Unit = runTest {
    rethrowLoggedErrorsIn {
      SwingUtilities.invokeLater {
        guard.performUserActivity { app!!.runWriteAction { log.add("1") } }

        LaterInvocator.enterModal(Object())
        guard.performUserActivity {
          assertWritingProhibited()
          log.add("2")
        }
        LaterInvocator.leaveAllModals()

        guard.performUserActivity { app!!.runWriteAction { log.add("3") } }
      }
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertThat(log).containsExactly("1", "2", "3")
    }
  }

  private fun assertWritingProhibited() {
    var writeActionFailed = false
    val disposable = Disposer.newDisposable("assertWritingProhibited")
    DefaultLogger.disableStderrDumping(disposable)
    try {
      app!!.runWriteAction(::makeRootsChange)
    }
    catch (ignore: AssertionError) {
      writeActionFailed = true
    }
    finally {
      Disposer.dispose(disposable)
    }
    assertThat(writeActionFailed).describedAs("write action should fail $guard").isTrue()
  }

  private fun makeRootsChange() {
    ProjectRootManagerEx.getInstanceEx(project).makeRootsChange(EmptyRunnable.getInstance(), RootsChangeRescanningInfo.NO_RESCAN_NEEDED)
  }

  @Test
  fun `test parent disposable`(): Unit = runTest {
    val parent = Disposer.newDisposable()

    SwingUtilities.invokeLater { TransactionGuard.submitTransaction(parent) { log.add("1") } }
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assert(log == listOf("1"))

    Disposer.dispose(parent)
    SwingUtilities.invokeLater { TransactionGuard.submitTransaction(parent) { log.add("2") } }
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assert(log == listOf("1"))
  }

  @Test
  fun `test no context transaction inside invokeLater`(): Unit = runTest {
    TransactionGuard.submitTransaction(testRootDisposable) {
      SwingUtilities.invokeLater {
        log.add("2")
          assertThat(guard.contextTransaction).isNull()
      }
      log.add("1")
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      log.add("3")
    }
    assertThat(log).isEmpty() // the test is also run inside an invokeLater, so transaction is asynchronous
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(log).containsExactly("1", "2", "3")
  }

  @Test
  fun `test has id inside nested transaction`(): Unit = runTest {
    TransactionGuard.submitTransaction(testRootDisposable) {
      log.add("1")
      val id = guard.contextTransaction
      assertThat(id).isNotNull()
      TransactionGuard.submitTransaction(testRootDisposable) {
        log.add("2")
        assertThat(guard.contextTransaction).isNotNull()
      }
      assertThat(log).containsExactly("1", "2")
    }
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(log).containsExactly("1", "2")
  }

  @Test
  fun `test no id on pooled thread`(): Unit = runTest {
    TransactionGuard.submitTransaction(testRootDisposable) {
      log.add("1")
      ApplicationManager.getApplication().executeOnPooledThread {
        assertThat(ApplicationManager.getApplication().isDispatchThread).isFalse()
        assertThat(guard.contextTransaction).isNull()
        log.add("2")
      }.get()
    }
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(log).containsExactly("1", "2")
  }

  @Test
  fun `test submit with finished transaction id`(): Unit = runTest {
    TransactionGuard.submitTransaction(testRootDisposable) {
      log.add("1")
      var id: TransactionId? = null
      TransactionGuard.submitTransaction(testRootDisposable) {
        log.add("2")
        TransactionGuard.submitTransaction(testRootDisposable) {
          log.add("3")
          id = guard.contextTransaction
        }
      }
      SwingUtilities.invokeLater {
        guard.submitTransaction(testRootDisposable, id) { log.add("4") }
      }
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertThat(log).containsExactly("1", "2", "3", "4")
    }
  }

  @Test
  fun `test write access in modal invokeLater`(): Unit = runTest {
    rethrowLoggedErrorsIn {
      LaterInvocator.enterModal(Object())
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      val unsafeModality = ModalityState.current()

      TransactionGuard.submitTransaction(testRootDisposable) {
        log.add("1")

        val innerModal = Object()
        LaterInvocator.enterModal(innerModal)
        val safeModality = ModalityState.current()
        val app = app!!
        app.executeOnPooledThread {
          app.invokeLater({ app.runWriteAction { log.add("2") } }, safeModality)
          app.invokeLater({
                            assertWritingProhibited()
                            log.add("4")
                          }, unsafeModality)
          app.invokeLater({
                            assertWritingProhibited()
                            app.runWriteAction { log.add("3") }
                          }, ModalityState.any())
          app.invokeLater({ app.runWriteAction { log.add("5") } }, ModalityState.nonModal())
        }.get()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        LaterInvocator.leaveModal(innerModal)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      }
      LaterInvocator.leaveAllModals()
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertThat(log).containsExactly("1", "2", "3", "4", "5")
    }
  }

  @Test
  fun `test no synchronous transactions inside invokeLater`(): Unit = runTest {
    rethrowLoggedErrorsIn {
      DefaultLogger.disableStderrDumping(testRootDisposable)
      SwingUtilities.invokeLater {
        log.add("1")
        try {
          guard.submitTransactionAndWait { log.add("not run") }
        }
        catch (ignore: AssertionError) {
          log.add("assert")
        }
      }
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertThat(log).containsExactly("1", "assert")
    }
  }

  @Test
  fun `test progress created on EDT and run on pooled thread`(): Unit = runTest {
    TransactionGuard.submitTransaction(testRootDisposable) {
      val progress = ProgressWindow(true, project)

      val process = {
        log.add("1")
        assertThat(progress.modalityState).isNotEqualTo(ModalityState.nonModal())

        val writeAction = Runnable {
          makeRootsChange()
          log.add("2")
        }
        app!!.invokeLater({ app!!.runWriteAction(writeAction) }, progress.modalityState)
      }

      app!!.executeOnPooledThread { ProgressManager.getInstance().runProcess(process, progress) }.get()
    }
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(log).containsExactly("1", "2")
  }

  @Test
  fun `test nested background progresses`(): Unit = runTest {
    TransactionGuard.submitTransaction(testRootDisposable, Runnable {
      log.add("1")
      val id = guard.contextTransaction
      assertThat(id).isNotNull()
      ProgressManager.getInstance().runProcessWithProgressSynchronously({
        ProgressManager.getInstance().runProcess({
                                                   assertThat(ApplicationManager.getApplication().isDispatchThread).isFalse()
                                                   log.add("2")
                                                 }, ProgressIndicatorBase())
      }, "title", true, project)
    })
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(log).containsExactly("1", "2")
  }

  @Test
  fun `test submitTransactionLater vs app invokeLater ordering in the same modality state`(): Unit = runTest {
    TransactionGuard.submitTransaction(testRootDisposable) {
      log.add("1")
      guard.submitTransactionLater(testRootDisposable) { log.add("2") }
      app!!.invokeLater { log.add("3") }
    }
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(log).containsExactly("1", "2", "3")
  }

  @Test
  fun `test submitTransaction does not go inside modal dialog`(): Unit = runTest {
    TransactionGuard.submitTransaction(testRootDisposable) {
      log.add("1")
    }
    LaterInvocator.enterModal(Object())
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(log).isEmpty()
  }

  @Test
  fun `test writing is allowed inside invokeLater on not yet shown modal dialog component`(): Unit = runTest {
    Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "Can't run in headless environment")

    app!!.invokeLater {
      assertThat(guard.isWritingAllowed).isTrue()
      val dialog = Dialog(null, true)
      app!!.invokeLater(assertThat(guard.isWritingAllowed)::isTrue, ModalityState.stateForComponent(dialog))
      LaterInvocator.enterModal(dialog)
      log.add("x")
    }
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertThat(log.isEmpty()).isFalse()
  }
}
