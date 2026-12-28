// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl

import com.intellij.diagnostic.PerformanceWatcher
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.ide.plugins.cl.PluginAwareClassLoader
import com.intellij.ide.plugins.contentModuleName
import com.intellij.ide.plugins.contentModules
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.AttachmentFactory
import com.intellij.openapi.diagnostic.RuntimeExceptionWithAttachments
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.platform.diagnostic.telemetry.helpers.MillisecondsMeasurer
import com.intellij.platform.workspace.storage.EntityTypesResolver
import com.intellij.platform.workspace.storage.ImmutableEntityStorage
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.SerializationResult
import com.intellij.platform.workspace.storage.impl.serialization.EntityStorageSerializerImpl
import com.intellij.platform.workspace.storage.url.UrlRelativizer
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.util.io.basicAttributesIfExists
import com.intellij.util.io.write
import io.opentelemetry.api.metrics.Meter
import org.jetbrains.annotations.ApiStatus
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime

@ApiStatus.Internal
class WorkspaceModelCacheSerializer(vfuManager: VirtualFileUrlManager, urlRelativizer: UrlRelativizer?) {
  private val serializer: EntityStorageSerializerImpl =
    EntityStorageSerializerImpl(
      typesResolver = PluginAwareEntityTypesResolver,
      virtualFileManager = vfuManager,
      urlRelativizer = urlRelativizer,
      ijBuildVersion = ApplicationInfo.getInstance().build.toString(),
    )

  /** Is `false` after the first [AtomicMoveNotSupportedException]. The later saves then use a non-atomic move. */
  @Volatile
  private var atomicMoveSupported: Boolean = true
  private val moveOptions: Array<StandardCopyOption>
    get() = if (atomicMoveSupported) moveOptionsWithAtomicMove else moveOptionsWithoutAtomicMove

  fun loadCacheFromFile(
    file: Path,
    invalidateGlobalCachesMarkerFile: Path,
    invalidateCachesMarkerFile: Path,
    populateChangeLog: Boolean = true,
  ): MutableEntityStorage? = loadCacheFromFileTimeMs.addMeasuredTime {
    val start = System.currentTimeMillis()
    val cacheFileAttributes = file.basicAttributesIfExists() ?: return@addMeasuredTime null

    val invalidateCachesMarkerFileAttributes = invalidateGlobalCachesMarkerFile.basicAttributesIfExists()
    if ((invalidateCachesMarkerFileAttributes != null && cacheFileAttributes.lastModifiedTime() < invalidateCachesMarkerFileAttributes.lastModifiedTime()) ||
        invalidateCachesMarkerFile.exists() && cacheFileAttributes.lastModifiedTime() < invalidateCachesMarkerFile.getLastModifiedTime()) {
      LOG.info("Skipping cache loading since '${invalidateGlobalCachesMarkerFile}' is present and newer than cache file '$file'")
      runCatching { Files.deleteIfExists(file) }
      return@addMeasuredTime null
    }

    LOG.debug("Loading cache from $file")

    val cache = serializer.deserializeCache(file, populateChangeLog)
      .onSuccess {
        if (it != null) {
          LOG.debug("Loaded cache from $file in ${System.currentTimeMillis() - start}ms")
        }
      }
      .onFailure {
        LOG.warn("Could not deserialize cache from $file. ${it.message}")
        LOG.debug(it)
      }
      .getOrNull()

    return@addMeasuredTime cache
  }

  // Serialize and atomically replace cacheFile. Delete a temporary file in any cache to avoid junk in the cache folder
  internal fun saveCacheToFile(
    storage: ImmutableEntityStorage,
    file: Path,
  ): SaveInfo = saveCacheToFileTimeMs.addMeasuredTime {
    val start = System.currentTimeMillis()

    LOG.debug("Saving Workspace model cache to $file")
    val dir = file.parent
    Files.createDirectories(dir)
    var cacheSize: Long? = null
    val tmpFile = Files.createTempFile(dir, "cache", ".tmp")
    try {
      val serializationResult = serializer.serializeCache(tmpFile, storage)
      when (serializationResult) {
        is SerializationResult.Fail -> LOG.warn("Workspace model cache was not serialized", serializationResult.problem)
        is SerializationResult.Success -> cacheSize = serializationResult.size
      }

      moveCacheFile(tmpFile, file)
    }
    finally {
      Files.deleteIfExists(tmpFile)
    }

    return@addMeasuredTime SaveInfo(System.currentTimeMillis() - start, cacheSize)
  }

  /**
   * Moves [tmpFile] to [file] and replaces [file]. The move is atomic when the file system supports it.
   *
   * On Windows, another process can open [file] for a short time without `FILE_SHARE_DELETE`.
   * Antivirus software, EDR agents and search indexers do this.
   * During this time, the move fails with [AccessDeniedException].
   * The lock is transient, so the function retries the move after a short pause.
   * See IJPL-180863.
   */
  private fun moveCacheFile(tmpFile: Path, file: Path) {
    for (attempt in 1..CACHE_FILE_MOVE_MAX_ATTEMPTS) {
      try {
        Files.move(tmpFile, file, *moveOptions)
        return
      }
      catch (e: AtomicMoveNotSupportedException) {
        LOG.warn("Atomic move is not supported for $file", e)
        atomicMoveSupported = false
      }
      catch (e: AccessDeniedException) {
        if (attempt == CACHE_FILE_MOVE_MAX_ATTEMPTS) {
          val attachments = try {
            val dumpPath = PerformanceWatcher.getInstanceIfCreated()?.dumpThreads("workspaceCacheAccessDenied", true, false)
            val attachment = dumpPath?.let { AttachmentFactory.createAttachment(it, false) }
            listOfNotNull(attachment)
          }
          catch (e: Throwable) {
            rethrowControlFlowException(e)
            LOG.warn("Failed to write a thread dump for the workspace cache access denied report", e)
            emptyList()
          }
          LOG.error(RuntimeExceptionWithAttachments("AccessDenied in save workspace cache", e, *attachments.toTypedArray()))
          return
        }
        Thread.sleep(CACHE_FILE_MOVE_RETRY_DELAY_MS)
      }
    }
  }

  // Looks like https://opentelemetry.io/docs/specs/otel/metrics/api/#histogram
  internal data class SaveInfo(
    @JvmField val loadingTime: Long,
    @JvmField val loadedSize: Long?,
  )

  object PluginAwareEntityTypesResolver : EntityTypesResolver {
    override fun getPluginIdAndModuleId(clazz: Class<*>): Pair<String?, String?> {
      val pluginAwareClassLoader = clazz.classLoader as? PluginAwareClassLoader
      return pluginAwareClassLoader?.pluginId?.idString to pluginAwareClassLoader?.moduleId
    }

    override fun resolveClass(name: String, pluginId: String?, moduleId: String?): Class<*> {
      val classLoader = getClassLoader(pluginId, moduleId) ?:
        error("Could not resolve class loader for plugin '$pluginId' with type: $name")

      if (name.startsWith("[")) return Class.forName(name, true, classLoader)
      return classLoader.loadClass(name)
    }

    override fun getClassLoader(pluginId: String?, moduleId: String?): ClassLoader? {
      val id = pluginId?.let { PluginId.getId(it) }
      if (id != null && !PluginManagerCore.isPluginInstalled(id)) {
         return null
      }

      val plugin = PluginManagerCore.getPlugin(id)
      if (plugin != null && moduleId != null) {
        plugin.contentModules.find { it.contentModuleName == moduleId }?.let { return it.pluginClassLoader }
      }
      return plugin?.pluginClassLoader ?: ApplicationManager::class.java.classLoader
    }
  }

  companion object {
    private const val CACHE_FILE_MOVE_MAX_ATTEMPTS = 3
    private const val CACHE_FILE_MOVE_RETRY_DELAY_MS = 100L

    private val loadCacheFromFileTimeMs = MillisecondsMeasurer()
    private val saveCacheToFileTimeMs = MillisecondsMeasurer()

    private val moveOptionsWithAtomicMove = arrayOf(StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    private val moveOptionsWithoutAtomicMove = arrayOf(StandardCopyOption.REPLACE_EXISTING)

    private fun setupOpenTelemetryReporting(meter: Meter) {
      val loadCacheFromFileTimeCounter = meter.counterBuilder("workspaceModel.load.cache.from.file.ms").buildObserver()
      val saveCacheToFileTimeCounter = meter.counterBuilder("workspaceModel.save.cache.to.file.ms").buildObserver()

      meter.batchCallback(
        {
          loadCacheFromFileTimeCounter.record(loadCacheFromFileTimeMs.asMilliseconds())
          saveCacheToFileTimeCounter.record(saveCacheToFileTimeMs.asMilliseconds())
        },
        loadCacheFromFileTimeCounter, saveCacheToFileTimeCounter
      )
    }

    init {
      setupOpenTelemetryReporting(jpsMetrics.meter)
    }
  }
}

private val LOG = logger<WorkspaceModelCacheSerializer>()

internal fun invalidateCaches(cachesInvalidatedMarkerBoolean: AtomicBoolean, invalidateCachesMarkerFile: Path) {
  cachesInvalidatedMarkerBoolean.set(true)
  try {
    invalidateCachesMarkerFile.write(System.currentTimeMillis().toString())
  }
  catch (t: Throwable) {
    LOG.warn("Cannot update the invalidation marker file", t)
  }
}
