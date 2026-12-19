// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.runtimeModuleRepository

import com.intellij.openapi.util.text.StringUtil
import com.intellij.platform.runtime.repository.RuntimeModuleId
import com.intellij.platform.runtime.repository.RuntimePluginHeader
import com.intellij.platform.runtime.repository.serialization.RawRuntimeModuleDescriptor
import com.intellij.platform.runtime.repository.serialization.RawRuntimeModuleRepositoryData
import com.intellij.platform.runtime.repository.serialization.RuntimeModuleRepositorySerialization
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.io.ZipFileWriter
import org.jetbrains.intellij.build.io.zipWriter
import org.jetbrains.jps.model.JpsProject
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Path
import java.util.zip.Deflater
import kotlin.io.path.createDirectories

private const val GENERATOR_VERSION: Int = 3
private const val BOOTSTRAP_MODULE_NAME: String = "intellij.platform.bootstrap"
private const val JAR_REPOSITORY_FILE_NAME: String = "module-descriptors.jar"
private const val COMPACT_REPOSITORY_FILE_NAME: String = "module-descriptors.dat"

/** The directory of the runtime module repository, relative to the distribution root. */
@ApiStatus.Internal
const val RUNTIME_REPOSITORY_MODULES_DIR_NAME: String = "modules"

@ApiStatus.Internal
const val MODULE_DESCRIPTORS_JAR_PATH: String = "$RUNTIME_REPOSITORY_MODULES_DIR_NAME/$JAR_REPOSITORY_FILE_NAME"

@ApiStatus.Internal
const val MODULE_DESCRIPTORS_COMPACT_PATH: String = "$RUNTIME_REPOSITORY_MODULES_DIR_NAME/$COMPACT_REPOSITORY_FILE_NAME"

/**
 * The module descriptors and the plugin headers of a runtime module repository.
 */
@ApiStatus.Internal
class RuntimeModuleRepositoryContent(
  @JvmField val descriptors: List<RawRuntimeModuleDescriptor>,
  @JvmField val pluginHeaders: List<RuntimePluginHeader>,
)

/**
 * Tells that the runtime module repository cannot be generated. [cause] is `null` if the generated repository is not valid.
 */
@ApiStatus.Internal
class RuntimeModuleRepositoryException(override val message: String, cause: Throwable?) : RuntimeException(message, cause)

/**
 * Computes the runtime module repository of a distribution.
 *
 * @param pluginDescriptorsData the core plugin, the bundled plugins and the additional frontend-only plugins, in this order
 * @param pluginConfigurationModuleToDistributionEntries maps the plugin descriptor module of each plugin to the files of the plugin
 * @param additionalFrontendOnlyPluginModules the plugin descriptor modules of the additional frontend-only plugins; the repository gets only their headers
 */
@ApiStatus.Internal
fun generateRuntimeModuleRepository(
  pluginDescriptorsData: List<PluginDescriptorDataForHeader>,
  pluginConfigurationModuleToDistributionEntries: Map<String, Collection<PluginDistributionEntry>>,
  additionalFrontendOnlyPluginModules: Set<String>,
  project: JpsProject,
): RuntimeModuleRepositoryContent {
  return generateRuntimeModuleRepository(
    pluginDescriptorsData, pluginConfigurationModuleToDistributionEntries, additionalFrontendOnlyPluginModules, JpsRuntimeModuleModel(project),
  )
}

/**
 * Computes the runtime module repository of a distribution from the facts of [model].
 */
@ApiStatus.Internal
fun generateRuntimeModuleRepository(
  pluginDescriptorsData: List<PluginDescriptorDataForHeader>,
  pluginConfigurationModuleToDistributionEntries: Map<String, Collection<PluginDistributionEntry>>,
  additionalFrontendOnlyPluginModules: Set<String>,
  model: RuntimeModuleModel,
): RuntimeModuleRepositoryContent {
  val pluginHeadersData = try {
    generateRuntimePluginHeaders(pluginDescriptorsData, pluginConfigurationModuleToDistributionEntries, model)
  }
  catch (e: Exception) {
    throw RuntimeModuleRepositoryException("Failed to generate runtime plugin headers: ${e.message}", e)
  }
  val pluginHeaders = pluginHeadersData.map { it.header }
  val pluginDataToGenerateModuleDescriptors = pluginHeadersData.filterNot { it.header.pluginDescriptorModuleId.name in additionalFrontendOnlyPluginModules }
  val distDescriptors = generateRuntimeModuleDescriptors(pluginDataToGenerateModuleDescriptors, model)
  validateRuntimeModuleRepository(distDescriptors, pluginHeaders)
  return RuntimeModuleRepositoryContent(distDescriptors, pluginHeaders)
}

/**
 * Replaces the specified plugins in [baseRepository] with freshly generated headers and descriptors.
 *
 * Used to produce a cross-platform runtime module repository from a single-OS Bazel distribution export by replacing
 * OS-specific copies of cross-platform-only plugins with their OS-independent builds.
 */
@ApiStatus.Internal
fun replacePluginsInRuntimeModuleRepository(
  baseRepository: RawRuntimeModuleRepositoryData,
  replacementPluginDescriptorsData: List<PluginDescriptorDataForHeader>,
  replacementPluginConfigurationModuleToDistributionEntries: Map<String, Collection<PluginDistributionEntry>>,
  replacementPluginDirNames: Set<String>,
  project: JpsProject,
): RuntimeModuleRepositoryContent {
  return replacePluginsInRuntimeModuleRepository(
    baseRepository = baseRepository,
    replacementPluginDescriptorsData = replacementPluginDescriptorsData,
    replacementPluginConfigurationModuleToDistributionEntries = replacementPluginConfigurationModuleToDistributionEntries,
    replacementPluginDirNames = replacementPluginDirNames,
    model = JpsRuntimeModuleModel(project),
  )
}

/**
 * Replaces the specified plugins in [baseRepository] using the facts of [model].
 */
@ApiStatus.Internal
fun replacePluginsInRuntimeModuleRepository(
  baseRepository: RawRuntimeModuleRepositoryData,
  replacementPluginDescriptorsData: List<PluginDescriptorDataForHeader>,
  replacementPluginConfigurationModuleToDistributionEntries: Map<String, Collection<PluginDistributionEntry>>,
  replacementPluginDirNames: Set<String>,
  model: RuntimeModuleModel,
): RuntimeModuleRepositoryContent {
  val orderedBaseIds = LinkedHashSet<RuntimeModuleId>(baseRepository.allModuleIds.size)
  for (header in baseRepository.pluginHeaders) {
    for (included in header.includedModules) {
      if (baseRepository.findDescriptor(included.moduleId) != null) {
        orderedBaseIds.add(included.moduleId)
      }
    }
  }
  baseRepository.allModuleIds
    .sortedWith(compareBy<RuntimeModuleId> { it.namespace }.thenBy { it.name })
    .forEach { orderedBaseIds.add(it) }
  val sortedBaseDescriptors = orderedBaseIds.mapNotNull { baseRepository.findDescriptor(it) }
  if (replacementPluginDescriptorsData.isEmpty()) {
    return RuntimeModuleRepositoryContent(sortedBaseDescriptors, baseRepository.pluginHeaders)
  }

  val replacementMainModules = replacementPluginDescriptorsData.mapTo(HashSet()) { it.pluginDescriptorJpsModuleName }
  val replacementPluginIds = replacementPluginDescriptorsData.mapTo(HashSet()) { it.pluginId }
  val isReplacedHeader: (RuntimePluginHeader) -> Boolean = { header ->
    header.pluginDescriptorModuleId.name in replacementMainModules || header.pluginId in replacementPluginIds
  }
  val (replacedHeaders, retainedHeaders) = baseRepository.pluginHeaders.partition(isReplacedHeader)
  val retainedHeaderModuleIds = retainedHeaders.flatMapTo(HashSet()) { header ->
    header.includedModules.map { it.moduleId } + header.pluginDescriptorModuleId
  }
  val replacedHeaderModuleIds = replacedHeaders.flatMapTo(HashSet()) { header ->
    header.includedModules.map { it.moduleId } + header.pluginDescriptorModuleId
  }
  val replacedPluginDescriptorModuleIds = replacedHeaders.mapTo(HashSet()) { it.pluginDescriptorModuleId }
  val normalizedPluginDirPrefixes = replacementPluginDirNames.map { "../plugins/${it.trim('/')}/" }

  val retainedDescriptors = sortedBaseDescriptors.filterNot { descriptor ->
    val id = descriptor.moduleId
    id in replacedPluginDescriptorModuleIds ||
    (descriptor.resourcePaths.isNotEmpty() && descriptor.resourcePaths.all { path -> normalizedPluginDirPrefixes.any(path::startsWith) }) ||
    (id in replacedHeaderModuleIds && id !in retainedHeaderModuleIds)
  }

  val retainedElementToIds = LinkedHashMap<RuntimeModelElement, MutableList<RuntimeModuleId>>(retainedDescriptors.size)
  for (descriptor in retainedDescriptors) {
    val id = descriptor.moduleId
    val element = if (id.namespace.endsWith(RuntimeModuleId.LEGACY_JPS_LIBRARY_NAMESPACE_SUFFIX)) {
      projectLibraryElement(id.name)
    }
    else {
      moduleElement(id.name)
    }
    retainedElementToIds.computeIfAbsent(element) { ArrayList() }.add(id)
  }

  val elementCounts = HashMap<RuntimeModelElement, Int>(retainedElementToIds.size + replacementPluginDescriptorsData.size)
  for (element in retainedElementToIds.keys) {
    elementCounts[element] = 1
  }
  for (pluginData in replacementPluginDescriptorsData) {
    val entries = replacementPluginConfigurationModuleToDistributionEntries.getValue(pluginData.pluginDescriptorJpsModuleName)
    for (element in collectElementsIncludedInPlugin(entries, model)) {
      elementCounts[element] = (elementCounts[element] ?: 0) + 1
    }
  }
  val elementsIncludedInMultiplePlugins = elementCounts.entries.filter { it.value > 1 }.mapTo(HashSet()) { it.key }

  val replacementHeadersData = try {
    replacementPluginDescriptorsData.map { pluginData ->
      val entries = replacementPluginConfigurationModuleToDistributionEntries.getValue(pluginData.pluginDescriptorJpsModuleName)
      generateRuntimePluginHeader(pluginData, entries, model, elementsIncludedInMultiplePlugins, existingIdsToReuse = emptyMap())
    }
  }
  catch (e: Exception) {
    throw RuntimeModuleRepositoryException("Failed to generate runtime plugin headers: ${e.message}", e)
  }

  val replacementDescriptors = generateRuntimeModuleDescriptors(
    pluginHeadersData = replacementHeadersData,
    model = model,
    existingElementToIds = retainedElementToIds,
  )

  val remainingByMainModule = replacementHeadersData.associateTo(LinkedHashMap()) { it.header.pluginDescriptorModuleId.name to it.header }
  val remainingByPluginId = replacementHeadersData.associateTo(LinkedHashMap()) { it.header.pluginId to it.header }
  val finalHeaders = ArrayList<RuntimePluginHeader>(baseRepository.pluginHeaders.size + replacementHeadersData.size)
  for (oldHeader in baseRepository.pluginHeaders) {
    if (isReplacedHeader(oldHeader)) {
      val replacement = remainingByMainModule.remove(oldHeader.pluginDescriptorModuleId.name)
                        ?: remainingByPluginId.remove(oldHeader.pluginId)
      if (replacement != null) {
        remainingByMainModule.remove(replacement.pluginDescriptorModuleId.name)
        remainingByPluginId.remove(replacement.pluginId)
        finalHeaders.add(replacement)
      }
    }
    else {
      finalHeaders.add(oldHeader)
    }
  }
  finalHeaders.addAll(remainingByMainModule.values)

  val finalDescriptors = retainedDescriptors + replacementDescriptors
  validateRuntimeModuleRepository(finalDescriptors, finalHeaders)
  return RuntimeModuleRepositoryContent(finalDescriptors, finalHeaders)
}

private fun validateRuntimeModuleRepository(descriptors: List<RawRuntimeModuleDescriptor>, pluginHeaders: List<RuntimePluginHeader>) {
  val errors = ArrayList<String>()
  val errorReporter = object : RuntimeModuleRepositoryValidator.ErrorReporter {
    override fun reportError(errorMessage: String) {
      errors.add(errorMessage)
    }
  }
  RuntimeModuleRepositoryValidator.validate(descriptors, pluginHeaders, errorReporter)
  if (errors.isNotEmpty()) {
    throw RuntimeModuleRepositoryException(
      "Runtime module repository which is used to run the frontend process has ${errors.size} ${StringUtil.pluralize("error", errors.size)}:\n " +
      errors.joinToString("\n "),
      cause = null,
    )
  }
}

/**
 * Writes `module-descriptors.dat` and `module-descriptors.jar` to [targetDirectory], the `modules` directory of the distribution.
 */
@ApiStatus.Internal
fun saveRuntimeModuleRepository(repository: RuntimeModuleRepositoryContent, targetDirectory: Path) {
  try {
    targetDirectory.createDirectories()
    RuntimeModuleRepositorySerialization.saveToCompactFile(
      repository.descriptors, repository.pluginHeaders, BOOTSTRAP_MODULE_NAME, targetDirectory.resolve(COMPACT_REPOSITORY_FILE_NAME), GENERATOR_VERSION,
    )
    writeModuleDescriptorsJar(repository.descriptors, repository.pluginHeaders, BOOTSTRAP_MODULE_NAME, targetDirectory.resolve(JAR_REPOSITORY_FILE_NAME))
  }
  catch (e: IOException) {
    throw RuntimeException("Failed to save runtime module repository: ${e.message}", e)
  }
}

/**
 * Writes the JAR form of the repository. Entries carry no timestamp, so the same descriptors always give the same bytes.
 */
internal fun writeModuleDescriptorsJar(
  descriptors: List<RawRuntimeModuleDescriptor>,
  pluginHeaders: List<RuntimePluginHeader>,
  bootstrapModuleName: String?,
  jarFile: Path,
) {
  ZipFileWriter(
    zipWriter(targetFile = jarFile, packageIndexBuilder = null, overwrite = true),
    deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true),
  ).use { zipCreator ->
    RuntimeModuleRepositorySerialization.writeJarEntries(descriptors, pluginHeaders, bootstrapModuleName, GENERATOR_VERSION) { name, content ->
      zipCreator.compressedData(name, ByteBuffer.wrap(content))
    }
  }
}
