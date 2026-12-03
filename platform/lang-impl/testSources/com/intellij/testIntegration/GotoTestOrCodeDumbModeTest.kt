// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testIntegration

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * Go to Test while the project is dumb: [TestFinderHelper] and [GotoTestOrCodeAction] use only the dumb-aware finders then, and all
 * finders in smart mode.
 */
@TestApplication
class GotoTestOrCodeDumbModeTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)
  private val project get() = myFixture.project

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  private lateinit var source: PsiFile
  private lateinit var test: PsiFile
  private lateinit var other: PsiFile

  @BeforeEach
  fun setUp() {
    other = myFixture.addFileToProject("FooOtherTest.txt", "other")
    test = myFixture.addFileToProject("FooTest.txt", "test")
    source = myFixture.configureByText("Foo.txt", "fo<caret>o")
    CodeInsightTestFixtureImpl.mustWaitForSmartMode(false, testRootDisposable)
  }

  @Test
  fun `test only the dumb-aware finder answers while the project is dumb`(): Unit = timeoutRunBlocking {
    ExtensionTestUtil.maskExtensions(TestFinder.EP_NAME, listOf(IndexFinder(), DumbAwareFinder()), testRootDisposable)
    val action = GotoTestOrCodeAction()
    assertTrue(action.isDumbAware)

    withContext(Dispatchers.EDT) {
      DumbModeTestUtils.runInDumbModeSynchronously(project) {
        assertTrue(DumbService.isDumb(project))
        assertEquals(source, TestFinderHelper.findSourceElement(source))
        assertEquals(listOf(test), TestFinderHelper.findTestsForClass(source).toList())
        assertEquals(listOf(source), TestFinderHelper.findClassesForTest(test).toList())
        assertTrue(TestFinderHelper.isTest(test))
        assertFalse(TestFinderHelper.isTest(other))
        assertTrue(update(action).presentation.isEnabledAndVisible, "the action is enabled while dumb")
        assertEquals(listOf(test), targets(source))
      }

      assertEquals(listOf(other, test), TestFinderHelper.findTestsForClass(source).toList())
      assertTrue(TestFinderHelper.isTest(other))
      assertEquals(listOf(other, test), targets(source))
    }
  }

  @Test
  fun `test the action is not dumb aware without a dumb-aware finder`(): Unit = timeoutRunBlocking {
    ExtensionTestUtil.maskExtensions(TestFinder.EP_NAME, listOf(IndexFinder()), testRootDisposable)
    val action = GotoTestOrCodeAction()
    assertFalse(action.isDumbAware)

    withContext(Dispatchers.EDT) {
      assertTrue(update(action).presentation.isEnabledAndVisible, "the action is enabled in smart mode")

      DumbModeTestUtils.runInDumbModeSynchronously(project) {
        assertNull(TestFinderHelper.findSourceElement(source))
        assertThat(TestFinderHelper.findTestsForClass(source)).isEmpty()
        assertFalse(TestFinderHelper.isTest(other))
        assertFalse(update(action).presentation.isEnabled, "the finder that needs the index disables the action while dumb, as before")
      }
    }
  }

  private fun update(action: GotoTestOrCodeAction): AnActionEvent {
    val context = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, project)
      .add(CommonDataKeys.EDITOR, myFixture.editor)
      .build()
    val event = AnActionEvent.createEvent(context, action.templatePresentation.clone(), "", ActionUiKind.NONE, null)
    ActionUtil.updateAction(action, event)
    return event
  }

  private fun targets(file: PsiFile): List<PsiElement> {
    val data = checkNotNull(Handler.sourceAndTargets(myFixture.editor, file))
    return data.targets.toList()
  }

  private object Handler : GotoTestOrCodeHandler() {
    fun sourceAndTargets(editor: Editor, file: PsiFile): GotoData? = getSourceAndTargetElements(editor, file)
  }

  /** A finder that needs the index: it throws while the project is dumb. */
  private inner class IndexFinder : TestFinder {
    override fun findSourceElement(from: PsiElement): PsiElement? = checkSmart(from).containingFile.takeIf { it == source }

    override fun findTestsForClass(element: PsiElement): Collection<PsiElement> = listOf(checkSmart(other))

    override fun findClassesForTest(element: PsiElement): Collection<PsiElement> = listOf(checkSmart(source))

    override fun isTest(element: PsiElement): Boolean = checkSmart(element).containingFile == other

    private fun <T : PsiElement> checkSmart(element: T): T {
      if (DumbService.isDumb(element.project)) throw IndexNotReadyException.create()
      return element
    }
  }

  /** A finder that needs no index. */
  private inner class DumbAwareFinder : TestFinder, DumbAware {
    override fun findSourceElement(from: PsiElement): PsiElement? = from.containingFile

    override fun findTestsForClass(element: PsiElement): Collection<PsiElement> = listOf(test)

    override fun findClassesForTest(element: PsiElement): Collection<PsiElement> = listOf(source)

    override fun isTest(element: PsiElement): Boolean = element.containingFile == test
  }
}
