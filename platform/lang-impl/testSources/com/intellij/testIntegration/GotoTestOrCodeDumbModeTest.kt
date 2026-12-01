// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testIntegration

import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl

/**
 * Go to Test while the project is dumb: [TestFinderHelper] and [GotoTestOrCodeAction] use only the dumb-aware finders then, and all
 * finders in smart mode.
 */
class GotoTestOrCodeDumbModeTest : BasePlatformTestCase() {
  private lateinit var source: PsiFile
  private lateinit var test: PsiFile
  private lateinit var other: PsiFile

  override fun setUp() {
    super.setUp()
    other = myFixture.addFileToProject("FooOtherTest.txt", "other")
    test = myFixture.addFileToProject("FooTest.txt", "test")
    source = myFixture.configureByText("Foo.txt", "fo<caret>o")
    CodeInsightTestFixtureImpl.mustWaitForSmartMode(false, testRootDisposable)
  }

  fun `test only the dumb-aware finder answers while the project is dumb`() {
    ExtensionTestUtil.maskExtensions(TestFinder.EP_NAME, listOf(IndexFinder(), DumbAwareFinder()), testRootDisposable)
    val action = GotoTestOrCodeAction()
    assertTrue(action.isDumbAware)

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      assertTrue(DumbService.isDumb(project))
      assertEquals(source, TestFinderHelper.findSourceElement(source))
      assertEquals(listOf(test), TestFinderHelper.findTestsForClass(source).toList())
      assertEquals(listOf(source), TestFinderHelper.findClassesForTest(test).toList())
      assertTrue(TestFinderHelper.isTest(test))
      assertFalse(TestFinderHelper.isTest(other))
      assertTrue("the action is enabled while dumb", update(action).presentation.isEnabledAndVisible)
      assertEquals(listOf(test), targets(source))
    }

    assertEquals(listOf(other, test), TestFinderHelper.findTestsForClass(source).toList())
    assertTrue(TestFinderHelper.isTest(other))
    assertEquals(listOf(other, test), targets(source))
  }

  fun `test the action is not dumb aware without a dumb-aware finder`() {
    ExtensionTestUtil.maskExtensions(TestFinder.EP_NAME, listOf(IndexFinder()), testRootDisposable)
    val action = GotoTestOrCodeAction()
    assertFalse(action.isDumbAware)
    assertTrue("the action is enabled in smart mode", update(action).presentation.isEnabledAndVisible)

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      assertNull(TestFinderHelper.findSourceElement(source))
      assertEmpty(TestFinderHelper.findTestsForClass(source))
      assertFalse(TestFinderHelper.isTest(other))
      assertFalse("the finder that needs the index disables the action while dumb, as before", update(action).presentation.isEnabled)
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
