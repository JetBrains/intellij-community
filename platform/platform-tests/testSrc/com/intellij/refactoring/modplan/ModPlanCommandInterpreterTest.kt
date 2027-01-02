// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.FutureVirtualFile
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModCommandExecutor
import com.intellij.modcommand.ModEditOptions
import com.intellij.modcommand.ModNavigate
import com.intellij.model.SymbolPointer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.testFramework.TestModeFlags
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail

@TestApplication
class ModPlanCommandInterpreterTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myFixture by modPlanFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  private val flag = ModPlanOption.bool("flag", false) { "Flag" }
  private var firstStepRuns = 0
  private val collectedFlags = ArrayList<Boolean>()

  @BeforeEach
  fun setUp() {
    TestModeFlags.set(ModPlanCommandInterpreter.ASKS_IN_TESTS, true, disposable)
  }

  private fun requestOf(target: PsiElement): ModPlanRequest = inBackground { ModPlanRequest(myFixture.project, listOf(SymbolPointer.of(target)), ModPlanOptionValues.EMPTY) }

  /** The chain asks [flag], and its last step records the answer. */
  private fun command(
    request: ModPlanRequest,
    storage: ModPlanQuestion.Storage? = null,
    loadsRememberedValues: Boolean = true,
  ): ModCommand = inBackground {
    ModPlanCommandInterpreter.interpret("Title", request, loadsRememberedValues) { chain ->
      firstStepRuns++
      chain.ask(ModPlanQuestion.Form.of(listOf(flag), storage)) { answered ->
        collectedFlags.add(answered.request.optionValues().get(flag))
        answered.passValue(ModCommand.nop())
      }
    }
  }

  @Test
  fun `test the command of a plan with a navigation ends with the navigation`() {
    val file = myFixture.addFileToProject("a.txt", "a")
    val created = FutureVirtualFile(file.virtualFile.parent, "n.txt", null)
    val request = requestOf(file)

    val command = inBackground {
      ModPlanCommandInterpreter.interpret("Title", request, false) { chain ->
        chain.ask(ModPlanQuestion.Form.of(listOf(flag), null)) { answered ->
          val edits = listOf(ModPlanEdit.Create(file.virtualFile.parent, "n.txt", "x"), ModPlanEdit.Navigate(created))
          val plan = ModPlan.createPlan(edits, ModPlanConflicts.EMPTY, "Test", "refactoring.test", file, false) as ModPlan.AcceptedPlan
          answered.passValue(plan.execution.command)
        }
      }
    } as ModEditOptions<*>
    val result = inBackground { command.applyOptions(mapOf("flag" to true)) }

    assertEquals(ModNavigate(created, -1, -1, -1), result.unpack().last())
  }

  @Test
  fun `test the answer of a question goes on with the chain`() {
    val command = command(requestOf(myFixture.addFileToProject("a.txt", "a"))) as ModEditOptions<*>

    inBackground { command.applyOptions(mapOf("flag" to true)) }

    assertEquals(listOf(true), collectedFlags)
    assertEquals(1, firstStepRuns)
  }

  @Test
  fun `test a change of PSI at a question runs the chain again with the answer`(): Unit = timeoutRunBlocking {
    val file = myFixture.addFileToProject("a.txt", "a")
    val command = command(requestOf(file)) as ModEditOptions<*>
    WriteCommandAction.runWriteCommandAction(myFixture.project) { file.viewProvider.document!!.insertString(0, "b") }
    withContext(Dispatchers.EDT) {
      PsiDocumentManager.getInstance(myFixture.project).commitAllDocuments()

      inBackground { command.applyOptions(mapOf("flag" to true)) }

      assertEquals(listOf(true), collectedFlags)
      assertEquals(2, firstStepRuns)
    }
  }

  @Test
  fun `test batch execution takes the value that the storage remembers`(): Unit = timeoutRunBlocking {
    val file = myFixture.addFileToProject("a.txt", "a")
    val storage = object : ModPlanQuestion.Storage {
      override fun load(optionValues: ModPlanOptionValues): ModPlanOptionValues = optionValues.with(flag, true)

      override fun store(answers: ModPlanOptionValues) = fail("Batch execution must not store the start values")
    }
    val command = command(requestOf(file), storage)

    withContext(Dispatchers.EDT) {
      ModCommandExecutor.getInstance().executeInBatch(ActionContext.from(null, file), command)

      assertEquals(listOf(true), collectedFlags)
    }
  }

  @Test
  fun `test a changed answer goes to the storage`() {
    val file = myFixture.addFileToProject("a.txt", "a")
    val storedAnswers = ArrayList<ModPlanOptionValues>()
    val storage = object : ModPlanQuestion.Storage {
      override fun load(optionValues: ModPlanOptionValues): ModPlanOptionValues = optionValues.with(flag, true)

      override fun store(answers: ModPlanOptionValues) {
        storedAnswers.add(answers)
      }
    }
    val command = command(requestOf(file), storage) as ModEditOptions<*>

    inBackground { command.applyOptions(mapOf("flag" to false)) }

    assertEquals(listOf(ModPlanOptionValues.EMPTY.with(flag, false)), storedAnswers)
    assertEquals(listOf(false), collectedFlags)
  }

  @Test
  fun `test a run without the remembered values does not store a changed answer`() {
    val file = myFixture.addFileToProject("a.txt", "a")
    val storage = object : ModPlanQuestion.Storage {
      override fun load(optionValues: ModPlanOptionValues): ModPlanOptionValues = optionValues

      override fun store(answers: ModPlanOptionValues) = fail("A run without the remembered values must not store the answers")
    }
    val command = command(requestOf(file), storage, loadsRememberedValues = false) as ModEditOptions<*>

    inBackground { command.applyOptions(mapOf("flag" to true)) }

    assertEquals(listOf(true), collectedFlags)
  }

  @Test
  fun `test a run without the remembered values takes the values of the request`(): Unit = timeoutRunBlocking {
    val file = myFixture.addFileToProject("a.txt", "a")
    val storage = object : ModPlanQuestion.Storage {
      override fun load(optionValues: ModPlanOptionValues): ModPlanOptionValues = optionValues.with(flag, true)

      override fun store(answers: ModPlanOptionValues) = fail("A run without the remembered values must not store the answers")
    }
    val command = command(requestOf(file), storage, loadsRememberedValues = false)

    withContext(Dispatchers.EDT) {
      ModCommandExecutor.getInstance().executeInBatch(ActionContext.from(null, file), command)

      assertEquals(listOf(false), collectedFlags)
    }
  }

  @Test
  fun `test an answered question is not asked`() {
    val file = myFixture.addFileToProject("a.txt", "a")
    val request = inBackground { ModPlanRequest(myFixture.project, listOf(SymbolPointer.of(file)), ModPlanOptionValues.EMPTY.with(flag, true)) }

    assertEquals(ModCommand.nop(), command(request))
    assertEquals(listOf(true), collectedFlags)
  }
}
