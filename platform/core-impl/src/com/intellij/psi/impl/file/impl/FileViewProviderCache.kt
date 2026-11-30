// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.codeInsight.multiverse.CodeInsightContext
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.AbstractFileViewProvider
import com.intellij.psi.FileViewProvider
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.concurrency.annotations.RequiresWriteLock
import org.jetbrains.annotations.Contract

/**
 * Storage for mapping from ([VirtualFile], [CodeInsightContext]) to [FileViewProvider]s.
 * Thread-safe.
 * Stored FileViewProviders can be collected by GC at any time.
 * There are two implementations: [ClassicFileViewProviderCache] and [MultiverseFileViewProviderCache].
 *
 * [ClassicFileViewProviderCache] does not take [CodeInsightContext] into account.
 * [MultiverseFileViewProviderCache] stores [FileViewProvider] for each [CodeInsightContext].
 */
internal sealed interface FileViewProviderCache {

  /**
   * Returns the cached view provider for given [file] and [context].
   * Can be null if the cache does not contain the entry.
   * Can return a cached view provider that is possibly invalidated. See doc of [FileManagerEx.possiblyInvalidatePhysicalPsi]
   *
   * @param file The virtual file for which the view provider is being retrieved or cached.
   * @param context The code insight context associated with the requested view provider.
   *
   * @return The cached view provider for the given [file] and [context].
   */
  fun getRaw(file: VirtualFile, context: CodeInsightContext): FileViewProvider?

  /**
   * Returns the cached view provider for given [vFile] and [context]. Can be null if the cache does not contain the entry.
   *
   * If the cached view provider has a possibly invalidated state, it will be reanimated before being returned (can result in `null`).
   *
   * @param vFile The virtual file for which the view provider is being retrieved or cached.
   * @param context The code insight context associated with the requested view provider.
   *
   * @return The cached view provider for the given [vFile] and [context].
   */
  fun getAndReanimateIfNecessary(vFile: VirtualFile, context: CodeInsightContext): FileViewProvider?

  /**
   * Same as [getAndReanimateIfNecessary], but does not perform reanimation.
   * Valid only with [EagerViewProviderRevalidation] flag.
   *
   * @param vFile The virtual file for which the view provider is being retrieved.
   * @param context The code insight context associated with the requested view provider.
   *
   * @return The cached view provider for the given [vFile] and [context].
   */
  fun getWithNoReanimation(vFile: VirtualFile, context: CodeInsightContext): FileViewProvider?

  /**
   * Returns the cached view provider for the specified [file] and [context], or caches and returns the provided [provider]
   * if there is no existing entry for the given [file] and [context].
   *
   * @param file The virtual file for which the view provider is being retrieved or cached.
   * @param context The code insight context associated with the requested view provider.
   * @param provider The view provider to cache if no existing entry is found.
   *
   * @return The cached or newly cached view provider for the given [file] and [context].
   */
  fun cacheOrGet(file: VirtualFile, context: CodeInsightContext, provider: FileViewProvider): FileViewProvider

  /**
   * Returns all existing view providers of [vFile].
   * Can return cached view providers that are possibly invalidated. See doc of [FileManagerEx.possiblyInvalidatePhysicalPsi]
   *
   * [ClassicFileViewProviderCache] always returns a collection of sizes 1 or 0.
   * [MultiverseFileViewProviderCache] returns all existing providers for the given [vFile] which are cached for different contexts.
   */
  fun getAllProvidersRaw(vFile: VirtualFile): List<FileViewProvider>

  /**
   * Returns all existing view providers of [vFile].
   * If the view providers have possibly invalidated state. they are reanimated before being returned.
   *
   * [ClassicFileViewProviderCache] always returns a collection of sizes 1 or 0.
   * [MultiverseFileViewProviderCache] returns all existing providers for the given [vFile] which are cached for different contexts.
   */
  fun getAllProvidersAndReanimateIfNecessary(vFile: VirtualFile): List<FileViewProvider>

  /**
   * Same as [getAllProvidersAndReanimateIfNecessary], but does not try to reanimate the view providers.
   */
  fun getAllProvidersWithNoReanimation(vFile: VirtualFile): List<FileViewProvider>

  /**
   * Removes all existing view providers of [file] and returns them. Returns null if there are no existing view providers.
   * @see [getAllProvidersRaw]
   */
  fun remove(file: VirtualFile): Iterable<FileViewProvider>?

  /**
   * Removes cached value for ([file], [context]) pair only if the cached value equals [viewProvider]
   * @return `true` if the value was removed
   */
  fun remove(file: VirtualFile, context: CodeInsightContext, viewProvider: AbstractFileViewProvider): Boolean

  /**
   * Removes all existing view providers of [vFile] and installs the only provider [viewProvider]
   */
  fun removeAllFileViewProvidersAndSet(vFile: VirtualFile, viewProvider: FileViewProvider)

  /**
   * Removes all mappings from the cache.
   */
  fun clear()

  /**
   * Iterates over all [VirtualFile]s in the cache. Any file can be removed from the cache at any time.
   */
  fun forEachKey(block: java.util.function.Consumer<VirtualFile>)

  /**
   * Iterates over all cache entries. Any entry can be removed from the cache at any time.
   */
  fun forEach(block: CacheEntryConsumer)

  /**
   * Removes all entries which values are collected by GC.
   */
  fun processQueue()

  // todo IJPL-339 allow this call only under write lock
  fun getAllEntries(): List<Entry> {
    return buildList {
      forEach { file, context, provider ->
        add(Entry(file, context, provider))
      }
    }
  }

  /**
   * Removes all entries from the cache and adds provided [entries]. They can be collected by GC at any time after this method returns.
   */
  fun replaceAll(entries: Iterable<Entry>) {
    clear()
    for (entry in entries) {
      cacheOrGet(entry.file, entry.context, entry.provider)
    }
  }

  /**
   * Updates the context of [viewProvider] to [context] if the current context of viewProvider is anyContext.
   *
   * @return updated context of viewProvider, or `null` if viewProvider is missing in the cache.
   */
  fun trySetContext(viewProvider: FileViewProvider, context: CodeInsightContext): CodeInsightContext?

  /**
   * see documentation of [FileManagerEx.possiblyInvalidatePhysicalPsi]
   * This function makes sense only with [EagerViewProviderRevalidation] flag disabled.
   */
  @RequiresWriteLock
  fun markPossiblyInvalidated()

  /**
   * Same as [markPossiblyInvalidated], but for lookups that do not perform reanimation.
   * Valid only with [EagerViewProviderRevalidation] flag.
   * The view providers get no mark. The caller gives [ReanimationRequest.providersToRevalidate] to [ViewProviderRevalidator].
   * [MultiverseFileViewProviderCache] moves the view providers to the current contexts here.
   */
  @RequiresWriteLock
  fun getCandidatesForRevalidation(): ReanimationRequest

  /**
   * Checks if [viewProvider] is still valid or not after it was marked as possibly invalidated.
   *
   * This function changes internal state of the cache -- it may remove obsolete mappings or reassign providers
   *
   * @return true if [viewProvider] is still valid, false otherwise.
   */
  @Contract(pure = false)
  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  fun evaluateValidity(viewProvider: AbstractFileViewProvider): Boolean

  /**
   * Return a file view provider of [vFile] and [context]. Creates it if it doesn't exist yet.
   * With [EagerViewProviderRevalidation], it looks up the cached view provider with [getWithNoReanimation]. Else it uses [getAndReanimateIfNecessary].
   */
  fun findViewProvider(
    vFile: VirtualFile,
    context: CodeInsightContext,
  ): FileViewProvider

  /**
   * Decides whether this view provider is still relevant --
   * i.e., if a newly created view provider for the same virtual file is equivalent to it
   */
  @Contract(pure = true)
  fun canViewProviderBeResurrected(viewProvider: AbstractFileViewProvider): Boolean

  /**
   * Explains why [viewProvider] cannot be resurrected, or returns `null` when it can.
   */
  @Contract(pure = true)
  fun getRecreationFailureReason(viewProvider: AbstractFileViewProvider): String?

  /**
   * Evaluates each cached view provider of [vFile] that [providers] has, for [ViewProviderRevalidator].
   * Explains why one of them cannot be resurrected. Returns `null` when all of them can, or when the cache has none of them.
   * A cached view provider that is not in [providers] came after the request, so it needs no evaluation.
   * Does one blocking call on the current thread, because the evaluation keeps the new view provider in a thread-local storage.
   */
  @RequiresReadLock
  fun getRecreationFailureReason(vFile: VirtualFile, providers: List<FileViewProvider>): String?

  /**
   * @property providersToRevalidate the cached view providers that [ViewProviderRevalidator] must evaluate.
   * @property excessProviders the view providers that the cache removed and that the caller must invalidate.
   */
  class ReanimationRequest(
    val providersToRevalidate: List<FileViewProvider>,
    val excessProviders: List<FileViewProvider>,
  )

  fun interface CacheEntryConsumer {
    fun consume(file: VirtualFile, context: CodeInsightContext, provider: FileViewProvider)
  }

  data class Entry(
    val file: VirtualFile,
    val context: CodeInsightContext,
    val provider: FileViewProvider,
  )
}
