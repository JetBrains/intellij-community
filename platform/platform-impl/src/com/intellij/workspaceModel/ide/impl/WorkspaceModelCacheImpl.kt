// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.getProjectDataPath
import com.intellij.openapi.project.projectsDataDir
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.WorkspaceModelCache
import com.intellij.platform.backend.workspace.WorkspaceModelChangeListener
import com.intellij.platform.backend.workspace.WorkspaceModelSerializerHook
import com.intellij.platform.backend.workspace.WorkspaceModelTopics
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.diagnostic.telemetry.helpers.MillisecondsMeasurer
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.workspace.storage.ImmutableEntityStorage
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.platform.workspace.storage.impl.assertConsistency
import com.intellij.platform.workspace.storage.impl.isConsistent
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentation
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import io.opentelemetry.api.metrics.Meter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.TestOnly
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

@OptIn(FlowPreview::class)
@Internal
class WorkspaceModelCacheImpl(private val project: Project, coroutineScope: CoroutineScope) : WorkspaceModelCache {
  override val enabled: Boolean
    get() = forceEnableCaching || (!ApplicationManager.getApplication().isUnitTestMode && !IdeProductMode.isMonolithLight)

  private val isCacheSaved = AtomicBoolean(true)
  private val saveRequests = MutableSharedFlow<Unit>(replay=1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
  private val saveMutex = Mutex()

  private lateinit var virtualFileUrlManager: VirtualFileUrlManager
  override val cacheFile: Path by lazy { initCacheFile() }
  private val unloadedEntitiesCacheFile by lazy { project.getProjectDataPath(DATA_DIR_NAME).resolve("unloaded-entities-cache.data") }

  private val invalidateProjectCacheMarker = AtomicBoolean(false)
  private val invalidateProjectCacheMarkerFile by lazy { project.getProjectDataPath(DATA_DIR_NAME).resolve(".invalidate") }

  private val urlRelativizer =
    if (Registry.`is`("ide.workspace.model.store.relative.paths.in.cache", false)) {
      createJpsProjectUrlRelativizer(project)
    } else {
      null
    }

  private val cacheSerializer by lazy {
    if (!::virtualFileUrlManager.isInitialized) {
      throw UninitializedPropertyAccessException("VirtualFileUrlManager was not initialized. Please call `WorkspaceModelCache.setVirtualFileUrlManager` before any other methods.")
    }
    WorkspaceModelCacheSerializer(virtualFileUrlManager, urlRelativizer)
  }

  init {
    if (enabled) {
      LOG.debug("Project Model Cache at $cacheFile")

      project.messageBus.connect(coroutineScope).subscribe(WorkspaceModelTopics.CHANGED, object : WorkspaceModelChangeListener {
        override fun changed(event: VersionedStorageChange) {
          LOG.debug("Schedule cache update")
          check(saveRequests.tryEmit(Unit))
          isCacheSaved.set(false)
        }
      })

      coroutineScope.launch {
        saveRequests
          .debounce(1_000.milliseconds)
          .collect {
            withContext(Dispatchers.IO) {
              doCacheSaving()
            }
          }
      }
    }
  }

  private fun initCacheFile(): Path {
    if (ApplicationManager.getApplication().isUnitTestMode && testCacheFile != null) {
      // For testing purposes
      val testFile = testCacheFile!!
      if (!testFile.exists()) {
        error("Test cache file defined, but doesn't exist")
      }
      return testFile
    }

    return project.getProjectDataPath(DATA_DIR_NAME).resolve("cache.data")
  }

  @TestOnly
  override fun saveCacheNow() {
    runBlocking { withContext(Dispatchers.IO) { doCacheSaving() } }
  }

  @Internal
  suspend fun doCacheSavingOnProjectClose() {
    if (isCacheSaved.get()) return
    withContext(Dispatchers.IO) { doCacheSaving() }
  }

  @OptIn(EntityStorageInstrumentationApi::class)
  private suspend fun doCacheSaving(): Unit = saveMutex.withLock {
    saveWorkspaceModelCachesTimeMs.addMeasuredTime {
    isCacheSaved.set(true)
    val workspaceModel = WorkspaceModel.getInstance(project)
    val storage = prepareStorage(workspaceModel)
    val unloadedStorage = prepareUnloadedStorage(workspaceModel)
    if (!storage.isConsistent || !unloadedStorage.isConsistent) {
      invalidateCaches()
    }

    if (!invalidateProjectCacheMarker.get() && !invalidateCachesMarker.get()) {
      LOG.debug("Saving project model cache to $cacheFile")

      // Make sure we don't save the cache that is broken
      val assertConsistencyDuration = measureTime { storage.assertConsistency() }

      val (timeMs, size) = cacheSerializer.saveCacheToFile(storage, cacheFile)
      WorkspaceModelFusLogger.logCacheSave(timeMs + assertConsistencyDuration.inWholeMilliseconds, size ?: -1)
      if (!(unloadedStorage as EntityStorageInstrumentation).isEmpty()) {
        LOG.debug("Saving project model cache to $unloadedEntitiesCacheFile")
        unloadedStorage.assertConsistency()
        cacheSerializer.saveCacheToFile(unloadedStorage, unloadedEntitiesCacheFile)
      }
      else {
        Files.deleteIfExists(unloadedEntitiesCacheFile)
      }
    }
    else {
      Files.deleteIfExists(cacheFile)
      Files.deleteIfExists(unloadedEntitiesCacheFile)
    }
    }
  }

  private fun prepareStorage(workspaceModel: WorkspaceModel): ImmutableEntityStorage {
    var current = workspaceModel.currentSnapshot
    SERIALIZER_HOOKS.forEachExtensionSafe {
      current = it.beforeSerialization(current)
    }
    return current
  }

  private fun prepareUnloadedStorage(workspaceModel: WorkspaceModel): ImmutableEntityStorage {
    var current = (workspaceModel as WorkspaceModelInternal).currentSnapshotOfUnloadedEntities
    SERIALIZER_HOOKS.forEachExtensionSafe {
      current = it.beforeUnloadedSerialization(current)
    }
    return current
  }

  @TestOnly
  fun getUnloadedEntitiesCacheFilePath(): Path = unloadedEntitiesCacheFile

  override fun loadCache(): MutableEntityStorage? {
    val (cache, time) = measureTimedValue {
      cacheSerializer.loadCacheFromFile(cacheFile, invalidateCachesMarkerFile, invalidateProjectCacheMarkerFile, populateChangeLogOnLoad())
    }
    WorkspaceModelFusLogger.logCacheLoading(if (cache != null) time.inWholeMilliseconds else -1)
    return cache
  }

  override fun loadUnloadedEntitiesCache(): MutableEntityStorage? {
    return cacheSerializer.loadCacheFromFile(
      unloadedEntitiesCacheFile, invalidateCachesMarkerFile, invalidateProjectCacheMarkerFile, populateChangeLogOnLoad(),
    )
  }

  /**
   * [WorkspaceModelImpl] only takes a snapshot of a loaded cache, so it does not need the add events in the change log.
   */
  private fun populateChangeLogOnLoad(): Boolean = !Registry.`is`("ide.workspace.model.cache.skip.changelog.on.load", true)

  override fun setVirtualFileUrlManager(vfuManager: VirtualFileUrlManager) {
    virtualFileUrlManager = vfuManager
  }

  override fun invalidateCaches() {
    LOG.info("Invalidating project model cache by creating $invalidateProjectCacheMarkerFile")
    invalidateCaches(invalidateProjectCacheMarker, invalidateProjectCacheMarkerFile)
  }

  companion object {
    private val SERIALIZER_HOOKS = ExtensionPointName<WorkspaceModelSerializerHook>("com.intellij.workspaceModel.serializerHook")

    private val LOG = logger<WorkspaceModelCacheImpl>()
    const val DATA_DIR_NAME: String = "project-model-cache"
    private var forceEnableCaching = false

    @TestOnly
    var testCacheFile: Path? = null

    private val invalidateCachesMarker = AtomicBoolean(false)
    internal val invalidateCachesMarkerFile: Path = projectsDataDir.resolve(".invalidate")

    // Requires IDE restart
    fun invalidateCachesForAllProjects() {
      LOG.info("Invalidating caches by creating $invalidateCachesMarkerFile")
      invalidateCaches(invalidateCachesMarker, invalidateCachesMarkerFile)
    }

    @JvmStatic
    fun forceEnableCaching(disposable: Disposable) {
      forceEnableCaching = true
      Disposer.register(disposable) { forceEnableCaching = false }
    }

    private val saveWorkspaceModelCachesTimeMs = MillisecondsMeasurer()

    private fun setupOpenTelemetryReporting(meter: Meter) {
      val saveWorkspaceModelCachesTimeCounter = meter.counterBuilder("workspaceModel.do.save.caches.ms").buildObserver()

      meter.batchCallback(
        {
          saveWorkspaceModelCachesTimeCounter.record(saveWorkspaceModelCachesTimeMs.asMilliseconds())
        },
        saveWorkspaceModelCachesTimeCounter
      )
    }

    init {
      setupOpenTelemetryReporting(jpsMetrics.meter)
    }
  }
}
