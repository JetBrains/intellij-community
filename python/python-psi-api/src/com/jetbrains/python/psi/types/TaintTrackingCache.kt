// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types

import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.RecursionManager
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.util.containers.CollectionFactory
import com.intellij.util.containers.HashingStrategy
import com.intellij.util.containers.Java11Shim
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.Collections
import java.util.concurrent.ConcurrentMap
import kotlin.concurrent.Volatile

/**
 * A cache that selects the storage of each value from the values that its computation read.
 *
 * A **frame** is an active [cacheReturn] or [guardRecursion] computation.
 * A request for an active frame is recursion. It gets a fallback, which the active frame owns.
 * A frame that reads the fallback, or a value that derives from it, gets the owner as a dependency. A frame with a dependency is **tainted**.
 *
 * - A clean frame writes to the **shared storage**. All threads read it.
 * - A tainted frame writes to the **provisional storage** of its thread. An entry there is removed when one of its owners exits.
 *
 * The result of a frame does not depend on that frame. Thus, the result of an owner goes to the shared storage, unless the owner
 * depends on another frame.
 *
 * Example for `A -> B -> A`: the inner request for `A` gets the fallback, and the outer `A` owns it. The result of `B` is
 * provisional, and a later request for `B` in `A` uses it again. When `A` exits, the fallback and the result of `B` are removed,
 * and the result of `A` goes to the shared storage.
 *
 * All cache instances share a thread's active frames and provisional entries. Thus, a dependency crosses the caches of different
 * evaluation contexts.
 * An address is the cache instance, the [CacheKey] and the element.
 * The cache also reports dependencies to [RecursionManager]. A cache that checks its stack stamp can then avoid storing a result
 * that depends on a recursion fallback or a provisional value.
 *
 * The cache owns the shared storage. It creates one map for each live [CacheKey] at the first write for the key.
 * A qualified key does not keep its qualifier alive. It keeps its base key alive and lives as long as its qualifier.
 * The cache keeps its storage while the key stays alive.
 * Recursive computations should use [TypeEvalContext.cacheReturn] so context overlays can check parent caches.
 *
 * Rules for the caller:
 * - Do all reads and writes of the participating values through this cache. Other caches that do not check [RecursionManager]'s
 *   stack stamp do not see the dependency.
 * - Keep a computation on its thread. The frames and the provisional storage are thread-local.
 * - Use an element with stable `equals` and `hashCode`.
 * - Do not change a value after it is stored.
 *
 * When to use this cache:
 * - An indicator: a [TypeEvalContext] is available at the cache site.
 * - A strong indicator: the result depends on values that this cache usually holds, such as [TypeEvalContext.getType] or
 *   `PyTypeChecker.match`. A cache that ignores [RecursionManager]'s stack stamp does not see those dependencies.
 * - Compare the lifetimes. This cache lives as long as its [TypeEvalContext]. That is shorter than the lifetime of e.g. a PSI
 *   element, which is the alternative owner of a cache. Do not use this cache for a value that must live longer than the context.
 *
 * Threads do not coordinate. A computation of the same address on another thread is not a recursion, and two threads can
 * compute the same value. The first value in the shared storage wins.
 *
 * Limits:
 * - The cache does not prove that a fallback is correct. It stores the result of an owner as clean, although the computation
 *   used the fallback. `RecursionManager` makes the same assumption.
 * - The cache does not compute a value again when a better value appears.
 * - A provisional entry has no explicit promotion to the shared storage.
 *
 * Implementation note: what to simplify after `PyReferenceBase.multiResolve` stores its result in this cache and no longer in
 * `ResolveCache`. The resolve result then carries its dependencies, and these parts lose their purpose:
 * - `PyReferenceBase.multiResolve`: remove `actuallyIncomplete`, `CachingResolver` and `USE_CACHE`. The results under an
 *   assumption are then in the cache of the assumption context, so they do not need the incomplete-code map of `ResolveCache`.
 * - `TypeEvalContextImpl.assumeType`: remove the call of `dropResolveCaches()`. It exists only to drop those results.
 * - `RecursionManager.toleratedFrames`: remove the entry for `PyReferenceBase.multiResolve` (PY-39529).
 * - The report to [RecursionManager] (`recursionGuard`, `depend`, `computeOnRecursionStack`): `ResolveCache` is its main reader.
 *   Remove it only if no other cache that checks the stack stamp reads a Python type, for example a `CachedValue` or a
 *   reference of another plugin. Without it, each computation saves one `RecursionManager` frame, and each provisional hit
 *   saves one copy of the `RecursionManager` stack.
 *
 * Maintenance: this cache is a critical part of the cache infrastructure. Change its API or its implementation only when the
 * change is necessary, and it helps most of the callers or the general purpose of the cache. If in doubt or if a change serves
 * only a corner case of one caller, make it at the caller site if possible.
 */
@ApiStatus.Internal
class TaintTrackingCache {

  /** Provides the PSI element that a scoped [CacheKey] uses to select a value's invalidation scope. */
  interface Anchored {
    val anchor: PsiElement?
  }

  /**
   * A typed namespace of the cache. [elementRetention] selects how the shared storage holds this key's elements.
   * The public constructor creates a static key. Use [scoped] only when every cached value obeys the rule in `PyBodyLocalFunctions`.
   */
  class CacheKey<T> private constructor(
    private val name: String,
    internal val elementRetention: ElementRetention,
    private val base: CacheKey<T>?,
    /** Whether [TypeEvalContext] should qualify this key by the scope owner of its PSI element or anchor. */
    val isScoped: Boolean,
  ) {
    constructor(name: String, elementRetention: ElementRetention) : this(name, elementRetention, null, false)

    /**
     * The cache holds its keys weakly, so this map is the only lasting reference to a qualified key. Without the map,
     * nothing references a qualified key, so the garbage collector removes the key and the cache drops its storage.
     *
     * The map holds a qualifier weakly. A qualified key thus lives as long as its qualifier.
     */
    private val qualifiedKeys: ConcurrentMap<Any, CacheKey<T>>? =
      if (base == null) Java11Shim.INSTANCE.createConcurrentWeakMap() else null

    /**
     * Returns the key scoped by [qualifier]. Equal qualifiers share a key. Use a qualifier with stable `equals` and `hashCode`.
     * A scoped key must obey the body-dependency rule in `PyBodyLocalFunctions`.
     */
    fun qualifiedBy(qualifier: Any): CacheKey<T> {
      checkNotNull(qualifiedKeys) { "Cannot qualify a qualified key" }
      return qualifiedKeys.computeIfAbsent(qualifier) { CacheKey(name, elementRetention, this, isScoped) }
    }

    /** The static key that this key qualifies, or this key if it is static. */
    internal val baseKey: CacheKey<T>
      get() = base ?: this

    /** Returns the key that [qualifiedBy] created for [qualifier], or null without one. */
    internal fun qualifiedKey(qualifier: Any): CacheKey<T>? = qualifiedKeys?.get(qualifier)

    internal fun qualifiedKeys(): Collection<CacheKey<T>> = qualifiedKeys?.values ?: emptyList()

    override fun toString(): String = name

    companion object {
      /**
       * Creates a key that [TypeEvalContext] qualifies by the scope owner of a PSI element or anchor.
       * Use this factory only when every cached value obeys the rule in `PyBodyLocalFunctions`.
       * A value can depend on its scope owner's body, but not another body-local function's body.
       * A value that depends on multiple body-local functions must use a static key.
       * Direct calls to [TaintTrackingCache] do not apply scope qualification.
       */
      @JvmStatic
      fun <T> scoped(name: String, elementRetention: ElementRetention): CacheKey<T> =
        CacheKey(name, elementRetention, null, true)
    }
  }

  /** The outcome of a [cacheReturn] or [guardRecursion] request. */
  enum class Outcome(val id: String) {
    HIT("hits"),
    RECURSION("recursions"),
    COMPUTATION("computations"),
  }

  /** Receives the outcome of each [cacheReturn] or [guardRecursion] request. */
  fun interface Probe {
    fun record(key: CacheKey<*>, outcome: Outcome)
  }

  /** How the shared storage holds an element. It holds each value softly. */
  enum class ElementRetention {
    /**
     * For an element that other code holds, for example a PSI element. The registry keys select weak or soft keys.
     * If both keys are off, the map holds the element strongly.
     */
    WEAK,

    /**
     * For an element that the caller builds for each request, for example a data class or a pair.
     * Only the storage holds such an element, so a weak reference loses the entry at the next garbage collection.
     */
    STRONG,
  }

  /** The result of [get]. A cached null is a [Hit] with a null value. */
  sealed interface CachedValue<out T> {
    data class Hit<out T>(val value: T) : CachedValue<T>
    data object Miss : CachedValue<Nothing>
  }

  private val sharedStorages: ConcurrentMap<CacheKey<*>, SharedStorage<*>> =
    Java11Shim.INSTANCE.createConcurrentWeakMap(HashingStrategy.identity())

  /** The static keys of the keys in [sharedStorages]. With them, [clear] finds the storages of a qualifier without a scan. */
  private val baseKeys: MutableSet<CacheKey<*>> =
    Collections.newSetFromMap(Java11Shim.INSTANCE.createConcurrentWeakMap(HashingStrategy.identity()))

  /**
   * Returns the value at ([key], [element]). The provisional storage of the current thread has priority over the shared storage.
   *
   * A provisional hit adds the owners of the entry to the dependencies of the current frame.
   */
  fun <T> get(key: CacheKey<T>, element: Any): CachedValue<T> {
    val state = threadState.get()
    if (state != null && state.provisional.isNotEmpty()) {
      val entry = state.provisional[Address(this, key, element)]
      if (entry != null) {
        state.depend(entry.dependencies)
        @Suppress("UNCHECKED_CAST")
        return CachedValue.Hit(entry.value as T)
      }
    }
    @Suppress("UNCHECKED_CAST")
    val storage = sharedStorages[key] as SharedStorage<T>?
    return storage?.get(element) ?: CachedValue.Miss
  }

  /**
   * Runs [computation] in a new frame and returns its result. It reads no stored value and stores no result.
   *
   * With an active frame for the address, the call is recursive and returns [recursionFallback].
   * The calling frame gets the dependencies of the result, as in [cacheReturn].
   */
  fun <T> guardRecursion(key: CacheKey<T>, element: Any, recursionFallback: T, computation: Computable<out T>): T =
    computeInFrame(key, element, recursionFallback, store = false, computation)

  /**
   * Returns the value at ([key], [element]). On a miss with no active frame for the address, it runs [computation] in a new frame
   * and stores the result.
   *
   * On a miss with an active frame for the address, the call is recursive. It stores and returns [recursionFallback] as a
   * provisional entry owned by that frame.
   *
   * A new frame is clean. It does not get the dependencies of the calling frame.
   *
   * When the frame exits, the entries that depend on it are removed. The result goes to the shared storage if it depends on no
   * other frame. Otherwise, it goes to the provisional storage, and the calling frame gets its dependencies.
   *
   * If the shared storage has a value from another thread, that value stays, and this function returns it.
   * If [computation] throws, no result is stored, and the calling frame gets no dependencies.
   */
  fun <T> cacheReturn(key: CacheKey<T>, element: Any, recursionFallback: T, computation: Computable<out T>): T {
    when (val cached = get(key, element)) {
      is CachedValue.Hit -> {
        probe?.record(key, Outcome.HIT)
        return cached.value
      }
      CachedValue.Miss -> {}
    }
    return computeInFrame(key, element, recursionFallback, store = true, computation)
  }

  private fun <T> computeInFrame(
    key: CacheKey<T>,
    element: Any,
    recursionFallback: T,
    store: Boolean,
    computation: Computable<out T>,
  ): T {
    val address = Address(this, key, element)
    val activeState = threadState.get()
    if (activeState != null) {
      val activeFrame = activeState.activeFrames[address]
      if (activeFrame != null) {
        val dependencies = setOf(activeFrame)
        if (store) {
          activeState.putProvisional(address, recursionFallback, dependencies)
        }
        activeState.depend(dependencies)
        probe?.record(key, Outcome.RECURSION)
        return recursionFallback
      }
    }

    val state = activeState ?: ThreadState().also { threadState.set(it) }
    probe?.record(key, Outcome.COMPUTATION)
    val frame = Frame(address)
    state.push(frame)
    val result = try {
      computeOnRecursionStack(frame, computation)
    }
    finally {
      state.pop(frame)
      if (state.isIdle()) {
        threadState.remove()
      }
    }

    val dependencies = frame.resultDependencies()
    if (dependencies.isEmpty()) {
      return if (store) sharedStorage(key).publish(element, result) else result
    }
    // Each remaining owner is a caller of the frame. Thus, a calling frame exists.
    if (store) {
      state.putProvisional(address, result, dependencies)
    }
    state.currentFrame().addDependencies(dependencies)
    return result
  }

  /**
   * This is WIP. It currently does not work due to the following situation.
   * Example:
   * ```
   * x = A()
   * while keep_going():
   *     x = x.bar()  # The anchor is the right-hand x, before the dot.
   * ```
   * assumeValue supplies the right answer to getType(x). The problem is that the resolver can stop before it asks for that answer.
   * The previous trace started inside getTypeByControlFlow(x). Keep its caller on the stack and look at the first pass:
   * resolve(bar, C)                       ← still active
   *   getTypeByControlFlow(x, C)
   *     ENTER loop, pass 1
   *       assumeValue(x, A)
   *         evaluate x.bar()
   *           resolve(bar, C)             ← same reference, same context
   */
  @Deprecated("This is WIP. It currently does not work.")
  fun <T, R> assumeValue(
    key: CacheKey<T>,
    element: Any,
    value: T,
    recursionFallback: R,
    computation: Computable<out R>,
  ): R {
    val address = Address(this, key, element)
    val assumptionAddress = Address(this, key, AssumptionAddress(address))
    val parent = threadState.get()
    val activeFrame = parent?.activeFrames?.get(assumptionAddress)
    if (activeFrame != null) {
      parent.depend(setOf(activeFrame))
      return recursionFallback
    }

    val caller = parent?.currentFrame()
    val state = parent ?: ThreadState().also { threadState.set(it) }
    val previous = state.provisional[address]
    val frame = Frame(assumptionAddress)
    state.push(frame)
    try {
      cacheValue(key, element, value, tainted = true)
      val result = computeOnRecursionStack(frame, computation)
      caller?.addDependencies(frame.resultDependencies())
      return result
    }
    finally {
      state.pop(frame)
      if (previous != null) state.provisional[address] = previous
      if (state.isIdle()) threadState.remove()
    }
  }

  /**
   * Stores [value] at ([key], [element]) with the dependencies of the current frame. Without a dependency, the value goes to the
   * shared storage, unless the shared storage has a value for the address. A false [tainted] does not remove a dependency.
   *
   * With [tainted], an active frame is required. The value also depends on that frame, but this call does not change the frame's
   * dependencies. The entry lives until the frame exits. A frame that reads the entry gets its dependencies.
   */
  fun <T> cacheValue(key: CacheKey<T>, element: Any, value: T, tainted: Boolean = false) {
    val state = threadState.get()
    if (state == null) {
      check(!tainted) { "A tainted value needs an active frame" }
      sharedStorage(key).publish(element, value)
      return
    }
    val frame = state.currentFrame()
    val dependencies = if (tainted) frame.dependencies + frame else frame.dependencies
    if (dependencies.isEmpty()) {
      sharedStorage(key).publish(element, value)
    }
    else {
      state.putProvisional(Address(this, key, element), value, dependencies)
    }
  }

  /**
   * Makes the current frame depend on itself. Each value that the frame stores later goes to the provisional storage, and it is
   * removed when the frame exits. The result of the frame does not change its storage.
   */
  fun taint() {
    val frame = checkNotNull(threadState.get()) { "taint() needs an active frame" }.currentFrame()
    frame.addDependencies(setOf(frame))
  }

  /** The number of values of [key] in the shared storage. A static key includes its qualified keys. */
  @TestOnly
  fun <T> size(key: CacheKey<T>): Int {
    val size = sharedStorages[key]?.size ?: 0
    return size + key.qualifiedKeys().sumOf { sharedStorages[it]?.size ?: 0 }
  }

  /**
   * Clears the shared values of the keys that [qualifier] qualifies and of all static keys. Returns the number of cleared values. Examples
   * of static keys are [PyTypeChecker#MATCH_CACHE_KEY] and [PyDataclassClassMembersProvider#CUSTOM_MEMBER_CACHE_KEY].
   *
   * A static key and each of its qualified keys have separate storages, and they can exist at the same time.
   * A value under a static key has no qualifier, so the cache cannot tell which qualifier it depends on.
   * Thus, each call clears the storage of each static key, for any [qualifier].
   * The storages of the other qualifiers stay.
   *
   * This function does not clear the provisional storages, and it does not stop the active frames.
   * Call it only when no thread has an active frame, for example in a write action.
   * Else an active frame can publish a value that it computed before the call.
   */
  fun clear(qualifier: PsiElement): Int {
    var cleared = 0
    for (base in baseKeys) {
      for (key in listOfNotNull(base, base.qualifiedKey(qualifier))) {
        val storage = sharedStorages[key] ?: continue
        cleared += storage.size
        storage.clear()
      }
    }
    return cleared
  }

  /** Removes all values from the shared storage. Call it only when no thread has an active frame. */
  @TestOnly
  fun clear() {
    sharedStorages.values.forEach { it.clear() }
  }

  @Suppress("UNCHECKED_CAST")
  private fun <T> sharedStorage(key: CacheKey<T>): SharedStorage<T> {
    return sharedStorages.computeIfAbsent(key) {
      baseKeys.add(key.baseKey)
      SharedStorage<T>(createMap(key.elementRetention))
    } as SharedStorage<T>
  }

  @Suppress("UNCHECKED_CAST")
  private fun <T> computeOnRecursionStack(frame: Frame, computation: Computable<out T>): T =
    recursionGuard.computePreventingRecursion<T, RuntimeException>(frame, false) { computation.compute() } as T

  private class SharedStorage<T>(private val map: MutableMap<Any, Any>) {
    fun get(element: Any): CachedValue<T> {
      val stored = map[element] ?: return CachedValue.Miss
      return CachedValue.Hit(unmask(stored))
    }

    /** Stores [value] unless the storage has a value for [element], and returns the stored value. */
    fun publish(element: Any, value: T): T {
      val masked = mask(value)
      val stored = map.putIfAbsent(element, masked) ?: return value
      return unmask(stored)
    }

    val size: Int
      get() = map.size

    fun clear() {
      map.clear()
    }

    private fun mask(value: T): Any = value ?: NullMarker

    @Suppress("UNCHECKED_CAST")
    private fun unmask(stored: Any): T = (if (stored === NullMarker) null else stored) as T
  }

  /** Stands for a null value in a shared storage. */
  private object NullMarker

  private data class Address(val cache: TaintTrackingCache, val key: CacheKey<*>, val element: Any)

  private data class AssumptionAddress(val address: Address)

  /** A value in the provisional storage. [dependencies] is not empty. */
  private class Entry(val value: Any?, val dependencies: Set<Frame>)

  private class Frame(val address: Address) {
    /** The owners of the fallbacks from which this frame derives. Each owner is this frame or one of its callers. */
    var dependencies: Set<Frame> = emptySet()
      private set

    private var dependents: MutableList<Address>? = null

    fun addDependencies(owners: Set<Frame>) {
      if (!dependencies.containsAll(owners)) {
        dependencies = dependencies + owners
      }
    }

    /** The dependencies of the result of this frame. The result does not depend on the frame that computes it. */
    fun resultDependencies(): Set<Frame> = if (this in dependencies) dependencies - this else dependencies

    /** Records that the provisional entry at [address] depends on this frame. */
    fun addDependent(address: Address) {
      val addresses = dependents ?: ArrayList<Address>().also { dependents = it }
      addresses.add(address)
    }

    fun dependents(): List<Address> = dependents ?: emptyList()
  }

  /** The frames and the provisional storage of one thread. */
  private class ThreadState {
    private val stack = ArrayList<Frame>()
    val activeFrames = HashMap<Address, Frame>()
    val provisional = HashMap<Address, Entry>()

    fun isIdle(): Boolean = stack.isEmpty()

    fun currentFrame(): Frame = stack.last()

    fun depend(owners: Set<Frame>) {
      currentFrame().addDependencies(owners)
      // Report every read. A cache may take its stack stamp after an earlier dependency.
      for (owner in owners) {
        recursionGuard.prohibitResultCaching(owner)
      }
    }

    fun push(frame: Frame) {
      stack.add(frame)
      activeFrames[frame.address] = frame
    }

    /** Removes [frame], which is the current frame, and each provisional entry that depends on it. */
    fun pop(frame: Frame) {
      stack.removeLast()
      activeFrames.remove(frame.address)
      for (address in frame.dependents()) {
        // A newer entry at the same address possibly does not depend on the frame. `dependents` only grows, and `cacheValue`
        // can overwrite an entry with other dependencies. Example for the stacked frames `C -> A -> B`:
        // Frame A stores X{A}, then the inner frame B first calls C recursively and then stores a new value for X, i.e., X{C}.
        // Hence, when A exits, X{C} stays until C exits.
        if (provisional[address]?.dependencies?.contains(frame) == true) {
          provisional.remove(address)
        }
      }
    }

    fun putProvisional(address: Address, value: Any?, dependencies: Set<Frame>) {
      provisional[address] = Entry(value, dependencies)
      for (owner in dependencies) {
        owner.addDependent(address)
      }
    }
  }

  companion object {
    /** The probe for all cache instances. It is null outside a measurement. */
    @Volatile
    var probe: Probe? = null

    /** The state of each thread that has an active frame. All cache instances share it. */
    private val threadState = ThreadLocal<ThreadState>()

    private val recursionGuard = RecursionManager.createGuard<Frame>("TaintTrackingCache")

    /** Creates a concurrent map that holds its keys as [elementRetention] says and its values softly. */
    fun <K, V> createMap(elementRetention: ElementRetention): ConcurrentMap<K & Any, V & Any> =
      when (elementRetention) {
        ElementRetention.STRONG -> CollectionFactory.createConcurrentSoftValueMap()
        ElementRetention.WEAK -> createRegistrySelectedMap()
      }

    private fun <K, V> createRegistrySelectedMap(): ConcurrentMap<K & Any, V & Any> {
      // In the current implementation, this value is only used to initialize the map and is basically ignored
      // Just in case, set it to a reasonable value
      // `Runtime.availableProcessors` shouldn't be called here, as that is a potentially expensive operation
      val concurrencyLevel = 4
      if (Registry.`is`("python.typing.weak.keys.type.eval.context")) {
        return CollectionFactory.createConcurrentWeakKeySoftValueMap(
          10,
          0.75f,
          concurrencyLevel,
          HashingStrategy.canonical<K>()
        )
      }
      else if (Registry.`is`("python.typing.soft.keys.type.eval.context")) {
        return CollectionFactory.createConcurrentSoftKeySoftValueMap(10, 0.75f, concurrencyLevel)
      }
      else {
        return CollectionFactory.createConcurrentSoftValueMap()
      }
    }
  }
}
