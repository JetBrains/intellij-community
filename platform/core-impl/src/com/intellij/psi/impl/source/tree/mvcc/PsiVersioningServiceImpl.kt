// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.mvcc

import com.intellij.concurrency.IntelliJContextElement
import com.intellij.concurrency.currentThreadContext
import com.intellij.concurrency.installThreadContext
import com.intellij.lang.ASTNode
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.allowUsingFrozenPsi
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.UserDataHolder
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.psi.PsiElement
import com.intellij.psi.impl.source.tree.CompositePsiElement
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.impl.source.tree.TreeElement
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.psi.util.ParameterizedCachedValue
import com.intellij.psi.util.ParameterizedCachedValueProvider
import com.intellij.psi.util.PsiVersioningService
import com.intellij.psi.util.PsiVersioningService.Caches.CachedValueResult
import com.intellij.psi.util.PsiVersioningService.Caches.CachedValueResult.Available
import com.intellij.psi.util.PsiVersioningService.Caches.CachedValueResult.Refused
import com.intellij.psi.util.PsiVersioningService.Caches.CountedRejections
import com.intellij.util.CachedValueBase
import com.intellij.util.asSafely
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds

internal class PsiVersioningServiceImpl : PsiVersioningService {

  private companion object {
    private const val COMPUTATION_DELAY_REGISTRY_KEY = "psi.versioning.cached.value.computation.delay.ms"
  }

  /**
   * The cached values that a background read action computes now.
   * They prevent a second computation of the same cached value.
   */
  private val scheduledComputations: MutableSet<ScheduledComputation> = ConcurrentHashMap.newKeySet()

  override fun <T> runInVersionedEnvironment(node: ASTNode, action: () -> T): T {
    val versioned = node.asSafely<TreeElement>()?.isVersioned ?: return action()
    return InternalPsiVersioning.inVersionedEnvironment(versioned, action::invoke)
  }

  override fun <T> runAndFreezePsiVersion(action: () -> T): T {
    return if (allowUsingFrozenPsi) {
      InternalPsiVersioning.freezePsiVersion(action)
    } else {
      runReadActionBlocking {
        action()
      }
    }
  }

  class OpaquePsiVersionImpl(val actualVersion: Long) : PsiVersioningService.OpaquePsiVersion {
    override fun equals(other: Any?): Boolean {
      return other is OpaquePsiVersionImpl && actualVersion == other.actualVersion
    }

    override fun hashCode(): Int {
      return actualVersion.hashCode()
    }

    override fun toString(): String {
      return "OpaquePsiVersion($actualVersion)"
    }
  }

  override fun doForkTimeline(): PsiVersioningService.OpaquePsiVersion {
    require(getCurrentVersion() % InternalPsiVersioning.MAIN_TIMELINE_DELTA == 0L) {
      "It is not allowed to fork an already forked timeline. Ensure that you don't have `executeWithTimeline` in your stacktrace"
    }
    val forkedVersion = capturePublishedFork()
    return OpaquePsiVersionImpl(forkedVersion)
  }

  fun capturePublishedFork(): Long {
    while (true) {
      val currentVersion = getCurrentVersion() // atomic read #1
      val forkedTimelineVersion = currentVersion + InternalPsiVersioning.FORKED_TIMELINE_DELTA
      InternalPsiVersioning.PsiVersionRegistry.instance.rememberFrozenVersionUnsafe(forkedTimelineVersion)
      InternalPsiVersioning.PsiVersionRegistry.instance.rememberFrozenVersionUnsafe(currentVersion)
      val currentVersion2 = getCurrentVersion() // atomic read #2
      if (currentVersion == currentVersion2) {
        // nothing has changed while we were modifying frozen version maps
        // so everything is now correctly published, we can safely return data
        return forkedTimelineVersion
      } else {
        // current version has advanced while we were publishing data
        // now we need to roll back the side effects and try again
        InternalPsiVersioning.PsiVersionRegistry.instance.forgetFrozenVersionUnsafe(forkedTimelineVersion)
        InternalPsiVersioning.PsiVersionRegistry.instance.forgetFrozenVersionUnsafe(currentVersion)
      }
    }
  }

  override fun doForgetForkedTimeline(opaqueVersion: PsiVersioningService.OpaquePsiVersion) {
    require(opaqueVersion is OpaquePsiVersionImpl) {
      "$opaqueVersion must be created by ${PsiVersioningServiceImpl::class.simpleName}"
    }
    InternalPsiVersioning.PsiVersionRegistry.instance.forgetFrozenVersionUnsafe(opaqueVersion.actualVersion)
    InternalPsiVersioning.PsiVersionRegistry.instance.forgetFrozenVersionUnsafe(opaqueVersion.actualVersion - InternalPsiVersioning.FORKED_TIMELINE_DELTA)
  }

  override fun doGetCurrentOpaqueVersion(): PsiVersioningService.OpaquePsiVersion? {
    if (!InternalPsiVersioning.isInForkedTimeline()) {
      return null
    }
    return OpaquePsiVersionImpl(getCurrentVersion())
  }

  override fun <T> doExecuteWithTimeline(
    opaqueVersion: PsiVersioningService.OpaquePsiVersion,
    action: () -> T,
  ): T {
    require(opaqueVersion is OpaquePsiVersionImpl) {
      "$opaqueVersion must be created by ${PsiVersioningServiceImpl::class.simpleName}"
    }
    return if (allowUsingFrozenPsi) {
      InternalPsiVersioning.exclusivePsiModificationScopeWithExplicitVersion(opaqueVersion.actualVersion, action)
    } else {
      WriteIntentReadAction.compute(action)
    }
  }

  override fun getCurrentVersion(): Long {
    return InternalPsiVersioning.getCurrentPsiVersion()
  }

  override fun getNextSibling(element: PsiElement, version: Long): PsiElement? {
    return when (element) {
      is CompositePsiElement -> element.getTreeNextVersioned(version)?.psi
      is LeafPsiElement -> element.getTreeNextVersioned(version)?.psi
      else -> element.nextSibling
    }
  }

  override fun getPrevSibling(element: PsiElement, version: Long): PsiElement? {
    // todo: optimize in the future
    return element.prevSibling
  }

  override fun getParent(element: PsiElement, version: Long): PsiElement? {
    return when (element) {
      // do not optimize CompositePsiElement! there are some custom overrides for getParent of this class, it is not under full control of the Platform.
      //is CompositePsiElement -> element.getTreeParentVersioned(version)?.psi
      is LeafPsiElement -> element.getTreeParentVersioned(version)?.psi
      else -> element.parent
    }
  }

  override fun getFirstChild(element: PsiElement, version: Long): PsiElement? {
    return when (element) {
      is CompositePsiElement -> element.getFirstChildNodeVersioned(version)?.psi
      else -> element.firstChild
    }
  }

  override fun checkIsInsideVersioningButNotLocks(): Boolean = InternalPsiVersioning.isInsideVersioningButNotLocks()

  override fun <T> doCountRejections(action: () -> T): CountedRejections<T> {
    if (!PsiVersioningService.isInsideVersioningButNotLocks()) {
      return CountedRejections(action(), 0)
    }
    val context = currentThreadContext()
    val counter = RejectionCounter(context[RejectionCounter])
    val value = installThreadContext(context + counter, replace = true) {
      action()
    }
    return CountedRejections(value, counter.count.get())
  }

  /**
   * Adds one rejection to each [doCountRejections] that runs now in the current thread context.
   */
  private fun recordRejection() {
    var counter = currentThreadContext()[RejectionCounter]
    while (counter != null) {
      counter.count.incrementAndGet()
      counter = counter.parent
    }
  }

  override fun <T> doGetCachedValueMaybeCompute(
    context: PsiElement,
    provider: CachedValueProvider<T>,
  ): CachedValueResult<T> {
    if (!InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      return Available(CachedValuesManager.getCachedValue(context, provider))
    }
    val key: Key<out CachedValue<T>> = CachedValuesManager.getGlobalKeyForClass(provider.javaClass)
    val upToDate = getUpToDateOrNull<T, PsiElement>(context.getUserData(key as Key<*>), context)
    if (upToDate == null) {
      scheduleComputation(context.project, context, key) {
        CachedValuesManager.getCachedValue(context, provider)
      }
      recordRejection()
      return Refused
    }
    return Available(upToDate.get())
  }

  override fun <T> doGetCachedValueMaybeCompute(
    project: Project,
    dataHolder: UserDataHolder,
    key: Key<CachedValue<T>>,
    provider: CachedValueProvider<T>,
    trackValue: Boolean,
  ): CachedValueResult<T> {
    if (!InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      return Available(CachedValuesManager.getManager(project).getCachedValue(dataHolder, key, provider, trackValue))
    }
    val upToDate = getUpToDateOrNull<T, Nothing?>(dataHolder.getUserData(key), null)
    if (upToDate == null) {
      scheduleComputation(project, dataHolder, key) {
        CachedValuesManager.getManager(project).getCachedValue(dataHolder, key, provider, trackValue)
      }
      recordRejection()
      return Refused
    }
    return Available(upToDate.get())
  }

  override fun <T, P> doGetParameterizedCachedValueMaybeCompute(
    project: Project,
    dataHolder: UserDataHolder,
    key: Key<ParameterizedCachedValue<T, P>>,
    provider: ParameterizedCachedValueProvider<T, P>,
    trackValue: Boolean,
    parameter: P,
  ): CachedValueResult<T> {
    if (!InternalPsiVersioning.isInsideVersioningButNotLocks()) {
      return Available(CachedValuesManager.getManager(project).getParameterizedCachedValue(dataHolder, key, provider, trackValue, parameter))
    }
    val upToDate = getUpToDateOrNull<T, P>(dataHolder.getUserData(key), parameter)
    if (upToDate == null) {
      scheduleComputation(project, dataHolder, key) {
        CachedValuesManager.getManager(project).getParameterizedCachedValue(dataHolder, key, provider, trackValue, parameter)
      }
      recordRejection()
      return Refused
    }
    return Available(upToDate.get())
  }

  /**
   * Returns a supplier of the up-to-date value in [stored], or `null` when [stored] has no up-to-date value.
   * The supplier returns `null` when the cached value is `null`. Such a value is present, so it needs no computation.
   */
  private fun <T, P> getUpToDateOrNull(stored: Any?, parameter: P): Supplier<T>? {
    @Suppress("UNCHECKED_CAST")
    return when (stored) {
      null -> null
      is CachedValueBase<*> -> stored.upToDateOrNull as Supplier<T>?
      is CachedValue<*> -> (stored as CachedValue<T>).upToDateOrNull
      is ParameterizedCachedValue<*, *> -> {
        stored as ParameterizedCachedValue<T, P>
        if (stored.hasUpToDateValue()) Supplier { stored.getValue(parameter) } else null
      }
      else -> error("Unknown stored value: $stored")
    }
  }

  /**
   * Runs [computation] in a background read action, so that the next access in a versioned environment can find the value.
   * It does nothing when the same cached value is already scheduled.
   * It skips [computation] when [dataHolder] is a PSI element that became invalid.
   * The registry key [COMPUTATION_DELAY_REGISTRY_KEY] sets a synthetic delay in milliseconds before the read action.
   */
  private fun scheduleComputation(project: Project, dataHolder: UserDataHolder, key: Key<*>, computation: () -> Unit) {
    val scheduled = ScheduledComputation(dataHolder, key)
    if (!scheduledComputations.add(scheduled)) {
      return
    }
    val job = try {
      project.service<ScopeService>().scope.launch {
        val delayMs = RegistryManager.getInstanceAsync().intValue(COMPUTATION_DELAY_REGISTRY_KEY, 0)
        if (delayMs > 0) {
          delay(delayMs.milliseconds)
        }
        readAction {
          if (dataHolder !is PsiElement || dataHolder.isValid) {
            computation()
          }
        }
      }
    }
    catch (e: Throwable) {
      scheduledComputations.remove(scheduled)
      throw e
    }
    job.invokeOnCompletion {
      scheduledComputations.remove(scheduled)
    }
  }

  /**
   * The rejection count of one [doCountRejections]. It links to the counter of the enclosing [doCountRejections].
   */
  private class RejectionCounter(val parent: RejectionCounter?) : CoroutineContext.Element, IntelliJContextElement {
    companion object Key : CoroutineContext.Key<RejectionCounter>

    val count: AtomicInteger = AtomicInteger()

    override fun produceChildElement(parentContext: CoroutineContext, isStructured: Boolean): IntelliJContextElement = this

    override val key: CoroutineContext.Key<*> = Key
  }

  /**
   * Identifies a cached value by the identity of its holder and its key.
   * Some PSI elements override [equals], so the holder is compared by identity.
   */
  private class ScheduledComputation(val dataHolder: UserDataHolder, val key: Key<*>) {
    override fun equals(other: Any?): Boolean {
      return other is ScheduledComputation && dataHolder === other.dataHolder && key === other.key
    }

    override fun hashCode(): Int {
      return 31 * System.identityHashCode(dataHolder) + key.hashCode()
    }
  }

  @Service(Service.Level.PROJECT)
  private class ScopeService(val scope: CoroutineScope)
}
