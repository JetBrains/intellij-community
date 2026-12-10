// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.daemon.GutterIconNavigationHandler
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.find.FindManager
import com.intellij.find.findUsages.FindUsagesManager
import com.intellij.find.impl.FindManagerImpl
import com.intellij.idea.TestFor
import com.intellij.lang.LanguageExtensionPoint
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.util.ProgressWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Ref
import com.intellij.psi.PsiElement
import com.intellij.refactoring.suggested.SuggestedRefactoringSupport
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.awaitPendingNavigation
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.UiInterceptors
import com.intellij.usageView.UsageInfo
import com.intellij.util.QueryExecutor
import com.intellij.util.ui.EDT
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.codeInsight.override.PyMethodMember
import com.jetbrains.python.codeInsight.override.PyOverrideImplementUtil
import com.jetbrains.python.findUsages.PyFindUsagesHandlerFactory
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyCallable
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.impl.PyTypeProvider
import com.jetbrains.python.psi.types.PyType
import com.jetbrains.python.psi.types.PyTypeProviderBase
import com.jetbrains.python.psi.types.TypeEvalContext
import com.jetbrains.python.refactoring.rename.RenamePyFunctionProcessor
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.awt.event.MouseEvent
import java.util.concurrent.CopyOnWriteArrayList
import javax.swing.JLabel

/**
 * Searches and type evaluations that the editor actions run on their calling thread.
 * In the IDE, the platform calls these actions on the EDT.
 *
 * A recording executor, a recording type provider or the counters of the EDT note the work of each call. The work of a
 * background thread does not count as EDT work. The correct behaviour runs the work in a background read action.
 * A test of an open defect pins the current behaviour:
 * the work runs on the EDT, and for Override/Implement also inside the write action. A fix makes that assertion fail.
 * A test of a fixed defect asserts the correct behaviour.
 */
@TestFor(classes = [
  PyLineMarkerNavigator::class,
  RenamePyFunctionProcessor::class,
  PyMethodNameTypedHandler::class,
  PyGotoSuperHandler::class,
  PyFindUsagesHandlerFactory::class,
  PyOverrideImplementUtil::class,
])
@Subsystems.CodeInsight
@Layers.Functional
class PyEdtSearchWorkTest : PyCodeInsightTestCase() {
  private val disposable: Disposable = Disposer.newDisposable("PyEdtSearchWorkTest")

  /**
   * The daemon highlights the file of the test in the background and runs the same searches,
   * so a recorder would count the work of the daemon too.
   */
  @BeforeEach
  fun disableDaemonUpdateByTimer() = runInEdtAndWait {
    DaemonCodeAnalyzer.getInstance(myFixture.project).disableUpdateByTimer(disposable)
  }

  @AfterEach
  fun disposeRecorders() {
    Disposer.dispose(disposable)
  }

  @TestFor(issues = ["PY-92732"])
  @Test
  fun `gutter navigation to the subclasses runs the deep inheritor search in a background read action`() = runInEdtAndWait {
    val file = myFixture.configureByText("a.py", """
      class Base:
          pass

      class Child(Base):
          pass
    """.trimIndent()) as PyFile
    val markers = mutableListOf<LineMarkerInfo<*>>()
    PyLineMarkerProvider().collectSlowLineMarkers(listOf(file.findTopLevelClass("Base")!!), markers)
    val marker = markers.single()
    val calls = recordQuery("Pythonid.pyClassInheritorsSearch")

    @Suppress("UNCHECKED_CAST")
    (marker.navigationHandler as GutterIconNavigationHandler<PsiElement>).navigate(MouseEvent(JLabel(), 0, 0, 0, 0, 0, 0, false),
                                                                                   marker.element!!)
    awaitPendingNavigation(myFixture.project)

    assertEquals(listOf(BACKGROUND_READ), calls)
    assertEquals(file.findTopLevelClass("Child")!!.textOffset, myFixture.caretOffset, "The caret did not reach Child")
  }

  @TestFor(issues = ["PY-92733"])
  @Test
  fun `rename prepares the overriding methods with a deep search on the EDT`() = runInEdtAndWait {
    val file = myFixture.configureByText("a.py", """
      class Base:
          def run(self):
              pass

      class Child(Base):
          def run(self):
              pass
    """.trimIndent()) as PyFile
    val method = file.findTopLevelClass("Base")!!.findMethodByName("run", false, null)!!
    val calls = recordQuery("Pythonid.pyOverridingMethodsSearch")
    val allRenames = LinkedHashMap<PsiElement, String>()

    // RenameProcessor.doRun calls prepareRenaming on the thread that started the refactoring, which is the EDT.
    RenamePyFunctionProcessor().prepareRenaming(method, "start", allRenames)

    assertEquals(listOf(EDT_READ), calls, "Pinned defect: the correct search runs under a progress, off the EDT")
    assertEquals(setOf("run"), allRenames.keys.map { (it as PyCallable).name }.toSet())
  }

  @TestFor(issues = ["PY-92751"])
  @Test
  fun `find usages on a method runs the super method search in a background read action`() = runInEdtAndWait {
    val file = myFixture.configureByText("a.py", """
      class Base:
          def run(self):
              pass
    """.trimIndent()) as PyFile
    val method = file.findTopLevelClass("Base")!!.findMethodByName("run", false, null)!!
    val calls = recordQuery("Pythonid.pySuperMethodsSearch")

    val handler = findUsagesManager().getFindUsagesHandler(method, false)!!

    assertEquals(listOf(BACKGROUND_READ), calls)
    assertEquals(listOf(method), handler.primaryElements.toList())
  }

  @TestFor(issues = ["PY-92751"])
  @Test
  fun `find usages on an overriding method asks about the base method after the background search`() = runInEdtAndWait {
    val file = myFixture.configureByText("a.py", """
      class Base:
          def run(self):
              pass

      class Child(Base):
          def run(self):
              pass
    """.trimIndent()) as PyFile
    val base = file.findTopLevelClass("Base")!!.findMethodByName("run", false, null)!!
    val child = file.findTopLevelClass("Child")!!.findMethodByName("run", false, null)!!
    val calls = recordQuery("Pythonid.pySuperMethodsSearch")
    TestDialogManager.setTestDialog(TestDialog {
      calls.add("question: ${currentThreadState()}")
      Messages.YES
    }, disposable)

    val handler = findUsagesManager().getFindUsagesHandler(child, false)!!

    assertEquals(listOf(BACKGROUND_READ, "question: $EDT_READ"), calls)
    assertEquals(listOf(child, base), handler.primaryElements.toList())
  }

  @TestFor(issues = ["PY-92751"])
  @Test
  fun `a cancel of the super method search stops find usages before the question`() = runInEdtAndWait {
    val file = myFixture.configureByText("a.py", """
      class Base:
          def run(self):
              pass

      class Child(Base):
          def run(self):
              pass
    """.trimIndent()) as PyFile
    val child = file.findTopLevelClass("Child")!!.findMethodByName("run", false, null)!!
    val executor = QueryExecutor<Any, Any> { _, _ ->
      // The user cancels the indicator of the modal progress, under the wrapper of the non-blocking read action.
      ProgressWrapper.unwrapAll(ProgressManager.getInstance().progressIndicator!!).cancel()
      ProgressManager.checkCanceled()
      true
    }
    ExtensionTestUtil.addExtensions(ExtensionPointName.create("Pythonid.pySuperMethodsSearch"), listOf(executor), disposable)
    TestDialogManager.setTestDialog(TestDialog { fail("The question appeared after a cancel of the search") }, disposable)

    assertThrows<ProcessCanceledException> { findUsagesManager().getFindUsagesHandler(child, false) }
  }

  @TestFor(issues = ["PY-92751"])
  @Test
  fun `usages of a method found inside a write action run the super method search in place`() = runInEdtAndWait {
    val file = myFixture.configureByText("a.py", """
      class Base:
          def run(self):
              pass

      Base().run()
    """.trimIndent()) as PyFile
    val method = file.findTopLevelClass("Base")!!.findMethodByName("run", false, null)!!
    val calls = recordQuery("Pythonid.pySuperMethodsSearch")

    // A quick fix such as "Make method static" finds the usages in its write action, where a background read action cannot start.
    val usages = WriteAction.compute<List<UsageInfo>, RuntimeException> { PyPsiIndexUtil.findUsages(method, false) }

    assertEquals(listOf(EDT_WRITE), calls)
    assertEquals(listOf("Base().run"), usages.map { (it.element as PyReferenceExpression).text })
  }

  @TestFor(issues = ["PY-92734"])
  @Test
  fun `the typed handler of an opening parenthesis after a method name evaluates no types`() = runInEdtAndWait {
    myFixture.configureByText("a.py", """
      import abc
      from abc import ABCMeta

      class Base(ABCMeta):
          pass

      class Child(Base):
          def run<caret>

          @abc.abstractclassmethod
          def start<caret>
    """.trimIndent())
    val editor = myFixture.editor
    val file = myFixture.file
    // Typing in the fixture also runs the other typed handlers and the pending EDT events, so the test calls the handler alone.
    // The suggested refactoring listener reads the function on each document change, so the test masks its support.
    val suggestedRefactoringSupports = ExtensionPointName<LanguageExtensionPoint<SuggestedRefactoringSupport>>(SuggestedRefactoringSupport.name)
    ExtensionTestUtil.maskExtensions(suggestedRefactoringSupports, emptyList(), disposable)
    val counts = PyCodeInsightCounters.countOnCurrentThread {
      WriteCommandAction.runWriteCommandAction(myFixture.project) {
        editor.caretModel.runForEachCaret { _ ->
          PyMethodNameTypedHandler().beforeCharTyped('(', myFixture.project, editor, file, file.fileType)
        }
      }
    }

    assertTrue(myFixture.editor.document.text.contains("def run(cls):"), myFixture.editor.document.text)
    assertTrue(myFixture.editor.document.text.contains("def start(cls):"), myFixture.editor.document.text)
    assertEquals(0, counts.getValue(Counter.CONTEXTS_CONSTRUCTED), "The handler builds a type context on the EDT. Counters: $counts")
  }

  @TestFor(issues = ["PY-92735"])
  @Test
  fun `goto super method computes the ancestor classes off the EDT`() = runInEdtAndWait {
    myFixture.configureByText("a.py", """
      class Base:
          def run(self):
              pass

      class Child(Base):
          def r<caret>un(self):
              pass
    """.trimIndent())
    val counts = PyCodeInsightCounters.countOnCurrentThread {
      PyGotoSuperHandler().invoke(myFixture.project, myFixture.editor, myFixture.file)
    }

    assertEquals(myFixture.editor.document.text.indexOf("run(self):"), myFixture.caretOffset, "The caret did not reach Base.run")
    assertEquals(0, counts.getValue(Counter.CONTEXTS_CONSTRUCTED), "The handler built a type context on the EDT. Counters: $counts")
  }

  @TestFor(issues = ["PY-92735"])
  @Test
  fun `goto super class computes the ancestor classes off the EDT`() = runInEdtAndWait {
    myFixture.configureByText("a.py", """
      class Base:
          pass

      class Ch<caret>ild(Base):
          pass
    """.trimIndent())
    var chooserShown = false
    UiInterceptors.registerPossible(disposable, object : UiInterceptors.UiInterceptor<JBPopup>(JBPopup::class.java) {
      override fun doIntercept(component: JBPopup) {
        chooserShown = true
        Disposer.dispose(component)
      }
    })
    val counts = PyCodeInsightCounters.countOnCurrentThread {
      PyGotoSuperHandler().invoke(myFixture.project, myFixture.editor, myFixture.file)
    }

    assertTrue(chooserShown, "The handler did not show the chooser of Base and object")
    assertEquals(0, counts.getValue(Counter.CONTEXTS_CONSTRUCTED), "The handler built a type context on the EDT. Counters: $counts")
  }

  @TestFor(issues = ["PY-92741"])
  @Test
  fun `override method infers the return type of the base method inside the write action`() = runInEdtAndWait {
    myFixture.configureByText("a.py", """
      class Base:
          def run(self):
              return 1

      class Child(Base):
          pass<caret>
    """.trimIndent())
    val base = (myFixture.file as PyFile).findTopLevelClass("Base")!!
    val child = (myFixture.file as PyFile).findTopLevelClass("Child")!!
    val calls = recordReturnTypeRequests()

    PyOverrideImplementUtil.overrideMethods(myFixture.editor, child, listOf(PyMethodMember(base.findMethodByName("run", false, null)!!)),
                                            false)

    assertTrue(myFixture.editor.document.text.contains("return super().run()"), myFixture.editor.document.text)
    assertTrue(calls.contains("run: $EDT_WRITE"),
               "Pinned defect: the correct override infers the type before the write action. Calls: $calls")
  }

  private fun findUsagesManager(): FindUsagesManager = (FindManager.getInstance(myFixture.project) as FindManagerImpl).findUsagesManager

  private fun recordQuery(extensionPointName: String): MutableList<String> {
    val calls = CopyOnWriteArrayList<String>()
    val executor = QueryExecutor<Any, Any> { _, _ ->
      calls.add(currentThreadState())
      true
    }
    ExtensionTestUtil.addExtensions(ExtensionPointName.create(extensionPointName), listOf(executor), disposable)
    return calls
  }

  private fun recordReturnTypeRequests(): List<String> {
    val calls = CopyOnWriteArrayList<String>()
    val provider = object : PyTypeProviderBase() {
      override fun getReturnType(callable: PyCallable, context: TypeEvalContext): Ref<PyType>? {
        calls.add("${callable.name}: ${currentThreadState()}")
        return null
      }
    }
    ExtensionTestUtil.addExtensions(PyTypeProvider.EP_NAME, listOf(provider), disposable)
    return calls
  }

  private fun currentThreadState(): String {
    val thread = if (EDT.isCurrentThreadEdt()) "EDT" else "background"
    val lock = if (ApplicationManager.getApplication().isWriteAccessAllowed) "write action" else "read"
    return "$thread $lock"
  }

  private companion object {
    const val BACKGROUND_READ = "background read"
    const val EDT_READ = "EDT read"
    const val EDT_WRITE = "EDT write action"
  }
}
