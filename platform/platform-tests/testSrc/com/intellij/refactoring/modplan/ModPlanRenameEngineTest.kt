// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.model.SymbolPointer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.project.Project
import com.intellij.patterns.ElementPattern
import com.intellij.patterns.PlatformPatterns
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.SmartPsiFileRange
import com.intellij.psi.impl.light.LightElement
import com.intellij.refactoring.listeners.RefactoringEventData
import com.intellij.refactoring.modplan.rename.ModPlanRenameOptions
import com.intellij.refactoring.modplan.rename.ModPlanRenameProvider
import com.intellij.refactoring.modplan.rename.ModPlanRenameProvider.ElementsForRename
import com.intellij.refactoring.modplan.rename.ModPlanRenameProvider.Substitution
import com.intellij.refactoring.modplan.rename.ModPlanRenameProviderBase
import com.intellij.refactoring.modplan.rename.ModPlanRenameRefactoring
import com.intellij.refactoring.rename.CollisionUsageInfo
import com.intellij.refactoring.rename.RenameInputValidator
import com.intellij.refactoring.rename.RenameInputValidatorEx
import com.intellij.refactoring.rename.UnresolvableCollisionUsageInfo
import com.intellij.refactoring.rename.naming.AutomaticRenamer
import com.intellij.refactoring.rename.naming.AutomaticRenamerFactory
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.ModPlanTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.usageView.UsageInfo
import com.intellij.util.ProcessingContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class ModPlanRenameEngineTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myFixture by modPlanFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  private val readByProvider = ModPlanOption.bool("readByProvider", false) { "Read by the provider" }
  private val askedAfterTarget = ModPlanOption.bool("askedAfterTarget", false) { "Asked after the target" }

  /** What the fake provider was called with, in the order of the calls. */
  private val log = ArrayList<String>()

  /** The usages that the fake provider returned, in the order of the calls. */
  private val foundUsages = ArrayList<UsageInfo>()

  private inner class FakeProvider(
    private val applicable: (PsiElement) -> Boolean,
    private val substitute: (PsiElement, ModPlanOptionValues) -> PsiElement?,
    private val alsoRenamed: (PsiElement) -> List<PsiElement>,
    private val targetQuestion: (PsiElement) -> ModPlanQuestion?,
    private val questionsAfterTarget: (PsiElement) -> List<ModPlanQuestion>,
    private val usagesOf: (PsiElement) -> List<PsiElement>,
    private val usagesWithoutPlaceOf: (PsiElement) -> List<PsiElement>,
    private val collisionsOf: (PsiElement) -> List<PsiElement>,
    private val edits: (PsiElement, String) -> ModPlanAnalysisResult,
  ) : ModPlanRenameProvider {
    override fun isOwner(subject: SymbolPointer): Boolean = subject.element()?.let(applicable) == true

    override fun substituteRequest(chainBuilder: ModPlanChainBuilder, subject: SymbolPointer, newName: String): ModPlanChain<Substitution?> {
      val substitute = chainBuilder.request.optionValues().get(ModPlanRenameOptions.SUBSTITUTE_TARGET)
      return chainBuilder.ask(if (substitute) subject.element()?.let(targetQuestion) else null) { afterTarget ->
        val element = subject.element() ?: return@ask afterTarget.passValue(null)
        val renamed = if (substitute) {
          val optionValues = afterTarget.request.optionValues()
          log.add("substitute ${nameOf(element)} readByProvider=${optionValues.get(readByProvider)}")
          substitute(element, optionValues) ?: return@ask afterTarget.passValue(null)
        }
        else {
          element
        }
        val target = if (renamed == element) { subject } else { SymbolPointer.of(renamed) }
        afterTarget.askAll(questionsAfterTarget(renamed)) { afterQuestions -> afterQuestions.passValue(Substitution(target, newName)) }
      }
    }

    override fun prepare(
      chainBuilder: ModPlanChainBuilder,
      subject: SymbolPointer,
      owner: ModPlanRenameProvider,
      elementsForRename: ElementsForRename,
    ): ModPlanChain<ElementsForRename> {
      val element = subject.element()?.takeIf(applicable) ?: return chainBuilder.passValue(elementsForRename)
      val newName = elementsForRename.newNameOf(subject) ?: return chainBuilder.passValue(elementsForRename)
      log.add("prepare ${nameOf(element)} to $newName")
      return chainBuilder.passValue(alsoRenamed(element).fold(elementsForRename) { prepared, related ->
        prepared.plus(ElementsForRename.of(SymbolPointer.of(related), newName + "2"))
      })
    }

    override fun findUsages(subject: SymbolPointer, elementsForRename: ElementsForRename, request: ModPlanRequest): List<UsageInfo> {
      val element = subject.element() ?: return emptyList()
      if (elementsForRename.newNameOf(subject) != null) log.add("search ${nameOf(element)}")
      val usages = usagesOf(element).map { usage -> UsageInfo(usage) } +
                   collisionsOf(element).map { usage -> CollisionUsageInfo(usage, element) } +
                   usagesWithoutPlaceOf(element).map { usage ->
                     object : UnresolvableCollisionUsageInfo(usage, element) {
                       override fun getDescription(): String = "A collision that no edit resolves"
                     }
                   }
      foundUsages.addAll(usages)
      return usages
    }

    override fun renamers(
      subject: SymbolPointer,
      elementsForRename: ElementsForRename,
      factories: List<AutomaticRenamerFactory>,
      usages: List<UsageInfo>,
    ): List<AutomaticRenamer> {
      val element = subject.element() ?: return emptyList()
      val newName = elementsForRename.newNameOf(subject) ?: return emptyList()
      log.add("renamers ${nameOf(element)} with ${usages.size}")
      return factories.filter { it.isApplicable(element) }.map { it.createRenamer(element, newName, emptyList()) }
    }

    override fun analyze(subject: SymbolPointer, elementsForRename: ElementsForRename, keptUsages: List<UsageInfo>): ModPlanAnalysisResult {
      val element = subject.element()
      val newName = elementsForRename.newNameOf(subject)
      if (element == null || newName == null) return ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE)
      log.add("edits ${nameOf(element)} to $newName with ${keptUsages.size}")
      val result = edits(element, newName)
      if (result !is ModPlanAnalysisResult.Found) return result
      val usageEdits = keptUsages.mapNotNull { it.element }.distinct().map { ModPlanEdit.delete(it) }
      return ModPlanAnalysisResult.Found(result.edits + usageEdits, result.conflicts)
    }
  }

  /** An element that is gone once [isGone] is set, as an element that a write deletes. */
  private class GoneElement(manager: PsiManager) : LightElement(manager, PlainTextLanguage.INSTANCE) {
    @Volatile
    var isGone: Boolean = false

    override fun isValid(): Boolean = !isGone

    override fun toString(): String = "GoneElement"
  }

  private fun install(
    applicable: (PsiElement) -> Boolean = { true },
    substitute: (PsiElement, ModPlanOptionValues) -> PsiElement? = { element, _ -> element },
    alsoRenamed: (PsiElement) -> List<PsiElement> = { emptyList() },
    targetQuestion: (PsiElement) -> ModPlanQuestion? = { null },
    questionsAfterTarget: (PsiElement) -> List<ModPlanQuestion> = { emptyList() },
    usagesOf: (PsiElement) -> List<PsiElement> = { emptyList() },
    usagesWithoutPlaceOf: (PsiElement) -> List<PsiElement> = { emptyList() },
    collisionsOf: (PsiElement) -> List<PsiElement> = { emptyList() },
    edits: (PsiElement, String) -> ModPlanAnalysisResult = { _, _ -> ModPlanAnalysisResult.Found(emptyList(), ModPlanConflicts.EMPTY) },
    providersBefore: List<ModPlanRenameProvider> = emptyList(),
    providersAfter: List<ModPlanRenameProvider> = emptyList(),
  ) {
    val provider = FakeProvider(applicable, substitute, alsoRenamed, targetQuestion, questionsAfterTarget, usagesOf, usagesWithoutPlaceOf,
                                collisionsOf, edits)
    ExtensionTestUtil.maskExtensions(ModPlanRenameProvider.EP_NAME, providersBefore + provider + providersAfter, disposable)
  }

  /** A provider that owns no subject. It adds [related] to every rename in [prepare]. The engine must call no other method of it. */
  private class AddingProvider(private val related: PsiElement) : ModPlanRenameProvider {
    override fun isOwner(subject: SymbolPointer): Boolean = false

    override fun substituteRequest(chainBuilder: ModPlanChainBuilder, subject: SymbolPointer, newName: String): ModPlanChain<Substitution?> =
      throw AssertionError("substituteRequest of a provider that is not the owner")

    override fun prepare(
      chainBuilder: ModPlanChainBuilder,
      subject: SymbolPointer,
      owner: ModPlanRenameProvider,
      elementsForRename: ElementsForRename,
    ): ModPlanChain<ElementsForRename> {
      val newName = elementsForRename.newNameOf(subject) ?: return chainBuilder.passValue(elementsForRename)
      return chainBuilder.passValue(elementsForRename.plus(ElementsForRename.of(SymbolPointer.of(related), newName + "3")))
    }

    override fun findUsages(subject: SymbolPointer, elementsForRename: ElementsForRename, request: ModPlanRequest): List<UsageInfo> =
      throw AssertionError("findUsages of a provider that is not the owner")

    override fun analyze(subject: SymbolPointer, elementsForRename: ElementsForRename, keptUsages: List<UsageInfo>): ModPlanAnalysisResult =
      throw AssertionError("analyze of a provider that is not the owner")
  }

  /** A provider that owns every subject and is legacy only for it. The engine must call no other method of it. */
  private class LegacyOnlyProvider : ModPlanRenameProvider {
    override fun isOwner(subject: SymbolPointer): Boolean = true

    override fun isLegacyOnly(subject: SymbolPointer): Boolean = true

    override fun substituteRequest(chainBuilder: ModPlanChainBuilder, subject: SymbolPointer, newName: String): ModPlanChain<Substitution?> =
      throw AssertionError("substituteRequest of a legacy only owner")

    override fun findUsages(subject: SymbolPointer, elementsForRename: ElementsForRename, request: ModPlanRequest): List<UsageInfo> =
      throw AssertionError("findUsages of a legacy only owner")

    override fun analyze(subject: SymbolPointer, elementsForRename: ElementsForRename, keptUsages: List<UsageInfo>): ModPlanAnalysisResult =
      throw AssertionError("analyze of a legacy only owner")
  }

  /** A provider on the base class that claims every subject. It logs each element that it prepares with its [name]. */
  private inner class ClaimingProvider(private val name: String) : ModPlanRenameProviderBase() {
    override fun isOwner(subject: SymbolPointer): Boolean = true

    override fun prepareRenaming(element: PsiElement, newName: String, renamed: MutableMap<PsiElement, String>, answers: ModPlanOptionValues) {
      log.add("prepare $name ${nameOf(element)}")
    }

    override fun usagesOf(element: PsiElement, newName: String, request: ModPlanRequest, renamed: Map<PsiElement, String>): List<UsageInfo> =
      emptyList()
  }

  /** A factory of the renamers of [target]. Its renamer renames [related] to `related.txt`, or renames nothing if it is null. */
  private class FakeRenamerFactory(private val target: PsiElement, private val related: PsiNamedElement?) : AutomaticRenamerFactory {
    override fun isApplicable(element: PsiElement): Boolean = element == target

    override fun getOptionName(): String? = null

    override fun isEnabled(): Boolean = true

    override fun setEnabled(enabled: Boolean) {
    }

    override fun createRenamer(element: PsiElement, newName: String, usages: Collection<UsageInfo>): AutomaticRenamer =
      object : AutomaticRenamer() {
        override fun getElements(): List<PsiNamedElement> = listOfNotNull(related)

        override fun getNewName(namedElement: PsiNamedElement): String? = if (namedElement == related) { "related.txt" } else { null }

        override fun hasAnythingToRename(): Boolean = related != null

        override fun getDialogTitle(): String = "Related"

        override fun getDialogDescription(): String = "Related"

        override fun entityName(): String = "Related"
      }
  }

  private fun installRenamerFactories(vararg factories: AutomaticRenamerFactory) {
    ExtensionTestUtil.maskExtensions(AutomaticRenamerFactory.EP_NAME, factories.toList(), disposable)
  }

  private fun nameOf(element: PsiElement): String = element.containingFile?.name ?: element.toString()

  private fun requestOf(
    target: PsiElement,
    newName: String = "renamed.txt",
    options: ModPlanOptionValues = ModPlanOptionValues.EMPTY,
    substitute: Boolean = true,
  ): ModPlanRequest = runReadActionBlocking { ModPlanRenameRefactoring.request(myFixture.project, target, newName, substitute, options) }

  private fun plan(
    target: PsiElement,
    newName: String = "renamed.txt",
    options: ModPlanOptionValues = ModPlanOptionValues.EMPTY,
    substitute: Boolean = true,
  ): ModPlan = inBackground {
    val finalStep = ModPlanCommandInterpreter.interpretHeadless(requestOf(target, newName, options, substitute)) { chainBuilder ->
      ModPlanRenameRefactoring.getInstance().chain(chainBuilder).andThen { afterPlan, step -> afterPlan.passValue(step to afterPlan.request) }
    }
    lastFinalStep = finalStep
    finalStep.first.run(finalStep.second)
  }

  /** The final step of the last [plan] with its request: an exclusion runs the step again, as the flow does after a preview. */
  private var lastFinalStep: Pair<ModPlanFinalStep<ModPlan>, ModPlanRequest>? = null

  /** @return the plan of the final step of the last [plan] without [excludedUsages]; call it in [inBackground] */
  private fun planWithout(excludedUsages: List<SmartPsiFileRange>): ModPlan {
    val (finalStep, request) = lastFinalStep!!
    val excluded = runReadActionBlocking { ModPlanRefactoring.excludedUsagesOf(excludedUsages) }
    return finalStep.run(ModPlanChain.withOptionValues(request, request.optionValues().with(ModPlanRefactoring.EXCLUDED_USAGES, excluded)))
  }

  /** Runs the chain of [request] and gives the options of every question that it asks, answering each one true. */
  private fun askedOptions(request: ModPlanRequest): List<List<String>> {
    val asked = ArrayList<List<String>>()
    inBackground {
      ModPlanTestUtil.runAnswering(request, ModPlanRenameRefactoring.getInstance()::chain) { question, currentValues ->
        val form = question as ModPlanQuestion.Form
        val ids = form.options().map { it.id }
        // The engine asks the standard options of the rename for the target. The tests look at the questions of the fake provider.
        val searchIds = setOf(ModPlanRenameOptions.SEARCH_IN_COMMENTS.id, ModPlanRenameOptions.SEARCH_TEXT_OCCURRENCES.id)
        if (!searchIds.containsAll(ids)) {
          asked.add(ids)
        }
        form.options().fold(currentValues) { values, option ->
          @Suppress("UNCHECKED_CAST")
          values.with(option as ModPlanOption<Boolean>, true)
        }
      }
    }
    return asked
  }

  @Test
  fun testNoProviderIsNotSupported() {
    val file = myFixture.configureByText("a.txt", "a")
    install(applicable = { false })

    val refused = plan(file) as ModPlan.RefusedPlan

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, refused.reason)
  }

  @Test
  fun testLegacyOnlyOwnerIsNotSupportedAndTheNextApplicableProviderIsNotAsked() {
    val file = myFixture.configureByText("a.txt", "a")
    install(providersBefore = listOf(LegacyOnlyProvider()))

    val refused = plan(file) as ModPlan.RefusedPlan

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, refused.reason)
    assertFalse(inBackground { ModPlanRenameRefactoring.getInstance().isSupported(requestOf(file)) })
    assertThat(log).isEmpty()
  }

  /** As the legacy rename needs a dumb-aware processor, an owner that is not dumb aware gives the rename to the legacy one in dumb mode. */
  @Test
  fun testOwnerThatIsNotDumbAwareIsNotSupportedInDumbMode() {
    val file = myFixture.configureByText("a.txt", "a")
    install()
    val request = requestOf(file)
    val isSupported = { inBackground { ModPlanRenameRefactoring.getInstance().isSupported(request) } }

    assertTrue(isSupported())
    assertFalse(DumbModeTestUtils.computeInDumbModeSynchronously(myFixture.project) { isSupported() })
  }

  @Test
  fun testNoSubstituteIsNotApplicable() {
    val file = myFixture.configureByText("a.txt", "a")
    install(substitute = { _, _ -> null })

    val refused = plan(file) as ModPlan.RefusedPlan

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refused.reason)
  }

  @Test
  fun testHeadlessPlanSubstitutesPreparesAndAnalyzesEveryRenamedSubject() {
    val file = myFixture.configureByText("a.txt", "a")
    val other = myFixture.addFileToProject("b.txt", "b")
    install(alsoRenamed = { listOf(other) })

    assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(file, options = ModPlanOptionValues.EMPTY.with(readByProvider, true)))

    assertEquals(listOf(
      "substitute a.txt readByProvider=true",
      "prepare a.txt to renamed.txt",
      "search a.txt",
      "search b.txt",
      "edits a.txt to renamed.txt with 0",
      "edits b.txt to renamed.txt2 with 0",
    ), log)
  }

  @Test
  fun testProviderThatIsNotTheOwnerAddsToTheRename() {
    val file = myFixture.configureByText("a.txt", "a")
    val other = myFixture.addFileToProject("b.txt", "b")
    install(providersAfter = listOf(AddingProvider(other)))

    assertInstanceOf(ModPlan.AcceptedPlan::class.java, plan(file))

    assertThat(log).contains("edits a.txt to renamed.txt with 0", "edits b.txt to renamed.txt3 with 0")
  }

  @Test
  fun testTheSubstitutedTargetIsRenamed() {
    val file = myFixture.configureByText("a.txt", "a")
    val base = myFixture.addFileToProject("base.txt", "base")
    install(substitute = { _, _ -> base })

    plan(file)

    assertThat(log).contains("prepare base.txt to renamed.txt", "edits base.txt to renamed.txt with 0")
  }

  @Test
  fun testTheTargetIsAskedBeforeTheOptions() {
    val file = myFixture.configureByText("a.txt", "a")
    install(targetQuestion = { ModPlanQuestion.Form.of(listOf(readByProvider), null) },
            questionsAfterTarget = { listOf(ModPlanQuestion.Form.of(listOf(askedAfterTarget), null)) })

    val asked = askedOptions(requestOf(file))

    assertEquals(listOf(listOf(readByProvider.id), listOf(askedAfterTarget.id)), asked)
    assertThat(log).contains("substitute a.txt readByProvider=true")
  }

  @Test
  fun testAnAnsweredQuestionIsNotAsked() {
    val file = myFixture.configureByText("a.txt", "a")
    install(targetQuestion = { ModPlanQuestion.Form.of(listOf(readByProvider), null) },
            questionsAfterTarget = { listOf(ModPlanQuestion.Form.of(listOf(askedAfterTarget), null)) })

    val asked = askedOptions(requestOf(file, options = ModPlanOptionValues.EMPTY.with(readByProvider, false)))

    assertEquals(listOf(listOf(askedAfterTarget.id)), asked)
    assertThat(log).contains("substitute a.txt readByProvider=false")
  }

  /** The legacy rename dialog asks what is renamed itself. */
  @Test
  fun testRequestWithoutSubstitutionRenamesTheSubjectAndAsksNoTarget() {
    val file = myFixture.configureByText("a.txt", "a")
    val base = myFixture.addFileToProject("base.txt", "base")
    install(substitute = { _, _ -> base }, targetQuestion = { ModPlanQuestion.Form.of(listOf(readByProvider), null) })

    val asked = askedOptions(requestOf(file, substitute = false))
    // The search is the final step of the chain, which the walk of the questions does not run.
    plan(file, substitute = false)

    assertThat(asked).isEmpty()
    assertEquals(0, log.count { it.startsWith("substitute") })
    assertThat(log).contains("prepare a.txt to renamed.txt", "edits a.txt to renamed.txt with 0")
  }

  @Test
  fun testRefusedEditsRefuseTheRename() {
    val file = myFixture.configureByText("a.txt", "a")
    install(edits = { _, _ -> ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED) })

    val refused = plan(file) as ModPlan.RefusedPlan

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, refused.reason)
  }

  @Test
  fun testConflictsOfEverySubjectAreMerged() {
    val file = myFixture.configureByText("a.txt", "a")
    val other = myFixture.addFileToProject("b.txt", "b")
    install(alsoRenamed = { listOf(other) }, edits = { element, _ ->
      ModPlanAnalysisResult.Found(emptyList(), ModPlanConflicts.builder().broken(element, "conflict of ${nameOf(element)}").build())
    })

    val ready = plan(file) as ModPlan.AcceptedPlan

    assertEquals(listOf("conflict of a.txt", "conflict of b.txt"), ready.conflicts.conflicts.flatMap { it.messages })
  }

  @Test
  fun testPlanOfNoOccurrenceHasNoUsages() {
    val file = myFixture.configureByText("a.txt", "a")
    install()

    val ready = plan(file, options = ModPlanOptionValues.EMPTY.with(ModPlanRenameOptions.SEARCH_IN_COMMENTS, true)) as ModPlan.AcceptedPlan

    assertThat(ready.usages).isEmpty()
  }

  @Test
  fun testExcludedUsageIsNotEditedAndNothingIsSearchedAgain() {
    val file = myFixture.configureByText("a.txt", "a")
    val kept = myFixture.addFileToProject("kept.txt", "k")
    val excluded = myFixture.addFileToProject("excluded.txt", "e")
    install(usagesOf = { listOf(kept, excluded) })
    val ready = plan(file) as ModPlan.AcceptedPlan
    val excludedPlace = ready.usages.single { it.virtualFile == excluded.virtualFile }

    val withoutExcluded = inBackground { planWithout(listOf(excludedPlace)) } as ModPlan.AcceptedPlan

    assertEquals(listOf(kept.virtualFile, excluded.virtualFile).sortedBy { it.name }, ready.execution.affectedFiles.sortedBy { it.name })
    assertEquals(listOf(kept.virtualFile), withoutExcluded.execution.affectedFiles)
    assertEquals(listOf(kept.virtualFile), withoutExcluded.usages.map { it.virtualFile })
    assertEquals(1, log.count { it.startsWith("search") })
    assertEquals(listOf("edits a.txt to renamed.txt with 2", "edits a.txt to renamed.txt with 1"), log.filter { it.startsWith("edits") })
  }

  @Test
  fun testHeadlessRequestWithTheExcludedUsagesOptionPlansWithoutThem() {
    val file = myFixture.configureByText("a.txt", "a")
    val kept = myFixture.addFileToProject("kept.txt", "k")
    val excluded = myFixture.addFileToProject("excluded.txt", "e")
    install(usagesOf = { listOf(kept, excluded) })
    val excludedPlace = (plan(file) as ModPlan.AcceptedPlan).usages.single { it.virtualFile == excluded.virtualFile }
    val options = ModPlanOptionValues.EMPTY.with(
      ModPlanRefactoring.EXCLUDED_USAGES, runReadActionBlocking { ModPlanRefactoring.excludedUsagesOf(listOf(excludedPlace)) })

    val withoutExcluded = plan(file, options = options) as ModPlan.AcceptedPlan

    assertEquals(listOf(kept.virtualFile), withoutExcluded.execution.affectedFiles)
    assertEquals(listOf(kept.virtualFile), withoutExcluded.usages.map { it.virtualFile })
  }

  @Test
  fun testExclusionAfterAChangeOfPsiSearchesAgain() {
    val file = myFixture.configureByText("a.txt", "a")
    val usage = myFixture.addFileToProject("usage.txt", "u")
    install(usagesOf = { listOf(usage) })
    val ready = plan(file) as ModPlan.AcceptedPlan
    WriteCommandAction.runWriteCommandAction(myFixture.project) {
      PsiDocumentManager.getInstance(myFixture.project).getDocument(usage)!!.insertString(0, "more ")
      PsiDocumentManager.getInstance(myFixture.project).commitAllDocuments()
    }

    val plannedAgain = inBackground { planWithout(ready.usages) }

    assertInstanceOf(ModPlan.AcceptedPlan::class.java, plannedAgain)
    assertEquals(2, log.count { it.startsWith("search") })
  }

  @Test
  fun testTwoSubjectsThatFindOnePlaceGiveOnePlace() {
    val file = myFixture.configureByText("a.txt", "a")
    val other = myFixture.addFileToProject("b.txt", "b")
    val usage = myFixture.addFileToProject("usage.txt", "u")
    install(alsoRenamed = { listOf(other) }, usagesOf = { listOf(usage) })

    val ready = plan(file) as ModPlan.AcceptedPlan

    assertEquals(1, ready.usages.size)
    assertEquals(listOf("edits a.txt to renamed.txt with 1", "edits b.txt to renamed.txt2 with 0"), log.filter { it.startsWith("edits") })
  }

  @Test
  fun testTwoExclusionsInARowEditNeitherAndSearchOnce() {
    val file = myFixture.configureByText("a.txt", "a")
    val kept = myFixture.addFileToProject("kept.txt", "k")
    val first = myFixture.addFileToProject("first.txt", "f")
    val second = myFixture.addFileToProject("second.txt", "s")
    install(usagesOf = { listOf(kept, first, second) })
    val ready = plan(file) as ModPlan.AcceptedPlan

    val withoutBoth = inBackground {
      planWithout(ready.usages.filter { it.virtualFile == first.virtualFile })
      planWithout(ready.usages.filter { it.virtualFile != kept.virtualFile })
    } as ModPlan.AcceptedPlan

    assertEquals(listOf(kept.virtualFile), withoutBoth.execution.affectedFiles)
    assertEquals(listOf(kept.virtualFile), withoutBoth.usages.map { it.virtualFile })
    assertEquals(1, log.count { it.startsWith("search") })
    assertEquals(listOf("edits a.txt to renamed.txt with 3", "edits a.txt to renamed.txt with 2", "edits a.txt to renamed.txt with 1"),
                 log.filter { it.startsWith("edits") })
  }

  @Test
  fun testUsageWithoutPlaceIsEditedInEveryPlanAndIsNotAUsageOfThePlan() {
    val file = myFixture.configureByText("a.txt", "a")
    val shown = myFixture.addFileToProject("shown.txt", "s")
    val hidden = myFixture.addFileToProject("hidden.txt", "h")
    install(usagesOf = { listOf(shown) }, usagesWithoutPlaceOf = { listOf(hidden) })
    val ready = plan(file) as ModPlan.AcceptedPlan

    val withoutShown = inBackground { planWithout(ready.usages) } as ModPlan.AcceptedPlan

    assertEquals(listOf(shown.virtualFile), ready.usages.map { it.virtualFile })
    assertEquals(listOf(hidden.virtualFile, shown.virtualFile).sortedBy { it.name }, ready.execution.affectedFiles.sortedBy { it.name })
    assertThat(withoutShown.usages).isEmpty()
    assertEquals(listOf(hidden.virtualFile), withoutShown.execution.affectedFiles)
    assertEquals(listOf("edits a.txt to renamed.txt with 2", "edits a.txt to renamed.txt with 1"), log.filter { it.startsWith("edits") })
  }

  @Test
  fun testCollisionAndReferenceAtOnePlaceReachTheEditsAndAreExcludedTogether() {
    val file = myFixture.configureByText("a.txt", "a")
    val usage = myFixture.addFileToProject("usage.txt", "u")
    install(usagesOf = { listOf(usage) }, collisionsOf = { listOf(usage) })
    val ready = plan(file) as ModPlan.AcceptedPlan

    val withoutPlace = inBackground { planWithout(ready.usages) } as ModPlan.AcceptedPlan

    assertEquals(1, ready.usages.size)
    assertThat(withoutPlace.execution.affectedFiles).isEmpty()
    assertEquals(listOf("edits a.txt to renamed.txt with 2", "edits a.txt to renamed.txt with 0"), log.filter { it.startsWith("edits") })
  }

  @Test
  fun testExcludedPlaceOfTwoSubjectsGoesToNeither() {
    val file = myFixture.configureByText("a.txt", "a")
    val other = myFixture.addFileToProject("b.txt", "b")
    val usage = myFixture.addFileToProject("usage.txt", "u")
    install(alsoRenamed = { listOf(other) }, usagesOf = { listOf(usage) })
    val ready = plan(file) as ModPlan.AcceptedPlan

    val withoutPlace = inBackground { planWithout(ready.usages) } as ModPlan.AcceptedPlan

    assertThat(withoutPlace.usages).isEmpty()
    assertThat(withoutPlace.execution.affectedFiles).isEmpty()
    assertEquals(listOf("edits a.txt to renamed.txt with 1", "edits b.txt to renamed.txt2 with 0",
                        "edits a.txt to renamed.txt with 0", "edits b.txt to renamed.txt2 with 0"), log.filter { it.startsWith("edits") })
  }

  @Test
  fun testRefusalOfTheSecondSubjectRefusesThePlanAtIt() {
    val file = myFixture.configureByText("a.txt", "a")
    val other = myFixture.addFileToProject("b.txt", "b")
    install(alsoRenamed = { listOf(other) }, edits = { element, _ ->
      if (element == other) {
        ModPlanAnalysisResult.Refused(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED)
      }
      else {
        ModPlanAnalysisResult.Found(emptyList(), ModPlanConflicts.EMPTY)
      }
    })

    val refused = plan(file) as ModPlan.RefusedPlan

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, refused.reason)
    assertEquals(other.virtualFile, refused.location?.virtualFile)
  }

  /** The engine finds the owner of an element once, when the element joins the run, and the final step reads it. */
  @Test
  fun testElementWithNoOwnerThatThePreparationAddsIsNotSupportedBeforeTheSearch() {
    val file = myFixture.configureByText("a.txt", "a")
    val other = myFixture.addFileToProject("b.txt", "b")
    var ownerQuestionsOfOther = 0
    install(applicable = { element ->
      if (element == other) ownerQuestionsOfOther++
      element == file
    }, alsoRenamed = { if (it == file) listOf(other) else emptyList() })

    val refused = plan(file) as ModPlan.RefusedPlan

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_SUPPORTED, refused.reason)
    assertEquals(other.virtualFile, refused.location?.virtualFile)
    assertEquals(listOf("substitute a.txt readByProvider=false", "prepare a.txt to renamed.txt"), log)
    assertEquals(1, ownerQuestionsOfOther)
  }

  /**
   * The engine gives the owner to each provider. By default only the owner prepares, and the first provider that claims a subject owns it.
   */
  @Test
  fun testOnlyTheFirstProviderThatClaimsTheTargetPreparesIt() {
    val file = myFixture.configureByText("a.txt", "a")
    ExtensionTestUtil.maskExtensions(ModPlanRenameProvider.EP_NAME, listOf(ClaimingProvider("first"), ClaimingProvider("second")),
                                     disposable)

    plan(file)

    assertEquals(listOf("prepare first a.txt"), log)
  }

  @Test
  fun testEditsAreInTheOrderOfTheSubjects() {
    val file = myFixture.configureByText("a.txt", "a")
    val other = myFixture.addFileToProject("b.txt", "b")
    val usageOfFile = myFixture.addFileToProject("z.txt", "z")
    val usageOfOther = myFixture.addFileToProject("y.txt", "y")
    install(alsoRenamed = { if (it == file) listOf(other) else emptyList() },
            usagesOf = { if (it == file) listOf(usageOfFile) else listOf(usageOfOther) })

    val ready = plan(file) as ModPlan.AcceptedPlan

    assertEquals(listOf(usageOfFile.virtualFile, usageOfOther.virtualFile), ready.execution.affectedFiles)
  }

  @Test
  fun testTargetInAReadOnlyContainerIsRefusedBeforeTheSearch() {
    val archiveFile = myFixture.tempDirFixture.createFile("data.zip")
    val archive = runReadActionBlocking { PsiManager.getInstance(myFixture.project).findFile(archiveFile)!! }
    install()

    val refused = plan(archive) as ModPlan.RefusedPlan

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refused.reason)
    // A binary file has no text range, so the refusal has no location.
    assertNull(refused.location)
    assertThat(log).contains("substitute data.zip readByProvider=false")
    assertThat(log.filter { it.startsWith("prepare") || it.startsWith("search") }).isEmpty()
  }

  @Test
  fun testNameThatAnInputValidatorRefusesIsRefusedWithItsMessage() {
    val file = myFixture.configureByText("a.txt", "a")
    install()
    val validator = object : RenameInputValidatorEx {
      override fun getPattern(): ElementPattern<out PsiElement> = PlatformPatterns.psiFile()

      override fun isInputValid(newName: String, element: PsiElement, context: ProcessingContext): Boolean = true

      override fun getErrorMessage(newName: String, project: Project): String? = if (newName == "bad.txt") "bad name" else null
    }
    ExtensionTestUtil.maskExtensions(RenameInputValidator.EP_NAME, listOf(validator), disposable)

    val refused = plan(file, newName = "bad.txt") as ModPlan.RefusedPlan

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refused.reason)
    assertEquals("bad name", refused.message)
    assertThat(log.filter { it.startsWith("prepare") || it.startsWith("search") }).isEmpty()
  }

  @Test
  fun testRenameToTheCurrentNameIsAcceptedWithNoWriteAndSearchesNothing() {
    val file = myFixture.configureByText("a.txt", "a")
    val usage = myFixture.addFileToProject("usage.txt", "u")
    install(usagesOf = { listOf(usage) })
    installRenamerFactories(FakeRenamerFactory(file, null))

    val ready = plan(file, newName = "a.txt",
                     options = ModPlanRenameTestSupport.withEveryRenamer(ModPlanOptionValues.EMPTY)) as ModPlan.AcceptedPlan

    assertTrue(ready.execution.command.isEmpty)
    assertThat(ready.execution.affectedFiles).isEmpty()
    assertThat(ready.usages).isEmpty()
    assertThat(ready.conflicts.conflicts).isEmpty()
    assertEquals(listOf("substitute a.txt readByProvider=false"), log)
  }

  @Test
  fun testSubjectThatIsGoneWhenTheEditsRunIsNotApplicable() {
    val file = myFixture.configureByText("a.txt", "a")
    val gone = GoneElement(PsiManager.getInstance(myFixture.project))
    install(alsoRenamed = { if (it == file) listOf(gone) else emptyList() }, usagesOf = { element ->
      if (element == file) gone.isGone = true
      emptyList()
    })

    val refused = plan(file) as ModPlan.RefusedPlan

    assertEquals(ModPlanAnalysisResult.RefusedReason.NOT_APPLICABLE, refused.reason)
    assertThat(log).contains("search a.txt")
    assertThat(log.filter { it.startsWith("edits") }).isEmpty()
  }

  @Test
  fun testWriteEventsReportEveryRenamedElement() {
    val file = myFixture.configureByText("a.txt", "a")
    val other = myFixture.addFileToProject("b.txt", "b")
    install(alsoRenamed = { if (it == file) listOf(other) else emptyList() })
    val ready = plan(file) as ModPlan.AcceptedPlan

    val writeEvent = inBackground { ready.writeEvents.get() }

    val beforeData = writeEvent.beforeData!!
    assertEquals(file, beforeData.getUserData(RefactoringEventData.PSI_ELEMENT_KEY))
    assertEquals(mapOf(file to "renamed.txt", other to "renamed.txt2"), beforeData.getUserData(RefactoringEventData.RENAMES_KEY))
    assertEquals(listOf(file, other), writeEvent.elementChanges.map { it.before })
    assertTrue(writeEvent.elementChanges.all { it.kind == ModPlanRefactoring.ElementChange.Kind.RENAMED })
  }

  @Test
  fun testWriteEventsReportTheUsagesThatTheUserDidNotExclude() {
    val file = myFixture.configureByText("a.txt", "a")
    val keptUsage = myFixture.addFileToProject("kept.txt", "k")
    val excludedUsage = myFixture.addFileToProject("excluded.txt", "e")
    install(usagesOf = { if (it == file) listOf(keptUsage, excludedUsage) else emptyList() })
    val ready = plan(file) as ModPlan.AcceptedPlan
    val withoutExcluded = inBackground {
      planWithout(ready.usages.filter { it.virtualFile == excludedUsage.virtualFile })
    } as ModPlan.AcceptedPlan

    val usagesOfAllPlan = inBackground { ready.writeEvents.get() }.beforeData!!.getUserData(RefactoringEventData.USAGE_INFOS_KEY)!!
    val usagesOfPlanWithoutExcluded =
      inBackground { withoutExcluded.writeEvents.get() }.beforeData!!.getUserData(RefactoringEventData.USAGE_INFOS_KEY)!!

    assertThat(usagesOfAllPlan.map { it.virtualFile }).containsExactlyInAnyOrder(keptUsage.virtualFile, excludedUsage.virtualFile)
    assertTrue(usagesOfAllPlan.size == foundUsages.size && usagesOfAllPlan.all { reported -> foundUsages.any { it === reported } })
    assertEquals(listOf(keptUsage.virtualFile), usagesOfPlanWithoutExcluded.map { it.virtualFile })
  }

  @Test
  fun testTargetWithTwoRenamersIsSearchedOnceAndTheRenamersGetItsUsages() {
    val file = myFixture.configureByText("a.txt", "a")
    val usage = myFixture.addFileToProject("usage.txt", "u")
    install(usagesOf = { if (it == file) listOf(usage) else emptyList() })
    installRenamerFactories(FakeRenamerFactory(file, null), FakeRenamerFactory(file, null))

    val ready = plan(file, options = ModPlanRenameTestSupport.withEveryRenamer(ModPlanOptionValues.EMPTY)) as ModPlan.AcceptedPlan

    assertEquals(listOf("search a.txt"), log.filter { it.startsWith("search") })
    assertEquals(listOf("renamers a.txt with 1"), log.filter { it.startsWith("renamers") }.distinct())
    assertEquals(listOf("edits a.txt to renamed.txt with 1"), log.filter { it.startsWith("edits") })
    assertEquals(listOf(usage.virtualFile), ready.usages.map { it.virtualFile })
  }

  /**
   * As in the legacy rename, an element that a renamer adds does not make the final step search the target again. The added element is
   * searched once, before the final step, for its collisions.
   */
  @Test
  fun testElementThatARenamerAddsLeavesTheSearchOfTheTarget() {
    val file = myFixture.configureByText("a.txt", "a")
    val related = myFixture.addFileToProject("b.txt", "b")
    val usage = myFixture.addFileToProject("usage.txt", "u")
    install(usagesOf = { if (it == file) listOf(usage) else emptyList() })
    installRenamerFactories(FakeRenamerFactory(file, related))

    val ready = plan(file, options = ModPlanRenameTestSupport.withEveryRenamer(ModPlanOptionValues.EMPTY)) as ModPlan.AcceptedPlan

    assertEquals(listOf("search a.txt", "search b.txt"), log.filter { it.startsWith("search") })
    assertEquals(listOf("edits a.txt to renamed.txt with 1", "edits b.txt to related.txt with 0"), log.filter { it.startsWith("edits") })
    assertEquals(listOf(usage.virtualFile), ready.usages.map { it.virtualFile })
  }

  @Test
  fun testChangeOfPsiAfterTheSearchForTheRenamersSearchesAgainInTheFinalStep() {
    val file = myFixture.configureByText("a.txt", "a")
    val usage = myFixture.addFileToProject("usage.txt", "u")
    install(usagesOf = { listOf(usage) })
    installRenamerFactories(FakeRenamerFactory(file, null))
    val request = requestOf(file, options = ModPlanRenameTestSupport.withEveryRenamer(ModPlanOptionValues.EMPTY))
    val finalStep = inBackground {
      ModPlanTestUtil.runAnswering(request, ModPlanRenameRefactoring.getInstance()::chain) { _, currentValues -> currentValues }
    }
    assertEquals(listOf("search a.txt"), log.filter { it.startsWith("search") })
    WriteCommandAction.runWriteCommandAction(myFixture.project) {
      PsiDocumentManager.getInstance(myFixture.project).getDocument(usage)!!.insertString(0, "more ")
      PsiDocumentManager.getInstance(myFixture.project).commitAllDocuments()
    }

    val ready = inBackground { finalStep.run(request) } as ModPlan.AcceptedPlan

    assertEquals(listOf("search a.txt", "search a.txt"), log.filter { it.startsWith("search") })
    assertEquals(listOf(usage.virtualFile), ready.usages.map { it.virtualFile })
  }
}
