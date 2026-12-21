// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.impl.light.nodes

import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.util.containers.ConcurrentFactoryMap
import com.jetbrains.jsonSchema.extension.ContentAwareJsonSchemaFileProvider
import com.jetbrains.jsonSchema.extension.JsonSchemaProviderFactory
import com.jetbrains.jsonSchema.impl.JsonSchemaObject
import org.jetbrains.annotations.ApiStatus
import tools.jackson.core.StreamReadFeature
import tools.jackson.core.json.JsonFactory
import tools.jackson.core.json.JsonReadFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.dataformat.yaml.YAMLFactory
import tools.jackson.dataformat.yaml.YAMLMapper
import tools.jackson.dataformat.yaml.YAMLWriteFeature
import java.io.InputStream
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentMap
import java.util.concurrent.atomic.AtomicReference

@Service(Service.Level.PROJECT)
@ApiStatus.Internal
class JsonSchemaObjectStorage : Disposable {
  companion object {
    @JvmStatic
    fun getInstance(project: Project): JsonSchemaObjectStorage {
      return project.service<JsonSchemaObjectStorage>()
    }
  }

  private data class SchemaId(val schemaFile: VirtualFile, val modificationStamp: Long)

  private val parsedSchemaById = AtomicReference(createCache())

  init {
    subscribeToUnloadEvents()
  }

  override fun dispose() {
    clear()
  }

  fun getOrComputeSchemaRootObject(schemaFile: VirtualFile): JsonSchemaObject? {
    if (!isSupportedSchemaFile(schemaFile)) return null

    val cache = parsedSchemaById.get()
    return cache[schemaFile.asSchemaId()]
      .takeIf { it !is MissingJsonSchemaObject }
  }

  fun getComputedSchemaRootOrNull(maybeSchemaFile: VirtualFile): JsonSchemaObject? {
    val cache = parsedSchemaById.get()
    val id = maybeSchemaFile.asSchemaId()
    if (!cache.containsKey(id)) return null

    return cache[id]
      .takeIf { it !is MissingJsonSchemaObject }
  }

  private fun subscribeToUnloadEvents() {
    JsonSchemaProviderFactory.EP_NAME.addChangeListener(::clear, this)
    ContentAwareJsonSchemaFileProvider.EP_NAME.addChangeListener(::clear, this)
    ApplicationManager.getApplication().messageBus.connect(this).subscribe(
      DynamicPluginListener.TOPIC,
      object : DynamicPluginListener {
        override fun beforePluginsUnloaded() {
          clear()
        }

        override fun beforePluginUnload(pluginDescriptor: IdeaPluginDescriptor, isUpdate: Boolean) {
          clear()
        }

        override fun pluginsUnloaded() {
          clear()
        }
      },
    )
  }

  private fun createCache(): ConcurrentMap<SchemaId, JsonSchemaObject> {
    return ConcurrentFactoryMap.createMap { id ->
      createRootSchemaObject(id.schemaFile)
    }
  }

  private fun clear() {
    parsedSchemaById.set(createCache())
  }


  private fun isSupportedSchemaFile(maybeSchemaFile: VirtualFile): Boolean {
    return isSupportedSchemaFileType(maybeSchemaFile.fileType)
  }

  private fun isSupportedSchemaFileType(fileType: FileType): Boolean {
    return fileType.name in supportedFileTypeNames
  }

  private val supportedFileTypeNames = setOf("JSON", "JSON5", "YAML")


  private fun VirtualFile.asSchemaId(): SchemaId {
    return if (this is LightVirtualFile) {
      SchemaId(this, -1)
    }
    else {
      SchemaId(this, this.modificationStamp)
    }
  }

  private fun createRootSchemaObject(schemaFile: VirtualFile): JsonSchemaObject {
    val parsedSchemaRoot = parseSchemaFileSafe(schemaFile)
    return if (parsedSchemaRoot == null)
      MissingJsonSchemaObject
    else
      RootJsonSchemaObjectBackedByJackson(parsedSchemaRoot, schemaFile)
  }

  private fun parseSchemaFileSafe(schemaFile: VirtualFile): JsonNode? {
    val suitableReader = when (val providedFileTypeId = schemaFile.fileType.name) {
      "JSON", "JSON5" -> json5ObjectMapper
      "YAML" -> yamlObjectMapper
      else -> {
        Logger.getInstance("JsonSchemaReader").warn("Unsupported json schema file type: $providedFileTypeId")
        return null
      }
    }
    return try {
      schemaFile.inputStream.use<InputStream, JsonNode?>(suitableReader::readTree)
    }
    catch (e: CancellationException) {
      throw e
    }
    catch (exception: Exception) {
      Logger.getInstance("JsonSchemaReader2").warn("Unable to parse JSON schema from the given file '${schemaFile.name}'", exception)
      null
    }
  }
}

internal val json5ObjectMapper = JsonMapper.builder(
  JsonFactory.builder()
    .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
    .enable(JsonReadFeature.ALLOW_SINGLE_QUOTES)
    .enable(JsonReadFeature.ALLOW_UNQUOTED_PROPERTY_NAMES)
    .enable(JsonReadFeature.ALLOW_MISSING_VALUES)
    .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
    .enable(JsonReadFeature.ALLOW_LEADING_DECIMAL_POINT_FOR_NUMBERS)
    .enable(JsonReadFeature.ALLOW_BACKSLASH_ESCAPING_ANY_CHARACTER)
    .enable(JsonReadFeature.ALLOW_NON_NUMERIC_NUMBERS)
    .enable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
    .build()
).build()


internal val yamlObjectMapper = YAMLMapper.builder(
  YAMLFactory.builder()
    .disable(YAMLWriteFeature.WRITE_DOC_START_MARKER)
    .build()
).build()