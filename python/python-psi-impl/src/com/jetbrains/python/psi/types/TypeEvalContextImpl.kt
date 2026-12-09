// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types

import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.util.ProcessingContext
import com.jetbrains.python.codeInsight.PyCodeInsightCounters
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter
import com.jetbrains.python.psi.PyCallable
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyExpressionCodeFragment
import com.jetbrains.python.psi.PyFile
import com.jetbrains.python.psi.PyInstantTypeProvider
import com.jetbrains.python.psi.PyTypedElement
import com.jetbrains.python.psi.types.PyTypeChecker.GenericSubstitutions
import com.jetbrains.python.psi.types.TaintTrackingCache.CacheKey
import com.jetbrains.python.psi.types.TaintTrackingCache.Outcome
import com.jetbrains.python.pyi.PyiLanguageDialect
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.Volatile

@ApiStatus.Internal
open class TypeEvalContextImpl internal constructor(
  /** The constraints for this context. See [TypeEvalConstraints]. */
  @get:ApiStatus.Internal val constraints: TypeEvalConstraints,
) : TypeEvalContext() {


  private var myTrace: MutableList<String>? = null
  private var myTraceIndent = ""

  private val myProcessingContext = ThreadLocal.withInitial { ProcessingContext() }

  final override val taintTrackingCache: TaintTrackingCache = TaintTrackingCache()

  init {
    PyCodeInsightCounters.inc(Counter.CONTEXTS_CONSTRUCTED)
  }

  /** Returns the counts for the six cache keys in shared storage. */
  @TestOnly
  fun cacheSizes(): Map<String, Int> = mapOf(
    "types" to taintTrackingCache.size(TYPE),
    "returnTypes" to taintTrackingCache.size(RETURN_TYPE),
    "contextTypes" to taintTrackingCache.size(CONTEXT_TYPE),
    "substitutions" to taintTrackingCache.size(CSP),
    "variances" to taintTrackingCache.size(VARIANCE),
    "expectedTypes" to taintTrackingCache.size(EXPECTED_TYPE),
  )

  @TestOnly
  fun clearCaches() {
    taintTrackingCache.clear()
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
    return known(TYPE, element)?.also { assertValid(it, element) }
  }

  override fun getKnownReturnType(callable: PyCallable): PyType? {
    return known(RETURN_TYPE, callable)?.also { assertValid(it, callable) }
  }

  /** Returns the cached value, or null without one. A cached null also gives null. */
  private fun known(key: CacheKey<PyType?>, element: Any): PyType? =
    when (val cached = taintTrackingCache.get(scoped(key, element), element)) {
      is TaintTrackingCache.CachedValue.Hit -> cached.value
      TaintTrackingCache.CachedValue.Miss -> null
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

  /**
   * Returns [key] unchanged unless the caller opted into scope qualification.
   * A scoped key must obey the body-dependency rule in [PyBodyLocalFunctions].
   */
  protected open fun <T> scoped(key: CacheKey<T>, element: Any): CacheKey<T> {
    if (!key.isScoped) return key
    val anchor = element as? PsiElement ?: (element as? TaintTrackingCache.Anchored)?.anchor ?: return key
    return key.qualifiedBy(PyBodyLocalFunctions.getCacheScopeOwner(anchor))
  }

  @ApiStatus.Internal
  override fun <T> cacheReturn(key: CacheKey<T>, element: Any, recursionFallback: T, computation: Computable<out T>): T =
    taintTrackingCache.cacheReturn(scoped(key, element), element, recursionFallback, computation)

  @ApiStatus.Internal
  override fun <T> cacheValue(key: CacheKey<T>, element: Any, value: T) {
    taintTrackingCache.cacheValue(scoped(key, element), element, value)
  }

  @ApiStatus.Internal
  override fun <T> guardRecursion(key: CacheKey<T>, element: Any, recursionFallback: T, computation: Computable<out T>): T =
    taintTrackingCache.guardRecursion(scoped(key, element), element, recursionFallback, computation)

  override fun <T> get(key: CacheKey<T>, element: Any
  ): TaintTrackingCache.CachedValue<T> = taintTrackingCache.get(scoped(key, element), element)

  override fun getType(element: PyTypedElement): PyType? {
    PyCodeInsightCounters.inc(Counter.GET_TYPE_CALLS)
    if (canDelegateToLibraryContext(element)) {
      val context = getLibraryContext(element.project)
      return context.getType(element)
    }

    return cacheReturn(TYPE, element, PyAnyType.unknown) {
      PyCodeInsightCounters.inc(Counter.GET_TYPE_EVALUATIONS)
      val type = PyTypeEvaluationAggregatesCollector.recordPyCharmTypeEngineTime {
        element.getType(this, KeyImpl)
      }
      assertValid(type, element)
      PyAnyType.validate(type, element)
      type ?: PyAnyType.unknown
    }
  }

  override fun getReturnType(callable: PyCallable): PyType? {
    if (canDelegateToLibraryContext(callable)) {
      val context = getLibraryContext(callable.project)
      return context.getReturnType(callable)
    }
    return cacheReturn(RETURN_TYPE, callable, PyAnyType.unknown) {
      val type = callable.getReturnType(this, KeyImpl)
      assertValid(type, callable)
      PyAnyType.validate(type, callable)
      type
    } ?: PyAnyType.unknown
  }

  /**
   * Drops the shared cached values for [scopeOwner] and for the static keys. Returns the number removed.
   * Get [scopeOwner] from [PyBodyLocalFunctions.getCacheScopeOwner].
   *
   * A static key is each key that [CacheKey.scoped] did not create. A scoped key also stores a value without a scope owner
   * if the element is not a [PsiElement] and has no [TaintTrackingCache.Anchored.anchor].
   * Each call drops these values, for any [scopeOwner]. The values of the other scope owners stay.
   *
   * Call this function only when no thread computes a value in this context, for example in a write action.
   */
  @ApiStatus.Internal
  fun dropCachedValues(scopeOwner: PsiElement): Int = taintTrackingCache.clear(scopeOwner)

  @get:ApiStatus.Experimental
  override val processingContext: ProcessingContext
    /**
     * Normally, each [com.jetbrains.python.psi.impl.PyTypeProvider] is supposed to perform all the necessary analysis independently
     * and hence should completely isolate its state. However, on rare occasions when several type providers have to
     * recursively call each other, it might be necessary to preserve some state for subsequent calls to the same provider with
     * the same instance of [TypeEvalContext]. Each [TypeEvalContext] instance contains an associated thread-local
     * [ProcessingContext] that can be used for such caching. Should be used with discretion.
     *
     * @return a thread-local instance of [ProcessingContext] bound to this [TypeEvalContext] instance
     */
    get() = myProcessingContext.get()

  override val origin: PsiFile? = constraints.myOrigin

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

  class AssumptionContext(val myParent: TypeEvalContextImpl, element: PyTypedElement, type: PyType?) :
    TypeEvalContextImpl(myParent.constraints) {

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
      taintTrackingCache.cacheValue(scoped(TYPE, element), element, type)
    }

    /** Stores [value] outside the assumption chain. */
    override fun <T> cacheValue(key: CacheKey<T>, element: Any, value: T) {
      topAssumption.myParent.cacheValue(key, element, value)
    }

    override fun <T> cacheReturn(key: CacheKey<T>, element: Any, recursionFallback: T, computation: Computable<out T>): T {
      when (val cached = get(key, element)) {
        is TaintTrackingCache.CachedValue.Hit -> {
          TaintTrackingCache.probe?.record(key, Outcome.HIT)
          return cached.value
        }
        TaintTrackingCache.CachedValue.Miss -> Unit
      }
      return super.cacheReturn(key, element, recursionFallback, computation)
    }

    override fun <T> get(key: CacheKey<T>, element: Any
    ): TaintTrackingCache.CachedValue<T> {
      when (val cached = super.get(key, element)) {
        is TaintTrackingCache.CachedValue.Hit -> return cached
        TaintTrackingCache.CachedValue.Miss -> Unit
      }
      return myParent.get(key, element)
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

    override fun hashCode(): Int {
      return System.identityHashCode(this)
    }

    fun getKnownTypeForInstruction(anchor: PyExpression, deducedType: PyType, num: Int): PyType? {
      return topAssumption.myInstructionCache[listOf(anchor, deducedType, num)]
    }

    fun setKnownTypeForInstruction(anchor: PyExpression, deducedType: PyType, num: Int, type: PyType) {
      topAssumption.myInstructionCache[listOf(anchor, deducedType, num)] = type
    }
  }

  internal class LibraryTypeEvalContext(constraints: TypeEvalConstraints) : TypeEvalContextImpl(constraints) {
    override fun canDelegateToLibraryContext(element: PyTypedElement): Boolean {
      // It's already the library-context.
      return false
    }

    override fun <T> scoped(key: CacheKey<T>, element: Any): CacheKey<T> = key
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

    protected val logger: Logger = logger<TypeEvalContextImpl>()

    internal val TYPE = CacheKey.scoped<PyType?>("type", TaintTrackingCache.ElementRetention.WEAK)
    internal val RETURN_TYPE = CacheKey.scoped<PyType?>("returnType", TaintTrackingCache.ElementRetention.WEAK)
    internal val EXPECTED_TYPE = CacheKey.scoped<PyType?>("expectedType", TaintTrackingCache.ElementRetention.WEAK)
    internal val VARIANCE = CacheKey.scoped<PyVarianceIntermediateResult>("variance", TaintTrackingCache.ElementRetention.STRONG)
    internal val CONTEXT_TYPE = CacheKey.scoped<PyType?>("contextType", TaintTrackingCache.ElementRetention.STRONG)
    internal val CSP = CacheKey.scoped<Map<SubstitutionsIdentifier, GenericSubstitutions>?>(
      "PyTypeInferenceCsp", TaintTrackingCache.ElementRetention.WEAK
    )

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
