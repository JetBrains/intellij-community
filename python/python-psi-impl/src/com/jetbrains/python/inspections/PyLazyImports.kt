// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInsight.controlflow.Instruction
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.util.QualifiedName
import com.intellij.psi.util.parentOfType
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.codeInsight.controlflow.CallInstruction
import com.jetbrains.python.codeInsight.controlflow.ControlFlowCache
import com.jetbrains.python.codeInsight.controlflow.PyRaiseInstruction
import com.jetbrains.python.codeInsight.controlflow.PyUnreachableInstruction
import com.jetbrains.python.codeInsight.controlflow.Reachability
import com.jetbrains.python.codeInsight.controlflow.ReadWriteInstruction
import com.jetbrains.python.codeInsight.controlflow.ScopeOwner
import com.jetbrains.python.codeInsight.controlflow.getReachabilityForInspection
import com.jetbrains.python.codeInsight.dataflow.scope.ScopeUtil
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.PyAnnotation
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFromImportStatement
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyImportElement
import com.jetbrains.python.psi.PyImportStatement
import com.jetbrains.python.psi.PyImportStatementBase
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PyStatement
import com.jetbrains.python.psi.PyStatementListContainer
import com.jetbrains.python.psi.PyStatementPart
import com.jetbrains.python.psi.PyTryExceptStatement
import com.jetbrains.python.psi.PyTryPart
import com.jetbrains.python.psi.PyTupleExpression
import com.jetbrains.python.psi.impl.PyPsiUtils
import com.jetbrains.python.psi.resolve.QualifiedNameFinder
import com.jetbrains.python.psi.types.TaintTrackingCache
import com.jetbrains.python.psi.types.TypeEvalContext
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

internal val PyImportStatementBase.lazyKeyword: PsiElement?
  get() = node.findChildByType(PyTokenTypes.LAZY_KEYWORD)?.psi

internal fun supportsLazyImports(element: PsiElement): Boolean =
  LanguageLevel.forElement(element).isAtLeast(LanguageLevel.PYTHON315)

/**
 * Answers on the control flow of [file] what its import does to its `lazy` imports (PEP 810)
 */
internal class PyLazyImports private constructor(private val file: PyFile, private val context: TypeEvalContext) {
  companion object {
    private val LAZY_IMPORTS_CACHE_KEY =
      TaintTrackingCache.CacheKey<PyLazyImports?>("lazyImports", TaintTrackingCache.ElementRetention.WEAK)

    fun of(file: PyFile, context: TypeEvalContext): PyLazyImports =
      context.cacheReturn(LAZY_IMPORTS_CACHE_KEY, file, null) { PyLazyImports(file, context) }
      ?: PyLazyImports(file, context)

    private val IMPORT_ERROR_CATCHERS = setOf("ImportError", "ModuleNotFoundError", "Exception", "BaseException")
  }

  val lazyImports: List<PyImportStatementBase> by lazy {
    mutableListOf<PyImportStatementBase>()
      .also { collectLazyImports(file.statements.toTypedArray(), it) }
  }

  sealed interface Redundancy {
    class EagerImport(val moduleQName: QualifiedName, val eagerImport: PyImportStatementBase) : Redundancy
    class ReadDuringModuleInit(val element: PyImportElement) : Redundancy
  }

  private val redundancies = ConcurrentHashMap<PyImportStatementBase, Result<Redundancy?>>()
  private val moduleQNames = ConcurrentHashMap<PyImportElement, Result<QualifiedName?>>()
  private val classReads = ConcurrentHashMap<Pair<PyClass, Map<String, QualifiedName?>>, Boolean>()
  private val noReturnCalls = ConcurrentHashMap<CallInstruction, Boolean>()

  /** Redundant when each module that the statement defers is loaded on every path anyway. */
  fun findRedundancy(statement: PyImportStatementBase): Redundancy? =
    redundancies.getOrPut(statement) { Result.success(computeRedundancy(statement)) }.getOrNull()

  private val reachableLazyElements: List<PyImportElement> by lazy {
    lazyImports
      .flatMap { it.importElements.asList() }
      .filter { isReachable(it) }
  }

  /** Reachable lazy import elements by the module they defer. */
  val lazyElementsByModule: Map<QualifiedName, List<PyImportElement>> by lazy {
    reachableLazyElements
      .mapNotNull { element -> moduleQName(element)?.let { it to element } }
      .groupBy({ it.first }, { it.second })
  }

  /** Reachable lazy import elements by the name they bind. */
  val lazyElementsByName: Map<String, PyImportElement> by lazy {
    reachableLazyElements
      .mapNotNull { element -> element.visibleName?.let { it to element } }
      .toMap()
  }

  /** Whether [moduleQName] is in `sys.modules` at [anchor]; at the module level it must be loaded on every path before. */
  fun isModuleLoadedAt(moduleQName: QualifiedName, anchor: PsiElement): Boolean {
    val reads = moduleLoadingReads(lazyElementsByModule[moduleQName].orEmpty())
    return holdsAt(anchor) {
      if (loadsEagerly(it, moduleQName) || isReificationRead(it, reads)) Step.DONE else Step.CONTINUE
    }
  }

  /** Whether the name bound by [element] holds no lazy proxy at [anchor]: it was read, or bound to something else. */
  fun hasNoLazyProxyAt(element: PyImportElement, anchor: PsiElement): Boolean {
    // `lazy from m import x` binds `x` eagerly when `m` is already loaded.
    if (element.containingImportStatement is PyFromImportStatement && hasPriorEagerImport(element)) return true
    val reads = mapOf((element.visibleName ?: return false) to null)
    return holdsAt(anchor) { instruction ->
      if (instruction.element == element) return@holdsAt Step.CONTINUE
      when (val step = readOrRebind(instruction, reads)) {
        Step.FAIL -> Step.DONE
        else -> step
      }
    }
  }

  /** Whether the module of [element] is loaded eagerly on every path before the lazy statement, which then binds eagerly. */
  fun hasPriorEagerImport(element: PyImportElement): Boolean {
    val moduleQName = moduleQName(element) ?: return false
    val target = instructionOf(element) ?: return false
    return walk(file, 0, target) {
      if (loadsEagerly(it, moduleQName)) Step.DONE else Step.CONTINUE
    }
  }

  private fun isReachable(element: PsiElement): Boolean =
    element.getReachabilityForInspection(context) == Reachability.REACHABLE

  /**
   * The module that [element] loads: `a.b` for `import a.b`, `m.x` for `from m import x` with a submodule `x`, and `m`
   * for any other name. `null` for a relative import.
   */
  private fun moduleQName(element: PyImportElement): QualifiedName? = moduleQNames.getOrPut(element) {
    val qName = when (val statement = element.containingImportStatement) {
      is PyImportStatement -> element.importedQName
      is PyFromImportStatement -> {
        val source = statement.importSourceQName?.takeIf { statement.relativeLevel == 0 }
        val module = element.multiResolve().firstNotNullOfOrNull { it.element as? PsiFileSystemItem }
        if (source == null) null else module?.let {
          QualifiedNameFinder.findShortestImportableQName(it)
        } ?: source
      }
      else -> null
    }
    Result.success(qName)
  }.getOrNull()

  private fun computeRedundancy(statement: PyImportStatementBase): Redundancy? {
    val elements = statement.importElements.asList()
    if (elements.isEmpty() || elements.any { !isReachable(it) }) return null
    // Removing `lazy` would move the `ImportError` of an unresolved member from its first use to this line.
    if (statement is PyFromImportStatement && elements.any { it.multiResolve().isEmpty() }) return null
    val byModule = elements.groupBy { moduleQName(it) ?: return null }
    val perModule = byModule.map { [moduleQName, group] ->
      findEagerImport(moduleQName)
        ?: findRead(group)
        ?: return null
    }
    return perModule.firstOrNull { it is Redundancy.EagerImport } ?: perModule.first()
  }

  private fun findEagerImport(moduleQName: QualifiedName): Redundancy.EagerImport? {
    val found = mutableListOf<PyImportStatementBase>()
    val proven = walk(file, 0, null) { instruction ->
      if (loadsEagerly(instruction, moduleQName)) {
        ((instruction.element as PyImportElement).containingImportStatement as? PyImportStatementBase)?.let(found::add)
        Step.DONE
      }
      else {
        Step.CONTINUE
      }
    }
    if (!proven || found.isEmpty()) return null
    return Redundancy.EagerImport(moduleQName, found.minBy { it.textRange.startOffset })
  }

  private fun findRead(group: List<PyImportElement>): Redundancy.ReadDuringModuleInit? {
    val reads = moduleLoadingReads(group)
    if (reads.size != group.size) return null
    val start = group.mapNotNull { instructionOf(it) }.maxOrNull() ?: return null
    val read = mutableSetOf<String>()
    val proven = walk(file, start, null) { instruction ->
      readOrRebind(instruction, reads).also {
        if (it == Step.DONE) (instruction as? ReadWriteInstruction)?.name?.let(read::add)
      }
    }
    if (!proven) return null
    return Redundancy.ReadDuringModuleInit(group.firstOrNull { it.visibleName in read } ?: group.first())
  }

  /**
   * At the module level, or in a module-level class body, [visit] must be satisfied before the module reaches [anchor].
   * Elsewhere [anchor] is assumed to run after the import, so it must be satisfied on every path through the import;
   * a function that module-level code calls earlier breaks the assumption, which only loses warnings.
   */
  private fun holdsAt(anchor: PsiElement, visit: (Instruction) -> Step): Boolean {
    val owner = ScopeUtil.getScopeOwner(anchor) ?: return false
    val moduleLevelAnchor = when (owner) {
      is PyFile -> anchor
      is PyClass if ScopeUtil.getScopeOwner(owner) is PyFile -> owner
      else -> return walk(file, 0, null, visit)
    }
    val target = instructionOf(moduleLevelAnchor) ?: return false
    return walk(file, 0, target, visit)
  }

  /**
   * The names whose reads load the modules of [elements]. `lazy import a.b` binds `a`, but reading `a` loads only `a`,
   * so it maps to `a.b`, the qualified reference that must be read.
   */
  private fun moduleLoadingReads(elements: List<PyImportElement>): Map<String, QualifiedName?> {
    return elements
      .mapNotNull { element ->
        val name = element.visibleName ?: return@mapNotNull null
        val qName = element.importedQName
        val needsQualifiedRead = element.containingImportStatement is PyImportStatement &&
                                 element.asNameElement == null &&
                                 qName != null && qName.componentCount > 1
        name to qName.takeIf { needsQualifiedRead }
      }
      .toMap()
  }

  private fun readOrRebind(instruction: Instruction, reads: Map<String, QualifiedName?>): Step {
    val pyClass = (instruction as? ReadWriteInstruction)?.element as? PyClass
    if (pyClass != null && readsInClassBody(pyClass, reads)) return Step.DONE
    if (instruction !is ReadWriteInstruction || instruction.name !in reads) return Step.CONTINUE
    return when {
      instruction.access.isWriteAccess || instruction.access.isDeleteAccess -> Step.FAIL
      isReificationRead(instruction, reads) -> Step.DONE
      else -> Step.CONTINUE
    }
  }

  private fun isReificationRead(instruction: Instruction, reads: Map<String, QualifiedName?>): Boolean {
    if (instruction !is ReadWriteInstruction || !instruction.access.isReadAccess) return false
    val name = instruction.name ?: return false
    if (name !in reads) return false
    val element = instruction.element ?: return false
    val qualifiedName = reads[name]
    if (qualifiedName != null && !readsQualified(element, qualifiedName)) return false
    // Annotations are deferred
    return element.parentOfType<PyAnnotation>() == null && !isGuardedAgainstImportError(element)
  }

  /** Whether [element], the leftmost name of a reference chain, is read as [qName] or a name inside it. */
  private fun readsQualified(element: PsiElement, qName: QualifiedName): Boolean {
    var reference = element as? PyReferenceExpression ?: return false
    while (reference.asQualifiedName()?.matchesPrefix(qName) != true) {
      val parent = reference.parent as? PyReferenceExpression
      if (parent == null || parent.qualifier != reference) return false
      reference = parent
    }
    return true
  }

  private fun loadsEagerly(instruction: Instruction, moduleQName: QualifiedName): Boolean {
    val element = instruction.element as? PyImportElement ?: return false
    val statement = element.containingImportStatement as? PyImportStatementBase ?: return false
    return !statement.isLazy && moduleQName(element)?.matchesPrefix(moduleQName) == true
  }

  /** A class body runs where its class statement does, but its control flow is a scope of its own. */
  private fun readsInClassBody(pyClass: PyClass, reads: Map<String, QualifiedName?>): Boolean =
    classReads.getOrPut(pyClass to reads) { walk(pyClass, 0, null) { readOrRebind(it, reads) } }

  private enum class Step { CONTINUE, DONE, FAIL }

  /**
   * Whether every path through the control flow of [owner] from [start] that gets to [target], or to the exit when
   * [target] is `null`, first passes an instruction where [visit] answers [Step.DONE], and at least one path does.
   * [Step.FAIL] on any path makes it `false`.
   */
  private fun walk(owner: ScopeOwner, start: Int, target: Int?, visit: (Instruction) -> Step): Boolean {
    val instructions = ControlFlowCache.getControlFlow(owner).instructions
    val visited = BooleanArray(instructions.size)
    val stack = ArrayDeque<Instruction>()
    var proven = false
    visited[start] = true
    instructions[start].allSucc().forEach { stack.push(it) }
    while (stack.isNotEmpty()) {
      ProgressManager.checkCanceled()
      val instruction = stack.pop()
      if (visited[instruction.num()]) continue
      visited[instruction.num()] = true
      if (instruction.num() == target) return false
      when (visit(instruction)) {
        Step.DONE -> {
          proven = true
          continue
        }
        Step.FAIL -> return false
        Step.CONTINUE -> Unit
      }
      if (instruction is PyRaiseInstruction || instruction is CallInstruction && isNoReturn(instruction)) continue
      val successors = instruction.allSucc().filter { it !is PyUnreachableInstruction }
      if (successors.isEmpty() && target == null) return false
      successors.forEach { if (!visited[it.num()]) stack.push(it) }
    }
    return proven
  }

  private fun instructionOf(element: PsiElement): Int? {
    val flow = ControlFlowCache.getControlFlow(file)
    var current: PsiElement? = element
    while (current != null && current !is PyFile) {
      val index = flow.getInstruction(current)
      if (index >= 0) return index
      current = current.parent
    }
    return null
  }

  private fun isNoReturn(instruction: CallInstruction): Boolean =
    noReturnCalls.getOrPut(instruction) { instruction.isNoReturnCall(context) }

  /** Removing `lazy` would move the `ImportError` of a read in such a `try` out of its handler. */
  private fun isGuardedAgainstImportError(element: PsiElement): Boolean {
    var tryPart = element.parentOfType<PyTryPart>()
    while (tryPart != null) {
      val statement = tryPart.parent as? PyTryExceptStatement
      if (statement != null && statement.exceptParts.any { catchesImportError(it.exceptClass) }) return true
      tryPart = tryPart.parentOfType<PyTryPart>()
    }
    return false
  }

  private fun catchesImportError(exceptClass: PyExpression?): Boolean {
    val expression = PyPsiUtils.flattenParens(exceptClass)
    val classes = when (expression) {
      null -> return true
      is PyTupleExpression -> expression.elements.toList()
      else -> listOf(expression)
    }
    return classes.any { it !is PyReferenceExpression || it.referencedName in IMPORT_ERROR_CATCHERS }
  }

  private fun collectLazyImports(statements: Array<PyStatement>, result: MutableList<PyImportStatementBase>) {
    for (statement in statements) {
      ProgressManager.checkCanceled()
      when (statement) {
        is PyImportStatementBase -> if (statement.isLazy) result.add(statement)
        is PyFunction, is PyClass -> Unit
        is PyStatementListContainer -> collectLazyImports(statement.statementList.statements, result)
        else -> statement.children
          .filterIsInstance<PyStatementPart>()
          .forEach { collectLazyImports(it.statementList.statements, result) }
      }
    }
  }
}
