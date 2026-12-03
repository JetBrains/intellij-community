// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.advertiser

import com.intellij.ide.plugins.marketplace.MarketplaceRequests
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.PluginAdvertiserExtensionsStateService
import com.intellij.openapi.updateSettings.impl.pluginsAdvertisement.getSuggestionData
import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import java.io.File
import javax.swing.Icon
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestApplication
class PluginsAdvertiserTest {
  companion object {
    private val projectFixture = projectFixture(openProjectTask = createTestOpenProjectOptions(runPostStartUpActivities = false), openAfterCreation = true)

    @BeforeAll
    @JvmStatic
    fun loadExtensions() {
      val path = PlatformTestUtil.getPlatformTestDataPath() + "plugins/pluginAdvertiser/extensions.json"
      File(path).inputStream().use {
        MarketplaceRequests.getInstance().deserializeExtensionsForIdes(it)
      }
    }
  }

  private val project get() = projectFixture.get()

  @Test
  fun suggestedIde(): Unit = runBlocking {
    preparePluginCache("*.js" to PluginData("JavaScript"))
    val suggestion = getSuggestionData(project = project,
                                       activeProductCode = "IC",
                                       fileName = "foo.js",
                                       fileType = PlainTextFileType.INSTANCE)
    assertEquals(listOf("IntelliJ IDEA"), suggestion!!.suggestedIdes.map { it.name })
  }

  /**
   * `PlainTextFileType` stands in for the TextMate file type, which the platform tests do not load.
   * Both are plain text like, which is the property the advertiser reads.
   */
  @Test
  fun ideSuggestionForExtensionMappedToPlainTextLikeFileType(): Unit = runBlocking {
    preparePluginCache("*.js" to PluginData("JavaScript"))
    withJsMappedToPlainText {
      val suggestion = getSuggestionData(project, "IC", "foo.js", PlainTextFileType.INSTANCE)
      assertTrue(suggestion!!.hasSuggestedIde)
    }
  }

  @Test
  fun suggestedIdeDismissed(): Unit = runBlocking {
    preparePluginCache("*.js" to PluginData("JavaScript", isBundled = true))
    PropertiesComponent.getInstance().setValue("promo.ignore.suggested.ide", true)
    try {
      val suggestion = getSuggestionData(project, "IC", "foo.js", PlainTextFileType.INSTANCE)
      assertEquals(0, suggestion!!.suggestedIdes.size)
    }
    finally {
      PropertiesComponent.getInstance().setValue("promo.ignore.suggested.ide", false)
    }
  }

  @Test
  fun suggestedIdeInPyCharmCommunity(): Unit = runBlocking {
    preparePluginCache("*.js" to PluginData("JavaScript"))
    val suggestion = getSuggestionData(project, "PC", "foo.js", PlainTextFileType.INSTANCE)
    assertEquals(listOf("PyCharm Pro"), suggestion!!.suggestedIdes.map { it.name })
  }

  @Test
  fun noSuggestionForNonPlainTextFile(): Unit = runBlocking {
    preparePluginCache("*.xml" to null)
    val suggestion = getSuggestionData(project, "IU", "foo.xml", SupportedFileType())
    assertEquals(0, suggestion!!.suggestedIdes.size)
  }

  @Test
  fun suggestionForNonPlainTextFile(): Unit = runBlocking {
    preparePluginCache("build.xml" to PluginData("Ant"))
    val suggestion = getSuggestionData(project, "IU", "build.xml", SupportedFileType())

    assertNotNull(suggestion)
    assertEquals(listOf("Ant"), suggestion.thirdParty.map { it.pluginIdString })
  }

  @Test
  fun noSuggestionForUnknownExtension(): Unit = runBlocking {
    preparePluginCache("*.jaba" to null)
    val suggestion = getSuggestionData(project, "IC", "foo.jaba", PlainTextFileType.INSTANCE)
    assertEquals(0, suggestion!!.suggestedIdes.size)
  }

  @Test
  fun suggestCLionInIU(): Unit = runBlocking {
    preparePluginCache("*.cpp" to null)
    val suggestion = getSuggestionData(project, "IU", "foo.cpp", PlainTextFileType.INSTANCE)
    assertEquals("CLion", suggestion!!.suggestedIdes.single().name)
  }

  @Test
  fun suggestPluginByExtension(): Unit = runBlocking {
    preparePluginCache("*.lua" to PluginData("Lua"))
    val suggestion = getSuggestionData(project, "IU", "foo.lua", PlainTextFileType.INSTANCE)

    assertNotNull(suggestion)
    assertEquals(listOf("Lua"), suggestion.thirdParty.map { it.pluginIdString })
  }

  private fun withJsMappedToPlainText(body: () -> Unit) {
    val fileTypeManager = FileTypeManager.getInstance()
    WriteAction.runAndWait<Throwable> { fileTypeManager.associateExtension(PlainTextFileType.INSTANCE, "js") }
    try {
      body()
    }
    finally {
      WriteAction.runAndWait<Throwable> { fileTypeManager.removeAssociatedExtension(PlainTextFileType.INSTANCE, "js") }
    }
  }

  private suspend fun preparePluginCache(vararg ext: Pair<String, PluginData?>) {
    val featureMap = ext.associate { (extensionOrFileName, pluginData) ->
      extensionOrFileName to PluginDataSet(setOfNotNull(pluginData))
    }

    PluginFeatureCacheService.getInstance().extensions.set(PluginFeatureMap(featureMap))

    val pluginAdvertiserExtensionsStateService = PluginAdvertiserExtensionsStateService.getInstance()
    for ((extensionOrFileName, pluginDataSet) in featureMap) {
      pluginAdvertiserExtensionsStateService.updateCache(extensionOrFileName = extensionOrFileName, compatiblePlugins = pluginDataSet.dataSet)
    }
  }

  private class SupportedFileType : FileType {
    override fun getName(): String = "supported"
    override fun getDescription(): String = "Supported"
    override fun getDefaultExtension(): String = "sft"
    override fun getIcon(): Icon? = null
    override fun isBinary(): Boolean = false
  }
}