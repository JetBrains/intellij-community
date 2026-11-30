// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.completion

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.codeInsight.lookup.impl.LookupImpl
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.actionSystem.TypedAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.util.text.StringUtil
import com.intellij.pom.java.LanguageLevel
import com.intellij.psi.PsiFile
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.awaitPendingNavigationAndEditorOpenIfEnabled
import com.intellij.testFramework.fixtures.EditorTestFixture
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.LightJavaProject
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.fixtures.lightJavaTestDescriptor
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Supplier

/**
 * The JUnit 5 form of [LightCompletionTestCase]. Create it with [lightCompletionTestFixture].
 *
 * The members do what the members of [LightCompletionTestCase] with the same names do.
 * Unlike [LightCompletionFixture], the fixture does not turn on the completion statistics,
 * and it does not change the case sensitivity of the completion.
 *
 * Call the members from any thread. A member that needs the EDT switches to it.
 * [complete], [selectItem] and [type] run in a command on the EDT, because a JUnit 3 light test ran in a command.
 */
@TestOnly
class LightCompletionTestFixture internal constructor(
  /**
   * The code insight fixture of the test.
   */
  val fixture: LightJavaCodeInsightTestFixture,
) {
  /**
   * The items of the last [complete] call, or `null` when no lookup shows.
   */
  var items: Array<LookupElement>? = null

  /**
   * The prefix of the first item of the last [complete] call, or `null` when no lookup shows.
   */
  var prefix: String? = null
    private set

  /**
   * The project of the test.
   */
  val project: Project
    get() = fixture.project

  /**
   * The editor of the test. After a configure in an injected fragment, it is the editor of the fragment.
   */
  val editor: Editor
    get() = fixture.editor

  /**
   * The file of [editor].
   */
  val file: PsiFile
    get() = fixture.file

  /**
   * Returns the name of the test method without the `test` prefix, as [LightJavaCodeInsightTestFixture.getTestName] does.
   */
  fun getTestName(lowercaseFirstLetter: Boolean): String = fixture.getTestName(lowercaseFirstLetter)

  /**
   * Opens [relativePath] of the test data with [configureFromTestDataFile] and calls [complete].
   */
  fun configureByFile(relativePath: String) {
    configureFromTestDataFile(relativePath)
    complete()
  }

  /**
   * Opens the file at the test data path plus [relativePath] in the editor, with the short name of the file.
   * This is `configureByFile` of [com.intellij.testFramework.LightPlatformCodeInsightTestCase]. It does not complete.
   */
  fun configureFromTestDataFile(relativePath: String) {
    val path = Path.of(fixture.testDataPath + relativePath)
    configureFromFileText(path.fileName.toString(), StringUtil.convertLineSeparators(Files.readString(path)))
  }

  /**
   * Creates [fileName] with [fileText] in the source root and opens it in the editor.
   * When the caret is in an injected fragment, [editor] becomes the editor of the fragment. It does not complete.
   */
  fun configureFromFileText(fileName: String, fileText: String) {
    fixture.configureByText(fileName, fileText)
  }

  /**
   * Runs the basic completion once and keeps the result in [items] and [prefix].
   */
  fun complete() {
    complete(1)
  }

  /**
   * Runs the basic completion with the invocation count [time] and keeps the result in [items] and [prefix].
   */
  fun complete(time: Int) {
    fixture.runInCommand {
      CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(project, editor, time)
      val lookup = LookupManager.getActiveLookup(editor) as LookupImpl?
      items = lookup?.items?.toTypedArray()
      prefix = lookup?.itemPattern(lookup.items.first())
    }
  }

  /**
   * Selects [item] in the active lookup and inserts it.
   */
  fun selectItem(item: LookupElement) {
    selectItem(item, 0.toChar())
  }

  /**
   * Selects [item] in the active lookup.
   * Then it finishes the lookup with [completionChar] when it is `0`, `\n` or `\t`, and types [completionChar] otherwise.
   */
  fun selectItem(item: LookupElement, completionChar: Char) {
    fixture.runInCommand {
      val lookup = LookupManager.getInstance(project).activeLookup as LookupImpl?
      assertNotNull(lookup)
      lookup!!.currentItem = item
      if (completionChar == 0.toChar() || completionChar == '\n' || completionChar == '\t') {
        lookup.finishLookup(completionChar)
      }
      else {
        typeInEditor(completionChar)
      }
    }
  }

  /**
   * Checks that [finalCount] items of the last [complete] call have a lookup string in [values].
   * A `null` in [values] fails the check when an item comes before it in the loop over [values].
   */
  fun testByCount(finalCount: Int, vararg values: String?) {
    val items = items
    if (items == null) {
      assertEquals(0, finalCount)
      return
    }
    var index = 0
    for (item in items) {
      for (value in values) {
        if (value == null) {
          fail<Unit>("Unacceptable value reached: " + item.lookupString)
        }
        if (value == item.lookupString) {
          index++
          break
        }
      }
    }
    assertEquals(finalCount, index)
  }

  /**
   * Checks that the items of the last [complete] call have exactly the lookup strings [items], in this order.
   */
  fun assertStringItems(vararg items: String) {
    assertEquals(items.toList(), lookupStrings(ArrayList()))
  }

  /**
   * Checks that the items of the last [complete] call contain each of [expected].
   */
  fun assertContainsItems(vararg expected: String) {
    val actual = lookupStrings(HashSet())
    for (s in expected) {
      assertTrue(actual.contains(s), "Expected '$s' not found in $actual")
    }
  }

  /**
   * Checks that the items of the last [complete] call contain none of [unexpected].
   */
  fun assertNotContainItems(vararg unexpected: String) {
    val actual = lookupStrings(HashSet())
    for (s in unexpected) {
      assertFalse(actual.contains(s), "Unexpected '$s' presented in $actual")
    }
  }

  private fun <T : MutableCollection<String>> lookupStrings(actual: T): T {
    items?.mapTo(actual) { it.lookupString }
    return actual
  }

  /**
   * Returns the active lookup of [editor], or `null` when no lookup shows.
   */
  fun getLookup(): LookupImpl? = runInEdtAndGet { LookupManager.getActiveLookup(editor) as LookupImpl? }

  /**
   * Types [s] in [editor], one character after the other, in one command on the EDT.
   */
  fun type(s: String) {
    fixture.runInCommand {
      for (c in s) {
        typeInEditor(c)
      }
    }
  }

  /**
   * Types [c] in [editor] in a command on the EDT.
   * `\n` runs the Enter action, as `type` of [com.intellij.testFramework.LightPlatformCodeInsightTestCase] does.
   */
  fun type(c: Char) {
    fixture.runInCommand {
      typeInEditor(c)
    }
  }

  private fun typeInEditor(c: Char) {
    val editor = editor
    if (c == '\n') {
      CommandProcessor.getInstance().executeCommand(project, { EditorTestUtil.executeAction(editor, IdeActions.ACTION_EDITOR_ENTER, true) },
                                                    "", null, editor.document)
      awaitPendingNavigationAndEditorOpenIfEnabled(project)
    }
    else {
      EditorTestFixture.runLetterTyping(c, editor, project) {
        // The JUnit 3 base types with the default data context too.
        @Suppress("DEPRECATION")
        TypedAction.getInstance().actionPerformed(editor, c, DataManager.getInstance().dataContext)
      }
    }
  }

  /**
   * Switches from an injected editor to the editor of the host file, as [LightJavaCodeInsightTestFixture.bringRealEditorBack] does.
   */
  fun bringRealEditorBack() {
    runInEdtAndWait { fixture.bringRealEditorBack() }
  }

  /**
   * Checks the text of the host file, the caret and the selection against [expectedFilePath] of the test data.
   */
  fun checkResultByFile(expectedFilePath: String) {
    fixture.checkResultByFile(expectedFilePath)
  }

  /**
   * Checks the text of the host file, the caret and the selection against [expectedFileText].
   */
  fun checkResultByText(expectedFileText: String) {
    fixture.checkResult(expectedFileText)
  }

  /**
   * Sets [level] on the module until the end of the test.
   * A JUnit 3 test set the level of the project, and its module had no level. Here the module has a level, so the module level must change.
   */
  fun setLanguageLevel(level: LanguageLevel) {
    IdeaTestUtil.setModuleLanguageLevel(fixture.module, level, fixture.testRootDisposable)
  }
}

/**
 * Creates the project fixture of a [LightCompletionTestFixture] class: [lightJavaProjectFixture] with [descriptor].
 * The default is the module of [LightCompletionTestCase]: the mock JDK 1.8 and [LanguageLevel.HIGHEST].
 * Declare it in a static field or in a companion object.
 */
@TestOnly
@JvmOverloads
fun lightCompletionTestProjectFixture(
  descriptor: LightProjectDescriptor = lightJavaTestDescriptor(),
): TestFixture<LightJavaProject> = lightJavaProjectFixture(descriptor)

/**
 * Creates the project fixture of a [LightCompletionTestFixture] class whose module has the SDK of [sdk] and [LanguageLevel.HIGHEST].
 * This is the module of a [LightCompletionTestCase] that overrides `getProjectJDK()`.
 * Return the same SDK from each call of [sdk]. Declare the fixture in a static field or in a companion object.
 */
@TestOnly
fun lightCompletionTestProjectFixture(sdk: Supplier<Sdk>): TestFixture<LightJavaProject> =
  lightJavaProjectFixture(lightJavaTestDescriptor(LanguageLevel.HIGHEST, sdk))

/**
 * Creates a [LightCompletionTestFixture] for one test. Declare it as an instance field.
 * The test data path is [testDataPath], or the community path when it is `null`.
 */
@TestOnly
@JvmOverloads
fun lightCompletionTestFixture(
  projectFixture: TestFixture<LightJavaProject>,
  testDataPath: String? = null,
): TestFixture<LightCompletionTestFixture> = testFixture("lightCompletionTestFixture") {
  val fixture = lightJavaCodeInsightFixture(projectFixture).init()
  if (testDataPath != null) {
    fixture.testDataPath = testDataPath
  }
  initialized(LightCompletionTestFixture(fixture)) {}
}
