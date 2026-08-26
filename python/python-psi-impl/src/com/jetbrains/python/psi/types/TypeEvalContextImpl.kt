// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types

import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.RecursionManager
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.ArrayUtil
import com.intellij.util.ProcessingContext
import com.intellij.util.containers.CollectionFactory
import com.intellij.util.containers.HashingStrategy
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.psi.AccessDirection
import com.jetbrains.python.psi.PyCallable
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyExpressionCodeFragment
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyFunction
import com.jetbrains.python.psi.PyInstantTypeProvider
import com.jetbrains.python.psi.PyTypedElement
import com.jetbrains.python.psi.resolve.PyResolveContext
import com.jetbrains.python.psi.resolve.RatedResolveResult
import com.jetbrains.python.pyi.PyiLanguageDialect
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap
import kotlin.concurrent.Volatile

@ApiStatus.Internal
open class TypeEvalContextImpl internal constructor(
  /**
   * @return context constraints (see [TypeEvalConstraints]
   */
  @get:ApiStatus.Internal val constraints: TypeEvalConstraints,
) : TypeEvalContext() {


  private var myTrace: MutableList<String>? = null
  private var myTraceIndent = ""

  private val myProcessingContext = ThreadLocal.withInitial { ProcessingContext() }

  protected val myEvaluated: ConcurrentMap<PsiElement, MutableMap<PyTypedElement, PyType>> = getConcurrentMapForCaching()
  protected val myEvaluatedReturn: ConcurrentMap<PsiElement, MutableMap<PyTypedElement, PyType>> = getConcurrentMapForCaching()
  private val myQueries: ConcurrentMap<PsiElement, MutableMap<QueryKey, Any>> = getConcurrentMapForCaching()
  protected val contextTypeCache: ConcurrentMap<Pair<PyExpression?, Any?>, PyType> = getConcurrentMapForCachingTypes()
  protected val myVarianceCache: MutableMap<PyTypeParameterType, PyVariance> = getConcurrentMapForCaching()
  protected val mySubstitutionsCache: MutableMap<SubstitutionsIdentifier, PyTypeChecker.GenericSubstitutions> = getConcurrentMapForCaching()

  init {
    PyCodeInsightCounters.inc(Counter.CONTEXTS_CONSTRUCTED)
  }

  /** The number of entries in each cache of this context. */
  @TestOnly
  fun cacheSizes(): Map<String, Int> = mapOf(
    "types" to myEvaluated.values.sumOf { it.size },
    "returnTypes" to myEvaluatedReturn.values.sumOf { it.size },
    "queries" to myQueries.values.sumOf { it.size },
    "contextTypes" to contextTypeCache.size,
    "substitutions" to mySubstitutionsCache.size,
    "variances" to myVarianceCache.size,
  )

  @TestOnly
  fun clearCaches() {
    myEvaluated.clear()
    myEvaluatedReturn.clear()
    myQueries.clear()
    contextTypeCache.clear()
    mySubstitutionsCache.clear()
    myVarianceCache.clear()
  }

  internal constructor(
    allowDataFlow: Boolean,
    allowStubToAST: Boolean,
    allowCallContext: Boolean,
    origin: PsiFile?,
  ) : this(
    TypeEvalConstraints(allowDataFlow, allowStubToAST, allowCallContext, origin)
  )


  override fun toString(): String {
    return "TypeEvalContext(${constraints.myAllowDataFlow}, ${constraints.myAllowStubToAST}, ${constraints.myOrigin})"
  }

  override fun allowDataFlow(element: PsiElement): Boolean {
    return constraints.myAllowDataFlow && !element.inPyiFile() || inOrigin(element)
  }

  override fun allowReturnTypes(element: PsiElement): Boolean {
    return constraints.myAllowDataFlow && !element.inPyiFile() || inOrigin(element)
  }

  override fun allowCallContext(element: PsiElement): Boolean {
    return constraints.myAllowCallContext && !element.inPyiFile() && inOrigin(element)
  }

  override fun maySwitchToAST(element: PsiElement): Boolean {
    return constraints.myAllowStubToAST && !element.inPyiFile() || inOrigin(element)
  }

  override fun withTracing(): TypeEvalContext {
    if (myTrace == null) {
      myTrace = ArrayList()
    }
    return this
  }

  override fun trace(message: String, vararg args: Any?) {
    myTrace?.add(myTraceIndent + String.format(message, *args))
  }

  override fun traceIndent() {
    if (myTrace != null) {
      myTraceIndent += "  "
    }
  }

  override fun traceUnindent() {
    if (myTrace != null && myTraceIndent.length >= 2) {
      myTraceIndent = myTraceIndent.substring(0, myTraceIndent.length - 2)
    }
  }

  override fun printTrace(): String {
    return myTrace!!.joinToString("\n")
  }

  override fun tracing(): Boolean {
    return myTrace != null
  }

  override fun traceWithIndent(message: String, block: () -> Unit) {
    trace(message)
    traceIndent()
    try {
      block()
    }
    finally {
      traceUnindent()
    }
  }

  @ApiStatus.Internal
  override fun <R> assumeType(element: PyTypedElement, type: PyType?, func: (TypeEvalContext?) -> R): R? {
    if (!Registry.`is`("python.use.better.control.flow.type.inference")) {
      return func(this)
    }
    // PY-89956: if this exact (element, type) assumption is already in effect, don't nest another context.
    if (this is AssumptionContext && isAlreadyAssumed(element, type)) {
      return func(this)
    }
    // Bound assumption nesting: pathological def-use/operator chains (esp. in library code) can nest
    // hundreds of levels, overflowing the stack / exhausting the heap. Past the cap fall back to the
    // un-narrowed context — less precise narrowing, still sound.
    val currentDepth = (this as? AssumptionContext)?.assumptionDepth ?: 0
    if (currentDepth >= Registry.intValue("python.control.flow.assumption.max.depth", 8)) {
      return func(this)
    }
    PyCodeInsightCounters.inc(Counter.ASSUME_TYPE_CALLS)
    val context = AssumptionContext(this, element, type)
    return try {
      func(context)
    }
    finally {
      element.manager.dropResolveCaches()
    }
  }

  @ApiStatus.Internal
  override fun hasAssumptions(): Boolean {
    return this is AssumptionContext
  }

  override fun getKnownType(element: PyTypedElement): PyType? {
    if (element is PyInstantTypeProvider) {
      return element.getType(this, KeyImpl)
    }
    return getCachedType(myEvaluated, element)?.also {
      assertValid(it, element)
    }
  }

  override fun getKnownReturnType(callable: PyCallable): PyType? {
    return getCachedType(myEvaluatedReturn, callable)?.also {
      assertValid(it, callable)
    }
  }

  fun putSubstitutions(si: SubstitutionsIdentifier, substitutions: PyTypeChecker.GenericSubstitutions) {
    mySubstitutionsCache.putIfAbsent(si, substitutions)
  }

  fun removeSubstitutions(si: SubstitutionsIdentifier) {
    mySubstitutionsCache.remove(si)
  }

  open fun getKnownSubstitutions(si: SubstitutionsIdentifier): PyTypeChecker.GenericSubstitutions? {
    return mySubstitutionsCache[si]
  }

  private fun getLibraryContext(project: Project): TypeEvalContext {
    return project.service<TypeEvalContextCache>().getLibraryContext(constraints)
  }

  /**
   * If true the element's type will be calculated and stored in the long-life context bounded to the PyLibraryModificationTracker.
   */
  protected open fun canDelegateToLibraryContext(element: PyTypedElement): Boolean {
    return Registry.`is`("python.use.separated.libraries.type.cache") && element.isLibraryElement()
  }

  private fun PsiElement.isLibraryElement(): Boolean {
    val file = containingFile?.originalFile ?: return false
    val vFile = file.virtualFile ?: return false
    return "pyi" == vFile.extension || CachedValuesManager.getCachedValue(file, IS_LIBRARY_ELEMENT_KEY) {
      CachedValueProvider.Result.create(
        ProjectFileIndex.getInstance(file.project).isInLibrary(vFile),
        PsiModificationTracker.MODIFICATION_COUNT,
        ProjectRootManager.getInstance(file.project),
      )
    }
  }

  override fun getType(element: PyTypedElement): PyType? {
    PyCodeInsightCounters.inc(Counter.GET_TYPE_CALLS)
    if (canDelegateToLibraryContext(element)) {
      val context = getLibraryContext(element.project)
      return context.getType(element)
    }

    val knownType = getKnownType(element)
    if (knownType != null) {
      PyCodeInsightCounters.inc(Counter.GET_TYPE_CACHE_HITS)
      return if (knownType === PyNullType) PyAnyType.unknown else knownType
    }

    return RecursionManager.doPreventingRecursion(element to this, false) {
      PyCodeInsightCounters.inc(Counter.GET_TYPE_EVALUATIONS)
      val type = PyTypeEvaluationAggregatesCollector.recordPyCharmTypeEngineTime {
        element.getType(this, KeyImpl)
      }
      assertValid(type, element)
      PyAnyType.validate(type, element)
      publish(myEvaluated, element, type ?: PyAnyType.unknown)
    } ?: PyAnyType.unknown
  }

  override fun getReturnType(callable: PyCallable): PyType? {
    if (canDelegateToLibraryContext(callable)) {
      val context = getLibraryContext(callable.project)
      return context.getReturnType(callable)
    }

    val knownReturnType = getKnownReturnType(callable)
    if (knownReturnType != null) {
      return if (knownReturnType is PyNullType) PyAnyType.unknown else knownReturnType
    }
    return RecursionManager.doPreventingRecursion(callable to this, false) {
      val type = callable.getReturnType(this, KeyImpl)
      assertValid(type, callable)
      PyAnyType.validate(type, callable)
      publish(myEvaluatedReturn, callable, type)
    } ?: PyAnyType.unknown
  }

  /**
   * Stores [type] for [key] unless another thread stored a type first, and returns the stored type.
   * All threads that share this context then see the same type for [key].
   */
  private fun publish(cache: ConcurrentMap<PsiElement, MutableMap<PyTypedElement, PyType>>, key: PyTypedElement, type: PyType?): PyType? {
    val scopeOwner = getCacheScopeOwner(key)
    val scopeCache = getOrCreateScopeCache(cache, scopeOwner) { getConcurrentMapForCachingTypes<PyTypedElement>() }
    val stored = scopeCache.putIfAbsent(key, type ?: PyNullType) ?: return type
    return if (stored === PyNullType) PyAnyType.unknown else stored
  }

  @ApiStatus.Internal
  fun dropCachedValuesInside(element: PsiElement): Int {
    val scopeOwner = getCacheScopeOwner(element)
    return (myEvaluated.remove(scopeOwner)?.size ?: 0) +
           (myEvaluatedReturn.remove(scopeOwner)?.size ?: 0) +
           (myQueries.remove(scopeOwner)?.size ?: 0)
  }

  @ApiStatus.Internal
  fun dropRevisionCaches(): Int {
    val droppedEntries = contextTypeCache.size + myVarianceCache.size + mySubstitutionsCache.size
    contextTypeCache.clear()
    myVarianceCache.clear()
    mySubstitutionsCache.clear()
    return droppedEntries
  }

  @ApiStatus.Internal
  override fun <T> query(anchor: PsiElement, computation: () -> T): T {
    return query(anchor, Unit, computation.javaClass) { computation() }
  }

  @ApiStatus.Internal
  override fun <P, T> query(anchor: PsiElement, parameter: P, computation: (P) -> T): T {
    return query(anchor, parameter, computation.javaClass) { computation(parameter) }
  }

  /**
   * The results of [query] live in this context, in the groups of its cached types. An anchor that is a topmost function has
   * the group of that function, so a change in its body drops the result.
   */
  private fun <T> query(anchor: PsiElement, parameter: Any?, computationClass: Class<*>, computation: () -> T): T {
    val scopeOwner = if (anchor is PyFunction && getTopmostFunction(anchor) == null) anchor else getCacheScopeOwner(anchor)
    val queries = getOrCreateScopeCache(myQueries, scopeOwner) { ConcurrentHashMap() }
    val key = QueryKey(anchor, computationClass, parameter)
    val cached = queries[key]
    if (cached != null) {
      return cached.unwrapQueryResult()
    }

    // The outer computation overwrites the result of a nested one for the same key, as PyUtil.getParameterizedCachedValue did.
    // A recursion guard can cut the nested result short.
    val computed = computation() ?: NullQueryResult
    queries[key] = computed
    return computed.unwrapQueryResult()
  }

  @get:ApiStatus.Experimental
  override val processingContext: ProcessingContext
    /**
     * Normally, each [PyTypeProvider] is supposed to perform all the necessary analysis independently
     * and hence should completely isolate its state. However, on rare occasions when several type providers have to
     * recursively call each other, it might be necessary to preserve some state for subsequent calls to the same provider with
     * the same instance of [TypeEvalContext]. Each [TypeEvalContext] instance contains an associated thread-local
     * [ProcessingContext] that can be used for such caching. Should be used with discretion.
     *
     * @return a thread-local instance of [ProcessingContext] bound to this [TypeEvalContext] instance
     */
    get() = myProcessingContext.get()

  override val origin: PsiFile? = constraints.myOrigin

  @ApiStatus.Internal
  override fun getContextTypeCache(): MutableMap<Pair<PyExpression?, Any?>, PyType?> {
    return contextTypeCache
  }

  @ApiStatus.Internal
  override fun getVarianceCache(): MutableMap<PyTypeParameterType, PyVariance> {
    return myVarianceCache
  }

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other == null || javaClass != other.javaClass) return false

    val context = other as TypeEvalContextImpl

    return this.constraints == context.constraints
  }

  override fun hashCode(): Int {
    return constraints.hashCode()
  }

  private fun inOrigin(element: PsiElement): Boolean {
    return isSameVirtualFile(constraints.myOrigin, element.containingFile) ||
           isSameVirtualFile(constraints.myOrigin, element.getContextFile())
  }

  private object PyNullType : PyType {
    override fun resolveMember(
      name: String,
      location: PyExpression?,
      direction: AccessDirection,
      resolveContext: PyResolveContext,
    ): List<RatedResolveResult> {
      return emptyList()
    }

    override fun getCompletionVariants(
      completionPrefix: String?,
      location: PsiElement,
      context: ProcessingContext,
    ): Array<Any> {
      return ArrayUtil.EMPTY_OBJECT_ARRAY
    }

    override val name: String = "null"

    override val isBuiltin: Boolean = false

    override fun assertValid(message: String?) {
    }
  }

  /**
   * Use a temporary context to avoid that during computations, intermediate type results pollute the parent context's cache.
   * A temporary context is stacked on top of the parent context and will first check its own cache and then delegate to the parent
   * context's cache. New results will be stored in the temporary context's cache but eventually will be dropped when the temporary
   * context is disposed.
   */
  @ApiStatus.Experimental
  open class TemporaryContext(val myParent: TypeEvalContextImpl, val keepUncapturedTypeParameters: Boolean = false) :
    TypeEvalContextImpl(myParent.constraints) {

    override fun getKnownType(element: PyTypedElement): PyType? {
      return super.getKnownType(element) ?: myParent.getKnownType(element)
    }

    override fun getKnownReturnType(callable: PyCallable): PyType? {
      return super.getKnownReturnType(callable) ?: myParent.getKnownReturnType(callable)
    }

    override fun getKnownSubstitutions(si: SubstitutionsIdentifier): PyTypeChecker.GenericSubstitutions? {
      return super.getKnownSubstitutions(si) ?: myParent.getKnownSubstitutions(si)
    }
  }

  class AssumptionContext(myParent: TypeEvalContextImpl, element: PyTypedElement, type: PyType?) :
    TemporaryContext(myParent) {

    val myInstructionCache: MutableMap<List<Any>, PyType> = ConcurrentHashMap()

    private val topAssumption: AssumptionContext =
      if (myParent is AssumptionContext) myParent.topAssumption else this

    private val assumedElement: PyTypedElement = element
    private val assumedType: PyType? = type

    /** 1 for the outermost assumption, incremented for each nested one. Used to bound assumption nesting. */
    val assumptionDepth: Int =
      if (myParent is AssumptionContext) myParent.assumptionDepth + 1 else 1

    init {
      PyAnyType.validate(type, element)
      putCachedType(myEvaluated, element, type ?: PyNullType)
    }

    /** Whether the same `(element, type)` assumption is already in effect somewhere in this assumption chain. */
    fun isAlreadyAssumed(element: PyTypedElement, type: PyType?): Boolean {
      var current: TypeEvalContextImpl = this
      while (current is AssumptionContext) {
        if (current.assumedElement === element && current.assumedType == type) return true
        current = current.myParent
      }
      return false
    }

    override fun getKnownType(element: PyTypedElement): PyType? {
      var current: TypeEvalContext = this
      while (current is AssumptionContext) {
        val knownType = current.getOwnKnownType(element)
        if (knownType != null) {
          return knownType
        }
        current = current.myParent
      }
      return current.getKnownType(element)
    }

    // Helper to call super.getKnownType without recursion loops
    private fun getOwnKnownType(element: PyTypedElement): PyType? {
      return super.getKnownType(element)
    }

    override fun getKnownReturnType(callable: PyCallable): PyType? {
      var current: TypeEvalContextImpl = this
      while (current is AssumptionContext) {
        val knownType = current.getOwnKnownReturnType(callable)
        if (knownType != null) {
          return knownType
        }
        current = current.myParent
      }
      return current.getKnownReturnType(callable)
    }

    private fun getOwnKnownReturnType(callable: PyCallable): PyType? {
      return super.getKnownReturnType(callable)
    }

    override fun trace(message: String, vararg args: Any?) {
      topAssumption.myParent.trace(message, *args)
    }

    override fun traceIndent() {
      topAssumption.myParent.traceIndent()
    }

    override fun traceUnindent() {
      topAssumption.myParent.traceUnindent()
    }

    override fun equals(other: Any?): Boolean {
      // Otherwise, it can be equal to other AssumptionContext with same constraints
      return this === other
    }

    fun getKnownTypeForInstruction(anchor: PyExpression, deducedType: PyType, num: Int): PyType? {
      return topAssumption.myInstructionCache[listOf(anchor, deducedType, num)]
    }

    fun setKnownTypeForInstruction(anchor: PyExpression, deducedType: PyType, num: Int, type: PyType) {
      topAssumption.myInstructionCache[listOf(anchor, deducedType, num)] = type
    }

    @ApiStatus.Internal
    override fun getContextTypeCache(): MutableMap<Pair<PyExpression?, Any?>, PyType?> {
      return topAssumption.myParent.getContextTypeCache()
    }
  }

  internal class LibraryTypeEvalContext(constraints: TypeEvalConstraints) : TypeEvalContextImpl(constraints) {
    override fun canDelegateToLibraryContext(element: PyTypedElement): Boolean {
      // It's already the library-context.
      return false
    }
  }

  class OptimizedTypeEvalContext(allowDataFlow: Boolean, allowStubToAST: Boolean, allowCallContext: Boolean, origin: PsiFile?) :
    TypeEvalContextImpl(allowDataFlow, allowStubToAST, allowCallContext, origin) {
    @Volatile
    private var codeInsightFallback: TypeEvalContext? = null

    fun shouldSwitchToFallbackContext(element: PsiElement): Boolean {
      var file = element.containingFile
      if (file is PyExpressionCodeFragment) {
        val context = file.context
        if (context != null) {
          file = context.containingFile
        }
      }
      val constraints = this.constraints
      return constraints.myOrigin != null && !isSameVirtualFile(
        file,
        constraints.myOrigin
      ) && (file is PyFile) && !constraints.myAllowDataFlow && !constraints.myAllowStubToAST && !constraints.myAllowCallContext
    }

    fun getFallbackContext(project: Project): TypeEvalContext? {
      if (codeInsightFallback == null) {
        codeInsightFallback = codeInsightFallback(project)
      }
      return codeInsightFallback
    }

    override fun getKnownType(element: PyTypedElement): PyType? {
      if (shouldSwitchToFallbackContext(element)) {
        return getFallbackContext(element.project)!!.getKnownType(element)
      }
      return super.getKnownType(element)
    }

    override fun getKnownReturnType(callable: PyCallable): PyType? {
      if (shouldSwitchToFallbackContext(callable)) {
        return getFallbackContext(callable.project)!!.getKnownReturnType(callable)
      }
      return super.getKnownReturnType(callable)
    }

    override fun getType(element: PyTypedElement): PyType? {
      if (shouldSwitchToFallbackContext(element)) {
        return getFallbackContext(element.project)!!.getType(element)
      }
      return super.getType(element)
    }

    override fun getReturnType(callable: PyCallable): PyType? {
      if (shouldSwitchToFallbackContext(callable)) {
        return getFallbackContext(callable.project)!!.getReturnType(callable)
      }
      return super.getReturnType(callable)
    }
  }

  @ApiStatus.Internal
  companion object {
    internal data class QueryKey(val anchor: PsiElement, val computationClass: Class<*>, val parameter: Any?)

    internal object NullQueryResult

    /**
     * The scope of the cached types of [element]: the topmost function that holds it, else its file. A change in the body of
     * a body-local function drops the types of that scope only. An element of a code fragment, such as a debugger watch,
     * takes the scope of the context of the fragment.
     */
    private fun getCacheScopeOwner(element: PsiElement): PsiElement {
      val file = element.containingFile
      val host = (file as? PyExpressionCodeFragment)?.context
      if (host != null) return getCacheScopeOwner(host)
      return getTopmostFunction(element) ?: file ?: element
    }

    /**
     * The topmost function that holds [element]. The search goes through the stubs where they exist, so it does not load the
     * AST of a file with a stub, such as a library stub.
     */
    private fun getTopmostFunction(element: PsiElement): PyFunction? {
      var topmost: PyFunction? = null
      var current: PsiElement = element
      while (true) {
        val function = PsiTreeUtil.getStubOrPsiParentOfType(current, PyFunction::class.java) ?: return topmost
        topmost = function
        current = function
      }
    }

    private fun getCachedType(
      cache: Map<PsiElement, Map<PyTypedElement, PyType>>,
      element: PyTypedElement,
    ): PyType? {
      val scopeOwner = getCacheScopeOwner(element)
      return cache[scopeOwner]?.get(element)
    }

    private fun putCachedType(
      cache: ConcurrentMap<PsiElement, MutableMap<PyTypedElement, PyType>>,
      element: PyTypedElement,
      type: PyType,
    ) {
      val scopeOwner = getCacheScopeOwner(element)
      getOrCreateScopeCache(cache, scopeOwner) { getConcurrentMapForCachingTypes<PyTypedElement>() }[element] = type
    }

    private fun <K : Any, V> getOrCreateScopeCache(
      cache: ConcurrentMap<PsiElement, MutableMap<K, V>>,
      scopeOwner: PsiElement,
      create: () -> MutableMap<K, V>,
    ): MutableMap<K, V> {
      return cache[scopeOwner] ?: create().let { newCache -> cache.putIfAbsent(scopeOwner, newCache) ?: newCache }
    }

    @Suppress("UNCHECKED_CAST")
    internal fun <T> Any.unwrapQueryResult(): T {
      return if (this === NullQueryResult) null as T else this as T
    }

    private fun <T> getConcurrentMapForCachingTypes(): ConcurrentMap<T & Any, PyType> {
      return getConcurrentMapForCaching()
    }

    private fun <T, V> getConcurrentMapForCaching(): ConcurrentMap<T & Any, V & Any> {
      // In the current implementation, this value is only used to initialize the map and is basically ignored
      // Just in case, set it to a reasonable value
      // `Runtime.availableProcessors` shouldn't be called here, as that is a potentially expensive operation
      val concurrencyLevel = 4
      if (Registry.`is`("python.typing.weak.keys.type.eval.context")) {
        return CollectionFactory.createConcurrentWeakKeySoftValueMap(
          10,
          0.75f,
          concurrencyLevel,
          HashingStrategy.canonical<T>()
        )
      }
      else if (Registry.`is`("python.typing.soft.keys.type.eval.context")) {
        return CollectionFactory.createConcurrentSoftKeySoftValueMap(10, 0.75f, concurrencyLevel)
      }
      else {
        return CollectionFactory.createConcurrentSoftValueMap()
      }
    }

    protected val logger: Logger = logger<TypeEvalContextImpl>()

    private val IS_LIBRARY_ELEMENT_KEY = com.intellij.openapi.util.Key.create<CachedValue<Boolean>>("Python.isLibraryElement")

    private fun assertValid(result: PyType?, element: PyTypedElement) {
      result?.assertValid(element.toString())
    }

    private fun isSameVirtualFile(file1: PsiFile?, file2: PsiFile?): Boolean {
      if (file1 == null) return false
      if (file2 == null) return false
      return file1.viewProvider.virtualFile == file2.viewProvider.virtualFile
    }

    private fun PsiElement.inPyiFile(): Boolean {
      val containingFile = this.containingFile ?: return false
      if (containingFile.isPyiFile) {
        return true
      }
      val contextFile: PsiFile? = getContextFile()
      return contextFile != null && contextFile.isPyiFile
    }

    private fun PsiElement.getContextFile(): PsiFile? {
      val file = this.containingFile ?: return null
      val context = file.context ?: return file
      return context.getContextFile()
    }

    private val PsiFile.isPyiFile: Boolean
      get() = this.language == PyiLanguageDialect.getInstance()
  }
}

data class SubstitutionsIdentifier(val expression: PyExpression, val callableType: PyCallableType? = null)

