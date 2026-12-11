// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.propertyBased

import com.intellij.codeInsight.codeVision.CodeVisionHost
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.problems.MemberCollector
import com.intellij.codeInsight.daemon.problems.MemberUsageCollector
import com.intellij.codeInsight.daemon.problems.Problem
import com.intellij.codeInsight.daemon.problems.pass.ProjectProblemUtils
import com.intellij.codeInsight.javadoc.JavaDocUtil
import com.intellij.idea.IgnoreJUnit3
import com.intellij.java.syntax.parser.JavaKeywords
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.RecursionManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiField
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiIdentifier
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiKeyword
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiModifier
import com.intellij.psi.PsiModifierList
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceList
import com.intellij.psi.PsiStatement
import com.intellij.psi.PsiTypeElement
import com.intellij.psi.PsiTypes
import com.intellij.psi.impl.search.JavaOverridingMethodsSearcher
import com.intellij.psi.impl.source.resolve.JavaResolveUtil
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.PsiSearchHelper.SearchCostResult.TOO_MANY_OCCURRENCES
import com.intellij.psi.search.SearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiUtil
import com.intellij.testFramework.SkipSlowTestLocally
import com.intellij.testFramework.TestModeFlags
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.propertyBased.MadTestingUtil
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ArrayUtilRt
import com.siyeh.ig.psiutils.TypeUtils
import org.jetbrains.jetCheck.Generator
import org.jetbrains.jetCheck.ImperativeCommand
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.jetCheck.PropertyChecker
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import kotlin.math.absoluteValue

@SkipSlowTestLocally
@IgnoreJUnit3
@TestApplication
class ProjectProblemsViewPropertyTest {
  private val univocity = univocityProjectFixture()
  private val project: Project get() = univocity.get().project

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  @BeforeEach
  fun setUp() {
    TestModeFlags.set(ProjectProblemUtils.ourTestingProjectProblems, true, testRootDisposable)
  }

  @Test
  fun testStressAllFilesWithMemberNameReported() {
    TestModeFlags.set(CodeVisionHost.isCodeVisionTestKey, true, testRootDisposable)
    RecursionManager.disableMissedCacheAssertions(testRootDisposable)
    val filesGenerator = univocity.get().psiJavaFiles()
    runInEdtAndWait(writeIntent = false) {
      PropertyChecker.customized()
        .withIterationCount(30)
        .checkScenarios { ImperativeCommand { this.doTestAllFilesWithMemberNameReported(it, filesGenerator) } }
    }
  }

  private fun doTestAllFilesWithMemberNameReported(env: ImperativeCommand.Environment, filesGenerator: Generator<PsiJavaFile>) {
    val changedFiles = mutableMapOf<VirtualFile, Set<VirtualFile>>()

    MadTestingUtil.changeAndRevert(project) {
      val nFilesToChange = env.generateValue(Generator.integers(1, 3), "Files to change: %s")
      var i = 0
      while (i < nFilesToChange) {
        val fileToChange = runReadActionBlocking { env.generateValue(filesGenerator, null) }
        val relatedFiles = findRelatedFiles(fileToChange)
        if (relatedFiles.isEmpty()) continue

        val members = runReadActionBlocking { findMembers(fileToChange) }
        if (members.isEmpty()) continue

        val virtualFile = runReadActionBlocking { fileToChange.virtualFile }
        val editor = openEditor(virtualFile)
        rehighlight(fileToChange, editor)
        if (getFilesReportedByProblemSearch(editor).isNotEmpty()) continue

        env.logMessage("Selected file: ${virtualFile.name}")

        val actual = changeSelectedFile(env, members, fileToChange)
        if (actual == null) break

        changedFiles[virtualFile] = relatedFiles

        val expected = findFilesWithProblems(relatedFiles, members)
        assertThat(actual).containsAll(expected)

        i++
      }
    }

    // check that all problems disappeared after revert
    val psiManager = PsiManager.getInstance(project)
    for ((changedFile, relatedFiles) in changedFiles) {
      val psiFile = runReadActionBlocking { psiManager.findFile(changedFile) }!!
      val editor = openEditor(changedFile)
      rehighlight(psiFile, editor)
      val problems: Map<PsiMember, Set<Problem>> = ProjectProblemUtils.getReportedProblems(editor)
      if (problems.isNotEmpty()) {
        val relatedProblems = runReadActionBlocking { findRelatedProblems(problems, relatedFiles) }
        if (relatedProblems.isNotEmpty()) {
          fail("""
          Problems are still reported even after the fix.
          File: ${changedFile.name}, 
          ${relatedProblems.map { (member, memberProblems) -> extractMemberProblems(member, memberProblems) }}
          """.trimIndent())
        }
      }
    }
  }

  private data class ScopedMember(val psiMember: PsiMember, var scope: SearchScope)

  /**
   * @return set of files reported for the element after the change
   */
  private fun changeSelectedFile(env: ImperativeCommand.Environment,
                                 members: List<ScopedMember>,
                                 fileToChange: PsiJavaFile): Set<VirtualFile>? {
    val reportedFiles = mutableSetOf<VirtualFile>()
    val nChanges = env.generateValue(Generator.integers(1, 5), "Changes to make: %s")
    data class Change(val editor: Editor, val member: ScopedMember, val previousScope: SearchScope, val modification: Modification)

    repeat(nChanges) {
      val change = runInEdtAndGet {
        val editor = (FileEditorManager.getInstance(project).selectedEditor as TextEditor).editor
        val member = env.generateValue(Generator.sampledFrom(members), null)
        val psiMember = member.psiMember
        val previousScope = psiMember.useScope
        env.logMessage("Changing member: ${JavaDocUtil.getReferenceText(project, psiMember)}")
        val usages = findUsages(psiMember)
        if (usages.isNullOrEmpty()) {
          env.logMessage("Member has no usages (or too many). Skipping.")
          return@runInEdtAndGet null
        }
        env.logMessage("Found ${usages.size} usages of member and its parents")

        val modifications = Modification.getPossibleModifications(psiMember, env)
        if (modifications.isEmpty()) {
          env.logMessage("Don't know how to modify this member, skipping it.")
          return@runInEdtAndGet null
        }
        val modification = env.generateValue(Generator.sampledFrom(modifications), "Applying modification: %s")

        if (getMembersToSearch(member, modification, members) == null) {
          env.logMessage("Too costly to analyse change, skipping")
          return@runInEdtAndGet null
        }
        Change(editor, member, previousScope, modification)
      } ?: return@repeat

      rehighlight(fileToChange, change.editor)
      runInEdtAndWait { WriteCommandAction.runWriteCommandAction(project) { change.modification.apply(project) } }
      env.logMessage("Modification applied")
      rehighlight(fileToChange, change.editor)

      val currentScope = runReadActionBlocking {
        val psiMember = change.member.psiMember
        if (!isCheapToSearch(psiMember)) null else psiMember.useScope
      }
      if (currentScope == null) {
        env.logMessage("Too costly to analyze element after change, skipping all iteration")
        return null
      }
      reportedFiles.addAll(getFilesReportedByProblemSearch(change.editor))
      change.member.scope = change.previousScope.union(currentScope)
    }
    return reportedFiles
  }

  private fun getMembersToSearch(member: ScopedMember, modification: Modification, members: List<ScopedMember>): List<ScopedMember>? {
    if (!modification.searchAllMembers()) return listOf(member)
    if (members.any { !isCheapToSearch(it.psiMember) }) return null
    return members
  }

  private fun rehighlight(psiFile: PsiFile, editor: Editor): List<HighlightInfo> {
    runInEdtAndWait { PsiDocumentManager.getInstance(project).commitAllDocuments() }
    return CodeInsightTestFixtureImpl.instantiateAndRun(psiFile, editor, ArrayUtilRt.EMPTY_INT_ARRAY, true)
  }

  private fun openEditor(virtualFile: VirtualFile): Editor = runInEdtAndGet {
    FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, virtualFile), true)!!
  }

  private fun findRelatedFiles(psiFile: PsiFile): Set<VirtualFile> {
    val candidates = runReadActionBlocking {
      if (psiFile !is PsiClassOwner) return@runReadActionBlocking emptySet<VirtualFile>()
      val targetFile = psiFile.virtualFile
      psiFile.classes.asSequence()
        .flatMap { ReferencesSearch.search(it).findAll().asSequence() }
        .map { it.element }
        .filter { !JavaResolveUtil.isInJavaDoc(it) }
        .mapNotNull { it.containingFile?.virtualFile }
        .filter { it != targetFile }
        .toSet()
    }
    val psiManager = PsiManager.getInstance(project)
    return candidates.filterTo(mutableSetOf()) { candidate ->
      val relatedFile = runReadActionBlocking { psiManager.findFile(candidate) }
      relatedFile != null && !hasErrors(relatedFile)
    }
  }

  private fun findMembers(psiFile: PsiClassOwner): List<ScopedMember> {
    return MemberCollector.collectMembers(psiFile) { member ->
      if (member is PsiMethod && member.isConstructor) return@collectMembers false
      val modifiers = member.modifierList ?: return@collectMembers true
      return@collectMembers !modifiers.hasExplicitModifier(PsiModifier.PRIVATE)
    }.map { ScopedMember(it, it.useScope) }
  }

  private fun findUsages(target: PsiMember): List<PsiElement>? {
    if (!isCheapToSearch(target)) return null
    val members = PsiTreeUtil.collectParents(target, PsiMember::class.java, true) { false }
    val usages = mutableListOf<PsiElement>()
    for (member in members) {
      val name = member.name ?: return null
      val scope = member.useScope as? GlobalSearchScope ?: return null
      val usageExtractor: (PsiFile, Int) -> PsiElement? = lambda@{ psiFile, index ->
        val identifier = psiFile.findElementAt(index) as? PsiIdentifier ?: return@lambda null
        return@lambda when (val parent = identifier.parent) {
          is PsiReference -> if (parent.isReferenceTo(member)) parent else null
          is PsiMethod -> if (isOverride(parent, member)) parent else null
          else -> null
        }
      }
      val memberUsages = MemberUsageCollector.collect(name, member.containingFile, scope, usageExtractor) ?: return null
      usages.addAll(memberUsages)
    }
    return usages
  }

  private fun isCheapToSearch(member: PsiMember): Boolean {
    val name = member.name ?: return false
    val module = ModuleUtilCore.findModuleForPsiElement(member) ?: return false
    val scope = GlobalSearchScope.moduleScope(module)
    val memberFile = member.containingFile
    return PsiSearchHelper.getInstance(project).isCheapEnoughToSearch(name, scope, memberFile) != TOO_MANY_OCCURRENCES
  }

  private fun isOverride(possibleOverride: PsiMethod, target: PsiMember): Boolean {
    val targetMethod = target as? PsiMethod ?: return false
    val overrideClass = possibleOverride.containingClass ?: return false
    val targetClass = targetMethod.containingClass ?: return false
    if (!overrideClass.isInheritor(targetClass, true)) return false
    return possibleOverride == JavaOverridingMethodsSearcher.findOverridingMethod(overrideClass, target, targetClass)
  }

  private fun findFilesWithProblems(relatedFiles: Set<VirtualFile>, members: List<ScopedMember>): Set<VirtualFile> {
    val psiManager = PsiManager.getInstance(project)
    val filesWithErrors = mutableSetOf<VirtualFile>()
    for (file in relatedFiles) {
      val psiFile = runReadActionBlocking { psiManager.findFile(file) } ?: continue
      if (hasErrors(psiFile, members)) filesWithErrors.add(file)
    }
    return filesWithErrors
  }

  private fun hasErrors(psiFile: PsiFile, members: List<ScopedMember>? = null): Boolean {
    val virtualFile = runReadActionBlocking { psiFile.virtualFile }
    val infos = rehighlight(psiFile, openEditor(virtualFile))
    return runReadActionBlocking {
      infos.any { info ->
        if (info.severity != HighlightSeverity.ERROR) return@any false
        if (members == null) return@any true
        val startElement = psiFile.findElementAt(info.actualStartOffset) ?: return@any false
        val endElement = psiFile.findElementAt(info.actualEndOffset - 1) ?: return@any false
        val reported = PsiTreeUtil.findCommonParent(startElement, endElement) ?: return@any false
        if (JavaResolveUtil.isInJavaDoc(reported)) return@any false
        val context = PsiTreeUtil.getNonStrictParentOfType(reported,
                                                           PsiStatement::class.java, PsiClass::class.java,
                                                           PsiMethod::class.java, PsiField::class.java,
                                                           PsiReferenceList::class.java) ?: return@any false
        PsiTreeUtil.collectElements(context, { true })
          .any { el -> el is PsiReference && members.any { m -> el.isReferenceTo(m.psiMember) && inScope(el.containingFile, m.scope) } }
      }
    }
  }

  private fun inScope(psiFile: PsiFile, scope: SearchScope): Boolean = scope.contains(psiFile.virtualFile)

  private fun findRelatedProblems(problems: Map<PsiMember, Set<Problem>>, relatedFiles: Set<VirtualFile>): Map<PsiMember, Set<Problem>> {
    val relatedProblems = mutableMapOf<PsiMember, Set<Problem>>()
    for ((member, memberProblems) in problems) {
      val memberRelatedProblems = mutableSetOf<Problem>()
      for (memberProblem in memberProblems) {
        val problemFile = memberProblem.reportedElement.containingFile
        if (problemFile.virtualFile in relatedFiles) memberRelatedProblems.add(memberProblem)
      }
      if (memberRelatedProblems.isNotEmpty()) relatedProblems[member] = memberRelatedProblems
    }
    return relatedProblems
  }

  private fun extractMemberProblems(member: PsiMember, memberProblems: Set<Problem>): String {
    data class ProblemData(val fileName: String, val offset: Int, val reportedElement: String,
                           val context: String?, val fileErrors: List<HighlightInfo>)

    fun getProblemData(problem: Problem): ProblemData {
      val (psiFile, data, editor) = runInEdtAndGet {
        val reportedElement = problem.reportedElement
        val psiFile = reportedElement.containingFile
        val editor = (FileEditorManager.getInstance(project).openFile(psiFile.virtualFile, true)[0] as TextEditor).editor
        val data = ProblemData(psiFile.name, reportedElement.textOffset, reportedElement.text, problem.context.text, emptyList())
        Triple(psiFile, data, editor)
      }
      val fileErrors = rehighlight(psiFile, editor).filter { it.severity == HighlightSeverity.ERROR }
      return data.copy(fileErrors = fileErrors)
    }

    val memberText = runReadActionBlocking { JavaDocUtil.getReferenceText(member.project, member) }
    return "Member: $memberText, Problems: ${memberProblems.map { getProblemData(it) }}\n"
  }

  private fun getFilesReportedByProblemSearch(editor: Editor): Set<VirtualFile> = runReadActionBlocking {
    ProjectProblemUtils.getReportedProblems(editor).asSequence()
      .flatMap { it.value.asSequence() }
      .map { it.reportedElement.containingFile }
      .mapTo(mutableSetOf()) { it.virtualFile }
  }

  private sealed class Modification(protected val member: PsiMember, env: ImperativeCommand.Environment) {

    abstract fun apply(project: Project)

    abstract override fun toString(): String

    open fun searchAllMembers(): Boolean = false

    companion object {

      val classModifications = arrayOf(::ChangeName, ::ExplicitModifierModification, ::ChangeExtendsList, ::MakeClassInterface)

      val methodModifications = arrayOf(::ChangeName, ::ExplicitModifierModification, ::ChangeType, ::AddParam)

      val fieldModifications = arrayOf(::ChangeName, ::ExplicitModifierModification, ::ChangeType)

      fun getPossibleModifications(member: PsiMember, env: ImperativeCommand.Environment) = when (member) {
        is PsiClass -> classModifications.map { it(member, env) }
        is PsiMethod -> methodModifications.map { it(member, env) }
        is PsiField -> if (member is PsiEnumConstant) emptyList() else fieldModifications.map { it(member, env) }
        else -> emptyList()
      }

      private fun String.absHash(): Int {
        val hash = hashCode()
        return if (hash == Int.MIN_VALUE) Int.MAX_VALUE else hash.absoluteValue
      }
    }

    private class ChangeName(member: PsiMember, env: ImperativeCommand.Environment) : Modification(member, env) {

      private val newName: String

      init {
        val namedMember = member as PsiNameIdentifierOwner
        val identifier = namedMember.nameIdentifier!!
        val oldName = identifier.text
        newName = oldName + oldName.absHash()
      }

      override fun apply(project: Project) {
        val factory = JavaPsiFacade.getElementFactory(project)
        (member as PsiNameIdentifierOwner).nameIdentifier!!.replace(factory.createIdentifier(newName))
      }

      override fun toString(): String = "ChangeName: new name is '$newName'"
    }

    private class ExplicitModifierModification(member: PsiMember, env: ImperativeCommand.Environment) : Modification(member, env) {

      private val modifier: String = env.generateValue(Generator.sampledFrom(*MODIFIERS), null)

      override fun apply(project: Project) {
        val modifiers = member.modifierList ?: return
        val hasModifier = modifiers.hasExplicitModifier(modifier)
        if (!hasModifier && isAccessModifier(modifier)) {
          val curAccessModifier = getAccessModifier(modifiers)
          if (curAccessModifier != null) modifiers.setModifierProperty(curAccessModifier, false)
        }
        modifiers.setModifierProperty(modifier, !hasModifier)
      }

      companion object {
        private val MODIFIERS = arrayOf(PsiModifier.PUBLIC, PsiModifier.PROTECTED,
                                        PsiModifier.PRIVATE, PsiModifier.STATIC,
                                        PsiModifier.ABSTRACT, PsiModifier.FINAL)
        private val ACCESS_MODIFIERS = arrayOf(PsiModifier.PRIVATE, PsiModifier.PUBLIC, PsiModifier.PROTECTED)

        private fun isAccessModifier(modifier: String) = modifier in ACCESS_MODIFIERS

        private fun getAccessModifier(modifiers: PsiModifierList): String? =
          sequenceOf(*ACCESS_MODIFIERS).firstOrNull { modifiers.hasExplicitModifier(it) }
      }

      override fun toString(): String = "ExplicitModifierModification: tweaking modifier '$modifier'"
    }

    private class ChangeType(member: PsiMember, env: ImperativeCommand.Environment) : Modification(member, env) {

      private val typeElement = env.generateValue(Generator.sampledFrom(findTypeElements(member)), null)
      private val newType = if (typeElement.type == PsiTypes.intType()) TypeUtils.getStringType(typeElement) else PsiTypes.intType()

      override fun apply(project: Project) {
        val factory = JavaPsiFacade.getElementFactory(project)
        typeElement.replace(factory.createTypeElement(newType))
      }

      private fun findTypeElements(member: PsiMember): List<PsiTypeElement> {
        val elements: Collection<PsiTypeElement> = PsiTreeUtil.findChildrenOfAnyType(member, false, PsiTypeElement::class.java)
        return elements.toMutableList()
      }

      override fun toString(): String =
        "ChangeType: '${typeElement.type.canonicalText}' is changed to '${newType.canonicalText}'"
    }

    private class AddParam(method: PsiMethod, env: ImperativeCommand.Environment) : Modification(method, env) {

      val paramName: String

      init {
        val methodName = method.name
        paramName = methodName + methodName.absHash()
      }

      override fun apply(project: Project) {
        val factory = JavaPsiFacade.getElementFactory(project)
        val param = factory.createParameter(paramName, PsiTypes.intType())
        (member as PsiMethod).parameterList.add(param)
      }

      override fun toString(): String = "AddParam: param '$paramName' added"
    }

    private class ChangeExtendsList(psiClass: PsiClass, env: ImperativeCommand.Environment) : Modification(psiClass, env) {

      private val parentRef: PsiElement?

      init {
        val refs = psiClass.extendsList?.referenceElements
        parentRef = if (refs == null || refs.size != 1) null else refs[0].element
      }

      override fun apply(project: Project) {
        if (parentRef == null) return
        val factory = JavaPsiFacade.getElementFactory(project)
        parentRef.replace(factory.createTypeElement(TypeUtils.getObjectType(parentRef)))
      }

      override fun searchAllMembers() = true

      override fun toString(): String =
        if (parentRef != null) "ChangeExtendsList: change '${parentRef.text}' to 'java.lang.Object'"
        else "ChangeExtendsList: class doesn't extend anything, do nothing"
    }

    private class MakeClassInterface(psiClass: PsiClass, env: ImperativeCommand.Environment) : Modification(psiClass, env) {
      override fun apply(project: Project) {
        val psiClass = member as PsiClass
        if (psiClass.isEnum || psiClass.isInterface || psiClass.isAnnotationType) return
        val classKeyword = PsiTreeUtil.getPrevSiblingOfType(psiClass.nameIdentifier!!, PsiKeyword::class.java) ?: return
        val factory = JavaPsiFacade.getElementFactory(project)
        val newTypeKeyword = factory.createKeyword(JavaKeywords.INTERFACE)
        PsiUtil.setModifierProperty(psiClass, PsiModifier.ABSTRACT, false)
        PsiUtil.setModifierProperty(psiClass, PsiModifier.FINAL, false)
        classKeyword.replace(newTypeKeyword)
      }

      override fun searchAllMembers() = true

      override fun toString(): String = "MakeClassInterface: type changed to 'interface'"
    }
  }
}