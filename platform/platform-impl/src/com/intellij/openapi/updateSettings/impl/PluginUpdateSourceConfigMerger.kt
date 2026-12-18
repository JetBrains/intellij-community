// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl

import com.intellij.configurationStore.ForeignSettingsRoots
import com.intellij.configurationStore.ForeignStateReader
import com.intellij.configurationStore.ForeignStateReader.candidateFiles
import com.intellij.configurationStore.deserializeState
import com.intellij.configurationStore.serializeObjectInto
import com.intellij.openapi.components.impl.stores.ComponentStorageUtil
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.JDOMUtil
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import org.jdom.Element
import org.jdom.JDOMException
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.jetbrains.jps.model.serialization.JDomSerializationUtil
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption

@ApiStatus.Internal
object PluginUpdateSourceConfigMerger {
  internal const val PLUGIN_UPDATE_SOURCES_COMPONENT = "PluginUpdateSources"
  const val PLUGIN_UPDATE_SOURCES_CONFIG_FILE_NAME: String = "pluginUpdateSources.xml"

  @OptIn(LowLevelLocalMachineAccess::class)
  fun getConfigFile(configDir: Path): Path? {
    val roots = ForeignSettingsRoots(configDir = configDir, dotIdea = null, os = OS.CURRENT)
    val candidateFiles = candidateFiles(PluginUpdateSourceServiceImpl::class.java, false, roots)
    return if (candidateFiles.size != 1) {
      thisLogger().error("No single config file found for pluginUpdateSources in $configDir, found ${candidateFiles} instead")
      null
    }
    else {
      candidateFiles[0]
    }
  }

  private fun readXMLs(configFile: Path): SerializedConfig? {
    val text = try {
      ComponentStorageUtil.loadTextContent(configFile)
    }
    catch (_: NoSuchFileException) {
      return null
    }
    if (text.isBlank()) {
      return null
    }

    val root = try {
      JDOMUtil.load(text)
    }
    catch (e: JDOMException) {
      thisLogger().warn("Cannot parse $configFile", e)
      return null
    }
    val fullFile = root.clone()
    val component = ComponentStorageUtil.loadComponents(root, null)[PLUGIN_UPDATE_SOURCES_COMPONENT]
    return SerializedConfig(fullFile, component)
  }

  private data class SerializedConfig(val fullFile: Element, val state: Element?)

  /**
   * Puts the update sources of [pluginIds] into the service, and runs [install] with them.
   * [install] must add the ID of each plugin that it installs to `installedIds`, also before it throws.
   * The update source of each other plugin returns to the value that the service had before.
   */
  fun withImportedPluginUpdateSources(
    sourceConfigDir: Path,
    pluginIds: Set<PluginId>,
    install: (installedIds: MutableSet<PluginId>) -> Unit,
  ) {
    val previousSources = stageImportedSources(sourceConfigDir, pluginIds, emptySet())
    val installedIds = HashSet<PluginId>()
    try {
      install(installedIds)
    }
    finally {
      // a throw here would replace the failure of install
      runCatching {
        PluginUpdateSourceServiceImpl.getImplInstance().mergeSerializedSources(previousSources.filterKeys { it !in installedIds })
      }.getOrHandleException { thisLogger().error("Cannot restore the plugin update sources", it) }
    }
  }

  /** Puts the update sources of the imported plugins into the service. */
  fun importPluginUpdateSourcesIntoService(
    sourceConfigDir: Path,
    copiedPluginIds: Set<PluginId>,
    downloadedFromMarketplacePluginIds: Set<PluginId> = emptySet(),
  ) {
    stageImportedSources(sourceConfigDir, copiedPluginIds, downloadedFromMarketplacePluginIds)
  }

  /**
   * Puts the update sources of the imported plugins into the service.
   * Returns the entry that each changed plugin had before, or null when it had no entry.
   */
  private fun stageImportedSources(
    sourceConfigDir: Path,
    copiedPluginIds: Set<PluginId>,
    downloadedFromMarketplacePluginIds: Set<PluginId>,
  ): Map<PluginId, XmlSerializableRepository?> {
    val copiedSources = try {
      readImportedSources(sourceConfigDir, copiedPluginIds)
    }
    catch (e: IOException) {
      thisLogger().warn("Cannot read plugin update sources from $sourceConfigDir", e)
      emptyMap()
    }
    val importedSources = HashMap<PluginId, PluginUpdateSource>()
    for ((id, source) in copiedSources) {
      importedSources[PluginId.getId(id)] = source.toPluginSourceId(preserveNightlyFlag = true)
    }
    if (downloadedFromMarketplacePluginIds.isNotEmpty()) {
      val marketplaceSource = PluginUpdateSourceService.getInstance().createMarketplacePluginUpdateSourceId()
      for (pluginId in downloadedFromMarketplacePluginIds) {
        importedSources[pluginId] = marketplaceSource
      }
    }
    if (importedSources.isEmpty()) {
      return emptyMap()
    }
    return PluginUpdateSourceServiceImpl.getImplInstance().mergeImportedSources(importedSources)
  }

  fun mergeImportedSourcesIntoConfigFile(
    sourceConfigDir: Path,
    destinationConfigDir: Path,
    importedPluginIds: Set<PluginId>,
    downloadedFromMarketplace: Set<PluginId> = emptySet(),
  ) {
    if (importedPluginIds.isEmpty() && downloadedFromMarketplace.isEmpty()) return
    val destinationFile = getConfigFile(destinationConfigDir) ?: return

    try {
      val sourcesToImport = readImportedSources(sourceConfigDir, importedPluginIds)
      if (downloadedFromMarketplace.isNotEmpty()) {
        val source = PluginUpdateSourceServiceImpl.createPreApplicationMarketplaceXmlRepository()
        for (pluginId in downloadedFromMarketplace) {
          sourcesToImport[pluginId.idString] = source
        }
      }

      if (sourcesToImport.isEmpty()) return

      val destinationElements = readXMLs(destinationFile)
      val destinationState = deserializeState(destinationElements?.state, PluginUpdateSourceServiceImpl.State::class.java)?.sources

      val mergedSources = destinationState.orEmpty() + sourcesToImport
      val fullFileElement = destinationElements?.fullFile ?: Element("application")

      writeState(PluginUpdateSourceServiceImpl.State(mergedSources), destinationFile, fullFileElement)
    }
    catch (e: IOException) {
      thisLogger().warn("Cannot merge plugin update sources from $sourceConfigDir into $destinationConfigDir", e)
    }
  }

  private fun readImportedSources(sourceConfigDir: Path, importedPluginIds: Set<PluginId>): MutableMap<String, XmlSerializableRepository> {
    val sourcesToImport = HashMap<String, XmlSerializableRepository>()
    if (importedPluginIds.isEmpty()) return sourcesToImport

    val sourcesFromOldConfig =
      ForeignStateReader.readApplicationState(PluginUpdateSourceServiceImpl::class.java, sourceConfigDir)?.sources.orEmpty()
    for (pluginId in importedPluginIds) {
      val id = pluginId.idString
      val source = sourcesFromOldConfig[id] ?: continue
      sourcesToImport[id] = source
    }
    return sourcesToImport
  }

  /**
   * Returns the plugins that have Marketplace as their update source in [sourceConfigDir].
   * The function needs no services or components and can run early on IDE startup.
   */
  @Throws(IOException::class)
  fun readMarketplaceSourcePluginIds(sourceConfigDir: Path): Set<PluginId> {
    val sources =
      ForeignStateReader.readApplicationState(PluginUpdateSourceServiceImpl::class.java, sourceConfigDir)?.sources.orEmpty()
    return sources.filterValues { it.isMarketplaceToSerialize }.keys.mapTo(HashSet()) { PluginId.getId(it) }
  }

  @TestOnly
  fun readSourcesForTest(configDir: Path): Map<PluginId, PluginUpdateSource> {
    val state = ForeignStateReader.readApplicationState(PluginUpdateSourceServiceImpl::class.java, configDir)
                ?: return emptyMap()
    return state.sources.entries.associate { entry ->
      PluginId.getId(entry.key) to entry.value.toPluginSourceId()
    }
  }

  @TestOnly
  fun writeSourcesForTest(destinationFile: Path, sources: Map<PluginId, PluginUpdateSource>, fullFileElement: Element) {
    writeState(PluginUpdateSourceServiceImpl.State.fromSources(sources), destinationFile, fullFileElement)
  }

  private fun writeState(state: PluginUpdateSourceServiceImpl.State, destinationFile: Path, fullFileElement: Element) {
    val mergedElement = JDomSerializationUtil.createComponentElement(PLUGIN_UPDATE_SOURCES_COMPONENT)
    serializeObjectInto(state, mergedElement)
    JDomSerializationUtil.addComponent(fullFileElement, mergedElement)

    val target = destinationFile.toAbsolutePath()
    val directory = Files.createDirectories(target.parent)
    val tempFile = Files.createTempFile(directory, "pluginUpdateSources-", ".tmp")

    runCatching {
      JDOMUtil.write(fullFileElement, tempFile)
      Files.move(tempFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }.getOrLogException(thisLogger())
    runCatching { Files.deleteIfExists(tempFile) }.getOrHandleException { thisLogger().warn("Cannot delete temporary file $tempFile", it) }
  }
}
