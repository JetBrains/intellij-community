// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl

import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.TestModeFlags
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNotNull
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@TestApplication
internal class PluginUpdateSourceImportTest {
  @TempDir
  private lateinit var tempDir: Path

  @Test
  fun `merge only explicit sources for imported plugins`() {
    val source = tempDir.resolve("source")
    val destination = tempDir.resolve("destination")
    val replace = PluginId.getId("replace")
    val add = PluginId.getId("add")
    val keep = PluginId.getId("keep")
    val noSource = PluginId.getId("no-source")
    val service = PluginUpdateSourceService.getInstance()
    val replacementSource = createNightlyPluginUpdateSourceId()
    val addedSource = createNightlyAndMarketplacePluginUpdateSourceId()
    val keptSource = service.createCustomRepositoryPluginUpdateSourceId("https://kept.example")
    val localSource = service.createCustomRepositoryPluginUpdateSourceId("https://local.example")

    writeSources(source, mapOf(
      replace to replacementSource,
      add to addedSource,
      PluginId.getId("skip") to service.createCustomRepositoryPluginUpdateSourceId("https://skipped.example"),
    ))
    writeSources(destination, mapOf(
      replace to service.createCustomRepositoryPluginUpdateSourceId("https://old.example"),
      keep to keptSource,
      noSource to localSource,
    ), fullFileElement = configWithUnrelatedComponent())

    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(replace, add, noSource))

    TestModeFlags.runWithFlag(FORCE_INTERNAL_USER_FOR_TESTS_IN_PLUGIN_UPDATE_SOURCES, true) {
      assertThat(PluginUpdateSourceServiceImpl.readEarly(destination)).containsExactlyInAnyOrderEntriesOf(mapOf(
        replace to replacementSource,
        add to addedSource,
        keep to keptSource,
        noSource to localSource,
      ))
    }
    assertUnrelatedComponentPreserved(destination)
  }

  @Test
  fun `preserve other components when adding plugin update sources`() {
    val source = tempDir.resolve("source")
    val destination = tempDir.resolve("destination")
    val imported = PluginId.getId("imported")
    val importedSource = PluginUpdateSourceService.getInstance().createMarketplacePluginUpdateSourceId()
    val destinationFile = PluginUpdateSourceConfigMerger.getConfigFile(destination)
    assertNotNull(destinationFile)

    writeSources(source, mapOf(imported to importedSource))
    JDOMUtil.write(configWithUnrelatedComponent(), destinationFile)

    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(imported))

    assertThat(PluginUpdateSourceServiceImpl.readEarly(destination)).containsExactlyEntriesOf(mapOf(imported to importedSource))
    assertUnrelatedComponentPreserved(destination)
  }

  @Test
  fun `create storage only when an imported plugin has a source`() {
    val source = tempDir.resolve("source")
    val destination = tempDir.resolve("destination")
    val imported = PluginId.getId("imported")
    val importedSource = PluginUpdateSourceService.getInstance().createMarketplacePluginUpdateSourceId()
    val destinationFile = PluginUpdateSourceConfigMerger.getConfigFile(destination)

    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(imported))
    assertThat(destinationFile).doesNotExist()

    writeSources(source, mapOf(imported to importedSource))
    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(PluginId.getId("skipped")))
    assertThat(destinationFile).doesNotExist()

    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(imported))
    assertThat(PluginUpdateSourceServiceImpl.readEarly(destination)).containsExactlyEntriesOf(mapOf(imported to importedSource))
  }

  @Test
  fun `write only plugin update sources to a new destination`() {
    val source = tempDir.resolve("source")
    val destination = tempDir.resolve("destination")
    val imported = PluginId.getId("imported")
    val importedSource = PluginUpdateSourceService.getInstance().createMarketplacePluginUpdateSourceId()
    val destinationFile = PluginUpdateSourceConfigMerger.getConfigFile(destination)
    assertNotNull(destinationFile)

    writeSources(source, mapOf(imported to importedSource), fullFileElement = configWithUnrelatedComponent())
    assertThat(destinationFile).doesNotExist()

    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(imported))

    val componentNames = JDOMUtil.load(destinationFile).getChildren("component").map { it.getAttributeValue("name") }
    assertThat(componentNames).containsExactly(PluginUpdateSourceConfigMerger.PLUGIN_UPDATE_SOURCES_COMPONENT)
    assertThat(PluginUpdateSourceServiceImpl.readEarly(destination)).containsExactlyEntriesOf(mapOf(imported to importedSource))
  }

  private fun configWithUnrelatedComponent(): Element {
    val component = Element("component").setAttribute("name", "OtherSettings")
    component.setAttribute("enabled", "true")
    component.addContent(Element("value").setText("keep"))
    return Element("application").addContent(component)
  }

  private fun assertUnrelatedComponentPreserved(configDir: Path) {
    val configFile = PluginUpdateSourceConfigMerger.getConfigFile(configDir)
    assertNotNull(configFile)
    val component = JDOMUtil.load(configFile).getChildren("component").singleOrNull { it.getAttributeValue("name") == "OtherSettings" }
    assertNotNull(component)
    assertThat(component.getAttributeValue("enabled")).isEqualTo("true")
    assertThat(component.getChildText("value")).isEqualTo("keep")
  }

  private fun writeSources(configDir: Path, sources: Map<PluginId, PluginUpdateSource>, fullFileElement: Element = Element("application")) {
    val configFile = PluginUpdateSourceConfigMerger.getConfigFile(configDir)
    assertNotNull(configFile)
    PluginUpdateSourceConfigMerger.writeState(PluginUpdateSourceServiceImpl.State.fromSources(sources),
                                              configFile, fullFileElement)
  }
}
