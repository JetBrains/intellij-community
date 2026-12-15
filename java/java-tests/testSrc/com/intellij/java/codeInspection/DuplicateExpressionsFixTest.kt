// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInspection

import com.intellij.JavaTestUtil
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInspection.duplicateExpressions.DuplicateExpressionsInspection
import com.intellij.java.JavaBundle
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModChooseAction
import com.intellij.modcommand.ModCommandExecutor
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.command.CommandProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors.JAVA_11
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class DuplicateExpressionsFixTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture(JAVA_11)
  }

  private val myFixture by lightJavaCodeInsightFixture(projectFixture)

  @BeforeEach
  fun setUpTestDataPath() {
    myFixture.testDataPath = JavaTestUtil.getJavaTestDataPath() + "/inspection/duplicateExpressionsFix"
  }

  val inspection = DuplicateExpressionsInspection()

  @BeforeEach
  fun setUp() {
    myFixture.enableInspections(inspection)
  }

  @Test
  fun testIntroduceVariable(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    doTest(introduce("s.substring(s.length() - 9)"), "Replace all 2 occurrences")
  }
  @Test
  fun testIntroduceVariableWithoutEditor(): Unit = withThreshold(50) {
    myFixture.configureByFile("IntroduceVariable.java")
    val action = myFixture.findSingleIntention(introduce("s.substring(s.length() - 9)")).asModCommandAction()!!
    runInEdtAndWait {
      val context = ActionContext.from(null, myFixture.file)
      val chooser = action.perform(context) as ModChooseAction
      assertEquals(listOf("Replace this occurrence only", "Replace all 2 occurrences"),
                   chooser.actions().map { it.getPresentation(context)!!.name() })
      val command = chooser.actions()[1].perform(context)
      CommandProcessor.getInstance().executeCommand(myFixture.project, {
        ModCommandExecutor.getInstance().executeInBatch(context, command)
      }, null, null)
      myFixture.checkResultByFile("IntroduceVariable_after.java")
    }
  }
  @Test
  fun testIntroduceVariableNotInFixAll(): Unit = withThreshold(50) {
    myFixture.configureByFile("IntroduceVariable.java")
    myFixture.findSingleIntention(introduce("s.substring(s.length() - 9)"))
    assertEquals(emptyList<IntentionAction>(),
                 myFixture.filterAvailableIntentions("Fix all 'Multiple occurrences of the same expression' problems in file"))
  }
  @Test
  fun testReuseVariable(): Unit = timeoutRunBlocking(timeout = 2.minutes) { doTest(reuse("substr", "s.substring(s.length() - 9)")) }
  @Test
  fun testReplaceOthers(): Unit = timeoutRunBlocking(timeout = 2.minutes) { doTest(replace("substr", "s.substring(s.length() - 9)")) }
  @Test
  fun testIntroduceVariableOtherVariableNotInScope(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    doTest(introduce("s.substring(s.length() - 9)"), "Replace all 3 occurrences")
  }
  @Test
  fun testVariableNotInScopeCantReplaceOthers(): Unit = doNegativeTest(replace("substr", "s.substring(s.length() - 9)"))
  @Test
  fun testIntroducePathVariableTwoPathOf(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    doTest(introduce("Path.of(fileName)"), "Replace all 2 occurrences")
  }
  @Test
  fun testIntroducePathVariableTwoPathsGet(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    doTest(introduce("Paths.get(fileName)"), "Replace all 2 occurrences")
  }
  @Test
  fun testIntroducePathVariablePathOfPathsGet(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    doTest(introduce("Paths.get(fileName)"), "Replace all 2 occurrences")
  }
  @Test
  fun testRandomUUIDIsNotReplaced() {
    doNegativeTest(replace("s1", "String.valueOf(UUID.randomUUID().getMostSignificantBits())"))
  }

  /** Launches the fix of [message], and the entry [choice] of the chooser that the fix shows, if it is given. */
  private suspend fun doTest(message: String, choice: String? = null, threshold: Int = 50) =
    withThreshold(threshold) {
      myFixture.configureByFile("${myFixture.getTestName(false)}.java")
      val intention = myFixture.findSingleIntention(message)
      withContext(Dispatchers.EDT) {
        val action = if (choice == null) {
          intention
        }
        else {
          val context = ActionContext.from(myFixture.editor, myFixture.file)
          val chooser = intention.asModCommandAction()!!.perform(context) as ModChooseAction
          chooser.actions().single { it.getPresentation(context)?.name() == choice }.asIntention()
        }
        myFixture.launchAction(action)
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        myFixture.checkResultByFile("${myFixture.getTestName(false)}_after.java")
      }
    }

  private fun doNegativeTest(message: String, threshold: Int = 50) =
    withThreshold(threshold) {
      myFixture.configureByFile("${myFixture.getTestName(false)}.java")
      val intentions = myFixture.filterAvailableIntentions(message)
      assertEquals(emptyList<IntentionAction>(), intentions)
    }

  private inline fun withThreshold(threshold: Int, block: () -> Unit) {
    val oldThreshold = inspection.complexityThreshold
    try {
      inspection.complexityThreshold = threshold
      block()
    }
    finally {
      inspection.complexityThreshold = oldThreshold
    }
  }

  private fun introduce(expr: String) =
    JavaBundle.message("inspection.duplicate.expressions.introduce.variable.fix.name", expr)

  private fun reuse(name: String, expr: String) =
    JavaBundle.message("inspection.duplicate.expressions.reuse.variable.fix.name", name, expr)

  private fun replace(name: String, expr: String) =
    JavaBundle.message("inspection.duplicate.expressions.replace.other.occurrences.fix.name", name, expr)
}
