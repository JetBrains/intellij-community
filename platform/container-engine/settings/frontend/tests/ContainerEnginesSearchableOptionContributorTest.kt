// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.ide.ui.search.SearchableOptionProcessor
import com.intellij.openapi.Disposable
import com.intellij.platform.containerEngine.ContainerOperations
import com.intellij.platform.containerEngine.EngineCandidate
import com.intellij.platform.containerEngine.EngineConnection
import com.intellij.platform.containerEngine.EngineProvider
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.eel.EelDescriptor
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class ContainerEnginesSearchableOptionContributorTest {
  private val pageName = ContainerEngineSettingsBundle.message("configurable.display.name")

  @Test
  fun `the settings search finds the page by the name of each registered engine provider`(): Unit = timeoutRunBlocking {
    val options = contribute()

    for (name in listOf("Docker", "Podman")) {
      assertTrue(Option(name, name) in options, "No option for $name in $options")
    }
    assertEquals(EngineProvider.EP_NAME.extensionList.map { Option(it.displayName, it.displayName) }.toSet(), options.toSet())
  }

  @Test
  fun `the settings search finds the page by the name of a provider that a plugin registers`(@TestDisposable disposable: Disposable): Unit =
    timeoutRunBlocking {
      ExtensionTestUtil.addExtensions(EngineProvider.EP_NAME, listOf(NamedProvider("Containerd")), disposable)

      assertTrue(Option("Containerd", "Containerd") in contribute())
    }

  private suspend fun contribute(): List<Option> {
    val processor = RecordingProcessor()
    ContainerEnginesSearchableOptionContributor().contribute(processor)
    for (option in processor.options) {
      assertEquals(ContainerEnginesConfigurable.ID, option.configurableId)
      assertEquals(pageName, option.configurableDisplayName)
    }
    return processor.options.map { Option(it.text, it.hit) }
  }

  private data class Option(val text: String, val hit: String?)

  private class RecordedOption(val text: String, val hit: String?, val configurableId: String, val configurableDisplayName: String?)

  private class RecordingProcessor : SearchableOptionProcessor() {
    val options = mutableListOf<RecordedOption>()

    override fun addOptions(
      text: String,
      path: String?,
      hit: String?,
      configurableId: String,
      configurableDisplayName: String?,
      applyStemming: Boolean,
    ) {
      options += RecordedOption(text, hit, configurableId, configurableDisplayName)
    }
  }

  private class NamedProvider(override val displayName: String) : EngineProvider {
    override val id: EngineProviderId = EngineProviderId(displayName.lowercase())

    override suspend fun discover(accessEnvironment: EelDescriptor): EngineResult<List<EngineCandidate>> = error("Not used")

    override suspend fun operations(connection: EngineConnection): EngineResult<ContainerOperations> = error("Not used")
  }
}
