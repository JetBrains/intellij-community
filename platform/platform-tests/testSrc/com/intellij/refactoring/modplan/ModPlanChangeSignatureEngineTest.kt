// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.model.SymbolPointer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.PsiElement
import com.intellij.refactoring.modplan.changeSignature.ModPlanChangeSignatureOptions
import com.intellij.refactoring.modplan.changeSignature.ModPlanChangeSignatureProvider
import com.intellij.refactoring.modplan.changeSignature.ModPlanChangeSignatureRefactoring
import com.intellij.refactoring.modplan.changeSignature.ModPlanSignatureChange
import com.intellij.refactoring.modplan.changeSignature.ModPlanSignatureChange.Parameter
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.ModPlanTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class ModPlanChangeSignatureEngineTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myFixture by modPlanFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  private val logEntries = ArrayList<String>()

  /** The methods and the changes that the fake provider got in [ModPlanChangeSignatureProvider.analyze]. */
  private val analyzedMethods = ArrayList<PsiElement>()
  private val analyzedChanges = ArrayList<ModPlanSignatureChange>()

  private val change = ModPlanSignatureChange(listOf(
    Parameter(1, "second", "String", null),
    Parameter(Parameter.NEW_PARAMETER, "added", "int", "0"),
  ))

  private inner class FakeProvider(
    private val isLegacyOnlyFor: (PsiElement) -> Boolean,
    private val preparedMethodOf: (PsiElement) -> PsiElement?,
    private val analysis: (PsiElement) -> ModPlanAnalysisResult,
    private val preparationQuestion: ModPlanQuestion?,
  ) : ModPlanChangeSignatureProvider {
    override fun isApplicable(subject: SymbolPointer): Boolean = subject.element() != null

    override fun isLegacyOnly(subject: SymbolPointer): Boolean = subject.element()?.let(isLegacyOnlyFor) ?: true

    override fun prepareRequest(chainBuilder: ModPlanChainBuilder, subject: SymbolPointer): ModPlanChain<SymbolPointer?> {
      logEntries.add("prepare")
      if (preparationQuestion != null) {
        // The code after the question captures only the subject, and reads its element again.
        return chainBuilder.ask(preparationQuestion) { answered ->
          answered.passValue(subject.element()?.let(preparedMethodOf)?.let { SymbolPointer.of(it) })
        }
      }
      val preparedMethod = subject.element()?.let(preparedMethodOf)
      return chainBuilder.passValue(preparedMethod?.let { SymbolPointer.of(it) })
    }

    override fun analyze(
      chainBuilder: ModPlanChainBuilder,
      method: SymbolPointer,
      change: ModPlanSignatureChange,
    ): ModPlanChain<ModPlanFinalStep<ModPlanAnalysisResult>> {
      logEntries.add("analyze")
      return chainBuilder.finish {
        val element = method.element()!!
        analyzedMethods.add(element)
        analyzedChanges.add(change)
        analysis(element)
      }
    }
  }

  private fun install(
    isLegacyOnlyFor: (PsiElement) -> Boolean = { false },
    preparedMethodOf: (PsiElement) -> PsiElement? = { it },
    analysis: (PsiElement) -> ModPlanAnalysisResult = { nothingFound() },
    preparationQuestion: ModPlanQuestion? = null,
  ) {
    ExtensionTestUtil.maskExtensions(
      ModPlanChangeSignatureProvider.EP_NAME,
      listOf(FakeProvider(isLegacyOnlyFor, preparedMethodOf, analysis, preparationQuestion)),
      disposable,
    )
  }

  private fun nothingFound(): ModPlanAnalysisResult = ModPlanAnalysisResult.Found(emptyList(), ModPlanConflicts.EMPTY)

  private fun requestOf(method: PsiElement, change: ModPlanSignatureChange = this.change): ModPlanRequest =
    runReadActionBlocking { ModPlanChangeSignatureRefactoring.request(myFixture.project, method, change, ModPlanOptionValues.EMPTY) }

  private fun plan(request: ModPlanRequest): ModPlan = inBackground { ModPlanChangeSignatureRefactoring.getInstance().plan(request) }

  private fun refusalOf(request: ModPlanRequest): ModPlan.RefusedPlan = plan(request) as ModPlan.RefusedPlan

  private fun isSupported(request: ModPlanRequest): Boolean =
    runReadActionBlocking { ModPlanChangeSignatureRefactoring.getInstance().isSupported(request) }

  @Test
  fun `test no provider refuses with NOT_SUPPORTED`() {
    val a = myFixture.addFileToProject("a.txt", "a")
    ExtensionTestUtil.maskExtensions(ModPlanChangeSignatureProvider.EP_NAME, emptyList(), disposable)

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, refusalOf(requestOf(a)).reason)
    assertFalse(isSupported(requestOf(a)))
  }

  @Test
  fun `test a legacy only provider refuses with NOT_SUPPORTED before the preparation`() {
    val a = myFixture.addFileToProject("a.txt", "a")
    install(isLegacyOnlyFor = { true })

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, refusalOf(requestOf(a)).reason)
    assertEquals(emptyList<String>(), logEntries)
    assertFalse(isSupported(requestOf(a)))
  }

  @Test
  fun `test two subjects are refused`() {
    val a = myFixture.addFileToProject("a.txt", "a")
    val b = myFixture.addFileToProject("b.txt", "b")
    install()
    val request = runReadActionBlocking {
      ModPlanRequest(myFixture.project, listOf(SymbolPointer.of(a), SymbolPointer.of(b)),
                     ModPlanOptionValues.EMPTY.with(ModPlanChangeSignatureOptions.PARAMETERS, change.format()))
    }

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refusalOf(request).reason)
    assertEquals(emptyList<String>(), logEntries)
    assertFalse(isSupported(request))
  }

  @Test
  fun `test a parameter text that cannot be parsed is refused before the analysis`() {
    val a = myFixture.addFileToProject("a.txt", "a")
    install()
    val request = runReadActionBlocking {
      ModPlanRequest(myFixture.project, listOf(SymbolPointer.of(a)),
                     ModPlanOptionValues.EMPTY.with(ModPlanChangeSignatureOptions.PARAMETERS, "not a parameter"))
    }

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refusalOf(request).reason)
    assertEquals(listOf("prepare"), logEntries)
  }

  @Test
  fun `test a null method from the preparation is refused`() {
    val a = myFixture.addFileToProject("a.txt", "a")
    install(preparedMethodOf = { null })

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refusalOf(requestOf(a)).reason)
    assertEquals(listOf("prepare"), logEntries)
  }

  @Test
  fun `test a refused analysis refuses the plan`() {
    val a = myFixture.addFileToProject("a.txt", "a")
    install(analysis = { ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED) })

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, refusalOf(requestOf(a)).reason)
  }

  @Test
  fun `test the analysis gets the prepared method and the parsed change`() {
    val a = myFixture.addFileToProject("a.txt", "a")
    val base = myFixture.addFileToProject("base.txt", "base")
    install(preparedMethodOf = { base })

    assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(requestOf(a)))
    assertEquals(listOf<PsiElement>(base), analyzedMethods)
    assertEquals(listOf(change), analyzedChanges)
  }

  @Test
  fun `test the parameters are read after the question of the preparation`() {
    val a = myFixture.addFileToProject("a.txt", "a")
    val answeredChange = ModPlanSignatureChange(listOf(Parameter(0, "answered", "long", null)))
    install(preparationQuestion = ModPlanQuestion.Form.of(listOf(ModPlanChangeSignatureOptions.CHANGE_BASE_METHOD), null))
    val request = requestOf(a)

    // The answer also changes the parameters: an engine that reads them from the request before the question gives the old change.
    inBackground {
      ModPlanTestUtil.runAnswering(request, ModPlanChangeSignatureRefactoring.getInstance()::chain) { _, currentValues ->
        currentValues.with(ModPlanChangeSignatureOptions.CHANGE_BASE_METHOD, false)
          .with(ModPlanChangeSignatureOptions.PARAMETERS, answeredChange.format())
      }.run(request)
    }

    assertEquals(listOf(answeredChange), analyzedChanges)
  }

  @Test
  fun `test the edits of the provider reach the accepted plan`() {
    val a = myFixture.addFileToProject("a.txt", "a")
    val b = myFixture.addFileToProject("b.txt", "b")
    install(analysis = { _ ->
      ModPlanAnalysisResult.Found(listOf(ModPlanEdit.update(b) { logEntries.add("edit") }), ModPlanConflicts.EMPTY)
    })

    assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(requestOf(a)))
    assertEquals(listOf("prepare", "analyze", "edit"), logEntries)
    assertTrue(isSupported(requestOf(a)))
  }
}
