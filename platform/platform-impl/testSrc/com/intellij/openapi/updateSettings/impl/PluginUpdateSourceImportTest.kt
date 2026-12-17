// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.updateSettings.impl

import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.JDOMUtil
import com.intellij.platform.testFramework.plugins.PluginUpdateSourceTestUtil
import com.intellij.testFramework.TestModeFlags
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNotNull
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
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

    PluginUpdateSourceTestUtil.writePluginUpdateSources(source, mapOf(
      replace to replacementSource,
      add to addedSource,
      PluginId.getId("skip") to service.createCustomRepositoryPluginUpdateSourceId("https://skipped.example"),
    ))
    PluginUpdateSourceTestUtil.writePluginUpdateSources(destination, mapOf(
      replace to service.createCustomRepositoryPluginUpdateSourceId("https://old.example"),
      keep to keptSource,
      noSource to localSource,
    ), fullFileElement = configWithUnrelatedComponent())

    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(replace, add, noSource))

    TestModeFlags.runWithFlag(FORCE_INTERNAL_USER_FOR_TESTS_IN_PLUGIN_UPDATE_SOURCES, true) {
      assertThat(PluginUpdateSourceTestUtil.readPluginUpdateSources(destination)).containsExactlyInAnyOrderEntriesOf(mapOf(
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
    val destinationFile = PluginUpdateSourceTestUtil.pluginUpdateSourcesFile(destination)

    PluginUpdateSourceTestUtil.writePluginUpdateSources(source, mapOf(imported to importedSource))
    JDOMUtil.write(configWithUnrelatedComponent(), destinationFile)

    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(imported))

    assertThat(PluginUpdateSourceTestUtil.readPluginUpdateSources(destination)).containsExactlyEntriesOf(mapOf(imported to importedSource))
    assertUnrelatedComponentPreserved(destination)
  }

  @Test
  fun `create storage only when an imported plugin has a source`() {
    val source = tempDir.resolve("source")
    val destination = tempDir.resolve("destination")
    val imported = PluginId.getId("imported")
    val importedSource = PluginUpdateSourceService.getInstance().createMarketplacePluginUpdateSourceId()
    val destinationFile = PluginUpdateSourceTestUtil.pluginUpdateSourcesFile(destination)

    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(imported))
    assertThat(destinationFile).doesNotExist()

    PluginUpdateSourceTestUtil.writePluginUpdateSources(source, mapOf(imported to importedSource))
    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(PluginId.getId("skipped")))
    assertThat(destinationFile).doesNotExist()

    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(imported))
    assertThat(PluginUpdateSourceTestUtil.readPluginUpdateSources(destination)).containsExactlyEntriesOf(mapOf(imported to importedSource))
  }

  @Test
  fun `write only plugin update sources to a new destination`() {
    val source = tempDir.resolve("source")
    val destination = tempDir.resolve("destination")
    val imported = PluginId.getId("imported")
    val importedSource = PluginUpdateSourceService.getInstance().createMarketplacePluginUpdateSourceId()
    val destinationFile = PluginUpdateSourceTestUtil.pluginUpdateSourcesFile(destination)

    PluginUpdateSourceTestUtil.writePluginUpdateSources(source, mapOf(imported to importedSource),
                                                       fullFileElement = configWithUnrelatedComponent())
    assertThat(destinationFile).doesNotExist()

    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(imported))

    val componentNames = JDOMUtil.load(destinationFile).getChildren("component").map { it.getAttributeValue("name") }
    assertThat(componentNames).containsExactly(PluginUpdateSourceConfigMerger.PLUGIN_UPDATE_SOURCES_COMPONENT)
    assertThat(PluginUpdateSourceTestUtil.readPluginUpdateSources(destination)).containsExactlyEntriesOf(mapOf(imported to importedSource))
  }

  @Test
  fun `unreadable update source file does not fail the merge`() {
    val source = tempDir.resolve("source")
    val destination = tempDir.resolve("destination")
    // a directory in place of the file makes every read fail with an IOException other than NoSuchFileException
    Files.createDirectories(PluginUpdateSourceTestUtil.pluginUpdateSourcesFile(source))

    PluginUpdateSourceConfigMerger.mergeImportedSourcesIntoConfigFile(source, destination, setOf(PluginId.getId("imported")))

    assertThat(PluginUpdateSourceTestUtil.pluginUpdateSourcesFile(destination)).doesNotExist()
  }

  @Test
  fun `read the plugins that have a Marketplace entry`() {
    val source = tempDir.resolve("source")
    val marketplace = PluginId.getId("marketplace")
    val nightlyMarketplace = PluginId.getId("nightly-marketplace")
    val service = PluginUpdateSourceService.getInstance()

    assertThat(PluginUpdateSourceConfigMerger.readMarketplaceSourcePluginIds(source)).isEmpty()

    PluginUpdateSourceTestUtil.writePluginUpdateSources(source, mapOf(
      marketplace to service.createMarketplacePluginUpdateSourceId(),
      nightlyMarketplace to createNightlyAndMarketplacePluginUpdateSourceId(),
      PluginId.getId("nightly") to createNightlyPluginUpdateSourceId(),
      PluginId.getId("custom") to service.createCustomRepositoryPluginUpdateSourceId("https://custom.example"),
    ))

    assertThat(PluginUpdateSourceConfigMerger.readMarketplaceSourcePluginIds(source))
      .containsExactlyInAnyOrder(marketplace, nightlyMarketplace)
  }

  @Test
  fun `keep the imported source only for the installed plugins`() {
    val source = tempDir.resolve("source")
    val installed = PluginId.getId("installed")
    val skipped = PluginId.getId("skipped")
    // this plugin has no entry in the destination, as on a new installation
    val skippedWithoutEntry = PluginId.getId("skipped-without-entry")
    val service = PluginUpdateSourceService.getInstance()
    val importedSource = service.createCustomRepositoryPluginUpdateSourceId("https://imported.example")
    val destinationSource = service.createCustomRepositoryPluginUpdateSourceId("https://destination.example")

    PluginUpdateSourceTestUtil.writePluginUpdateSources(
      source, mapOf(installed to importedSource, skipped to importedSource, skippedWithoutEntry to importedSource))
    service.setPluginUpdateSourceId(skipped, destinationSource)
    try {
      PluginUpdateSourceConfigMerger.withImportedPluginUpdateSources(
        source, setOf(installed, skipped, skippedWithoutEntry)) { installedIds ->
        installedIds.add(installed)
      }

      assertThat(service.getPersistedPluginUpdateSourceId(installed)).isEqualTo(importedSource)
      assertThat(service.getPersistedPluginUpdateSourceId(skipped)).isEqualTo(destinationSource)
      assertThat(service.getPersistedPluginUpdateSourceId(skippedWithoutEntry)).isNull()
    }
    finally {
      service.erasePluginUpdateSourceId(installed)
      service.erasePluginUpdateSourceId(skipped)
      service.erasePluginUpdateSourceId(skippedWithoutEntry)
    }
  }

  @Test
  fun `a revert keeps the nightly flag of the destination source`() {
    val source = tempDir.resolve("source")
    val skipped = PluginId.getId("skipped")
    val service = PluginUpdateSourceService.getInstance()
    val destinationSource = createNightlyPluginUpdateSourceId()

    PluginUpdateSourceTestUtil.writePluginUpdateSources(
      source, mapOf(skipped to service.createCustomRepositoryPluginUpdateSourceId("https://imported.example")))
    service.setPluginUpdateSourceId(skipped, destinationSource)
    try {
      PluginUpdateSourceConfigMerger.withImportedPluginUpdateSources(source, setOf(skipped)) { }

      // a user that is not internal reads the flag as false, so the revert must not go through PluginUpdateSource
      TestModeFlags.runWithFlag(FORCE_INTERNAL_USER_FOR_TESTS_IN_PLUGIN_UPDATE_SOURCES, true) {
        assertThat(service.getPersistedPluginUpdateSourceId(skipped)).isEqualTo(destinationSource)
      }
    }
    finally {
      service.erasePluginUpdateSourceId(skipped)
    }
  }

  private fun configWithUnrelatedComponent(): Element {
    val component = Element("component").setAttribute("name", "OtherSettings")
    component.setAttribute("enabled", "true")
    component.addContent(Element("value").setText("keep"))
    return Element("application").addContent(component)
  }

  private fun assertUnrelatedComponentPreserved(configDir: Path) {
    val configFile = PluginUpdateSourceTestUtil.pluginUpdateSourcesFile(configDir)
    val component = JDOMUtil.load(configFile).getChildren("component").singleOrNull { it.getAttributeValue("name") == "OtherSettings" }
    assertNotNull(component)
    assertThat(component.getAttributeValue("enabled")).isEqualTo("true")
    assertThat(component.getChildText("value")).isEqualTo("keep")
  }
}
