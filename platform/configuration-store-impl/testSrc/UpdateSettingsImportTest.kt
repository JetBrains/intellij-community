// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.ide.actions.ImportSettingsFilenameFilter
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.options.OptionsBundle
import com.intellij.openapi.updateSettings.impl.UpdateOptions
import com.intellij.openapi.updateSettings.impl.UpdateSettings
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.io.BufferExposingByteArrayOutputStream
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.rules.InMemoryFsExtension
import com.intellij.util.io.Decompressor
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.util.zip.ZipInputStream
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

@TestApplication
internal class UpdateSettingsImportTest {
  @JvmField @RegisterExtension val fsExtension = InMemoryFsExtension()

  @Test
  fun `ZIP transfers repository hosts when Updates is selected on both sides`() = timeoutRunBlocking {
    val sourceHosts = listOf("https://first.example.com/plugins.xml", "https://second.example.com/plugins.xml")
    val destinationHost = "https://destination.example.com/plugins.xml"
    val fs = fsExtension.fs
    val componentStore = TestComponentStore(fs.getPath("/app-config"), useOptionsDirectory = true)
    val storageManager = componentStore.storageManager
    val settings = UpdateSettings()
    componentStore.initComponent(settings, null, PluginManagerCore.CORE_ID)
    settings.storedPluginHosts.addAll(sourceHosts)
    componentStore.save(forceSavingAllSettings = true)

    val updates = getExportableComponentsMap(true).values.flatten().single { it.componentName == "UpdatesConfigurable" }
    assertThat(updates.presentableName).isEqualTo(OptionsBundle.message("exportable.UpdatesConfigurable.presentable.name"))
    val updatesPath = updates.fileSpec.relativePath
    for ((exportUpdates, importUpdates) in listOf(true to true, false to true, true to false, false to false)) {
      val archive = fs.getPath("/settings-$exportUpdates-$importUpdates.zip")
      val exportedData = BufferExposingByteArrayOutputStream()
      exportSettings(if (exportUpdates) setOf(updates) else emptySet(), exportedData, storageManager = storageManager)
      archive.writeBytes(exportedData.toByteArray())
      val archivePaths = ZipInputStream(exportedData.toInputStream()).use { zip ->
        generateSequence { zip.nextEntry }.map { it.name }.toSet()
      }
      if (exportUpdates) {
        assertThat(archivePaths).contains(updatesPath)
      }
      else {
        assertThat(archivePaths).doesNotContain(updatesPath)
      }

      val destination = fs.getPath("/import-$exportUpdates-$importUpdates")
      val destinationUpdates = destination.resolve(updatesPath).createParentDirectories()
      destinationUpdates.writeText("""
        <application>
          <component name="UpdatesConfigurable">
            <pluginHosts><item value="$destinationHost" /></pluginHosts>
          </component>
        </application>
      """.trimIndent())
      val selectedPaths = if (importUpdates) setOf(updatesPath).intersect(archivePaths) else emptySet()
      Decompressor.Zip(archive).withZipExtensions().filter(ImportSettingsFilenameFilter(selectedPaths)).extract(destination)

      val importedState = JDOMUtil.load(destinationUpdates).getChild("component").deserialize(UpdateOptions::class.java)
      assertThat(importedState.pluginHosts).containsExactlyElementsOf(
        if (exportUpdates && importUpdates) sourceHosts else listOf(destinationHost)
      )
    }
  }
}