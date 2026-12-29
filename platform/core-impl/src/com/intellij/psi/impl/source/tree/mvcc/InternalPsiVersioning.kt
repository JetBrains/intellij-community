// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.mvcc

import com.intellij.concurrency.ExternalIntelliJContextElement
import com.intellij.concurrency.IntelliJThreadContextElement
import com.intellij.concurrency.currentThreadContext
import com.intellij.concurrency.installThreadContext
import com.intellij.openapi.application.AccessToken
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadActionListener
import com.intellij.openapi.application.TransferredWriteActionListener
import com.intellij.openapi.application.WriteActionListener
import com.intellij.openapi.application.WriteIntentReadActionListener
import com.intellij.openapi.application.WriteLockReacquisitionListener
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.progress.Cancellation
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.util.PsiVersioningService
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.runSuppressing
import kotlinx.coroutines.ThreadContextElement
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Supplier
import kotlin.coroutines.CoroutineContext

// object is used for namespace qualification
/**
 * Low-level access to the PSI versions and the forked PSI timelines.
 *
 * To keep a separate value for each PSI version or timeline, use [VersionedPsiReference].
 * Do not use [getCurrentPsiVersion] or [isInForkedTimeline] as a key to separate the timelines.
 */
@Internal
object InternalPsiVersioning {

  private val PERSISTENT_PSI_ENABLED: Boolean by lazy { Registry.`is`("psi.enable.persistent.syntax.tree", false) }
  private const val NESTED_LOCKS_THREADING_SUPPORT_CLASS_NAME = "com.intellij.platform.locking.impl.NestedLocksThreadingSupport"
  private const val SUSPENDING_WRITE_ACTION_METHOD_NAME = "executeSuspendingWriteAction"

  private const val LOCK_PROHIBITION_FREEZE_PSI_VERSION_ADVICE = "Lock usage is forbidden by `PsiVersioningService#freezePsiVersion`. It is not allowed to use locks while PSI snapshot is frozen."
  private const val LOCK_PROHIBITION_FORKED_TIMELINE_ADVICE = "Lock usage is forbidden by `PsiVersioningService#executeWithTimeline`. It is not allowed to use locks while computation in a forked timeline is running."

  /**
   * PSI Versions are represented as a [Long].
   * Each time write action finishes, we increment the modified version by [MAIN_TIMELINE_DELTA].
   *
   * Note, that [MAIN_TIMELINE_DELTA] is not equal to `1`.
   * This is because we sometimes want to perform changes on top of some snapshot, but not publish such changes as write action does.
   * An example is lightweight commit -- we might want to modify a snapshot of syntax tree without letting anyone to observe it.
   *
   * [FORKED_TIMELINE_DELTA] is used to increment the version when exclusive modification is performed.
   *
   * We can graphically represent the version history in the following way:
   * ```text
   * forked versions:        ------- 3         ------ 7
   *                        /                 /
   * main versions:   >--- 2 ------ 4 ------ 6 ------ 8 -->
   * ```
   * Here, `3` and `7` are forked versions, which are created when exclusive modification is performed.
   *
   * Technically, there is no restriction on how many forks we can make -- e.g., [MAIN_TIMELINE_DELTA] can be more than `2`,
   * and we could have many possible [FORKED_TIMELINE_DELTA], but the number of such exclusive scopes must be bounded by some static constant.
   * We use `2` because it is enough for our purposes for now.
   *
   * Such approach means that we reserve least significant bits for marking branching into new versions.
   * We also could use the most significant bits, but we think that it is nicer to debug versioning when versions themselves look adequate.
   */
  internal const val MAIN_TIMELINE_DELTA: Long = 2L

  internal const val FORKED_TIMELINE_DELTA: Long = 1L


  // it is important that this property is final so that JIT is able to optimize away such calls in production
  @TestOnly
  val IS_UNDER_TESTING: Boolean = System.getProperty("idea.is.unit.tests").toBoolean()

  private val injectionHook: ThreadLocal<Runnable?> = ThreadLocal.withInitial { null }

  @TestOnly
  fun <T> withInjectionHook(injectionHook: Runnable, computation: () -> T): T {
    val prev = this.injectionHook.get()
    this.injectionHook.set(injectionHook)
    try {
      return computation()
    } finally {
      this.injectionHook.set(prev)
    }
  }

  // a reading operation with the available psi version
  fun <T> freezePsiVersion(action: () -> T): T {
    if (ApplicationManager.getApplication().isReadAccessAllowed) {
      return action()
    }
    val registry = PsiVersionRegistry.instance
    return ApplicationManagerEx.getApplicationEx().withLocksProhibited(LOCK_PROHIBITION_FREEZE_PSI_VERSION_ADVICE) {
      if (isInsideVersioningButNotLocks()) {
        val currentVersion = getCurrentPsiVersion()
        registry.rememberFrozenVersion(currentVersion) {
          initFreezePsiVersionSection(false, currentVersion).use {
            action()
          }
        }
      }
      else {
        registry.rememberLatestPublishedVersion { frozenVersion ->
          initFreezePsiVersionSection(false, frozenVersion).use {
            action()
          }
        }
      }
    }
  }

  @JvmStatic
  fun assertNotInFreezePsiVersion() {
    if (PsiVersionFreezeMarker.isAvailable()) {
      error("This function is not allowed inside `freezePsiVersion` block")
    }
  }


  fun <T> exclusivePsiModificationScopeWithExplicitVersion(version: Long, action: () -> T): T {
    val applicationEx = ApplicationManagerEx.getApplicationEx()
    if (applicationEx.isWriteAccessAllowed || applicationEx.isWriteIntentLockAcquired) {
      return action()
    }
    require(version % MAIN_TIMELINE_DELTA != 0L) {
      "Cannot execute exclusive modification scope with version $version. The scope must be forked with `forkTimeline`"
    }
    val existingAdvice = applicationEx.lockProhibitedAdvice
    return applicationEx.withLocksProhibited(LOCK_PROHIBITION_FORKED_TIMELINE_ADVICE + if (existingAdvice == null) "" else "\nPrevious reason: $existingAdvice") {
      initFreezePsiVersionSection(true, version).use {
        action()
      }
    }
  }

  @JvmStatic
  fun getCurrentPsiVersionInsideFrozenPsi(): Long? {
    if (ApplicationManager.getApplication().isReadAccessAllowed) {
      return null
    }
    return getVersionFromThreadContext()
  }

  private fun getVersionFromThreadContext(): Long? {
    // the retrieval of the thread context is expensive, so we do it only once
    val context = currentThreadContext()
    val writeVersion = context[PsiVersionWriteContextElement.Key]
    if (writeVersion != null) {
      // the case where we are in currently running write action
      return writeVersion.version
    }
    return context[PsiVersionFreezeMarker.Key]?.version
  }

  /**
   * Helper function to check invariants of versioned PSI. Should not be used for business logic.
   */
  @JvmStatic
  fun isInsideVersioningButNotLocks(): Boolean {
    return getCurrentPsiVersionInsideFrozenPsi() != null
  }

  /**
   * An analogue of [ThreadingAssertions.assertReadAccess] but permits running in a versioned environment.
   *
   * ```kotlin
   * runReadAction {
   *   assertReadAccessOrVersionedEnvironment() // does not throw
   * }
   * freezePsiVersion {
   *   assertReadAccessOrVersionedEnvironment() // does not throw
   * }
   * ```
   */
  @JvmStatic
  fun assertReadAccessOrVersionedEnvironment() {
    isInsideVersioningElseSoftAssertReadAccess()
  }

  /**
   * Low-level function that allows to bypass a number of calls to `assertReadAccess`.
   *
   * @return `true` if the current computation runs in a versioned environment without locks.
   * Otherwise, it reports a missing read access as [ThreadingAssertions.softAssertReadAccess] does, and returns `false`.
   */
  @JvmStatic
  fun isInsideVersioningElseSoftAssertReadAccess(): Boolean {
    val application = ApplicationManager.getApplication()
    if (application.isReadAccessAllowed) {
      if (application.lockProhibitedAdvice != null) {
        // the read access is a violation when locks are forbidden; let the assertion report it
        ThreadingAssertions.softAssertReadAccess()
      }
      return false
    }
    if (getVersionFromThreadContext() != null) {
      return true
    }
    ThreadingAssertions.softAssertReadAccess()
    return false
  }

  /**
   * Checks whether the current computation runs in [com.intellij.psi.util.PsiVersioningService.doExecuteWithTimeline]
   *
   * It is better to avoid branching on this condition. It is intended to be used only in low-level Platform code that needs to react to isolated execution.
   *
   * To keep a separate value for each PSI version or timeline, use [VersionedPsiReference].
   * Do not use this method or [getCurrentPsiVersion] as a key to separate the timelines.
   */
  @JvmStatic
  fun isInForkedTimeline(): Boolean {
    return getCurrentPsiVersion() % MAIN_TIMELINE_DELTA != 0L
  }

  /**
   * Checks whether [PsiVersioningService.forkTimeline] created [forkedVersion] from exactly the main version [mainVersion].
   *
   * Returns `true` when the PSI is not versioned, because each timeline then sees the same PSI.
   */
  internal fun isForkedFrom(forkedVersion: PsiVersioningService.OpaquePsiVersion, mainVersion: Long): Boolean {
    if (forkedVersion !is PsiVersioningServiceImpl.OpaquePsiVersionImpl) {
      return true
    }
    return forkedVersion.actualVersion == mainVersion + FORKED_TIMELINE_DELTA
  }

  /**
   * Returns the PSI version of the current computation.
   *
   * To keep a separate value for each PSI version or timeline, use [VersionedPsiReference].
   * Do not use this version as a key to separate the timelines.
   */
  @JvmStatic
  fun getCurrentPsiVersion(): Long {
    val tlValue = threadLocalVersioningTracker.get()
    if (tlValue != null) {
      runInjectionHook()
      return tlValue
    }
    // Unfortunately, throughout our codebase we have interactions with PSI that are not protected by any lock, especially in tests
    // Technically, it is possible to wrap all such cases in a read action/freezePsiVersion, but we decided to avoid useless assertions for now
    // also, this is a very hot path, so we'd like to avoid retrieval of service here
    val returnValue = PsiVersionRegistry.instance.latestPublishedVersion

    runInjectionHook()

    return returnValue
  }

  fun runInjectionHook() {
    if (IS_UNDER_TESTING) {
      injectionHook.get()?.run()
    }
  }

  /**
   * A version that is used to mark an element as versioned or non-versioned
   */
  @JvmStatic
  fun getCreationPsiVersionForElement(): Long {
    return if (PERSISTENT_PSI_ENABLED && isVersionedComputation()) {
      getCurrentPsiVersion()
    } else {
      -1
    }
  }

  /**
   * We assert that it is allowed to modify versioned syntax trees only
   * in [com.intellij.openapi.application.Application.runWriteAction] or [runModificationOfVersionedPsi]
   */
  @JvmStatic
  fun assertWritePsiModificationAllowed() {
    val versionFromThreadLocal = threadLocalVersioningTracker.get()
    val writeVersionFromContext = currentThreadContext()[PsiVersionWriteContextElement.Key]
    if (writeVersionFromContext == null) {
      throw IllegalStateException("Versioned PSI modification is allowed only in write actions or `InternalPsiVersioning.runWriteModification`")
    }
    if (writeVersionFromContext.version != versionFromThreadLocal) {
      throw IllegalStateException("Version from write context element (${writeVersionFromContext.version}) must be the same as version from thread local ($versionFromThreadLocal)")
    }
  }

  private class PsiVersionFreezeMarker(val version: Long): IntelliJThreadContextElement<Boolean> {
    companion object {
      val threadLocalStorage: ThreadLocal<Unit?> = ThreadLocal.withInitial { null }
      fun isAvailable(): Boolean = threadLocalStorage.get() != null
    }

    object Key : CoroutineContext.Key<PsiVersionFreezeMarker>
    override val key: CoroutineContext.Key<*> = Key

    override fun beforeStarted(context: CoroutineContext): Boolean {
      if (threadLocalStorage.get() == null) {
        threadLocalStorage.set(Unit)
        return true
      }
      return false
    }

    override fun afterCompleted(context: CoroutineContext, wasInstalled: Boolean) {
      if (wasInstalled) {
        threadLocalStorage.remove()
      }
    }

    override fun toString(): String {
      return "FrozenPsiVersion: $version"
    }
  }

  typealias PsiVersion = Long

  // a slight optimization: in each write action we collect the modified clenables, and we register them later in a batch
  private class CurrentlyModifiedCleanables {
    private val cleanables = Collections.newSetFromMap(IdentityHashMap<PsiVersionCleanable, Boolean>())

    @Synchronized
    fun add(cleanable: PsiVersionCleanable) {
      cleanables.add(cleanable)
    }

    @Synchronized
    fun drain(): Collection<PsiVersionCleanable> {
      val result = cleanables.toList()
      cleanables.clear()
      return result
    }
  }

  private class PsiVersionWriteContextElement(
    val version: Long,
    val currentlyModifiedCleanables: CurrentlyModifiedCleanables? = null,
  ): IntelliJThreadContextElement<PsiVersion?>, ExternalIntelliJContextElement, ThreadContextElement<PsiVersion?> {
    object Key : CoroutineContext.Key<PsiVersionWriteContextElement>
    override val key: CoroutineContext.Key<*> = Key

    override fun beforeStarted(context: CoroutineContext): PsiVersion? {
      val currentValue = threadLocalVersioningTracker.get()
      threadLocalVersioningTracker.set(version)
      return currentValue
    }

    override fun updateThreadContext(context: CoroutineContext): PsiVersion? {
      return beforeStarted(context)
    }

    override fun restoreThreadContext(context: CoroutineContext, oldState: PsiVersion?) {
      afterCompleted(context, oldState)
    }

    override fun afterCompleted(context: CoroutineContext, oldState: PsiVersion?) {
      val currentValue = threadLocalVersioningTracker.get()
      if (currentValue == null) {
        return // cancellation
      }
      threadLocalVersioningTracker.set(oldState)
    }

    override fun toString(): String {
      return "<PsiWriteVersion:$version>"
    }
  }



  // Conceptually, the PSI version is propagated via thread contexts.
  // However, thread contexts are computationally expensive, so we rely rather on a thread-local here.
  // But even thread-local leaves a considerable footprint, so we need to avoid too frequent access to it.
  private val threadLocalVersioningTracker: ThreadLocal<PsiVersion?> = ThreadLocal.withInitial { null }

  // write actions are application-side events, hence versioning works across the whole app
  @Internal
  class PsiVersionRegistry {
    companion object {
      @JvmStatic
      val instance: PsiVersionRegistry by lazy {
        Cancellation.computeInNonCancelableSection<PsiVersionRegistry, Exception> {
          PsiVersionRegistry()
        }
      }
    }

    private val garbageCollector = ApplicationManager.getApplication().serviceOrNull<PsiVersioningGarbageCollector>()

    /**
     * A pointer to the latest published version
     * each write action this atomic variable gets advanced by [MAIN_TIMELINE_DELTA], this publishing a new version for read actions
     */
    private val version = AtomicLong(0)

    val latestPublishedVersion: Long
      get() = version.get()


    /**
     * FileViewProvider subsystem is notoriously famous for dropping its data at random points of time
     * When some computation captured a version, we must keep the data alive and available until the computation is finished.
     */
    val frozenPsiVersionsRegistry: ConcurrentMap<Long, Int> = ConcurrentHashMap<Long, Int>().apply { put(0, 1) }

    private val minVersionUpdateLock = Any()

    @Volatile
    private var cachedMinVersionForCleaning: Long = 0L

    fun <T> rememberFrozenVersion(version: Long, action: () -> T): T {
      rememberFrozenVersionUnsafe(version)
      try {
        return action()
      } finally {
        decrementFrozenVersion(version)
      }
    }

    fun <T> rememberLatestPublishedVersion(action: (Long) -> T): T {
      val frozenVersion = capturePublishedVersion()
      try {
        return action(frozenVersion)
      } finally {
        decrementFrozenVersion(frozenVersion)
      }
    }

    private fun capturePublishedVersion(): Long {
      while (true) {
        val currentVersion = latestPublishedVersion
        rememberFrozenVersionUnsafe(currentVersion)
        if (latestPublishedVersion == currentVersion) {
          return currentVersion
        }
        decrementFrozenVersion(currentVersion)
      }
    }

    fun rememberFrozenVersionUnsafe(version: Long) {
      var addedNewKey = false
      frozenPsiVersionsRegistry.compute(version) { _, v ->
        if (v == null) {
          addedNewKey = true
          1
        }
        else {
          v + 1
        }
      }
      if (addedNewKey) {
        recomputeMinVersionForCleaning()
      }
    }

    fun forgetFrozenVersionUnsafe(version: Long) {
      decrementFrozenVersion(version)
    }

    fun minVersionForCleaning(): Long = cachedMinVersionForCleaning

    private fun recomputeMinVersionForCleaning(): Long {
      // we select the lowest even version for cleanup -- we need to retain only this version for guaranteed semantics preservation
      // there is always at least one frozen version, so we never observe an empty collection
      synchronized(minVersionUpdateLock) {
        val minVersion = frozenPsiVersionsRegistry.keys.minOf {
          it - (it % MAIN_TIMELINE_DELTA)
        }
        cachedMinVersionForCleaning = minVersion
        return minVersion
      }
    }

    internal fun registerCleanablesForVersion(version: Long, cleanables: Collection<PsiVersionCleanable>) {
      garbageCollector?.registerCleanablesForVersion(version, cleanables)
    }

    fun incrementVersion(expected: Long) {
      val nextVersion = expected + MAIN_TIMELINE_DELTA
      // the published version is always frozen: the reference that the write action holds now belongs to the publication
      val versionAdvanced = version.compareAndSet(expected, nextVersion)
      assert(versionAdvanced) {
        "Version modification failed: could not increment the version with $expected, because global version version is ${version.get()}"
      }
      // now we permit the previous version to be garbage collected
      decrementFrozenVersion(expected)
    }


    private fun decrementFrozenVersion(version: Long) {
      val newValue = frozenPsiVersionsRegistry.compute(version) { _, v ->
        when (v) {
          null -> error("Unpublished version $version is unexpected")
          1 -> null
          else -> v - 1
        }
      }
      if (newValue == null) {
        val minVersion = recomputeMinVersionForCleaning()
        garbageCollector?.liveVersionsChanged(minVersion)
      }
    }

    fun getFrozenKeys(): Set<Long> {
      return frozenPsiVersionsRegistry.keys
    }
  }


  internal class PsiVersioningWriteActionActivity : ProjectActivity {
    override suspend fun execute(project: Project) {
      addListeners()
    }

    @Suppress("CompanionObjectInExtension")
    companion object {
      val listenerAdded = AtomicBoolean(false)

      @JvmStatic
      fun addListeners() {
        val listenersAllowed = Registry.`is`("psi.enable.persistent.syntax.tree.locking.listener") || isVersionedSyntaxTreeEnabled()
        if (!listenersAllowed || listenerAdded.getAndSet(true)) {
          return
        }
        val writeActionListener = PsiVersioningLockingListener()
        ApplicationManagerEx.getApplicationEx().addWriteActionListener(writeActionListener, ApplicationManager.getApplication())
        ApplicationManagerEx.getApplicationEx().addWriteIntentReadActionListener(writeActionListener, ApplicationManager.getApplication())
        ApplicationManagerEx.getApplicationEx().addReadActionListener(writeActionListener, ApplicationManager.getApplication())
        ApplicationManagerEx.getApplicationEx().addSuspendingWriteActionListener(writeActionListener, ApplicationManager.getApplication())
        ApplicationManagerEx.getApplicationEx().addTransferredWriteActionListener(writeActionListener, ApplicationManager.getApplication())
      }
    }

  }

  // because of transfers of write action, we cannot use therad-local
  private val cleanupTokenList: ThreadLocal<MutableList<AccessToken>> = ThreadLocal.withInitial { mutableListOf() }

  // Allows mutating some data while a PSI version is frozen.
  // For example, it can be used for lazy parsing.
  // A dangerous function, use it with care!
  @JvmStatic
  fun <T> runModificationOfVersionedPsi(action: Supplier<T>): T {
    val currentVersion = currentThreadContext()[PsiVersionWriteContextElement.Key]
    if (currentVersion != null) {
      return action.get()
    }
    val currentReadStamp = getCurrentPsiVersion()
    return initFreezePsiVersionSection(true, currentReadStamp).use {
      action.get()
    }
  }

  @JvmStatic
  @Internal
  fun recordVersionedChange(cleanable: PsiVersionCleanable) {
    val batch = currentThreadContext()[PsiVersionWriteContextElement.Key]?.currentlyModifiedCleanables
    if (batch != null) {
      batch.add(cleanable)
    }
    else {
      val version = getCurrentPsiVersion()
      PsiVersionRegistry.instance.registerCleanablesForVersion(version, listOf(cleanable))
    }
  }

  sealed interface VersioningKey {
    object Collapsed : VersioningKey
    object Versioned: VersioningKey
  }

  // thread-local state of computation -- i.e., whether it is versioned or not
  private val versionedComputationKey: ThreadLocal<VersioningKey> = ThreadLocal.withInitial { VersioningKey.Collapsed }

  /**
   * Indicates whether the current computation is running in a versioned environment.
   * In most cases, it is indetical to `Application#isWriteAccessAllowed`
   */
  @JvmStatic
  fun isVersionedComputation(): Boolean {
    return versionedComputationKey.get() === VersioningKey.Versioned
  }

  /**
   * Low-level way of running a PSI operation in the versioned environment.
   * Consider using [com.intellij.psi.util.PsiVersioningService] for public code
   */
  @JvmStatic
  fun <T> inVersionedEnvironment(isVersioned: Boolean, action: Supplier<T>): T {
    val oldValue = versionedComputationKey.get()
    val toInstall = if (isVersioned) VersioningKey.Versioned else VersioningKey.Collapsed
    if (oldValue == toInstall) {
      return action.get()
    } else {
      versionedComputationKey.set(toInstall)
      try {
        return action.get()
      } finally {
        versionedComputationKey.set(oldValue)
      }
    }
  }

  @VisibleForTesting
  @Internal
  class PsiVersioningLockingListener :
    WriteActionListener,
    WriteLockReacquisitionListener<Unit>,
    ReadActionListener,
    WriteIntentReadActionListener,
    TransferredWriteActionListener<Long> {
    override fun writeActionStarted(action: Class<*>) {
      val token = initWriteActionSection()
      cleanupTokenList.get().add(token)
    }

    override fun writeActionFinished(action: Class<*>) {
      cleanupVersioningSection()
    }

    override fun beforeWriteLockTemporarilyReleased() {
      writeActionFinished(Any::class.java) // we publish the incremented version here so that the published version is incremented
      val token = initReadActionSection()
      cleanupTokenList.get().add(token)
      return
    }

    override fun beforeWriteLockReacquired(data: Unit) {
    }

    override fun afterWriteLockReacquired(data: Unit) {
      cleanupVersioningSection()
      writeActionStarted(Any::class.java)
    }

    override fun readActionStarted(action: Class<*>) {
      val token = initReadActionSection()
      cleanupTokenList.get().add(token)
    }

    override fun readActionFinished(action: Class<*>) {
      cleanupVersioningSection()
    }

    override fun beforeWriteLockParallelizationEnds(isWriteActionPending: Boolean) {
      val currentData = threadLocalVersioningTracker.get()
      val actualVersion = PsiVersionRegistry.instance.latestPublishedVersion
      if (currentData != null) {
        threadLocalVersioningTracker.set(actualVersion)
      }
    }

    override fun beforeWriteActionTransferred(): Long {
      return getCurrentPsiVersion()
    }

    override fun transferredWriteActionStarted(state: Long) {
      val token = unsafeInstallThreadLocalVersion(state)
      cleanupTokenList.get().add(token)
    }

    override fun transferredWriteActionFinished(state: Long) {
      cleanupVersioningSection()
    }
  }

  fun initFreezePsiVersionSection(write: Boolean, latestVersion: Long): AccessToken {
    val elementMarker = if (write) PsiVersionWriteContextElement(latestVersion) else PsiVersionFreezeMarker(latestVersion)
    @Suppress("DEPRECATION") val threadContextToken = installThreadContext(currentThreadContext() + elementMarker, true)
    val installedVersion = threadLocalVersioningTracker.get()
    val combinedToken = if (installedVersion == null) {
      threadLocalVersioningTracker.set(latestVersion)
      val value = elementMarker is PsiVersionFreezeMarker && elementMarker.beforeStarted(currentThreadContext())
      object : AccessToken() {
        override fun finish() {
          if (elementMarker is PsiVersionFreezeMarker) {
            elementMarker.afterCompleted(currentThreadContext(), value)
          }
          threadLocalVersioningTracker.remove()
          threadContextToken.finish()
        }
      }
    } else {
      require(installedVersion == latestVersion) {
        "Thread-local version mismatch for reentrancy token. Expected: $latestVersion, actual: ${installedVersion}"
      }
      threadContextToken
    }
    return combinedToken
  }

  fun initWriteActionSection(): AccessToken {
    val storedThreadLocal = threadLocalVersioningTracker.get()
    val context = currentThreadContext()
    return if (storedThreadLocal == null) {
      val psiVersionRegistry = PsiVersionRegistry.instance
      val existingVersion = psiVersionRegistry.latestPublishedVersion
      val newVersion = existingVersion + MAIN_TIMELINE_DELTA
      val currentlyModifiedCleanables = CurrentlyModifiedCleanables()
      // the cleanup must keep the values that the write action stores before it publishes them
      psiVersionRegistry.rememberFrozenVersionUnsafe(newVersion)
      @Suppress("DEPRECATION")
      val threadContextInstallation = installThreadContext(context + PsiVersionWriteContextElement(newVersion, currentlyModifiedCleanables), true)
      threadLocalVersioningTracker.set(newVersion)
      object : AccessToken() {
        override fun finish() {
          runSuppressing({
            psiVersionRegistry.registerCleanablesForVersion(newVersion, currentlyModifiedCleanables.drain())
          }, {
            threadContextInstallation.finish()
          }, {
            threadLocalVersioningTracker.remove()
          }, {
            val latestVersion = psiVersionRegistry.latestPublishedVersion
            psiVersionRegistry.incrementVersion(latestVersion)
          })
        }
      }
    } else if (context[PsiVersionWriteContextElement.Key] == null) {
      // can be lost due to malicious resetThreadContext
      // so we just restore it back, this is a write action after all
      @Suppress("DEPRECATION")
      installThreadContext(currentThreadContext() + PsiVersionWriteContextElement(storedThreadLocal), true)
    } else {
      AccessToken.EMPTY_ACCESS_TOKEN
    }
  }

  // this function is needed to get protection against malicious resetThreadContext
  fun unsafeInstallThreadLocalVersion(version: Long): AccessToken {
    val prevValue = threadLocalVersioningTracker.get()
    threadLocalVersioningTracker.set(version)
    return object : AccessToken() {
      override fun finish() {
        threadLocalVersioningTracker.set(prevValue)
      }
    }
  }

  fun initReadActionSection(): AccessToken {
    if (ApplicationManager.getApplication().isWriteIntentLockAcquired || ApplicationManager.getApplication().isWriteAccessAllowed) {
      return AccessToken.EMPTY_ACCESS_TOKEN
    }
    val latestVersion = PsiVersionRegistry.instance.latestPublishedVersion
    val writeElementVersion = currentThreadContext()[PsiVersionWriteContextElement.Key]?.version
    val correctVersion = when {
      writeElementVersion != null -> writeElementVersion
      else -> latestVersion
    }
    val value = threadLocalVersioningTracker.get()
    return if (value == null) {
      threadLocalVersioningTracker.set(correctVersion)
      object : AccessToken() {
        override fun finish() {
          threadLocalVersioningTracker.remove()
        }
      }
    } else {
      // we hope that eventually the problem with suspending write actions will be resolved; but we suppress the error for a known offender for now
      // let's report these errors only for internal builds -- persistent syntax has no effect anyway
      if (correctVersion != value && ApplicationManager.getApplication().isInternal && !isInSuspendingWriteAction()) {
        try {
          // known case: this breaks is someone executed "suspending write action"
          thisLogger().error("Expected version $correctVersion, but found $value; write access: ${ApplicationManager.getApplication().isWriteAccessAllowed}; context: ${currentThreadContext()}")
        } catch (e : AssertionError) {
          // in tests, the error above throws a hard error which corrupts the stack of cleanups.
          // we hope that the error will be reported and the rest of the program proceeds as expected
          if (!ApplicationManager.getApplication().isUnitTestMode) {
            throw e
          }
        }
      }
      AccessToken.EMPTY_ACCESS_TOKEN
    }
  }

  private fun isInSuspendingWriteAction(): Boolean {
    return Throwable().stackTrace.any { stackTraceElement ->
      stackTraceElement.className == NESTED_LOCKS_THREADING_SUPPORT_CLASS_NAME &&
      stackTraceElement.methodName == SUSPENDING_WRITE_ACTION_METHOD_NAME
    }
  }

  override fun toString(): String {
    val explanation = if (getCurrentPsiVersion() > PsiVersionRegistry.instance.latestPublishedVersion) {
      " (Thread-local version is ahead of the published version -- the changes happening in a write action and they will be published)"
    } else {
      ""
    }
    return "Psi Versioning Ecosystem State: latestVersion=${PsiVersionRegistry.instance.latestPublishedVersion}, in frozen PSI=${isInsideVersioningButNotLocks()}, version for this thread=${getCurrentPsiVersion()}${explanation}"
  }

  fun cleanupVersioningSection() {
    cleanupTokenList.get().removeAt(cleanupTokenList.get().lastIndex).close()
  }

  @JvmStatic
  fun isVersionedSyntaxTreeEnabled(): Boolean {
    return PERSISTENT_PSI_ENABLED
  }
}
