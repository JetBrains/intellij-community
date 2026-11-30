// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInsight.controlflow.ControlFlowUtil
import com.intellij.codeInsight.controlflow.Instruction
import com.intellij.codeInspection.LocalInspectionToolSession
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ProblemsHolder
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementVisitor
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import com.intellij.psi.util.QualifiedName
import com.intellij.psi.util.isAncestor
import com.intellij.psi.util.parentOfType
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.PythonRuntimeService
import com.jetbrains.python.codeInsight.PyCodeInsightSettings
import com.jetbrains.python.codeInsight.controlflow.ControlFlowCache
import com.jetbrains.python.codeInsight.controlflow.Reachability
import com.jetbrains.python.codeInsight.controlflow.ReadWriteInstruction
import com.jetbrains.python.codeInsight.controlflow.getReachabilityForInspection
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil
import com.jetbrains.python.codeInsight.imports.OptimizeImportsQuickFix
import com.jetbrains.python.inspections.PyInspectionVisitor.Companion.getContext
import com.jetbrains.python.inspections.quickfix.PyRemoveLazyKeywordQuickFix
import com.jetbrains.python.psi.PsiReferenceEx
import com.jetbrains.python.psi.PyElement
import com.jetbrains.python.psi.PyExceptPart
import com.jetbrains.python.psi.PyExpressionCodeFragment
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFromImportStatement
import com.jetbrains.python.psi.PyIfStatement
import com.jetbrains.python.psi.PyImportElement
import com.jetbrains.python.psi.PyImportStatement
import com.jetbrains.python.psi.PyImportStatementBase
import com.jetbrains.python.psi.PyImportedNameDefiner
import com.jetbrains.python.psi.PyRecursiveElementVisitor
import com.jetbrains.python.psi.PyReferenceOwner
import com.jetbrains.python.psi.PyStarImportElement
import com.jetbrains.python.psi.PyTryExceptStatement
import com.jetbrains.python.psi.PyTryPart
import com.jetbrains.python.psi.PyUtil
import com.jetbrains.python.psi.impl.PyBuiltinCache
import com.jetbrains.python.psi.impl.PyPsiUtils
import com.jetbrains.python.psi.resolve.ImportedResolveResult
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.resolve.QualifiedNameFinder
import com.jetbrains.python.psi.types.TypeEvalContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls


@ApiStatus.Internal
class PyUnusedImportsInspection : PyInspection() {
  override fun buildVisitor(holder: ProblemsHolder, isOnTheFly: Boolean, session: LocalInspectionToolSession): PsiElementVisitor {
    val visitor = Visitor(holder = holder,
                          myInspection = this,
                          typeEvalContext = getContext(session))
    session.putUserData(KEY, visitor)
    return visitor
  }

  override fun inspectionFinished(session: LocalInspectionToolSession, holder: ProblemsHolder) {
    val visitor = session.getUserData(KEY)!!
    ReadAction.run<RuntimeException> {
      if (PyCodeInsightSettings.getInstance().HIGHLIGHT_UNUSED_IMPORTS) {
        visitor.highlightUnusedImports()
      }
      visitor.highlightImportsInsideGuards()
    }
    session.putUserData(KEY, null)
  }

  class Visitor(
    holder: ProblemsHolder?,
    private val myInspection: PyInspection,
    typeEvalContext: TypeEvalContext,
  ) : PyInspectionVisitor(holder, typeEvalContext) {

    private val myAllImports = mutableSetOf<PyImportedNameDefiner>()
    private val myImportsInsideGuard = mutableSetOf<PyImportedNameDefiner>()
    private val myUsedImports = mutableSetOf<PyImportedNameDefiner>()
    private val myUnresolvedImports = mutableSetOf<PyImportedNameDefiner>()

    override fun visitPyImportElement(node: PyImportElement) {
      super.visitPyImportElement(node)
      val fromImport = node.parentOfType<PyFromImportStatement>()
      if (fromImport == null || !fromImport.isFromFuture()) {
        myAllImports.add(node)
      }
    }

    override fun visitPyStarImportElement(node: PyStarImportElement) {
      super.visitPyStarImportElement(node)
      myAllImports.add(node)
    }

    override fun visitComment(comment: PsiComment) {
      super.visitComment(comment)
      if (comment is PsiLanguageInjectionHost) {
        processInjection(comment as PsiLanguageInjectionHost)
      }
    }

    override fun visitPyElement(node: PyElement) {
      super.visitPyElement(node)
      if (node is PsiLanguageInjectionHost) {
        processInjection(node)
      }
      if (node is PyReferenceOwner) {
        val resolveContext = PyResolveContext.defaultContext(myTypeEvalContext)
        processReference(node, node.getReference(resolveContext))
      }
      else {
        for (reference in node.getReferences()) {
          processReference(node, reference)
        }
      }
    }

    private fun processReference(node: PyElement, reference: PsiReference?) {
      if (reference == null || reference.isSoft()) {
        return
      }
      val guard = getImportErrorGuard(node)
      if (guard != null) {
        processReferenceInImportGuard(node, guard)
        return
      }
      var target: PsiElement? = null
      val unresolved: Boolean
      if (reference is PsiPolyVariantReference) {
        val resolveResults = reference.multiResolve(false)
        unresolved = (resolveResults.size == 0)
        for (resolveResult in resolveResults) {
          if (target == null && resolveResult.isValidResult()) {
            target = resolveResult.getElement()
          }
          if (resolveResult is ImportedResolveResult) {
            val definer = resolveResult.definer
            if (definer != null) {
              myUsedImports.add(definer)
            }
          }
        }
      }
      else {
        target = reference.resolve()
        unresolved = (target == null)
      }
      if (unresolved) {
        val ignoreUnresolved = ignoreUnresolved(node, reference) ||
                               node.getReachabilityForInspection(myTypeEvalContext) != Reachability.REACHABLE
        if (!ignoreUnresolved) {
          val severity = if (reference is PsiReferenceEx)
            reference.getUnresolvedHighlightSeverity(myTypeEvalContext)
          else
            HighlightSeverity.ERROR
          if (severity == null) return
        }
        // don't highlight unresolved imports as unused
        val importElement = node.getParent() as? PyImportElement
        if (importElement != null) {
          myUnresolvedImports.add(importElement)
        }
      }
    }

    private fun ignoreUnresolved(node: PyElement, reference: PsiReference): Boolean =
      PyInspectionExtension.EP_NAME.findFirstSafe { it.ignoreUnresolvedReference(node, reference, myTypeEvalContext) } != null

    private fun processReferenceInImportGuard(node: PyElement, guard: PyExceptPart) {
      val importElement = node.parentOfType<PyImportElement>()
      if (importElement == null) return
      val visibleName = importElement.getVisibleName()
      val owner = ScopeUtil.getScopeOwner(importElement)
      if (visibleName == null || owner == null) return
      val allWrites = ScopeUtil.getElementsOfAccessType(visibleName, owner, ReadWriteInstruction.ACCESS.WRITE)
      val hasWriteInsideGuard = allWrites.any { guard.isAncestor(it) }
      if (!hasWriteInsideGuard && !shouldSkipMissingWriteInsideGuard(guard, visibleName)) {
        myImportsInsideGuard.add(importElement)
      }
    }

    private fun shouldSkipMissingWriteInsideGuard(guard: PyExceptPart, name: String): Boolean {
      return isDefinedInParentScope(name, guard) || PyBuiltinCache.getInstance(guard).getByName(name) != null ||
             controlFlowAlwaysTerminatesInsideGuard(guard)
    }

    private fun isDefinedInParentScope(name: String, anchor: PsiElement): Boolean {
      return ScopeUtil.getDeclarationScopeOwner(ScopeUtil.getScopeOwner(anchor), name) != null
    }

    private fun controlFlowAlwaysTerminatesInsideGuard(guard: PyExceptPart): Boolean {
      val owner = ScopeUtil.getScopeOwner(guard)
      if (owner == null) return false
      val flow = ControlFlowCache.getControlFlow(owner)
      val instructions = flow.getInstructions()
      val start = ControlFlowUtil.findInstructionNumberByElement(instructions, guard.exceptClass)
      if (start <= 0) return false
      var canEscapeGuard = false
      // TODO can we replace that with return ControlFlowUtil.process?
      ControlFlowUtil.process(instructions, start) { instruction: Instruction ->
        val e = instruction.getElement()
        if (e != null && !guard.isAncestor(e, true)) {
          canEscapeGuard = true
          return@process false
        }
        return@process true
      }
      return !canEscapeGuard
    }

    private fun getImportErrorGuard(node: PyElement): PyExceptPart? {
      return node.parentOfType<PyImportStatementBase>()
        ?.parentOfType<PyTryPart>()
        ?.parentOfType<PyTryExceptStatement>()
        ?.exceptParts
        ?.firstOrNull { "ImportError" == it.exceptClass?.getName() }
    }

    private fun processInjection(node: PsiLanguageInjectionHost?) {
      if (node == null) return
      val files = InjectedLanguageManager.getInstance(node.getProject()).getInjectedPsiFiles(node)
      if (files != null) {
        for (pair in files) {
          object : PyRecursiveElementVisitor() {
            override fun visitPyElement(element: PyElement) {
              super.visitPyElement(element)
              if (element is PyReferenceOwner) {
                val resolveContext = PyResolveContext.defaultContext(myTypeEvalContext)
                val reference = element.getReference(resolveContext)
                markTargetImportsAsUsed(reference)
              }
            }
          }.visitElement(pair.getFirst()!!)
        }
      }
    }

    private fun markTargetImportsAsUsed(reference: PsiPolyVariantReference) {
      val resolveResults = reference.multiResolve(false)
      for (resolveResult in resolveResults) {
        if (resolveResult is ImportedResolveResult) {
          val definer = resolveResult.definer
          if (definer != null) {
            myUsedImports.add(definer)
          }
        }
      }
    }

    fun highlightUnusedImports() {
      val unused: List<PsiElement> = collectUnusedImportElements()
      for (element in unused) {
        if (PyInspectionExtension.EP_NAME.findFirstSafe { it.ignoreUnused(element, myTypeEvalContext) } != null) {
          continue
        }
        if (element.getReachabilityForInspection(myTypeEvalContext) != Reachability.REACHABLE) {
          continue
        }
        if (element.getTextLength() > 0) {
          val fix = LocalQuickFix.from(OptimizeImportsQuickFix())!!
          if (shouldWarnAboutUnusedLazyImport(element)) {
            registerProblem(element, PyPsiBundle.problemMessage("INSP.unused.imports.unused.lazy.import"),
                            ProblemHighlightType.GENERIC_ERROR_OR_WARNING, fix, PyRemoveLazyKeywordQuickFix())
          }
          else {
            registerProblem(element, PyPsiBundle.problemMessage("INSP.unused.imports.unused.import.statement"),
                            ProblemHighlightType.LIKE_UNUSED_SYMBOL, fix)
          }
        }
      }
    }

    private fun shouldWarnAboutUnusedLazyImport(element: PsiElement): Boolean {
      val statement = element as? PyImportStatementBase ?: element.parentOfType<PyImportStatementBase>() ?: return false
      if (!statement.isLazy || !supportsLazyImports(statement)) return false
      // An unused name of `lazy from m import x, y` still runs `m` when `y` is read.
      if (element != statement && statement !is PyImportStatement) return false
      val file = statement.containingFile as? PyFile ?: return false
      val analysis = PyLazyImports.of(file, myTypeEvalContext)
      val elements = if (element is PyImportElement) listOf(element) else statement.importElements.asList()
      // A module that is already loaded runs anyway, and `lazy from` binds it eagerly.
      return elements.none { analysis.hasPriorEagerImport(it) }
    }

    fun highlightImportsInsideGuards() {
      for (definer in myImportsInsideGuard.intersect(myUsedImports)) {
        if (definer !is PyImportElement) {
          continue
        }
        val asElement = definer.asNameElement
        val toHighlight: PyElement? = asElement ?: definer.importReferenceExpression
        registerProblem(toHighlight,
                        PyPsiBundle.problemMessage("INSP.unused.imports.try.except.import.error", definer.getVisibleName()),
                        ProblemHighlightType.LIKE_UNKNOWN_SYMBOL)
      }
    }

    fun collectUnusedImportElements(): List<PsiElement> {
      if (myAllImports.isEmpty()) {
        return emptyList()
      }
      // PY-1315 Unused imports inspection shouldn't work in python REPL console
      val first: PyImportedNameDefiner = myAllImports.first()
      if (first.getContainingFile() is PyExpressionCodeFragment || PythonRuntimeService.getInstance().isInPydevConsole(first)) {
        return emptyList()
      }
      val result: MutableList<PsiElement> = ArrayList()

      val unusedImports: MutableSet<PyImportedNameDefiner> = HashSet(myAllImports)
      unusedImports.removeAll(myUsedImports)
      // TODO revise that
      unusedImports.removeAll(myUnresolvedImports)

      // Remove those unsed, that are reported to be skipped by extension points
      val unusedImportToSkip: MutableSet<PyImportedNameDefiner?> = HashSet()
      for (unusedImport in unusedImports) {
        if (PyInspectionExtension.EP_NAME.findFirstSafe { it.ignoreUnusedImports(unusedImport) } != null) {
          unusedImportToSkip.add(unusedImport)
        }
      }

      unusedImports.removeAll(unusedImportToSkip)

      val usedImportNames: MutableSet<String?> = HashSet()
      for (usedImport in myUsedImports) {
        for (e in usedImport.iterateNames()) {
          usedImportNames.add(e.getName())
        }
      }

      val unusedStatements: MutableSet<PyImportStatementBase?> = HashSet()
      var packageQName: QualifiedName? = null
      var dunderAll: List<String>? = null

      // TODO: Use strategies instead of pack of "continue"
      iterUnused@ for (unusedImport in unusedImports) {
        if (packageQName == null) {
          val file = unusedImport.getContainingFile()
          if (file is PyFile) {
            dunderAll = file.dunderAllOnAllLevels
          }
          if (file != null && PyUtil.isPackage(file)) {
            packageQName = QualifiedNameFinder.findShortestImportableQName(file)
          }
        }
        val importStatement = unusedImport.parentOfType<PyImportStatementBase>()
        if (importStatement != null && importStatement !in unusedStatements && unusedImport !in myUsedImports) {
          if (myInspection.isSuppressedFor(importStatement)) {
            continue
          }
          // don't remove as unused imports in try/except statements
          if (importStatement.parentOfType<PyTryExceptStatement>() != null) {
            continue
          }
          // Don't report conditional imports as unused
          if (unusedImport.parentOfType<PyIfStatement>() != null) {
            if (unusedImport.iterateNames().any { it.name in usedImportNames }) {
              continue
            }
          }
          val importedElement: PsiFileSystemItem?
          if (unusedImport is PyImportElement) {
            val element = unusedImport.resolve()
            if (element == null) {
              if (unusedImport.getImportedQName() != null) {
                //Mark import as unused even if it can't be resolved
                if (areAllImportsUnused(importStatement, unusedImports)) {
                  result.add(importStatement)
                }
                else {
                  result.add(unusedImport)
                }
              }
              continue
            }
            if (dunderAll != null && unusedImport.getVisibleName() in dunderAll) {
              continue
            }
            importedElement = element.getContainingFile()
          }
          else {
            assert(importStatement is PyFromImportStatement)
            importedElement = (importStatement as PyFromImportStatement).resolveImportSource()
            if (importedElement == null) {
              continue
            }
          }
          if (packageQName != null && importedElement != null) {
            val importedQName = QualifiedNameFinder.findShortestImportableQName(importedElement)
            if (importedQName != null && importedQName.matchesPrefix(packageQName)) {
              continue
            }
          }
          if (unusedImport is PyStarImportElement || areAllImportsUnused(importStatement, unusedImports)) {
            unusedStatements.add(importStatement)
            result.add(importStatement)
          }
          else {
            result.add(unusedImport)
          }
        }
      }
      return result
    }

    private fun areAllImportsUnused(importStatement: PyImportStatementBase, unusedImports: Set<PyImportedNameDefiner>): Boolean {
      return importStatement.getImportElements().all { it in unusedImports }
    }

    fun optimizeImports() {
      val elementsToDelete: List<PsiElement> = collectUnusedImportElements()
      for (element in elementsToDelete) {
        PyPsiUtils.assertValid(element)
        element.delete()
      }
    }
  }

  override fun getAlternativeID(): @NonNls String? {
    return "PyUnresolvedReferences"
  }

}

private val KEY: Key<PyUnusedImportsInspection.Visitor> = Key.create<PyUnusedImportsInspection.Visitor>("PyUnusedImportsInspection.Visitor")