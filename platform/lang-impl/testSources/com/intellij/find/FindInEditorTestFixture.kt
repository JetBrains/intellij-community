// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.find

import com.intellij.find.editorHeaderActions.AddOccurrenceAction
import com.intellij.find.editorHeaderActions.NextOccurrenceAction
import com.intellij.find.editorHeaderActions.PrevOccurrenceAction
import com.intellij.find.editorHeaderActions.RemoveOccurrenceAction
import com.intellij.find.editorHeaderActions.SelectAllAction
import com.intellij.ide.DataManager
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.ui.UIUtil
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertNotNull

/**
 * Creates a [FindInEditorTestFixture] with a new module in the opened [projectFixture] project.
 * Declare the result as an instance field, so that each test gets its own fixture.
 * The setup lets the data context of the find bar come from the production data manager.
 * Call the helpers on the EDT.
 */
@TestOnly
fun findInEditorFixture(projectFixture: TestFixture<Project>): TestFixture<FindInEditorTestFixture> = testFixture { context ->
  val codeInsight = codeInsightModuleFixture(projectFixture).init()
  HeadlessDataManager.fallbackToProductionDataManager(codeInsight.testRootDisposable)
  val testName = PlatformTestUtil.getTestName(context.extensionContext.requiredTestMethod.name, false)
  initialized(FindInEditorTestFixture(codeInsight, testName)) {}
}

/**
 * Opens the find bar in the editor of [codeInsight] and runs its actions.
 */
@TestOnly
class FindInEditorTestFixture(val codeInsight: CodeInsightTestFixture, private val testName: String) {
  val editor: Editor
    get() = codeInsight.editor

  val editorSearchComponent: EditorSearchSession?
    get() = EditorSearchSession.get(codeInsight.editor)

  /**
   * Configures the file `<test name>.txt` with [text]. The test name is the test method name without the `test` prefix.
   */
  fun init(text: String) {
    codeInsight.configureByText("$testName.txt", text)
  }

  fun checkResultByText(text: String) {
    codeInsight.checkResult(text)
  }

  fun setTextToFind(text: String) {
    val editorSearchSession = editorSearchComponent
    assertNotNull(editorSearchSession)
    val searchField = editorSearchSession!!.component.searchTextComponent
    assertNotNull(searchField)
    for (i in 0..text.length) {
      searchField.text = text.substring(0, i) // emulate typing chars one by one
      UIUtil.dispatchAllInvocationEvents()
    }
  }

  fun nextOccurrence() {
    executeHeaderAction(NextOccurrenceAction())
  }

  fun prevOccurrence() {
    executeHeaderAction(PrevOccurrenceAction())
  }

  fun addOccurrence() {
    executeHeaderAction(AddOccurrenceAction())
  }

  fun removeOccurrence() {
    executeHeaderAction(RemoveOccurrenceAction())
  }

  fun allOccurrences() {
    executeHeaderAction(SelectAllAction())
  }

  fun nextOccurrenceFromEditor() {
    codeInsight.performEditorAction(IdeActions.ACTION_FIND_NEXT)
  }

  fun prevOccurrenceFromEditor() {
    codeInsight.performEditorAction(IdeActions.ACTION_FIND_PREVIOUS)
  }

  fun addOccurrenceFromEditor() {
    codeInsight.performEditorAction(IdeActions.ACTION_SELECT_NEXT_OCCURENCE)
  }

  fun removeOccurrenceFromEditor() {
    codeInsight.performEditorAction(IdeActions.ACTION_UNSELECT_PREVIOUS_OCCURENCE)
  }

  fun allOccurrencesFromEditor() {
    codeInsight.performEditorAction(IdeActions.ACTION_SELECT_ALL_OCCURRENCES)
  }

  fun closeFind() {
    editorSearchComponent!!.close()
  }

  fun executeHeaderAction(action: AnAction) {
    val context = DataManager.getInstance().getDataContext(editorSearchComponent!!.component)
    val e = AnActionEvent.createFromDataContext(ActionPlaces.EDITOR_TOOLBAR, null, context)
    ActionUtil.updateAction(action, e)
    if (e.presentation.isEnabledAndVisible) {
      ActionUtil.performAction(action, e)
    }
  }

  fun initFind() {
    codeInsight.performEditorAction(IdeActions.ACTION_FIND)
  }

  fun initReplace() {
    codeInsight.performEditorAction(IdeActions.ACTION_REPLACE)
  }
}
