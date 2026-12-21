// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json.networknt.wrapper

import com.github.benmanes.caffeine.cache.AsyncLoadingCache
import com.github.benmanes.caffeine.cache.Caffeine
import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.jetbrains.jsonSchema.ide.JsonSchemaService
import com.jetbrains.jsonSchema.remote.http.JsonSchemaRemoteContentService
import com.jetbrains.jsonSchema.remote.http.RemoteSchemaDownloadListener
import com.jetbrains.jsonSchema.remote.http.SchemaUrl
import com.networknt.schema.InputFormat
import com.networknt.schema.Schema
import com.networknt.schema.SchemaLocation
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SchemaRegistryConfig
import com.networknt.schema.Specification
import com.networknt.schema.SpecificationVersion
import com.networknt.schema.dialect.DefaultDialectRegistry
import com.networknt.schema.dialect.Dialect
import com.networknt.schema.dialect.DialectRegistry
import com.networknt.schema.regex.JoniRegularExpressionFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.future
import kotlinx.coroutines.job
import org.jetbrains.annotations.VisibleForTesting
import java.util.concurrent.atomic.AtomicReference

/**
 * Project-level service that manages networknt SchemaRegistry instances and caches Schema objects.
 *
 * Schema instances are cached by (file URL, modification stamp) to avoid re-parsing unchanged schemas.
 * The cache is bounded (max 5 entries) and thread-safe.
 *
 * Uses `preloadSchema(false)` for lazy `$ref` resolution — critical for large schemas like Azure ARM
 * which have 2550+ `$ref` entries (eager DFS would take ~28s).
 */
@Service(Service.Level.PROJECT)
class NetworkntSchemaService(private val project: Project, private val scope: CoroutineScope) : Disposable {

  companion object {
    private val LOG = Logger.getInstance(NetworkntSchemaService::class.java)
    private const val MAX_CACHE_SIZE = 5

    @JvmStatic
    fun getInstance(project: Project): NetworkntSchemaService {
      return project.getService(NetworkntSchemaService::class.java)
    }
  }

  /**
   * Identity-keyed by [file] so synthetic providers (e.g. [com.intellij.testFramework.LightVirtualFile]
   * referenced by `mock://` URLs that aren't registered in the global VFS) resolve via the original
   * VirtualFile reference instead of going through `VirtualFileManager.findFileByUrl`. The
   * modification stamp keeps the cache invariant against schema edits, and the spec version
   * separates dialect-specific compilations of the same source.
   */
  private data class SchemaCacheKey(val file: VirtualFile, val stamp: Long, val version: SpecificationVersion)

  private class CompilationGeneration(
    val job: CompletableJob,
    val cache: AsyncLoadingCache<SchemaCacheKey, Schema>,
  )

  private val schemaService = JsonSchemaService.Impl.get(project)
  private val schemaServiceResetAction = Runnable { invalidateAllCaches("JSON Schema service reset") }
  private val generation = AtomicReference(newGeneration())
  @VisibleForTesting
  val pluginUnloadListener: DynamicPluginListener = object : DynamicPluginListener {
    override fun beforePluginsUnloaded() {
      invalidateAllCaches("plugins unloading")
    }

    override fun beforePluginUnload(pluginDescriptor: IdeaPluginDescriptor, isUpdate: Boolean) {
      invalidateAllCaches("plugin unloading: ${pluginDescriptor.pluginId.idString}")
    }

    override fun pluginsUnloaded() {
      invalidateAllCaches("plugins unloaded")
    }
  }

  init {
    schemaService.registerResetAction(schemaServiceResetAction)
    project.messageBus.connect(this).subscribe(RemoteSchemaDownloadListener.TOPIC, RemoteSchemaDownloadListener {
      invalidateAllCaches("remote schema download")
    })
    subscribeToPluginUnload()
  }

  private fun newGeneration(): CompilationGeneration {
    val generationJob = SupervisorJob(scope.coroutineContext.job)
    val cache = Caffeine.newBuilder()
      .maximumSize(MAX_CACHE_SIZE.toLong())
      .buildAsync<SchemaCacheKey, Schema> { key, _ ->
        scope.future(Dispatchers.Default + generationJob) {
          val file = key.file
          val schemaText = loadSchemaText(file)
          ensureActive()
          val registry = buildRegistry(key.version, file)
          val iri = JsonSchemaRemoteContentService.getInstance(project).getSchemaIri(file)
          ensureActive()
          registry.getSchema(SchemaLocation.of(iri), schemaText, detectInputFormat(file)).also {
            LOG.debug("Schema compiled asynchronously: $iri")
          }
        }
      }
    return CompilationGeneration(generationJob, cache)
  }

  private fun subscribeToPluginUnload() {
    ApplicationManager.getApplication().messageBus.connect(this).subscribe(DynamicPluginListener.TOPIC, pluginUnloadListener)
  }

  /**
   * Returns a compiled Schema for the given schema file.
   *
   * On cache miss, compilation starts asynchronously on [Dispatchers.Default] (outside read action).
   * The calling thread waits via [ProgressIndicatorUtils.awaitWithCheckCanceled]: if the current
   * progress indicator is cancelled (e.g., a write action arrives), [com.intellij.openapi.progress.ProcessCanceledException] is
   * thrown, while background compilation continues for the next daemon pass.
   * If the cache is invalidated (for example, on plugin unload), in-flight compilations are cancelled
   * and waiting callers receive [com.intellij.openapi.progress.ProcessCanceledException].
   */
  fun getNetworkntSchema(schemaFile: VirtualFile, version: SpecificationVersion): Schema {
    val cacheKey = SchemaCacheKey(schemaFile, schemaFile.modificationStamp, version)

    val future = generation.get().cache.get(cacheKey)
    val cacheHit = future.isDone && !future.isCompletedExceptionally

    if (cacheHit) LOG.debug("Schema cache hit for ${schemaFile.url}")
    else LOG.debug("Schema cache MISS for ${schemaFile.name} (stamp=${schemaFile.modificationStamp})")

    return try {
      ProgressIndicatorUtils.awaitWithCheckCanceled(future)
    }
    catch (e: ProcessCanceledException) {
      throw e
    }
    catch (e: CancellationException) {
      throw ProcessCanceledException(e)
    }
  }

  fun invalidateAllCaches(reason: String = "unknown") {
    val previous = generation.getAndSet(newGeneration())
    cancelGeneration(previous, reason)
  }

  private fun cancelGeneration(previous: CompilationGeneration, reason: String) {
    val map = previous.cache.asMap()
    val size = map.size
    if (size > 0) LOG.warn("Schema cache invalidateAll: reason=$reason, evicted=$size")
    map.values.forEach { it.cancel(true) }
    map.clear()
    previous.job.cancel(CancellationException("Networknt schema cache invalidated: $reason"))
  }

  override fun dispose() {
    schemaService.unregisterResetAction(schemaServiceResetAction)
    cancelGeneration(generation.get(), "service disposed")
  }

  /**
   * Picks the parser format based on the schema file extension.
   *
   * networknt's `SchemaRegistry.getSchema(..., InputFormat)` dispatches between Jackson's
   * JSON `ObjectMapper` and `YAMLMapper`. Bare YAML schemas (e.g. `type: array` without
   * quotes) fail JSON parsing with `Unrecognized token`, so we must route them through
   * the YAML parser. JSON-syntax inside `.yaml`/`.yml` files still works because YAML is
   * a JSON superset and YAMLMapper accepts both.
   */
  private fun detectInputFormat(file: VirtualFile): InputFormat {
    return when (file.extension?.lowercase()) {
      "yaml", "yml" -> InputFormat.YAML
      else -> InputFormat.JSON
    }
  }

  /**
   * Root schemas configured by URL still reach this service as [VirtualFile]s. Reading an HTTP VFS file here
   * reintroduces the materialization race that remote `$ref` loading avoids, so use the same cache-first path.
   * A cache miss compiles an empty schema for current pass; download completion invalidates this cache and restarts highlighting.
   */
  private fun loadSchemaText(file: VirtualFile): String {
    if (!file.url.startsWith("http://") && !file.url.startsWith("https://")) {
      return String(file.contentsToByteArray(), file.charset)
    }
    val url = SchemaUrl.parse(file.url)
    val remoteContent = JsonSchemaRemoteContentService.getInstance(project)
    remoteContent.getCached(url)?.let { return String(it.bytes, Charsets.UTF_8) }
    if (remoteContent.prefetch(url)) {
      LOG.debug("Remote root schema cache miss: ${url.value}")
    }
    return "{}"
  }

  private fun buildRegistry(version: SpecificationVersion, schemaFile: VirtualFile): SchemaRegistry {
    val registryConfig = SchemaRegistryConfig.builder()
      .regularExpressionFactory(JoniRegularExpressionFactory.getInstance())
      .preloadSchema(false)
      .build()
    return SchemaRegistry.builder()
      .defaultDialectId(version.dialectId)
      .schemaLoader(IntelliJSchemaLoader(project, schemaFile))
      .schemaRegistryConfig(registryConfig)
      .dialectRegistry(FallbackDialectRegistry(version))
      .build()
  }

}

/**
 * DialectRegistry that falls back to [fallbackVersion] when $schema URI is unrecognized.
 *
 * Standard behavior: networknt's DefaultDialectRegistry tries to download the meta-schema
 * for unknown $schema URIs (e.g. "http://json-schema.org/schema#"), which fails with
 * FileNotFoundException and kills validation silently.
 *
 * This registry: known drafts -> delegate -> fallback (no crash).
 *
 * Note: the dialectId received here is already normalized by SchemaRegistry.normalizeDialectId()
 * before being forwarded to this registry, so no additional normalization is needed.
 */
@VisibleForTesting
class FallbackDialectRegistry(
  fallbackVersion: SpecificationVersion,
  private val delegate: DialectRegistry = DefaultDialectRegistry(),
) : DialectRegistry {
  private val fallbackDialect: Dialect = Specification.getDialect(fallbackVersion)
                                         ?: throw IllegalArgumentException("No dialect for $fallbackVersion")

  override fun getDialect(dialectId: String, schemaRegistry: SchemaRegistry): Dialect {
    Specification.getDialect(dialectId)?.let { return it }
    return try {
      delegate.getDialect(dialectId, schemaRegistry)
    }
    catch (e: Exception) {
      LOG.warn(
        "Unrecognized \$schema URI '$dialectId' cannot be loaded (${e.javaClass.simpleName}: ${e.message}) — " +
        "falling back to ${fallbackDialect.id}"
      )
      fallbackDialect
    }
  }

  companion object {
    private val LOG = Logger.getInstance(FallbackDialectRegistry::class.java)
  }
}
